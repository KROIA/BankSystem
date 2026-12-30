package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.banking.clientdata.BankData;
import net.kroia.banksystem.banking.clientdata.ItemInfoData;
import net.kroia.banksystem.screen.custom.BankDownloadScreen;
import net.kroia.banksystem.screen.custom.ModSettingsScreen;
import net.kroia.banksystem.screen.uiElements.ItemInfoWidget;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.util.ItemID;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.gui.Gui;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** BS-390 on the client: screen state only, nothing is shown or asked from the server. Register on the client only. */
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
