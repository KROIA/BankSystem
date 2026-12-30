package net.kroia.banksystem.testing;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bank.BankStatus;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.api.bankmanager.IBankManager;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.util.BankSystemGenericRequest;
import net.kroia.banksystem.util.ItemID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * BS-329 P4, test only: master-side fixture of {@code TransfersGuiTests}. The client player gets two accounts, a
 * funded sender ({@link #SRC}) and a receiver ({@link #DST}, auto-accept on), both with every right. PREPARE builds
 * them, STATE reads what the GUI changed, CLEANUP deletes them and their ledger rows. Answered for the requesting
 * player only, never for an untrusted slave. Lives in {@code testing/} (not compiled in release builds) and is
 * registered by {@link DevBootstrap}.
 */
public class TransfersGuiFixtureRequest extends BankSystemGenericRequest<TransfersGuiFixtureRequest.Op, TransfersGuiFixtureRequest.Output> {

    public static final TransfersGuiFixtureRequest INSTANCE = new TransfersGuiFixtureRequest();
    public static final String SRC = "B329GuiSrc", DST = "B329GuiDst";
    /** 100.00 money on the sender. */
    public static final long START_BALANCE = 10_000L;

    /** RESERVE locks 1.00 of the sender's money, like an open order. */
    public enum Op { PREPARE, STATE, CLEANUP, RESERVE }

    /** {@code src}/{@code dst} account numbers (0 = none); money balances; waiting payments at DST, orders at SRC. */
    public record Output(int src, int dst, long srcMoney, long dstMoney, int dstQueued, int srcOrders, boolean dstAutoAccept,
                         long srcLocked) {
        static final StreamCodec<RegistryFriendlyByteBuf, Output> CODEC = StreamCodec.of(
                (buf, o) -> {
                    ByteBufCodecs.INT.encode(buf, o.src);
                    ByteBufCodecs.INT.encode(buf, o.dst);
                    ByteBufCodecs.VAR_LONG.encode(buf, o.srcMoney);
                    ByteBufCodecs.VAR_LONG.encode(buf, o.dstMoney);
                    ByteBufCodecs.VAR_INT.encode(buf, o.dstQueued);
                    ByteBufCodecs.VAR_INT.encode(buf, o.srcOrders);
                    ByteBufCodecs.BOOL.encode(buf, o.dstAutoAccept);
                    ByteBufCodecs.VAR_LONG.encode(buf, o.srcLocked);
                },
                buf -> new Output(ByteBufCodecs.INT.decode(buf), ByteBufCodecs.INT.decode(buf),
                        ByteBufCodecs.VAR_LONG.decode(buf), ByteBufCodecs.VAR_LONG.decode(buf),
                        ByteBufCodecs.VAR_INT.decode(buf), ByteBufCodecs.VAR_INT.decode(buf),
                        ByteBufCodecs.BOOL.decode(buf), ByteBufCodecs.VAR_LONG.decode(buf)));
        static final Output NONE = new Output(0, 0, 0, 0, 0, 0, false, 0);
    }

    @Override
    public String getRequestTypeID() {
        return TransfersGuiFixtureRequest.class.getName();
    }

    @Override
    public CompletableFuture<Output> handleOnServer(Op op, net.minecraft.server.level.ServerPlayer sender) {
        return handleOnMasterServer(op, "", sender.getUUID());
    }

    @Override
    public CompletableFuture<Output> handleOnMasterServer(Op op, String slaveID, @Nullable UUID player) {
        MinecraftServer server = dev.architectury.utils.GameInstance.getServer();
        if (player == null || isFromUntrustedSlave(slaveID) || server == null)
            return CompletableFuture.completedFuture(Output.NONE);
        return CompletableFuture.supplyAsync(() -> run(op, player), server);
    }

    private static @Nullable ServerBankAccount account(ServerBankManager m, String name) {
        return m.getBankAccountByName(name) instanceof ServerBankAccount a ? a : null;
    }

    private Output run(Op op, UUID player) {
        IBankManager bm = BankSystemMod.getAPI().getServerBankManager();
        if (bm == null || !(bm.getSync() instanceof ServerBankManager m) || m.getUserByUUID(player) == null)
            return Output.NONE;
        ItemID money = MoneyItem.getItemID();
        if (op == Op.CLEANUP) {
            deleteAccounts(m, true);
            return Output.NONE;
        }
        if (op == Op.PREPARE) {
            deleteAccounts(m, false);
            ServerBankAccount src = create(m, SRC, player), dst = create(m, DST, player);
            if (src == null || dst == null || src.getOrCreateBank(money) == null || dst.getOrCreateBank(money) == null
                    || src.getBank(money).deposit(START_BALANCE) != BankStatus.SUCCESS)
                return Output.NONE;
            dst.setAutoAccept(true);
        }
        ServerBankAccount src = account(m, SRC), dst = account(m, DST);
        if (src == null || dst == null) return Output.NONE;
        if (op == Op.RESERVE) src.getBank(money).lockAmount(100L);
        return new Output(src.getAccountNumber(), dst.getAccountNumber(), src.getBank(money).getBalance(),
                dst.getBank(money).getBalance(), dst.getQueuedPayments().size(), src.getStandingOrders().size(),
                dst.isAutoAccept(), src.getBank(money).getLockedBalance());
    }

    private static @Nullable ServerBankAccount create(ServerBankManager m, String name, UUID player) {
        if (!(m.createBankAccount(name) instanceof ServerBankAccount acc)) return null;
        acc.addUser(m.getUserByUUID(player), BankPermission.getAllPermissions());
        return acc;
    }

    /** Deletes the fixture accounts (this cancels their queued payments and orders); with ledger rows when asked. */
    private static void deleteAccounts(ServerBankManager m, boolean ledgerRows) {
        for (String name : List.of(SRC, DST)) {
            IServerBankAccount a = m.getBankAccountByName(name);
            if (a == null) continue;
            int nr = a.getAccountNumber();
            m.deleteBankAccount(nr);
            if (ledgerRows) deleteLedgerRows(nr);
        }
    }

    private static void deleteLedgerRows(int accountNr) {
        net.kroia.banksystem.data.DatabaseManager db = BankSystemModBackend.getDatabaseManager();
        if (db == null) return;
        try {
            db.getDatabaseThread().submit(() -> {
                try (var ps = db.getConnection().prepareStatement("DELETE FROM TransactionLog WHERE account_number = ?")) {
                    ps.setInt(1, accountNr);
                    ps.executeUpdate();
                    db.commitTransaction();
                } catch (java.sql.SQLException ignored) {
                    // cleanup is best-effort
                }
            }).get(10, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // cleanup is best-effort
        }
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, Op input) { ByteBufCodecs.VAR_INT.encode(buf, input.ordinal()); }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, Output output) { Output.CODEC.encode(buf, output); }

    @Override
    public Op decodeInput(RegistryFriendlyByteBuf buf) {
        int ord = ByteBufCodecs.VAR_INT.decode(buf);
        return ord >= 0 && ord < Op.values().length ? Op.values()[ord] : Op.STATE;
    }

    @Override
    public Output decodeOutput(RegistryFriendlyByteBuf buf) { return Output.CODEC.decode(buf); }
}
