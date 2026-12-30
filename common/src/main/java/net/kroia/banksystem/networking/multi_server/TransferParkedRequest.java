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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * BS-267 — a slave tells the master that one of its transfers was parked (outcome unknown, treated as applied), so the
 * master raises the TRANSFER_PARKED flag ({@link AdminAudit#raiseParked}). Accepted only from a trusted slave without a
 * player sender; anything else answers false. Sent by {@link AdminAudit#parkTransfer} on a slave and retried on the
 * {@link TransferStatusRequest} retry tick while the link is down. A report is also kept in {@link #FILE} until the master
 * has answered, so it still arrives after a restart of the slave (SM-542: until then the master could take the kept lock
 * for a left over one). A repeat with the same transfer id within a few minutes raises no second flag; a later one does,
 * which is harmless.
 */
public class TransferParkedRequest extends BankSystemGenericRequest<TransferParkedRequest.Input, Boolean> {

    /** @param raw raw amount of {@code item}; {@code details} = the slave's readable reason */
    public record Input(int account, ItemID item, long raw, @Nullable String transferId, String details) {
        static final StreamCodec<RegistryFriendlyByteBuf, Input> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Input::account,
                ItemID.STREAM_CODEC, Input::item,
                ByteBufCodecs.VAR_LONG, Input::raw,
                TransferJournal.ID_CODEC, Input::transferId,
                ByteBufCodecs.STRING_UTF8, Input::details,
                Input::new);
    }

    /** Reports not yet answered by the master, one per line, in the world's BankSystem data folder. */
    public static final String FILE = "unreported_parked_transfers.txt";

    /** Slave side: sends the report, retried until the master answers, also after a restart. Never throws. */
    public static void report(int account, ItemID item, long raw, @Nullable String transferId, String details) {
        Input in = new Input(account, item, raw, transferId, details);
        change(file(), lines -> lines.add(toLine(in)));
        send(in);
    }

    /** Slave start: sends the reports an earlier session could not deliver. */
    public static void resendSaved() {
        for (Input in : read(file())) send(in);
    }

    private static void send(Input in) {
        String transferId = in.transferId();
        TransferStatusRequest.retryUntilAnswer(() -> {
            try {
                return BankSystemNetworking.TRANSFER_PARKED_REQUEST.sendRequestToMaster(in).handle((ok, ex) -> {
                    if (ex != null) return TransferStatusRequest.OutputData.NO_ANSWER;
                    if (!Boolean.TRUE.equals(ok)) log(false, "master refused the parked-transfer flag for transfer " + transferId + " (slave not trusted?)");
                    return TransferStatusRequest.OutputData.UNKNOWN_RESULT;
                });
            } catch (RuntimeException e) {
                return CompletableFuture.completedFuture(TransferStatusRequest.OutputData.NO_ANSWER);
            }
        }, st -> {
            if (st == null || st == TransferStatusRequest.OutputData.NO_ANSWER)
                log(true, "parked-transfer flag for transfer " + transferId + " not delivered to the master: " + in.details());
            else change(file(), lines -> lines.remove(toLine(in)));
        });
    }

    private static @Nullable Path file() {
        net.minecraft.server.MinecraftServer server = net.kroia.modutilities.UtilitiesPlatform.getServer();
        return server == null ? null : server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("data").resolve("BankSystem").resolve(FILE);
    }

    /** One line; the details come last and hold no line break. Public for the in-game test. */
    public static String toLine(Input in) {
        return in.account() + "\t" + in.item().getShort() + "\t" + in.raw() + "\t" + (in.transferId() == null ? "" : in.transferId())
                + "\t" + in.details().replaceAll("[\\r\\n\\t]", " ");
    }

    /** Reads {@code file}; an unreadable line is skipped with an error. Public for the in-game test. */
    public static synchronized List<Input> read(@Nullable Path file) {
        List<Input> out = new ArrayList<>();
        if (file == null || !Files.exists(file)) return out;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String[] p = line.split("\t", 5);
                try {
                    out.add(new Input(Integer.parseInt(p[0]), new ItemID(Short.parseShort(p[1])), Long.parseLong(p[2]),
                            p[3].isEmpty() ? null : p[3], p[4]));
                } catch (RuntimeException e) {
                    log(true, "unreadable line in " + FILE + ": " + line);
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
            List<String> lines = Files.exists(file) ? new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8)) : new ArrayList<>();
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
        // a retry after a lost answer: the flag is already raised (same store and TTL as the transfers themselves)
        String key = in.transferId() == null ? null : "parked|" + in.transferId();
        CompletableFuture<Boolean> again = TransferStatusRequest.replay(slaveID, key);
        if (again != null) return again;
        AdminAudit.raiseParked(in.account(), in.item(), in.raw(), in.transferId(), in.details() + " (slave " + slaveID + ")");
        TransferStatusRequest.remember(slaveID, key, true, Map.of(), Boolean.TRUE);
        return CompletableFuture.completedFuture(true);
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
