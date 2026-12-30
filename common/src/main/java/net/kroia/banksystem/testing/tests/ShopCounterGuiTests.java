package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.minecraft.entity.custom.ShopCounterBlockEntity;
import net.kroia.banksystem.screen.custom.BankAccountSelectionScreen;
import net.kroia.banksystem.screen.custom.ShopCounterScreen;
import net.kroia.banksystem.screen.uiElements.PlayerPickerPopup;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.testing.CardScreensGuiFixtureRequest;
import net.kroia.banksystem.testing.ShopCounterGuiFixtureRequest;
import net.kroia.banksystem.testing.ShopCounterGuiFixtureRequest.Op;
import net.kroia.banksystem.testing.ShopCounterGuiFixtureRequest.Output;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.autotest.AutoTest;
import net.kroia.testkit.autotest.ServerRole;
import net.kroia.testkit.gui.Gui;
import net.kroia.testkit.gui.GuiNode;
import net.kroia.testkit.gui.Layout;
import net.kroia.testkit.gui.Screenshots;
import net.minecraft.network.chat.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * BS-330 C6: the shop counter screens (config, checkout with keypad, customer) driven on the client. The same player
 * is owner, worker and (with the card in hand) customer; the sessions are started by the fixture
 * ({@link ShopCounterGuiFixtureRequest}) like a right click would, one after the other.
 * <p>
 * <b>Configs:</b> sp, mp and slave-trusted (counter and card hand on the slave, bank data and the charge on the master).
 * Skips on an untrusted slave (no card charge there) and with the master down. Needs the ModUtilities GuiLocator.
 * Register on the client only.
 */
public class ShopCounterGuiTests extends TestSuite {

