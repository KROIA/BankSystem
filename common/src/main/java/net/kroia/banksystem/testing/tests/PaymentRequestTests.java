package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.api.bankmanager.IBankManager;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.banking.payment.PaymentResult;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.banksystem.networking.general.PaymentRequest.Input;
import net.kroia.banksystem.networking.general.PaymentRequest.Op;
import net.kroia.banksystem.networking.general.PaymentRequest.Output;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.testing.LiveStateGuard;
import net.kroia.banksystem.util.ItemID;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * BS-329 P3: {@link PaymentRequest} on the master. Every mutation op is refused from an untrusted slave and changes
 * nothing; a trusted slave and a direct call work; the actor is the requesting player; LIST/HISTORY need membership
 * (or admin, never through an untrusted slave); RESOLVE returns only number + name for an exact match.
 * <p>
 * <b>Server type:</b> MASTER_ONLY (the slave id is passed straight to the master handler, so it runs in config
 * sp or mp; no real slave needed). Accounts and users are removed in teardown.
 */
public class PaymentRequestTests extends TestSuite {

    private static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-00000000c329");
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-00000000c32a");
    private static final UUID EVE = UUID.fromString("00000000-0000-0000-0000-00000000c32b");
    private static final UUID ADMIN = UUID.fromString("00000000-0000-0000-0000-00000000c32c");
    private static final String UNTRUSTED = "payreq_untrusted";
    private static final String TRUSTED = "payreq_trusted";

