package net.kroia.banksystem.screen.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.minecraft.entity.custom.BankSystemDisplayBlockEntity;
import net.kroia.banksystem.networking.entity.UpdateDisplayBlockConfigPacket;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.layout.LayoutVertical;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.List;

public class DisplayConfigScreen extends BankSystemGuiScreen {

    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".display_config_screen.";
    private static final Component TITLE = Component.translatable(PREFIX + "title");
    private static final Component DISPLAY_TYPE = Component.translatable(PREFIX + "display_type");
    private static final Component SELECT_ACCOUNT = Component.translatable(PREFIX + "select_account");
    private static final Component SAVE = Component.translatable(PREFIX + "save");
    private static final Component LOADING = Component.translatable(PREFIX + "loading");
    private static final Component NO_ACCOUNT_SELECTED = Component.translatable(PREFIX + "no_account_selected");
    private static final Component NO_ACCOUNTS = Component.translatable(PREFIX + "no_accounts");

    private final BlockPos blockPos;
    private BankSystemDisplayBlockEntity.DisplayType selectedType;
    private int selectedAccount;
    private String selectedAccountName = "";
    private boolean dirty = false; // unsaved type / account selection

    private final Label titleLabel;
    private final Label typeLabel;
    private final Button overviewButton;
    private final Button historyButton;
    private final Label accountLabel;
    private final VerticalListView accountListView;
    private final Label selectedLabel;
    private final Button saveButton;
    private final CloseButton closeButton;

    public DisplayConfigScreen(BlockPos blockPos, BankSystemDisplayBlockEntity.DisplayType currentType, int currentAccount) {
        super(TITLE);
        this.blockPos = blockPos;
        this.selectedType = (currentType != null && currentType != BankSystemDisplayBlockEntity.DisplayType.NONE)
                ? currentType : BankSystemDisplayBlockEntity.DisplayType.BALANCE_OVERVIEW;
        this.selectedAccount = currentAccount;

        titleLabel = new Label(TITLE.getString());
        addElement(titleLabel);
        closeButton = new CloseButton(this::onClose);
        addElement(closeButton);

        typeLabel = new Label(DISPLAY_TYPE.getString());
        addElement(typeLabel);

        overviewButton = new Button(BankSystemDisplayBlockEntity.BALANCE_OVERVIEW_TEXT.getString());
        overviewButton.setOnFallingEdge(() -> {
            selectedType = BankSystemDisplayBlockEntity.DisplayType.BALANCE_OVERVIEW;
            dirty = true;
            updateTypeButtons();
            updateSaveButton();
        });
        addElement(overviewButton);

        historyButton = new Button(BankSystemDisplayBlockEntity.BALANCE_HISTORY_TEXT.getString());
        historyButton.setOnFallingEdge(() -> {
            selectedType = BankSystemDisplayBlockEntity.DisplayType.BALANCE_HISTORY;
            dirty = true;
            updateTypeButtons();
            updateSaveButton();
        });
        addElement(historyButton);

        accountLabel = new Label(SELECT_ACCOUNT.getString());
        addElement(accountLabel);

        accountListView = new VerticalListView();
        LayoutVertical layout = new LayoutVertical();
        layout.stretchX = true;
        accountListView.setLayout(layout);
        addElement(accountListView);

        selectedLabel = new Label("");
        addElement(selectedLabel);

        saveButton = new Button(SAVE.getString());
        saveButton.setOnFallingEdge(this::onSave);
        saveButton.setHoverTooltipSupplier(() -> saveButton.isInteractive() ? "" : NO_ACCOUNT_SELECTED.getString());
        addElement(saveButton);

        accountListView.addChild(centeredLine(LOADING));
        updateTypeButtons();
        updateSaveButton();
        loadAccounts();
    }

    @Override
    protected void updateLayout(Gui gui) {
        int w = getWidth();
        int h = getHeight();
        int p = 5;
        int centerW = Math.min(300, w - p * 2);
        int x = (w - centerW) / 2;
        int y = p;

        closeButton.setBounds(w - p - 20, p, 20, 20);
        titleLabel.setBounds(p, p, closeButton.getLeft() - 2 * p, 20);
        y += 25;

        typeLabel.setBounds(x, y, centerW, 14);
        y += 18;

        int halfW = (centerW - p) / 2;
        overviewButton.setBounds(x, y, halfW, 20);
        historyButton.setBounds(x + halfW + p, y, halfW, 20);
        y += 28;

        accountLabel.setBounds(x, y, centerW, 14);
        y += 18;

        int listH = h - y - 60;
        accountListView.setBounds(x, y, centerW, Math.max(40, listH));
        y += Math.max(40, listH) + p;

        selectedLabel.setBounds(x, y, centerW, 14);
        y += 20;

        saveButton.setBounds(x, y, centerW, 22);
    }

