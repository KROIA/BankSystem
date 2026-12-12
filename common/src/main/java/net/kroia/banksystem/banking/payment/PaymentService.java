package net.kroia.banksystem.banking.payment;

import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bank.BankStatus;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.api.bankmanager.ISyncServerBankManager;
import net.kroia.banksystem.api.ledger.LedgerType;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.bank.ServerBank;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.banking.ledger.AccountFreeze;
import net.kroia.banksystem.banking.ledger.TransactionLedger;
import net.kroia.banksystem.util.ItemID;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * BS-329: master-only payment logic. One send function serves {@code /money send}, the GUI requests and
 * standing orders. Player-initiated payments respect the receiving account's auto-accept flag: off = the
 * payment waits in the recipient's queue with its amount reserved (locked) on the sender, until the
 * recipient accepts it, denies it, or the sender cancels it. System payouts do not use this class.
 * <p>
 * All amounts are raw fixed-point (x100). Permissions are checked here for player calls; the request
 * layer only has to resolve the player. Call on the server thread, master only.
 */
public final class PaymentService {

    private static BankSystemModBackend.Instances BACKEND_INSTANCES;
    /** Last tick seen by {@link #tick}; base for new standing orders. */
    private static long lastTick = 0;
    /** payoutTickCounter restarts at 0 on every start: the next tick re-bases all standing orders. */
    private static boolean needsRebase = true;

    private PaymentService() {}

    public static void setBackend(BankSystemModBackend.Instances backend) {
        BACKEND_INSTANCES = backend;
    }

    /** Call when the master (re)starts and its tick counter resets to 0. */
    public static void onMasterStart() {
        needsRebase = true;
        lastTick = 0;
    }

    public static long getLastTick() {
        return lastTick;
    }

    // ------------------------------------------------------------------ send / queue

    /**
     * Player-initiated payment. Needs WITHDRAW on {@code fromAccount}. Refuses (nothing changes) on a frozen
     * account, an item not allowed for the recipient, a full recipient queue or too little free balance.
     * Pays at once if the recipient has auto-accept on, else queues it.
     *
     * @return PAID, QUEUED, or the refusal reason
     */
    public static PaymentResult send(UUID actor, int fromAccount, int toAccount, ItemID item, long amount) {
        return send(actor, true, fromAccount, toAccount, item, amount, QueuedPayment.NO_ORDER);
    }

    private static PaymentResult send(@Nullable UUID actor, boolean checkPermission, int fromAccount, int toAccount,
                                      ItemID item, long amount, long sourceOrderId) {
        ISyncServerBankManager manager = manager();
        ServerBankAccount from = account(fromAccount);
        ServerBankAccount to = account(toAccount);
        if (manager == null || from == null) return PaymentResult.NO_SENDER_ACCOUNT;
        if (to == null) return PaymentResult.NO_TARGET_ACCOUNT;
        if (fromAccount == toAccount) return PaymentResult.SAME_ACCOUNT;
        if (amount <= 0) return PaymentResult.INVALID_AMOUNT;
        if (checkPermission && (actor == null || !from.hasPermission(actor, BankPermission.WITHDRAW)))
            return PaymentResult.NO_PERMISSION;
        UUID notify = checkPermission ? actor : null; // a standing-order run must not spam its creator
        if (AccountFreeze.blocks(fromAccount, LedgerType.TRANSFER, notify)
                || AccountFreeze.blocks(toAccount, LedgerType.TRANSFER, notify))
            return PaymentResult.FROZEN;
        if (!manager.isItemIDAllowed(item)) return PaymentResult.ITEM_NOT_ALLOWED;
        ServerBank fromBank = from.getBank(item);
        if (fromBank == null || fromBank.getBalance() < amount) return PaymentResult.NOT_ENOUGH_FUNDS;

        if (to.isAutoAccept()) {
            ServerBank toBank = to.getOrCreateBank(item);
            if (toBank == null) return PaymentResult.ITEM_NOT_ALLOWED;
            String note = sourceOrderId == QueuedPayment.NO_ORDER ? null : "standing order " + sourceOrderId;
            BankStatus status = move(actor, note, () -> fromBank.transfer(amount, toBank));
            return statusToResult(status, PaymentResult.PAID);
        }
        if (to.getQueuedPayments().size() >= BACKEND_INSTANCES.SERVER_SETTINGS.PLAYER.PAYMENT_QUEUE_LIMIT.get())
            return PaymentResult.QUEUE_FULL;
        BankStatus status = fromBank.lockAmount(amount); // reserve; total balance unchanged, so no ledger row
        if (status != BankStatus.SUCCESS) return statusToResult(status, PaymentResult.QUEUED);
        to.addQueuedPayment(new QueuedPayment(to.allocatePaymentId(), fromAccount, item, amount,
                System.currentTimeMillis(), sourceOrderId));
        return PaymentResult.QUEUED;
    }

