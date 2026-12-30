package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.screen.custom.ATMScreen;
import net.kroia.banksystem.screen.custom.AuditScreen;
import net.kroia.banksystem.screen.custom.CompanyManagementScreen;
import net.kroia.banksystem.screen.uiElements.PickerPopup;
import net.kroia.banksystem.screen.uiElements.tabbody.DangerTabBody;
import net.kroia.banksystem.screen.uiElements.tabbody.StatisticsTabBody;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.gui.Gui;
import net.minecraft.network.chat.Component;

import java.util.List;

/** BS-389: the ATM's tab bar and Convert words, the audit page arrows, the statistics bar sections. Client only. */
public class UxScreensGuiTests extends TestSuite {

    private static final String ATM = "gui.banksystem.atm_screen.";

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
        addTest("atm_tabs_and_convert_words", this::atmTabs);
        addTest("audit_arrows_greyed_out", this::auditArrows);
        addTest("atm_withdraw_greyed_without_amount", this::atmNoAmount);
        addTest("statistics_bar_sections", this::barSections);
        addTest("company_payouts_tab_and_danger_zone", this::companyTabs);
        addTest("danger_zone_confirm_takes_long_names", this::longCompanyName);
        addTest("founder_picker_says_could_not_load", this::founderPickerNoData);
    }

    @Override
    public void teardown() {
        if (Gui.screen() instanceof ATMScreen || Gui.screen() instanceof AuditScreen
                || Gui.screen() instanceof CompanyManagementScreen || Gui.screen() instanceof PickerPopup) Gui.close();
    }

    private static String text(String key, Object... args) {
        return Gui.onClient(() -> Component.translatable(key, args).getString());
    }

    private static int shown(String text) {
        // labels only: a button has its text too, and holds a label with it
        return Gui.findAll(n -> n.visible() && n.handle() instanceof net.kroia.modutilities.gui.elements.Label && text.equals(n.text())).size();
    }

    private TestResult atmTabs() {
        Gui.onClient(ATMScreen::openScreen);
        Gui.waitForScreen(ATMScreen.class, 100);
        Gui.waitTicks(10);
        String convert = text(ATM + "tab_convert"), receive = text(ATM + "receive_button");
        if (shown(receive) != 1) return fail("Withdraw tab is not selected on open");
        Gui.click(convert); // the tab title: the only "Convert" while the Withdraw tab is selected
        Gui.waitTicks(10);
        String machine = text(ATM + "converter_available_text").replace("{amount}", "");
        boolean words = shown(text(ATM + "converter_convert_button")) >= 1
                && shown(text(ATM + "converter_drop_remainder_button")) == 1
                && shown(text(ATM + "converter_deposit_to_bank_button")) == 1
                && !Gui.findAll(n -> n.visible() && n.text() != null && n.text().startsWith(machine)).isEmpty();
        if (!words) return fail("Convert tab words missing");
        if (shown(receive) != 0) return fail("Withdraw button still shown on the Convert tab");
        Gui.click(text(ATM + "tab_withdraw"));
        Gui.waitTicks(10);
        return assertTrue("back on the Withdraw tab", shown(receive) == 1);
    }

    private TestResult atmNoAmount() {
        Gui.onClient(ATMScreen::openScreen);
        Gui.waitForScreen(ATMScreen.class, 100);
        Gui.waitTicks(10);
        String receive = text(ATM + "receive_button");
        var buttons = Gui.findAll(n -> n.visible() && n.handle() instanceof Button && receive.equals(n.text()));
        if (buttons.size() != 1) return fail("Withdraw button not shown");
        return assertFalse("Withdraw usable with nothing chosen",
                Gui.onClient(() -> ((Button) buttons.get(0).handle()).isInteractive()));
    }

    private TestResult auditArrows() {
        Gui.onClient(() -> AuditScreen.openScreen(Integer.MAX_VALUE)); // no such account: one empty page
        Gui.waitForScreen(AuditScreen.class, 100);
        Gui.waitTicks(20);
        for (String key : List.of("prev", "next")) {
            String arrow = text("gui.banksystem.audit_screen." + key);
            var nodes = Gui.findAll(n -> n.visible() && n.handle() instanceof Button && arrow.equals(n.text()));
            if (nodes.size() != 1) return fail(key + " arrow not shown");
            if (Gui.onClient(() -> ((Button) nodes.get(0).handle()).isInteractive()))
                return fail(key + " arrow not greyed out on the only page");
        }
        return assertTrue("page number", shown(text("gui.banksystem.audit_screen.page", 1)) == 1);
    }

    /** A company that does not exist, opened with founder rights: every tab shows. */
    private TestResult companyTabs() {
        String company = "gui.banksystem.company_management_screen.";
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(
                new CompanyManagementScreen(Integer.MAX_VALUE, "UxTestCo", true, true)));
        Gui.waitForScreen(CompanyManagementScreen.class, 100);
        Gui.waitTicks(20);
        Gui.click(text(company + "tab.payouts"));
        Gui.waitTicks(10);
        if (shown(text("gui.banksystem.payouts_overview_screen.new_payout")) != 1)
            return fail("the Payouts tab does not show the payout list's actions");
        Gui.click(text(company + "tab.danger"));
        Gui.waitTicks(10);
        String transfer = text(company + "transfer_founder");
        var buttons = Gui.findAll(n -> n.visible() && n.handle() instanceof Button && transfer.equals(n.text()));
        if (buttons.size() != 1) return fail("Transfer button not shown before a founder is picked");
        return assertTrue("Transfer greyed out until a founder is picked",
                !Gui.onClient(() -> ((Button) buttons.get(0).handle()).isClickable()));
    }

    private TestResult longCompanyName() {
        String name = "A company name far longer than twenty characters";
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(
                new CompanyManagementScreen(Integer.MAX_VALUE, name, true, true)));
        Gui.waitForScreen(CompanyManagementScreen.class, 100);
        Gui.waitTicks(20);
        Gui.click(text("gui.banksystem.company_management_screen.tab.danger"));
        Gui.waitTicks(10);
        var boxes = Gui.findAll(n -> n.visible() && n.handle() instanceof TextBox);
        if (boxes.isEmpty()) return fail("no confirm box");
        for (var box : boxes)
            if (Gui.onClient(() -> ((TextBox) box.handle()).getMaxChars()) < name.length())
                return fail("the confirm box can't hold the company name");
        return pass("confirm box takes " + name.length() + " characters");
    }

    /** No account data (here: no such account) is not "no other workers". */
    private TestResult founderPickerNoData() {
        Gui.onClient(() -> {
            var screen = new CompanyManagementScreen(Integer.MAX_VALUE, "UxTestCo", true, true);
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
            new DangerTabBody(screen).openTargetPicker(Integer.MAX_VALUE);
        });
        Gui.waitForScreen(PickerPopup.class, 100);
        String expected = text("gui.banksystem.request.could_not_load");
        for (int i = 0; i < 600 && shown(expected) == 0; i++) Gui.waitTicks(1);
        return assertTrue("the picker says it could not load", shown(expected) == 1);
    }

    private TestResult barSections() {
        // chart height 60: earnings above row 30, spendings below it
        int[] earn = StatisticsTabBody.barSection(50, 100, 60, true);
        int[] spend = StatisticsTabBody.barSection(100, 100, 60, false);
        int[] none = StatisticsTabBody.barSection(0, 100, 60, true);
        String got = earn[0] + "-" + earn[1] + " " + spend[0] + "-" + spend[1] + " " + (none[1] - none[0]);
        return assertEquals("sections", "15-30 30-59 0", got);
    }
}
