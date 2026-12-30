package net.kroia.banksystem.screen.uiElements;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.clientdata.BankUserData;
import net.kroia.banksystem.util.BankSystemGuiElement;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.function.Consumer;

public class BankUserWidget extends BankSystemGuiElement {

    public static class TEXT
    {
        public static final String PREFIX = "gui."+ BankSystemMod.MOD_ID+".bank_user_widget.";
        public static final Component PERMISSION_EDIT_BUTTON = Component.translatable(PREFIX+"permission_edit_button");
        public static final Component REMOVE_BUTTON = Component.translatable(PREFIX+"remove_button");
        public static final Component CANNOT_REMOVE_LAST_MANAGER = Component.translatable(PREFIX+"cannot_remove_last_manager");

        public static final Component PERMISSION_SCREEN = Component.translatable(PREFIX+"permission_screen");
        public static final Component PERMISSION_DEPOSIT = Component.translatable(PREFIX+"permission_deposit");
        public static final Component PERMISSION_WITHDRAW = Component.translatable(PREFIX+"permission_withdraw");
        public static final Component PERMISSION_MANAGE = Component.translatable(PREFIX+"permission_manage");
        public static final Component PERMISSION_SAVE = Component.translatable(PREFIX+"permission_save");
        public static final Component PERMISSION_CANCEL = Component.translatable(PREFIX+"permission_cancel");
    }

    private static class PermissionEditScreen extends BankSystemGuiScreen {
        private final GuiScreen parentScreen;
        private final BankUserData userData;

        private final CheckBox permissionDepositCheckBox;
        private final CheckBox permissionWithdrawCheckBox;
        private final CheckBox permissionManageCheckBox;
        private final Button saveButton;
        private final Button cancelButton;
        private final Label titleLabel;
        private final CloseButton closeButton;

        private final Consumer<Integer> onPermissionSet;

        protected PermissionEditScreen(BankUserData userDatam,
                                       Consumer<Integer> onPermissionSet,
                                       GuiScreen parentScreen) {
            super(Component.translatable(TEXT.PREFIX + "permission_screen", userDatam.userName));
            this.userData = userDatam;
            this.onPermissionSet = onPermissionSet;
            this.parentScreen = parentScreen;

            permissionDepositCheckBox = new CheckBox(TEXT.PERMISSION_DEPOSIT.getString());
            permissionWithdrawCheckBox = new CheckBox(TEXT.PERMISSION_WITHDRAW.getString());
            permissionManageCheckBox = new CheckBox(TEXT.PERMISSION_MANAGE.getString());
            saveButton = new Button(TEXT.PERMISSION_SAVE.getString(), this::onSaveButtonClicked);
            cancelButton = new Button(TEXT.PERMISSION_CANCEL.getString(), this::leave);
            titleLabel = new Label(getTitle().getString());
            titleLabel.setId("permission_title");
            closeButton = new CloseButton(this::onClose);

            // Set the checkboxes based on the user data permissions
            permissionDepositCheckBox.setChecked(BankPermission.hasPermission(userData.permissions, BankPermission.DEPOSIT));
            permissionWithdrawCheckBox.setChecked(BankPermission.hasPermission(userData.permissions, BankPermission.WITHDRAW));
            permissionManageCheckBox.setChecked(BankPermission.hasPermission(userData.permissions, BankPermission.MANAGE));


            addElement(permissionDepositCheckBox);
            addElement(permissionWithdrawCheckBox);
            addElement(permissionManageCheckBox);
            addElement(saveButton);
            addElement(cancelButton);
            addElement(titleLabel);
            addElement(closeButton);
        }

        @Override
        protected void updateLayout(Gui gui) {
            int width = getWidth();
            int height = getHeight();
            int spacing = 5;
            int elementHeight = 20;
            int xCenter = width / 2;
            int yCenter = height / 2;

            int xStart = xCenter - width/4; // Center the elements horizontally
            int yStart = yCenter - (4 * elementHeight + 3 * spacing) / 2; // Center the elements vertically

            closeButton.setBounds(width - 25, spacing, 20, 20);
            titleLabel.setBounds(spacing, spacing, closeButton.getLeft() - 2 * spacing, elementHeight);
            permissionDepositCheckBox.setBounds(xStart, yStart, width / 2, elementHeight);
            permissionWithdrawCheckBox.setBounds(permissionDepositCheckBox.getLeft(), permissionDepositCheckBox.getBottom() + spacing, permissionDepositCheckBox.getWidth(), elementHeight);
            permissionManageCheckBox.setBounds(permissionWithdrawCheckBox.getLeft(), permissionWithdrawCheckBox.getBottom() + spacing, permissionWithdrawCheckBox.getWidth(), elementHeight);

            saveButton.setBounds(xStart, permissionManageCheckBox.getBottom() + spacing, permissionDepositCheckBox.getWidth()/2 - spacing, elementHeight);
            cancelButton.setBounds(saveButton.getRight() + spacing*2, saveButton.getTop(), permissionDepositCheckBox.getWidth()/2 - spacing, elementHeight);
        }

        /** X, Esc and the close key ask before they drop a change; Cancel is the explicit "drop it". */
        @Override
        public void onClose() {
            if (checkedPermissions() != (userData.permissions & BankPermission.getAllPermissions()))
                switchScreen(QuestionScreen.unsavedChanges(this, this::leave, this::onSaveButtonClicked));
            else
                leave();
        }

        private void leave() {
            super.onClose();
            if (parentScreen != null) {
                net.kroia.modutilities.gui.client.ClientCompat.setScreen(parentScreen);
            }
        }

