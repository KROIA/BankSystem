package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bank.BankStatus;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.api.bankmanager.IBankManager;
import net.kroia.banksystem.api.ledger.LedgerActor;
import net.kroia.banksystem.api.ledger.LedgerType;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.banking.card.CardSpec;
import net.kroia.banksystem.banking.payment.PaymentResult;
import net.kroia.banksystem.banking.payment.PaymentService;
import net.kroia.banksystem.data.table.record.TransactionLogRecord;
import net.kroia.banksystem.minecraft.component.CardRef;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.networking.general.CardBlockRequest;
import net.kroia.banksystem.networking.general.CardManageRequest;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.banksystem.networking.general.PaymentRequest.CardEdit;
import net.kroia.banksystem.networking.general.PaymentRequest.Input;
import net.kroia.banksystem.networking.general.PaymentRequest.Op;
import net.kroia.banksystem.networking.general.PaymentRequest.Output;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.testing.LiveStateGuard;
import net.kroia.banksystem.util.ItemID;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * BS-330 C2: {@link PaymentService#chargeCard} and the card management calls, plus the card ops of
 * {@link PaymentRequest} (untrusted slave refused, membership for reads).
 * <p>
 * <b>Server type:</b> MASTER_ONLY (the slave id is passed straight to the master request handler). Accounts, users
 * and ledger rows are removed in teardown; the card clock is reset.
 */
public class CardServiceTests extends TestSuite {

    private static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-00000000c330");
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-00000000c331");
    private static final UUID CAROL = UUID.fromString("00000000-0000-0000-0000-00000000c332");
    private static final UUID EVE = UUID.fromString("00000000-0000-0000-0000-00000000c333");
    private static final UUID ADMIN = UUID.fromString("00000000-0000-0000-0000-00000000c334");
    private static final String UNTRUSTED = "card_untrusted";
    private static final String TRUSTED = "card_trusted";
    private static final long T0 = 1_000_000_000_000L;

    private ServerBankManager manager;
    private LiveStateGuard stateGuard;
    private final List<Integer> accounts = new ArrayList<>();
    private ItemID money;
    /** a: ALICE all rights, BOB all rights, CAROL DEPOSIT only. b: EVE (receiver). */
    private ServerBankAccount a, b;
    private int cardId;
    private final long[] now = {T0};
    private final PaymentRequest req = new PaymentRequest();

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.BANK_MANAGER;
    }

    @Override
    public void registerTests() {
        addTest("two_copies_share_one_limit", this::sharedLimit);
        addTest("unlisted_player_refused", this::unlisted);
        addTest("payer_without_withdraw_refused", this::noWithdraw);
        addTest("removed_member_refused", this::removedMember);
        addTest("leaving_the_account_ends_card_access", this::leavingEndsCardAccess);
        addTest("edit_drops_former_members_only", this::editDropsFormerMembers);
        addTest("edit_keeps_limit_of_a_no_longer_allowed_item", this::editKeepsDisallowedItem);
        addTest("disabled_card_refused", this::disabled);
        addTest("frozen_account_refused", this::frozen);
        addTest("period_reset_with_injected_clock", this::periodReset);
        addTest("limit_exceeded_and_exact_limit", this::limitExceeded);
        addTest("item_not_on_card_refused", this::itemNotOnCard);
        addTest("only_listed_off_pays_unlisted_item_without_limit", this::onlyListed);
        addTest("refusals_change_nothing", this::refusalsChangeNothing);
        addTest("charge_writes_transfer_rows", this::ledgerRows);
        addTest("manage_rights_and_member_check", this::manageRights);
        addTest("edit_keeps_used_delete_kills_copies_reset", this::editDeleteReset);
        addTest("account_deletion_removes_cards", this::accountDeleted);
        addTest("request_untrusted_slave_refused_for_card_mutations", this::untrustedMutations);
        addTest("request_card_charge_only_via_trusted_slave", this::chargeViaRequest);
        addTest("request_card_reads_need_membership_or_card", this::reads);
        addTest("admin_without_bypass_cannot_manage_cards", this::adminWithoutBypass);
        addTest("card_manage_request_admin_needs_creative_flag", this::manageRequest);
        addTest("card_manage_request_ignores_client_flag", this::manageRequestClientFlag);
    }

    @Override
    public void setup() {
        IBankManager bm = BankSystemMod.getAPI().getServerBankManager();
        if (bm == null || !(bm.getSync() instanceof ServerBankManager sbm)) return;
        manager = sbm;
        stateGuard = LiveStateGuard.capture(manager);
        money = MoneyItem.getItemID();
        for (UUID u : List.of(ALICE, BOB, CAROL, EVE, ADMIN))
            if (!manager.userExists(u)) manager.addUser(user(u));
        manager.getUserByUUID(ADMIN).setBanksystemAdmin(true);
        manager.untrustSlaveServer(UNTRUSTED);
        manager.trustSlaveServer(TRUSTED);
        PaymentService.setClock(() -> now[0]);
    }

    @Override
    public void teardown() {
        try {
            PaymentService.setClock(null);
            if (manager == null) return;
            manager.untrustSlaveServer(TRUSTED);
            for (int nr : accounts) manager.deleteBankAccount(nr);
            for (UUID u : List.of(ALICE, BOB, CAROL, EVE, ADMIN)) manager.removeUser(u);
            deleteLedgerRows();
        } finally {
            accounts.clear();
            LiveStateGuard.restore(stateGuard);
            stateGuard = null;
        }
    }

    private static User user(UUID u) { return new User(u, "B330C" + u.toString().substring(31)); }

    private ServerBankAccount newAccount(String name, UUID owner) {
        IServerBankAccount existing = manager.getBankAccountByName(name);
        if (existing != null) manager.deleteBankAccount(existing.getAccountNumber());
        if (!(manager.createBankAccount(name) instanceof ServerBankAccount acc)) return null;
        acc.addUser(user(owner), BankPermission.getAllPermissions());
        accounts.add(acc.getAccountNumber());
        return acc;
    }

    /** a with 10_000 money, card (limit 1000, period 1 day, users ALICE + BOB + CAROL). */
    private boolean fixture() {
        if (manager == null) return false;
        for (int nr : accounts) {
            manager.setAccountFrozen(nr, false, LedgerActor.system());
            manager.deleteBankAccount(nr);
        }
        accounts.clear();
        now[0] = T0;
        a = newAccount("B330CA", ALICE);
        b = newAccount("B330CB", EVE);
        if (a == null || b == null) return false;
        a.addUser(user(BOB), BankPermission.getAllPermissions());
        a.addUser(user(CAROL), BankPermission.DEPOSIT.getValue());
        b.setAutoAccept(false); // a card charge must pay at once anyway
        if (a.getOrCreateBank(money) == null || b.getOrCreateBank(money) == null
                || a.getBank(money).deposit(10_000L) != BankStatus.SUCCESS) return false;
        PaymentService.CardCreated c = PaymentService.createCard(ALICE, a.getAccountNumber(), "shop", 0x112233,
                List.of(ALICE, BOB, CAROL), List.of(new CardSpec.ItemLimit(money, 1_000L, 0L)), CardSpec.PERIOD_DAY);
        cardId = c.cardId();
        return c.result() == PaymentResult.OK && cardId > 0;
    }

    private CardRef ref(int tint) { return new CardRef(a.getAccountNumber(), cardId, tint); }

    private PaymentResult charge(UUID payer, long amount) {
        return PaymentService.chargeCard(payer, ref(1), b.getAccountNumber(), money, amount, null);
    }

    private long used() { return a.getCard(cardId).getLimit(money).used(); }

    private TestResult unchanged(String what, long usedBefore, long aBefore, long bBefore) {
        return assertTrue(what + ": nothing moved", used() == usedBefore && a.getBank(money).getBalance() == aBefore
                && b.getBank(money).getBalance() == bBefore);
    }

    // ------------------------------------------------------------------ charge

    private TestResult sharedLimit() {
        if (!fixture()) return fail("fixture");
        TestResult r = assertEquals("copy 1", PaymentResult.PAID,
                PaymentService.chargeCard(BOB, ref(0xFF0000), b.getAccountNumber(), money, 600L, null));
        if (!r.passed()) return r;
        r = assertEquals("copy 2 (other tint, other player) over the shared limit", PaymentResult.CARD_LIMIT,
                PaymentService.chargeCard(ALICE, ref(0x00FF00), b.getAccountNumber(), money, 600L, null));
        if (!r.passed()) return r;
        r = assertEquals("copy 2 rest", PaymentResult.PAID,
                PaymentService.chargeCard(ALICE, ref(0x00FF00), b.getAccountNumber(), money, 400L, null));
        if (!r.passed()) return r;
        r = assertEquals("used", 1_000L, used());
        if (!r.passed()) return r;
        return assertEquals("receiver paid at once (auto-accept off)", 1_000L, b.getBank(money).getBalance());
    }

    private TestResult unlisted() {
        if (!fixture()) return fail("fixture");
        a.addUser(user(EVE), BankPermission.getAllPermissions()); // member with WITHDRAW but not listed on the card
        TestResult r = assertEquals("member, not listed", PaymentResult.CARD_NOT_USER, charge(EVE, 10L));
        if (!r.passed()) return r;
        return assertEquals("stranger", PaymentResult.CARD_NOT_USER, charge(UUID.randomUUID(), 10L));
    }

    private TestResult noWithdraw() {
        if (!fixture()) return fail("fixture");
        // CAROL could be stamped on (DEPOSIT only) but every charge needs WITHDRAW
        long usedBefore = used(), aBefore = a.getBank(money).getBalance();
        TestResult r = assertEquals("CAROL", PaymentResult.NO_PERMISSION, charge(CAROL, 10L));
        if (!r.passed()) return r;
        return unchanged("no withdraw", usedBefore, aBefore, b.getBank(money).getBalance());
    }

    private TestResult removedMember() {
        if (!fixture()) return fail("fixture");
        TestResult r = assertEquals("before", PaymentResult.PAID, charge(BOB, 10L));
        if (!r.passed()) return r;
        a.removeUser(BOB);
        r = assertEquals("after removal", PaymentResult.CARD_NOT_USER, charge(BOB, 10L));
        if (!r.passed()) return r;
        relist(BOB); // a card saved before BS-355
        return assertEquals("still listed on an old card, but refused", PaymentResult.NO_PERMISSION, charge(BOB, 10L));
    }

    /** Puts a player on the card without any check, like a save from before BS-355. */
    private void relist(UUID player) {
        CardSpec c = a.getCard(cardId);
        List<UUID> users = new ArrayList<>(c.users());
        users.add(player);
        a.replaceCard(c.withUsers(users));
    }

    private PaymentResult disableWith(List<UUID> users) {
        CardSpec c = a.getCard(cardId);
        return PaymentService.editCard(ALICE, a.getAccountNumber(), cardId, c.name(), c.tint(), false, users, c.limits(), c.periodMs());
    }

    /** BS-355: both removal paths (removeUser, and setUsers of the account screen's Save) take the member off the cards. */
    private TestResult leavingEndsCardAccess() {
        if (!fixture()) return fail("fixture");
        a.removeUser(CAROL);
        TestResult r = assertEquals("removeUser", List.of(ALICE, BOB), a.getCard(cardId).users());
        if (!r.passed()) return r;
        int all = BankPermission.getAllPermissions();
        a.setUsers(Map.of(user(ALICE), all, user(BOB), all));
        r = assertEquals("setUsers with the same members", List.of(ALICE, BOB), a.getCard(cardId).users());
        if (!r.passed()) return r;
        a.setUsers(Map.of(user(ALICE), all));
        r = assertEquals("setUsers without BOB", List.of(ALICE), a.getCard(cardId).users());
        if (!r.passed()) return r;
        a.addUser(user(BOB), all);
        r = assertEquals("BOB is a member again, not a card user", PaymentResult.CARD_NOT_USER, charge(BOB, 10L));
        if (!r.passed()) return r;
        a.setUsers(Map.of(user(BOB), all));
        r = assertTrue("card without users", a.getCard(cardId).users().isEmpty());
        if (!r.passed()) return r;
        return assertEquals("a card without users pays for nobody", PaymentResult.CARD_NOT_USER, charge(BOB, 10L));
    }

    private TestResult editDropsFormerMembers() {
        if (!fixture()) return fail("fixture");
        a.removeUser(BOB);
        relist(BOB); // a card saved before BS-355
        TestResult r = assertEquals("new non-member", PaymentResult.CARD_INVALID, disableWith(List.of(ALICE, BOB, EVE)));
        if (!r.passed()) return r;
        r = assertTrue("refused edit changed nothing", a.getCard(cardId).enabled() && a.getCard(cardId).isUser(BOB));
        if (!r.passed()) return r;
        r = assertEquals("disable with the card's own user list", PaymentResult.OK, disableWith(a.getCard(cardId).users()));
        if (!r.passed()) return r;
        return assertTrue("disabled, former member dropped", !a.getCard(cardId).enabled()
                && a.getCard(cardId).users().equals(List.of(ALICE, CAROL)));
    }

    private TestResult editKeepsDisallowedItem() {
        if (!fixture()) return fail("fixture");
        ItemID denied = ItemID.INVALID_ID; // never allowed
        if (manager.isItemIDAllowed(denied)) return fail("test item is allowed");
        CardSpec.ItemLimit bad = new CardSpec.ItemLimit(denied, 500L, 0L);
        CardSpec c = a.getCard(cardId);
        TestResult r = assertEquals("new limit on a not allowed item", PaymentResult.CARD_INVALID, PaymentService.editCard(ALICE,
                a.getAccountNumber(), cardId, c.name(), c.tint(), false, c.users(), List.of(c.limits().get(0), bad), c.periodMs()));
        if (!r.passed()) return r;
        a.replaceCard(c.withLimits(List.of(c.limits().get(0), bad)));
        r = assertEquals("disable a card that already has it", PaymentResult.OK, disableWith(c.users()));
        if (!r.passed()) return r;
        return assertTrue("disabled, limit kept", !a.getCard(cardId).enabled() && a.getCard(cardId).getLimit(denied) != null);
    }

    private TestResult disabled() {
        if (!fixture()) return fail("fixture");
        CardSpec c = a.getCard(cardId);
        PaymentResult e = PaymentService.editCard(ALICE, a.getAccountNumber(), cardId, c.name(), c.tint(), false,
                c.users(), c.limits(), c.periodMs());
        if (e != PaymentResult.OK) return fail("edit " + e);
        return assertEquals("disabled", PaymentResult.CARD_DISABLED, charge(BOB, 10L));
    }

    private TestResult frozen() {
        if (!fixture()) return fail("fixture");
        manager.setAccountFrozen(a.getAccountNumber(), true, LedgerActor.system());
        TestResult r = assertEquals("payer account frozen", PaymentResult.FROZEN, charge(BOB, 10L));
        manager.setAccountFrozen(a.getAccountNumber(), false, LedgerActor.system());
        if (!r.passed()) return r;
        manager.setAccountFrozen(b.getAccountNumber(), true, LedgerActor.system());
        r = assertEquals("receiver account frozen", PaymentResult.FROZEN, charge(BOB, 10L));
        manager.setAccountFrozen(b.getAccountNumber(), false, LedgerActor.system());
        if (!r.passed()) return r;
        return assertEquals("after unfreeze", PaymentResult.PAID, charge(BOB, 10L));
    }

    private TestResult periodReset() {
        if (!fixture()) return fail("fixture");
        TestResult r = assertEquals("day 0", PaymentResult.PAID, charge(BOB, 1_000L));
        if (!r.passed()) return r;
        r = assertEquals("full", PaymentResult.CARD_LIMIT, charge(BOB, 1L));
        if (!r.passed()) return r;
        now[0] = T0 + CardSpec.PERIOD_DAY - 1;
        r = assertEquals("one ms before the reset", PaymentResult.CARD_LIMIT, charge(BOB, 1L));
        if (!r.passed()) return r;
        now[0] = T0 + CardSpec.PERIOD_DAY;
        r = assertEquals("next period", PaymentResult.PAID, charge(BOB, 700L));
        if (!r.passed()) return r;
        r = assertEquals("used written back", 700L, used());
        if (!r.passed()) return r;
        now[0] = T0 + 5 * CardSpec.PERIOD_DAY + 5; // several periods skipped: one reset
        r = assertEquals("skipped periods", PaymentResult.PAID, charge(BOB, 1_000L));
        if (!r.passed()) return r;
        // a refusal after the period ended still writes the reset back
        now[0] += CardSpec.PERIOD_DAY;
        r = assertEquals("reset persists on refusal", PaymentResult.CARD_ITEM_NOT_ALLOWED,
                PaymentService.chargeCard(BOB, ref(1), b.getAccountNumber(), ItemID.INVALID_ID, 1L, null));
        if (!r.passed()) return r;
        return assertEquals("used reset by the refused call", 0L, used());
    }

    private TestResult limitExceeded() {
        if (!fixture()) return fail("fixture");
        TestResult r = assertEquals("over", PaymentResult.CARD_LIMIT, charge(BOB, 1_001L));
        if (!r.passed()) return r;
        r = assertEquals("exact limit", PaymentResult.PAID, charge(BOB, 1_000L));
        if (!r.passed()) return r;
        r = assertEquals("one more", PaymentResult.CARD_LIMIT, charge(BOB, 1L));
        if (!r.passed()) return r;
        return assertEquals("zero amount", PaymentResult.INVALID_AMOUNT, charge(BOB, 0L));
    }

    private TestResult itemNotOnCard() {
        if (!fixture()) return fail("fixture");
        ItemID other = null;
        for (ItemID id : manager.getAllowedItems())
            if (!id.equals(money)) { other = id; break; }
        if (other == null) return pass("no second item available, skipped");
        TestResult r = assertEquals("item without limit", PaymentResult.CARD_ITEM_NOT_ALLOWED,
                PaymentService.chargeCard(BOB, ref(1), b.getAccountNumber(), other, 1L, null));
        return r;
    }

    /** BS-330: onlyListed=false lets an item without a limit through (no counter), listed items keep their limit. */
    private TestResult onlyListed() {
        if (!fixture()) return fail("fixture");
        ItemID other = null;
        for (ItemID id : manager.getAllowedItems())
            if (!id.equals(money)) { other = id; break; }
        if (other == null) return pass("no second item available, skipped");
        if (a.getOrCreateBank(other) == null || a.getBank(other).deposit(500L) != BankStatus.SUCCESS) return fail("fund other");
        final ItemID unlisted = other;
        TestResult r = assertTrue("a new card is onlyListed", a.getCard(cardId).onlyListed());
        if (!r.passed()) return r;
        r = assertEquals("listed only: unlisted refused", PaymentResult.CARD_ITEM_NOT_ALLOWED,
                PaymentService.chargeCard(BOB, ref(1), b.getAccountNumber(), unlisted, 50L, null));
        if (!r.passed()) return r;
        CardSpec spec = a.getCard(cardId);
        r = assertEquals("edit to open", PaymentResult.OK, PaymentService.editCard(ALICE, a.getAccountNumber(), cardId,
                spec.name(), spec.tint(), true, spec.users(), spec.limits(), spec.periodMs(), false));
        if (!r.passed()) return r;
        r = assertEquals("open: unlisted pays", PaymentResult.PAID,
                PaymentService.chargeCard(BOB, ref(1), b.getAccountNumber(), unlisted, 50L, null));
        if (!r.passed()) return r;
        r = assertEquals("open: unlisted has no limit", PaymentResult.PAID,
                PaymentService.chargeCard(BOB, ref(1), b.getAccountNumber(), unlisted, 400L, null));
        if (!r.passed()) return r;
        r = assertEquals("open: no counter for the unlisted item", 1, a.getCard(cardId).limits().size());
        if (!r.passed()) return r;
        r = assertEquals("open: funds still checked", PaymentResult.NOT_ENOUGH_FUNDS,
                PaymentService.chargeCard(BOB, ref(1), b.getAccountNumber(), unlisted, 100L, null));
        if (!r.passed()) return r;
        r = assertEquals("open: listed item over its limit", PaymentResult.CARD_LIMIT, charge(BOB, 1_001L));
        if (!r.passed()) return r;
        r = assertEquals("open: listed item within its limit", PaymentResult.PAID, charge(BOB, 1_000L));
        if (!r.passed()) return r;
        CardSpec stored = a.getCard(cardId);
        net.minecraft.nbt.CompoundTag tag = stored.save();
        r = assertTrue("the flag is saved and loaded", !CardSpec.load(tag).onlyListed());
        if (!r.passed()) return r;
        tag.remove("onlyListed");
        r = assertTrue("NBT without the key is onlyListed", CardSpec.load(tag).onlyListed());
        if (!r.passed()) return r;
        r = assertEquals("edit back to listed only", PaymentResult.OK, PaymentService.editCard(ALICE, a.getAccountNumber(),
                cardId, stored.name(), stored.tint(), true, stored.users(), stored.limits(), stored.periodMs(), true));
        if (!r.passed()) return r;
        return assertEquals("listed only again: unlisted refused", PaymentResult.CARD_ITEM_NOT_ALLOWED,
                PaymentService.chargeCard(BOB, ref(1), b.getAccountNumber(), unlisted, 1L, null));
    }

    private TestResult refusalsChangeNothing() {
        if (!fixture()) return fail("fixture");
        long aBefore = a.getBank(money).getBalance(), bBefore = b.getBank(money).getBalance();
        TestResult r = assertEquals("not enough funds", PaymentResult.NOT_ENOUGH_FUNDS, // limit 1000 > balance after drain
                drainThenCharge());
        if (!r.passed()) return r;
        r = assertEquals("no such card", PaymentResult.CARD_NOT_FOUND,
                PaymentService.chargeCard(BOB, new CardRef(a.getAccountNumber(), cardId + 99, 0), b.getAccountNumber(), money, 1L, null));
        if (!r.passed()) return r;
        r = assertEquals("account gone", PaymentResult.NO_SENDER_ACCOUNT,
                PaymentService.chargeCard(BOB, new CardRef(987654321, cardId, 0), b.getAccountNumber(), money, 1L, null));
        if (!r.passed()) return r;
        r = assertEquals("same account", PaymentResult.SAME_ACCOUNT,
                PaymentService.chargeCard(BOB, ref(1), a.getAccountNumber(), money, 1L, null));
        if (!r.passed()) return r;
        return assertTrue("receiver unchanged by the refusals", b.getBank(money).getBalance() == bBefore
                && a.getBank(money).getBalance() <= aBefore);
    }

    private PaymentResult drainThenCharge() {
        ServerBankAccount c = newAccount("B330CC", ALICE);
        c.getOrCreateBank(money);
        PaymentService.CardCreated made = PaymentService.createCard(ALICE, c.getAccountNumber(), "empty", 0, List.of(ALICE),
                List.of(new CardSpec.ItemLimit(money, 1_000L, 0L)), CardSpec.PERIOD_NEVER);
        PaymentResult res = PaymentService.chargeCard(ALICE, new CardRef(c.getAccountNumber(), made.cardId(), 0),
                b.getAccountNumber(), money, 10L, null);
        long usedNow = c.getCard(made.cardId()).getLimit(money).used();
        return usedNow == 0 ? res : PaymentResult.FAILED;
    }

    private TestResult ledgerRows() {
        if (!fixture()) return fail("fixture");
        long lastA = lastRowId(a.getAccountNumber()), lastB = lastRowId(b.getAccountNumber());
        PaymentResult paid = PaymentService.chargeCard(BOB, ref(1), b.getAccountNumber(), money, 250L, "counter 1,2,3");
        if (paid != PaymentResult.PAID) return fail("charge " + paid);
        TestResult r = assertEquals("a TRANSFER sum", -250L, transferSum(a.getAccountNumber(), lastA));
        if (!r.passed()) return r;
        r = assertEquals("b TRANSFER sum", 250L, transferSum(b.getAccountNumber(), lastB));
        if (!r.passed()) return r;
        boolean noted = false;
        for (TransactionLogRecord row : rows(a.getAccountNumber(), lastA))
            if (row.type() == LedgerType.TRANSFER && row.note() != null && row.note().contains("card " + cardId)
                    && row.note().contains("counter 1,2,3")) noted = true;
        return assertTrue("note names the card and the detail", noted);
    }

    // ------------------------------------------------------------------ management

    private TestResult manageRights() {
        if (!fixture()) return fail("fixture");
        int nr = a.getAccountNumber();
        List<CardSpec.ItemLimit> lim = List.of(new CardSpec.ItemLimit(money, 500L, 0L));
        a.addUser(user(EVE), BankPermission.WITHDRAW.getValue()); // WITHDRAW but no MANAGE
        TestResult r = assertEquals("no MANAGE", PaymentResult.NO_PERMISSION,
                PaymentService.createCard(EVE, nr, "x", 0, List.of(EVE), lim, 0).result());
        if (!r.passed()) return r;
        r = assertEquals("non-member", PaymentResult.NO_PERMISSION,
                PaymentService.createCard(UUID.randomUUID(), nr, "x", 0, List.of(), lim, 0).result());
        if (!r.passed()) return r;
        r = assertEquals("admin, not a member", PaymentResult.OK,
                PaymentService.createCard(ADMIN, nr, "adm", 0, List.of(BOB), lim, 0).result());
        if (!r.passed()) return r;
        r = assertEquals("card user who is not a member", PaymentResult.CARD_INVALID,
                PaymentService.createCard(ALICE, nr, "x", 0, List.of(UUID.randomUUID()), lim, 0).result());
        if (!r.passed()) return r;
        r = assertEquals("user without WITHDRAW is fine at stamp time", PaymentResult.OK,
                PaymentService.createCard(ALICE, nr, "x", 0, List.of(CAROL), lim, 0).result());
        if (!r.passed()) return r;
        r = assertEquals("zero limit", PaymentResult.CARD_INVALID,
                PaymentService.createCard(ALICE, nr, "x", 0, List.of(BOB), List.of(new CardSpec.ItemLimit(money, 0L, 0L)), 0).result());
        if (!r.passed()) return r;
        r = assertEquals("duplicate item", PaymentResult.CARD_INVALID,
                PaymentService.createCard(ALICE, nr, "x", 0, List.of(BOB), List.of(lim.get(0), lim.get(0)), 0).result());
        if (!r.passed()) return r;
        r = assertEquals("name too long", PaymentResult.CARD_INVALID,
                PaymentService.createCard(ALICE, nr, "n".repeat(PaymentService.MAX_CARD_NAME + 1), 0, List.of(BOB), lim, 0).result());
        if (!r.passed()) return r;
        return assertEquals("negative period", PaymentResult.CARD_INVALID,
                PaymentService.createCard(ALICE, nr, "x", 0, List.of(BOB), lim, -1).result());
    }

    private TestResult editDeleteReset() {
        if (!fixture()) return fail("fixture");
        int nr = a.getAccountNumber();
        charge(BOB, 300L);
        CardSpec c = a.getCard(cardId);
        TestResult r = assertEquals("edit", PaymentResult.OK, PaymentService.editCard(ALICE, nr, cardId, "renamed", 0xABCDEF,
                true, List.of(BOB), List.of(new CardSpec.ItemLimit(money, 2_000L, 0L)), CardSpec.PERIOD_WEEK));
        if (!r.passed()) return r;
        CardSpec e = a.getCard(cardId);
        r = assertTrue("fields changed", e.name().equals("renamed") && e.tint() == 0xABCDEF && e.periodMs() == CardSpec.PERIOD_WEEK
                && e.users().equals(List.of(BOB)) && e.getLimit(money).limit() == 2_000L && e.anchorMs() == c.anchorMs());
        if (!r.passed()) return r;
        r = assertEquals("used kept for the item that stays", 300L, used());
        if (!r.passed()) return r;
        r = assertEquals("ALICE no longer listed", PaymentResult.CARD_NOT_USER, charge(ALICE, 1L));
        if (!r.passed()) return r;
        r = assertEquals("edit by a non-manager", PaymentResult.NO_PERMISSION, PaymentService.editCard(CAROL, nr, cardId,
                "x", 0, true, List.of(BOB), e.limits(), 0));
        if (!r.passed()) return r;
        r = assertEquals("edit unknown card", PaymentResult.CARD_NOT_FOUND, PaymentService.editCard(ALICE, nr, cardId + 50,
                "x", 0, true, List.of(BOB), e.limits(), 0));
        if (!r.passed()) return r;
        r = assertEquals("reset by a non-manager", PaymentResult.NO_PERMISSION, PaymentService.resetCardUsed(CAROL, nr, cardId));
        if (!r.passed()) return r;
        r = assertEquals("reset", PaymentResult.OK, PaymentService.resetCardUsed(ALICE, nr, cardId));
        if (!r.passed()) return r;
        r = assertEquals("used 0", 0L, used());
        if (!r.passed()) return r;
        r = assertEquals("delete by a non-manager", PaymentResult.NO_PERMISSION, PaymentService.deleteCard(CAROL, nr, cardId));
        if (!r.passed()) return r;
        r = assertEquals("delete", PaymentResult.OK, PaymentService.deleteCard(ALICE, nr, cardId));
        if (!r.passed()) return r;
        r = assertEquals("every copy dead", PaymentResult.CARD_NOT_FOUND, charge(BOB, 1L));
        if (!r.passed()) return r;
        return assertEquals("delete again", PaymentResult.CARD_NOT_FOUND, PaymentService.deleteCard(ALICE, nr, cardId));
    }

    private TestResult accountDeleted() {
        if (!fixture()) return fail("fixture");
        int nr = a.getAccountNumber();
        manager.deleteBankAccount(nr);
        return assertEquals("charge after account deletion", PaymentResult.NO_SENDER_ACCOUNT,
                PaymentService.chargeCard(BOB, new CardRef(nr, cardId, 0), b.getAccountNumber(), money, 1L, null));
    }

    // ------------------------------------------------------------------ requests

    private Output call(Input in, String slave, UUID who) {
        return req.handleOnMasterServer(in, slave, who).join();
    }

    private CardEdit edit(boolean enabled) {
        return new CardEdit("req", 0x010203, enabled, List.of(BOB), List.of(new CardSpec.ItemLimit(money, 500L, 0L)),
                CardSpec.PERIOD_DAY, true);
    }

    private Input cardInput(Op op, long id) {
        return new Input(op, a.getAccountNumber(), 0, id, money, 0, 0, 0, false, "", 0, 0, edit(true));
    }

    private TestResult untrustedMutations() {
        if (!fixture()) return fail("fixture");
        int cards = a.getCards().size();
        charge(BOB, 100L);
        long aBefore = a.getBank(money).getBalance();
        Input[] ops = {
                cardInput(Op.CARD_CREATE, 0), cardInput(Op.CARD_EDIT, cardId), cardInput(Op.CARD_DELETE, cardId),
                cardInput(Op.CARD_RESET, cardId),
                new Input(Op.CARD_CHARGE, a.getAccountNumber(), b.getAccountNumber(), cardId, money, 10L, 0, 0, false, "", 0, 0)
        };
        for (Input in : ops)
            for (UUID who : List.of(ALICE, BOB, ADMIN)) {
                Output o = call(in, UNTRUSTED, who);
                if (o.result() != PaymentResult.NO_PERMISSION) return fail(in.op() + " from an untrusted slave returned " + o.result());
            }
        CardSpec c = a.getCard(cardId);
        return assertTrue("nothing changed", a.getCards().size() == cards && c != null && c.name().equals("shop")
                && c.getLimit(money).used() == 100L && a.getBank(money).getBalance() == aBefore);
    }

    private TestResult chargeViaRequest() {
        if (!fixture()) return fail("fixture");
        Input charge = new Input(Op.CARD_CHARGE, a.getAccountNumber(), b.getAccountNumber(), cardId, money, 40L, 0, 0, false, "", 0, 0);
        TestResult r = assertEquals("direct client packet", PaymentResult.NO_PERMISSION, call(charge, "", BOB).result());
        if (!r.passed()) return r;
        // a client on a trusted slave: the slave forwards its packet unread, so the master sees the slave id and the player
        r = assertEquals("client packet forwarded by a trusted slave", PaymentResult.NO_PERMISSION, call(charge, TRUSTED, BOB).result());
        if (!r.passed()) return r;
        r = assertEquals("client packet forwarded by a trusted slave, stamp", PaymentResult.NO_PERMISSION,
                call(cardInput(Op.CARD_STAMP, 0), TRUSTED, ALICE).result());
        if (!r.passed()) return r;
        CardBlockRequest block = new CardBlockRequest();
        r = assertTrue("the block request is never routed, so a slave answers a client packet itself", !block.needsRoutingToMaster());
        if (!r.passed()) return r;
        r = assertEquals("client packet of the block request", PaymentResult.NO_PERMISSION, block.handleOnServer(charge, null).join().result());
        if (!r.passed()) return r;
        r = assertEquals("block request without a slave", PaymentResult.NO_PERMISSION, block.handleOnMasterServer(charge, "", BOB).join().result());
        if (!r.passed()) return r;
        r = assertEquals("trusted slave's counter", PaymentResult.PAID, block.handleOnMasterServer(charge, TRUSTED, BOB).join().result());
        if (!r.passed()) return r;
        r = assertEquals("used", 40L, used());
        if (!r.passed()) return r;
        r = assertEquals("mutations work direct: create", PaymentResult.OK, call(cardInput(Op.CARD_CREATE, 0), "", ALICE).result());
        if (!r.passed()) return r;
        Output made = call(cardInput(Op.CARD_CREATE, 0), TRUSTED, ALICE);
        r = assertTrue("create via trusted slave returns the id", made.result() == PaymentResult.OK && made.id() > 0
                && a.getCard((int) made.id()) != null);
        if (!r.passed()) return r;
        r = assertEquals("edit", PaymentResult.OK, call(cardInput(Op.CARD_EDIT, made.id()), "", ALICE).result());
        if (!r.passed()) return r;
        r = assertEquals("non-manager edit", PaymentResult.NO_PERMISSION, call(cardInput(Op.CARD_EDIT, made.id()), "", CAROL).result());
        if (!r.passed()) return r;
        r = assertEquals("reset", PaymentResult.OK, call(cardInput(Op.CARD_RESET, made.id()), "", ALICE).result());
        if (!r.passed()) return r;
        return assertEquals("delete", PaymentResult.OK, call(cardInput(Op.CARD_DELETE, made.id()), "", ALICE).result());
    }

    private TestResult reads() {
        if (!fixture()) return fail("fixture");
        Input list = Input.of(Op.CARD_LIST, a.getAccountNumber());
        TestResult r = assertEquals("list by a non-member", PaymentResult.NO_PERMISSION, call(list, "", EVE).result());
        if (!r.passed()) return r;
        r = assertEquals("list by a card user who is a member", PaymentResult.OK, call(list, "", CAROL).result());
        if (!r.passed()) return r;
        r = assertEquals("forged admin through an untrusted slave", PaymentResult.NO_PERMISSION, call(list, UNTRUSTED, ADMIN).result());
        if (!r.passed()) return r;
        Output o = call(list, "", ALICE);
        r = assertTrue("list content", o.cards().size() == 1 && o.cards().get(0).cardId() == cardId
                && o.cards().get(0).limits().get(0).limit() == 1_000L && o.cards().get(0).users().size() == 3
                && o.cards().get(0).nextResetMs() == T0 + CardSpec.PERIOD_DAY);
        if (!r.passed()) return r;
        Input info = new Input(Op.CARD_INFO, a.getAccountNumber(), 0, cardId, money, 0, 0, 0, false, "", 0, 0);
        r = assertEquals("info by a non-member, not listed", PaymentResult.CARD_NOT_MEMBER, call(info, "", EVE).result());
        if (!r.passed()) return r;
        // BS-341: a listed card user who left the account sees no card info, only the refusal
        a.removeUser(CAROL);
        relist(CAROL); // a card saved before BS-355
        Output gone = call(info, "", CAROL);
        r = assertTrue("info by a listed ex-member refused, no data", gone.result() == PaymentResult.CARD_NOT_MEMBER && gone.cards().isEmpty());
        if (!r.passed()) return r;
        // BS-348: the live tint follows the saved card, readable by anyone, and carries nothing else
        Input tintIn = new Input(Op.CARD_TINT, a.getAccountNumber(), 0, cardId, money, 0, 0, 0, false, "", 0, 0);
        a.replaceCard(a.getCard(cardId).withTint(0x123456));
        Output tint = call(tintIn, "", EVE);
        r = assertTrue("tint read by a non-member, saved color only", tint.result() == PaymentResult.OK
                && tint.id() == 0x123456 && tint.cards().isEmpty());
        if (!r.passed()) return r;
        charge(BOB, 200L);
        now[0] = T0 + CardSpec.PERIOD_DAY + 1;
        Output after = call(info, "", BOB);
        return assertTrue("info shows the reset used value and the next reset", after.cards().get(0).limits().get(0).used() == 0
                && after.cards().get(0).nextResetMs() == T0 + 2 * CardSpec.PERIOD_DAY);
    }

    /** BS-361: edit, delete and reset by an admin who is not on the account. */
    private TestResult adminWithoutBypass() {
        if (!fixture()) return fail("fixture");
        int nr = a.getAccountNumber();
        CardSpec c = a.getCard(cardId);
        TestResult r = assertEquals("edit without bypass", PaymentResult.NO_PERMISSION, PaymentService.editCard(ADMIN, nr,
                cardId, "adm", 0, false, c.users(), c.limits(), c.periodMs(), true, false));
        if (!r.passed()) return r;
        r = assertEquals("reset without bypass", PaymentResult.NO_PERMISSION, PaymentService.resetCardUsed(ADMIN, nr, cardId, false));
        if (!r.passed()) return r;
        r = assertEquals("delete without bypass", PaymentResult.NO_PERMISSION, PaymentService.deleteCard(ADMIN, nr, cardId, false));
        if (!r.passed()) return r;
        r = assertEquals("edit with bypass", PaymentResult.OK, PaymentService.editCard(ADMIN, nr, cardId, "adm", 0, false,
                c.users(), c.limits(), c.periodMs(), true, true));
        if (!r.passed()) return r;
        r = assertEquals("reset with bypass", PaymentResult.OK, PaymentService.resetCardUsed(ADMIN, nr, cardId, true));
        if (!r.passed()) return r;
        r = assertEquals("delete with bypass", PaymentResult.OK, PaymentService.deleteCard(ADMIN, nr, cardId, true));
        if (!r.passed()) return r;
        if (!fixture()) return fail("fixture");
        Input flagged = new Input(Op.CARD_EDIT, a.getAccountNumber(), 0, cardId, money, 0, 0, 0, true, "", 0, 0, edit(true));
        return assertEquals("PaymentRequest has no admin bypass, whatever the flag says", PaymentResult.NO_PERMISSION,
                call(flagged, "", ADMIN).result());
    }

    private Input manageInput(Op op, boolean creative) {
        return new Input(op, a.getAccountNumber(), 0, cardId, money, 0, 0, 0, creative, "", 0, 0, edit(true));
    }

    private PaymentResult manage(Input in, String slave, UUID who) {
        return new CardManageRequest().handleOnMasterServer(in, slave, who).join().result();
    }

    private TestResult manageRequest() {
        if (!fixture()) return fail("fixture");
        for (Op op : List.of(Op.CARD_EDIT, Op.CARD_RESET, Op.CARD_DELETE)) {
            TestResult r = assertEquals(op + " admin, survival", PaymentResult.NO_PERMISSION, manage(manageInput(op, false), "", ADMIN));
            if (!r.passed()) return r;
            r = assertEquals(op + " untrusted slave", PaymentResult.NO_PERMISSION, manage(manageInput(op, true), UNTRUSTED, ADMIN));
            if (!r.passed()) return r;
        }
        TestResult r = assertEquals("manager, survival", PaymentResult.OK, manage(manageInput(Op.CARD_EDIT, false), "", ALICE));
        if (!r.passed()) return r;
        r = assertEquals("admin, creative, trusted slave", PaymentResult.OK, manage(manageInput(Op.CARD_RESET, true), TRUSTED, ADMIN));
        if (!r.passed()) return r;
        r = assertEquals("not a card op", PaymentResult.NO_PERMISSION, manage(manageInput(Op.CARD_CREATE, true), "", ADMIN));
        if (!r.passed()) return r;
        r = assertEquals("no card created", 1, a.getCards().size());
        if (!r.passed()) return r;
        return assertEquals("admin, creative", PaymentResult.OK, manage(manageInput(Op.CARD_DELETE, true), "", ADMIN));
    }

    /** The server takes the creative flag from the player, never from the packet. Uses the first online player. */
    private TestResult manageRequestClientFlag() {
        if (!fixture()) return fail("fixture");
        if (getServer() == null || getServer().getPlayerList().getPlayers().isEmpty()) return skip("no online player");
        ServerPlayer player = getServer().getPlayerList().getPlayers().get(0);
        UUID uuid = player.getUUID();
        if (a.hasUser(uuid)) return fail("test player is a member of the fixture account");
        GameType mode = player.gameMode.getGameModeForPlayer();
        boolean existed = manager.userExists(uuid);
        if (!existed) manager.addUser(new User(uuid, player.getGameProfile().getName())); // mc<=1.21.8
        //if (!existed) manager.addUser(new User(uuid, player.getGameProfile().name())); // mc>=1.21.9
        boolean admin = manager.isBanksystemAdmin(uuid);
        try {
            manager.setBanksystemAdminMode(uuid, true);
            player.setGameMode(GameType.SURVIVAL);
            TestResult r = assertEquals("survival, client claims creative", PaymentResult.NO_PERMISSION,
                    new CardManageRequest().handleOnServer(manageInput(Op.CARD_RESET, true), player).join().result());
            if (!r.passed()) return r;
            player.setGameMode(GameType.CREATIVE);
            return assertEquals("creative, client flag false", PaymentResult.OK,
                    new CardManageRequest().handleOnServer(manageInput(Op.CARD_RESET, false), player).join().result());
        } finally {
            player.setGameMode(mode);
            manager.setBanksystemAdminMode(uuid, admin);
            if (!existed) manager.removeUser(uuid);
        }
    }

    // ------------------------------------------------------------------ ledger helpers

    private long lastRowId(int nr) {
        List<TransactionLogRecord> rows = rows(nr, 0);
        return rows.isEmpty() ? 0L : rows.get(0).id();
    }

    private long transferSum(int nr, long last) {
        long sum = 0;
        for (TransactionLogRecord r : rows(nr, last))
            if (r.type() == LedgerType.TRANSFER && r.itemId() == money.getShort()) sum += r.amount();
        return sum;
    }

    private List<TransactionLogRecord> rows(int nr, long last) {
        try {
            return BankSystemModBackend.getTransactionLogManager().getByAccount(nr, 0).get(10, TimeUnit.SECONDS).stream()
                    .filter(r -> r.id() > last).toList();
        } catch (Exception e) {
            return List.of();
        }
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
