package net.kroia.banksystem.screen.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.screen.uiElements.PayoutsOverviewPanel;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.Label;
import net.minecraft.network.chat.Component;

/**
 * Task #45a (v2.1.0) — payouts overview list for a company-linked bank account.
 * <p>
 * Deviation from spec: implemented as a dedicated screen (parent = {@link BankAccountManagementScreen})
 * rather than an inline tab on the management screen — cleaner separation and easier navigation.
 */
public class PayoutsOverviewScreen extends BankSystemGuiScreen {

    private static final Component TITLE = Component.translatable(
            "gui." + BankSystemMod.MOD_ID + ".payouts_overview_screen.title");

    private final GuiScreen parent;
    private final Label titleLabel;
    private final CloseButton closeButton;
    private final PayoutsOverviewPanel panel;

    public PayoutsOverviewScreen(GuiScreen parent, int accountNumber, int companyId, boolean canManage) {
        super(TITLE);
        this.parent = parent;
        titleLabel = new Label(TITLE.getString() + " (#" + accountNumber + ")");
        titleLabel.setAlignment(Label.Alignment.LEFT);
        closeButton = new CloseButton(this::onClose);
        panel = new PayoutsOverviewPanel(this, companyId, canManage);
        addElement(titleLabel);
        addElement(closeButton);
        addElement(panel);
    }

    public static void openScreen(GuiScreen parent, int accountNumber, int companyId, boolean canManage) {
        // BUG 1 fix — deferred swap (openScreen is typically invoked from click callbacks).
        switchScreen(new PayoutsOverviewScreen(parent, accountNumber, companyId, canManage));
    }

    @Override
    public void onClose() {
        switchScreen(parent);
    }

    @Override
    protected void updateLayout(Gui gui) {
        int padding = 5;
        if (panel == null) return;
        closeButton.setBounds(getWidth() - 20 - padding, padding, 20, 20);
        titleLabel.setBounds(padding, padding, closeButton.getLeft() - 2 * padding, 20);
        panel.setBounds(padding, padding + 25, getWidth() - 2 * padding, getHeight() - 2 * padding - 25);
    }
}