        private int checkedPermissions()
        {
            int permission = 0;
            if(permissionDepositCheckBox.isChecked())
                permission = BankPermission.addPermission(permission, BankPermission.DEPOSIT);
            if(permissionWithdrawCheckBox.isChecked())
                permission = BankPermission.addPermission(permission, BankPermission.WITHDRAW);
            if(permissionManageCheckBox.isChecked())
                permission = BankPermission.addPermission(permission, BankPermission.MANAGE);
            return permission;
        }

        private void onSaveButtonClicked()
        {
            onPermissionSet.accept(checkedPermissions());
            leave();
        }
    }

    private final Label nameLabel;
    private final Button permissionEditButton;
    private final Button removeButton;

    private final BankUserData userData;
    private final boolean canManage;
    private final GuiScreen parentScreen;
    private final Consumer<BankUserWidget> onRemoveUser;
    /** Optional hook fired after the permission edit screen saved a new permission mask. */
    private Runnable onPermissionChanged = null;


    public BankUserWidget(BankUserData userData, Consumer<BankUserWidget> onRemoveUser, boolean canManage, GuiScreen parentScreen)
    {
        super();
        setHeight(20);
        this.userData = userData;
        this.canManage = canManage;
        this.parentScreen = parentScreen;
        this.onRemoveUser = onRemoveUser;

        nameLabel = new Label();
        nameLabel.setAlignment(Alignment.CENTER);
        nameLabel.setText(userData.userName);
        nameLabel.setEllipsisEnabled(true);
        addChild(nameLabel);

        if(canManage)
        {
            permissionEditButton = new Button(TEXT.PERMISSION_EDIT_BUTTON.getString(), this::onPermissionEditButtonClicked);
            permissionEditButton.setEllipsisEnabled(true);
            permissionEditButton.setHoverTooltipSupplier(TEXT.PERMISSION_EDIT_BUTTON::getString);
            removeButton = new Button(TEXT.REMOVE_BUTTON.getString(), this::onRemoveButtonClicked);
            removeButton.setId("user_remove_" + userData.userUUID);

            addChild(permissionEditButton);
            addChild(removeButton);
            // The X sits at the right edge of a narrow row, so its "why is this locked"
            // tooltip always opens to the LEFT of the cursor instead of running off the row.
            // TOP_RIGHT = the tooltip's top-right corner is pinned to the cursor, so its
            // body extends leftwards (same convention as applyTooltipAutoFlip).
            BankSystemGuiScreen.pinTooltipAlignment(removeButton, Alignment.TOP_RIGHT);
        }
        else
        {
            permissionEditButton = null;
            removeButton = null;
        }

        // Initialize UI elements here if needed
    }

    public BankUserData getUserData() {
        return userData;
    }

    /**
     * Registers a callback invoked once the permission edit screen has been saved.
     * Owners that persist immediately (e.g. the company Workers tab) use this instead of
     * a separate save button; owners with their own save button simply leave it unset.
     */
    public void setOnPermissionChanged(Runnable callback) {
        this.onPermissionChanged = callback;
    }

    /**
     * Enables or disables the remove-X button of this user row.
     * <p>
     * When disabled, the button still renders dimmed (via {@code setClickable(false)}) but ignores input
     * and a hover tooltip explains why it is locked. No-ops when this row has no
     * remove button (i.e. the viewer cannot manage the account).
     */
    public void setRemoveButtonEnabled(boolean enabled)
    {
        if(removeButton == null)
            return;
        removeButton.setClickable(enabled);
        if(enabled)
            removeButton.setHoverTooltipSupplier(() -> "");
        else
        {
            final String reason = TEXT.CANNOT_REMOVE_LAST_MANAGER.getString();
            removeButton.setHoverTooltipSupplier(() -> reason);
        }
    }

    @Override
    protected void render() {

    }

    @Override
    protected void layoutChanged() {
        int width = getWidth();
        int height = getHeight();

        if(canManage)
        {
            int editButtonWidth = getTextWidth(TEXT.PERMISSION_EDIT_BUTTON.getString()) + spacing * 2;
            int removeButtonWidth = getTextWidth(TEXT.REMOVE_BUTTON.getString()) + spacing * 2;

            // narrow row: the button is shortened, not the name (which gets at most half)
            int nameWidth = Math.min(getTextWidth(userData.userName) + 4, width / 2);
            editButtonWidth = Math.min(editButtonWidth, width - removeButtonWidth - nameWidth);

            nameLabel.setBounds(0, 0, width - editButtonWidth - removeButtonWidth, height);
            permissionEditButton.setBounds(nameLabel.getRight(), 0, editButtonWidth, height);
            removeButton.setBounds(permissionEditButton.getRight(), 0, removeButtonWidth, height);
        }
        else
        {
            nameLabel.setBounds(0, 0, width, height);
        }
    }
    private void onPermissionEditButtonClicked() {
        if (canManage) {
            PermissionEditScreen permissionEditScreen = new PermissionEditScreen(userData, (permission)->
            {
                userData.permissions = permission;
                if (onPermissionChanged != null)
                    onPermissionChanged.run();
            }, parentScreen);
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(permissionEditScreen);
        }
    }
    private void onRemoveButtonClicked() {
        // Defense-in-depth: setClickable(false) already suppresses the click, but guard anyway so a
        // disabled (last-manager) row can never trigger a removal.
        if (removeButton != null && !removeButton.isClickable())
            return;
        if (canManage) {
            onRemoveUser.accept(this);
        }
    }
}
