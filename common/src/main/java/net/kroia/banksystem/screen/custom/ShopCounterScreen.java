package net.kroia.banksystem.screen.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.networking.entity.ShopCounterRequest;
import net.kroia.banksystem.networking.entity.ShopCounterViewPacket;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.elements.Label;
import net.minecraft.network.chat.Component;

/**
 * BS-330 C5 placeholder: shows the latest {@link ShopCounterViewPacket.View} as text so the server logic can be opened and
 * followed in game. C6 replaces it with the config, checkout (keypad) and customer screens.
 */
public class ShopCounterScreen extends BankSystemGuiScreen {

    private ShopCounterViewPacket.View view;
    private final Label label = new Label("");
    private boolean closedByServer = false;

    public ShopCounterScreen(ShopCounterViewPacket.View view) {
        super(Component.translatable("block." + BankSystemMod.MOD_ID + ".shop_counter"));
        this.view = view;
        addElement(label);
        refresh();
    }

    public ShopCounterViewPacket.View getView() { return view; }

    public void update(ShopCounterViewPacket.View v) {
        view = v;
        refresh();
    }

    /** The server ended the session: do not send CLOSE back. */
    public void closeFromServer() { closedByServer = true; }

    private void refresh() {
        label.setText(view.screen() + " " + view.state() + " amount=" + view.amount() + " " + view.result());
    }

    @Override
    protected void updateLayout(Gui gui) {
        label.setBounds(8, 8, getWidth() - 16, 14);
    }

    @Override
    public void removed() {
        if (!closedByServer) ShopCounterRequest.send(view.pos(), ShopCounterRequest.Op.CLOSE);
        super.removed();
    }
}
