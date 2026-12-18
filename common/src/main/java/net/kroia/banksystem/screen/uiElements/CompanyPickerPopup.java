package net.kroia.banksystem.screen.uiElements;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.networking.BankSystemNetworking;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.minecraft.network.chat.Component;

import java.util.Comparator;
import java.util.function.Consumer;

/**
 * BS-329: modal company picker for the Transfers screen. Lists every company by name (PaymentRequest LIST_COMPANIES,
 * which answers only company name + account number) and hands back the company's bank account. BS-340: filter box.
 */
public class CompanyPickerPopup extends PickerPopup<PaymentRequest.AccountRef> {

    public static final Component TITLE = Component.translatable("gui." + BankSystemMod.MOD_ID + ".company_picker.title");
    public static final Component CANCEL = Component.translatable("gui." + BankSystemMod.MOD_ID + ".company_picker.cancel");
    public static final Component EMPTY = Component.translatable("gui." + BankSystemMod.MOD_ID + ".company_picker.empty");

    public CompanyPickerPopup(GuiScreen parent, Consumer<PaymentRequest.AccountRef> onPick) {
        super(parent, TITLE, CANCEL, EMPTY, PaymentRequest.AccountRef::name, onPick);
        BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(
                        PaymentRequest.Input.of(PaymentRequest.Op.LIST_COMPANIES, 0))
                .thenAccept(out -> runLater(() -> setItems(out.accounts().stream()
                        .sorted(Comparator.comparing(PaymentRequest.AccountRef::name, String.CASE_INSENSITIVE_ORDER)).toList())));
    }
}
