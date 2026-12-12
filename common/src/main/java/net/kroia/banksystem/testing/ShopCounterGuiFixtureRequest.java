package net.kroia.banksystem.testing;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.minecraft.block.BankSystemBlocks;
import net.kroia.banksystem.minecraft.component.CardRef;
import net.kroia.banksystem.minecraft.entity.custom.ShopCounterBlockEntity;
import net.kroia.banksystem.minecraft.item.custom.card.StampedCardItem;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.util.BankSystemGenericRequest;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.Blocks;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * BS-330 C6, test only: fixture of {@code ShopCounterGuiTests}. The requesting player owns a shop counter placed two
 * blocks in front of them, with a redstone block next to it. PREPARE places it, creates the shop account (all rights
 * for the player), a registered second user ({@link #WORKER}) and funds the card account of
 * {@link CardScreensGuiFixtureRequest} ({@link #CARD_FUNDS}); OPEN_STAFF / OPEN_CUSTOMER start a session like a right
 * click; CONFIGURE sets the target account {@code account} and leaves config mode; SET_OFFER sets and sends an offer of
 * {@code value}; STATE reads block and shop account; CLEANUP removes everything. The block part runs on the server the
 * player is on (a slave too), the account part on the master, asked with the player's UUID. Registered by {@link DevBootstrap}.
 */
public class ShopCounterGuiFixtureRequest extends BankSystemGenericRequest<ShopCounterGuiFixtureRequest.Input, ShopCounterGuiFixtureRequest.Output> {

    public static final ShopCounterGuiFixtureRequest INSTANCE = new ShopCounterGuiFixtureRequest();
    public static final String SHOP_ACCOUNT = "B330ShopAcc";
    public static final String WORKER = "B330Worker";
    private static final UUID WORKER_UUID = UUID.fromString("00000000-0000-0000-0000-00000000c360");
    /** Money put on the card's account, fixed-point: 1000.00. */
    public static final long CARD_FUNDS = 100_000L;

    public enum Op { PREPARE, OPEN_STAFF, OPEN_CUSTOMER, CONFIGURE, SET_OFFER, STATE, CLEANUP }

    public record Input(Op op, int account, long value) {
        static final StreamCodec<RegistryFriendlyByteBuf, Input> CODEC = StreamCodec.of(
                (buf, i) -> {
                    ByteBufCodecs.VAR_INT.encode(buf, i.op.ordinal());
                    ByteBufCodecs.INT.encode(buf, i.account);
                    ByteBufCodecs.VAR_LONG.encode(buf, i.value);
                },
                buf -> {
                    int ord = ByteBufCodecs.VAR_INT.decode(buf);
                    return new Input(ord >= 0 && ord < Op.values().length ? Op.values()[ord] : Op.STATE,
                            ByteBufCodecs.INT.decode(buf), ByteBufCodecs.VAR_LONG.decode(buf));
                });
    }

    /** Block part: {@code exists}..{@code customer}; account part: {@code shopAccount} (0 = none), {@code shopBalance} (-1 unknown). */
    public record Output(boolean exists, boolean configMode, int state, long amount, int target, int workers,
                         boolean itemDefault, String result, boolean staff, boolean customer, int shopAccount, long shopBalance) {
        static final StreamCodec<RegistryFriendlyByteBuf, Output> CODEC = StreamCodec.of(
                (buf, o) -> {
                    ByteBufCodecs.BOOL.encode(buf, o.exists);
                    ByteBufCodecs.BOOL.encode(buf, o.configMode);
                    ByteBufCodecs.INT.encode(buf, o.state);
                    ByteBufCodecs.VAR_LONG.encode(buf, o.amount);
                    ByteBufCodecs.INT.encode(buf, o.target);
                    ByteBufCodecs.INT.encode(buf, o.workers);
                    ByteBufCodecs.BOOL.encode(buf, o.itemDefault);
                    ByteBufCodecs.STRING_UTF8.encode(buf, o.result);
                    ByteBufCodecs.BOOL.encode(buf, o.staff);
                    ByteBufCodecs.BOOL.encode(buf, o.customer);
                    ByteBufCodecs.INT.encode(buf, o.shopAccount);
                    ByteBufCodecs.VAR_LONG.encode(buf, o.shopBalance);
                },
                buf -> new Output(ByteBufCodecs.BOOL.decode(buf), ByteBufCodecs.BOOL.decode(buf), ByteBufCodecs.INT.decode(buf),
                        ByteBufCodecs.VAR_LONG.decode(buf), ByteBufCodecs.INT.decode(buf), ByteBufCodecs.INT.decode(buf),
                        ByteBufCodecs.BOOL.decode(buf), ByteBufCodecs.STRING_UTF8.decode(buf), ByteBufCodecs.BOOL.decode(buf),
                        ByteBufCodecs.BOOL.decode(buf), ByteBufCodecs.INT.decode(buf), ByteBufCodecs.VAR_LONG.decode(buf)));
        static final Output NONE = new Output(false, false, -1, 0, 0, 0, false, "", false, false, 0, -1);
    }

    private @Nullable BlockPos counterPos;

    @Override
    public String getRequestTypeID() {
        return ShopCounterGuiFixtureRequest.class.getName();
    }

    @Override
    public boolean needsRoutingToMaster() { return false; }

    @Override
    public CompletableFuture<Output> handleOnServer(Input in, ServerPlayer sender) {
        MinecraftServer server = dev.architectury.utils.GameInstance.getServer();
        if (server == null) return CompletableFuture.completedFuture(Output.NONE);
        UUID uuid = sender.getUUID();
        Output block = blockPart(in, sender, server);
        if (!BACKEND_INSTANCES.isSlaveServer)
            return CompletableFuture.supplyAsync(() -> merge(block, accountPart(in.op(), uuid)), server);
        CompletableFuture<Output> out = new CompletableFuture<>();
        sendRequestToMaster(uuid, in).whenComplete((m, ex) -> out.complete(ex != null || m == null ? block : merge(block, m)));
        return out;
    }

    @Override
    public CompletableFuture<Output> handleOnMasterServer(Input in, String slaveID, @Nullable UUID player) {
        MinecraftServer server = dev.architectury.utils.GameInstance.getServer();
        if (player == null || isFromUntrustedSlave(slaveID) || server == null)
            return CompletableFuture.completedFuture(Output.NONE);
        return CompletableFuture.supplyAsync(() -> accountPart(in.op(), player), server);
    }

    private static Output merge(Output b, Output a) {
        return new Output(b.exists(), b.configMode(), b.state(), b.amount(), b.target(), b.workers(), b.itemDefault(), b.result(),
                b.staff(), b.customer(), a.shopAccount(), a.shopBalance());
    }

    /** On the player's server: place the counter, start sessions, read the block. */
    private Output blockPart(Input in, ServerPlayer player, MinecraftServer server) {
        UUID u = player.getUUID();
        if (in.op() == Op.CLEANUP) {
            clearBlock(player);
            return Output.NONE;
        }
        if (in.op() == Op.PREPARE) {
            clearBlock(player);
            BlockPos pos = player.blockPosition().relative(player.getDirection(), 2);
            player.level().setBlockAndUpdate(pos, BankSystemBlocks.SHOP_COUNTER_BLOCK.get().defaultBlockState());
            player.level().setBlockAndUpdate(pos.above(), Blocks.REDSTONE_BLOCK.defaultBlockState());
            counterPos = pos;
            if (player.level().getBlockEntity(pos) instanceof ShopCounterBlockEntity b) b.setOwner(u, player.getGameProfile().getName());
        }
        ShopCounterBlockEntity be = counterPos != null && player.level().getBlockEntity(counterPos) instanceof ShopCounterBlockEntity b ? b : null;
        if (be == null) return Output.NONE;
        switch (in.op()) {
            case OPEN_STAFF -> be.openStaff(u);
            case OPEN_CUSTOMER -> {
                CardRef main = StampedCardItem.getCardRef(player.getItemInHand(InteractionHand.MAIN_HAND));
                be.openCustomer(u, main);
            }
            case CONFIGURE -> be.setTarget(u, in.account()).thenAccept(r -> server.execute(() -> be.setConfigMode(u, false)));
            case SET_OFFER -> {
                be.setAmount(u, in.value());
                be.sendOffer(u);
            }
            default -> { }
        }
        return new Output(true, be.isConfigMode(), be.getState().ordinal(), be.getAmount(), be.getTargetAccount(),
                be.getWorkers().size(), be.isItemDefault(), be.getResultWorker(), be.getStaffSession() != null,
                be.getCustomerSession() != null, 0, -1);
    }

    private void clearBlock(ServerPlayer player) {
        if (counterPos != null) {
            player.level().removeBlock(counterPos.above(), false);
            player.level().removeBlock(counterPos, false);
        }
        counterPos = null;
    }

    /** On the master: shop account, worker user, funds of the card account. */
    private Output accountPart(Op op, UUID playerUuid) {
        var bm = BankSystemMod.getAPI().getServerBankManager();
        if (bm == null || !(bm.getSync() instanceof ServerBankManager m) || m.getUserByUUID(playerUuid) == null)
            return Output.NONE;
        if (op == Op.CLEANUP) {
            deleteShop(m);
            m.removeUser(WORKER_UUID);
            restoreAdmin(m, playerUuid);
            return Output.NONE;
        }
        if (op == Op.PREPARE) {
            deleteShop(m);
            // runs as a plain owner; an aborted earlier run keeps its saved value
            if (savedAdmin == null) savedAdmin = m.isBanksystemAdmin(playerUuid);
            m.setBanksystemAdminMode(playerUuid, false);
            if (!m.userExists(WORKER_UUID)) m.addUser(new User(WORKER_UUID, WORKER));
            if (!(m.createBankAccount(SHOP_ACCOUNT) instanceof ServerBankAccount created)) return Output.NONE;
            created.addUser(m.getUserByUUID(playerUuid), BankPermission.getAllPermissions());
            created.getOrCreateBank(MoneyItem.getItemID());
            if (m.getBankAccountByName(CardScreensGuiFixtureRequest.ACCOUNT) instanceof ServerBankAccount card
                    && card.getOrCreateBank(MoneyItem.getItemID()) != null)
                card.getBank(MoneyItem.getItemID()).deposit(CARD_FUNDS);
        }
        if (!(m.getBankAccountByName(SHOP_ACCOUNT) instanceof ServerBankAccount shop)) return Output.NONE;
        var bank = shop.getBank(MoneyItem.getItemID());
        return new Output(false, false, -1, 0, 0, 0, false, "", false, false, shop.getAccountNumber(), bank == null ? 0 : bank.getBalance());
    }

    /** The test player's admin flag before PREPARE (null = nothing to restore); master only. */
    private static volatile Boolean savedAdmin;

    private static void restoreAdmin(ServerBankManager m, UUID playerUuid) {
        Boolean was = savedAdmin;
        if (was == null) return;
        savedAdmin = null;
        m.setBanksystemAdminMode(playerUuid, was);
    }

    private static void deleteShop(ServerBankManager m) {
        var a = m.getBankAccountByName(SHOP_ACCOUNT);
        if (a != null) m.deleteBankAccount(a.getAccountNumber());
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, Input input) { Input.CODEC.encode(buf, input); }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, Output output) { Output.CODEC.encode(buf, output); }

    @Override
    public Input decodeInput(RegistryFriendlyByteBuf buf) { return Input.CODEC.decode(buf); }

    @Override
    public Output decodeOutput(RegistryFriendlyByteBuf buf) { return Output.CODEC.decode(buf); }
}
