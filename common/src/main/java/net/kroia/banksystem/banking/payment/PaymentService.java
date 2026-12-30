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
import net.kroia.banksystem.banking.card.CardSpec;
import net.kroia.banksystem.banking.ledger.AccountFreeze;
import net.kroia.banksystem.banking.ledger.TransactionLedger;
import net.kroia.banksystem.minecraft.component.CardRef;
import net.kroia.banksystem.util.BankSystemTextMessages;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.banksystem.banking.company.CompanyManager;
import net.kroia.banksystem.util.MoneyFormat;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.function.LongSupplier;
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

    private PaymentService() {}

    public static void setBackend(BankSystemModBackend.Instances backend) {
        BACKEND_INSTANCES = backend;
    }

    /** Call when the master (re)starts and its tick counter resets to 0, before the accounts load. */
    public static void onMasterStart() {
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
        // BS-337: whoever can accept it hears about it, on every server
        notifyMembers(to, BankPermission.DEPOSIT, BankSystemTextMessages.getPaymentQueuedNotice(
                from.getAccountName(), to.getAccountName(), MoneyFormat.format(amount), net.kroia.banksystem.util.ItemDisplayName.of(item)));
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
        notifyMembers(from, BankPermission.WITHDRAW, BankSystemTextMessages.getPaymentAcceptedNotice(
                to.getAccountName(), MoneyFormat.format(p.amount()), net.kroia.banksystem.util.ItemDisplayName.of(p.itemID())));
        return PaymentResult.OK;
    }

    /** DEPOSIT on the receiving account. Releases the reserve to the sender. */
    public static PaymentResult deny(UUID actor, int receiverAccount, long paymentId) {
        ServerBankAccount to = account(receiverAccount);
        if (to == null) return PaymentResult.NO_TARGET_ACCOUNT;
        if (!to.hasPermission(actor, BankPermission.DEPOSIT)) return PaymentResult.NO_PERMISSION;
        QueuedPayment p = to.getQueuedPayment(paymentId);
        if (p == null || !release(to, paymentId)) return PaymentResult.NOT_FOUND;
        ServerBankAccount from = account(p.senderAccountNr());
        if (from != null)
            notifyMembers(from, BankPermission.WITHDRAW, BankSystemTextMessages.getPaymentDeniedNotice(
                    to.getAccountName(), MoneyFormat.format(p.amount()), net.kroia.banksystem.util.ItemDisplayName.of(p.itemID())));
        return PaymentResult.OK;
    }

    /** BS-337: chat line to every member of {@code account} holding {@code needed}, on whichever server they are. */
    private static void notifyMembers(ServerBankAccount account, BankPermission needed, String message) {
        for (net.kroia.banksystem.banking.clientdata.BankUserData u : account.getUserData())
            if ((u.permissions & needed.getValue()) != 0)
                net.kroia.banksystem.networking.multi_server.ClientConsoleMessagePacket.sendMessageFromMaster(u.userUUID, message);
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
     * Admin reset of a locked balance (UpdateBankAccountRequest) or a bank being closed (BS-371): cancels every
     * queued payment this account sent of {@code item}, so no orphan entry stays behind.
     *
     * @return number cancelled
     */
    public static int cancelOutgoing(int senderAccount, ItemID item) {
        int n = 0;
        ItemID bankItem = ItemIDManager.resolveAlias(item);
        for (ServerBankAccount receiver : allAccounts())
            for (QueuedPayment p : receiver.getQueuedPayments())
                if (p.senderAccountNr() == senderAccount && ItemIDManager.resolveAlias(p.itemID()).equals(bankItem) && release(receiver, p.id())) n++;
        return n;
    }

    /** @return raw amount of {@code item} the queued payments {@code senderAccount} sent hold in its locked balance. */
    public static long queuedOutgoing(int senderAccount, ItemID item) {
        long sum = 0;
        ItemID bankItem = ItemIDManager.resolveAlias(item);
        for (ServerBankAccount receiver : allAccounts())
            for (QueuedPayment p : receiver.getQueuedPayments())
                if (p.senderAccountNr() == senderAccount && ItemIDManager.resolveAlias(p.itemID()).equals(bankItem)) sum += p.amount();
        return sum;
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

    /** WITHDRAW on {@code fromAccount}. {@code runs}: -1 = forever, else >= 1. Interval 20 ticks to {@link CompanyManager#MAX_INTERVAL_TICKS}. */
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
        if (intervalTicks < 20 || intervalTicks > CompanyManager.MAX_INTERVAL_TICKS || (runs != StandingOrder.FOREVER && runs < 1)) return PaymentResult.INVALID_ORDER;
        if (!manager.isItemIDAllowed(item)) return PaymentResult.ITEM_NOT_ALLOWED;
        return PaymentResult.OK;
    }

    // ------------------------------------------------------------------ credit cards (BS-330)

    public static final int MAX_CARD_NAME = 32;
    public static final int MAX_CARD_USERS = 32;
    public static final int MAX_CARD_LIMITS = 32;

    /** Wall clock of the card period logic; tests replace it with {@link #setClock}. */
    private static LongSupplier clock = System::currentTimeMillis;

    /** Tests only. null = system clock again. */
    public static void setClock(@Nullable LongSupplier c) {
        clock = c == null ? System::currentTimeMillis : c;
    }

    public static long now() {
        return clock.getAsLong();
    }

    /** @param cardId the new card's id, 0 if {@code result} is not OK */
    public record CardCreated(PaymentResult result, int cardId) {}

    /**
     * Pays {@code amount} of {@code item} from the card's account to {@code receiverAcct} at once (a shop purchase
     * never waits in the auto-accept queue). Master only; the caller must have checked that {@code payer} really
     * holds the physical card ({@code ref} is read from the stack). Checked on every call, in this order: account and
     * card exist, card enabled, payer listed, payer still has WITHDRAW on the account (so is still a member), neither
     * account frozen, item has a limit entry (unless the card is not {@code onlyListed}), period reset (written back even if the charge is then refused),
     * used + amount within the limit, funds, receiver accepts the item. The used counter only grows after the move.
     *
     * @param detail optional text for the ledger note (e.g. the counter position), may be null
     * @return PAID or the refusal reason; nothing changed on a refusal except a due period reset
     */
    public static PaymentResult chargeCard(UUID payer, CardRef ref, int receiverAcct, ItemID item, long amount,
                                           @Nullable String detail) {
        ISyncServerBankManager manager = manager();
        ServerBankAccount from = ref == null ? null : account(ref.accountNr());
        ServerBankAccount to = account(receiverAcct);
        if (manager == null || from == null) return PaymentResult.NO_SENDER_ACCOUNT;
        if (to == null) return PaymentResult.NO_TARGET_ACCOUNT;
        if (from == to) return PaymentResult.SAME_ACCOUNT;
        if (amount <= 0) return PaymentResult.INVALID_AMOUNT;
        CardSpec spec = from.getCard(ref.cardId());
        if (spec == null) return PaymentResult.CARD_NOT_FOUND;
        if (!spec.enabled()) return PaymentResult.CARD_DISABLED;
        if (payer == null || !spec.isUser(payer)) return PaymentResult.CARD_NOT_USER;
        if (!from.hasPermission(payer, BankPermission.WITHDRAW)) return PaymentResult.NO_PERMISSION;
        if (AccountFreeze.blocks(ref.accountNr(), LedgerType.TRANSFER, payer)
                || AccountFreeze.blocks(receiverAcct, LedgerType.TRANSFER, payer))
            return PaymentResult.FROZEN;
        CardSpec due = spec.resetIfDue(now());
        if (due != spec) {
            from.replaceCard(due);
            spec = due;
        }
        CardSpec.ItemLimit limit = spec.getLimit(item);
        if (limit == null && spec.onlyListed()) return PaymentResult.CARD_ITEM_NOT_ALLOWED;
        if (limit != null && amount > limit.limit() - limit.used()) return PaymentResult.CARD_LIMIT; // unlisted on an open card: no limit
        if (!manager.isItemIDAllowed(item)) return PaymentResult.ITEM_NOT_ALLOWED;
        ServerBank fromBank = from.getBank(item);
        if (fromBank == null || fromBank.getBalance() < amount) return PaymentResult.NOT_ENOUGH_FUNDS;
        ServerBank toBank = to.getOrCreateBank(item);
        if (toBank == null) return PaymentResult.ITEM_NOT_ALLOWED;
        String note = "card " + ref.cardId() + (detail == null || detail.isEmpty() ? "" : " " + detail);
        BankStatus status = move(payer, note, () -> fromBank.transfer(amount, toBank));
        if (status != BankStatus.SUCCESS) return statusToResult(status, PaymentResult.PAID);
        if (limit != null) from.replaceCard(spec.withUsed(item, limit.used() + amount));
        return PaymentResult.PAID;
    }

    /**
     * Stamps a new card: MANAGE on the account or BankSystem admin. Users must be account members (WITHDRAW is
     * not needed now, it is checked at every charge). Limits: one entry per item, amount &gt; 0, item allowed.
     * Period anchor = now. The caller makes the physical card with the returned id.
     */
    public static CardCreated createCard(UUID actor, int accountNr, String name, int tint, List<UUID> users,
                                         List<CardSpec.ItemLimit> limits, long periodMs) {
        return createCard(actor, accountNr, name, tint, users, limits, periodMs, true);
    }

    public static CardCreated createCard(UUID actor, int accountNr, String name, int tint, List<UUID> users,
                                         List<CardSpec.ItemLimit> limits, long periodMs, boolean onlyListed) {
        return createCard(actor, accountNr, name, tint, users, limits, periodMs, onlyListed, true);
    }

    /** {@code adminBypass} false: a BankSystem admin needs MANAGE like everyone (the stamper allows the bypass in creative only). */
    public static CardCreated createCard(UUID actor, int accountNr, String name, int tint, List<UUID> users,
                                         List<CardSpec.ItemLimit> limits, long periodMs, boolean onlyListed, boolean adminBypass) {
        ServerBankAccount acc = account(accountNr);
        if (acc == null) return new CardCreated(PaymentResult.NO_SENDER_ACCOUNT, 0);
        if (!canManageCards(actor, acc, adminBypass)) return new CardCreated(PaymentResult.NO_PERMISSION, 0);
        PaymentResult check = checkCardSettings(acc, name, users, limits, periodMs, null);
        if (check != PaymentResult.OK) return new CardCreated(check, 0);
        int id = acc.allocateCardId();
        acc.addCard(CardSpec.create(id, name.trim(), tint & 0xFFFFFF, users, cleanLimits(limits, null), periodMs,
                now(), actor, onlyListed));
        return new CardCreated(PaymentResult.OK, id);
    }

    /**
     * Replaces name, tint, enabled, users, limits, period and onlyListed; same rights as {@link #createCard}. Used counters of
     * items that stay on the card are kept; the period anchor is kept (the reset grid only re-spaces).
     * BS-355: what is already on the card never blocks an edit: listed users who left the account are dropped (cards
     * saved before that was done on leaving), and a limit whose item is no longer allowed stays (it cannot be charged).
     * BS-361: {@code adminBypass} false (also for delete and reset): a BankSystem admin needs MANAGE like everyone; the
     * requests allow the bypass in creative only. The overloads without it allow it.
     */
    public static PaymentResult editCard(UUID actor, int accountNr, int cardId, String name, int tint, boolean enabled,
                                         List<UUID> users, List<CardSpec.ItemLimit> limits, long periodMs) {
        return editCard(actor, accountNr, cardId, name, tint, enabled, users, limits, periodMs, true);
    }

    public static PaymentResult editCard(UUID actor, int accountNr, int cardId, String name, int tint, boolean enabled,
                                         List<UUID> users, List<CardSpec.ItemLimit> limits, long periodMs, boolean onlyListed) {
        return editCard(actor, accountNr, cardId, name, tint, enabled, users, limits, periodMs, onlyListed, true);
    }

    public static PaymentResult editCard(UUID actor, int accountNr, int cardId, String name, int tint, boolean enabled,
                                         List<UUID> users, List<CardSpec.ItemLimit> limits, long periodMs, boolean onlyListed,
                                         boolean adminBypass) {
        ServerBankAccount acc = account(accountNr);
        if (acc == null) return PaymentResult.NO_SENDER_ACCOUNT;
        if (!canManageCards(actor, acc, adminBypass)) return PaymentResult.NO_PERMISSION;
        CardSpec spec = acc.getCard(cardId);
        if (spec == null) return PaymentResult.CARD_NOT_FOUND;
        if (users != null) {
            List<UUID> listed = spec.users();
            users = users.stream().filter(u -> u == null || acc.hasUser(u) || !listed.contains(u)).toList();
        }
        PaymentResult check = checkCardSettings(acc, name, users, limits, periodMs, spec);
        if (check != PaymentResult.OK) return check;
        spec = spec.resetIfDue(now()); // so the kept used counters are those of the current period
        acc.replaceCard(spec.withName(name.trim()).withTint(tint & 0xFFFFFF).withEnabled(enabled).withUsers(users)
                .withLimits(cleanLimits(limits, spec)).withPeriod(periodMs).withOnlyListed(onlyListed));
        return PaymentResult.OK;
    }

    /** Deleting kills every physical copy (they share the id). Same rights as {@link #createCard}. */
    public static PaymentResult deleteCard(UUID actor, int accountNr, int cardId) {
        return deleteCard(actor, accountNr, cardId, true);
    }

    public static PaymentResult deleteCard(UUID actor, int accountNr, int cardId, boolean adminBypass) {
        ServerBankAccount acc = account(accountNr);
        if (acc == null) return PaymentResult.NO_SENDER_ACCOUNT;
        if (!canManageCards(actor, acc, adminBypass)) return PaymentResult.NO_PERMISSION;
        return acc.removeCard(cardId) != null ? PaymentResult.OK : PaymentResult.CARD_NOT_FOUND;
    }

    /** Sets every used counter of the card to 0 now (the period grid is unchanged). Same rights as {@link #createCard}. */
    public static PaymentResult resetCardUsed(UUID actor, int accountNr, int cardId) {
        return resetCardUsed(actor, accountNr, cardId, true);
    }

    public static PaymentResult resetCardUsed(UUID actor, int accountNr, int cardId, boolean adminBypass) {
        ServerBankAccount acc = account(accountNr);
        if (acc == null) return PaymentResult.NO_SENDER_ACCOUNT;
        if (!canManageCards(actor, acc, adminBypass)) return PaymentResult.NO_PERMISSION;
        CardSpec spec = acc.getCard(cardId);
        if (spec == null) return PaymentResult.CARD_NOT_FOUND;
        List<CardSpec.ItemLimit> zero = new ArrayList<>();
        for (CardSpec.ItemLimit l : spec.limits()) zero.add(new CardSpec.ItemLimit(l.itemID(), l.limit(), 0L));
        acc.replaceCard(spec.withLimits(zero));
        return PaymentResult.OK;
    }

    /**
     * BS-330 C3: may {@code actor} stamp a physical copy of the existing card (MANAGE or BankSystem admin on its
     * account)? OK, or NO_SENDER_ACCOUNT / NO_PERMISSION / CARD_NOT_FOUND. Master only.
     */
    public static PaymentResult checkLinkCard(UUID actor, int accountNr, int cardId) {
        return checkLinkCard(actor, accountNr, cardId, true);
    }

    public static PaymentResult checkLinkCard(UUID actor, int accountNr, int cardId, boolean adminBypass) {
        ServerBankAccount acc = account(accountNr);
        if (acc == null) return PaymentResult.NO_SENDER_ACCOUNT;
        if (!canManageCards(actor, acc, adminBypass)) return PaymentResult.NO_PERMISSION;
        return acc.getCard(cardId) == null ? PaymentResult.CARD_NOT_FOUND : PaymentResult.OK;
    }

    private static boolean canManageCards(UUID actor, ServerBankAccount acc, boolean adminBypass) {
        ISyncServerBankManager m = manager();
        return actor != null && (acc.hasPermission(actor, BankPermission.MANAGE)
                || (adminBypass && m != null && m.isBanksystemAdmin(actor)));
    }

    /** @param old the card being edited (its own items need not be allowed any more), null for a new card */
    private static PaymentResult checkCardSettings(ServerBankAccount acc, String name, List<UUID> users,
                                                   List<CardSpec.ItemLimit> limits, long periodMs, @Nullable CardSpec old) {
        ISyncServerBankManager m = manager();
        if (m == null) return PaymentResult.FAILED;
        if (name == null || name.trim().length() > MAX_CARD_NAME || users == null || limits == null || periodMs < 0
                || users.size() > MAX_CARD_USERS || limits.size() > MAX_CARD_LIMITS
                || new HashSet<>(users).size() != users.size())
            return PaymentResult.CARD_INVALID;
        for (UUID u : users)
            if (u == null || !acc.hasUser(u)) return PaymentResult.CARD_INVALID;
        HashSet<ItemID> seen = new HashSet<>();
        for (CardSpec.ItemLimit l : limits)
            if (l.itemID() == null || l.limit() <= 0 || !seen.add(l.itemID())
                    || (!m.isItemIDAllowed(l.itemID()) && (old == null || old.getLimit(l.itemID()) == null)))
                return PaymentResult.CARD_INVALID;
        return PaymentResult.OK;
    }

    /** New limit list: used counters taken over from {@code old} for items that stay, else 0. */
    private static List<CardSpec.ItemLimit> cleanLimits(List<CardSpec.ItemLimit> limits, @Nullable CardSpec old) {
        List<CardSpec.ItemLimit> out = new ArrayList<>(limits.size());
        for (CardSpec.ItemLimit l : limits) {
            CardSpec.ItemLimit prev = old == null ? null : old.getLimit(l.itemID());
            out.add(new CardSpec.ItemLimit(l.itemID(), l.limit(), prev == null ? 0L : Math.min(prev.used(), l.limit())));
        }
        return out;
    }

    // ------------------------------------------------------------------ tick

    /** Called from {@code BankSystemModBackend.onServerTick} next to the payout tick (master only). */
    public static void tick(long nowTick) {
        if (BACKEND_INSTANCES == null || BACKEND_INSTANCES.isSlaveServer || manager() == null) return;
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
                () -> TransactionLedger.withTransferType(new TransactionLedger.Resolved(LedgerType.TRANSFER, note), // master: the tag is ignored, ServerBank.logTransferLedger reads this
                        () -> TransactionLedger.tagged(LedgerType.TRANSFER, actor, note, body)));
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