    private ServerBankManager manager;
    private LiveStateGuard stateGuard;
    private final List<Integer> accounts = new ArrayList<>();
    private ItemID money;
    private ServerBankAccount a, b; // a: ALICE all rights; b: BOB all rights, EVE DEPOSIT only
    private final PaymentRequest req = new PaymentRequest();

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.BANK_MANAGER;
    }

    @Override
    public void registerTests() {
        addTest("untrusted_slave_refused_for_every_mutation", this::untrustedMutations);
        addTest("trusted_slave_and_direct_send_work", this::trustedAndDirect);
        addTest("actor_is_requesting_player", this::actorIsRequester);
        addTest("set_auto_accept_needs_manage", this::autoAcceptManage);
        addTest("list_needs_membership", this::listAccess);
        addTest("list_shows_incoming_outgoing_orders", this::listContent);
        addTest("history_needs_membership", this::historyAccess);
        addTest("resolve_returns_only_number_and_name", this::resolveExact);
        addTest("search_accounts_by_name_number_member_capped", this::searchAccounts);
        addTest("accept_deny_cancel_through_request", this::queueOps);
    }

    @Override
    public void setup() {
        IBankManager bm = BankSystemMod.getAPI().getServerBankManager();
        if (bm == null || !(bm.getSync() instanceof ServerBankManager sbm)) return;
        manager = sbm;
        stateGuard = LiveStateGuard.capture(manager);
        money = MoneyItem.getItemID();
        for (UUID u : List.of(ALICE, BOB, EVE, ADMIN))
            if (!manager.userExists(u)) manager.addUser(user(u));
        manager.getUserByUUID(ADMIN).setBanksystemAdmin(true);
        manager.untrustSlaveServer(UNTRUSTED);
        manager.trustSlaveServer(TRUSTED);
    }

    @Override
    public void teardown() {
        try {
            if (manager == null) return;
            manager.untrustSlaveServer(TRUSTED);
            for (int nr : accounts) manager.deleteBankAccount(nr);
            for (UUID u : List.of(ALICE, BOB, EVE, ADMIN)) manager.removeUser(u);
            deleteLedgerRows();
        } finally {
            accounts.clear();
            LiveStateGuard.restore(stateGuard);
            stateGuard = null;
        }
    }

    private boolean fixture() {
        if (manager == null) return false;
        for (int nr : accounts) manager.deleteBankAccount(nr);
        accounts.clear();
        a = newAccount("B329RA", ALICE);
        b = newAccount("B329RB", BOB);
        if (a == null || b == null) return false;
        b.addUser(user(EVE), BankPermission.DEPOSIT.getValue());
        b.setAutoAccept(true);
        return a.getOrCreateBank(money) != null && b.getOrCreateBank(money) != null
                && a.getBank(money).deposit(10_000L) == net.kroia.banksystem.api.bank.BankStatus.SUCCESS;
    }

    private ServerBankAccount newAccount(String name, UUID owner) {
        IServerBankAccount existing = manager.getBankAccountByName(name);
        if (existing != null) manager.deleteBankAccount(existing.getAccountNumber());
        if (!(manager.createBankAccount(name) instanceof ServerBankAccount acc)) return null;
        acc.addUser(user(owner), BankPermission.getAllPermissions());
        accounts.add(acc.getAccountNumber());
        return acc;
    }

    private static User user(UUID u) { return new User(u, "B329R" + u.toString().substring(31)); }

    private Output call(Input in, String slave, UUID who) {
        return req.handleOnMasterServer(in, slave, who).join();
    }

    private Input send(long amount) {
        return new Input(Op.SEND, a.getAccountNumber(), b.getAccountNumber(), 0, money, amount, 0, 0, false, "", 0, 0);
    }

    // ------------------------------------------------------------------ gate

    private TestResult untrustedMutations() {
        if (!fixture()) return fail("fixture");
        b.setAutoAccept(false);
        long nr = a.getAccountNumber(), to = b.getAccountNumber();
        // a real queued payment and a real order to act on
        if (call(send(100L), "", ALICE).result() != PaymentResult.QUEUED) return fail("setup send");
        long payId = b.getQueuedPayments().get(0).id();
        Output created = call(new Input(Op.CREATE_ORDER, (int) nr, (int) to, 0, money, 50L, 100L, -1, false, "", 0, 0), "", ALICE);
        if (created.result() != PaymentResult.OK) return fail("setup order " + created.result());
        long orderId = created.id();
        int queueBefore = b.getQueuedPayments().size();
        long freeBefore = a.getBank(money).getBalance();

        Input[] ops = {
                send(100L),
                new Input(Op.ACCEPT, (int) to, 0, payId, money, 0, 0, 0, false, "", 0, 0),
                new Input(Op.DENY, (int) to, 0, payId, money, 0, 0, 0, false, "", 0, 0),
                new Input(Op.CANCEL, (int) to, 0, payId, money, 0, 0, 0, false, "", 0, 0),
                new Input(Op.CREATE_ORDER, (int) nr, (int) to, 0, money, 50L, 100L, 3, false, "", 0, 0),
                new Input(Op.EDIT_ORDER, (int) nr, (int) to, orderId, money, 60L, 100L, 3, false, "", 0, 0),
                new Input(Op.PAUSE_ORDER, (int) nr, 0, orderId, money, 0, 0, 0, true, "", 0, 0),
                new Input(Op.DELETE_ORDER, (int) nr, 0, orderId, money, 0, 0, 0, false, "", 0, 0),
                new Input(Op.SET_AUTO_ACCEPT, (int) to, 0, 0, money, 0, 0, 0, true, "", 0, 0)
        };
        // BOB (owner of b) and ALICE both tried, plus a forged admin: all must be refused
        for (Input in : ops) {
            for (UUID who : List.of(ALICE, BOB, ADMIN)) {
                Output o = call(in, UNTRUSTED, who);
                if (o.result() != PaymentResult.NO_PERMISSION)
                    return fail(in.op() + " from untrusted slave returned " + o.result());
            }
        }
        TestResult r = assertTrue("nothing changed", b.getQueuedPayments().size() == queueBefore
                && a.getBank(money).getBalance() == freeBefore && a.getStandingOrders().size() == 1
                && !a.getStandingOrder(orderId).paused() && a.getStandingOrder(orderId).amount() == 50L
                && !b.isAutoAccept());
        if (!r.passed()) return r;
        return pass("all 9 mutation ops refused from an untrusted slave");
    }

    private TestResult trustedAndDirect() {
        if (!fixture()) return fail("fixture");
        TestResult r = assertEquals("direct", PaymentResult.PAID, call(send(100L), "", ALICE).result());
        if (!r.passed()) return r;
        r = assertEquals("trusted slave", PaymentResult.PAID, call(send(100L), TRUSTED, ALICE).result());
        if (!r.passed()) return r;
        return assertTrue("moved", b.getBank(money).getBalance() == 200L);
    }

    private TestResult actorIsRequester() {
        if (!fixture()) return fail("fixture");
        // EVE has only DEPOSIT on b: sending from b as EVE is refused, as BOB it works
        Input fromB = new Input(Op.SEND, b.getAccountNumber(), a.getAccountNumber(), 0, money, 10L, 0, 0, false, "", 0, 0);
        b.getBank(money).deposit(100L);
        TestResult r = assertEquals("EVE", PaymentResult.NO_PERMISSION, call(fromB, "", EVE).result());
        if (!r.passed()) return r;
        r = assertEquals("BOB", PaymentResult.PAID, call(fromB, "", BOB).result());
        if (!r.passed()) return r;
        return assertEquals("null sender", PaymentResult.NO_PERMISSION, call(fromB, "", null).result());
    }

    private TestResult autoAcceptManage() {
        if (!fixture()) return fail("fixture");
        Input off = new Input(Op.SET_AUTO_ACCEPT, b.getAccountNumber(), 0, 0, money, 0, 0, 0, false, "", 0, 0);
        TestResult r = assertEquals("EVE (DEPOSIT only)", PaymentResult.NO_PERMISSION, call(off, "", EVE).result());
        if (!r.passed()) return r;
        r = assertTrue("unchanged", b.isAutoAccept());
        if (!r.passed()) return r;
        r = assertEquals("BOB", PaymentResult.OK, call(off, "", BOB).result());
        if (!r.passed()) return r;
        return assertTrue("now off", !b.isAutoAccept());
    }

    // ------------------------------------------------------------------ reads

    private TestResult listAccess() {
        if (!fixture()) return fail("fixture");
        Input list = Input.of(Op.LIST, a.getAccountNumber());
        TestResult r = assertEquals("non-member", PaymentResult.NO_PERMISSION, call(list, "", EVE).result());
        if (!r.passed()) return r;
        r = assertEquals("member", PaymentResult.OK, call(list, "", ALICE).result());
        if (!r.passed()) return r;
        r = assertEquals("admin direct", PaymentResult.OK, call(list, "", ADMIN).result());
        if (!r.passed()) return r;
        r = assertEquals("forged admin via untrusted slave", PaymentResult.NO_PERMISSION, call(list, UNTRUSTED, ADMIN).result());
        if (!r.passed()) return r;
        r = assertEquals("member via untrusted slave", PaymentResult.OK, call(list, UNTRUSTED, ALICE).result());
        if (!r.passed()) return r;
        return assertEquals("missing account", PaymentResult.NO_PERMISSION, call(Input.of(Op.LIST, 987654321), "", ADMIN).result());
    }

    private TestResult listContent() {
        if (!fixture()) return fail("fixture");
        b.setAutoAccept(false);
        call(send(100L), "", ALICE); // a -> b queued
        call(new Input(Op.CREATE_ORDER, a.getAccountNumber(), b.getAccountNumber(), 0, money, 5L, 100L, 2, false, "", 0, 0), "", ALICE);
        Output sender = call(Input.of(Op.LIST, a.getAccountNumber()), "", ALICE);
        TestResult r = assertTrue("sender view", sender.incoming().isEmpty() && sender.outgoing().size() == 1
                && sender.outgoing().get(0).receiverAccount() == b.getAccountNumber()
                && sender.outgoing().get(0).amount() == 100L && sender.orders().size() == 1 && sender.autoAccept());
        if (!r.passed()) return r;
        Output receiver = call(Input.of(Op.LIST, b.getAccountNumber()), "", BOB);
        return assertTrue("receiver view", receiver.incoming().size() == 1 && receiver.outgoing().isEmpty()
                && !receiver.autoAccept() && receiver.incoming().get(0).senderAccount() == a.getAccountNumber());
    }

    private TestResult historyAccess() {
        if (!fixture()) return fail("fixture");
        call(send(100L), "", ALICE);
        Input h = new Input(Op.HISTORY, a.getAccountNumber(), 0, 0, money, 0, 0, 0, false, "", 0, 10);
        TestResult r = assertEquals("non-member", PaymentResult.NO_PERMISSION, call(h, "", EVE).result());
        if (!r.passed()) return r;
        r = assertEquals("forged admin via untrusted slave", PaymentResult.NO_PERMISSION, call(h, UNTRUSTED, ADMIN).result());
        if (!r.passed()) return r;
        // the names are read on the server thread: with the DB answer already there, the reply still waits for it
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        var db = BankSystemModBackend.getDatabaseManager().getDatabaseThread();
        db.submit(() -> {
            try { release.await(10, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        });
        java.util.concurrent.CompletableFuture<Output> reply = req.handleOnMasterServer(h, "", ALICE);
        release.countDown();
        try {
            db.submit(() -> {}).get(10, TimeUnit.SECONDS); // the DB worker is past the history query
        } catch (Exception e) {
            return fail("DB worker: " + e);
        }
        r = assertTrue("names not read on the database thread", !reply.isDone());
        if (!r.passed()) return r;
        if (!pumpUntil(reply::isDone, 10_000)) return fail("no history reply");
        Output o = reply.join();
        r = assertEquals("member", PaymentResult.OK, o.result());
        if (!r.passed()) return r;
        return assertTrue("TRANSFER row of the payment", !o.history().isEmpty()
                && o.history().get(0).amount() == -100L && o.history().get(0).otherAccount() == b.getAccountNumber());
    }

    private TestResult resolveExact() {
        if (!fixture()) return fail("fixture");
        Output byName = call(textOp(Op.RESOLVE, "B329RA"), "", EVE);
        TestResult r = assertTrue("exact name", byName.accounts().size() == 1
                && byName.accounts().get(0).accountNr() == a.getAccountNumber()
                && byName.accounts().get(0).name().equals("B329RA"));
        if (!r.passed()) return r;
        Output byNr = call(textOp(Op.RESOLVE, String.valueOf(b.getAccountNumber())), "", EVE);
        r = assertTrue("exact number", byNr.accounts().size() == 1 && byNr.accounts().get(0).accountNr() == b.getAccountNumber());
        if (!r.passed()) return r;
        r = assertTrue("only number + name: every other part empty", byNr.incoming().isEmpty() && byNr.outgoing().isEmpty()
                && byNr.orders().isEmpty() && byNr.history().isEmpty() && !byNr.autoAccept() && byNr.id() == 0);
        if (!r.passed()) return r;
        r = assertTrue("partial name finds nothing", call(textOp(Op.RESOLVE, "B329R"), "", EVE).accounts().isEmpty());
        if (!r.passed()) return r;
        r = assertTrue("empty finds nothing", call(textOp(Op.RESOLVE, ""), "", EVE).accounts().isEmpty());
        if (!r.passed()) return r;
        return assertEquals("untrusted slave", PaymentResult.NO_PERMISSION, call(textOp(Op.RESOLVE, "B329RA"), UNTRUSTED, EVE).result());
    }

    /** BS-340: partial name / number / member name match; empty text lists all (BS-351); number + name only; capped. */
    private TestResult searchAccounts() {
        if (!fixture()) return fail("fixture");
        Output byName = call(textOp(Op.SEARCH_ACCOUNTS, "b329ra"), "", EVE);
        TestResult r = assertTrue("partial name, any case", byName.accounts().size() == 1
                && byName.accounts().get(0).accountNr() == a.getAccountNumber());
        if (!r.passed()) return r;
        Output byNr = call(textOp(Op.SEARCH_ACCOUNTS, String.valueOf(b.getAccountNumber())), "", EVE);
        r = assertTrue("number", byNr.accounts().stream().anyMatch(x -> x.accountNr() == b.getAccountNumber()));
        if (!r.passed()) return r;
        // BOB's player name matches account b (and not a)
        Output byMember = call(textOp(Op.SEARCH_ACCOUNTS, "B329R0c32a"), "", EVE);
        r = assertTrue("member player name", byMember.accounts().stream().anyMatch(x -> x.accountNr() == b.getAccountNumber())
                && byMember.accounts().stream().noneMatch(x -> x.accountNr() == a.getAccountNumber()));
        if (!r.passed()) return r;
        r = assertTrue("only number + name", byName.incoming().isEmpty() && byName.orders().isEmpty()
                && byName.history().isEmpty() && byName.id() == 0 && !byName.hasMore());
        if (!r.passed()) return r;
        // BS-351: an empty filter lists accounts too, up to the cap
        Output all = call(textOp(Op.SEARCH_ACCOUNTS, ""), "", EVE);
        r = assertTrue("empty filter lists accounts, capped", !all.accounts().isEmpty()
                && all.accounts().size() <= PaymentRequest.MAX_SEARCH_RESULTS);
        if (!r.passed()) return r;
        r = assertTrue("capped", call(textOp(Op.SEARCH_ACCOUNTS, "00"), "", EVE).accounts().size() <= PaymentRequest.MAX_SEARCH_RESULTS);
        if (!r.passed()) return r;
        return assertEquals("untrusted slave", PaymentResult.NO_PERMISSION, call(textOp(Op.SEARCH_ACCOUNTS, "B329RA"), UNTRUSTED, EVE).result());
    }

    private static Input textOp(Op op, String text) {
        return new Input(op, 0, 0, 0, ItemID.INVALID_ID, 0, 0, 0, false, text, 0, 0);
    }

    // ------------------------------------------------------------------ queue ops

    private TestResult queueOps() {
        if (!fixture()) return fail("fixture");
        b.setAutoAccept(false);
        call(send(100L), "", ALICE);
        call(send(200L), "", ALICE);
        call(send(300L), "", ALICE);
        long id1 = b.getQueuedPayments().get(0).id(), id2 = b.getQueuedPayments().get(1).id(), id3 = b.getQueuedPayments().get(2).id();
        int to = b.getAccountNumber();
        TestResult r = assertEquals("EVE can accept (DEPOSIT)", PaymentResult.OK,
                call(new Input(Op.ACCEPT, to, 0, id1, money, 0, 0, 0, false, "", 0, 0), "", EVE).result());
        if (!r.passed()) return r;
        r = assertEquals("sender cannot deny", PaymentResult.NO_PERMISSION,
                call(new Input(Op.DENY, to, 0, id2, money, 0, 0, 0, false, "", 0, 0), "", ALICE).result());
        if (!r.passed()) return r;
        r = assertEquals("BOB denies", PaymentResult.OK,
                call(new Input(Op.DENY, to, 0, id2, money, 0, 0, 0, false, "", 0, 0), "", BOB).result());
        if (!r.passed()) return r;
        r = assertEquals("ALICE cancels", PaymentResult.OK,
                call(new Input(Op.CANCEL, to, 0, id3, money, 0, 0, 0, false, "", 0, 0), "", ALICE).result());
        if (!r.passed()) return r;
        return assertTrue("settled", b.getQueuedPayments().isEmpty() && b.getBank(money).getBalance() == 100L
                && a.getBank(money).getBalance() == 9_900L && a.getBank(money).getLockedBalance() == 0L);
    }

    private void deleteLedgerRows() {
        net.kroia.banksystem.data.DatabaseManager db = BankSystemModBackend.getDatabaseManager();
        if (db == null) return;
        List<Integer> nrs = new ArrayList<>(accounts);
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
