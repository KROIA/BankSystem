package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bank.BankStatus;
import net.kroia.banksystem.api.bankmanager.IBankManager;
import net.kroia.banksystem.api.ledger.LedgerActor;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.banking.card.CardSpec;
import net.kroia.banksystem.banking.payment.PaymentResult;
import net.kroia.banksystem.banking.payment.PaymentService;
import net.kroia.banksystem.integration.stockmarket.StockMarketBridge;
import net.kroia.banksystem.minecraft.block.BankSystemBlocks;
import net.kroia.banksystem.minecraft.component.CardRef;
import net.kroia.banksystem.minecraft.entity.custom.ShopCounterBlockEntity;
import net.kroia.banksystem.minecraft.entity.custom.ShopCounterBlockEntity.State;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.networking.entity.ShopCounterViewPacket;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.testing.LiveStateGuard;
import net.kroia.banksystem.util.ItemID;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * BS-330 C5: the shop counter's server logic, driven through the block entity without a GUI (sessions are UUIDs; the
 * test replaces the online/distance check with {@code alive_forTesting}).
 * <p>
 * <b>Configs / server type:</b> category BOTH. The bank tests (state machine, charge, refusals, config, admin) need the
 * master and skip on a slave. {@code default_item_follows_bridge_each_call}, {@code trading_currency_real_bridge},
 * {@code state_survives_save_load} and {@code slave_*} run in every config (sp, mp, slave, spslave, ...); the slave
 * tests skip on the master. The real master-vs-slave trading currency can only be compared when StockMarket is loaded
 * (joint run); without it the bridge must answer INVALID_ID and the counter must fall back to banksystem:money.
 */
public class ShopCounterTests extends TestSuite {

    private static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-00000000c350"); // owner
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-00000000c351");   // worker
    private static final UUID CAROL = UUID.fromString("00000000-0000-0000-0000-00000000c352"); // customer
    private static final UUID EVE = UUID.fromString("00000000-0000-0000-0000-00000000c353");   // stranger
    private static final UUID ADMIN = UUID.fromString("00000000-0000-0000-0000-00000000c354");
    private static final UUID DAVE = UUID.fromString("00000000-0000-0000-0000-00000000c355");  // second customer
    private static final List<UUID> ALL = List.of(ALICE, BOB, CAROL, EVE, ADMIN, DAVE);