    private static final String P = "gui." + BankSystemMod.MOD_ID + ".shop_counter.";
    private static final int WAIT_TICKS = 600;
    private static final long OFFER = 1250L; // 12.50

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.GUI;
    }

    @Override
    public Side side() {
        return Side.CLIENT;
    }

    @Override
    public void registerTests() {
        addTest("config_flow_target_worker_open", this::configFlow);
        addTest("checkout_keypad_send_cancel_keeps_amount", this::checkoutFlow);
        addTest("customer_not_on_the_card_sees_no_card_data", this::strangerFlow); // BS-359
        addTest("customer_accept_then_worker_sees_result", this::customerFlow);
    }

    @Override
    public void teardown() {
        if (!skipsHere()) {
            try {
                fixture(Op.CLEANUP, 0, 0);
                CardScreensGuiFixtureRequest.INSTANCE.sendRequestToServer(
                        new CardScreensGuiFixtureRequest.Input(CardScreensGuiFixtureRequest.Op.CLEANUP, 0, 0, 0)).get(60, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // best effort: the next PREPARE removes leftovers
            }
        }
        if (Gui.screen() != null) Gui.close();
    }

    private static boolean skipsHere() {
        return AutoTest.isMasterDown() || AutoTest.serverRole() == ServerRole.SLAVE_UNTRUSTED;
    }

    private static Output fixture(Op op, int account, long value) {
        try {
            return ShopCounterGuiFixtureRequest.INSTANCE.sendRequestToServer(new ShopCounterGuiFixtureRequest.Input(op, account, value))
                    .get(60, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("fixture " + op + " failed: " + e, e);
        }
    }

    private static Output waitState(Predicate<Output> done) {
        Output o = fixture(Op.STATE, 0, 0);
        for (int i = 0; i < WAIT_TICKS / 5 && !done.test(o); i++) {
            Gui.waitTicks(5);
            o = fixture(Op.STATE, 0, 0);
        }
        return o;
    }

    private static GuiNode waitFor(Predicate<GuiNode> filter, String what) {
        for (int i = 0; i < WAIT_TICKS && Gui.findAll(n -> n.visible() && filter.test(n)).isEmpty(); i++) Gui.waitTicks(1);
        return Gui.find(n -> n.visible() && filter.test(n), what);
    }

    private static GuiNode byId(String id) {
        return waitFor(n -> id.equals(n.name()), "#" + id);
    }

    private static boolean has(String id) {
        return !Gui.findAll(n -> n.visible() && id.equals(n.name())).isEmpty();
    }

    private static String t(String key) {
        return Component.translatable(P + key).getString();
    }

    /** Card account + card in hand, counter placed, shop account made. Returns the shop account number (0 = failed). */
    private static int prepare() {
        try {
            var card = CardScreensGuiFixtureRequest.INSTANCE.sendRequestToServer(
                    new CardScreensGuiFixtureRequest.Input(CardScreensGuiFixtureRequest.Op.PREPARE, 0, 0, 0)).get(60, TimeUnit.SECONDS);
            if (card.account() == 0) return 0;
            CardScreensGuiFixtureRequest.INSTANCE.sendRequestToServer(
                    new CardScreensGuiFixtureRequest.Input(CardScreensGuiFixtureRequest.Op.GIVE, card.account(), card.card(), 0))
                    .get(60, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("card fixture failed: " + e, e);
        }
        if (Gui.screen() != null) Gui.close();
        Gui.waitTicks(10); // the card reaches the client
        return fixture(Op.PREPARE, 0, 0).shopAccount();
    }

    private static void openStaff() {
        if (Gui.screen() != null) Gui.close();
        Gui.waitTicks(2);
        fixture(Op.OPEN_STAFF, 0, 0);
        Gui.waitForScreen(ShopCounterScreen.class, WAIT_TICKS);
    }

    /** prepare + staff session in CONFIG + target set + config off, screen on CHECKOUT. */
    private static int readyCheckout() {
        int shop = prepare();
        if (shop == 0) return 0;
        openStaff();
        byId("sc_open");
        fixture(Op.CONFIGURE, shop, 0);
        byId("sc_amount");
        return shop;
    }

    private TestResult noProblems(String what) {
        for (int scale : new int[]{2, 3}) {
            List<Layout.Problem> problems = Gui.layoutProblems(1280, 720, scale);
            for (Layout.Problem p : problems)
                if (touches(p.node()) || touches(p.other())) return fail(what + ", GUI scale " + scale + ": " + p);
        }
        return null;
    }

    private static boolean touches(GuiNode n) {
        return n != null && n.name() != null && n.name().startsWith("sc_");
    }

    private TestResult shot(String name) {
        Gui.waitTicks(3);
        Path p = Screenshots.take("banksystem/" + name + ".png");
        return Files.isRegularFile(p) ? null : fail("no screenshot " + name);
    }

    // ------------------------------------------------------------------ tests

    private TestResult configFlow() {
        if (skipsHere()) return skip("untrusted slave or master down");
        int shop = prepare();
        if (shop == 0) return fail("fixture not prepared");
        openStaff();
        byId("sc_open");
        if (!t("config.item_default").equals(byId("sc_item_name").text())) return fail("default item text: " + byId("sc_item_name"));
        GuiNode open = byId("sc_open");
        if (t("config.account_none").equals(byId("sc_account").text())
                && Gui.onClient(() -> ((net.kroia.modutilities.gui.elements.Button) open.handle()).isInteractive()))
            return fail("'Open for customers' is not greyed out without a receiving account");
        // receiving account
        Gui.click(byId("sc_account"));
        Gui.waitForScreen(BankAccountSelectionScreen.class, 20);
        Gui.click(waitFor(n -> n.text() != null && n.text().contains(ShopCounterGuiFixtureRequest.SHOP_ACCOUNT), "shop account row"));
        Gui.waitForScreen(ShopCounterScreen.class, 20);
        Output o = waitState(s -> s.target() == shop);
        if (o.target() != shop) return fail("target not set: " + o);
        if (!o.staff()) return fail("staff session lost after the account picker: " + o);
        waitFor(n -> "sc_account".equals(n.name()) && n.text().contains("#" + shop), "account button shows the target");
        // workers: add, then remove
        Gui.click(byId("sc_worker_add"));
        Gui.waitForScreen(PlayerPickerPopup.class, 20);
        Gui.click(waitFor(n -> ShopCounterGuiFixtureRequest.WORKER.equals(n.text()), "worker in picker"));
        Gui.waitForScreen(ShopCounterScreen.class, 20);
        o = waitState(s -> s.workers() == 1);
        if (o.workers() != 1) return fail("worker not added: " + o);
        waitFor(n -> "sc_worker_1".equals(n.name()) && n.text().contains(ShopCounterGuiFixtureRequest.WORKER), "worker row");
        if (has("sc_worker_remove_0")) return fail("the owner row has a remove button");
        TestResult s = shot("shop_counter_config");
        if (s != null) return s;
        TestResult layout = noProblems("config");
        if (layout != null) return layout;
        Gui.click(byId("sc_worker_remove_1"));
        o = waitState(x -> x.workers() == 0);
        if (o.workers() != 0) return fail("worker not removed: " + o);
        // open for customers: the screen turns into the checkout
        Gui.click(byId("sc_open"));
        o = waitState(x -> !x.configMode());
        if (o.configMode()) return fail("still in config mode: " + o);
        byId("sc_amount");
        if (!has("sc_settings")) return fail("the owner has no settings button on the checkout");
        return pass("account, worker add/remove, open for customers; picker round trips keep the session; shop #" + shop);
    }

    private TestResult checkoutFlow() {
        if (skipsHere()) return skip("untrusted slave or master down");
        if (readyCheckout() == 0) return fail("fixture not prepared");
        // keypad edits the field: 1 2 . 5 0 -> "12.50"; a 3rd decimal is refused; backspace and clear
        for (String k : new String[]{"1", "2", "dot", "5", "0", "7"}) Gui.click(byId("sc_key_" + k));
        if (!"12.50".equals(byId("sc_amount").text())) return fail("keypad text: '" + byId("sc_amount").text() + "'");
        Gui.click(byId("sc_key_back"));
        if (!"12.5".equals(byId("sc_amount").text())) return fail("after backspace: '" + byId("sc_amount").text() + "'");
        Gui.click(byId("sc_key_clear"));
        if (!byId("sc_amount").text().isEmpty()) return fail("after clear: '" + byId("sc_amount").text() + "'");
        Gui.click(byId("sc_key_1"));
        Gui.click(byId("sc_key_00"));
        Gui.click(byId("sc_key_dot"));
        if (!"100.".equals(byId("sc_amount").text())) return fail("00 and dot: '" + byId("sc_amount").text() + "'");
        Gui.click(byId("sc_key_clear"));
        // the text field takes normal typing too
        Gui.focus(byId("sc_amount"));
        Gui.type("12.50");
        Output o = waitState(s -> s.amount() == OFFER);
        if (o.amount() != OFFER) return fail("server amount after typing: " + o);
        TestResult s = shot("shop_counter_checkout");
        if (s != null) return s;
        TestResult layout = noProblems("checkout");
        if (layout != null) return layout;
        // send, cancel keeps the amount, send again
        Gui.click(byId("sc_send"));
        o = waitState(x -> x.state() == ShopCounterBlockEntity.State.PENDING.ordinal());
        if (o.state() != ShopCounterBlockEntity.State.PENDING.ordinal()) return fail("offer not pending: " + o);
        waitFor(n -> "sc_status".equals(n.name()) && n.text().contains(MoneyFormat.format(OFFER)), "waiting line");
        Gui.click(byId("sc_cancel"));
        o = waitState(x -> x.state() == ShopCounterBlockEntity.State.ENTRY.ordinal());
        if (o.state() != ShopCounterBlockEntity.State.ENTRY.ordinal() || o.amount() != OFFER) return fail("cancel lost the amount: " + o);
        waitFor(n -> "sc_amount".equals(n.name()) && "12.50".equals(n.text()), "amount field kept after Cancel");
        Gui.click(byId("sc_send"));
        o = waitState(x -> x.state() == ShopCounterBlockEntity.State.PENDING.ordinal());
        if (o.state() != ShopCounterBlockEntity.State.PENDING.ordinal()) return fail("second offer not pending: " + o);
        waitFor(n -> "sc_cancel".equals(n.name()), "cancel button while pending");
        s = shot("shop_counter_pending");
        if (s != null) return s;
        // the last screen stays: leave and come back, the pending offer is still there
        openStaff();
        waitFor(n -> "sc_cancel".equals(n.name()), "pending offer after reopening");
        return pass("keypad, typing, send, cancel (amount kept), send again, reopen shows the pending offer");
    }

    /** BS-359: the holder of a card they are not a user of sees the price, but nothing about the card or its account. */
    private TestResult strangerFlow() {
        if (skipsHere()) return skip("untrusted slave or master down");
        int shop = readyCheckout();
        if (shop == 0) return fail("fixture not prepared");
        try {
            CardScreensGuiFixtureRequest.INSTANCE.sendRequestToServer(new CardScreensGuiFixtureRequest.Input(
                    CardScreensGuiFixtureRequest.Op.OFF_CARD, 0, 0, 0)).get(60, TimeUnit.SECONDS);
        } catch (Exception e) {
            return fail("card fixture failed: " + e);
        }
        fixture(Op.SET_OFFER, 0, OFFER);
        waitState(s -> s.state() == ShopCounterBlockEntity.State.PENDING.ordinal());
        Gui.close();
        Gui.waitTicks(2);
        fixture(Op.OPEN_CUSTOMER, 0, 0);
        Gui.waitForScreen(ShopCounterScreen.class, WAIT_TICKS);
        waitFor(n -> "sc_pay".equals(n.name()) && n.text().contains(MoneyFormat.format(OFFER)), "amount line");
        Gui.waitTicks(20); // the card data would arrive a moment later
        TestResult s = shot("shop_counter_customer_not_on_card");
        if (s != null) return s;
        for (String id : new String[]{"sc_limit", "sc_bar"})
            if (has(id)) return fail("shown to a stranger: " + byId(id));
        for (String secret : new String[]{CardScreensGuiFixtureRequest.CARD_NAME, MoneyFormat.format(ShopCounterGuiFixtureRequest.CARD_FUNDS),
                MoneyFormat.format(CardScreensGuiFixtureRequest.LIMIT)})
            if (!Gui.findAll(n -> n.visible() && n.text() != null && n.text().contains(secret)).isEmpty())
                return fail("the screen shows '" + secret + "'");
        TestResult layout = noProblems("customer not on the card");
        return layout != null ? layout : pass("price only, no card name, balance or limit");
    }

    private TestResult customerFlow() {
        if (skipsHere()) return skip("untrusted slave or master down");
        int shop = readyCheckout();
        if (shop == 0) return fail("fixture not prepared");
        fixture(Op.SET_OFFER, 0, OFFER);
        waitState(s -> s.state() == ShopCounterBlockEntity.State.PENDING.ordinal());
        Gui.close(); // the worker leaves, the offer stays
        Gui.waitTicks(2);
        fixture(Op.OPEN_CUSTOMER, 0, 0);
        Gui.waitForScreen(ShopCounterScreen.class, WAIT_TICKS);
        byId("sc_accept");
        net.kroia.banksystem.util.ItemID moneyId = net.kroia.banksystem.minecraft.item.custom.money.MoneyItem.getItemID();
        String money = Gui.onClient(() -> net.kroia.banksystem.util.ItemDisplayName.of(moneyId)); // display name, never the id
        GuiNode pay = byId("sc_pay");
        if (!pay.text().contains(MoneyFormat.format(OFFER)) || !pay.text().contains(money) || pay.text().contains(moneyId.getName()))
            return fail("amount line: " + pay);
        waitFor(n -> "sc_balance".equals(n.name()) && n.text().contains(MoneyFormat.format(ShopCounterGuiFixtureRequest.CARD_FUNDS)), "balance line");
        if (!byId("sc_card").text().contains(CardScreensGuiFixtureRequest.CARD_NAME)) return fail("card line: " + byId("sc_card"));
        if (!byId("sc_limit").text().contains(MoneyFormat.format(CardScreensGuiFixtureRequest.LIMIT))) return fail("limit line: " + byId("sc_limit"));
        byId("sc_bar");
        TestResult s = shot("shop_counter_customer");
        if (s != null) return s;
        TestResult layout = noProblems("customer");
        if (layout != null) return layout;
        Gui.click(byId("sc_accept"));
        String paid = Component.translatable(ShopCounterBlockEntity.KEY_PAID).getString();
        waitFor(n -> "sc_status".equals(n.name()) && n.text().contains(paid), "paid line on the customer screen");
        Output o = waitState(x -> x.state() == ShopCounterBlockEntity.State.RESULT.ordinal());
        if (o.shopBalance() != OFFER) return fail("shop balance after paying: " + o);
        s = shot("shop_counter_customer_result");
        if (s != null) return s;
        Gui.click(byId("sc_done"));
        Gui.waitTicks(5);
        // the worker comes back and sees the result, then starts a new sale
        openStaff();
        waitFor(n -> "sc_status".equals(n.name()) && n.text().contains(paid), "paid line on the worker screen");
        s = shot("shop_counter_checkout_result");
        if (s != null) return s;
        Gui.click(byId("sc_new_sale"));
        o = waitState(x -> x.state() == ShopCounterBlockEntity.State.ENTRY.ordinal());
        if (o.state() != ShopCounterBlockEntity.State.ENTRY.ordinal() || o.amount() != 0) return fail("new sale did not reset: " + o);
        waitFor(n -> "sc_amount".equals(n.name()) && n.text().isEmpty(), "empty amount field after New sale");
        return pass("customer accepted " + MoneyFormat.format(OFFER) + ", worker saw the result, new sale resets; shop #" + shop);
    }
}
