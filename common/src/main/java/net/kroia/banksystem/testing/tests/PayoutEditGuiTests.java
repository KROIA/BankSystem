package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.company.AsyncCompanyManager;
import net.kroia.banksystem.banking.company.PayoutSchedule;
import net.kroia.banksystem.screen.custom.PayDividendScreen;
import net.kroia.banksystem.screen.custom.PayoutEditScreen;
import net.kroia.banksystem.screen.uiElements.PayMissedPopupScreen;
import net.kroia.banksystem.screen.uiElements.PayoutsOverviewPanel;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.QuestionWindow;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.autotest.AutoTest;
import net.kroia.testkit.gui.Gui;
import net.kroia.testkit.gui.GuiNode;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * The payout editor on the client. BS-293: clicking "One-time" unticks "Dividend" and the other way round (a one-time
 * payout pays one target). BS-390: the amount boxes hold plain digits, and a Save or Delete that does not work keeps
 * the editor open with the reason. The refusal tests use a company that does not exist. Needs the ModUtilities GuiLocator. Register on the client only.
 */
public class PayoutEditGuiTests extends TestSuite {

    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".payout_edit_screen.";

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
        addTest("one_time_and_dividend_exclude_each_other", this::modesExclusive);
        addTest("amount_boxes_hold_plain_digits", this::plainAmounts);
        addTest("save_without_receiver_says_why", this::saveWithoutReceiver);
        addTest("refused_save_keeps_editor_open", () -> refused("save"));
        addTest("delete_asks_first", this::deleteAsks);
        addTest("refused_delete_keeps_editor_open", () -> refused("delete"));
        addTest("dividend_question_figures", this::dividendPreview);
        addTest("unpaused_new_payout_says_so", this::pauseFails);
        addTest("close_question_offers_no_save_after_no_answer", this::closeAfterNoAnswer);
        addTest("dividend_without_answer_says_so", this::dividendNoAnswer);
        addTest("payout_list_without_answer_says_so", this::listNoAnswer);
    }

    @Override
    public void teardown() {
        if (Gui.screen() instanceof PayoutEditScreen || Gui.screen() instanceof PayMissedPopupScreen
                || Gui.screen() instanceof PayDividendScreen || Gui.screen() instanceof QuestionScreen) Gui.close();
    }

    private static final int NO_COMPANY = Integer.MAX_VALUE;
    /** A refusal or a missing answer. */
    private static final String[] FAILURES = {
            "gui.banksystem.pay_dividend_screen.result_no_permission", "gui.banksystem.pay_dividend_screen.result_not_found",
            PREFIX + "result_schedule_missing", PREFIX + "result_untrusted", PREFIX + "result_refused",
            PREFIX + "result_no_answer"};

    private static String tr(String key) {
        return Gui.onClient(() -> Component.translatable(key).getString());
    }

    /** A 1'500.00 money payout to the player with missed runs. */
    private static PayoutSchedule schedule(UUID player) {
        return new PayoutSchedule(1L, player, 150_000L, 72_000L, 0L, false, 0L, player, 1, "Tester", "Tester",
                PayoutSchedule.Mode.FIXED_PAYOUT, PayoutSchedule.MONEY_CURRENCY, 150_000L, 1);
    }

    private static void openEditor(PayoutSchedule schedule) {
        UUID player = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(
                new PayoutEditScreen(null, NO_COMPANY, schedule, player, true, () -> {})));
        Gui.waitForScreen(PayoutEditScreen.class, 20);
    }

    private static boolean boxShows(String text) {
        return !Gui.findAll(n -> n.visible() && n.handle() instanceof TextBox box && text.equals(box.getText())).isEmpty();
    }

    private TestResult plainAmounts() {
        UUID player = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        openEditor(schedule(player));
        Gui.waitTicks(2);
        if (!boxShows("1500.00")) return fail("payout editor: no amount box with 1500.00");
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(
                new PayMissedPopupScreen(null, NO_COMPANY, schedule(player), player, () -> {})));
        Gui.waitForScreen(PayMissedPopupScreen.class, 20);
        Gui.waitTicks(2);
        return assertTrue("Pay missed: amount box holds 1500.00", boxShows("1500.00"));
    }

    private TestResult saveWithoutReceiver() {
        openEditor(null);
        Gui.click(Gui.find(tr(PREFIX + "save")));
        Gui.waitTicks(5);
        if (!(Gui.screen() instanceof PayoutEditScreen)) return fail("editor closed");
        String reason = tr(PREFIX + "result_no_target");
        return assertTrue("reason shown", !Gui.findAll(n -> n.visible() && reason.equals(n.text())).isEmpty());
    }

    private TestResult refused(String button) {
        if (AutoTest.isMasterDown()) return skip("slave-masterdown cell: the master is down on purpose");
        openEditor(schedule(Gui.onClient(() -> Minecraft.getInstance().player.getUUID())));
        Gui.click(Gui.find(tr(PREFIX + button)));
        if (button.equals("delete")) { // Delete asks first; the question's button has the same word
            Gui.waitForScreen(QuestionScreen.class, 20);
            Gui.click(Gui.find(tr(PREFIX + button)));
            Gui.waitForScreen(PayoutEditScreen.class, 20);
        }
        List<String> reasons = Arrays.stream(FAILURES).map(PayoutEditGuiTests::tr).toList();
        for (int i = 0; i < 1200; i++) {
            if (!(Gui.screen() instanceof PayoutEditScreen)) return fail("editor closed after a refused " + button);
            if (!Gui.findAll(n -> n.visible() && reasons.contains(n.text())).isEmpty()) return pass("open, reason shown");
            Gui.waitTicks(1);
        }
        return fail("no reason shown after " + button);
    }

    private TestResult deleteAsks() {
        openEditor(schedule(Gui.onClient(() -> Minecraft.getInstance().player.getUUID())));
        Gui.click(Gui.find(tr(PREFIX + "delete")));
        Gui.waitForScreen(QuestionScreen.class, 20);
        Gui.waitTicks(2);
        Gui.click(Gui.find(Gui.onClient(() -> QuestionWindow.word("cancel"))));
        Gui.waitForScreen(PayoutEditScreen.class, 20);
        Gui.waitTicks(20);
        boolean reason = Arrays.stream(FAILURES).map(PayoutEditGuiTests::tr)
                .anyMatch(text -> !Gui.findAll(n -> n.visible() && text.equals(n.text())).isEmpty());
        return assertTrue("Cancel keeps the payout: nothing was sent", !reason);
    }

    /** The company's own account (7) is not paid; with holders missing from the list the total is an upper bound. */
    private TestResult dividendPreview() {
        var listed = List.of(new AsyncCompanyManager.ShareholderWire(1, "a", 300L, 0f),
                new AsyncCompanyManager.ShareholderWire(7, "own", 500L, 0f),
                new AsyncCompanyManager.ShareholderWire(2, "b", 250L, 0f));
        String exact = String.valueOf(PayDividendScreen.preview(listed, 3, 20L, 7, 100L));
        String bound = String.valueOf(PayDividendScreen.preview(listed, 12, 20L, 7, 100L));
        return assertEquals("shareholders and total", String.valueOf(new PayDividendScreen.Preview(2, 500L, true))
                + String.valueOf(new PayDividendScreen.Preview(11, 2000L, false)), exact + bound);
    }

    private TestResult modesExclusive() {
        UUID player = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(
                new PayoutEditScreen(null, 1, null, player, true, () -> {})));
        Gui.waitForScreen(PayoutEditScreen.class, 20);
        GuiNode dividend = Gui.find(Gui.onClient(() -> Component.translatable(PREFIX + "mode_dividend").getString()));
        GuiNode oneTime = Gui.find(Gui.onClient(() -> Component.translatable(PREFIX + "one_time").getString()));

        Gui.click(dividend);
        Gui.waitTicks(2);
        if (!checked(dividend) || checked(oneTime)) return fail("after clicking Dividend: " + state(dividend, oneTime));
        Gui.click(oneTime);
        Gui.waitTicks(2);
        if (!checked(oneTime) || checked(dividend)) return fail("after clicking One-time: " + state(dividend, oneTime));
        Gui.click(dividend);
        Gui.waitTicks(2);
        if (!checked(dividend) || checked(oneTime)) return fail("after clicking Dividend again: " + state(dividend, oneTime));
        return pass("clicking one of Dividend / One-time unticks the other");
    }

    /** A new payout was stored but could not be paused: the editor says so, and closing does not offer to save it again. */
    private TestResult pauseFails() {
        if (AutoTest.isMasterDown()) return skip("slave-masterdown cell: the master is down on purpose");
        openEditor(null);
        Gui.click(Gui.find(tr(PREFIX + "paused"))); // an unsaved change, as before a real Save
        Gui.onClient(() -> call((PayoutEditScreen) net.kroia.modutilities.gui.client.ClientCompat.screen(), "pauseThenClose",
                new Class<?>[]{long.class, boolean.class, boolean.class}, 1L, true, false)); // no such company: refused
        String reason = tr(PREFIX + "result_not_paused");
        for (int i = 0; i < 600 && Gui.findAll(n -> n.visible() && reason.equals(n.text())).isEmpty(); i++) Gui.waitTicks(1);
        if (Gui.findAll(n -> n.visible() && reason.equals(n.text())).isEmpty()) return fail("no reason shown");
        Gui.key(net.kroia.testkit.gui.Keys.ESCAPE);
        Gui.waitTicks(5);
        return assertTrue("closed without a question", Gui.screen() == null);
    }

    /** The payout may be stored already, so Save is off; the question on closing must not offer it either. */
    private TestResult closeAfterNoAnswer() {
        openEditor(null);
        Gui.click(Gui.find(tr(PREFIX + "paused"))); // an unsaved change
        Gui.onClient(() -> {
            var editor = (PayoutEditScreen) net.kroia.modutilities.gui.client.ClientCompat.screen();
            call(editor, "setBusy", new Class<?>[]{boolean.class}, true);
            call(editor, "showFailure", new Class<?>[]{Integer.class}, new Object[]{null});
        });
        Gui.key(net.kroia.testkit.gui.Keys.ESCAPE);
        Gui.waitForScreen(QuestionScreen.class, 20);
        Gui.waitTicks(2);
        GuiNode save = Gui.find(Gui.onClient(() -> QuestionWindow.word("save")));
        return assertFalse("Save usable in the question", Gui.onClient(() ->
                ((net.kroia.modutilities.gui.elements.Button) save.handle()).isInteractive()));
    }

    /** The company does not answer with figures: that is not "no shares", and Pay stays usable. */
    private TestResult dividendNoAnswer() {
        if (AutoTest.isMasterDown()) return skip("slave-masterdown cell: the master is down on purpose");
        UUID player = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(new PayDividendScreen(null, NO_COMPANY, player)));
        Gui.waitForScreen(PayDividendScreen.class, 20);
        Gui.click(Gui.find(tr("gui." + BankSystemMod.MOD_ID + ".pay_dividend_screen.pay")));
        String reason = tr("gui." + BankSystemMod.MOD_ID + ".request.could_not_load");
        for (int i = 0; i < 600 && Gui.findAll(n -> n.visible() && reason.equals(n.text())).isEmpty(); i++) Gui.waitTicks(1);
        return assertTrue("says it could not load", !Gui.findAll(n -> n.visible() && reason.equals(n.text())).isEmpty());
    }

    private TestResult listNoAnswer() {
        String shown = Gui.onClient(() -> {
            PayoutsOverviewPanel panel = new PayoutsOverviewPanel(null, NO_COMPANY, true);
            call(panel, "showSchedules", new Class<?>[]{AsyncCompanyManager.ListSchedulesOutput.class}, new Object[]{null});
            try {
                var label = PayoutsOverviewPanel.class.getDeclaredField("emptyLabel");
                label.setAccessible(true);
                return ((net.kroia.modutilities.gui.elements.Label) label.get(panel)).getText();
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
        return assertEquals(tr("gui." + BankSystemMod.MOD_ID + ".request.could_not_load"), shown);
    }

    private static void call(Object target, String method, Class<?>[] types, Object... args) {
        try {
            var m = target.getClass().getDeclaredMethod(method, types);
            m.setAccessible(true);
            m.invoke(target, args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean checked(GuiNode node) {
        return Gui.onClient(() -> ((CheckBox) node.handle()).isChecked());
    }

    private static String state(GuiNode dividend, GuiNode oneTime) {
        return "dividend=" + checked(dividend) + ", one-time=" + checked(oneTime);
    }
}
