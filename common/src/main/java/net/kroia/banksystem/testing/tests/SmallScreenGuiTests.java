package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.banking.clientdata.BankData;
import net.kroia.banksystem.banking.clientdata.ItemInfoData;
import net.kroia.banksystem.minecraft.block.BankSystemBlocks;
import net.kroia.banksystem.minecraft.entity.custom.BankTerminalBlockEntity;
import net.kroia.banksystem.minecraft.menu.custom.BankTerminalContainerMenu;
import net.kroia.banksystem.screen.custom.BankDownloadScreen;
import net.kroia.banksystem.screen.custom.BankTerminalScreen;
import net.kroia.banksystem.screen.custom.ModSettingsScreen;
import net.kroia.banksystem.screen.uiElements.ItemInfoWidget;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.util.ItemID;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.testkit.gui.Gui;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** BS-390 on the client: screen state only, nothing is shown and no answer is waited for. Register on the client only. */
public class SmallScreenGuiTests extends TestSuite {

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
        addTest("download_accounts_need_withdraw", this::downloadPermission);
        addTest("settings_apply_off_after_failed_load", this::applyOffAfterFailedLoad);
        addTest("account_search_keeps_amount_order", this::searchKeepsOrder);
        addTest("terminal_search_keeps_could_not_load", this::terminalCouldNotLoad);
        addTest("audit_columns_do_not_overlap", this::auditColumns);
        addTest("button_texts_fit_in_every_language", this::buttonTextsFit);
    }

    private TestResult downloadPermission() {
        int filter = Gui.onClient(() -> BankDownloadScreen.accountSelection(null,
                Minecraft.getInstance().player.getUUID(), accountNr -> {}).permissionFilter());
        return assertEquals(BankPermission.WITHDRAW.getValue(), filter);
    }

    private TestResult applyOffAfterFailedLoad() {
        boolean clickable = Gui.onClient(() -> {
            ModSettingsScreen screen = new ModSettingsScreen(null);
            screen.handleResponse(null, ""); // the load got no answer
            return screen.isApplyClickable();
        });
        return assertFalse("Apply usable without loaded settings", clickable);
    }

    /** Every column of the audit list has room of its own, down to a 1280x960 window at GUI scale 3. */
    private TestResult auditColumns() {
        String widths = Gui.onClient(() -> {
            var screen = new net.kroia.banksystem.screen.custom.AuditScreen(1);
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
            StringBuilder tooSmall = new StringBuilder();
            try {
                var colW = screen.getClass().getDeclaredField("colW");
                colW.setAccessible(true);
                for (int width : new int[]{640, 426}) {
                    net.kroia.testkit.compat.InputCompat.resize(screen, width, 320);
                    for (int w : (int[]) colW.get(screen))
                        if (w < 12) tooSmall.append(width).append(": ").append(java.util.Arrays.toString((int[]) colW.get(screen))).append(' ');
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            } finally {
                screen.onClose();
            }
            return tooSmall.toString();
        });
        return assertEquals("", widths);
    }

    /** The Bank Terminal and the bank settings at 1920x1080, GUI scale 2: no text is wider than its button or label. */
    private TestResult buttonTextsFit() {
        Minecraft mc = Minecraft.getInstance();
        var before = net.minecraft.locale.Language.getInstance();
        StringBuilder clipped = new StringBuilder();
        try {
            for (String code : List.of("en_us", "de_de", "de_ch", "zh_cn")) {
                Gui.onClient(() -> net.minecraft.locale.Language.inject(net.minecraft.client.resources.language.ClientLanguage
                        .loadFrom(mc.getResourceManager(), List.of("en_us", code), false)));
                clippedTexts(code, () -> new BankTerminalScreen(new BankTerminalContainerMenu(9_502, mc.player.getInventory(),
                        new BankTerminalBlockEntity(BlockPos.ZERO, BankSystemBlocks.BANK_TERMINAL_BLOCK.get().defaultBlockState())),
                        mc.player.getInventory(), Component.empty()), clipped);
                clippedTexts(code, net.kroia.banksystem.screen.custom.BankSystemSettingScreen::new, clipped);
            }
        } finally {
            Gui.onClient(() -> net.minecraft.locale.Language.inject(before));
        }
        return assertEquals("", clipped.toString());
    }

    private static void clippedTexts(String language, java.util.function.Supplier<net.minecraft.client.gui.screens.Screen> screen,
                                     StringBuilder out) {
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen.get()));
        try {
            for (var p : Gui.layoutProblems(1920, 1080, 2))
                if (p.kind() == net.kroia.testkit.gui.Layout.Kind.TEXT) out.append(language).append(' ').append(p).append("; ");
        } finally {
            Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(null));
        }
    }

    /** Typing in the search box after a failed load must not bring "Loading..." back. */
    private TestResult terminalCouldNotLoad() {
        String note = Gui.onClient(() -> {
            var terminal = new BankTerminalBlockEntity(BlockPos.ZERO,
                    BankSystemBlocks.BANK_TERMINAL_BLOCK.get().defaultBlockState());
            var player = Minecraft.getInstance().player;
            var screen = new BankTerminalScreen(new BankTerminalContainerMenu(9_501, player.getInventory(), terminal),
                    player.getInventory(), Component.empty());
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen); // onClose needs a shown screen
            try {
                var fail = BankTerminalScreen.class.getDeclaredMethod("showCouldNotLoad");
                var search = BankTerminalScreen.class.getDeclaredMethod("onSearchChanged", String.class);
                var listNote = BankTerminalScreen.class.getDeclaredField("listNote");
                fail.setAccessible(true);
                search.setAccessible(true);
                listNote.setAccessible(true);
                var rows = BankTerminalScreen.class.getDeclaredField("bankElements");
                rows.setAccessible(true);
                ((java.util.List<?>) rows.get(screen)).add(null); // a row from before the failed load
                fail.invoke(screen);
                if (!((java.util.List<?>) rows.get(screen)).isEmpty()) return "old rows kept: the next update adds none";
                search.invoke(screen, "a");
                Label label = (Label) listNote.get(screen);
                return label == null ? "" : label.getText();
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            } finally {
                screen.onClose(); // drops the answers of the requests it sent
            }
        });
        String expected = Gui.onClient(() -> Component.translatable("gui.banksystem.request.could_not_load").getString());
        return assertEquals(expected, note);
    }

    private TestResult searchKeepsOrder() {
        ItemID item = new ItemID((short) 1);
        List<BankAccountData> accounts = new ArrayList<>();
        for (int nr = 1; nr <= 8; nr++) // the higher the number, the more it holds
            accounts.add(new BankAccountData(nr, "Account " + nr, null, null, Map.of(),
                    Map.of(item, new BankData(item, nr * 100L, 0L))));
        List<Integer> shown = Gui.onClient(() -> {
            ItemInfoWidget widget = new ItemInfoWidget();
            widget.setItemInfo(new ItemInfoData(item, 36, 0, accounts));
            widget.applyPlayerFiler("account");
            return widget.shownAccounts();
        });
        return assertEquals(List.of(8, 7, 6, 5, 4, 3, 2, 1), shown);
    }
}
