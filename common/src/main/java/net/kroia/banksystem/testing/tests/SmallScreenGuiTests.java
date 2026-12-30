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
                fail.invoke(screen);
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