    /** DEPOSIT on the receiving account. Refused (stays queued) if either account is frozen. */
    public static PaymentResult accept(UUID actor, int receiverAccount, long paymentId) {
        ServerBankAccount to = account(receiverAccount);
        if (to == null) return PaymentResult.NO_TARGET_ACCOUNT;
        if (!to.hasPermission(actor, BankPermission.DEPOSIT)) return PaymentResult.NO_PERMISSION;
        QueuedPayment p = to.getQueuedPayment(paymentId);
        if (p == null) return PaymentResult.NOT_FOUND;
        ServerBankAccount from = account(p.senderAccountNr());
        if (from == null) { // cannot happen (deletion cancels), but never leave a dead entry
            to.removeQueuedPayment(paymentId);
            return PaymentResult.RESERVE_LOST;
        }
        if (AccountFreeze.blocks(receiverAccount, LedgerType.TRANSFER, actor)
                || AccountFreeze.blocks(p.senderAccountNr(), LedgerType.TRANSFER, actor))
            return PaymentResult.FROZEN;
        ServerBank fromBank = from.getBank(p.itemID());
        if (fromBank == null || fromBank.getLockedBalance() < p.amount()) {
            to.removeQueuedPayment(paymentId); // the reserve is gone (admin edit): the entry can never be paid
            return PaymentResult.RESERVE_LOST;
        }
        ServerBank toBank = to.getOrCreateBank(p.itemID());
        if (toBank == null) return PaymentResult.ITEM_NOT_ALLOWED; // item disallowed since; receiver can still deny
        BankStatus status = move(actor, "payment accepted", () -> fromBank.transferFromLocked(p.amount(), toBank));
        if (status != BankStatus.SUCCESS) return statusToResult(status, PaymentResult.OK);
        to.removeQueuedPayment(paymentId);
        return PaymentResult.OK;
    }

    /** DEPOSIT on the receiving account. Releases the reserve to the sender. */
    public static PaymentResult deny(UUID actor, int receiverAccount, long paymentId) {
        ServerBankAccount to = account(receiverAccount);
        if (to == null) return PaymentResult.NO_TARGET_ACCOUNT;
        if (!to.hasPermission(actor, BankPermission.DEPOSIT)) return PaymentResult.NO_PERMISSION;
        return release(to, paymentId) ? PaymentResult.OK : PaymentResult.NOT_FOUND;
    }

    /** WITHDRAW on the sending account of the queued payment. Releases the reserve. */
    public static PaymentResult cancel(UUID actor, int receiverAccount, long paymentId) {
        ServerBankAccount to = account(receiverAccount);
        if (to == null) return PaymentResult.NO_TARGET_ACCOUNT;
        QueuedPayment p = to.getQueuedPayment(paymentId);
        if (p == null) return PaymentResult.NOT_FOUND;
        ServerBankAccount from = account(p.senderAccountNr());
        if (from != null && !from.hasPermission(actor, BankPermission.WITHDRAW)) return PaymentResult.NO_PERMISSION;
        return release(to, paymentId) ? PaymentResult.OK : PaymentResult.NOT_FOUND;
    }

    /** Removes the entry and unlocks the sender's reserve. No permission or ledger work (no balance change). */
    private static boolean release(ServerBankAccount receiver, long paymentId) {
        QueuedPayment p = receiver.removeQueuedPayment(paymentId);
        if (p == null) return false;
        ServerBankAccount from = account(p.senderAccountNr());
        ServerBank bank = from == null ? null : from.getBank(p.itemID());
        if (bank != null)
            bank.unlockAmount(Math.min(p.amount(), bank.getLockedBalance()));
        return true;
    }

