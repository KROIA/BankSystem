package net.kroia.banksystem.screen.uiElements;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.networking.BankSystemNetworking;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.minecraft.network.chat.Component;

import java.util.function.Consumer;

/**
 * BS-340: account browser for the Transfers screen. The filter text goes to the server (PaymentRequest
 * SEARCH_ACCOUNTS), which matches account name, account number or a member's player name and answers only number +
 * name, capped; the dialog shows a hint when the answer is capped. An empty filter lists the first accounts (BS-351).
 */
public class AccountBrowserPopup extends PickerPopup<PaymentRequest.AccountRef> {
    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".account_browser.";

    private int generation = 0;

    public AccountBrowserPopup(GuiScreen parent, Consumer<PaymentRequest.AccountRef> onPick) {
        super(parent, Component.translatable(PREFIX + "title"), Component.translatable(PREFIX + "cancel"),
                Component.translatable(PREFIX + "empty"), a -> a.name() + " (#" + a.accountNr() + ")", onPick);
        filterBox.setHoverTooltipSupplier(() -> Component.translatable(PREFIX + "filter_tooltip").getString());
        onFilterChanged("");
    }

    /** Searches again for the text now in the filter box (the GUI test sets the text programmatically). */
    public void refreshSearch() {
        onFilterChanged(filterBox.getText());
    }

    @Override
    protected boolean matches(PaymentRequest.AccountRef item, String filter) {
        return true; // the server already filtered
    }

    @Override
    protected void onFilterChanged(String text) {
        int gen = ++generation;
        String t = text.trim();
        BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(new PaymentRequest.Input(PaymentRequest.Op.SEARCH_ACCOUNTS,
                        0, 0, 0, net.kroia.banksystem.util.ItemID.INVALID_ID, 0, 0, 0, false, t, 0, 0))
                .thenAccept(out -> runLater(() -> {
                    if (gen != generation) return; // a newer search is on its way
                    setItems(out.accounts());
                    setHint(out.hasMore() ? Component.translatable(PREFIX + "refine", PaymentRequest.MAX_SEARCH_RESULTS).getString() : "");
                }));
    }
}
