package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.api.bankmanager.IBankManager;
import net.kroia.banksystem.api.ledger.LedgerActor;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.banking.bank.ServerBank;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.banking.payment.PaymentResult;
import net.kroia.banksystem.banking.payment.PaymentService;
import net.kroia.banksystem.banking.payment.QueuedPayment;
import net.kroia.banksystem.banking.payment.StandingOrder;
import net.kroia.banksystem.data.table.TransactionLogManager;
import net.kroia.banksystem.data.table.record.TransactionLogRecord;
import net.kroia.banksystem.minecraft.command.ServerBankSystemCommandHandler;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.testing.LiveStateGuard;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * BS-329 P2: {@link PaymentService} on the master: queue / accept / deny / cancel, queue limit, frozen accounts,
 * disallowed items, system payouts, standing orders (runs, missed run), admin reset of a locked balance, account
 * deletion cleanup, the {@code /money send} path and ledger completeness of every move.
 * <p>
 * <b>Server type:</b> MASTER_ONLY. Accounts, users and the touched ledger rows are removed in teardown.
 */
public class PaymentServiceTests extends TestSuite {

    private static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-00000000b329");
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-00000000b32a");
    private static final UUID EVE = UUID.fromString("00000000-0000-0000-0000-00000000b32b");
    private static final long INTERVAL = 20L;