    /**
     * Admin reset of a locked balance (UpdateBankAccountRequest): cancels every queued payment this account
     * sent of {@code item}, so unlockAll leaves no orphan entry behind.
     *
     * @return number cancelled
     */
    public static int cancelOutgoing(int senderAccount, ItemID item) {
        int n = 0;
        for (ServerBankAccount receiver : allAccounts())
            for (QueuedPayment p : receiver.getQueuedPayments())
                if (p.senderAccountNr() == senderAccount && p.itemID().equals(item) && release(receiver, p.id())) n++;
        return n;
    }

    /**
     * Account deletion (called before the account is removed): queued payments to or from it are cancelled
     * and the reserve released to the sender; standing orders from or to it are removed.
     */
    public static void onAccountRemoving(int accountNr) {
        for (ServerBankAccount acc : allAccounts()) {
            for (QueuedPayment p : acc.getQueuedPayments())
                if (acc.getAccountNumber() == accountNr || p.senderAccountNr() == accountNr) release(acc, p.id());
            for (StandingOrder o : acc.getStandingOrders())
                if (acc.getAccountNumber() == accountNr || o.targetAccountNr() == accountNr) acc.removeStandingOrder(o.id());
        }
    }

    // ------------------------------------------------------------------ standing orders

    /** @param id the new order's id, 0 if {@code result} is not OK */
    public record OrderCreated(PaymentResult result, long id) {}

    /** WITHDRAW on {@code fromAccount}. {@code runs}: -1 = forever, else >= 1. Interval at least 20 ticks. */
    public static OrderCreated createOrder(UUID actor, int fromAccount, int toAccount, ItemID item, long amount,
                                           long intervalTicks, int runs) {
        PaymentResult check = checkOrder(actor, fromAccount, toAccount, item, amount, intervalTicks, runs);
        if (check != PaymentResult.OK) return new OrderCreated(check, 0);
        ServerBankAccount from = account(fromAccount);
        long id = from.allocatePaymentId();
        from.addStandingOrder(new StandingOrder(id, toAccount, item, amount, intervalTicks, runs,
                lastTick + intervalTicks, false, actor, 0));
        return new OrderCreated(PaymentResult.OK, id);
    }

    /** Replaces target, item, amount, interval and run count; keeps id, creator, paused flag; next run restarts. */
    public static PaymentResult editOrder(UUID actor, int fromAccount, long orderId, int toAccount, ItemID item,
                                          long amount, long intervalTicks, int runs) {
        PaymentResult check = checkOrder(actor, fromAccount, toAccount, item, amount, intervalTicks, runs);
        if (check != PaymentResult.OK) return check;
        ServerBankAccount from = account(fromAccount);
        StandingOrder old = from.getStandingOrder(orderId);
        if (old == null) return PaymentResult.NOT_FOUND;
        from.replaceStandingOrder(new StandingOrder(orderId, toAccount, item, amount, intervalTicks, runs,
                lastTick + intervalTicks, old.paused(), old.creator(), old.missedCount()));
        return PaymentResult.OK;
    }

    public static PaymentResult setOrderPaused(UUID actor, int fromAccount, long orderId, boolean paused) {
        ServerBankAccount from = account(fromAccount);
        if (from == null) return PaymentResult.NO_SENDER_ACCOUNT;
        if (!from.hasPermission(actor, BankPermission.WITHDRAW)) return PaymentResult.NO_PERMISSION;
        StandingOrder o = from.getStandingOrder(orderId);
        if (o == null) return PaymentResult.NOT_FOUND;
        from.replaceStandingOrder(o.withPaused(paused).withNextRunTick(lastTick + o.intervalTicks()));
        return PaymentResult.OK;
    }

    public static PaymentResult deleteOrder(UUID actor, int fromAccount, long orderId) {
        ServerBankAccount from = account(fromAccount);
        if (from == null) return PaymentResult.NO_SENDER_ACCOUNT;
        if (!from.hasPermission(actor, BankPermission.WITHDRAW)) return PaymentResult.NO_PERMISSION;
        return from.removeStandingOrder(orderId) != null ? PaymentResult.OK : PaymentResult.NOT_FOUND;
    }