    private ServerBankManager manager;
    private LiveStateGuard stateGuard;
    private final List<Integer> accounts = new ArrayList<>();
    private final List<ShopCounterViewPacket.View> views = new CopyOnWriteArrayList<>();
    private ItemID money;
    private ServerBankAccount shop, cust;
    private int cardId;
    private ServerLevel level;
    private BlockPos pos;
    private ShopCounterBlockEntity be;

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.LIFECYCLE;
    }

    @Override
    public void registerTests() {
        addTest("state_machine_cancel_keeps_amount", this::stateMachine);
        addTest("card_charge_happy_path", this::happyPath);
        addTest("card_data_only_for_card_users", this::cardDataOnlyForUsers); // BS-359
        addTest("config_mode_blocks_customer_and_payments", this::configMode);
        addTest("session_locks", this::sessionLocks);
        addTest("charge_refusals_limit_frozen_wrong_card_not_user", this::refusals);
        addTest("target_needs_owner_deposit_and_is_rechecked", this::targetDeposit);
        addTest("admin_config_and_workers", this::adminAndWorkers);
        addTest("admin_bypass_needs_creative_and_configured_opens_entry", this::adminCreative);
        addTest("customer_reopening_sees_no_last_payment", this::customerPrivacy);
        addTest("block_removed_closes_sessions", this::removed);
        addTest("owner_item_overrides_default", this::ownerItem);
        addTest("offer_freezes_the_payment_item", this::offerFreezesItem);
        addTest("state_survives_save_load", this::saveLoad);
        addTest("unload_during_charge_closes_the_offer", this::unloadDuringCharge); // BS-372
        addTest("changed_offer_is_not_charged", this::changedOffer); // BS-372
        addTest("default_item_follows_bridge_each_call", this::defaultItemNoCache);
        addTest("trading_currency_real_bridge", this::realBridge);
        addTest("slave_untrusted_refuses_card_charge", this::slaveUntrusted);
    }

    // ------------------------------------------------------------------ setup

    private static boolean isSlave() {
        return BankSystemModBackend.getInstances_forTesting().isSlaveServer;
    }

    @Override
    public void setup() {
        if (getServer() == null) return;
        ShopCounterBlockEntity.alive_forTesting = u -> true;
        ShopCounterBlockEntity.creative_forTesting = u -> true;
        ShopCounterViewPacket.sent_forTesting = (u, v) -> views.add(v);
        level = getServer().overworld();
        pos = level.getSharedSpawnPos().offset(5, 40, 5); // mc<=1.21.8
        //pos = level.getRespawnData().pos().offset(5, 40, 5); // mc>=1.21.9
        IBankManager bm = BankSystemMod.getAPI().getServerBankManager();
        if (bm == null || !(bm.getSync() instanceof ServerBankManager sbm)) return; // slave: no sync manager
        manager = sbm;
        stateGuard = LiveStateGuard.capture(manager);
        money = MoneyItem.getItemID();
        for (UUID u : ALL)
            if (!manager.userExists(u)) manager.addUser(new User(u, "B330S" + u.toString().substring(31)));
        manager.getUserByUUID(ADMIN).setBanksystemAdmin(true);
    }

    @Override
    public void teardown() {
        ShopCounterBlockEntity.alive_forTesting = null;
        ShopCounterBlockEntity.creative_forTesting = null;
        ShopCounterViewPacket.sent_forTesting = null;
        StockMarketBridge.setTradingCurrencyTestHook(null);
        PaymentService.setClock(null);
        if (level != null) {
            level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        }
        try {
            if (manager == null) return;
            for (int nr : accounts) {
                manager.setAccountFrozen(nr, false, LedgerActor.system());
                manager.deleteBankAccount(nr);
            }
            for (UUID u : ALL) manager.removeUser(u);
        } finally {
            accounts.clear();
            LiveStateGuard.restore(stateGuard);
            stateGuard = null;
        }
    }

    private ServerBankAccount newAccount(String name, UUID owner) {
        var existing = manager.getBankAccountByName(name);
        if (existing != null) manager.deleteBankAccount(existing.getAccountNumber());
        if (!(manager.createBankAccount(name) instanceof ServerBankAccount acc)) return null;
        acc.addUser(manager.getUserByUUID(owner), BankPermission.getAllPermissions());
        accounts.add(acc.getAccountNumber());
        return acc;
    }

    /** Places a fresh counter (owner ALICE, in config mode) and, on the master, the accounts and the card. */
    private boolean place(boolean withBank) {
        views.clear();
        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(pos, BankSystemBlocks.SHOP_COUNTER_BLOCK.get().defaultBlockState());
        if (!(level.getBlockEntity(pos) instanceof ShopCounterBlockEntity b)) return false;
        be = b;
        be.setOwner(ALICE, "Alice");
        if (!withBank) return true;
        for (int nr : accounts) {
            manager.setAccountFrozen(nr, false, LedgerActor.system());
            manager.deleteBankAccount(nr);
        }
        accounts.clear();
        shop = newAccount("B330SHOP", ALICE);
        cust = newAccount("B330CUST", CAROL);
        if (shop == null || cust == null) return false;
        shop.getOrCreateBank(money);
        if (cust.getOrCreateBank(money) == null || cust.getBank(money).deposit(10_000L) != BankStatus.SUCCESS) return false;
        PaymentService.CardCreated c = PaymentService.createCard(CAROL, cust.getAccountNumber(), "shopper", 0x112233,
                List.of(CAROL), List.of(new CardSpec.ItemLimit(money, 1_000L, 0L)), CardSpec.PERIOD_DAY);
        cardId = c.cardId();
        return c.result() == PaymentResult.OK && cardId > 0;
    }

    /** place() + target set + config off + staff session closed. */
    private boolean ready() {
        if (!place(true)) return false;
        if (be.openStaff(ALICE) != null) return false;
        if (await(be.setTarget(ALICE, shop.getAccountNumber()), 30_000) != null) return false;
        if (be.setConfigMode(ALICE, false) != null) return false;
        be.close(ALICE);
        return true;
    }

    private CardRef ref() { return new CardRef(cust.getAccountNumber(), cardId, 0xFFFFFF); }

    private static String text(Component c) { return c == null ? null : c.getString(); }

    private TestResult ok(String what, Component refusal) {
        return assertNull(what + (refusal == null ? "" : " refused: " + refusal.getString()), refusal);
    }

    private TestResult refused(String what, Component refusal) {
        return assertNotNull(what + " should be refused", refusal);
    }

    private long balance(ServerBankAccount a) {
        var b = a.getBank(money);
        return b == null ? 0 : b.getBalance();
    }

    // ------------------------------------------------------------------ tests

    private TestResult stateMachine() {
        if (manager == null) return skip("needs the master");
        if (!ready()) return fail("fixture");
        TestResult r = ok("open staff", be.openStaff(ALICE));
        if (!r.passed()) return r;
        r = assertEquals("ENTRY", State.ENTRY, be.getState());
        if (!r.passed()) return r;
        r = ok("amount", be.setAmount(ALICE, 500));
        if (!r.passed()) return r;
        r = ok("send", be.sendOffer(ALICE));
        if (!r.passed()) return r;
        r = assertEquals("PENDING", State.PENDING, be.getState());
        if (!r.passed()) return r;
        r = refused("amount change while pending", be.setAmount(ALICE, 600));
        if (!r.passed()) return r;
        r = ok("cancel", be.cancelOffer(ALICE));
        if (!r.passed()) return r;
        r = assertEquals("back in ENTRY", State.ENTRY, be.getState());
        if (!r.passed()) return r;
        r = assertEquals("cancel keeps the amount", 500L, be.getAmount());
        if (!r.passed()) return r;
        be.setAmount(ALICE, 0);
        r = refused("send without amount", be.sendOffer(ALICE));
        if (!r.passed()) return r;
        r = refused("back from ENTRY", be.backToEntry(ALICE));
        if (!r.passed()) return r;
        return pass("ENTRY -> PENDING -> cancel -> ENTRY with the amount kept");
    }

    private TestResult happyPath() {
        if (manager == null) return skip("needs the master");
        if (!ready()) return fail("fixture");
        be.openStaff(ALICE);
        be.setAmount(ALICE, 500);
        be.sendOffer(ALICE);
        TestResult r = ok("customer opens", be.openCustomer(CAROL, ref()));
        if (!r.passed()) return r;
        r = ok("accept", be.accept(CAROL, ref()));
        if (!r.passed()) return r;
        r = assertEquals("RESULT", State.RESULT, be.getState());
        if (!r.passed()) return r;
        r = assertEquals("customer text", ShopCounterBlockEntity.KEY_PAID, be.getResultCustomer());
        if (!r.passed()) return r;
        r = assertEquals("worker text", ShopCounterBlockEntity.KEY_PAID, be.getResultWorker());
        if (!r.passed()) return r;
        r = assertEquals("shop got it", 500L, balance(shop));
        if (!r.passed()) return r;
        r = assertEquals("payer paid it", 9_500L, balance(cust));
        if (!r.passed()) return r;
        r = assertEquals("card used", 500L, cust.getCard(cardId).getLimit(money).used());
        if (!r.passed()) return r;
        // both sides saw the result, the customer view carries balance / limit, the worker view does not
        ShopCounterViewPacket.View cv = last(CAROL), wv = last(ALICE);
        if (cv == null || wv == null) return fail("no view pushed");
        r = assertEquals("customer view limit", 1_000L, cv.cardLimit());
        if (!r.passed()) return r;
        r = assertEquals("worker view hides balance", -1L, wv.balance());
        if (!r.passed()) return r;
        r = ok("back", be.backToEntry(ALICE));
        if (!r.passed()) return r;
        return assertEquals("amount cleared after a paid offer", 0L, be.getAmount());
    }

    private ShopCounterViewPacket.View last(UUID viewer) {
        // views are not keyed by viewer in the hook: the last view with the viewer's screen type
        ShopCounterBlockEntity.Screen want = viewer.equals(CAROL) || viewer.equals(DAVE)
                ? ShopCounterBlockEntity.Screen.CUSTOMER : ShopCounterBlockEntity.Screen.CHECKOUT;
        for (int i = views.size() - 1; i >= 0; i--) if (views.get(i).screen() == want) return views.get(i);
        return null;
    }

    /** BS-359: the card's user sees balance, name and limit; a holder who is not listed sees none. */
    private TestResult cardDataOnlyForUsers() {
        if (manager == null) return skip("needs the master");
        if (!ready()) return fail("fixture");
        TestResult r = ok("CAROL opens", be.openCustomer(CAROL, ref()));
        if (!r.passed()) return r;
        ShopCounterViewPacket.View v = last(CAROL);
        if (v == null) return fail("no view for CAROL");
        r = assertEquals("user: balance, name, limit", "10000 shopper 1000", v.balance() + " " + v.cardName() + " " + v.cardLimit());
        if (!r.passed()) return r;
        be.close(CAROL);
        r = holderSeesNothing("not listed, not a member");
        if (!r.passed()) return r;
        cust.addUser(manager.getUserByUUID(DAVE), BankPermission.getAllPermissions());
        return holderSeesNothing("a member who is not listed on the card");
    }

    private TestResult holderSeesNothing(String what) {
        views.clear();
        TestResult r = ok("DAVE opens", be.openCustomer(DAVE, ref()));
        if (!r.passed()) return r;
        ShopCounterViewPacket.View v = last(DAVE);
        be.close(DAVE);
        if (v == null) return fail("no view for DAVE");
        return assertEquals(what, "-1 '' -1 -1", v.balance() + " '" + v.cardName() + "' " + v.cardLimit() + " " + v.cardUsed());
    }

    private TestResult configMode() {
        if (manager == null) return skip("needs the master");
        if (!ready()) return fail("fixture");
        be.openStaff(ALICE);
        be.setAmount(ALICE, 300);
        be.sendOffer(ALICE);
        be.openCustomer(CAROL, ref());
        TestResult r = refused("worker BOB may not switch config mode", be.setConfigMode(BOB, true));
        if (!r.passed()) return r;
        r = ok("owner switches config on", be.setConfigMode(ALICE, true));
        if (!r.passed()) return r;
        r = assertNull("customer session ended", be.getCustomerSession());
        if (!r.passed()) return r;
        r = refused("customer open in config mode", be.openCustomer(CAROL, ref()));
        if (!r.passed()) return r;
        r = refused("accept in config mode", be.accept(CAROL, ref()));
        if (!r.passed()) return r;
        r = ok("cancel still works", be.cancelOffer(ALICE));
        if (!r.passed()) return r;
        r = refused("send in config mode", be.sendOffer(ALICE));
        if (!r.passed()) return r;
        r = assertEquals("amount kept", 300L, be.getAmount());
        if (!r.passed()) return r;
        r = refused("amount in config mode", be.setAmount(ALICE, 100));
        if (!r.passed()) return r;
        r = assertEquals("nothing paid", 0L, balance(shop));
        if (!r.passed()) return r;
        be.close(ALICE);
        r = refused("worker BOB opens in config mode", be.openStaff(BOB));
        if (!r.passed()) return r;
        r = ok("owner back in", be.openStaff(ALICE));
        if (!r.passed()) return r;
        return ok("config off", be.setConfigMode(ALICE, false));
    }

    private TestResult sessionLocks() {
        if (manager == null) return skip("needs the master");
        if (!ready()) return fail("fixture");
        be.setConfigMode(ALICE, false);
        // BOB becomes a worker
        be.openStaff(ALICE);
        be.setConfigMode(ALICE, true);
        TestResult r = ok("add worker", await(be.addWorker(ALICE, BOB), 30_000));
        if (!r.passed()) return r;
        be.setConfigMode(ALICE, false);
        be.close(ALICE);
        r = ok("BOB opens", be.openStaff(BOB));
        if (!r.passed()) return r;
        r = refused("ALICE blocked by BOB's session", be.openStaff(ALICE));
        if (!r.passed()) return r;
        r = refused("stranger EVE", be.openStaff(EVE));
        if (!r.passed()) return r;
        r = refused("ALICE cannot act without a session", be.setAmount(ALICE, 5));
        if (!r.passed()) return r;
        be.close(BOB);
        r = ok("ALICE opens after BOB closed", be.openStaff(ALICE));
        if (!r.passed()) return r;
        r = ok("customer CAROL", be.openCustomer(CAROL, ref()));
        if (!r.passed()) return r;
        r = refused("second customer DAVE", be.openCustomer(DAVE, ref()));
        if (!r.passed()) return r;
        ShopCounterBlockEntity.alive_forTesting = u -> !u.equals(CAROL); // CAROL logged out / walked away
        r = ok("dead customer session is freed", be.openCustomer(DAVE, ref()));
        ShopCounterBlockEntity.alive_forTesting = u -> true;
        if (!r.passed()) return r;
        return assertEquals("DAVE holds it", DAVE, be.getCustomerSession());
    }

    private TestResult refusals() {
        if (manager == null) return skip("needs the master");
        if (!ready()) return fail("fixture");
        be.openStaff(ALICE);
        be.setAmount(ALICE, 2_000); // over the 1000 limit
        be.sendOffer(ALICE);
        be.openCustomer(CAROL, ref());
        TestResult r = refused("wrong card held", be.accept(CAROL, new CardRef(cust.getAccountNumber(), cardId + 1, 0)));
        if (!r.passed()) return r;
        r = refused("no card held", be.accept(CAROL, null));
        if (!r.passed()) return r;
        r = assertEquals("still pending", State.PENDING, be.getState());
        if (!r.passed()) return r;
        r = ok("accept over the limit is sent", be.accept(CAROL, ref()));
        if (!r.passed()) return r;
        r = assertEquals("limit text for the customer", "message.banksystem.payment_result_card_limit", be.getResultCustomer());
        if (!r.passed()) return r;
        r = assertEquals("worker only sees failed", ShopCounterBlockEntity.KEY_FAILED, be.getResultWorker());
        if (!r.passed()) return r;
        r = assertEquals("nothing moved", 10_000L, balance(cust));
        if (!r.passed()) return r;
        // frozen: own line for both
        be.backToEntry(ALICE);
        be.setAmount(ALICE, 100);
        be.sendOffer(ALICE);
        manager.setAccountFrozen(cust.getAccountNumber(), true, LedgerActor.system());
        r = ok("accept on a frozen account", be.accept(CAROL, ref()));
        manager.setAccountFrozen(cust.getAccountNumber(), false, LedgerActor.system());
        if (!r.passed()) return r;
        r = assertEquals("frozen customer line", ShopCounterBlockEntity.KEY_FROZEN, be.getResultCustomer());
        if (!r.passed()) return r;
        r = assertEquals("frozen worker line", ShopCounterBlockEntity.KEY_FROZEN, be.getResultWorker());
        if (!r.passed()) return r;
        // not listed on the card
        be.backToEntry(ALICE);
        be.sendOffer(ALICE);
        be.close(CAROL);
        be.openCustomer(EVE, ref());
        r = ok("EVE holds a copy but is not listed", be.accept(EVE, ref()));
        if (!r.passed()) return r;
        r = assertEquals("not a card user", "message.banksystem.payment_result_card_not_user", be.getResultCustomer());
        if (!r.passed()) return r;
        // declined
        be.backToEntry(ALICE);
        be.sendOffer(ALICE);
        r = ok("decline", be.decline(EVE));
        if (!r.passed()) return r;
        r = assertEquals("declined for both", ShopCounterBlockEntity.KEY_DECLINED, be.getResultWorker());
        if (!r.passed()) return r;
        return assertEquals("balance untouched", 10_000L, balance(cust));
    }

    private TestResult targetDeposit() {
        if (manager == null) return skip("needs the master");
        if (!place(true)) return fail("fixture");
        be.openStaff(ALICE);
        ServerBankAccount other = newAccount("B330OTHER", CAROL); // ALICE has no rights there
        TestResult r = refused("target without DEPOSIT", await(be.setTarget(ALICE, other.getAccountNumber()), 30_000));
        if (!r.passed()) return r;
        r = assertEquals("target unchanged", 0, be.getTargetAccount());
        if (!r.passed()) return r;
        r = ok("own account", await(be.setTarget(ALICE, shop.getAccountNumber()), 30_000));
        if (!r.passed()) return r;
        be.setConfigMode(ALICE, false);
        be.setAmount(ALICE, 100);
        be.sendOffer(ALICE);
        be.openCustomer(CAROL, ref());
        shop.addUser(manager.getUserByUUID(ALICE), BankPermission.WITHDRAW.getValue()); // loses DEPOSIT
        r = ok("accept", be.accept(CAROL, ref()));
        if (!r.passed()) return r;
        r = assertEquals("charge-time recheck", ShopCounterBlockEntity.KEY_TARGET, be.getResultCustomer());
        if (!r.passed()) return r;
        return assertEquals("nothing moved", 10_000L, balance(cust));
    }

    private TestResult adminAndWorkers() {
        if (manager == null) return skip("needs the master");
        if (!ready()) return fail("fixture");
        TestResult r = refused("stranger", be.openStaff(EVE));
        if (!r.passed()) return r;
        r = ok("admin opens", be.openStaff(ADMIN));
        if (!r.passed()) return r;
        // BS-342: a configured counter opens in entry mode; the admin switches to config mode explicitly
        r = assertTrue("configured counter opens in entry mode", !be.isConfigMode());
        if (!r.passed()) return r;
        r = ok("admin enters config mode", be.setConfigMode(ADMIN, true));
        if (!r.passed()) return r;
        r = assertTrue("config mode on", be.isConfigMode());
        if (!r.passed()) return r;
        r = ok("admin adds BOB", await(be.addWorker(ADMIN, BOB), 30_000));
        if (!r.passed()) return r;
        r = assertEquals("one worker", 1, be.getWorkers().size());
        if (!r.passed()) return r;
        r = refused("owner cannot be removed", be.removeWorker(ADMIN, ALICE));
        if (!r.passed()) return r;
        r = refused("unknown player", await(be.addWorker(ADMIN, UUID.randomUUID()), 30_000));
        if (!r.passed()) return r;
        r = ok("remove BOB", be.removeWorker(ADMIN, BOB));
        if (!r.passed()) return r;
        r = assertEquals("none left", 0, be.getWorkers().size());
        if (!r.passed()) return r;
        return refused("config ops need config mode", (be.setConfigMode(ADMIN, false) == null)
                ? await(be.addWorker(ADMIN, BOB), 30_000) : Component.empty());
    }

    private TestResult adminCreative() {
        if (manager == null) return skip("needs the master");
        if (!ready()) return fail("fixture");
        ShopCounterBlockEntity.creative_forTesting = u -> false; // admin in survival: a stranger
        TestResult r = refused("survival admin cannot open", be.openStaff(ADMIN));
        ShopCounterBlockEntity.creative_forTesting = u -> true;
        if (!r.passed()) return r;
        r = ok("creative admin opens", be.openStaff(ADMIN));
        if (!r.passed()) return r;
        r = assertFalse("configured counter stays out of config mode", be.isConfigMode());
        if (!r.passed()) return r;
        r = assertEquals("entry screen", ShopCounterBlockEntity.Screen.CHECKOUT, await(be.buildView(ADMIN), 30_000).screen());
        if (!r.passed()) return r;
        ShopCounterBlockEntity.creative_forTesting = u -> false;
        r = refused("survival admin cannot switch config mode", be.setConfigMode(ADMIN, true));
        ShopCounterBlockEntity.creative_forTesting = u -> true;
        return r;
    }

    private TestResult customerPrivacy() {
        if (manager == null) return skip("needs the master");
        if (!ready()) return fail("fixture");
        be.openStaff(ALICE);
        be.setAmount(ALICE, 500);
        be.sendOffer(ALICE);
        be.openCustomer(CAROL, ref());
        be.accept(CAROL, ref());
        TestResult r = assertEquals("payer sees the result", ShopCounterBlockEntity.KEY_PAID, await(be.buildView(CAROL), 30_000).result());
        if (!r.passed()) return r;
        be.close(CAROL);
        ok("customer reopens", be.openCustomer(CAROL, ref()));
        ShopCounterViewPacket.View v = await(be.buildView(CAROL), 30_000);
        r = assertEquals("no result", "", v.result());
        if (!r.passed()) return r;
        r = assertEquals("no amount", 0L, v.amount());
        if (!r.passed()) return r;
        return assertEquals("empty state", State.ENTRY, v.state());
    }

    private TestResult removed() {
        if (manager == null) return skip("needs the master");
        if (!ready()) return fail("fixture");
        be.openStaff(ALICE);
        be.openCustomer(CAROL, ref());
        views.clear();
        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        long closed = views.stream().filter(v -> v.screen() == ShopCounterBlockEntity.Screen.CLOSED).count();
        return assertEquals("both sessions told to close", 2L, closed);
    }

    private TestResult ownerItem() {
        if (manager == null) return skip("needs the master");
        if (!place(true)) return fail("fixture");
        be.openStaff(ALICE);
        StockMarketBridge.setTradingCurrencyTestHook(() -> ItemID.getFromItemStack(new ItemStack(Items.DIAMOND)));
        TestResult r = ok("choose money", await(be.setItem(ALICE, money), 30_000));
        if (!r.passed()) return r;
        r = assertEquals("owner choice beats the bridge", money, be.paymentItem());
        if (!r.passed()) return r;
        r = ok("back to default", await(be.setItem(ALICE, ItemID.INVALID_ID), 30_000));
        if (!r.passed()) return r;
        return assertTrue("default again", be.isItemDefault());
    }

    private TestResult offerFreezesItem() {
        if (manager == null) return skip("needs the master");
        if (!ready()) return fail("fixture");
        ItemID iron = ItemID.getFromItemStack(new ItemStack(Items.IRON_INGOT));
        StockMarketBridge.setTradingCurrencyTestHook(() -> money);
        be.openStaff(ALICE);
        be.setAmount(ALICE, 100);
        be.sendOffer(ALICE);
        be.openCustomer(CAROL, ref());
        StockMarketBridge.setTradingCurrencyTestHook(() -> iron); // the currency changes after the offer
        TestResult r = assertEquals("new offers would use the new item", iron, be.paymentItem());
        if (!r.passed()) return r;
        r = assertEquals("the open offer keeps money", money, be.shownItem());
        if (!r.passed()) return r;
        r = ok("accept", be.accept(CAROL, ref()));
        if (!r.passed()) return r;
        r = assertEquals("charged the offered item", ShopCounterBlockEntity.KEY_PAID, be.getResultCustomer());
        if (!r.passed()) return r;
        r = assertEquals("money moved", 100L, balance(shop));
        if (!r.passed()) return r;
        r = assertEquals("view shows the offered item", money, last(CAROL).item());
        if (!r.passed()) return r;
        be.backToEntry(ALICE);
        return assertEquals("cleared after back", iron, be.shownItem());
    }

    private TestResult saveLoad() {
        if (level == null) return skip("no server");
        if (!place(false)) return fail("fixture");
        // fill the state through NBT so this runs on a slave too (no bank needed)
        CompoundTag in = new CompoundTag();
        be.writeState(in);
        in.putInt("Target", 77);
        in.putBoolean("ConfigMode", false);
        in.putString("State", "PENDING");
        in.putLong("Amount", 700L);
        in.putString("ResultCustomer", "k1");
        in.putString("ResultWorker", "k2");
        be.readState(in);
        CompoundTag out = new CompoundTag();
        be.writeState(out);
        ShopCounterBlockEntity copy = new ShopCounterBlockEntity(pos, level.getBlockState(pos));
        copy.readState(out);
        TestResult r = assertEquals("owner", ALICE, copy.getOwner());
        if (!r.passed()) return r;
        r = assertEquals("target", 77, copy.getTargetAccount());
        if (!r.passed()) return r;
        r = assertFalse("config mode", copy.isConfigMode());
        if (!r.passed()) return r;
        r = assertEquals("state", State.PENDING, copy.getState());
        if (!r.passed()) return r;
        r = assertEquals("amount", 700L, copy.getAmount());
        if (!r.passed()) return r;
        r = assertEquals("results", "k1|k2", copy.getResultCustomer() + "|" + copy.getResultWorker());
        if (!r.passed()) return r;
        return assertTrue("item still the default", copy.isItemDefault());
    }

    /** The counter is unloaded while the master charges the card: the reloaded offer cannot be paid a second time. */
    private TestResult unloadDuringCharge() {
        if (level == null) return skip("no server");
        if (!place(false)) return fail("fixture");
        CompoundTag tag = new CompoundTag();
        be.writeState(tag);
        tag.putString("State", "PENDING");
        tag.putLong("Amount", 700L);
        tag.putBoolean("ChargeInFlight", true);
        be.readState(tag);
        TestResult r = assertEquals("state", State.ENTRY, be.getState());
        if (!r.passed()) return r;
        return assertEquals("the amount stays for the worker", 700L, be.getAmount());
    }

    /** The worker sends a higher amount just before the customer's click arrives: nothing is charged. */
    private TestResult changedOffer() {
        if (manager == null) return skip("needs the master");
        if (!ready()) return fail("fixture");
        StockMarketBridge.setTradingCurrencyTestHook(() -> money); // an earlier test may have left another item
        be.openStaff(ALICE);
        be.setAmount(ALICE, 500);
        be.sendOffer(ALICE);
        be.openCustomer(CAROL, ref());
        be.cancelOffer(ALICE);
        be.setAmount(ALICE, 900); // the card's limit is 1000
        be.sendOffer(ALICE);
        TestResult r = assertEquals("the offer is in money", money, be.shownItem());
        if (!r.passed()) return r;
        r = refused("click on the old amount", be.accept(CAROL, ref(), 500L, money));
        if (!r.passed()) return r;
        r = refused("another item than shown", be.accept(CAROL, ref(), 900L, ItemID.INVALID_ID));
        if (!r.passed()) return r;
        r = assertEquals("nothing charged", 10_000L, balance(cust));
        if (!r.passed()) return r;
        r = ok("click on the new amount", be.accept(CAROL, ref(), 900L, be.shownItem()));
        if (!r.passed()) return r;
        r = assertEquals("result", ShopCounterBlockEntity.KEY_PAID, be.getResultCustomer());
        if (!r.passed()) return r;
        return assertEquals("the new amount is charged", 9_100L, balance(cust));
    }

    private TestResult defaultItemNoCache() {
        if (level == null) return skip("no server");
        if (!place(false)) return fail("fixture");
        ItemID diamond = ItemID.getFromItemStack(new ItemStack(Items.DIAMOND));
        ItemID iron = ItemID.getFromItemStack(new ItemStack(Items.IRON_INGOT));
        ItemID[] answer = {diamond};
        StockMarketBridge.setTradingCurrencyTestHook(() -> answer[0]);
        TestResult r = assertEquals("first answer", diamond, be.paymentItem());
        if (!r.passed()) return r;
        answer[0] = iron; // the (slave's) currency changed after the master answered
        r = assertEquals("next use sees the new answer", iron, be.paymentItem());
        if (!r.passed()) return r;
        answer[0] = ItemID.INVALID_ID;
        r = assertEquals("INVALID_ID falls back to banksystem:money", MoneyItem.getItemID(), be.paymentItem());
        if (!r.passed()) return r;
        answer[0] = null;
        return assertEquals("null falls back too", MoneyItem.getItemID(), be.paymentItem());
    }

    private TestResult realBridge() {
        if (level == null) return skip("no server");
        if (!place(false)) return fail("fixture");
        StockMarketBridge.setTradingCurrencyTestHook(null);
        ItemID a = StockMarketBridge.getTradingCurrency();
        ItemID b = StockMarketBridge.getTradingCurrency();
        TestResult r = assertEquals("stable between calls", a, b);
        if (!r.passed()) return r;
        boolean sm = dev.architectury.platform.Platform.isModLoaded("stockmarket");
        if (!sm) {
            r = assertEquals("without StockMarket the bridge says INVALID_ID", ItemID.INVALID_ID, a);
            if (!r.passed()) return r;
            return assertEquals("counter falls back to money (" + (isSlave() ? "slave" : "master") + ")", MoneyItem.getItemID(), be.paymentItem());
        }
        // StockMarket loaded: master = its setting, slave = master's answer or its local setting; either way a currency
        if (a.equals(ItemID.INVALID_ID)) return fail("StockMarket is loaded but gave no trading currency");
        return assertEquals("counter uses the SM currency (" + (isSlave() ? "slave" : "master") + ")", a, be.paymentItem());
    }

    /** Slave only: an untrusted slave never charges a card; a trusted one gets as far as the master's target check. */
    private TestResult slaveUntrusted() {
        if (level == null) return skip("no server");
        if (!isSlave()) return skip("not a slave");
        if (!net.kroia.banksystem.util.MultiServerUtils.canInteractWithBankSystem()) return skip("slave not connected to its master");
        if (!place(false)) return fail("fixture");
        boolean trusted = Boolean.TRUE.equals(await(BankSystemMod.getAPI().getServerBankManager().getAsync().isSlaveServerTrustedAsync(""), 10_000));
        CompoundTag in = new CompoundTag();
        be.writeState(in);
        in.putInt("Target", 2_000_000_000); // no such account on the master
        in.putBoolean("ConfigMode", false);
        in.putString("State", "PENDING");
        in.putLong("Amount", 100L);
        be.readState(in);
        CardRef ref = new CardRef(2_000_000_001, 1, 0);
        TestResult r = ok("customer opens", be.openCustomer(CAROL, ref));
        if (!r.passed()) return r;
        r = ok("accept", be.accept(CAROL, ref));
        if (!r.passed()) return r;
        if (!pumpUntil(() -> be.getState() == State.RESULT, 10_000)) return fail("no result");
        return assertEquals(trusted ? "trusted slave: refused by the master's target check" : "untrusted slave: no card charge",
                trusted ? ShopCounterBlockEntity.KEY_TARGET : ShopCounterBlockEntity.KEY_UNTRUSTED, be.getResultCustomer());
    }
}