    private ServerBankManager manager;
    private TransactionLogManager ledger;
    private LiveStateGuard stateGuard;
    private final List<Integer> accounts = new ArrayList<>();
    /** Personal accounts used by the /money send test: no deletion (refused), only their ledger rows are cleaned. */
    private final List<Integer> personal = new ArrayList<>();
    private ItemID money;
    private ServerBankAccount a, b; // a: ALICE (all rights); b: BOB (all rights), EVE has DEPOSIT only on b
    private int limitBefore;

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.BANK_MANAGER;
    }

    @Override
    public void registerTests() {
        addTest("auto_accept_on_pays_at_once", this::autoAcceptOn);
        addTest("queue_then_accept", this::queueAccept);
        addTest("queue_then_deny", this::queueDeny);
        addTest("queue_then_cancel_by_sender", this::queueCancel);
        addTest("permissions_checked", this::permissions);
        addTest("queue_limit_refuses", this::queueLimit);
        addTest("frozen_refuses_send_and_accept", this::frozen);
        addTest("disallowed_item_refused_at_send", this::disallowedItem);
        addTest("not_enough_funds_refused", this::notEnoughFunds);
        addTest("system_payout_ignores_auto_accept", this::systemPayout);
        addTest("standing_order_runs_n_times", this::orderRuns);
        addTest("standing_order_missed_run", this::orderMissed);
        addTest("standing_order_pause_edit_delete", this::orderManage);
        addTest("admin_reset_cancels_queued_outgoing", this::adminReset);
        addTest("reserved_by_banksystem_counts_only_queued_payments", this::reservedByBankSystem);
        addTest("delete_recipient_cancels_payments_and_orders", this::deleteRecipient);
        addTest("delete_sender_cancels_payments", this::deleteSender);
        addTest("money_send_command_path", this::moneySend);
        addTest("resolved_payment_cannot_be_resolved_again", this::resolveTwice);
        addTest("closed_bank_never_pays_from_another_reserve", this::closedBankReserve);
        addTest("closing_a_bank_cancels_only_its_own_payments", this::closedBankOnlyOwn);
        addTest("overdue_standing_order_pays_once", this::overdueOrder);
    }

    @Override
    public void setup() {
        IBankManager bm = BankSystemMod.getAPI().getServerBankManager();
        if (bm == null || !(bm.getSync() instanceof ServerBankManager sbm)) return;
        manager = sbm;
        ledger = BankSystemModBackend.getTransactionLogManager();
        stateGuard = LiveStateGuard.capture(manager);
        limitBefore = BankSystemModBackend.getInstances_forTesting().SERVER_SETTINGS.PLAYER.PAYMENT_QUEUE_LIMIT.get();
        money = MoneyItem.getItemID();
        for (UUID u : List.of(ALICE, BOB, EVE))
            if (!manager.userExists(u)) manager.addUser(user(u));
    }

    @Override
    public void teardown() {
        try {
            if (manager == null) return;
            BankSystemModBackend.getInstances_forTesting().SERVER_SETTINGS.PLAYER.PAYMENT_QUEUE_LIMIT.set(limitBefore);
            for (int nr : accounts) manager.deleteBankAccount(nr);
            for (UUID u : List.of(ALICE, BOB, EVE)) manager.removeUser(u);
            deleteLedgerRows();
        } finally {
            accounts.clear();
            personal.clear();
            LiveStateGuard.restore(stateGuard);
            stateGuard = null;
        }
    }

    /** Fresh accounts a (ALICE) and b (BOB; EVE DEPOSIT only); a holds 10000 money. */
    private boolean fixture() {
        if (manager == null) return false;
        for (int nr : accounts) manager.deleteBankAccount(nr);
        accounts.clear();
        BankSystemModBackend.getInstances_forTesting().SERVER_SETTINGS.PLAYER.PAYMENT_QUEUE_LIMIT.set(20);
        a = newAccount("B329A", ALICE);
        b = newAccount("B329B", BOB);
        if (a == null || b == null) return false;
        b.addUser(user(EVE), BankPermission.DEPOSIT.getValue());
        b.setAutoAccept(true);
        return a.getOrCreateBank(money) != null && b.getOrCreateBank(money) != null && a.getBank(money).deposit(10_000L) == net.kroia.banksystem.api.bank.BankStatus.SUCCESS;
    }

    private ServerBankAccount newAccount(String name, UUID owner) {
        IServerBankAccount existing = manager.getBankAccountByName(name);
        if (existing != null) manager.deleteBankAccount(existing.getAccountNumber());
        if (!(manager.createBankAccount(name) instanceof ServerBankAccount acc)) return null;
        acc.addUser(user(owner), BankPermission.DEPOSIT.getValue() | BankPermission.WITHDRAW.getValue() | BankPermission.MANAGE.getValue());
        accounts.add(acc.getAccountNumber());
        return acc;
    }

    private static User user(UUID u) { return new User(u, "B329" + u.toString().substring(31)); }

    private long free(ServerBankAccount acc) { return acc.getBank(money).getBalance(); }
    private long locked(ServerBankAccount acc) { return acc.getBank(money).getLockedBalance(); }
    private long total(ServerBankAccount acc) { return acc.getBank(money).getTotalBalance(); }
    private PaymentResult send(long amount) {
        return PaymentService.send(ALICE, a.getAccountNumber(), b.getAccountNumber(), money, amount);
    }

    // ------------------------------------------------------------------ send / queue

    private TestResult autoAcceptOn() {
        if (!fixture()) return fail("fixture");
        long lastA = lastRowId(a.getAccountNumber());
        TestResult r = assertEquals("result", PaymentResult.PAID, send(300L));
        if (!r.passed()) return r;
        r = assertTrue("moved at once", free(a) == 9_700L && free(b) == 300L && b.getQueuedPayments().isEmpty());
        if (!r.passed()) return r;
        r = assertEquals("TRANSFER rows on the sender sum", -300L, transferSum(a.getAccountNumber(), lastA));
        if (!r.passed()) return r;
        return pass("paid at once");
    }

    private TestResult queueAccept() {
        if (!fixture()) return fail("fixture");
        b.setAutoAccept(false);
        long lastA = lastRowId(a.getAccountNumber()), lastB = lastRowId(b.getAccountNumber());
        TestResult r = assertEquals("result", PaymentResult.QUEUED, send(300L));
        if (!r.passed()) return r;
        r = assertTrue("reserved on sender, nothing moved", free(a) == 9_700L && locked(a) == 300L && total(a) == 10_000L && free(b) == 0L);
        if (!r.passed()) return r;
        r = assertEquals("queue entry", 1, b.getQueuedPayments().size());
        if (!r.passed()) return r;
        QueuedPayment p = b.getQueuedPayments().get(0);
        r = assertTrue("entry data", p.senderAccountNr() == a.getAccountNumber() && p.amount() == 300L && p.itemID().equals(money));
        if (!r.passed()) return r;
        r = assertEquals("no ledger row while queued", 0L, transferSum(a.getAccountNumber(), lastA) + transferSum(b.getAccountNumber(), lastB));
        if (!r.passed()) return r;
        r = assertEquals("accept", PaymentResult.OK, PaymentService.accept(BOB, b.getAccountNumber(), p.id()));
        if (!r.passed()) return r;
        r = assertTrue("paid from the reserve", locked(a) == 0L && total(a) == 9_700L && free(b) == 300L && b.getQueuedPayments().isEmpty());
        if (!r.passed()) return r;
        r = assertEquals("TRANSFER rows: sender", -300L, transferSum(a.getAccountNumber(), lastA));
        if (!r.passed()) return r;
        r = assertEquals("TRANSFER rows: receiver", 300L, transferSum(b.getAccountNumber(), lastB));
        if (!r.passed()) return r;
        r = assertTrue("accept row note", hasTransferNote(a.getAccountNumber(), lastA, "payment accepted"));
        if (!r.passed()) return r;
        return pass("queue then accept");
    }

    private TestResult queueDeny() {
        if (!fixture()) return fail("fixture");
        b.setAutoAccept(false);
        long lastA = lastRowId(a.getAccountNumber());
        send(300L);
        long id = b.getQueuedPayments().get(0).id();
        TestResult r = assertEquals("deny", PaymentResult.OK, PaymentService.deny(BOB, b.getAccountNumber(), id));
        if (!r.passed()) return r;
        r = assertTrue("reserve released", free(a) == 10_000L && locked(a) == 0L && free(b) == 0L && b.getQueuedPayments().isEmpty());
        if (!r.passed()) return r;
        r = assertEquals("deny again", PaymentResult.NOT_FOUND, PaymentService.deny(BOB, b.getAccountNumber(), id));
        if (!r.passed()) return r;
        r = assertEquals("no TRANSFER rows", 0L, transferSum(a.getAccountNumber(), lastA));
        if (!r.passed()) return r;
        return pass("queue then deny");
    }

    private TestResult queueCancel() {
        if (!fixture()) return fail("fixture");
        b.setAutoAccept(false);
        send(300L);
        long id = b.getQueuedPayments().get(0).id();
        TestResult r = assertEquals("receiver cannot cancel", PaymentResult.NO_PERMISSION, PaymentService.cancel(BOB, b.getAccountNumber(), id));
        if (!r.passed()) return r;
        r = assertEquals("cancel", PaymentResult.OK, PaymentService.cancel(ALICE, b.getAccountNumber(), id));
        if (!r.passed()) return r;
        r = assertTrue("reserve released", free(a) == 10_000L && locked(a) == 0L && b.getQueuedPayments().isEmpty());
        if (!r.passed()) return r;
        return pass("queue then cancel");
    }

    private TestResult permissions() {
        if (!fixture()) return fail("fixture");
        b.setAutoAccept(false);
        TestResult r = assertEquals("no WITHDRAW on sender", PaymentResult.NO_PERMISSION,
                PaymentService.send(EVE, a.getAccountNumber(), b.getAccountNumber(), money, 100L));
        if (!r.passed()) return r;
        send(100L);
        long id = b.getQueuedPayments().get(0).id();
        r = assertEquals("stranger cannot accept", PaymentResult.NO_PERMISSION, PaymentService.accept(ALICE, b.getAccountNumber(), id));
        if (!r.passed()) return r;
        r = assertEquals("DEPOSIT-only user can accept", PaymentResult.OK, PaymentService.accept(EVE, b.getAccountNumber(), id));
        if (!r.passed()) return r;
        r = assertEquals("order needs WITHDRAW", PaymentResult.NO_PERMISSION,
                PaymentService.createOrder(EVE, a.getAccountNumber(), b.getAccountNumber(), money, 100L, INTERVAL, 1).result());
        if (!r.passed()) return r;
        return pass("permissions");
    }

    private TestResult queueLimit() {
        if (!fixture()) return fail("fixture");
        b.setAutoAccept(false);
        BankSystemModBackend.getInstances_forTesting().SERVER_SETTINGS.PLAYER.PAYMENT_QUEUE_LIMIT.set(2);
        TestResult r = assertTrue("two fit", send(100L) == PaymentResult.QUEUED && send(100L) == PaymentResult.QUEUED);
        if (!r.passed()) return r;
        r = assertEquals("third refused", PaymentResult.QUEUE_FULL, send(100L));
        if (!r.passed()) return r;
        r = assertTrue("nothing reserved for the refused one", locked(a) == 200L && b.getQueuedPayments().size() == 2);
        if (!r.passed()) return r;
        return pass("queue limit");
    }

    private TestResult frozen() {
        if (!fixture()) return fail("fixture");
        b.setAutoAccept(false);
        send(100L);
        long id = b.getQueuedPayments().get(0).id();
        manager.setAccountFrozen(b.getAccountNumber(), true, LedgerActor.system());
        TestResult r = assertEquals("send to frozen", PaymentResult.FROZEN, send(100L));
        if (!r.passed()) return r;
        r = assertEquals("accept with frozen receiver", PaymentResult.FROZEN, PaymentService.accept(BOB, b.getAccountNumber(), id));
        if (!r.passed()) return r;
        r = assertTrue("still queued and reserved", b.getQueuedPayments().size() == 1 && locked(a) == 100L);
        if (!r.passed()) return r;
        manager.setAccountFrozen(b.getAccountNumber(), false, LedgerActor.system());
        manager.setAccountFrozen(a.getAccountNumber(), true, LedgerActor.system());
        r = assertEquals("send from frozen", PaymentResult.FROZEN, send(100L));
        if (!r.passed()) return r;
        r = assertEquals("accept with frozen sender", PaymentResult.FROZEN, PaymentService.accept(BOB, b.getAccountNumber(), id));
        if (!r.passed()) return r;
        manager.setAccountFrozen(a.getAccountNumber(), false, LedgerActor.system());
        r = assertEquals("accept after unfreeze", PaymentResult.OK, PaymentService.accept(BOB, b.getAccountNumber(), id));
        if (!r.passed()) return r;
        return pass("frozen");
    }

    private TestResult disallowedItem() {
        if (!fixture()) return fail("fixture");
        ItemID item = ItemIDManager.registerItemStackServerSide_direct(Items.COPPER_INGOT.getDefaultInstance());
        if (!manager.isItemIDAllowed(item)) manager.allowItemID(item);
        a.getOrCreateBank(item).deposit(500L);
        manager.disallowItemID(item);
        if (manager.isItemIDAllowed(item)) return fail("precondition: item still allowed (ALLOW_ALL_ITEMS on?)");
        TestResult r = assertEquals("refused at send time", PaymentResult.ITEM_NOT_ALLOWED,
                PaymentService.send(ALICE, a.getAccountNumber(), b.getAccountNumber(), item, 100L));
        if (!r.passed()) return r;
        r = assertEquals("order refused too", PaymentResult.ITEM_NOT_ALLOWED,
                PaymentService.createOrder(ALICE, a.getAccountNumber(), b.getAccountNumber(), item, 100L, INTERVAL, 1).result());
        if (!r.passed()) return r;
        return pass("disallowed item");
    }

    private TestResult notEnoughFunds() {
        if (!fixture()) return fail("fixture");
        b.setAutoAccept(false);
        TestResult r = assertEquals("more than free", PaymentResult.NOT_ENOUGH_FUNDS, send(10_001L));
        if (!r.passed()) return r;
        r = assertEquals("zero", PaymentResult.INVALID_AMOUNT, send(0L));
        if (!r.passed()) return r;
        r = assertEquals("same account", PaymentResult.SAME_ACCOUNT,
                PaymentService.send(ALICE, a.getAccountNumber(), a.getAccountNumber(), money, 1L));
        if (!r.passed()) return r;
        r = assertTrue("nothing changed", locked(a) == 0L && b.getQueuedPayments().isEmpty());
        if (!r.passed()) return r;
        return pass("not enough funds");
    }

    private TestResult systemPayout() {
        if (!fixture()) return fail("fixture");
        b.setAutoAccept(false);
        // PayoutExecutor / market payouts move money with a plain bank transfer: they never touch the service.
        net.kroia.banksystem.api.bank.BankStatus s = a.getBank(money).transfer(400L, b.getBank(money));
        TestResult r = assertTrue("arrived directly", s == net.kroia.banksystem.api.bank.BankStatus.SUCCESS && free(b) == 400L && b.getQueuedPayments().isEmpty());
        if (!r.passed()) return r;
        return pass("system payout ignores auto-accept");
    }

    // ------------------------------------------------------------------ standing orders

    private TestResult orderRuns() {
        if (!fixture()) return fail("fixture");
        PaymentService.OrderCreated c = PaymentService.createOrder(ALICE, a.getAccountNumber(), b.getAccountNumber(), money, 100L, INTERVAL, 2);
        TestResult r = assertEquals("created", PaymentResult.OK, c.result());
        if (!r.passed()) return r;
        long base = PaymentService.getLastTick();
        long lastRowA = lastRowId(a.getAccountNumber());
        PaymentService.runDue(base + INTERVAL - 1);
        r = assertEquals("not due yet", 0L, free(b));
        if (!r.passed()) return r;
        PaymentService.runDue(base + INTERVAL);
        r = assertTrue("run 1", free(b) == 100L && a.getStandingOrder(c.id()).remainingRuns() == 1);
        if (!r.passed()) return r;
        r = assertTrue("run 1 row note", hasTransferNote(a.getAccountNumber(), lastRowA, "standing order " + c.id()));
        if (!r.passed()) return r;
        PaymentService.runDue(base + 2 * INTERVAL);
        r = assertTrue("run 2 pays and the order is removed", free(b) == 200L && a.getStandingOrder(c.id()) == null);
        if (!r.passed()) return r;
        PaymentService.runDue(base + 3 * INTERVAL);
        r = assertEquals("no run 3", 200L, free(b));
        if (!r.passed()) return r;

        // forever: stays, count stays -1; queued runs reserve on the sender
        b.setAutoAccept(false);
        c = PaymentService.createOrder(ALICE, a.getAccountNumber(), b.getAccountNumber(), money, 100L, INTERVAL, StandingOrder.FOREVER);
        base = PaymentService.getLastTick();
        PaymentService.runDue(base + INTERVAL);
        r = assertTrue("forever order queues (auto-accept off)", b.getQueuedPayments().size() == 1
                && b.getQueuedPayments().get(0).sourceOrderId() == c.id() && locked(a) == 100L
                && a.getStandingOrder(c.id()).remainingRuns() == StandingOrder.FOREVER);
        if (!r.passed()) return r;
        return pass("standing order runs");
    }

    private TestResult orderMissed() {
        if (!fixture()) return fail("fixture");
        PaymentService.OrderCreated c = PaymentService.createOrder(ALICE, a.getAccountNumber(), b.getAccountNumber(), money, 20_000L, INTERVAL, 3);
        long base = PaymentService.getLastTick();
        PaymentService.runDue(base + INTERVAL);
        StandingOrder o = a.getStandingOrder(c.id());
        TestResult r = assertTrue("missed: counted, runs kept, next run moved", o != null && o.missedCount() == 1
                && o.remainingRuns() == 3 && o.nextRunTick() == base + 2 * INTERVAL && free(b) == 0L);
        if (!r.passed()) return r;
        return pass("standing order missed run");
    }

    private TestResult orderManage() {
        if (!fixture()) return fail("fixture");
        PaymentService.OrderCreated c = PaymentService.createOrder(ALICE, a.getAccountNumber(), b.getAccountNumber(), money, 100L, INTERVAL, -1);
        TestResult r = assertEquals("pause", PaymentResult.OK, PaymentService.setOrderPaused(ALICE, a.getAccountNumber(), c.id(), true));
        if (!r.passed()) return r;
        PaymentService.runDue(PaymentService.getLastTick() + 10 * INTERVAL);
        r = assertEquals("paused order does not run", 0L, free(b));
        if (!r.passed()) return r;
        r = assertEquals("edit", PaymentResult.OK, PaymentService.editOrder(ALICE, a.getAccountNumber(), c.id(), b.getAccountNumber(), money, 250L, 2 * INTERVAL, 5));
        if (!r.passed()) return r;
        StandingOrder o = a.getStandingOrder(c.id());
        r = assertTrue("edited, still paused", o.amount() == 250L && o.intervalTicks() == 2 * INTERVAL && o.remainingRuns() == 5 && o.paused());
        if (!r.passed()) return r;
        r = assertEquals("bad interval", PaymentResult.INVALID_ORDER, PaymentService.createOrder(ALICE, a.getAccountNumber(), b.getAccountNumber(), money, 1L, 1L, 1).result());
        if (!r.passed()) return r;
        r = assertEquals("endless interval would overflow (BS-373)", PaymentResult.INVALID_ORDER, PaymentService.createOrder(ALICE, a.getAccountNumber(), b.getAccountNumber(), money, 1L, Long.MAX_VALUE, 1).result());
        if (!r.passed()) return r;
        r = assertEquals("delete", PaymentResult.OK, PaymentService.deleteOrder(ALICE, a.getAccountNumber(), c.id()));
        if (!r.passed()) return r;
        r = assertEquals("delete again", PaymentResult.NOT_FOUND, PaymentService.deleteOrder(ALICE, a.getAccountNumber(), c.id()));
        if (!r.passed()) return r;
        return pass("standing order pause, edit, delete");
    }

    // ------------------------------------------------------------------ reserve and deletion

    private TestResult adminReset() {
        if (!fixture()) return fail("fixture");
        b.setAutoAccept(false);
        send(300L);
        ServerBank bank = a.getBank(money);
        bank.lockAmount(200L); // another mod's reserve (market order)
        TestResult r = assertEquals("cancelled", 1, PaymentService.cancelOutgoing(a.getAccountNumber(), money));
        if (!r.passed()) return r;
        bank.unlockAll();
        r = assertTrue("all released, no orphan entry", locked(a) == 0L && free(a) == 10_000L && b.getQueuedPayments().isEmpty());
        if (!r.passed()) return r;
        return pass("admin reset cancels queued outgoing");
    }

    private TestResult reservedByBankSystem() {
        if (!fixture()) return fail("fixture");
        int nr = a.getAccountNumber();
        b.setAutoAccept(false);
        TestResult r = assertEquals("nothing queued", java.util.OptionalLong.of(0L), manager.getReservedByBankSystem(nr, money));
        if (!r.passed()) return r;
        send(300L);
        send(50L);
        a.getBank(money).lockAmount(200L); // another mod's reserve (market order)
        r = assertEquals("both payments, not the other lock", java.util.OptionalLong.of(350L), manager.getReservedByBankSystem(nr, money));
        if (!r.passed()) return r;
        r = assertEquals("nothing on the receiver", java.util.OptionalLong.of(0L), manager.getReservedByBankSystem(b.getAccountNumber(), money));
        if (!r.passed()) return r;
        PaymentService.cancelOutgoing(nr, money);
        r = assertEquals("cancelled payments don't count", java.util.OptionalLong.of(0L), manager.getReservedByBankSystem(nr, money));
        if (!r.passed()) return r;
        r = assertEquals("the other lock stays", 200L, locked(a));
        if (!r.passed()) return r;
        r = assertTrue("unknown account: no answer", manager.getReservedByBankSystem(Integer.MAX_VALUE, money).isEmpty());
        if (!r.passed()) return r;
        return pass("reserved by BankSystem");
    }

    private TestResult deleteRecipient() {
        if (!fixture()) return fail("fixture");
        ServerBankAccount c = newAccount("B329C", ALICE);
        c.getOrCreateBank(money);
        b.setAutoAccept(false);
        send(300L);
        PaymentService.createOrder(ALICE, a.getAccountNumber(), b.getAccountNumber(), money, 1L, INTERVAL, -1);
        PaymentService.createOrder(ALICE, a.getAccountNumber(), c.getAccountNumber(), money, 1L, INTERVAL, -1);
        if (!manager.deleteBankAccount(b.getAccountNumber())) return fail("delete refused");
        TestResult r = assertTrue("reserve released to the sender", locked(a) == 0L && free(a) == 10_000L);
        if (!r.passed()) return r;
        r = assertTrue("only the order to the other account is left", a.getStandingOrders().size() == 1
                && a.getStandingOrders().get(0).targetAccountNr() == c.getAccountNumber());
        if (!r.passed()) return r;
        return pass("delete recipient");
    }

    private TestResult deleteSender() {
        if (!fixture()) return fail("fixture");
        b.setAutoAccept(false);
        send(300L);
        PaymentService.createOrder(ALICE, b.getAccountNumber(), a.getAccountNumber(), money, 1L, INTERVAL, -1);
        if (!manager.deleteBankAccount(a.getAccountNumber())) return fail("delete refused");
        TestResult r = assertTrue("no payment from the deleted account stays queued", b.getQueuedPayments().isEmpty());
        if (!r.passed()) return r;
        r = assertTrue("orders to the deleted account are gone", b.getStandingOrders().isEmpty());
        if (!r.passed()) return r;
        return pass("delete sender");
    }

    private TestResult moneySend() {
        if (!fixture()) return fail("fixture");
        // /money send works on personal accounts: both players need one with money
        ServerBankAccount pa = (ServerBankAccount) manager.getOrCreatePersonalBankAccount(ALICE);
        ServerBankAccount pb = (ServerBankAccount) manager.getOrCreatePersonalBankAccount(BOB);
        if (pa == null || pb == null) return fail("personal accounts");
        personal.add(pa.getAccountNumber());
        personal.add(pb.getAccountNumber());
        pa.getOrCreateBank(money).deposit(10_000L);
        pb.getOrCreateBank(money);
        List<String> messages = new ArrayList<>();
        ServerBankSystemCommandHandler.messageListener_forTesting = (p, m) -> messages.add(m);
        try {
            ServerBankSystemCommandHandler handler = (ServerBankSystemCommandHandler) BankSystemModBackend.getInstances_forTesting().COMMAND_HANDLER.getSync();
            float amount = (float) pa.getBank(money).convertToRealAmount(300L);
            TestResult r = assertTrue("sent", handler.money_send_user(ALICE, user(BOB).getName(), amount));
            if (!r.passed()) return r;
            r = assertTrue("arrived", free(pb) == 300L);
            if (!r.passed()) return r;
            pb.setAutoAccept(false);
            r = assertTrue("queued send returns true", handler.money_send_user(ALICE, user(BOB).getName(), amount));
            if (!r.passed()) return r;
            r = assertTrue("queued with reserve and a message", pb.getQueuedPayments().size() == 1 && locked(pa) == 300L && !messages.isEmpty());
            if (!r.passed()) return r;
            pb.setAutoAccept(true);
            return pass("/money send path");
        } finally {
            ServerBankSystemCommandHandler.messageListener_forTesting = null;
            for (ServerBankAccount p : List.of(pa, pb)) { // leave no money behind: removeUser in teardown drops the personal accounts
                ServerBank bank = p.getBank(money);
                bank.unlockAll();
                bank.setBalance(0L);
            }
        }
    }

    // ------------------------------------------------------------------ double pay / foreign reserve

    /** A second click or a late packet on a finished entry moves nothing, and leaves the other entry's reserve alone. */
    private TestResult resolveTwice() {
        if (!fixture()) return fail("fixture");
        b.setAutoAccept(false);
        send(300L);
        send(500L);
        int nr = b.getAccountNumber();
        long id = b.getQueuedPayments().get(0).id();
        TestResult r = assertEquals("accept", PaymentResult.OK, PaymentService.accept(BOB, nr, id));
        if (!r.passed()) return r;
        r = assertEquals("accept again", PaymentResult.NOT_FOUND, PaymentService.accept(BOB, nr, id));
        if (!r.passed()) return r;
        r = assertEquals("deny after accept", PaymentResult.NOT_FOUND, PaymentService.deny(BOB, nr, id));
        if (!r.passed()) return r;
        r = assertEquals("cancel after accept", PaymentResult.NOT_FOUND, PaymentService.cancel(ALICE, nr, id));
        if (!r.passed()) return r;
        r = assertTrue("paid once, the second reserve untouched",
                free(b) == 300L && locked(a) == 500L && free(a) == 9_200L && b.getQueuedPayments().size() == 1);
        if (!r.passed()) return r;
        return pass("a finished payment stays finished");
    }

    /**
     * The sender's money bank is closed (terminal "close bank", or the item is disallowed) with a payment queued, then
     * reopened and a second payment queued: the old entry must not be paid out of the new payment's reserve.
     */
    private TestResult closedBankReserve() {
        if (!fixture()) return fail("fixture");
        ServerBankAccount c = newAccount("B329C", BOB);
        if (c == null || c.getOrCreateBank(money) == null) return fail("third account");
        b.setAutoAccept(false);
        c.setAutoAccept(false);
        send(300L);
        long first = b.getQueuedPayments().get(0).id();
        a.removeBank(money);
        if (a.getOrCreateBank(money) == null || a.getBank(money).deposit(1_000L) != net.kroia.banksystem.api.bank.BankStatus.SUCCESS)
            return fail("reopen the sender bank");
        TestResult r = assertEquals("second payment", PaymentResult.QUEUED,
                PaymentService.send(ALICE, a.getAccountNumber(), c.getAccountNumber(), money, 300L));
        if (!r.passed()) return r;
        PaymentResult old = PaymentService.accept(BOB, b.getAccountNumber(), first);
        r = assertTrue("old entry paid from the new reserve: " + old + ", receiver got " + free(b) + ", locked " + locked(a),
                old != PaymentResult.OK && free(b) == 0L && locked(a) == 300L);
        if (!r.passed()) return r;
        r = assertEquals("the second payment still pays", PaymentResult.OK,
                PaymentService.accept(BOB, c.getAccountNumber(), c.getQueuedPayments().get(0).id()));
        if (!r.passed()) return r;
        return pass("a closed bank's queued payment is dead");
    }

    /** BS-371: other senders' payments and those of the sender's other banks stay queued, and nobody else's money changes. */
    private TestResult closedBankOnlyOwn() {
        if (!fixture()) return fail("fixture");
        ServerBankAccount c = newAccount("B329C", EVE);
        ItemID other = manager.getAllowedItems().stream().filter(id -> !id.equals(money)).findFirst().orElse(null);
        if (c == null || c.getOrCreateBank(money) == null || other == null || a.getOrCreateBank(other) == null)
            return fail("third account or second item");
        c.getBank(money).deposit(1_000L);
        a.getBank(other).deposit(1_000L);
        b.setAutoAccept(false);
        int bNr = b.getAccountNumber();
        send(300L);
        PaymentService.send(EVE, c.getAccountNumber(), bNr, money, 400L);
        PaymentService.send(ALICE, a.getAccountNumber(), bNr, other, 500L);
        TestResult r = assertEquals("three payments wait", 3, b.getQueuedPayments().size());
        if (!r.passed()) return r;

        a.removeBank(money);
        r = assertEquals("only the closed bank's payment is gone", "400,500", b.getQueuedPayments().stream()
                .map(p -> String.valueOf(p.amount())).sorted().collect(java.util.stream.Collectors.joining(",")));
        if (!r.passed()) return r;
        r = assertTrue("receiver, other sender and other bank unchanged", total(b) == 0L && total(c) == 1_000L && locked(c) == 400L
                && a.getBank(other).getTotalBalance() == 1_000L && a.getBank(other).getLockedBalance() == 500L);
        if (!r.passed()) return r;
        for (var p : b.getQueuedPayments()) {
            r = assertEquals("still payable", PaymentResult.OK, PaymentService.accept(BOB, bNr, p.id()));
            if (!r.passed()) return r;
        }
        return assertTrue("both paid in full", total(b) == 400L && b.getBank(other).getTotalBalance() == 500L);
    }

    /** After a long lag or tick jump an order pays one run, not one per missed interval. */
    private TestResult overdueOrder() {
        if (!fixture()) return fail("fixture");
        PaymentService.OrderCreated c = PaymentService.createOrder(ALICE, a.getAccountNumber(), b.getAccountNumber(), money, 100L, INTERVAL, 5);
        TestResult r = assertEquals("create", PaymentResult.OK, c.result());
        if (!r.passed()) return r;
        long late = PaymentService.getLastTick() + 1_000 * INTERVAL;
        PaymentService.runDue(late);
        PaymentService.runDue(late);
        PaymentService.runDue(late + INTERVAL - 1);
        r = assertEquals("one run paid", 100L, free(b));
        if (!r.passed()) return r;
        r = assertEquals("one of the runs used", 4, a.getStandingOrder(c.id()).remainingRuns());
        if (!r.passed()) return r;
        PaymentService.runDue(late + INTERVAL);
        r = assertEquals("next run one interval later", 200L, free(b));
        if (!r.passed()) return r;
        return pass("overdue order paid once");
    }

    // ------------------------------------------------------------------ ledger helpers

    private long lastRowId(int nr) {
        List<TransactionLogRecord> rows = rows(nr, 0);
        return rows.isEmpty() ? 0L : rows.get(0).id();
    }

    /** Sum of TRANSFER rows of the money item on this account written after {@code last}. */
    private boolean hasTransferNote(int nr, long last, String note) {
        for (TransactionLogRecord r : rows(nr, last))
            if (r.type() == net.kroia.banksystem.api.ledger.LedgerType.TRANSFER && note.equals(r.note())) return true;
        return false;
    }

    private long transferSum(int nr, long last) {
        long sum = 0;
        for (TransactionLogRecord r : rows(nr, last))
            if (r.type() == net.kroia.banksystem.api.ledger.LedgerType.TRANSFER && r.itemId() == money.getShort()) sum += r.amount();
        return sum;
    }

    private List<TransactionLogRecord> rows(int nr, long last) {
        try {
            return ledger.getByAccount(nr, 0).get(10, TimeUnit.SECONDS).stream().filter(r -> r.id() > last).toList();
        } catch (Exception e) {
            return List.of();
        }
    }

    private void deleteLedgerRows() {
        net.kroia.banksystem.data.DatabaseManager db = BankSystemModBackend.getDatabaseManager();
        if (db == null) return;
        List<Integer> nrs = new ArrayList<>(accounts);
        nrs.addAll(personal);
        try {
            db.getDatabaseThread().submit(() -> {
                try (var ps = db.getConnection().prepareStatement("DELETE FROM TransactionLog WHERE account_number = ?")) {
                    for (int n : nrs) { ps.setInt(1, n); ps.executeUpdate(); }
                    db.commitTransaction();
                } catch (java.sql.SQLException ignored) {
                    // cleanup is best-effort
                }
            }).get(10, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // cleanup is best-effort
        }
    }
}