    private void updateTypeButtons() {
        boolean isOverview = selectedType == BankSystemDisplayBlockEntity.DisplayType.BALANCE_OVERVIEW;
        GuiColors.setButtonColor(overviewButton, isOverview ? GuiColors.SELECTED : 0);
        GuiColors.setButtonColor(historyButton, !isOverview ? GuiColors.SELECTED : 0);
    }

    private void updateSaveButton() {
        saveButton.setInteractive(selectedAccount > 0);
        GuiColors.setButtonColor(saveButton, dirty && selectedAccount > 0 ? GuiColors.UNSAVED : 0);
    }

    private static Label centeredLine(Component text) {
        Label line = new Label(text.getString());
        line.setAlignment(GuiElement.Alignment.CENTER);
        return line;
    }

    private void updateSelectedLabel() {
        if (selectedAccount > 0) {
            String name = selectedAccountName.isEmpty() ? "#" + selectedAccount : selectedAccountName;
            selectedLabel.setText(Component.translatable(PREFIX + "selected", name, selectedAccount).getString());
        } else {
            selectedLabel.setText(NO_ACCOUNT_SELECTED.getString());
        }
    }

    private void loadAccounts() {
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        getBankManager().getBankAccountsDataAsync(player.getUUID()).thenAccept(this::onAccountsReceived);
    }

    private void onAccountsReceived(List<BankAccountData> accounts) {
        Minecraft.getInstance().execute(() -> {
            accountListView.removeChilds();
            if (accounts == null || accounts.isEmpty()) {
                accountListView.addChild(centeredLine(NO_ACCOUNTS));
                updateSelectedLabel();
                return;
            }

            for (BankAccountData account : accounts) {
                if (!account.hasAnyPermission(Minecraft.getInstance().player.getUUID(), BankPermission.getAllPermissions()))
                    continue;

                GuiElement row = new GuiElement(0, 0, 100, 22) {
                    @Override protected void render() {}
                    @Override protected void layoutChanged() {
                        for (var child : getChilds()) {
                            if (child instanceof ItemView iv) {
                                iv.setBounds(2, 2, 18, 18);
                            } else if (child instanceof Button btn) {
                                btn.setBounds(22, 0, getWidth() - 22, 22);
                            }
                        }
                    }
                };
                row.setEnableBackground(false);
                row.setEnableOutline(false);

                ItemView icon = new ItemView();
                icon.setItemStack(account.accountIcon != null ? account.accountIcon.getStack() : null);
                icon.setShowTooltip(true);
                row.addChild(icon);

                boolean isSelected = account.accountNumber == selectedAccount;
                Button btn = new Button(account.accountName + " (#" + account.accountNumber + ")");
                GuiColors.setButtonColor(btn, isSelected ? GuiColors.SELECTED : 0);
                btn.setOnFallingEdge(() -> {
                    selectedAccount = account.accountNumber;
                    selectedAccountName = account.accountName;
                    dirty = true;
                    refreshAccountHighlights();
                    updateSelectedLabel();
                    updateSaveButton();
                });
                row.addChild(btn);

                accountListView.addChild(row);

                if (isSelected) {
                    selectedAccountName = account.accountName;
                }
            }
            if (accountListView.getChilds().isEmpty())
                accountListView.addChild(centeredLine(NO_ACCOUNTS));
            updateSelectedLabel();
        });
    }

    private void refreshAccountHighlights() {
        for (var child : accountListView.getChilds()) {
            for (var sub : child.getChilds()) {
                if (sub instanceof Button btn) {
                    String text = btn.getText();
                    boolean isThis = text.endsWith("#" + selectedAccount + ")");
                    GuiColors.setButtonColor(btn, isThis ? GuiColors.SELECTED : 0);
                }
            }
        }
    }

    private void onSave() {
        if (selectedAccount <= 0 || selectedType == null || selectedType == BankSystemDisplayBlockEntity.DisplayType.NONE) {
            return;
        }
        UpdateDisplayBlockConfigPacket.sendToServer(blockPos, selectedType.getId(), selectedAccount);
        dirty = false;
        onClose();
    }

    @Override
    public void onClose() {
        if (dirty) {
            // Save = onSave (closes on success); greyed out while no account is selected.
            QuestionScreen question = QuestionScreen.unsavedChanges(this, () -> { dirty = false; onClose(); }, this::onSave);
            if (selectedAccount <= 0) question.disableAction(NO_ACCOUNT_SELECTED.getString());
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(question);
            return;
        }
        super.onClose();
    }
}
