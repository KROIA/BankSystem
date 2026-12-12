package net.kroia.banksystem.screen.uiElements;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.networking.BankSystemNetworking;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.minecraft.network.chat.Component;

import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/**
 * BS-329: modal company picker for the Transfers screen. Lists every company by name (PaymentRequest LIST_COMPANIES,
 * which answers only company name + account number) and hands back the company's bank account.
 */
public class CompanyPickerPopup extends BankSystemGuiScreen {

    public static final Component TITLE = Component.translatable("gui." + BankSystemMod.MOD_ID + ".company_picker.title");
    public static final Component CANCEL = Component.translatable("gui." + BankSystemMod.MOD_ID + ".company_picker.cancel");
    public static final Component EMPTY = Component.translatable("gui." + BankSystemMod.MOD_ID + ".company_picker.empty");

    private final GuiScreen parent;
    private final Consumer<PaymentRequest.AccountRef> onPick;
    private final Frame frame = new Frame();
    private final Label titleLabel = new Label(TITLE.getString());
    private final VerticalListView list = new VerticalListView();
    private final Button cancel;

    public CompanyPickerPopup(GuiScreen parent, Consumer<PaymentRequest.AccountRef> onPick) {
        super(TITLE);
        this.parent = parent;
        this.onPick = onPick;
        LayoutGrid l = new LayoutGrid();
        l.columns = 1; l.rows = 0; l.spacing = 2; l.padding = 2;
        l.stretchX = true; l.stretchY = false;
        l.alignment = GuiElement.Alignment.TOP;
        list.setLayout(l);
        list.addChild(new Label(EMPTY.getString()));
        cancel = new Button(CANCEL.getString(), () -> switchScreen(parent));
        addElement(frame);
        frame.addChild(titleLabel);
        frame.addChild(list);
        frame.addChild(cancel);

        BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(
                        PaymentRequest.Input.of(PaymentRequest.Op.LIST_COMPANIES, 0))
                .thenAccept(out -> runLater(() -> populate(out.accounts())));
    }

    private void populate(List<PaymentRequest.AccountRef> companies) {
        list.removeChilds();
        if (companies.isEmpty()) {
            list.addChild(new Label(EMPTY.getString()));
        } else {
            for (PaymentRequest.AccountRef c : companies.stream()
                    .sorted(Comparator.comparing(PaymentRequest.AccountRef::name, String.CASE_INSENSITIVE_ORDER)).toList()) {
                Button row = new Button(c.name(), () -> {
                    switchScreen(parent);
                    onPick.accept(c);
                });
                row.setHeight(20);
                list.addChild(row);
            }
        }
        if (getGui() != null) updateLayout(getGui());
    }

    @Override
    protected void updateLayout(Gui gui) {
        int fw = 260, fh = 240, p = 5;
        frame.setBounds((getWidth() - fw) / 2, (getHeight() - fh) / 2, fw, fh);
        titleLabel.setBounds(p, p, fw - 2 * p, 20);
        cancel.setBounds(fw - p - 60, fh - p - 20, 60, 20);
        list.setBounds(p, titleLabel.getBottom() + 2, fw - 2 * p, fh - titleLabel.getBottom() - 30);
    }
}
