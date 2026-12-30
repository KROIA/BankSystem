package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemModSettings;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceLimit;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceRight;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettings;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettingsHolder;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettingsScreen;
import net.kroia.banksystem.minecraft.entity.custom.BankSystemDisplayBlockEntity;
import net.kroia.banksystem.networking.general.ModSettingsRequest;
import net.kroia.banksystem.screen.custom.BalanceHistoryScreen;
import net.kroia.banksystem.screen.custom.DisplayConfigScreen;
import net.kroia.banksystem.screen.custom.ModSettingsScreen;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.SettingsList;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.kroia.modutilities.setting.SettingsStore;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.gui.Gui;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * BS-389: the settings screens. Search in the mod settings, the cause of a missing answer, greyed-out Save, asking
 * before unsaved changes are dropped, the empty line of the balance history. Client only.
 */
public class UxSettingsGuiTests extends TestSuite {

    private static final String SETTINGS = "gui.banksystem.mod_settings_screen.";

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
        addTest("settings_search_finds_texts_and_values", this::settingsSearch);
        addTest("settings_name_the_missing_answer", this::noAnswer);
        addTest("settings_search_finds_on_and_off", this::searchOnOff);
        addTest("display_setup_save_and_unsaved", this::displaySetup);
        addTest("block_settings_ask_when_unsaved", this::blockSettings);
        addTest("balance_history_empty_line", this::emptyHistory);
    }

    @Override
    public void teardown() {
        if (Gui.screen() instanceof QuestionScreen || Gui.screen() instanceof DisplayConfigScreen
                || Gui.screen() instanceof InterfaceSettingsScreen || Gui.screen() instanceof BalanceHistoryScreen)
            Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(null));
    }

    private static String text(String key) {
        return Gui.onClient(() -> Component.translatable(key).getString());
    }

    private TestResult settingsSearch() {
        String got = Gui.onClient(() -> {
            BankSystemModSettings settings = new BankSystemModSettings();
            settings.PLAYER.STARTING_BALANCE.set(987654L);
            ModSettingsScreen screen = new ModSettingsScreen(null);
            screen.handleResponse(new ModSettingsRequest.OutputData(true, "",
                    new SettingsStore().toJsonString(settings.getEditableGroups())), "");
            SettingsList list = screen.getSettingsList();
            int all = list.getListView().getChilds().size();
            list.setSearch("987654"); // a value
            int byValue = list.getListView().getChilds().size();
            list.setSearch("zzzz_nothing");
            int none = list.getListView().getChilds().size();
            list.setSearch("");
            return (all == settings.getEditableGroups().size()) + " " + byValue + " " + none + " "
                    + (list.getListView().getChilds().size() == all);
        });
        return assertEquals("all categories, by value, nothing, cleared", "true 1 0 true", got);
    }

    /** A check box shows no word; the search finds it by "on" / "off" of the current language. */
    private TestResult searchOnOff() {
        String got = Gui.onClient(() -> {
            StringBuilder out = new StringBuilder();
            String off = " " + Component.translatable("options.off").getString();
            for (boolean on : new boolean[]{false, true}) {
                BankSystemModSettings settings = new BankSystemModSettings();
                settings.UTILITIES.LOGGING_ENABLE_INFO.set(on); // a row
                settings.INTEGRATIONS.DISCORD_ENABLED.set(on);  // a section
                ModSettingsScreen screen = new ModSettingsScreen(null);
                screen.handleResponse(new ModSettingsRequest.OutputData(true, "",
                        new SettingsStore().toJsonString(settings.getEditableGroups())), "");
                SettingsList list = screen.getSettingsList();
                for (String key : List.of("Utilities.LOGGING_ENABLE_INFO", "Integrations.DISCORD_ENABLED")) {
                    list.setSearch(Component.translatable(SETTINGS + "setting." + key).getString() + off);
                    out.append(list.getListView().getChilds().size()).append(' ');
                }
            }
            return out.toString().trim();
        });
        return assertEquals("found by 'off' only while off (row, section)", "1 1 0 0", got);
    }

    private TestResult noAnswer() {
        String got = Gui.onClient(() -> {
            ModSettingsScreen screen = new ModSettingsScreen(null);
            screen.handleResponse(null, "");
            return screen.statusText();
        });
        return assertEquals("status", text(SETTINGS + "status.no_answer"), got);
    }

    private TestResult displaySetup() {
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(new DisplayConfigScreen(BlockPos.ZERO, null, 0)));
        Gui.waitForScreen(DisplayConfigScreen.class, 20);
        Gui.waitTicks(5);
        String save = text("gui.banksystem.display_config_screen.save");
        var buttons = Gui.findAll(n -> n.visible() && n.handle() instanceof Button && save.equals(n.text()));
        if (buttons.size() != 1) return fail("Save button not shown");
        if (Gui.onClient(() -> ((Button) buttons.get(0).handle()).isInteractive()))
            return fail("Save usable without an account");
        Gui.click(Gui.onClient(() -> BankSystemDisplayBlockEntity.BALANCE_HISTORY_TEXT.getString()));
        Gui.waitTicks(2);
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.screen().onClose());
        Gui.waitForScreen(QuestionScreen.class, 20);
        Gui.waitTicks(2);
        Gui.click(text("gui.modutilities.discard"));
        Gui.waitTicks(10);
        return assertTrue("Discard closes", !(Gui.screen() instanceof QuestionScreen) && !(Gui.screen() instanceof DisplayConfigScreen));
    }

    private TestResult blockSettings() {
        InterfaceSettings settings = new InterfaceSettings();
        InterfaceSettingsHolder holder = new InterfaceSettingsHolder() {
            @Override public @Nullable UUID owner() { return null; }
            @Override public InterfaceSettings settings() { return settings; }
            @Override public void setSettings(InterfaceSettings s) {}
            @Override public List<InterfaceRight> offeredRights() { return List.of(InterfaceRight.DEPOSIT); }
            @Override public List<InterfaceLimit> offeredLimits() { return List.of(new InterfaceLimit("set", "gui.banksystem.test.set")); }
            @Override public Component settingsTitle() { return Component.translatable("gui.banksystem.interface_settings.title.bank_interface"); }
        };
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(
                new InterfaceSettingsScreen(BlockPos.ZERO, holder, List.of(), settings)));
        Gui.waitForScreen(InterfaceSettingsScreen.class, 20);
        Gui.waitTicks(5);
        var boxes = Gui.findAll(n -> n.visible() && n.handle() instanceof TextBox);
        if (boxes.size() != 1) return fail("limit box not shown");
        Gui.onClient(() -> {
            ((TextBox) boxes.get(0).handle()).setText("7");
            net.kroia.modutilities.gui.client.ClientCompat.screen().onClose();
        });
        Gui.waitTicks(5);
        return assertTrue("asked before the change is dropped", Gui.screen() instanceof QuestionScreen);
    }

    private TestResult emptyHistory() {
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(
                new BalanceHistoryScreen(null, Integer.MAX_VALUE))); // no such account
        Gui.waitForScreen(BalanceHistoryScreen.class, 20);
        String expected = text("gui.banksystem.balance_history.no_data");
        String got = null;
        for (int i = 0; i < 600; i++) {
            got = Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.screen() instanceof BalanceHistoryScreen s ? s.chartMessage() : null);
            if (expected.equals(got)) break;
            Gui.waitTicks(1);
        }
        return assertEquals("text over the empty chart", expected, got);
    }
}
