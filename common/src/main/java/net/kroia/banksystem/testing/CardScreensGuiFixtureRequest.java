package net.kroia.banksystem.testing;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.banking.card.CardSpec;
import net.kroia.banksystem.banking.payment.PaymentService;
import net.kroia.banksystem.minecraft.item.custom.card.StampedCardItem;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.util.BankSystemGenericRequest;
import net.kroia.banksystem.util.ItemID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.GameType;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * BS-330 C4, test only: fixture of {@code CardScreensGuiTests}. PREPARE gives the requesting player an account (all
 * rights) with one card (one money limit of {@link #LIMIT}, 1 day period, nothing used); GIVE puts that card into the
 * player's main hand on the server the player is on (a slave too); SET_USED sets the used amount to a percent of the
 * limit; OFF_CARD takes every user off the card; FOREIGN_ADMIN hands account and card to {@link #MEMBER} and makes the
 * player a BankSystem admin; GAME_MODE sets the player's game mode ({@code percent} 1 = creative, 0 = survival) until
 * CLEANUP; ADD_MEMBER puts {@link #MEMBER} on the account and on its card; STATE reads the card; CLEANUP removes the account. The account part runs on the master (a slave asks it with
 * the player's UUID), answered for the requesting player only, never for an untrusted slave. Registered by
 * {@link DevBootstrap}.
 */
public class CardScreensGuiFixtureRequest extends BankSystemGenericRequest<CardScreensGuiFixtureRequest.Input, CardScreensGuiFixtureRequest.Output> {

    public static final CardScreensGuiFixtureRequest INSTANCE = new CardScreensGuiFixtureRequest();
    public static final String ACCOUNT = "B330CardAcc";
    public static final String CARD_NAME = "Test card";
    /** Second account member, added by ADD_MEMBER. */
    public static final UUID MEMBER = UUID.fromString("00000000-0355-4000-8000-000000000001");
    public static final int TINT = 0x3AB3DA;
    /** Limit of the test card, fixed-point (x100): 1000.00. */
    public static final long LIMIT = 100_000L;

    public enum Op { PREPARE, GIVE, SET_USED, STATE, CLEANUP, ADD_MEMBER, OFF_CARD, FOREIGN_ADMIN, GAME_MODE }

    /** {@code account} / {@code card}: the card (GIVE, SET_USED, STATE; 0 = the account's first card); {@code percent}: SET_USED. */
    public record Input(Op op, int account, int card, int percent) {
        static final StreamCodec<RegistryFriendlyByteBuf, Input> CODEC = StreamCodec.of(
                (buf, i) -> {
                    ByteBufCodecs.VAR_INT.encode(buf, i.op.ordinal());
                    ByteBufCodecs.INT.encode(buf, i.account);
                    ByteBufCodecs.INT.encode(buf, i.card);
                    ByteBufCodecs.INT.encode(buf, i.percent);
                },
                buf -> {
                    int ord = ByteBufCodecs.VAR_INT.decode(buf);
                    return new Input(ord >= 0 && ord < Op.values().length ? Op.values()[ord] : Op.STATE,
                            ByteBufCodecs.INT.decode(buf), ByteBufCodecs.INT.decode(buf), ByteBufCodecs.INT.decode(buf));
                });
    }

    /** {@code account} 0 = none. {@code usedPercent} of the first limit; {@code cards} = cards of the account; {@code users} = users on the card. */
    public record Output(int account, int card, boolean exists, boolean enabled, int usedPercent, int cards, int users) {
        static final StreamCodec<RegistryFriendlyByteBuf, Output> CODEC = StreamCodec.of(
                (buf, o) -> {
                    ByteBufCodecs.INT.encode(buf, o.account);
                    ByteBufCodecs.INT.encode(buf, o.card);
                    ByteBufCodecs.BOOL.encode(buf, o.exists);
                    ByteBufCodecs.BOOL.encode(buf, o.enabled);
                    ByteBufCodecs.INT.encode(buf, o.usedPercent);
                    ByteBufCodecs.INT.encode(buf, o.cards);
                    ByteBufCodecs.INT.encode(buf, o.users);
                },
                buf -> new Output(ByteBufCodecs.INT.decode(buf), ByteBufCodecs.INT.decode(buf), ByteBufCodecs.BOOL.decode(buf),
                        ByteBufCodecs.BOOL.decode(buf), ByteBufCodecs.INT.decode(buf), ByteBufCodecs.INT.decode(buf), ByteBufCodecs.INT.decode(buf)));
        static final Output NONE = new Output(0, 0, false, false, 0, 0, 0);
    }

    @Override
    public String getRequestTypeID() {
        return CardScreensGuiFixtureRequest.class.getName();
    }

    /** GIVE acts on the player's own server, so a slave handles its own part instead of routing to the master. */
    @Override
    public boolean needsRoutingToMaster() { return false; }

    @Override
    public CompletableFuture<Output> handleOnServer(Input in, ServerPlayer sender) {
        MinecraftServer server = dev.architectury.utils.GameInstance.getServer();
        if (server == null) return CompletableFuture.completedFuture(Output.NONE);
        if (in.op() == Op.GIVE) {
            sender.setItemInHand(InteractionHand.MAIN_HAND, StampedCardItem.ofCard(in.account(), in.card(), TINT));
            return CompletableFuture.completedFuture(new Output(in.account(), in.card(), true, true, 0, 0, 0));
        }
        if (in.op() == Op.GAME_MODE) {
            if (savedMode == null) savedMode = sender.gameMode.getGameModeForPlayer();
            sender.setGameMode(in.percent() == 1 ? GameType.CREATIVE : GameType.SURVIVAL);
            return CompletableFuture.completedFuture(new Output(in.account(), in.card(), true, true, 0, 0, 0));
        }
        if (in.op() == Op.CLEANUP && savedMode != null) {
            sender.setGameMode(savedMode);
            savedMode = null;
        }
        UUID uuid = sender.getUUID();
        if (!BACKEND_INSTANCES.isSlaveServer)
            return CompletableFuture.supplyAsync(() -> accountPart(in, uuid), server);
        CompletableFuture<Output> out = new CompletableFuture<>();
        sendRequestToMaster(uuid, in).whenComplete((m, ex) -> out.complete(ex != null || m == null ? Output.NONE : m));
        return out;
    }

    @Override
    public CompletableFuture<Output> handleOnMasterServer(Input in, String slaveID, @Nullable UUID player) {
        MinecraftServer server = dev.architectury.utils.GameInstance.getServer();
        if (player == null || isFromUntrustedSlave(slaveID) || server == null)
            return CompletableFuture.completedFuture(Output.NONE);
        return CompletableFuture.supplyAsync(() -> accountPart(in, player), server);
    }

    /** On the master: the player's test account and its card. */
    private Output accountPart(Input in, UUID playerUuid) {
        var bm = BankSystemMod.getAPI().getServerBankManager();
        if (bm == null || !(bm.getSync() instanceof ServerBankManager m) || m.getUserByUUID(playerUuid) == null)
            return Output.NONE;
        if (in.op() == Op.CLEANUP) {
            deleteAccount(m);
            restoreAdmin(m, playerUuid);
            return Output.NONE;
        }
        ItemID money = MoneyItem.getItemID();
        if (in.op() == Op.PREPARE) {
            deleteAccount(m);
            // the management tests run as a plain account owner; an aborted earlier run keeps its saved value
            if (savedAdmin == null) savedAdmin = m.isBanksystemAdmin(playerUuid);
            m.setBanksystemAdminMode(playerUuid, false);
            if (!(m.createBankAccount(ACCOUNT) instanceof ServerBankAccount created)) return Output.NONE;
            created.addUser(m.getUserByUUID(playerUuid), BankPermission.getAllPermissions());
            created.addCard(CardSpec.create(created.allocateCardId(), CARD_NAME, TINT, List.of(playerUuid),
                    List.of(new CardSpec.ItemLimit(money, LIMIT, 0L)), CardSpec.PERIOD_DAY, PaymentService.now(), playerUuid));
        }
        if (!(m.getBankAccountByName(ACCOUNT) instanceof ServerBankAccount acc)) return Output.NONE;
        List<CardSpec> cards = acc.getCards();
        CardSpec spec = in.card() == 0 ? (cards.isEmpty() ? null : cards.get(0)) : acc.getCard(in.card());
        if (spec != null && in.op() == Op.SET_USED) {
            spec = spec.withUsed(money, LIMIT * in.percent() / 100);
            acc.replaceCard(spec);
        }
        if (spec != null && in.op() == Op.ADD_MEMBER) {
            if (!m.userExists(MEMBER)) m.addUser(new User(MEMBER, "B355Member"));
            acc.addUser(m.getUserByUUID(MEMBER), BankPermission.DEPOSIT.getValue());
            spec = spec.withUsers(List.of(playerUuid, MEMBER));
            acc.replaceCard(spec);
        }
        if (spec != null && in.op() == Op.OFF_CARD) {
            spec = spec.withUsers(List.of());
            acc.replaceCard(spec);
        }
        if (spec != null && in.op() == Op.FOREIGN_ADMIN) {
            if (!m.userExists(MEMBER)) m.addUser(new User(MEMBER, "B355Member"));
            acc.addUser(m.getUserByUUID(MEMBER), BankPermission.getAllPermissions());
            spec = spec.withUsers(List.of(MEMBER));
            acc.replaceCard(spec);
            acc.removeUser(playerUuid);
            m.setBanksystemAdminMode(playerUuid, true);
        }
        if (spec == null) return new Output(acc.getAccountNumber(), 0, false, false, 0, cards.size(), 0);
        CardSpec.ItemLimit limit = spec.getLimit(money);
        int pct = limit == null || limit.limit() <= 0 ? 0 : (int) (limit.used() * 100 / limit.limit());
        return new Output(acc.getAccountNumber(), spec.cardId(), true, spec.enabled(), pct, acc.getCards().size(), spec.users().size());
    }

    /** The player's game mode before GAME_MODE (null = nothing to restore), on the server the player is on. */
    private static volatile GameType savedMode;

    /** The test player's admin flag before PREPARE (null = nothing to restore); master only. */
    private static volatile Boolean savedAdmin;

    private static void restoreAdmin(ServerBankManager m, UUID playerUuid) {
        Boolean was = savedAdmin;
        if (was == null) return;
        savedAdmin = null;
        m.setBanksystemAdminMode(playerUuid, was);
    }

    private static void deleteAccount(ServerBankManager m) {
        var a = m.getBankAccountByName(ACCOUNT);
        if (a != null) m.deleteBankAccount(a.getAccountNumber());
        if (m.userExists(MEMBER)) m.removeUser(MEMBER);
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
