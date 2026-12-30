package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.networking.BankSystemNetworking;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.screen.custom.BankAccountManagementScreen;
import net.kroia.banksystem.screen.custom.TransfersScreen;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.testing.TransfersGuiFixtureRequest;
import net.kroia.banksystem.testing.TransfersGuiFixtureRequest.Output;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.autotest.AutoTest;
import net.kroia.testkit.autotest.ServerRole;
import net.kroia.testkit.gui.Gui;
import net.kroia.testkit.gui.GuiNode;
import net.kroia.testkit.gui.Screenshots;
import net.minecraft.network.chat.Component;

import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * BS-329 P4: the Transfers screen driven on the client. Every test builds two fresh accounts of the joined player
 * through {@link TransfersGuiFixtureRequest} (a funded sender and a receiver) and checks the master's state after
 * the clicks.
 * <p>
 * <b>Configs:</b> sp, mp, spslave-trusted and slave-trusted (through a trusted slave PaymentRequest is forwarded to the
 * master, so its hand-written stream codecs run over a real link). Skips on an untrusted slave (the master refuses its
 * writes by design) and in the slave-masterdown cell. Needs the ModUtilities GuiLocator. Register on the client only.
 */
public class TransfersGuiTests extends TestSuite {

    private static final String MGMT = "gui." + BankSystemMod.MOD_ID + ".bank_account_management_screen.";
    private static final String TRANSFERS = "gui." + BankSystemMod.MOD_ID + ".transfers_screen.";
    private static final int WAIT_TICKS = 600;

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
        addTest("open_from_management_screen", this::openFromManagement);
        addTest("one_time_transfer", this::oneTimeTransfer);
        addTest("refusal_names_the_item", this::refusalNamesItem); // BS-367
        addTest("close_bank_popup_names_the_item", this::closeBankPopup); // BS-364
        addTest("remove_item_greyed_while_reserved", this::removeItemGreyed); // BS-396
        addTest("account_browser_picks_target", this::browserPicks);
        addTest("browse_dialogs_esc_returns_to_transfers", this::dialogsEscBack);
        addTest("standing_order_create_and_delete", this::standingOrder);
        addTest("unsaved_standing_order_asks_on_close", this::unsavedOrderAsks);
        addTest("add_user_and_delete_account_ask_first", this::accountWindows);
        addTest("history_refreshes_by_itself", this::historyAutoRefresh);
        addTest("auto_accept_off_queues_and_accept_pays", this::queueAndAccept);
        addTest("send_on_account_without_items", this::emptyAccount);
        addTest("cancel_edit_empties_the_form", this::cancelEdit);
    }

    @Override
    public void teardown() {
        if (!(AutoTest.isMasterDown() || AutoTest.serverRole() == ServerRole.SLAVE_UNTRUSTED)) {
            try {
                fixture(TransfersGuiFixtureRequest.Op.CLEANUP);
            } catch (RuntimeException ignored) {
                // best effort: the next PREPARE removes leftovers
            }
        }
        if (Gui.screen() != null) Gui.close();
    }

    private static @org.jetbrains.annotations.Nullable String skipReason() {
        if (AutoTest.isMasterDown()) return "slave-masterdown cell: the master is down on purpose";
        if (AutoTest.serverRole() == ServerRole.SLAVE_UNTRUSTED)
            return "untrusted slave: the master refuses its payment requests and fixture by design";
        return null;
    }

    private static Output fixture(TransfersGuiFixtureRequest.Op op) {
        try {
            return TransfersGuiFixtureRequest.INSTANCE.sendRequestToServer(op).get(60, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("fixture " + op + " failed: " + e, e);
        }
    }

    /** Polls the master's state until {@code done} holds; the last state either way. */
    private static Output waitState(Predicate<Output> done) {
        Output o = fixture(TransfersGuiFixtureRequest.Op.STATE);
        for (int i = 0; i < WAIT_TICKS / 5 && !done.test(o); i++) {
            Gui.waitTicks(5);
            o = fixture(TransfersGuiFixtureRequest.Op.STATE);
        }
        return o;
    }

    private static String tr(String key) {
        return Gui.onClient(() -> Component.translatable(key).getString());
    }

    private static GuiNode waitFor(Predicate<GuiNode> filter, String what) {
        for (int i = 0; i < WAIT_TICKS && Gui.findAll(n -> n.visible() && filter.test(n)).isEmpty(); i++) Gui.waitTicks(1);
        return Gui.find(n -> n.visible() && filter.test(n), what);
    }

    private static GuiNode byText(String text) {
        return waitFor(n -> text.equals(n.text()), "'" + text + "'");
    }

    private static GuiNode byId(String id) {
        return waitFor(n -> id.equals(n.name()), "#" + id);
    }

    private static void openTransfers(int account) {
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(new TransfersScreen(null, account)));
        Gui.waitForScreen(TransfersScreen.class, 20);
        byId("transfers_item"); // the account data arrived
        for (int i = 0; i < WAIT_TICKS && !Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.screen()
                instanceof TransfersScreen t && t.getItem() != null); i++) Gui.waitTicks(1); // item chosen
    }

    private static void openManagement(int account) {
        Gui.onClient(() -> BankAccountManagementScreen.openScreen(account, null, false));
        Gui.waitForScreen(BankAccountManagementScreen.class, 20);
    }

    private static void setText(GuiNode box, String text) {
        Gui.onClient(() -> ((TextBox) box.handle()).setText(text));
    }

    /** Picks the receiver by its exact name through the lookup field. */
    private static void pickTarget(int dst) {
        setText(byId("transfers_lookup"), TransfersGuiFixtureRequest.DST);
        Gui.click(byText(tr(TRANSFERS + "lookup")));
        waitFor(n -> "transfers_target".equals(n.name()) && n.text().contains("#" + dst), "target " + dst);
    }

    private TestResult openFromManagement() {
        String skip = skipReason();
        if (skip != null) return skip(skip);
        Output fx = fixture(TransfersGuiFixtureRequest.Op.PREPARE);
        if (fx.src() == 0) return fail("fixture not prepared");
        openManagement(fx.src());
        Gui.click(byText(tr(MGMT + "transfers_button")));
        Gui.waitForScreen(TransfersScreen.class, 40);
        return pass("Transfers button opens the Transfers screen");
    }

    private TestResult oneTimeTransfer() {
        String skip = skipReason();
        if (skip != null) return skip(skip);
        Output fx = fixture(TransfersGuiFixtureRequest.Op.PREPARE);
        if (fx.src() == 0) return fail("fixture not prepared");
        openTransfers(fx.src());
        pickTarget(fx.dst());
        setText(byId("transfers_amount"), "5.00");
        Gui.click(byId("transfers_submit"));
        Output after = waitState(o -> o.dstMoney() > 0);
        waitFor(n -> "transfers_target".equals(n.name()) && n.text().equals(tr(TRANSFERS + "no_target")), "form cleared after Send");
        return assertTrue("src " + after.srcMoney() + ", dst " + after.dstMoney() + " (expected "
                        + (TransfersGuiFixtureRequest.START_BALANCE - 500) + " / 500)",
                after.srcMoney() == TransfersGuiFixtureRequest.START_BALANCE - 500 && after.dstMoney() == 500);
    }

    private static String moneyName() {
        return Gui.onClient(() -> net.kroia.banksystem.util.ItemDisplayName.of(MoneyItem.getItemID()));
    }

    private TestResult refusalNamesItem() {
        String skip = skipReason();
        if (skip != null) return skip(skip);
        Output fx = fixture(TransfersGuiFixtureRequest.Op.PREPARE);
        if (fx.src() == 0) return fail("fixture not prepared");
        openTransfers(fx.src());
        pickTarget(fx.dst());
        setText(byId("transfers_amount"), "500.00"); // more than START_BALANCE
        Gui.click(byId("transfers_submit"));
        String item = moneyName();
        GuiNode status = waitFor(n -> "transfers_status".equals(n.name()) && n.text().contains(item), "refusal with '" + item + "'");
        if (showsRawItemId()) return fail("raw item ID in: " + status.text());
        Output o = fixture(TransfersGuiFixtureRequest.Op.STATE);
        return assertTrue("nothing paid, '" + status.text() + "'", o.srcMoney() == TransfersGuiFixtureRequest.START_BALANCE && o.dstMoney() == 0);
    }

    private TestResult closeBankPopup() {
        String skip = skipReason();
        if (skip != null) return skip(skip);
        Output fx = fixture(TransfersGuiFixtureRequest.Op.PREPARE);
        if (fx.src() == 0) return fail("fixture not prepared");
        openManagement(fx.src());
        Gui.click(byText(tr("gui."+ BankSystemMod.MOD_ID+".bank_account_management_item." + "close_bank_button")));
        Gui.waitForScreen(QuestionScreen.class, 20);
        String item = moneyName();
        waitFor(n -> n.text() != null && n.text().contains(item), "popup text with '" + item + "'");
        if (showsRawItemId()) return fail("raw item ID in the Close Bank popup");
        Screenshots.take("banksystem/close_bank_popup.png");
        return pass("the popup names '" + item + "'");
    }

    /** BS-396: "Remove item" can't be clicked while part of the item is reserved, and says why. */
    private TestResult removeItemGreyed() {
        String skip = skipReason();
        if (skip != null) return skip(skip);
        Output fx = fixture(TransfersGuiFixtureRequest.Op.PREPARE);
        if (fx.src() == 0) return fail("fixture not prepared");
        String key = "gui." + BankSystemMod.MOD_ID + ".bank_account_management_item.close_bank_button";
        String label = tr(key);
        for (boolean reserved : new boolean[]{false, true}) {
            if (reserved && fixture(TransfersGuiFixtureRequest.Op.RESERVE).srcLocked() != 100L) return fail("nothing reserved");
            openManagement(fx.src());
            // the previous screen may still be there for a moment, so wait for the button in the expected state
            var button = (net.kroia.modutilities.gui.elements.Button) waitFor(n -> label.equals(n.text())
                    && n.handle() instanceof net.kroia.modutilities.gui.elements.Button x && x.isClickable() != reserved,
                    (reserved ? "greyed" : "clickable") + " '" + label + "'").handle();
            String tip = Gui.onClient(() -> button.getHoverTooltipSupplier().get());
            if (!tip.equals(tr(key + (reserved ? ".locked" : ".tooltip")))) return fail("reserved " + reserved + ": tooltip " + tip);
        }
        return pass("greyed out with the reason while reserved");
    }

    /** BS-340: the browse dialog finds the receiver by part of its name; clicking the row selects it. */
    private TestResult browserPicks() {
        String skip = skipReason();
        if (skip != null) return skip(skip);
        Output fx = fixture(TransfersGuiFixtureRequest.Op.PREPARE);
        if (fx.src() == 0) return fail("fixture not prepared");
        openTransfers(fx.src());
        Gui.click(byId("transfers_browse"));
        setText(byId("picker_filter"), TransfersGuiFixtureRequest.DST.substring(2));
        Gui.onClient(() -> { // setText does not fire the user callback; send the search like a keystroke would
            var s = net.kroia.modutilities.gui.client.ClientCompat.screen();
            if (s instanceof net.kroia.banksystem.screen.uiElements.AccountBrowserPopup p) p.refreshSearch();
        });
        Gui.click(byText(TransfersGuiFixtureRequest.DST + " (#" + fx.dst() + ")"));
        waitFor(n -> "transfers_target".equals(n.name()) && n.text().contains("#" + fx.dst()), "target " + fx.dst());
        return pass("browser row selected the target");
    }

    /** BS-335: Esc in the player picker, company picker and account browser returns to Transfers, not out of the GUI. */
    private TestResult dialogsEscBack() {
        String skip = skipReason();
        if (skip != null) return skip(skip);
        Output fx = fixture(TransfersGuiFixtureRequest.Op.PREPARE);
        if (fx.src() == 0) return fail("fixture not prepared");
        openTransfers(fx.src());
        for (String button : new String[]{"transfers_pick_player", "transfers_pick_company", "transfers_browse"}) {
            Gui.click(byId(button));
            Gui.waitForScreen(net.kroia.banksystem.screen.uiElements.PickerPopup.class, 20);
            Gui.key(net.kroia.testkit.gui.Keys.ESCAPE);
            Gui.waitForScreen(TransfersScreen.class, 20);
            byId("transfers_target"); // the Transfers screen is shown again, not closed
        }
        return pass("Esc in all three dialogs returns to Transfers");
    }

    private TestResult standingOrder() {
        String skip = skipReason();
        if (skip != null) return skip(skip);
        Output fx = fixture(TransfersGuiFixtureRequest.Op.PREPARE);
        if (fx.src() == 0) return fail("fixture not prepared");
        openTransfers(fx.src());
        pickTarget(fx.dst());
        Gui.click(byText(tr(TRANSFERS + "repeat")));
        Gui.click(byId("transfers_submit"));
        Output created = waitState(o -> o.srcOrders() == 1);
        if (created.srcOrders() != 1) return fail("no standing order created: " + created);
        Gui.click(byText(tr(TRANSFERS + "orders_tab"))); // BS-329: standing orders have their own tab
        waitFor(n -> n.text().contains("(#" + fx.dst() + ")"), "order row"); // listed in the screen
        if (showsRawItemId()) return fail("the order row shows a raw item ID");
        for (int scale : new int[]{2, 3}) {
            for (net.kroia.testkit.gui.Layout.Problem p : Gui.layoutProblems(1280, 720, scale)) {
                if (isTransfersNode(p.node()) || isTransfersNode(p.other())) return fail("GUI scale " + scale + ": " + p);
            }
        }
        Gui.click(byText(tr(TRANSFERS + "delete")));
        Gui.waitForScreen(QuestionScreen.class, 20);
        Gui.click(byText(tr("gui.modutilities.cancel")));
        Gui.waitForScreen(TransfersScreen.class, 20);
        Gui.waitTicks(10);
        if (fixture(TransfersGuiFixtureRequest.Op.STATE).srcOrders() != 1) return fail("order deleted although cancelled");
        Gui.click(byText(tr(TRANSFERS + "delete")));
        Gui.waitForScreen(QuestionScreen.class, 20);
        Gui.click(byText(tr(TRANSFERS + "delete")));
        Output deleted = waitState(o -> o.srcOrders() == 0);
        return assertEquals(0, deleted.srcOrders());
    }

    /** A standing order being set up is not dropped by closing: Save creates it, and only then the screen closes. */
    private TestResult unsavedOrderAsks() {
        String skip = skipReason();
        if (skip != null) return skip(skip);
        Output fx = fixture(TransfersGuiFixtureRequest.Op.PREPARE);
        if (fx.src() == 0) return fail("fixture not prepared");
        openTransfers(fx.src());
        pickTarget(fx.dst());
        Gui.click(byText(tr(TRANSFERS + "repeat")));
        Gui.key(net.kroia.testkit.gui.Keys.ESCAPE);
        Gui.waitForScreen(QuestionScreen.class, 20);
        Gui.key(net.kroia.testkit.gui.Keys.ESCAPE); // neither: back to the form
        Gui.waitForScreen(TransfersScreen.class, 20);
        Gui.key(net.kroia.testkit.gui.Keys.ESCAPE);
        Gui.waitForScreen(QuestionScreen.class, 20);
        if (fixture(TransfersGuiFixtureRequest.Op.STATE).srcOrders() != 0) return fail("order created before Save");
        Gui.click(byText(tr("gui.modutilities.save")));
        Output saved = waitState(o -> o.srcOrders() == 1);
        for (int i = 0; i < WAIT_TICKS && Gui.screen() != null; i++) Gui.waitTicks(1);
        return assertTrue("saved and closed, orders " + saved.srcOrders(), saved.srcOrders() == 1 && Gui.screen() == null);
    }

    /** "Add user" opens the player pick window; "Delete Account" asks, and Cancel keeps the account. */
    private TestResult accountWindows() {
        String skip = skipReason();
        if (skip != null) return skip(skip);
        Output fx = fixture(TransfersGuiFixtureRequest.Op.PREPARE);
        if (fx.src() == 0) return fail("fixture not prepared");
        openManagement(fx.src());
        Gui.click(byText(tr(MGMT + "add_user")));
        Gui.waitForScreen(net.kroia.banksystem.screen.uiElements.PickerPopup.class, 20);
        byId("picker_filter");
        Gui.key(net.kroia.testkit.gui.Keys.ESCAPE);
        Gui.waitForScreen(BankAccountManagementScreen.class, 20);
        Gui.click(byId("account_delete"));
        Gui.waitForScreen(QuestionScreen.class, 20);
        Gui.click(byText(tr("gui.modutilities.cancel")));
        Gui.waitForScreen(BankAccountManagementScreen.class, 20);
        openTransfers(fx.src()); // the account is still there: its items load
        return pass("both windows open and return to the account");
    }

    /** BS-367: rows name the item ("Dollar"), not its registry ID. */
    private static boolean showsRawItemId() {
        return !Gui.findAll(n -> n.visible() && n.text().contains(BankSystemMod.MOD_ID + ":")).isEmpty();
    }

    private static boolean isTransfersNode(GuiNode n) {
        return n != null && n.name() != null && n.name().startsWith("transfers_");
    }

    /** BS-339: a payment made while the History tab is open shows up without reopening the screen. */
    private TestResult historyAutoRefresh() {
        String skip = skipReason();
        if (skip != null) return skip(skip);
        Output fx = fixture(TransfersGuiFixtureRequest.Op.PREPARE);
        if (fx.src() == 0) return fail("fixture not prepared");
        openTransfers(fx.src());
        Gui.click(byText(tr(TRANSFERS + "tab_history")));
        Gui.waitTicks(10);
        if (!Gui.findAll(n -> n.visible() && n.text().contains("(#" + fx.dst() + ")")).isEmpty())
            return fail("history already lists the receiver before the payment");
        try { // not through the screen: only the poll can bring it in
            BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(new PaymentRequest.Input(PaymentRequest.Op.SEND, fx.src(),
                    fx.dst(), 0, MoneyItem.getItemID(), 500, 0, 0, false, "", 0, 0)).get(60, TimeUnit.SECONDS);
        } catch (Exception e) {
            return fail("payment failed: " + e);
        }
        waitFor(n -> n.text().contains("(#" + fx.dst() + ")"), "history row after the payment");
        return pass("history row appeared without reopening");
    }

    private TestResult queueAndAccept() {
        String skip = skipReason();
        if (skip != null) return skip(skip);
        Output fx = fixture(TransfersGuiFixtureRequest.Op.PREPARE);
        if (fx.src() == 0) return fail("fixture not prepared");
        String autoAccept = tr(MGMT + "auto_accept");

        // auto-accept off on the receiving account
        openManagement(fx.dst());
        if (!checked(byText(autoAccept))) return fail("auto-accept box not checked for a new account");
        Gui.click(byText(autoAccept));
        if (waitState(o -> !o.dstAutoAccept()).dstAutoAccept()) return fail("auto-accept still on after unticking");

        // payment from src waits in the queue, the amount is reserved
        openTransfers(fx.src());
        pickTarget(fx.dst());
        setText(byId("transfers_amount"), "2.00");
        Gui.click(byId("transfers_submit"));
        Output queued = waitState(o -> o.dstQueued() == 1);
        if (queued.dstQueued() != 1 || queued.dstMoney() != 0 || queued.srcLocked() != 200)
            return fail("expected 1 queued, dst 0, 200 reserved: " + queued);

        // the receiving account accepts it in the Queue tab
        openTransfers(fx.dst());
        Gui.click(byText(tr(TRANSFERS + "tab_queue")));
        waitFor(n -> n.text().contains("(#" + fx.src() + ")"), "queue row");
        if (showsRawItemId()) return fail("the queue row shows a raw item ID");
        Gui.click(byText(tr(TRANSFERS + "accept")));
        Output paid = waitState(o -> o.dstQueued() == 0);
        if (paid.dstQueued() != 0 || paid.dstMoney() != 200 || paid.srcLocked() != 0
                || paid.srcMoney() != TransfersGuiFixtureRequest.START_BALANCE - 200)
            return fail("after accept: " + paid);

        // and back on
        openManagement(fx.dst());
        Gui.click(byText(autoAccept));
        Output back = waitState(Output::dstAutoAccept);
        return assertTrue("auto-accept on again", back.dstAutoAccept());
    }

    /** No account data, so no item: the refused list, Send and the refused history must not crash or keep "Loading...". */
    private TestResult emptyAccount() {
        String skip = skipReason();
        if (skip != null) return skip(skip);
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(new TransfersScreen(null, Integer.MAX_VALUE)));
        Gui.waitForScreen(TransfersScreen.class, 20);
        waitFor(n -> "transfers_status".equals(n.name()) && !n.text().isEmpty(), "refused list");
        Gui.click(byId("transfers_submit"));
        String noTarget = tr("message." + BankSystemMod.MOD_ID + ".payment_result_no_target_account");
        waitFor(n -> "transfers_status".equals(n.name()) && n.text().equals(noTarget), "'" + noTarget + "'");
        Gui.click(byText(tr(TRANSFERS + "tab_history")));
        String loading = tr("gui." + BankSystemMod.MOD_ID + ".loading");
        for (int i = 0; i < WAIT_TICKS && !Gui.findAll(n -> n.visible() && loading.equals(n.text())).isEmpty(); i++) Gui.waitTicks(1);
        return assertTrue("history does not stay loading", Gui.findAll(n -> n.visible() && loading.equals(n.text())).isEmpty());
    }

    /** "Cancel edit" leaves nothing of the order in the form: no question on close, no second order. */
    private TestResult cancelEdit() {
        String skip = skipReason();
        if (skip != null) return skip(skip);
        Output fx = fixture(TransfersGuiFixtureRequest.Op.PREPARE);
        if (fx.src() == 0) return fail("fixture not prepared");
        openTransfers(fx.src());
        pickTarget(fx.dst());
        Gui.click(byText(tr(TRANSFERS + "repeat")));
        Gui.click(byId("transfers_submit"));
        if (waitState(o -> o.srcOrders() == 1).srcOrders() != 1) return fail("no standing order created");
        Gui.click(byText(tr(TRANSFERS + "orders_tab")));
        Gui.click(byText(tr(TRANSFERS + "edit")));
        Gui.click(byText(tr(TRANSFERS + "cancel_edit")));
        waitFor(n -> "transfers_target".equals(n.name()) && n.text().equals(tr(TRANSFERS + "no_target")), "empty form");
        if (checked(byText(tr(TRANSFERS + "repeat")))) return fail("still set to repeat");
        Gui.key(net.kroia.testkit.gui.Keys.ESCAPE);
        for (int i = 0; i < WAIT_TICKS && Gui.screen() instanceof TransfersScreen; i++) Gui.waitTicks(1);
        return assertTrue("closed without a question", Gui.screen() == null);
    }

    private static boolean checked(GuiNode node) {
        return Gui.onClient(() -> ((CheckBox) node.handle()).isChecked());
    }
}
