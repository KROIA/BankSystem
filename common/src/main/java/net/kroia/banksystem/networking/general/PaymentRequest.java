package net.kroia.banksystem.networking.general;

import net.kroia.banksystem.api.bankaccount.ISyncServerBankAccount;
import net.kroia.banksystem.api.bankmanager.ISyncServerBankManager;
import net.kroia.banksystem.api.ledger.LedgerType;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.banking.clientdata.BankUserData;
import net.kroia.banksystem.banking.company.Company;
import net.kroia.banksystem.banking.company.CompanyManager;
import net.kroia.banksystem.banking.payment.PaymentResult;
import net.kroia.banksystem.banking.payment.PaymentService;
import net.kroia.banksystem.banking.payment.QueuedPayment;
import net.kroia.banksystem.banking.payment.StandingOrder;
import net.kroia.banksystem.data.table.TransactionLogManager;
import net.kroia.banksystem.data.table.record.TransactionLogRecord;
import net.kroia.banksystem.util.BankSystemGenericRequest;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.ServerPlayerUtilities;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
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
 *   <li>RESOLVE, RESOLVE_PLAYER, LIST_COMPANIES: refused from an untrusted slave (they would let it scan the
 *       account space); otherwise open to every player. They return only account number + name.</li>
 * </ul>
 * Field use of {@link Input} per op is documented on {@link Op}.
 */
public class PaymentRequest extends BankSystemGenericRequest<PaymentRequest.Input, PaymentRequest.Output> {

    public static final int MAX_HISTORY_PAGE = 100;
    public static final int MAX_RESOLVE_TEXT = 64;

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
        /** accountNr, offset, limit (max {@link #MAX_HISTORY_PAGE}). Fills history (TRANSFER rows, newest first) + hasMore. */
        HISTORY
    }

    public record Input(Op op, int accountNr, int targetNr, long id, ItemID item, long amount, long intervalTicks,
                        int runs, boolean flag, String text, int offset, int limit) {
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
                },
                buf -> {
                    int ord = ByteBufCodecs.VAR_INT.decode(buf);
                    Op op = ord >= 0 && ord < Op.values().length ? Op.values()[ord] : Op.LIST;
                    return new Input(op, ByteBufCodecs.INT.decode(buf), ByteBufCodecs.INT.decode(buf),
                            ByteBufCodecs.VAR_LONG.decode(buf), ItemID.STREAM_CODEC.decode(buf),
                            ByteBufCodecs.VAR_LONG.decode(buf), ByteBufCodecs.VAR_LONG.decode(buf),
                            ByteBufCodecs.INT.decode(buf), ByteBufCodecs.BOOL.decode(buf),
                            ByteBufCodecs.STRING_UTF8.decode(buf), ByteBufCodecs.VAR_INT.decode(buf),
                            ByteBufCodecs.VAR_INT.decode(buf));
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
     */
    public record Output(PaymentResult result, long id, boolean autoAccept, List<Queued> incoming,
                         List<Queued> outgoing, List<Order> orders, List<AccountRef> accounts,
                         List<HistoryRow> history, boolean hasMore) {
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
            case RESOLVE, RESOLVE_PLAYER, LIST_COMPANIES: {
                if (isBlockedForUntrustedSlave(slaveID)) return done(PaymentResult.NO_PERMISSION);
                return done(resolve(in, manager));
            }
            default: break;
        }
        // Mutations: untrusted slave refused, actor = the requesting player.
        if (isBlockedForUntrustedSlave(slaveID) || sender == null) return done(PaymentResult.NO_PERMISSION);
        return done(mutate(in, sender, manager));
    }

    private Output mutate(Input in, UUID actor, ISyncServerBankManager manager) {
        int from = in.accountNr();
        ItemID item = in.item() == null ? ItemID.INVALID_ID : in.item();
        switch (in.op()) {
            case SEND: {
                PaymentResult r = PaymentService.send(actor, from, in.targetNr(), item, in.amount());
                if (r == PaymentResult.QUEUED)
                    notifyMembers(in.targetNr(), BankPermission.DEPOSIT, "banksystem.payment.queued.notify",
                            nameOf(manager, from));
                return Output.of(r);
            }
            case ACCEPT:
                return Output.of(PaymentService.accept(actor, from, in.id()));
            case DENY: {
                QueuedPayment p = queued(from, in.id());
                PaymentResult r = PaymentService.deny(actor, from, in.id());
                if (r == PaymentResult.OK && p != null)
                    notifyMembers(p.senderAccountNr(), BankPermission.WITHDRAW, "banksystem.payment.denied.notify",
                            nameOf(manager, from));
                return Output.of(r);
            }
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
            default:
                return Output.of(PaymentResult.FAILED);
        }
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

    private Output resolve(Input in, ISyncServerBankManager manager) {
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
        return ledger.getPage(in.accountNr(), LedgerType.TRANSFER.code(), 0, Math.max(0, in.offset()), limit + 1)
                .thenApply(rows -> {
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
                })
                .exceptionally(t -> Output.of(PaymentResult.FAILED));
    }

    private static String nameOf(ISyncServerBankManager manager, int accountNr) {
        ISyncServerBankAccount a = manager.getBankAccount(accountNr);
        return a == null ? "" : a.getAccountName();
    }

    /** Tells the online members of {@code accountNr} holding {@code needed} (client-translated key, args %s %s). */
    private void notifyMembers(int accountNr, BankPermission needed, String key, String otherName) {
        ISyncServerBankAccount acc = getServerBankManager().getBankAccount(accountNr);
        if (acc == null) return;
        for (BankUserData u : acc.getUserData()) {
            if ((u.permissions & needed.getValue()) == 0) continue;
            ServerPlayer p = ServerPlayerUtilities.getOnlinePlayer(u.userUUID);
            if (p != null) p.sendSystemMessage(Component.translatable(key, otherName, acc.getAccountName()));
        }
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
                ByteBufCodecs.BOOL.decode(buf));
    }
}