    private static PaymentResult checkOrder(UUID actor, int fromAccount, int toAccount, ItemID item, long amount,
                                            long intervalTicks, int runs) {
        ISyncServerBankManager manager = manager();
        ServerBankAccount from = account(fromAccount);
        if (manager == null || from == null) return PaymentResult.NO_SENDER_ACCOUNT;
        if (account(toAccount) == null) return PaymentResult.NO_TARGET_ACCOUNT;
        if (fromAccount == toAccount) return PaymentResult.SAME_ACCOUNT;
        if (!from.hasPermission(actor, BankPermission.WITHDRAW)) return PaymentResult.NO_PERMISSION;
        if (amount <= 0) return PaymentResult.INVALID_AMOUNT;
        if (intervalTicks < 20 || (runs != StandingOrder.FOREVER && runs < 1)) return PaymentResult.INVALID_ORDER;
        if (!manager.isItemIDAllowed(item)) return PaymentResult.ITEM_NOT_ALLOWED;
        return PaymentResult.OK;
    }

    // ------------------------------------------------------------------ tick

    /** Called from {@code BankSystemModBackend.onServerTick} next to the payout tick (master only). */
    public static void tick(long nowTick) {
        if (BACKEND_INSTANCES == null || BACKEND_INSTANCES.isSlaveServer || manager() == null) return;
        if (needsRebase) {
            needsRebase = false;
            for (ServerBankAccount acc : allAccounts())
                for (StandingOrder o : acc.getStandingOrders())
                    acc.replaceStandingOrder(o.withNextRunTick(nowTick + o.intervalTicks())); // like Company.renormalizeSchedulesAfterLoad
        }
        lastTick = nowTick;
        runDue(nowTick);
    }

    /**
     * Runs every due, unpaused order once. A run that cannot be paid (funds, frozen, full queue, item
     * disallowed, ...) is missed: missedCount++, the run count is not used up, next try one interval later.
     * A paid or queued run uses one of the remaining runs; at 0 the order is removed.
     */
    public static void runDue(long nowTick) {
        // ponytail: scans every account each call (every 20 ticks); index accounts with orders if that ever shows in a profile
        for (ServerBankAccount acc : allAccounts()) {
            for (StandingOrder o : acc.getStandingOrders()) {
                if (o.paused() || o.nextRunTick() > nowTick) continue;
                PaymentResult r = send(o.creator(), false, acc.getAccountNumber(), o.targetAccountNr(), o.itemID(),
                        o.amount(), o.id());
                StandingOrder next = o.withNextRunTick(nowTick + o.intervalTicks());
                if (r == PaymentResult.PAID || r == PaymentResult.QUEUED) {
                    if (o.remainingRuns() == 1) {
                        acc.removeStandingOrder(o.id());
                        continue;
                    }
                    if (o.remainingRuns() > 1) next = next.withRemainingRuns(o.remainingRuns() - 1);
                } else {
                    next = next.withMissedCount(o.missedCount() + 1);
                    BACKEND_INSTANCES.LOGGER.debug("[PaymentService] standing order " + o.id() + " of account "
                            + acc.getAccountNumber() + " missed a run: " + r);
                }
                acc.replaceStandingOrder(next);
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private static BankStatus move(@Nullable UUID actor, @Nullable String note, java.util.function.Supplier<BankStatus> body) {
        return TransactionLedger.withActor(TransactionLedger.player(actor),
                () -> TransactionLedger.tagged(LedgerType.TRANSFER, actor, note, body));
    }

    private static PaymentResult statusToResult(BankStatus status, PaymentResult success) {
        return switch (status) {
            case SUCCESS -> success;
            case FAILED_NOT_ENOUGH_FUNDS -> PaymentResult.NOT_ENOUGH_FUNDS;
            case FAILED_ACCOUNT_FROZEN -> PaymentResult.FROZEN;
            default -> PaymentResult.FAILED;
        };
    }

    private static @Nullable ISyncServerBankManager manager() {
        if (BACKEND_INSTANCES == null || BACKEND_INSTANCES.isSlaveServer || BACKEND_INSTANCES.SERVER_BANK_MANAGER == null)
            return null;
        return BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
    }

    private static @Nullable ServerBankAccount account(int accountNr) {
        ISyncServerBankManager m = manager();
        IServerBankAccount a = m == null ? null : m.getBankAccount(accountNr);
        return a instanceof ServerBankAccount s ? s : null;
    }

    private static List<ServerBankAccount> allAccounts() {
        ISyncServerBankManager m = manager();
        if (!(m instanceof ServerBankManager sbm)) return List.of();
        List<ServerBankAccount> out = new java.util.ArrayList<>();
        for (int nr : sbm.getAllAccountNumbers()) {
            ServerBankAccount a = account(nr);
            if (a != null) out.add(a);
        }
        return out;
    }
}
