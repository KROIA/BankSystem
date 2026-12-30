package net.kroia.banksystem.networking.general;

import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.api.bankaccount.ISyncServerBankAccount;
import net.kroia.banksystem.api.bankmanager.ISyncServerBankManager;
import net.kroia.banksystem.api.ledger.LedgerType;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.banking.company.Company;
import net.kroia.banksystem.banking.company.CompanyManager;
import net.kroia.banksystem.banking.bank.ServerBank;
import net.kroia.banksystem.banking.card.CardSpec;
import net.kroia.banksystem.banking.payment.PaymentResult;
import net.kroia.banksystem.banking.payment.PaymentService;
import net.kroia.banksystem.banking.payment.QueuedPayment;
import net.kroia.banksystem.banking.payment.StandingOrder;
import net.kroia.banksystem.minecraft.component.CardRef;
import net.kroia.banksystem.data.table.TransactionLogManager;
import net.kroia.banksystem.data.table.record.TransactionLogRecord;
import net.kroia.banksystem.util.BankSystemGenericRequest;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * BS-329 P3: one request for everything the Transfers screen does. Every op runs on the master (slaves forward);
 * the actor is always the requesting player (the {@code sender} the master gets), never a payload field.
 * <p>
 * <b>Gate per op</b> (an untrusted slave can forge the player UUID, so see {@link #isBlockedForUntrustedSlave}):
 * <ul>
 *   <li>Mutations (SEND, ACCEPT, DENY, CANCEL, CREATE_ORDER, EDIT_ORDER, PAUSE_ORDER, DELETE_ORDER, SET_AUTO_ACCEPT):
 *       refused from an untrusted slave ({@code NO_PERMISSION}); permission checked in {@link PaymentService}
 *       (WITHDRAW to send / orders / cancel, DEPOSIT to accept / deny); SET_AUTO_ACCEPT needs MANAGE here.</li>
 *   <li>LIST, HISTORY: members of the account, or a BankSystem admin ({@link #canReadAccount}: no admin shortcut
 *       through an untrusted slave, members still read, like BalanceHistoryRequest). Others get {@code NO_PERMISSION}.</li>
 *   <li>RESOLVE, RESOLVE_PLAYER, LIST_COMPANIES, SEARCH_ACCOUNTS (BS-340): refused from an untrusted slave (they would let it scan the
 *       account space); otherwise open to every player. They return only account number + name.</li>
 *   <li>BS-330 card ops. CARD_CREATE, CARD_EDIT, CARD_DELETE, CARD_RESET: mutations as above (untrusted slave refused;
 *       MANAGE on the account, checked in {@link PaymentService}). No admin bypass here (BS-361): on a slave a client's
 *       packet reaches the master unread, so the player's game mode is unknown. Admins in creative edit, delete and reset
 *       through {@link CardManageRequest}. CARD_CHARGE and CARD_STAMP: only as a {@link CardBlockRequest} from a trusted
 *       slave (the counter's server code sends it; payer = the requesting player); this request refuses both ops, because a
 *       slave forwards a client packet unread, so a client cannot charge without a counter. A counter on the master calls {@link PaymentService#chargeCard}
 *       directly. CARD_LIST: members of the account or admin (like LIST). CARD_INFO: members of the account or admin;
 *       being listed on the card is not enough (BS-341). Also through an untrusted slave (reads only).</li>
 * </ul>
 * Field use of {@link Input} per op is documented on {@link Op}.
 */
public class PaymentRequest extends BankSystemGenericRequest<PaymentRequest.Input, PaymentRequest.Output> {

    public static final int MAX_HISTORY_PAGE = 100;
    public static final int MAX_RESOLVE_TEXT = 64;
    /** BS-340: SEARCH_ACCOUNTS answers at most this many accounts (hasMore = refine the search). */
    public static final int MAX_SEARCH_RESULTS = 50;

    public enum Op {
        /** accountNr = from, targetNr = to, item, amount. Result PAID / QUEUED / refusal. */
        SEND,
        /** accountNr = RECEIVING account, id = queued payment id. */
        ACCEPT,
        /** like ACCEPT. */
        DENY,
        /** accountNr = RECEIVING account of the payment (as listed in Output.outgoing), id = payment id. */
        CANCEL,
        /** accountNr = from, targetNr = to, item, amount, intervalTicks, runs (-1 = forever). Output.id = new order id. */
        CREATE_ORDER,
        /** CREATE_ORDER fields + id = order id. */
        EDIT_ORDER,
        /** accountNr = from, id = order id, flag = paused. */
        PAUSE_ORDER,
        /** accountNr = from, id = order id. */
        DELETE_ORDER,
        /** accountNr, flag = new value. Needs MANAGE. */
        SET_AUTO_ACCEPT,
        /** accountNr. Fills autoAccept, incoming, outgoing, orders. */
        LIST,
        /** text = exact account number or exact account name. Fills accounts with 0 or 1 entry. */
        RESOLVE,
        /** text = exact player name. Fills accounts with that player's personal account (0 or 1 entry). */
        RESOLVE_PLAYER,
        /** Fills accounts with every company (company name + its account number). */
        LIST_COMPANIES,
        /**
         * BS-340 account browser. text = part of an account name, an account number, or a member's player name (all
         * case-insensitive, an empty text matches all, BS-351). Fills accounts (number + name, sorted by name, at most
         * {@link #MAX_SEARCH_RESULTS}) + hasMore. Never a balance.
         */
        SEARCH_ACCOUNTS,
        /** accountNr, offset, limit (max {@link #MAX_HISTORY_PAGE}). Fills history (TRANSFER rows, newest first) + hasMore. */
        HISTORY,
        /** BS-330. accountNr, id = card id. Fills cards with that one card (used already reset if its period ended). */
        CARD_INFO,
        /** BS-330. accountNr. Fills cards with every card of the account. */
        CARD_LIST,
        /** BS-330. accountNr, card = settings (cardId ignored). Output.id = new card id. Needs MANAGE. */
        CARD_CREATE,
        /** BS-330. accountNr, id = card id, card = new settings (used counters of kept items stay). Needs MANAGE. */
        CARD_EDIT,
        /** BS-330. accountNr, id = card id. Kills every copy. Needs MANAGE. */
        CARD_DELETE,
        /** BS-330. accountNr, id = card id. Used counters to 0. Needs MANAGE. */
        CARD_RESET,
        /** BS-330. accountNr = card's account, id = card id, targetNr = receiver, item, amount, text = ledger detail. Trusted slave only. */
        CARD_CHARGE,
        /**
         * BS-330 C3. accountNr, id = card id (0 = create a new card from {@code card}, else stamp a copy of that card:
         * only the rights and the card's existence are checked). {@code flag} = the stamping player is in creative mode (only then does a BankSystem admin's bypass count). Output.id = the card id to stamp. Trusted slave only:
         * a slave's card stamper block asks it for the player given to {@code sendRequestToMaster}; the master's own
         * stamper calls {@link PaymentService} directly.
         */
        CARD_STAMP,
        /**
         * BS-348. accountNr, id = card id. Output.id = the card's saved tint (0xRRGGBB), nothing else. No membership
         * needed: the color is on every card item anyway and carries no account data. Stacks show it live.
         */
        CARD_TINT
    }

    /** Card settings sent by CARD_CREATE / CARD_EDIT. {@code limits} used values are ignored. */
    public record CardEdit(String name, int tint, boolean enabled, List<UUID> users, List<CardSpec.ItemLimit> limits,
                           long periodMs, boolean onlyListed) {
        static final StreamCodec<RegistryFriendlyByteBuf, CardSpec.ItemLimit> LIMIT_CODEC = StreamCodec.of(
                (buf, l) -> {
                    ItemID.STREAM_CODEC.encode(buf, l.itemID());
                    ByteBufCodecs.VAR_LONG.encode(buf, l.limit());
                    ByteBufCodecs.VAR_LONG.encode(buf, l.used());
                },
                buf -> new CardSpec.ItemLimit(ItemID.STREAM_CODEC.decode(buf), ByteBufCodecs.VAR_LONG.decode(buf),
                        ByteBufCodecs.VAR_LONG.decode(buf)));
        public static final StreamCodec<RegistryFriendlyByteBuf, CardEdit> CODEC = StreamCodec.of(
                (buf, c) -> {
                    ByteBufCodecs.STRING_UTF8.encode(buf, c.name);
                    ByteBufCodecs.INT.encode(buf, c.tint);
                    ByteBufCodecs.BOOL.encode(buf, c.enabled);
                    ExtraCodecUtils.listStreamCodec(UUIDUtil.STREAM_CODEC).encode(buf, c.users);
                    ExtraCodecUtils.listStreamCodec(LIMIT_CODEC).encode(buf, c.limits);
                    ByteBufCodecs.VAR_LONG.encode(buf, c.periodMs);
                    ByteBufCodecs.BOOL.encode(buf, c.onlyListed);
                },
                buf -> new CardEdit(ByteBufCodecs.STRING_UTF8.decode(buf), ByteBufCodecs.INT.decode(buf),
                        ByteBufCodecs.BOOL.decode(buf), ExtraCodecUtils.listStreamCodec(UUIDUtil.STREAM_CODEC).decode(buf),
                        ExtraCodecUtils.listStreamCodec(LIMIT_CODEC).decode(buf), ByteBufCodecs.VAR_LONG.decode(buf),
                        ByteBufCodecs.BOOL.decode(buf)));
    }

    /** One limit of a {@link CardView}; amounts x100. {@code balance}: the account's balance of the item, -1 = not shown to this viewer. */
    public record CardLimitView(ItemID item, long limit, long used, long balance) {}

    /** A card user: uuid and the last known name ("" if unknown). */
    public record CardUser(UUID uuid, String name) {}

    /**
     * One card as the info screen / account screen needs it. {@code nextResetMs} is the epoch ms of the next reset
     * (-1 = never); {@code used} already reflects a period that ended.
     */
    public record CardView(int accountNr, String accountName, int cardId, String name, int tint, boolean enabled,
                           List<CardUser> users, List<CardLimitView> limits, long periodMs, long nextResetMs,
                           long serverNowMs, boolean onlyListed) {
        static final StreamCodec<RegistryFriendlyByteBuf, CardUser> USER_CODEC = StreamCodec.of(
                (buf, u) -> {
                    UUIDUtil.STREAM_CODEC.encode(buf, u.uuid);
                    ByteBufCodecs.STRING_UTF8.encode(buf, u.name);
                },
                buf -> new CardUser(UUIDUtil.STREAM_CODEC.decode(buf), ByteBufCodecs.STRING_UTF8.decode(buf)));
        static final StreamCodec<RegistryFriendlyByteBuf, CardLimitView> LIMIT_CODEC = StreamCodec.of(
                (buf, l) -> {
                    ItemID.STREAM_CODEC.encode(buf, l.item);
                    ByteBufCodecs.VAR_LONG.encode(buf, l.limit);
                    ByteBufCodecs.VAR_LONG.encode(buf, l.used);
                    ByteBufCodecs.VAR_LONG.encode(buf, l.balance);
                },
                buf -> new CardLimitView(ItemID.STREAM_CODEC.decode(buf), ByteBufCodecs.VAR_LONG.decode(buf),
                        ByteBufCodecs.VAR_LONG.decode(buf), ByteBufCodecs.VAR_LONG.decode(buf)));
        static final StreamCodec<RegistryFriendlyByteBuf, CardView> CODEC = StreamCodec.of(
                (buf, c) -> {
                    ByteBufCodecs.INT.encode(buf, c.accountNr);
                    ByteBufCodecs.STRING_UTF8.encode(buf, c.accountName);
                    ByteBufCodecs.INT.encode(buf, c.cardId);
                    ByteBufCodecs.STRING_UTF8.encode(buf, c.name);
                    ByteBufCodecs.INT.encode(buf, c.tint);
                    ByteBufCodecs.BOOL.encode(buf, c.enabled);
                    ExtraCodecUtils.listStreamCodec(USER_CODEC).encode(buf, c.users);
                    ExtraCodecUtils.listStreamCodec(LIMIT_CODEC).encode(buf, c.limits);
                    ByteBufCodecs.VAR_LONG.encode(buf, c.periodMs);
                    ByteBufCodecs.VAR_LONG.encode(buf, c.nextResetMs);
                    ByteBufCodecs.VAR_LONG.encode(buf, c.serverNowMs);
                    ByteBufCodecs.BOOL.encode(buf, c.onlyListed);
                },
                buf -> new CardView(ByteBufCodecs.INT.decode(buf), ByteBufCodecs.STRING_UTF8.decode(buf),
                        ByteBufCodecs.INT.decode(buf), ByteBufCodecs.STRING_UTF8.decode(buf), ByteBufCodecs.INT.decode(buf),
                        ByteBufCodecs.BOOL.decode(buf), ExtraCodecUtils.listStreamCodec(USER_CODEC).decode(buf),
                        ExtraCodecUtils.listStreamCodec(LIMIT_CODEC).decode(buf), ByteBufCodecs.VAR_LONG.decode(buf),
                        ByteBufCodecs.VAR_LONG.decode(buf), ByteBufCodecs.VAR_LONG.decode(buf), ByteBufCodecs.BOOL.decode(buf)));
    }

    public record Input(Op op, int accountNr, int targetNr, long id, ItemID item, long amount, long intervalTicks,
                        int runs, boolean flag, String text, int offset, int limit, @Nullable CardEdit card) {
        /** Without card settings (everything except CARD_CREATE / CARD_EDIT). */
        public Input(Op op, int accountNr, int targetNr, long id, ItemID item, long amount, long intervalTicks,
                     int runs, boolean flag, String text, int offset, int limit) {
            this(op, accountNr, targetNr, id, item, amount, intervalTicks, runs, flag, text, offset, limit, null);
        }

        public static final StreamCodec<RegistryFriendlyByteBuf, Input> CODEC = StreamCodec.of(
                (buf, i) -> {
                    ByteBufCodecs.VAR_INT.encode(buf, i.op.ordinal());
                    ByteBufCodecs.INT.encode(buf, i.accountNr);
                    ByteBufCodecs.INT.encode(buf, i.targetNr);
                    ByteBufCodecs.VAR_LONG.encode(buf, i.id);
                    ItemID.STREAM_CODEC.encode(buf, i.item == null ? ItemID.INVALID_ID : i.item);
                    ByteBufCodecs.VAR_LONG.encode(buf, i.amount);
                    ByteBufCodecs.VAR_LONG.encode(buf, i.intervalTicks);
                    ByteBufCodecs.INT.encode(buf, i.runs);
                    ByteBufCodecs.BOOL.encode(buf, i.flag);
                    ByteBufCodecs.STRING_UTF8.encode(buf, i.text == null ? "" : i.text);
                    ByteBufCodecs.VAR_INT.encode(buf, i.offset);
                    ByteBufCodecs.VAR_INT.encode(buf, i.limit);
                    ByteBufCodecs.BOOL.encode(buf, i.card != null);
                    if (i.card != null) CardEdit.CODEC.encode(buf, i.card);
                },
                buf -> {
                    int ord = ByteBufCodecs.VAR_INT.decode(buf);
                    Op op = ord >= 0 && ord < Op.values().length ? Op.values()[ord] : Op.LIST;
                    int accountNr = ByteBufCodecs.INT.decode(buf), targetNr = ByteBufCodecs.INT.decode(buf);
                    long id = ByteBufCodecs.VAR_LONG.decode(buf);
                    ItemID item = ItemID.STREAM_CODEC.decode(buf);
                    long amount = ByteBufCodecs.VAR_LONG.decode(buf), interval = ByteBufCodecs.VAR_LONG.decode(buf);
                    int runs = ByteBufCodecs.INT.decode(buf);
                    boolean flag = ByteBufCodecs.BOOL.decode(buf);
                    String text = ByteBufCodecs.STRING_UTF8.decode(buf);
                    int offset = ByteBufCodecs.VAR_INT.decode(buf), limit = ByteBufCodecs.VAR_INT.decode(buf);
                    CardEdit card = ByteBufCodecs.BOOL.decode(buf) ? CardEdit.CODEC.decode(buf) : null;
                    return new Input(op, accountNr, targetNr, id, item, amount, interval, runs, flag, text, offset, limit, card);
                });

        /** Op with only an account number (LIST, LIST_COMPANIES). */
        public static Input of(Op op, int accountNr) {
            return new Input(op, accountNr, 0, 0, ItemID.INVALID_ID, 0, 0, 0, false, "", 0, 0);
        }
    }

    /** A queued payment. Incoming: receiver = the listed account. Outgoing: sender = the listed account. */
    public record Queued(long id, int receiverAccount, String receiverName, int senderAccount, String senderName,
                         ItemID item, long amount, long createdAtMillis, long orderId) {
        static final StreamCodec<RegistryFriendlyByteBuf, Queued> CODEC = StreamCodec.of(
                (buf, q) -> {
                    ByteBufCodecs.VAR_LONG.encode(buf, q.id);
                    ByteBufCodecs.INT.encode(buf, q.receiverAccount);
                    ByteBufCodecs.STRING_UTF8.encode(buf, q.receiverName);
                    ByteBufCodecs.INT.encode(buf, q.senderAccount);
                    ByteBufCodecs.STRING_UTF8.encode(buf, q.senderName);
                    ItemID.STREAM_CODEC.encode(buf, q.item);
                    ByteBufCodecs.VAR_LONG.encode(buf, q.amount);
                    ByteBufCodecs.VAR_LONG.encode(buf, q.createdAtMillis);
                    ByteBufCodecs.VAR_LONG.encode(buf, q.orderId);
                },
                buf -> new Queued(ByteBufCodecs.VAR_LONG.decode(buf), ByteBufCodecs.INT.decode(buf),
                        ByteBufCodecs.STRING_UTF8.decode(buf), ByteBufCodecs.INT.decode(buf),
                        ByteBufCodecs.STRING_UTF8.decode(buf), ItemID.STREAM_CODEC.decode(buf),
                        ByteBufCodecs.VAR_LONG.decode(buf), ByteBufCodecs.VAR_LONG.decode(buf),
                        ByteBufCodecs.VAR_LONG.decode(buf)));
    }

    /** A standing order of the listed account (the persisted next-run tick is tick-relative and not sent). */
    public record Order(long id, int targetAccount, String targetName, ItemID item, long amount, long intervalTicks,
                        int remainingRuns, boolean paused, int missedCount) {
        static final StreamCodec<RegistryFriendlyByteBuf, Order> CODEC = StreamCodec.of(
                (buf, o) -> {
                    ByteBufCodecs.VAR_LONG.encode(buf, o.id);
                    ByteBufCodecs.INT.encode(buf, o.targetAccount);
                    ByteBufCodecs.STRING_UTF8.encode(buf, o.targetName);
                    ItemID.STREAM_CODEC.encode(buf, o.item);
                    ByteBufCodecs.VAR_LONG.encode(buf, o.amount);
                    ByteBufCodecs.VAR_LONG.encode(buf, o.intervalTicks);
                    ByteBufCodecs.INT.encode(buf, o.remainingRuns);
                    ByteBufCodecs.BOOL.encode(buf, o.paused);
                    ByteBufCodecs.VAR_INT.encode(buf, o.missedCount);
                },
                buf -> new Order(ByteBufCodecs.VAR_LONG.decode(buf), ByteBufCodecs.INT.decode(buf),
                        ByteBufCodecs.STRING_UTF8.decode(buf), ItemID.STREAM_CODEC.decode(buf),
                        ByteBufCodecs.VAR_LONG.decode(buf), ByteBufCodecs.VAR_LONG.decode(buf),
                        ByteBufCodecs.INT.decode(buf), ByteBufCodecs.BOOL.decode(buf), ByteBufCodecs.VAR_INT.decode(buf)));
    }

    /** Number + name of an account, nothing else. */
    public record AccountRef(int accountNr, String name) {
        static final StreamCodec<RegistryFriendlyByteBuf, AccountRef> CODEC = StreamCodec.of(
                (buf, a) -> {
                    ByteBufCodecs.INT.encode(buf, a.accountNr);
                    ByteBufCodecs.STRING_UTF8.encode(buf, a.name);
                },
                buf -> new AccountRef(ByteBufCodecs.INT.decode(buf), ByteBufCodecs.STRING_UTF8.decode(buf)));
    }

    /**
     * One TRANSFER ledger row of the account. {@code amount} is signed (negative = sent). {@code otherAccount} is
     * {@code ServerBankAccount.INVALID_ACCOUNT_NUMBER} (0) when unknown. {@code note}: "" or e.g. "payment accepted".
     */
    public record HistoryRow(long time, short itemId, long amount, int otherAccount, String otherName, String actor,
                             String note) {
        static final StreamCodec<RegistryFriendlyByteBuf, HistoryRow> CODEC = StreamCodec.of(
                (buf, h) -> {
                    ByteBufCodecs.VAR_LONG.encode(buf, h.time);
                    ByteBufCodecs.SHORT.encode(buf, h.itemId);
                    ByteBufCodecs.VAR_LONG.encode(buf, h.amount);
                    ByteBufCodecs.INT.encode(buf, h.otherAccount);
                    ByteBufCodecs.STRING_UTF8.encode(buf, h.otherName);
                    ByteBufCodecs.STRING_UTF8.encode(buf, h.actor);
                    ByteBufCodecs.STRING_UTF8.encode(buf, h.note);
                },
                buf -> new HistoryRow(ByteBufCodecs.VAR_LONG.decode(buf), ByteBufCodecs.SHORT.decode(buf),
                        ByteBufCodecs.VAR_LONG.decode(buf), ByteBufCodecs.INT.decode(buf),
                        ByteBufCodecs.STRING_UTF8.decode(buf), ByteBufCodecs.STRING_UTF8.decode(buf),
                        ByteBufCodecs.STRING_UTF8.decode(buf)));
    }

    /**
     * @param result  the outcome; show {@code BankSystemTextMessages.getPaymentResultMessage(result, ...)} for refusals.
     *                Reads answer OK, or NO_PERMISSION when refused. Unused lists are empty.
     * @param id      CREATE_ORDER: the new order id, else 0
     * @param autoAccept LIST only
     * @param hasMore HISTORY only: another page exists
     * @param cards   CARD_INFO / CARD_LIST only. CARD_CREATE: {@code id} = new card id
     */
    public record Output(PaymentResult result, long id, boolean autoAccept, List<Queued> incoming,
                         List<Queued> outgoing, List<Order> orders, List<AccountRef> accounts,
                         List<HistoryRow> history, boolean hasMore, List<CardView> cards) {
        public Output(PaymentResult result, long id, boolean autoAccept, List<Queued> incoming,
                      List<Queued> outgoing, List<Order> orders, List<AccountRef> accounts,
                      List<HistoryRow> history, boolean hasMore) {
            this(result, id, autoAccept, incoming, outgoing, orders, accounts, history, hasMore, List.of());
        }

        public static Output of(PaymentResult result) {
            return new Output(result, 0, false, List.of(), List.of(), List.of(), List.of(), List.of(), false);
        }
    }

    @Override
    public String getRequestTypeID() {
        return PaymentRequest.class.getSimpleName();
    }

    /** HISTORY queues on the DB worker (Issue #85). */
    @Override
    public long getTimeoutMs() { return SLOW_READ_TIMEOUT_MS; }

    @Override
    public CompletableFuture<Output> handleOnServer(Input input, ServerPlayer sender) {
        return handleOnMasterServer(input, "", sender.getUUID());
    }

    @Override
    public CompletableFuture<Output> handleOnMasterServer(Input in, String slaveID, UUID sender) {
        ISyncServerBankManager manager = getServerBankManager();
        if (manager == null || in.op() == null) return done(PaymentResult.FAILED);
        switch (in.op()) {
            case LIST, HISTORY: {
                ISyncServerBankAccount account = manager.getBankAccount(in.accountNr());
                if (!canReadAccount(sender, slaveID, account)) {
                    debug("Denied " + in.op() + " of account " + in.accountNr() + " to " + sender
                            + (slaveID.isEmpty() ? "" : " via slave " + slaveID));
                    return done(PaymentResult.NO_PERMISSION);
                }
                return in.op() == Op.LIST ? done(list((ServerBankAccount) account, manager)) : history(in, manager);
            }
            case CARD_LIST, CARD_INFO: {
                ISyncServerBankAccount account = manager.getBankAccount(in.accountNr());
                if (!(account instanceof ServerBankAccount acc)) return done(PaymentResult.NO_PERMISSION);
                boolean allowed = canReadAccount(sender, slaveID, account);
                if (in.op() == Op.CARD_INFO) {
                    if (!allowed) { // BS-341: a removed member (still listed on the card) sees no card data
                        debug("Denied CARD_INFO of account " + in.accountNr() + " to " + sender + ": not a member");
                        return done(PaymentResult.CARD_NOT_MEMBER);
                    }
                    CardSpec spec = acc.getCard((int) in.id());
                    if (spec == null) return done(PaymentResult.CARD_NOT_FOUND);
                    return done(cards(manager, acc, List.of(spec), true));
                } else if (allowed) {
                    return done(cards(manager, acc, acc.getCards(), true));
                }
                debug("Denied " + in.op() + " of account " + in.accountNr() + " to " + sender
                        + (slaveID.isEmpty() ? "" : " via slave " + slaveID));
                return done(PaymentResult.NO_PERMISSION);
            }
            case CARD_TINT: {
                ISyncServerBankAccount account = manager.getBankAccount(in.accountNr());
                CardSpec spec = account instanceof ServerBankAccount acc ? acc.getCard((int) in.id()) : null;
                if (spec == null) return done(PaymentResult.CARD_NOT_FOUND);
                return done(new Output(PaymentResult.OK, spec.tint() & 0xFFFFFF, false, List.of(), List.of(), List.of(),
                        List.of(), List.of(), false));
            }
            case RESOLVE, RESOLVE_PLAYER, LIST_COMPANIES, SEARCH_ACCOUNTS: {
                if (isBlockedForUntrustedSlave(slaveID)) return done(PaymentResult.NO_PERMISSION);
                return done(resolve(in, manager));
            }
            default: break;
        }
        // Mutations: untrusted slave refused, actor = the requesting player.
        if (isBlockedForUntrustedSlave(slaveID) || sender == null) return done(PaymentResult.NO_PERMISSION);
        if ((in.op() == Op.CARD_CHARGE || in.op() == Op.CARD_STAMP)
                && (slaveID.isEmpty() || !(this instanceof CardBlockRequest))) { // only a block's server code (via a trusted slave)
            debug("Denied " + in.op() + " not sent by a block's server code, player " + sender);
            return done(PaymentResult.NO_PERMISSION);
        }
        Output out = mutate(in, sender, manager);
        if (out.result() != PaymentResult.OK && in.op().name().startsWith("CARD_") && in.op() != Op.CARD_CHARGE)
            warn("Refused " + in.op() + " of account " + in.accountNr() + " for " + sender + ": " + out.result());
        return done(out);
    }

    private Output mutate(Input in, UUID actor, ISyncServerBankManager manager) {
        int from = in.accountNr();
        ItemID item = in.item() == null ? ItemID.INVALID_ID : in.item();
        switch (in.op()) {
            case SEND: {
                return Output.of(PaymentService.send(actor, from, in.targetNr(), item, in.amount()));
            }
            case ACCEPT:
                return Output.of(PaymentService.accept(actor, from, in.id()));
            case DENY:
                return Output.of(PaymentService.deny(actor, from, in.id()));
            case CANCEL:
                return Output.of(PaymentService.cancel(actor, from, in.id()));
            case CREATE_ORDER: {
                PaymentService.OrderCreated c = PaymentService.createOrder(actor, from, in.targetNr(), item,
                        in.amount(), in.intervalTicks(), in.runs());
                return new Output(c.result(), c.id(), false, List.of(), List.of(), List.of(), List.of(), List.of(), false);
            }
            case EDIT_ORDER:
                return Output.of(PaymentService.editOrder(actor, from, in.id(), in.targetNr(), item, in.amount(),
                        in.intervalTicks(), in.runs()));
            case PAUSE_ORDER:
                return Output.of(PaymentService.setOrderPaused(actor, from, in.id(), in.flag()));
            case DELETE_ORDER:
                return Output.of(PaymentService.deleteOrder(actor, from, in.id()));
            case SET_AUTO_ACCEPT: {
                ISyncServerBankAccount acc = manager.getBankAccount(from);
                if (!(acc instanceof ServerBankAccount account)) return Output.of(PaymentResult.NO_TARGET_ACCOUNT);
                if (!account.hasPermission(actor, BankPermission.MANAGE)) return Output.of(PaymentResult.NO_PERMISSION);
                account.setAutoAccept(in.flag());
                return Output.of(PaymentResult.OK);
            }
            case CARD_CREATE: {
                CardEdit c = in.card();
                if (c == null) return Output.of(PaymentResult.CARD_INVALID);
                PaymentService.CardCreated r = PaymentService.createCard(actor, from, c.name(), c.tint(), c.users(),
                        c.limits(), c.periodMs(), c.onlyListed(), false);
                return new Output(r.result(), r.cardId(), false, List.of(), List.of(), List.of(), List.of(), List.of(), false);
            }
            case CARD_EDIT, CARD_DELETE, CARD_RESET:
                return cardOp(in, actor, false);
            case CARD_STAMP: {
                int cardId = (int) in.id();
                if (cardId != 0) {
                    PaymentResult r = PaymentService.checkLinkCard(actor, from, cardId, in.flag());
                    return new Output(r, cardId, false, List.of(), List.of(), List.of(), List.of(), List.of(), false);
                }
                CardEdit c = in.card();
                if (c == null) return Output.of(PaymentResult.CARD_INVALID);
                PaymentService.CardCreated r = PaymentService.createCard(actor, from, c.name(), c.tint(), c.users(),
                        c.limits(), c.periodMs(), c.onlyListed(), in.flag());
                return new Output(r.result(), r.cardId(), false, List.of(), List.of(), List.of(), List.of(), List.of(), false);
            }
            case CARD_CHARGE:
                return Output.of(PaymentService.chargeCard(actor, new CardRef(from, (int) in.id(), 0), in.targetNr(),
                        item, in.amount(), in.text() == null ? null : in.text().substring(0, Math.min(in.text().length(), 64))));
            default:
                return Output.of(PaymentResult.FAILED);
        }
    }

    /** CARD_EDIT / CARD_DELETE / CARD_RESET, shared with {@link CardManageRequest}. */
    static Output cardOp(Input in, UUID actor, boolean adminBypass) {
        int from = in.accountNr(), cardId = (int) in.id();
        switch (in.op()) {
            case CARD_EDIT: {
                CardEdit c = in.card();
                if (c == null) return Output.of(PaymentResult.CARD_INVALID);
                return Output.of(PaymentService.editCard(actor, from, cardId, c.name(), c.tint(), c.enabled(),
                        c.users(), c.limits(), c.periodMs(), c.onlyListed(), adminBypass));
            }
            case CARD_DELETE:
                return Output.of(PaymentService.deleteCard(actor, from, cardId, adminBypass));
            case CARD_RESET:
                return Output.of(PaymentService.resetCardUsed(actor, from, cardId, adminBypass));
            default:
                return Output.of(PaymentResult.NO_PERMISSION);
        }
    }

    /** @param showBalances false = the limit rows carry balance -1 (a listed card user who may not read the account) */
    private Output cards(ISyncServerBankManager manager, ServerBankAccount acc, List<CardSpec> specs, boolean showBalances) {
        long now = PaymentService.now();
        List<CardView> out = new ArrayList<>(specs.size());
        for (CardSpec raw : specs) {
            CardSpec c = raw.resetIfDue(now);
            List<CardUser> users = new ArrayList<>();
            for (UUID u : c.users()) {
                net.kroia.banksystem.banking.User user = manager.getUserByUUID(u);
                users.add(new CardUser(u, user == null ? "" : user.getName()));
            }
            List<CardLimitView> limits = new ArrayList<>();
            for (CardSpec.ItemLimit l : c.limits()) {
                ServerBank bank = showBalances ? acc.getBank(l.itemID()) : null;
                limits.add(new CardLimitView(l.itemID(), l.limit(), l.used(), !showBalances ? -1L : bank == null ? 0L : bank.getBalance()));
            }
            out.add(new CardView(acc.getAccountNumber(), acc.getAccountName(), c.cardId(), c.name(), c.tint(),
                    c.enabled(), users, limits, c.periodMs(), c.nextResetMs(now), now, c.onlyListed()));
        }
        return new Output(PaymentResult.OK, 0, false, List.of(), List.of(), List.of(), List.of(), List.of(), false, out);
    }

    private @Nullable QueuedPayment queued(int receiverAccount, long id) {
        ISyncServerBankAccount acc = getServerBankManager().getBankAccount(receiverAccount);
        return acc instanceof ServerBankAccount a ? a.getQueuedPayment(id) : null;
    }

    private Output list(ServerBankAccount account, ISyncServerBankManager manager) {
        int nr = account.getAccountNumber();
        List<Queued> incoming = new ArrayList<>();
        for (QueuedPayment p : account.getQueuedPayments())
            incoming.add(queuedOf(p, nr, account.getAccountName(), manager));
        List<Queued> outgoing = new ArrayList<>();
        // ponytail: scans every account for entries this account sent (queues live on the receiver); fine up to a few
        // thousand accounts per LIST. Index sender -> (receiver, id) on the master if it ever shows in a profile.
        if (manager instanceof ServerBankManager sbm) {
            for (int other : sbm.getAllAccountNumbers()) {
                if (other == nr || !(manager.getBankAccount(other) instanceof ServerBankAccount rec)) continue;
                for (QueuedPayment p : rec.getQueuedPayments())
                    if (p.senderAccountNr() == nr)
                        outgoing.add(queuedOf(p, other, rec.getAccountName(), manager));
            }
        }
        List<Order> orders = new ArrayList<>();
        for (StandingOrder o : account.getStandingOrders())
            orders.add(new Order(o.id(), o.targetAccountNr(), nameOf(manager, o.targetAccountNr()), o.itemID(),
                    o.amount(), o.intervalTicks(), o.remainingRuns(), o.paused(), o.missedCount()));
        return new Output(PaymentResult.OK, 0, account.isAutoAccept(), incoming, outgoing, orders, List.of(), List.of(), false);
    }

    private static Queued queuedOf(QueuedPayment p, int receiverNr, String receiverName, ISyncServerBankManager manager) {
        return new Queued(p.id(), receiverNr, receiverName, p.senderAccountNr(), nameOf(manager, p.senderAccountNr()),
                p.itemID(), p.amount(), p.createdAtMillis(), p.sourceOrderId());
    }

    /** BS-340: accounts whose name, number or a member's name contains {@code text}; see {@link Op#SEARCH_ACCOUNTS}. */
    static Output searchAccounts(String rawText, ISyncServerBankManager manager) {
        String text = rawText == null ? "" : rawText.trim();
        if (text.length() > MAX_RESOLVE_TEXT) text = text.substring(0, MAX_RESOLVE_TEXT);
        String q = text.toLowerCase(java.util.Locale.ROOT);
        List<AccountRef> hits = new ArrayList<>();
        for (IServerBankAccount acc : manager.getAllBankAccounts()) {
            boolean match = acc.getAccountName().toLowerCase(java.util.Locale.ROOT).contains(q)
                    || String.valueOf(acc.getAccountNumber()).contains(q);
            if (!match) {
                for (net.kroia.banksystem.banking.clientdata.BankUserData u : acc.getUserData())
                    if (u.userName.toLowerCase(java.util.Locale.ROOT).contains(q)) { match = true; break; }
            }
            if (!match) {
                net.kroia.banksystem.banking.User owner = acc.getPersonalBankOwner();
                match = owner != null && owner.getName().toLowerCase(java.util.Locale.ROOT).contains(q);
            }
            if (match) hits.add(new AccountRef(acc.getAccountNumber(), acc.getAccountName()));
        }
        hits.sort(java.util.Comparator.comparing(AccountRef::name, String.CASE_INSENSITIVE_ORDER)
                .thenComparingInt(AccountRef::accountNr));
        boolean more = hits.size() > MAX_SEARCH_RESULTS;
        List<AccountRef> page = more ? new ArrayList<>(hits.subList(0, MAX_SEARCH_RESULTS)) : hits;
        return new Output(PaymentResult.OK, 0, false, List.of(), List.of(), List.of(), page, List.of(), more);
    }

    private Output resolve(Input in, ISyncServerBankManager manager) {
        if (in.op() == Op.SEARCH_ACCOUNTS) return searchAccounts(in.text(), manager);
        List<AccountRef> out = new ArrayList<>();
        String text = in.text() == null ? "" : in.text().trim();
        if (text.length() > MAX_RESOLVE_TEXT) text = text.substring(0, MAX_RESOLVE_TEXT);
        switch (in.op()) {
            case RESOLVE: {
                ISyncServerBankAccount acc = null;
                try {
                    acc = manager.getBankAccount(Integer.parseInt(text));
                } catch (NumberFormatException ignored) {
                    // not a number: exact name
                }
                if (acc == null && !text.isEmpty()) acc = manager.getBankAccountByName(text);
                if (acc != null) out.add(new AccountRef(acc.getAccountNumber(), acc.getAccountName()));
                break;
            }
            case RESOLVE_PLAYER: {
                int nr = text.isEmpty() ? ServerBankAccount.INVALID_ACCOUNT_NUMBER : manager.getPersonalBankAccountNr(text);
                if (nr != ServerBankAccount.INVALID_ACCOUNT_NUMBER) out.add(new AccountRef(nr, nameOf(manager, nr)));
                break;
            }
            default: { // LIST_COMPANIES
                CompanyManager companies = CompanyManager.get();
                if (companies != null)
                    for (Company c : companies.getAll()) out.add(new AccountRef(c.getBankAccountNr(), c.getName()));
            }
        }
        return new Output(PaymentResult.OK, 0, false, List.of(), List.of(), List.of(), out, List.of(), false);
    }

    private CompletableFuture<Output> history(Input in, ISyncServerBankManager manager) {
        TransactionLogManager ledger = BACKEND_INSTANCES.TRANSACTION_LOG_MANAGER;
        if (ledger == null) return done(PaymentResult.FAILED);
        int limit = Math.min(MAX_HISTORY_PAGE, Math.max(1, in.limit()));
        // the account names are read on the server thread (the account map is not thread safe)
        net.minecraft.server.MinecraftServer server = net.kroia.modutilities.UtilitiesPlatform.getServer();
        java.util.concurrent.Executor serverThread = server != null ? server : Runnable::run;
        return ledger.getPage(in.accountNr(), LedgerType.TRANSFER.code(), 0, Math.max(0, in.offset()), limit + 1)
                .thenApplyAsync(rows -> {
                    List<HistoryRow> out = new ArrayList<>(Math.min(rows.size(), limit));
                    for (int i = 0; i < rows.size() && i < limit; i++) {
                        TransactionLogRecord r = rows.get(i);
                        int other = r.otherAccount() == null ? ServerBankAccount.INVALID_ACCOUNT_NUMBER : r.otherAccount();
                        out.add(new HistoryRow(r.time(), r.itemId(), r.amount(), other,
                                other == ServerBankAccount.INVALID_ACCOUNT_NUMBER ? "" : nameOf(manager, other),
                                r.actorName() != null ? r.actorName() : "", r.note() == null ? "" : r.note()));
                    }
                    return new Output(PaymentResult.OK, 0, false, List.of(), List.of(), List.of(), List.of(), out,
                            rows.size() > limit);
                }, serverThread)
                .exceptionally(t -> Output.of(PaymentResult.FAILED));
    }

    private static String nameOf(ISyncServerBankManager manager, int accountNr) {
        ISyncServerBankAccount a = manager.getBankAccount(accountNr);
        return a == null ? "" : a.getAccountName();
    }

    private static CompletableFuture<Output> done(PaymentResult r) {
        return CompletableFuture.completedFuture(Output.of(r));
    }

    private static CompletableFuture<Output> done(Output o) {
        return CompletableFuture.completedFuture(o);
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, Input input) {
        Input.CODEC.encode(buf, input);
    }

    @Override
    public Input decodeInput(RegistryFriendlyByteBuf buf) {
        return Input.CODEC.decode(buf);
    }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, Output o) {
        ByteBufCodecs.VAR_INT.encode(buf, o.result.ordinal());
        ByteBufCodecs.VAR_LONG.encode(buf, o.id);
        ByteBufCodecs.BOOL.encode(buf, o.autoAccept);
        ExtraCodecUtils.listStreamCodec(Queued.CODEC).encode(buf, o.incoming);
        ExtraCodecUtils.listStreamCodec(Queued.CODEC).encode(buf, o.outgoing);
        ExtraCodecUtils.listStreamCodec(Order.CODEC).encode(buf, o.orders);
        ExtraCodecUtils.listStreamCodec(AccountRef.CODEC).encode(buf, o.accounts);
        ExtraCodecUtils.listStreamCodec(HistoryRow.CODEC).encode(buf, o.history);
        ByteBufCodecs.BOOL.encode(buf, o.hasMore);
        ExtraCodecUtils.listStreamCodec(CardView.CODEC).encode(buf, o.cards);
    }

    @Override
    public Output decodeOutput(RegistryFriendlyByteBuf buf) {
        int ord = ByteBufCodecs.VAR_INT.decode(buf);
        PaymentResult result = ord >= 0 && ord < PaymentResult.values().length ? PaymentResult.values()[ord] : PaymentResult.FAILED;
        return new Output(result, ByteBufCodecs.VAR_LONG.decode(buf), ByteBufCodecs.BOOL.decode(buf),
                ExtraCodecUtils.listStreamCodec(Queued.CODEC).decode(buf),
                ExtraCodecUtils.listStreamCodec(Queued.CODEC).decode(buf),
                ExtraCodecUtils.listStreamCodec(Order.CODEC).decode(buf),
                ExtraCodecUtils.listStreamCodec(AccountRef.CODEC).decode(buf),
                ExtraCodecUtils.listStreamCodec(HistoryRow.CODEC).decode(buf),
                ByteBufCodecs.BOOL.decode(buf),
                ExtraCodecUtils.listStreamCodec(CardView.CODEC).decode(buf));
    }
}
