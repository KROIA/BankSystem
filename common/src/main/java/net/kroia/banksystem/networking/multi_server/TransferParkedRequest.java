package net.kroia.banksystem.networking.multi_server;

import net.kroia.banksystem.banking.ledger.AdminAudit;
import net.kroia.banksystem.data.TransferJournal;
import net.kroia.banksystem.networking.BankSystemNetworking;
import net.kroia.banksystem.util.BankSystemGenericRequest;
import net.kroia.banksystem.util.ItemID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * BS-267 — a slave tells the master that one of its transfers was parked (outcome unknown, treated as applied), so the
 * master raises the TRANSFER_PARKED flag ({@link AdminAudit#raiseParked}). Accepted only from a trusted slave without a
 * player sender; anything else answers false. Sent by {@link AdminAudit#parkTransfer} on a slave and retried on the
 * {@link TransferStatusRequest} retry tick while the link is down.
 * <p>
 * SM-542: until the master knows, it could take the kept lock for a left over one. So a report is kept in {@link #FILE}
 * until the master has stored it, and a locked withdraw whose reply was lost has a line there while its outcome is open;
 * {@link #resumeSaved} picks both up after a stop or crash. The master stores one flag per transfer id.
 */
public class TransferParkedRequest extends BankSystemGenericRequest<TransferParkedRequest.Input, Boolean> {

    /**
     * @param raw       raw amount of {@code item}
     * @param keepsLock the amount is still locked on the account (a withdraw), not just missing (a deposit)
     * @param details   the slave's readable reason
     */
    public record Input(int account, ItemID item, long raw, @Nullable String transferId, boolean keepsLock, String details) {
        static final StreamCodec<RegistryFriendlyByteBuf, Input> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Input::account,
                ItemID.STREAM_CODEC, Input::item,
                ByteBufCodecs.VAR_LONG, Input::raw,
                TransferJournal.ID_CODEC, Input::transferId,
                ByteBufCodecs.BOOL, Input::keepsLock,
                ByteBufCodecs.STRING_UTF8, Input::details,
                Input::new);
    }

    /** Open outcomes and reports the master has not stored yet, one per line, in the world's BankSystem data folder. */
    public static final String FILE = "unreported_parked_transfers.txt";

    /** One line of {@link #FILE}. {@code open}: the outcome of the withdraw sent at {@code sentMs} is not known yet; else a report. */
    public record Line(boolean open, long sentMs, Input report) {
        /** The details come last and hold no line break. */
        public String text() {
            return (open ? "OPEN" : "REPORT") + "\t" + sentMs + "\t" + report.account() + "\t" + report.item().getShort() + "\t" + report.raw()
                    + "\t" + (report.transferId() == null ? "" : report.transferId()) + "\t" + report.keepsLock()
                    + "\t" + report.details().replaceAll("[\\r\\n\\t]", " ");
        }

        /** @throws RuntimeException if {@code text} is no such line */
        static Line parse(String text) {
            String[] p = text.split("\t", 8);
            if (!p[0].equals("OPEN") && !p[0].equals("REPORT")) throw new IllegalArgumentException(p[0]);
            return new Line(p[0].equals("OPEN"), Long.parseLong(p[1]), new Input(Integer.parseInt(p[2]), new ItemID(Short.parseShort(p[3])),
                    Long.parseLong(p[4]), p[5].isEmpty() ? null : p[5], Boolean.parseBoolean(p[6]), p[7]));
        }
    }

    /** Slave side: sends the report, retried until the master has stored it, also after a restart. Never throws. */
    public static void report(int account, ItemID item, long raw, @Nullable String transferId, boolean keepsLock, String details) {
        Line line = new Line(false, 0L, new Input(account, item, raw, transferId, keepsLock, details));
        change(file(), lines -> lines.add(line.text()));
        send(file(), line, TransferParkedRequest::toMaster);
    }

    /** Slave side: the reply of a locked withdraw is lost; {@link #outcomeKnown} follows unless this server stops before. */
    public static void outcomeOpen(int account, ItemID item, long raw, String transferId, long sentMs) {
        Line line = new Line(true, sentMs, new Input(account, item, raw, transferId, true,
                "withdraw interrupted by a server stop, outcome unknown (amount kept locked): " + AdminAudit.itemAmount(item.getShort(), raw)));
        change(file(), lines -> lines.add(line.text()));
    }

    public static void outcomeKnown(String transferId) {
        change(file(), lines -> lines.removeIf(l -> l.startsWith("OPEN\t") && l.contains("\t" + transferId + "\t")));
    }

    /** Slave start: resolves the open outcomes and sends the reports an earlier session left behind. */
    public static void resumeSaved() {
        resume(file(), l -> TransferStatusRequest.ask(null, l.report().transferId(), l.sentMs()), TransferParkedRequest::toMaster);
    }

    /**
     * An open outcome the master did apply is done (it took the lock); any other keeps its lock and becomes a report.
     * Public for the in-game test.
     */
    public static void resume(@Nullable Path file, Function<Line, CompletableFuture<TransferStatusRequest.OutputData>> askStatus,
                              Function<Input, CompletableFuture<Boolean>> master) {
        for (Line line : read(file)) {
            if (!line.open()) {
                send(file, line, master);
                continue;
            }
            TransferStatusRequest.retryUntilAnswer(() -> askStatus.apply(line), st -> {
                if (st != null && st.state() == TransferStatusRequest.APPLIED) {
                    change(file, lines -> lines.remove(line.text()));
                    return;
                }
                Line report = new Line(false, 0L, line.report());
                change(file, lines -> { lines.remove(line.text()); lines.add(report.text()); });
                send(file, report, master);
            });
        }
    }

    private static CompletableFuture<Boolean> toMaster(Input in) {
        return BankSystemNetworking.TRANSFER_PARKED_REQUEST.sendRequestToMaster(in);
    }

    /** Only "stored" (true) takes the line out. False (slave not trusted, flag not saved) keeps it for the next start. */
    private static void send(@Nullable Path file, Line line, Function<Input, CompletableFuture<Boolean>> master) {
        String transferId = line.report().transferId();
        TransferStatusRequest.retryUntilAnswer(() -> {
            try {
                return master.apply(line.report()).handle((ok, ex) -> {
                    if (ex != null || ok == null) return TransferStatusRequest.OutputData.NO_ANSWER;
                    if (ok) change(file, lines -> lines.remove(line.text()));
                    else log(true, "the master did not take the parked-transfer flag for transfer " + transferId
                            + " (slave not trusted?); sent again at the next start: " + line.report().details());
                    return TransferStatusRequest.OutputData.UNKNOWN_RESULT; // answered: no retry
                });
            } catch (RuntimeException e) {
                return CompletableFuture.completedFuture(TransferStatusRequest.OutputData.NO_ANSWER);
            }
        }, st -> {});
    }

    private static @Nullable Path file() {
        net.minecraft.server.MinecraftServer server = net.kroia.modutilities.UtilitiesPlatform.getServer();
        return server == null ? null : server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("data").resolve("BankSystem").resolve(FILE);
    }

    /** The lines of {@code file}. A damaged file is moved aside, so it doesn't block later reports. */
    private static List<String> lines(Path file) throws IOException {
        if (!Files.exists(file)) return new ArrayList<>();
        try {
            return new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            Path aside = file.resolveSibling(FILE + ".damaged-" + System.currentTimeMillis());
            log(true, FILE + " could not be read (" + e + "); moved to " + aside.getFileName() + ", its transfers must be checked by an admin");
            Files.move(file, aside);
            return new ArrayList<>();
        }
    }

    /** Reads {@code file}; an unreadable line is skipped with an error. Public for the in-game test. */
    public static synchronized List<Line> read(@Nullable Path file) {
        List<Line> out = new ArrayList<>();
        if (file == null) return out;
        try {
            for (String text : lines(file)) {
                try {
                    out.add(Line.parse(text));
                } catch (RuntimeException e) {
                    log(true, "unreadable line in " + FILE + ": " + text);
                }
            }
        } catch (IOException e) {
            log(true, FILE + " could not be read: " + e);
        }
        return out;
    }

    /** Applies {@code edit} to the lines of {@code file} and writes it back (deleted when empty). Public for the in-game test. */
    public static synchronized void change(@Nullable Path file, Consumer<List<String>> edit) {
        if (file == null) return;
        try {
            List<String> lines = lines(file);
            edit.accept(lines);
            if (lines.isEmpty()) {
                Files.deleteIfExists(file);
                return;
            }
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(FILE + ".tmp");
            Files.write(tmp, lines, StandardCharsets.UTF_8);
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            log(true, FILE + " could not be written: " + e);
        }
    }

    private static void log(boolean error, String msg) {
        if (BACKEND_INSTANCES == null || BACKEND_INSTANCES.LOGGER == null) return;
        if (error) BACKEND_INSTANCES.LOGGER.error("[TransferParkedRequest] " + msg);
        else BACKEND_INSTANCES.LOGGER.warn("[TransferParkedRequest] " + msg);
    }

    @Override
    public String getRequestTypeID() {
        return TransferParkedRequest.class.getName();
    }

    @Override
    public CompletableFuture<Boolean> handleOnMasterServer(Input in, String slaveID, @Nullable UUID playerSender) {
        if (playerSender != null || slaveID == null || slaveID.isEmpty() || isBlockedForUntrustedSlave(slaveID))
            return CompletableFuture.completedFuture(false);
        return AdminAudit.raiseParkedOnce(in.account(), in.item(), in.raw(), in.transferId(), in.keepsLock(),
                in.details() + " (slave " + slaveID + ")");
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, Input input) { Input.CODEC.encode(buf, input); }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, Boolean output) { ByteBufCodecs.BOOL.encode(buf, output); }

    @Override
    public Input decodeInput(RegistryFriendlyByteBuf buf) { return Input.CODEC.decode(buf); }

    @Override
    public Boolean decodeOutput(RegistryFriendlyByteBuf buf) { return ByteBufCodecs.BOOL.decode(buf); }
}
