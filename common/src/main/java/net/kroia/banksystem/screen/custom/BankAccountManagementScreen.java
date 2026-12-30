package net.kroia.banksystem.screen.custom;

import com.mojang.datafixers.util.Pair;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModSettings;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.banking.clientdata.BankData;
import net.kroia.banksystem.banking.clientdata.BankUserData;
import net.kroia.banksystem.banking.clientdata.UserData;
import net.kroia.banksystem.banking.payment.PaymentResult;
import net.kroia.banksystem.networking.BankSystemNetworking;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.banksystem.networking.general.UpdateBankAccountRequest;
import net.kroia.banksystem.banking.card.CardSpec;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.banksystem.screen.uiElements.BankAccountManagementItem;
import net.kroia.banksystem.screen.uiElements.BankUserWidget;
import net.kroia.banksystem.screen.uiElements.CardUsageBar;
import net.kroia.banksystem.screen.uiElements.PlayerPickerPopup;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.banksystem.util.BankSystemTextMessages;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.ScreenNotice;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.kroia.modutilities.gui.elements.*;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.elements.base.ListView;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.modutilities.gui.screens.InfoScreen;
import net.kroia.modutilities.gui.screens.ItemSelectionScreen;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.*;

public class BankAccountManagementScreen extends BankSystemGuiScreen {
    private static final String PREFIX = "gui."+ BankSystemMod.MOD_ID+".bank_account_management_screen.";
    private static final Component TITLE = Component.translatable(PREFIX+"title");


    private static final Component SAVE_CHANGES = Component.translatable(PREFIX+"save_changes");
    private static final Component DELETE_ACCOUNT = Component.translatable(PREFIX+"delete_account");

    private static final Component CREATE_NEW_BANK = Component.translatable(PREFIX+"create_new_bank");
    private static final Component ADD_USER = Component.translatable(PREFIX+"add_user");
    private static final Component MUST_KEEP_MANAGER = Component.translatable(PREFIX+"must_keep_manager");
    private static final String SHARE_PREFIX = PREFIX+"share_removal.";
    private static final Component BINDINGS_BUTTON = Component.translatable(PREFIX+"bindings_button");
    private static final Component PAYOUTS_BUTTON = Component.translatable(PREFIX+"payouts_button");
    private static final Component HISTORY_BUTTON = Component.translatable(PREFIX+"history_button");
    private static final Component INVESTMENTS_BUTTON = Component.translatable(PREFIX+"investments_button");
    private static final Component INVESTMENTS_TOOLTIP = Component.translatable(PREFIX+"investments_tooltip");
    private static final Component FREEZE_BUTTON = Component.translatable(PREFIX+"freeze_button");
    private static final Component UNFREEZE_BUTTON = Component.translatable(PREFIX+"unfreeze_button");
    private static final Component AUDIT_BUTTON = Component.translatable(PREFIX+"audit_button");
    private static final Component FROZEN_LABEL = Component.translatable(PREFIX+"frozen_label");
    private static final Component FROZEN_TOOLTIP = Component.translatable(PREFIX+"frozen_tooltip");
    private static final Component TRANSFERS_BUTTON = Component.translatable(PREFIX+"transfers_button");
    private static final Component AUTO_ACCEPT = Component.translatable(PREFIX+"auto_accept");
    private static final Component AUTO_ACCEPT_TOOLTIP = Component.translatable(PREFIX+"auto_accept_tooltip");
    /** Task #105: shown when the master refuses this server's writes (untrusted slave). */
    public static final Component UNTRUSTED_SERVER = Component.translatable(PREFIX+"untrusted_server");
    private static final int GRAY_TEXT_COLOR = 0xFF808080; // checkbox only: not-checkable is not dimmed by the library
    // BS-330 C4: card list
    private static final Component CARDS_LABEL = Component.translatable(PREFIX+"cards_label");
    private static final Component CARDS_TOOLTIP = Component.translatable(PREFIX+"cards_tooltip");
    private static final Component CARD_ON = Component.translatable(PREFIX+"card_on");
    private static final Component CARD_OFF = Component.translatable(PREFIX+"card_off");
    private static final Component CARD_ENABLE = Component.translatable(PREFIX+"card_enable");
    private static final Component CARD_DISABLE = Component.translatable(PREFIX+"card_disable");
    private static final Component CARD_EXPAND_TOOLTIP = Component.translatable(PREFIX+"card_expand_tooltip");
    private static final Component CARD_SETTINGS_BUTTON = Component.translatable(PREFIX+"card_settings");
    private static final Component CARD_RESET_USED = Component.translatable(PREFIX+"card_reset_used");
    private static final Component CARD_RESET_TOOLTIP = Component.translatable(PREFIX+"card_reset_tooltip");
    private static final Component CARD_DELETE_BUTTON = Component.translatable(PREFIX+"card_delete");
    private static final int CARD_ROW_HEIGHT = 40;
    private static final int CARD_ITEM_ROW_HEIGHT = 20;
    private static final int CARD_BUTTON_LINE = 18;
    private int cardButtonLines = 1; // lines the card buttons need at the current width

    private static class ItemViewButton extends Button{

        private final ItemView itemView;
        public ItemViewButton(ItemID item) {
            super("");

            itemView = new ItemView();
            if(item != null)
                itemView.setItemStack(item.getStack());
            else
                itemView.setItemStack(ItemStack.EMPTY);
            addChild(itemView);
            setSize(20, 20);
        }

        @Override
        protected void layoutChanged() {
            int width = getWidth();
            int height = getHeight();
            itemView.setBounds(0, 0, width, height);
        }
        public void setItem(ItemID item) {
            if(item != null)
                itemView.setItemStack(item.getStack());
            else
                itemView.setItemStack(ItemStack.EMPTY);
        }
        public void setItem(ItemStack itemStack) {
            itemView.setItemStack(itemStack);
        }
        public ItemID getItemID() {
            return ItemID.of(itemView.getItemStack());
        }
    }

    private int accountNumber;
    private UserData personalBankOwnerData;
    private String bankAccountName;
    //private String playerName;
    private final GuiScreen parent;


    private Label titleLabel;
    private Button selectAccountButton;
    private boolean accountIconChangedFlag = false;
    private @Nullable ItemID pickedIcon;
    private ItemViewButton accountIconButton;
    private Label accountNameLabel;
    private TextBox accountNameTextBox;
    private CloseButton closeButton;
    private Button saveChangesButton;
    private Button deleteBankAccountButton;
    private Button createNewBankButton;
    private Button addUserButton;
    /** BS-329: opens the Transfers screen of the shown account. */
    private Button transfersButton;
    /** BS-329: payments to this account arrive directly (checked) or wait in its queue. Needs MANAGE. */
    private CheckBox autoAcceptCheckBox;
    private boolean revertingAutoAccept = false;
    private Button bindingsButton;
    private Button payoutsButton;
    private Button historyButton;
    /** BS-317: null unless StockMarket has investments on and the player is a StockMarket admin. */
    private Button investmentsButton;
    /** BS-336: whose accounts the account picker lists; an admin viewing another player's personal account sees that player's accounts. */
    private UUID pickerPlayerUUID = null;
    /** Task #117: admin freeze toggle / frozen indicator. */
    private Button freezeButton;
    /** BS-229: admin-only shortcut to the audit log of the shown account. */
    private Button auditButton;
    private boolean frozen = false;
    private int pendingFrozen = -1; // -1 = unchanged, else 0/1 sent with Save
    private Integer companyIdForPayouts = null;
    private ListView userElementListView;
    private ListView bankElementListView;
    /** BS-330 C4: credit cards of the shown account; the section is hidden while the account has none. */
    private Label cardsLabel;
    private VerticalListView cardListView;
    private final List<PaymentRequest.CardView> cardViews = new ArrayList<>();
    private String cardSignature = null;
    private int cardsGen = 0;
    /** BS-350: the cards as the server last sent them (cardViews shows these with the pending changes applied). */
    private List<PaymentRequest.CardView> serverCards = List.of();
    /** BS-350: card edits (by card id) and deletes waiting for "Save changes". */
    private final Map<Integer, PaymentRequest.CardEdit> pendingCardEdits = new LinkedHashMap<>();
    private final Set<Integer> pendingCardDeletes = new LinkedHashSet<>();
    private final Set<Integer> pendingCardResets = new LinkedHashSet<>(); // BS-352: "Reset used" waits for Save changes
    /** BS-341: card ids whose row is expanded (kept over reloads). */
    private final Set<Integer> expandedCards = new HashSet<>();
    /** BS-344: last account data, for the member list of the card settings screen. */
    private BankAccountData accountData;

    private int lastTickCount = 0;
    private int cardTickCount = 0;
    private final Map<ItemID, BankAccountManagementItem> bankAccountManagementItems = new HashMap<>();
    private final Map<ItemID, BankAccountManagementItem> createBankData = new HashMap<>();
    private final Map<UUID, BankUserWidget> bankUserWidgets = new HashMap<>();
    private final List<BankUserWidget> toRemoveUserWidgets = new ArrayList<>();
    private final boolean isAdminMode;
    private boolean canManage = false;
    /** Task #105: false on an untrusted slave; the screen is then read-only. */
    private boolean serverTrusted = true;
    private Label untrustedNoteLabel;
    private static boolean screenIsOpen = false;
    private boolean dirty = false;          // name / user / permission edits (other edits are tracked in isDirty())
    /** Runs once a save chosen in the unsaved-changes popup was accepted (close or account switch). */
    private Runnable afterSave = null;


    public BankAccountManagementScreen(GuiScreen parent, int accountNumber, boolean isAdminMode) {
        super(TITLE);
        super.setGuiScale(0.8f);
        this.isAdminMode = isAdminMode;
        this.parent = parent;
        this.accountNumber = accountNumber;



        setupGui(this.accountNumber);
    }
    public BankAccountManagementScreen(int accountNumber, boolean isAdminMode)
    {
        this(null, accountNumber, isAdminMode);
    }

    private void setupGui(int accountNumber)
    {
        BACKEND_INSTANCES.CLIENT_BANK_MANAGER.getBankAccountDataAsync(accountNumber)
                .thenCombine(BACKEND_INSTANCES.CLIENT_BANK_MANAGER.isServerTrustedAsync(), (data, trusted) -> {
                    serverTrusted = Boolean.TRUE.equals(trusted);
                    return data;
                })
                .thenAccept(this::setupGui);
    }

    /** Task #105: may the player change this account from this server? */
    private boolean canEdit() {
        return canManage && serverTrusted;
    }

    /** Task #105: greys out buttons whose action the master would refuse; the tooltip says why. */
    private static void lockForUntrusted(Button... buttons) {
        for (Button b : buttons) {
            if (b == null) continue;
            b.setClickable(false);
            b.setHoverTooltipSupplier(UNTRUSTED_SERVER::getString);
        }
    }
    private void setupGui(@Nullable BankAccountData bankAccountData)
    {
        if(bankAccountData == null || !screenIsOpen)
        {
            return;
        }

        boolean isEditingPlayer = false;
        UUID thisPlayerUUID = getThisPlayerUUID();
        for(BankUserData userData : bankAccountData.users.values())
        {
            if(userData.userUUID.equals(thisPlayerUUID))
            {
                isEditingPlayer = BankPermission.hasPermission(userData.permissions, BankPermission.MANAGE);
                break;
            }
        }
        dirty = false; // (re)loaded from the server
        pendingCardEdits.clear();
        pendingCardDeletes.clear();
        pendingCardResets.clear();
        frozen = bankAccountData.frozen;
        pendingFrozen = -1;
        accountIconChangedFlag = false;
        personalBankOwnerData = bankAccountData.personalBankOwnerData;
        if (pickerPlayerUUID == null) // first account shown decides; kept across account switches
            pickerPlayerUUID = isAdminMode && personalBankOwnerData != null ? personalBankOwnerData.userUUID() : thisPlayerUUID;
        bankAccountName = bankAccountData.accountName;
        this.canManage = (personalBankOwnerData != null && personalBankOwnerData.userUUID().equals(thisPlayerUUID)) || isAdminMode || isEditingPlayer;

        bankAccountManagementItems.clear();
        createBankData.clear();
        bankUserWidgets.clear();
        removeAllElements();
        setupCommon(bankAccountData);
        if(this.isAdminMode)
            setupAdminWindow();
        else
            setupUserWindow();


        updateBankData(bankAccountData);
        updateAccountData(bankAccountData);
        updateLayout(getGui());
        loadCards();
    }
    private void setupCommon(BankAccountData data)
    {
        saveChangesButton = new Button(SAVE_CHANGES.getString(), this::onSaveChangesButtonClicked);
        saveChangesButton.setId("account_save");
        addUserButton = new Button(ADD_USER.getString(), this::onAddUserButtonClicked);
        // Reads the field, so it follows switchAccount (like the History button).
        transfersButton = new Button(TRANSFERS_BUTTON.getString(), () ->
                net.kroia.modutilities.gui.client.ClientCompat.setScreen(new TransfersScreen(this, accountNumber)));
        autoAcceptCheckBox = new CheckBox(AUTO_ACCEPT.getString());
        autoAcceptCheckBox.setChecked(data.autoAccept);
        autoAcceptCheckBox.setHoverTooltipSupplier(AUTO_ACCEPT_TOOLTIP::getString);
        if (canEdit())
            autoAcceptCheckBox.setOnStateChanged(this::onAutoAcceptToggled);
        else {
            autoAcceptCheckBox.setCheckable(false);
            autoAcceptCheckBox.setTextColor(GRAY_TEXT_COLOR);
            if (canManage && !serverTrusted)
                autoAcceptCheckBox.setHoverTooltipSupplier(UNTRUSTED_SERVER::getString);
        }

        accountIconButton = new ItemViewButton(data.accountIcon);
        addElement(accountIconButton);
        deleteBankAccountButton = null;
        if(canEdit()) {
            accountIconButton.setOnFallingEdge(this::onIconButtonClicked);
            accountNameTextBox = new TextBox();
            accountNameTextBox.setMaxChars(net.kroia.banksystem.banking.bankaccount.ServerBankAccount.MAX_ACCOUNT_NAME_LENGTH);
            accountNameTextBox.setText(data.accountName);
            accountNameTextBox.setOnTextChanged(text -> dirty = true);
            addElement(accountNameTextBox);

            deleteBankAccountButton = new Button(DELETE_ACCOUNT.getString(), this::onDeleteAccountButtonClicked);
            deleteBankAccountButton.setId("account_delete");
            GuiColors.setButtonColor(deleteBankAccountButton, GuiColors.DANGER);
            addElement(deleteBankAccountButton);
        }
        else {
            accountNameLabel = new Label();
            accountNameLabel.setText(data.accountName);
            addElement(accountNameLabel);

            if(canManage) {
                // Task #105: manager on an untrusted slave: show the controls greyed out with the reason.
                deleteBankAccountButton = new Button(DELETE_ACCOUNT.getString());
                addElement(deleteBankAccountButton);
                lockForUntrusted(deleteBankAccountButton, saveChangesButton, addUserButton, accountIconButton);
            } else {
                addUserButton.setEnabled(false);
                saveChangesButton.setEnabled(false);
            }
        }
        untrustedNoteLabel = null;
        if(!serverTrusted) {
            untrustedNoteLabel = new Label(UNTRUSTED_SERVER.getString());
            untrustedNoteLabel.setTextColor(0xFFFFAA00);
            untrustedNoteLabel.setHoverTooltipSupplier(UNTRUSTED_SERVER::getString);
            addElement(untrustedNoteLabel);
        }

        selectAccountButton = new Button(BankAccountSelectionScreen.TEXT.SELECT_ACCOUNT_BUTTON.getString());
        selectAccountButton.setOnFallingEdge(() -> {
            // BS-225: admins pick from every account on the server, players from their own.
            // BS-336: an admin viewing another player picks from that player's accounts.
            UUID pickerUUID = pickerPlayerUUID != null ? pickerPlayerUUID : getThisPlayerUUID();
            boolean otherPlayer = !pickerUUID.equals(getThisPlayerUUID());
            BankAccountSelectionScreen selectionScreen = new BankAccountSelectionScreen(this, pickerUUID, (accountNumber) -> {
                if(!screenIsOpen)
                    return;
                if(isDirty())
                {
                    // Popup opens deferred, after the selection screen returned here.
                    switchScreen(QuestionScreen.unsavedChanges(this,
                            () -> switchAccount(accountNumber),
                            () -> saveThen(() -> switchAccount(accountNumber))));
                    return;
                }
                switchAccount(accountNumber);
            }, BankPermission.getAllPermissions(), false, false, isAdminMode && !otherPlayer);
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(selectionScreen);
        });


        closeButton = new CloseButton(this::onClose);
        closeButton.setBackgroundColor(0xFFf55a42);
        closeButton.setHoverColor(0xFFe03d24);
        closeButton.setPressedColor(0xFFde2b10);
        closeButton.setOutlineColor(0xFFde2510);

        titleLabel = new Label();
        titleLabel.setId("account_title");
        addElement(titleLabel);

        userElementListView = new VerticalListView();
        LayoutGrid userLayout = new LayoutGrid();
        userLayout.columns = 1;
        userLayout.spacing = 0;
        userLayout.padding = 0;
        userLayout.stretchX = true;
        userLayout.stretchY = false;
        userLayout.alignment = GuiElement.Alignment.TOP;
        userElementListView.setLayout(userLayout);


        bankElementListView = new VerticalListView();
        LayoutGrid layout = new LayoutGrid();
        layout.columns = 1;
        layout.spacing = 0;
        layout.padding = 0;
        layout.stretchX = true;
        layout.stretchY = false;
        layout.alignment = GuiElement.Alignment.TOP;
        bankElementListView.setLayout(layout);



        cardsLabel = new Label(CARDS_LABEL.getString());
        cardsLabel.setHoverTooltipSupplier(CARDS_TOOLTIP::getString);
        cardListView = new VerticalListView();
        LayoutGrid cardLayout = new LayoutGrid();
        cardLayout.columns = 1;
        cardLayout.spacing = 2;
        cardLayout.padding = 0;
        cardLayout.stretchX = true;
        cardLayout.stretchY = false;
        cardLayout.alignment = GuiElement.Alignment.TOP;
        cardListView.setLayout(cardLayout);
        cardsLabel.setEnabled(false);
        cardListView.setEnabled(false);
        cardViews.clear();
        cardSignature = null;

        addElement(selectAccountButton);
        addElement(closeButton);
        addElement(userElementListView);
        addElement(bankElementListView);
        addElement(cardsLabel);
        addElement(cardListView);
        addElement(saveChangesButton);
        addElement(addUserButton);
        addElement(transfersButton);
        addElement(autoAcceptCheckBox);

        // Task #33 Stage 3: entry point to the currency-binding UI. Available to any viewer —
        // the bindings screen itself carries a MANAGE-permission check + read-only degradation
        // (bind/unbind buttons are grayed out with a tooltip for non-manage viewers).
        bindingsButton = new Button(BINDINGS_BUTTON.getString(), this::onBindingsButtonClicked);
        addElement(bindingsButton);

        // Task #101: balance history of the shown account (reads the field, so it follows switchAccount).
        // The server gate (BalanceHistoryRequest, Task #100) allows members and BankSystem admins.
        historyButton = new Button(HISTORY_BUTTON.getString(), () ->
                net.kroia.modutilities.gui.client.ClientCompat.setScreen(new BalanceHistoryScreen(this, accountNumber)));
        addElement(historyButton);

        // BS-317: StockMarket admins open the investment account of the shown account (reads the field, so it follows switchAccount).
        investmentsButton = null;
        addInvestmentsButtonIfAllowed();

        // Task #117: admins toggle the freeze (applied on Save); others see an indicator while frozen.
        freezeButton = null;
        if (isAdminMode) {
            freezeButton = new Button(freezeButtonText(), () -> {
                pendingFrozen = (pendingFrozen == -1 ? frozen : pendingFrozen == 1) ? 0 : 1;
                if ((pendingFrozen == 1) == frozen) pendingFrozen = -1;
                freezeButton.setLabel(freezeButtonText());
            });
            freezeButton.setHoverTooltipSupplier(FROZEN_TOOLTIP::getString);
            if (!serverTrusted)
                lockForUntrusted(freezeButton);
        } else if (frozen) {
            freezeButton = new Button(FROZEN_LABEL.getString());
            freezeButton.setClickable(false);
            freezeButton.setHoverTooltipSupplier(FROZEN_TOOLTIP::getString);
        }
        if (freezeButton != null)
            addElement(freezeButton);

        // Task #45a / Spec A.3 (v2.1.0) — Payouts entry on its own second row (the
        // "Share Visuals" button was removed; those settings live in the Company
        // screen's Shares tab). Visibility gated on company presence via async lookup.
        // BS-244: companyIdForPayouts survives a reload of the same account (switchAccount clears it),
        // so the first layout after Save already has the Payouts row and nothing jumps.
        payoutsButton = new Button(PAYOUTS_BUTTON.getString(), this::onPayoutsButtonClicked);
        addElement(payoutsButton);
        applyCompanyState();

        Button payouts = payoutsButton;
        int lookupAccount = accountNumber;
        net.kroia.banksystem.banking.company.AsyncCompanyManager
                .getCompanyInfoByAccountAsync(lookupAccount)
                .thenAccept(info -> runLater(() -> {
                    // BS-244: client thread; skip if closed, rebuilt by a newer setupGui or switched away.
                    if (!screenIsOpen || payouts != payoutsButton || lookupAccount != accountNumber || info == null) return;
                    companyIdForPayouts = info.present() ? info.companyId() : null;
                    applyCompanyState();
                    updateLayout(getGui());
                }));
    }

    private void applyCompanyState() {
        payoutsButton.setEnabled(companyIdForPayouts != null && (canManage || isAdminMode));
        updateDeleteButton();
    }

    /** A personal or company account cannot be deleted: the button stays, greyed out, and says why. */
    private void updateDeleteButton() {
        if (deleteBankAccountButton == null || !canEdit()) return; // untrusted server: locked with its own reason
        String reason = personalBankOwnerData != null ? "delete_personal" : companyIdForPayouts != null ? "delete_company" : null;
        deleteBankAccountButton.setInteractive(reason == null);
        deleteBankAccountButton.setHoverTooltipSupplier(reason == null ? () -> ""
                : Component.translatable(PREFIX + reason)::getString);
    }
    private void setupAdminWindow()
    {
        createNewBankButton = new Button(CREATE_NEW_BANK.getString());
        createNewBankButton.setOnFallingEdge(() -> {
            BACKEND_INSTANCES.CLIENT_BANK_MANAGER.getBankManagerDataAsync().thenAccept((minimalBankManagerData) -> {
                if(!screenIsOpen)
                    return;
                List<ItemStack> allowedItemStacks;
                if(minimalBankManagerData == null)
                {
                    allowedItemStacks = new ArrayList<>();
                }
                else {
                    allowedItemStacks = minimalBankManagerData.getAllowedItemStacks();
                }
                ItemSelectionScreen itemSelectionScreen = new ItemSelectionScreen(
                        this,
                        allowedItemStacks,
                        this::onCreateNewBank);
                itemSelectionScreen.sortItems();
                net.kroia.modutilities.gui.client.ClientCompat.setScreen(itemSelectionScreen);
            });
        });

        addElement(createNewBankButton);
        if(!serverTrusted)
            lockForUntrusted(createNewBankButton);

        // Reads the field, so it follows switchAccount (like the History button).
        auditButton = new Button(AUDIT_BUTTON.getString(), () ->
                net.kroia.modutilities.gui.client.ClientCompat.setScreen(new AuditScreen(this, accountNumber)));
        addElement(auditButton);


    }
    private void setupUserWindow()
    {

    }

    public static void openScreen(int accountNumber, GuiScreen parent, boolean isAdminMode)
    {
        screenIsOpen = true;
        BankAccountManagementScreen screen = new BankAccountManagementScreen(parent, accountNumber, isAdminMode);
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
    }
    public static void openScreen(int accountNumber, boolean isAdminMode)
    {
        screenIsOpen = true;
        BankAccountManagementScreen screen = new BankAccountManagementScreen(accountNumber, isAdminMode);
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
    }

    @Override
    protected void updateLayout(Gui gui) {
        int spacing = 5;
        int padding = 5;
        int width = getWidth()-2*padding;
        int height = getHeight()-2*padding;

        if(getElements().isEmpty() || closeButton == null)
            return; // Not initialized yet

        if(untrustedNoteLabel != null) {
            // Task #105: note row at the bottom, the lists end above it.
            height -= Label.DEFAULT_HEIGHT + spacing;
            untrustedNoteLabel.setBounds(padding, padding + height + spacing, width, Label.DEFAULT_HEIGHT);
        }

        closeButton.setBounds(getWidth() - 20-padding, padding,20,20);
        int textWidth = closeButton.getTextWidth(SAVE_CHANGES.getString())+10;
        saveChangesButton.setBounds(closeButton.getLeft()-spacing-textWidth, padding, textWidth, closeButton.getHeight());


        titleLabel.setBounds(padding, padding, saveChangesButton.getLeft()-spacing-padding, closeButton.getHeight());
        // Left column narrower than right (2:3).
        int leftWidth = (width - spacing) * 2 / 5;
        int rightWidth = width - spacing - leftWidth;
        // BS-229 header row: the account selector (never narrower than its label), then as many action
        // buttons as fit. The rest wraps into the right column's next row next to Payouts.
        int headerY = closeButton.getBottom()+spacing;
        List<GuiElement> actionButtons = new ArrayList<>();
        for (GuiElement b : new GuiElement[]{isAdminMode ? createNewBankButton : null, bindingsButton, historyButton, investmentsButton, freezeButton, autoAcceptCheckBox, auditButton})
            if (b != null) actionButtons.add(b);
        int headerEnd = padding + width;
        int selectMinWidth = closeButton.getTextWidth(BankAccountSelectionScreen.TEXT.SELECT_ACCOUNT_BUTTON.getString()) + 10;
        int headerButtonsWidth = 0;
        int headerCount = 0;
        while (headerCount < actionButtons.size()
                && padding + selectMinWidth + headerButtonsWidth + spacing + headerButtonWidth(actionButtons.get(headerCount)) <= headerEnd) {
            headerButtonsWidth += spacing + headerButtonWidth(actionButtons.get(headerCount));
            headerCount++;
        }
        int selectWidth = Math.max(selectMinWidth, Math.min(leftWidth, headerEnd - padding - headerButtonsWidth));
        selectAccountButton.setBounds(padding, headerY, selectWidth, 20);
        int headerX = selectAccountButton.getRight();
        for (GuiElement b : actionButtons.subList(0, headerCount)) {
            b.setBounds(headerX + spacing, headerY, headerButtonWidth(b), closeButton.getHeight());
            headerX = b.getRight();
        }
        int accountNameY = selectAccountButton.getBottom()+spacing;
        accountIconButton.setBounds(padding, accountNameY, 20, 20);
        if(canEdit() && accountNameTextBox != null) {
            accountNameTextBox.setBounds(accountIconButton.getRight()+spacing, accountNameY, leftWidth-(accountIconButton.getRight()), 20);
        }else if(accountNameLabel != null) {
            accountNameLabel.setBounds(accountIconButton.getRight()+spacing, accountNameY, leftWidth-(accountIconButton.getRight()), 20);
        }

        transfersButton.setBounds(padding, accountIconButton.getBottom()+spacing, leftWidth, closeButton.getHeight());
        addUserButton.setBounds(padding, transfersButton.getBottom()+spacing, leftWidth, closeButton.getHeight());
        int userListBottom = padding + height;
        if(deleteBankAccountButton != null) {
            deleteBankAccountButton.setBounds(padding, userListBottom - 20, leftWidth, 20);
            userListBottom = deleteBankAccountButton.getTop() - spacing;
        }
        userElementListView.setBounds(padding, addUserButton.getBottom()+spacing, leftWidth, Math.max(0, userListBottom-(addUserButton.getBottom()+spacing)));

        // Second row(s) above the bank list: Payouts (Spec A.3, company accounts only) and the header
        // buttons that did not fit; wraps when the right column is full. Each row pushes the list down 20 + 4.
        List<GuiElement> secondRow = new ArrayList<>();
        if (payoutsButton != null) {
            if (companyIdForPayouts != null) secondRow.add(payoutsButton);
            else payoutsButton.setBounds(userElementListView.getRight() + spacing, selectAccountButton.getBottom() + spacing, 0, 0);
        }
        secondRow.addAll(actionButtons.subList(headerCount, actionButtons.size()));
        int rowLeft = userElementListView.getRight() + spacing;
        int bankListTop = selectAccountButton.getBottom() + spacing;
        int rowX = rowLeft;
        for (GuiElement b : secondRow) {
            int w = headerButtonWidth(b);
            if (rowX > rowLeft && rowX + w > rowLeft + rightWidth) {
                bankListTop += 24;
                rowX = rowLeft;
            }
            b.setBounds(rowX, bankListTop, w, 20);
            rowX += w + spacing;
        }
        if (!secondRow.isEmpty()) bankListTop += 24;
        int listHeight = height-bankListTop+padding;
        boolean hasCards = !cardViews.isEmpty();
        cardsLabel.setEnabled(hasCards);
        cardListView.setEnabled(hasCards);
        if (hasCards) {
            // Card section under the bank list: its rows, at most 40 % of the column but always one full row.
            cardButtonLines = cardButtonLines(rightWidth - 6 - 2 * CardRow.PAD); // 6: the list's scrollbar and outline
            for (GuiElement e : cardListView.getChilds())
                if (e instanceof CardRow row) row.setHeight(cardRowHeight(row.card));
            int cardsAreaMax = Math.max(Label.DEFAULT_HEIGHT + CARD_ROW_HEIGHT + 2
                    + (cardButtonLines - 1) * CARD_BUTTON_LINE, listHeight * 2 / 5);
            int cardsContentH = 0;
            for (PaymentRequest.CardView c : cardViews) cardsContentH += cardRowHeight(c) + 2;
            int cardsListH = Math.min(cardsContentH, cardsAreaMax - Label.DEFAULT_HEIGHT);
            int sectionH = Label.DEFAULT_HEIGHT + cardsListH + spacing;
            bankElementListView.setBounds(rowLeft, bankListTop, rightWidth, Math.max(0, listHeight - sectionH));
            int sectionTop = bankElementListView.getBottom() + spacing;
            cardsLabel.setBounds(rowLeft, sectionTop, rightWidth, Label.DEFAULT_HEIGHT);
            cardListView.setBounds(rowLeft, sectionTop + Label.DEFAULT_HEIGHT, rightWidth, cardsListH);
        } else {
            bankElementListView.setBounds(rowLeft, bankListTop, rightWidth, listHeight);
        }
    }

    // ---- BS-330 C4: credit cards -------------------------------------------------------------------------------

    /** BS-361: MANAGE (or the own personal account); an admin without it only in admin mode and creative. */
    private boolean canManageCards() {
        UUID me = getThisPlayerUUID();
        return (personalBankOwnerData != null && personalBankOwnerData.userUUID().equals(me))
                || (accountData != null && accountData.hasPermission(me, BankPermission.MANAGE))
                || (isAdminMode && minecraft != null && minecraft.player != null && minecraft.player.isCreative());
    }

    /** Reloads the card list of the shown account; rebuilds the rows only when something changed. */
    private void loadCards() {
        int nr = accountNumber;
        int gen = ++cardsGen;
        BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(PaymentRequest.Input.of(PaymentRequest.Op.CARD_LIST, nr))
                .thenAccept(out -> runLater(() -> {
                    if (!screenIsOpen || gen != cardsGen || nr != accountNumber || cardListView == null) return;
                    List<PaymentRequest.CardView> cards = out.result() == PaymentResult.OK ? out.cards() : List.of();
                    StringBuilder sig = new StringBuilder();
                    for (PaymentRequest.CardView c : cards)
                        sig.append(new PaymentRequest.CardView(c.accountNr(), c.accountName(), c.cardId(), c.name(), c.tint(),
                                c.enabled(), c.users(), c.limits(), c.periodMs(), c.nextResetMs(), 0L, c.onlyListed())).append(';');
                    if (sig.toString().equals(cardSignature)) return;
                    cardSignature = sig.toString();
                    serverCards = cards;
                    rebuildCardRows();
                }));
    }

    /** BS-350: rebuilds the rows from the server's cards with the pending edits applied and the pending deletes hidden. */
    private void rebuildCardRows() {
        cardViews.clear();
        cardListView.removeChilds();
        for (PaymentRequest.CardView c : serverCards) {
            if (pendingCardDeletes.contains(c.cardId())) continue;
            PaymentRequest.CardView shown = withPendingReset(withPendingEdit(c));
            cardViews.add(shown);
            cardListView.addChild(new CardRow(shown));
        }
        updateLayout(getGui());
    }

    /** BS-352: a pending "Reset used" shows every limit as unused. */
    private PaymentRequest.CardView withPendingReset(PaymentRequest.CardView c) {
        if (!pendingCardResets.contains(c.cardId())) return c;
        List<PaymentRequest.CardLimitView> limits = new ArrayList<>();
        for (PaymentRequest.CardLimitView l : c.limits())
            limits.add(new PaymentRequest.CardLimitView(l.item(), l.limit(), 0L, l.balance()));
        return new PaymentRequest.CardView(c.accountNr(), c.accountName(), c.cardId(), c.name(), c.tint(), c.enabled(), c.users(),
                limits, c.periodMs(), c.nextResetMs(), c.serverNowMs(), c.onlyListed());
    }

    private PaymentRequest.CardView withPendingEdit(PaymentRequest.CardView c) {
        PaymentRequest.CardEdit e = pendingCardEdits.get(c.cardId());
        if (e == null) return c;
        Map<UUID, String> names = currentMembers();
        List<PaymentRequest.CardUser> users = new ArrayList<>();
        for (UUID u : e.users()) users.add(new PaymentRequest.CardUser(u, names.getOrDefault(u, "")));
        List<PaymentRequest.CardLimitView> limits = new ArrayList<>();
        for (CardSpec.ItemLimit l : e.limits()) {
            PaymentRequest.CardLimitView old = null;
            for (PaymentRequest.CardLimitView o : c.limits()) if (o.item().equals(l.itemID())) old = o;
            limits.add(new PaymentRequest.CardLimitView(l.itemID(), l.limit(), old == null ? 0L : old.used(), old == null ? 0L : old.balance()));
        }
        return new PaymentRequest.CardView(c.accountNr(), c.accountName(), c.cardId(), e.name(), e.tint(), e.enabled(), users,
                limits, e.periodMs(), c.nextResetMs(), c.serverNowMs(), e.onlyListed());
    }

    /** BS-350: the members as the screen shows them now: unsaved additions in, unsaved removals out. */
    private Map<UUID, String> currentMembers() {
        Map<UUID, String> members = new LinkedHashMap<>();
        if (personalBankOwnerData != null) members.put(personalBankOwnerData.userUUID(), personalBankOwnerData.userName());
        for (BankUserWidget w : bankUserWidgets.values())
            if (!toRemoveUserWidgets.contains(w)) members.putIfAbsent(w.getUserData().userUUID, w.getUserData().userName);
        return members;
    }

    private void setPendingCardEdit(PaymentRequest.CardView c, PaymentRequest.CardEdit edit) {
        pendingCardEdits.put(c.cardId(), edit);
        rebuildCardRows();
    }

    /** Sends the saved card changes one after the other (the master must see them in order); reloads the rows at the end. */
    private void sendCardOps(java.util.Deque<PaymentRequest.Input> ops, int nr) {
        PaymentRequest.Input in = ops.poll();
        if (in == null) {
            if (screenIsOpen && nr == accountNumber) loadCards();
            return;
        }
        BankSystemNetworking.CARD_MANAGE_REQUEST.sendRequestToServer(in).thenAccept(out -> runLater(() -> {
            if (screenIsOpen && out.result() != PaymentResult.OK && nr == accountNumber)
                net.kroia.modutilities.gui.client.ClientCompat.setScreen(new InfoScreen(this, CARDS_LABEL.getString(),
                        BankSystemTextMessages.getPaymentResultMessage(out.result(), "", "", "")));
            sendCardOps(ops, nr);
        }));
    }

    private void onCardToggle(PaymentRequest.CardView c) {
        List<UUID> users = new ArrayList<>();
        for (PaymentRequest.CardUser u : c.users()) users.add(u.uuid());
        List<CardSpec.ItemLimit> limits = new ArrayList<>();
        for (PaymentRequest.CardLimitView l : c.limits()) limits.add(new CardSpec.ItemLimit(l.item(), l.limit(), l.used()));
        setPendingCardEdit(c, new PaymentRequest.CardEdit(c.name(), c.tint(), !c.enabled(), users, limits, c.periodMs(), c.onlyListed()));
    }

    /** BS-344: opens the settings of one card; Save there makes a pending edit (BS-350), Done drops it. */
    private void onCardSettings(PaymentRequest.CardView c) {
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(new CardSettingsScreen(this, c, currentMembers(),
                edit -> setPendingCardEdit(c, edit)));
    }

    private void onCardReset(PaymentRequest.CardView c) {
        pendingCardResets.add(c.cardId());
        rebuildCardRows();
    }

    private void onCardDelete(PaymentRequest.CardView c) {
        String label = c.name().isEmpty() ? "#" + c.cardId() : c.name() + " (#" + c.cardId() + ")";
        switchScreen(new QuestionScreen(this,
                Component.translatable(PREFIX+"card_delete_title", label).getString(),
                Component.translatable(PREFIX+"card_delete_message", label).getString(),
                CARD_DELETE_BUTTON.getString(),
                () -> { pendingCardDeletes.add(c.cardId()); rebuildCardRows(); }).danger());
    }

    /** Lines the four buttons of a card row take in {@code width}, placed from the right as CardRow does. */
    private int cardButtonLines(int width) {
        if (!canManageCards()) return 1;
        int toggle = Math.max(closeButton.getTextWidth(CARD_ENABLE.getString()), closeButton.getTextWidth(CARD_DISABLE.getString()));
        int lines = 1, x = width;
        for (int text : new int[]{closeButton.getTextWidth(CARD_DELETE_BUTTON.getString()),
                closeButton.getTextWidth(CARD_RESET_USED.getString()), toggle,
                closeButton.getTextWidth(CARD_SETTINGS_BUTTON.getString())}) {
            if (x < width && x - text - 10 < 0) {
                x = width;
                lines++;
            }
            x -= text + 12;
        }
        return lines;
    }

    private int cardRowHeight(PaymentRequest.CardView c) {
        return CARD_ROW_HEIGHT + (cardButtonLines - 1) * CARD_BUTTON_LINE + (expandedCards.contains(c.cardId()) ? c.limits().size() * CARD_ITEM_ROW_HEIGHT + 2 : 0);
    }

    /**
     * One card in a frame: expand button, color swatch, name, on/off, the manage buttons (MANAGE only) and below
     * them a usage bar. A card has one limit per item and amounts of different items cannot be added, so the bar
     * shows the item closest to its limit (the one that decides when a payment is refused); expanded, the row lists
     * every item with its own bar and its used / limit label.
     */
    private class CardRow extends Frame {
        private static final int PAD = 3;
        private final PaymentRequest.CardView card;
        private final Button expandButton;
        private final Frame swatch = new Frame();
        private final Label nameLabel;
        private final Label stateLabel;
        private final CardUsageBar bar = new CardUsageBar();
        private final Button toggleButton, resetButton, deleteButton, settingsButton;
        private final List<ItemView> itemIcons = new ArrayList<>();
        private final List<CardUsageBar> itemBars = new ArrayList<>();
        private final List<Label> itemLimits = new ArrayList<>();

        CardRow(PaymentRequest.CardView c) {
            card = c;
            setId("card_row_" + c.cardId());
            setBackgroundColor(0xFF262626);
            setEnableBackground(true);
            setOutlineColor(0xFF666666);
            setEnableOutline(true);
            expandButton = new Button(expandedCards.contains(c.cardId()) ? "-" : "+", this::toggleExpanded);
            expandButton.setId("card_expand_" + c.cardId());
            expandButton.setHoverTooltipSupplier(CARD_EXPAND_TOOLTIP::getString);
            swatch.setBackgroundColor(0xFF000000 | (c.tint() & 0xFFFFFF));
            swatch.setEnableBackground(true);
            swatch.setOutlineColor(0xFFDDDDDD);
            swatch.setEnableOutline(true);
            nameLabel = new Label(c.name().isEmpty() ? "#" + c.cardId() : c.name() + " (#" + c.cardId() + ")");
            nameLabel.setId("card_name_" + c.cardId());
            stateLabel = new Label((c.enabled() ? CARD_ON : CARD_OFF).getString());
            stateLabel.setId("card_state_" + c.cardId());
            stateLabel.setTextColor(c.enabled() ? 0xFF55FF55 : 0xFFFF6655);
            bar.setId("card_bar_" + c.cardId());
            bar.setRatio(CardUsageBar.maxRatio(c.limits()));
            bar.setHoverTooltipSupplier(() -> {
                if (c.limits().isEmpty()) return "";
                StringBuilder sb = new StringBuilder();
                for (PaymentRequest.CardLimitView l : c.limits())
                    sb.append(sb.length() == 0 ? "" : "; ").append(net.kroia.banksystem.util.ItemDisplayName.of(l.item())).append(": ")
                            .append(BankAccountManagementItem.formatAmount(l.item(), l.used())).append(" / ")
                            .append(BankAccountManagementItem.formatAmount(l.item(), l.limit()));
                return sb.toString();
            });
            addChild(expandButton);
            addChild(swatch);
            addChild(nameLabel);
            addChild(stateLabel);
            addChild(bar);
            for (int i = 0; i < c.limits().size(); i++) {
                PaymentRequest.CardLimitView l = c.limits().get(i);
                ItemView icon = new ItemView();
                icon.setItemStack(l.item().getStack());
                CardUsageBar itemBar = new CardUsageBar();
                itemBar.setRatio(CardUsageBar.ratioOf(l));
                String name = net.kroia.banksystem.util.ItemDisplayName.of(l.item());
                itemBar.setHoverTooltipSupplier(() -> name + ": " + Math.round(itemBar.getRatio() * 100) + " %");
                Label limit = new Label(BankAccountManagementItem.formatAmount(l.item(), l.used()) + " / "
                        + BankAccountManagementItem.formatAmount(l.item(), l.limit()));
                limit.setAlignment(Label.Alignment.RIGHT);
                limit.setId("card_item_limit_" + c.cardId() + "_" + i);
                itemBar.setId("card_item_bar_" + c.cardId() + "_" + i);
                itemIcons.add(icon);
                itemBars.add(itemBar);
                itemLimits.add(limit);
                addChild(icon);
                addChild(itemBar);
                addChild(limit);
            }
            if (canManageCards()) {
                settingsButton = new Button(CARD_SETTINGS_BUTTON.getString(), () -> onCardSettings(c));
                settingsButton.setId("card_settings_" + c.cardId());
                toggleButton = new Button((c.enabled() ? CARD_DISABLE : CARD_ENABLE).getString(), () -> onCardToggle(c));
                resetButton = new Button(CARD_RESET_USED.getString(), () -> onCardReset(c));
                resetButton.setHoverTooltipSupplier(CARD_RESET_TOOLTIP::getString);
                deleteButton = new Button(CARD_DELETE_BUTTON.getString(), () -> onCardDelete(c));
                toggleButton.setId("card_toggle_" + c.cardId());
                resetButton.setId("card_reset_" + c.cardId());
                deleteButton.setId("card_delete_" + c.cardId());
                addChild(settingsButton);
                addChild(toggleButton);
                addChild(resetButton);
                addChild(deleteButton);
                if (!canEdit()) lockForUntrusted(settingsButton, toggleButton, resetButton, deleteButton);
            } else {
                toggleButton = resetButton = deleteButton = settingsButton = null;
            }
            showItems(expandedCards.contains(c.cardId()));
            setHeight(cardRowHeight(c));
        }

        private void showItems(boolean on) {
            for (int i = 0; i < itemIcons.size(); i++) {
                itemIcons.get(i).setEnabled(on);
                itemBars.get(i).setEnabled(on);
                itemLimits.get(i).setEnabled(on);
            }
        }

        private void toggleExpanded() {
            boolean on = expandedCards.add(card.cardId());
            if (!on) expandedCards.remove(card.cardId());
            expandButton.setLabel(on ? "-" : "+");
            showItems(on);
            setHeight(cardRowHeight(card));
            cardListView.layoutChangedInternal(); // the list does not notice a child's new height itself
            updateLayout(getGui());
        }

        @Override
        protected void layoutChanged() {
            if (bar == null) return; // super constructor
            int w = getWidth() - 2 * PAD;
            // line 1: expand button, swatch, name (all the remaining width), on/off. line 2: usage bar, then the manage buttons.
            int stateW = Math.max(getTextWidth(CARD_ON.getString()), getTextWidth(CARD_OFF.getString())) + 6;
            expandButton.setBounds(PAD, PAD, 14, 16);
            swatch.setBounds(PAD + 17, PAD + 2, 12, 12);
            stateLabel.setBounds(PAD + w - stateW, PAD, stateW, 16);
            nameLabel.setBounds(PAD + 32, PAD, Math.max(0, w - stateW - 32), 16);
            int x = PAD + w, line = 0, barRight = x;
            if (deleteButton != null) {
                for (Button b : new Button[]{deleteButton, resetButton, toggleButton, settingsButton}) {
                    int bw = getTextWidth(b.getText()) + 10;
                    if (x < PAD + w && x - bw < PAD) { // the next line
                        x = PAD + w;
                        line++;
                    }
                    x -= bw;
                    b.setBounds(x, PAD + 17 + line * CARD_BUTTON_LINE, bw, 16);
                    x -= 2;
                    if (line == 0) barRight = x;
                }
            }
            bar.setBounds(PAD, PAD + 21, Math.max(0, barRight - PAD - 2), 7);
            int y = CARD_ROW_HEIGHT + line * CARD_BUTTON_LINE;
            for (int i = 0; i < itemIcons.size(); i++) {
                int limitW = getTextWidth(itemLimits.get(i).getText()) + 6;
                itemIcons.get(i).setBounds(PAD + 2, y + 2, 16, 16);
                itemLimits.get(i).setBounds(PAD + w - limitW, y + 4, limitW, 12);
                itemBars.get(i).setBounds(PAD + 22, y + 6, Math.max(0, w - 22 - limitW - 2), 8);
                y += CARD_ITEM_ROW_HEIGHT;
            }
        }
    }

    /** Width of a header / second-row button; the freeze button fits all of its labels so it does not jump. */
    private int headerButtonWidth(GuiElement b) {
        if (b == autoAcceptCheckBox)
            return closeButton.getTextWidth(AUTO_ACCEPT.getString()) + 30;
        if (b == freezeButton)
            return Math.max(closeButton.getTextWidth(FREEZE_BUTTON.getString()),
                    Math.max(closeButton.getTextWidth(UNFREEZE_BUTTON.getString()), closeButton.getTextWidth(FROZEN_LABEL.getString()))) + 20;
        return closeButton.getTextWidth(((Button) b).getText()) + 10;
    }

    /** BS-329: sent at once (not with Save); a refusal puts the box back and says why. */
    private void onAutoAcceptToggled(boolean value) {
        if (revertingAutoAccept) return;
        int nr = accountNumber;
        BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(new PaymentRequest.Input(PaymentRequest.Op.SET_AUTO_ACCEPT,
                nr, 0, 0, ItemID.INVALID_ID, 0, 0, 0, value, "", 0, 0)).thenAccept(out -> runLater(() -> {
            if (out.result() == PaymentResult.OK || !screenIsOpen || nr != accountNumber) return;
            revertingAutoAccept = true;
            autoAcceptCheckBox.setChecked(!value);
            revertingAutoAccept = false;
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(new InfoScreen(this, AUTO_ACCEPT.getString(),
                    BankSystemTextMessages.getPaymentResultMessage(out.result(), "", "", "")));
        }));
    }

    private void onPayoutsButtonClicked() {
        if (companyIdForPayouts == null) return;
        PayoutsOverviewScreen.openScreen(this, accountNumber, companyIdForPayouts, canManage || isAdminMode);
    }

    @Override
    public void onClose() {
        if (isDirty()) {
            switchScreen(QuestionScreen.unsavedChanges(this, this::closeScreen, () -> saveThen(this::closeScreen)));
            return;
        }
        closeScreen();
    }

    /** Loads another account into this screen; unsaved edits are dropped by the reload. */
    private void switchAccount(int accountNumber) {
        this.accountNumber = accountNumber;
        companyIdForPayouts = null;
        setupGui(accountNumber);
    }

    /** Saves, then runs {@code action} only if the save was accepted (see {@link #onSaveResult}). */
    private void saveThen(Runnable action) {
        afterSave = action;
        onSaveChangesButtonClicked();
    }

    /** Task #117: label shows the action; a pending (unsaved) change shows its target state. */
    private String freezeButtonText() {
        boolean target = pendingFrozen == -1 ? frozen : pendingFrozen == 1;
        return (target ? UNFREEZE_BUTTON : FREEZE_BUTTON).getString() + (pendingFrozen == -1 ? "" : " *");
    }

    /** True while there are edits that Save would send. */
    private boolean isDirty() {
        if (dirty || accountIconChangedFlag || !createBankData.isEmpty() || pendingFrozen != -1
                || !pendingCardEdits.isEmpty() || !pendingCardDeletes.isEmpty() || !pendingCardResets.isEmpty())
            return true;
        for (BankAccountManagementItem item : bankAccountManagementItems.values()) {
            if (item.balanceHasChanged() || item.deleteAccount() || item.freeLockedBalance())
                return true;
        }
        return false;
    }

    private void closeScreen() {
        screenIsOpen = false;
        if(parent != null && this.minecraft != null) {
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(parent);
        }
        else
            super.onClose();
    }


    /** BS-234: asks what happens to removed shares (one popup per share item), then saves. Public for the GUI test. */
    public void onSaveChangesButtonClicked()
    {
        Deque<BankAccountManagementItem> todo = new ArrayDeque<>();
        if (canManage) {
            for (BankAccountManagementItem item : bankAccountManagementItems.values())
                if (removedShares(item) > 0) todo.add(item);
        }
        askShareRemoval(todo, new HashMap<>());
    }

    /** Raw share amount this save takes out of {@code item}'s bank (0 for non-share items). */
    private long removedShares(BankAccountManagementItem item)
    {
        if (item.getShareCompanyId() == null) return 0;
        if (item.deleteAccount()) return item.getFreeBalance();
        if (isAdminMode && item.balanceHasChanged()) return item.getTotalBalance() - item.getBalance();
        return 0;
    }

    private void askShareRemoval(Deque<BankAccountManagementItem> todo, Map<ItemID, Integer> choices)
    {
        BankAccountManagementItem item = todo.poll();
        if (item == null) {
            sendSave(choices);
            return;
        }
        ItemID id = item.getItemID();
        boolean companyAccount = item.getShareCompanyId().equals(companyIdForPayouts);
        int yesChoice = companyAccount ? UpdateBankAccountRequest.SHARE_DESTROY : UpdateBankAccountRequest.SHARE_RETURN_TO_COMPANY;
        String count = String.valueOf(removedShares(item) / BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR);
        QuestionScreen popup = new QuestionScreen(this,
                Component.translatable(SHARE_PREFIX+"title", net.kroia.banksystem.util.ItemDisplayName.of(id)).getString(),
                Component.translatable(SHARE_PREFIX+(companyAccount ? "message_company" : "message"), count).getString(),
                Component.translatable(SHARE_PREFIX+(companyAccount ? "destroy" : "return")).getString(),
                () -> { choices.put(id, yesChoice); askShareRemoval(todo, choices); })
                .option(Component.translatable(SHARE_PREFIX+"give").getString(),
                        () -> { choices.put(id, UpdateBankAccountRequest.SHARE_GIVE_TO_ME); askShareRemoval(todo, choices); })
                .onCancel(() -> afterSave = null)
                .width(360);
        if (companyAccount) popup.danger();
        if (companyAccount && !isAdminMode)
            popup.disableAction(Component.translatable(SHARE_PREFIX+"destroy_admin_only").getString());
        if (!isMasterServer()) // ponytail: items only reach a player online on the master; slave delivery would need the transfer-id chain
            popup.disableOption(Component.translatable(SHARE_PREFIX+"give_master_only").getString());
        switchScreen(popup);
    }

    private void sendSave(Map<ItemID, Integer> shareChoices)
    {
        List<UpdateBankAccountRequest.InputData.BankData> bankData = new ArrayList<>();
        if(canManage) {
            for (BankAccountManagementItem item : bankAccountManagementItems.values()) {

                boolean resetLockedBalance = false;
                boolean setBalance = false;
                long balance = 0;
                if(isAdminMode) {
                    resetLockedBalance = item.freeLockedBalance();
                    setBalance = item.balanceHasChanged();
                    balance = item.getBalance();
                }
                UpdateBankAccountRequest.InputData.BankData data = new UpdateBankAccountRequest.InputData.BankData(
                        item.getItemID(), balance, setBalance, resetLockedBalance, item.deleteAccount(), false,
                        shareChoices.getOrDefault(item.getItemID(), UpdateBankAccountRequest.SHARE_NONE));
                bankData.add(data);
            }
        }
        if(isAdminMode) {
            for (BankAccountManagementItem item : createBankData.values()) {
                UpdateBankAccountRequest.InputData.BankData data = new UpdateBankAccountRequest.InputData.BankData(
                        item.getItemID(), item.getBalance(), item.balanceHasChanged(), item.freeLockedBalance(), item.deleteAccount(), true);
                bankElementListView.removeChild(item);
                bankData.add(data);
            }
            createBankData.clear();
        }
        Map<UUID, Integer> setUsers = new HashMap<>();
        for(BankUserWidget userWidget : bankUserWidgets.values())
        {
            BankUserData userData = userWidget.getUserData();
            setUsers.put(userData.userUUID, userData.permissions);
        }

        // Advisory pre-guard: a non-personal account must always keep at least one user (with
        // MANAGE). Removing the last user would orphan the account, so block the save locally.
        // A non-empty-but-no-MANAGE set is allowed through — the master auto-promotes a user and
        // the refreshed account data reflects the new manager. Personal accounts are unaffected
        // (the owner implicitly holds MANAGE and is never in this widget list).
        if(personalBankOwnerData == null && setUsers.isEmpty())
        {
            ScreenNotice.show(MUST_KEEP_MANAGER);
            afterSave = null; // rejected locally: stay on this account
            return;
        }

        String accountName = null;
        if(accountNameTextBox != null)
        {
            accountName = accountNameTextBox.getText();
        }
        else if(accountNameLabel != null)
        {
            accountName = accountNameLabel.getText();
        }

        UpdateBankAccountRequest.InputData input = new UpdateBankAccountRequest.InputData(accountNumber, accountName, accountIconChangedFlag ? pickedIcon : null, bankData, setUsers, pendingFrozen);
        // BS-350: card changes go out after the account save (members first), edits before deletes
        java.util.Deque<PaymentRequest.Input> cardOps = new ArrayDeque<>();
        for (Map.Entry<Integer, PaymentRequest.CardEdit> e : pendingCardEdits.entrySet())
            if (!pendingCardDeletes.contains(e.getKey()))
                cardOps.add(new PaymentRequest.Input(PaymentRequest.Op.CARD_EDIT, accountNumber, 0, e.getKey(), ItemID.INVALID_ID,
                        0, 0, 0, false, "", 0, 0, e.getValue()));
        for (int id : pendingCardResets)
            if (!pendingCardDeletes.contains(id))
                cardOps.add(new PaymentRequest.Input(PaymentRequest.Op.CARD_RESET, accountNumber, 0, id, ItemID.INVALID_ID,
                        0, 0, 0, false, "", 0, 0));
        for (int id : pendingCardDeletes)
            cardOps.add(new PaymentRequest.Input(PaymentRequest.Op.CARD_DELETE, accountNumber, 0, id, ItemID.INVALID_ID,
                    0, 0, 0, false, "", 0, 0));
        BACKEND_INSTANCES.CLIENT_BANK_MANAGER.requestUpdateBankAccount(input)
                .whenComplete((data, ex) -> runLater(() -> onSaveResult(data, setUsers, ex != null, cardOps)));
    }

    /**
     * Reloads the screen from the save response. A popup-triggered save runs its
     * pending action (close / account switch) only if the server accepted it:
     * {@code null} means rejected, and a user list that differs from the request means
     * the server refused or adjusted the user change (it already told the player why).
     * Either way the screen stays open on the current account.
     */
    private void onSaveResult(@Nullable BankAccountData data, Map<UUID, Integer> requestedUsers, boolean noAnswer,
                              java.util.Deque<PaymentRequest.Input> cardOps)
    {
        Runnable action = afterSave;
        afterSave = null;
        if (noAnswer || data == null)
        {
            // Issue #95: no answer (timeout) means the save may or may not have gone through
            ScreenNotice.show(Component.translatable(noAnswer
                    ? "gui.banksystem.request.no_answer" : "gui.banksystem.unsaved_changes.save_failed"));
            return;
        }
        setupGui(data); // drops the pending card changes: they are in cardOps now
        if (!cardOps.isEmpty()) {
            cardsGen++; // BS-354: setupGui's card list is from before the card ops; drop it, the reload after the ops shows the rows
            // BS-355: the member save already took removed members off the cards; the edits still list them
            java.util.Deque<PaymentRequest.Input> ops = new ArrayDeque<>();
            for (PaymentRequest.Input in : cardOps) ops.add(withMembersOnly(in, data));
            sendCardOps(ops, accountNumber);
        }
        if (action == null || !screenIsOpen)
            return;
        Map<UUID, Integer> savedUsers = new HashMap<>();
        for (BankUserData userData : data.users.values())
            savedUsers.put(userData.userUUID, userData.permissions);
        if (savedUsers.equals(requestedUsers))
            action.run();
    }

    /** A card edit without the users who are not members of the saved account; other inputs unchanged. */
    private static PaymentRequest.Input withMembersOnly(PaymentRequest.Input in, BankAccountData saved) {
        PaymentRequest.CardEdit e = in.card();
        if (e == null) return in;
        UUID owner = saved.personalBankOwnerData == null ? null : saved.personalBankOwnerData.userUUID();
        List<UUID> users = e.users().stream().filter(u -> u.equals(owner) || saved.users.containsKey(u)).toList();
        return new PaymentRequest.Input(in.op(), in.accountNr(), in.targetNr(), in.id(), in.item(), in.amount(), in.intervalTicks(),
                in.runs(), in.flag(), in.text(), in.offset(), in.limit(),
                new PaymentRequest.CardEdit(e.name(), e.tint(), e.enabled(), users, e.limits(), e.periodMs(), e.onlyListed()));
    }

    private BankUserWidget createUserWidget(BankUserData userData)
    {
        BankUserWidget widget = new BankUserWidget(userData, (w) -> {
            toRemoveUserWidgets.add(w);
            dirty = true;
        }, canEdit(), this);
        widget.setOnPermissionChanged(() -> dirty = true);
        return widget;
    }
    private void updateBankData(BankAccountData bankAccountData)
    {

        if(!screenIsOpen)
            return;
        if(bankAccountData == null)
        {
            error("Failed to update bank data for bankaccount: " + accountNumber + ". MinimalBankUserData is null.");
            return;
        }

        personalBankOwnerData = bankAccountData.personalBankOwnerData;
        updateDeleteButton();
        if(!canEdit() && accountNameLabel != null)
        {
            accountNameLabel.setText(bankAccountData.accountName);
        }

        if(!accountIconChangedFlag)
            accountIconButton.setItem(bankAccountData.accountIcon);


        Map<ItemID, BankData> bankMap = bankAccountData.bankData;
        ArrayList<Pair<ItemID, BankData>> sortedBankAccounts = new ArrayList<>();
        for(var entry : bankMap.entrySet())
        {
            ItemID itemID = entry.getKey();
            BankData bankData = entry.getValue();
            // Task #24: hide items this client can't resolve (mod present on the master but not
            // here) so the management list never shows air / wrong-item rows. Display-only.
            if(bankData != null && ItemIDManager.isResolvableOnThisServer(itemID))
                sortedBankAccounts.add(new Pair<>(itemID, bankData));
        }
        sortedBankAccounts.sort((a, b) -> Long.compare(b.getSecond().balance(), a.getSecond().balance()));

        Map<ItemID, BankAccountManagementItem> toRemove = new HashMap<>(bankAccountManagementItems);
        for(Pair<ItemID, BankData> pair : sortedBankAccounts)
        {
            BankAccountManagementItem item = bankAccountManagementItems.get(pair.getFirst());
            BankData bankData = pair.getSecond();
            if(item == null)
            {
                item = new BankAccountManagementItem(pair.getFirst(), accountNumber, isAdminMode && serverTrusted, canEdit());
                item.setBalance(bankData.balance());
                bankAccountManagementItems.put(pair.getFirst(), item);
                bankElementListView.addChild(item);
            }
            toRemove.remove(pair.getFirst());
            item.setBalanceLabel(bankData.balance());
            item.setLockedBalance(bankData.lockedBalance());
            item.setTotalBalance(bankData.balance() + bankData.lockedBalance());
        }
        for(BankAccountManagementItem item : toRemove.values())
        {
            bankElementListView.removeChild(item);
            bankAccountManagementItems.remove(item.getItemID());
        }






/*
        ArrayList<Pair<ItemID, SyncBankDataPacket.BankData>> sortedBankAccounts = BACKEND_INSTANCES.CLIENT_BANK_MANAGER.getSortedBankData();
        playerName = BACKEND_INSTANCES.CLIENT_BANK_MANAGER.getBankDataPlayerName();
        playerNameLabel.setText(BankSystemTextMessages.getBankAccountManagementBankOwnerMessage(playerName));
        HashMap<ItemID, BankAccountManagementItem> stillExistingItems = new HashMap<>();
        for(Pair<ItemID, SyncBankDataPacket.BankData> pair : sortedBankAccounts)
        {
            BankAccountManagementItem item = bankAccountManagementItems.get(pair.getFirst());
            SyncBankDataPacket.BankData bankData = pair.getSecond();
            if(item == null)
            {
                item = new BankAccountManagementItem(pair.getFirst(), playerName);
                item.setBalance(bankData.getBalance());
                bankAccountManagementItems.put(pair.getFirst(), item);
                bankElementListView.addChild(item);
            }
            stillExistingItems.put(pair.getFirst(), item);
            item.setBalanceLabel(bankData.getBalance());
            item.setLockedBalance(bankData.getLockedBalance());
            item.setTotalBalance(bankData.getBalance()+bankData.getLockedBalance());
        }
        HashMap<ItemID, BankAccountManagementItem> toRemove = new HashMap<>(bankAccountManagementItems);
        for(ItemID key : stillExistingItems.keySet())
            toRemove.remove(key);
        for(BankAccountManagementItem item : toRemove.values())
        {
            bankElementListView.removeChild(item);
            bankAccountManagementItems.remove(item.getItemID());
        }*/
    }
    public void updateAccountData(BankAccountData bankAccountData)
    {
        if(!screenIsOpen)
            return;
        if(bankAccountData == null)
        {
            error("Failed to update bank data for bankaccount: " + accountNumber + ". MinimalBankUserData is null.");
            return;
        }

        this.accountData = bankAccountData;
        this.canManage = isAdminMode || bankAccountData.hasPermission(getThisPlayerUUID(), BankPermission.MANAGE);
        this.personalBankOwnerData = bankAccountData.personalBankOwnerData;
        this.bankAccountName = bankAccountData.accountName;
        titleLabel.setText(TITLE.getString() + " - " + bankAccountName + " (#" + accountNumber + ")");
        Map<UUID, BankUserWidget> toRemoveUsers = new HashMap<>(bankUserWidgets);
        for(BankUserData userData : bankAccountData.users.values())
        {
            UUID userUUID = userData.userUUID;
            BankUserWidget userWidget = bankUserWidgets.get(userUUID);
            if(userWidget == null)
            {

                userWidget = createUserWidget(userData);
                bankUserWidgets.put(userUUID, userWidget);
                userElementListView.addChild(userWidget);
            }
            else
            {
                toRemoveUsers.remove(userUUID);
            }
        }
        for(BankUserWidget userWidget : toRemoveUsers.values())
        {
            userElementListView.removeChild(userWidget);
            bankUserWidgets.remove(userWidget.getUserData().userUUID);
        }
        refreshRemoveButtonStates();
    }

    /**
     * Re-evaluates whether each user row's remove-X button should be clickable. Removing the last
     * user of a non-personal account would orphan it, so in that single case the (only) row's
     * remove button is disabled. Personal accounts and accounts with >=2 users keep all remove
     * buttons enabled. Must be called after every mutation of {@link #bankUserWidgets}.
     */
    private void refreshRemoveButtonStates() {
        boolean lockLastUser = (personalBankOwnerData == null) && (bankUserWidgets.size() == 1);
        for (BankUserWidget w : bankUserWidgets.values()) {
            w.setRemoveButtonEnabled(!lockLastUser);
        }
    }
    private void onCreateNewBank(ItemStack item)
    {
        ItemID itemID = ItemID.of(item);
        if(bankAccountManagementItems.containsKey(itemID) ||
                createBankData.containsKey(itemID))
            return;
       // UpdateBankAccountPacket.BankData data = new UpdateBankAccountPacket.BankData();

/*
        List<UpdateBankAccountPacket.BankData> bankData = new ArrayList<>();
        data.itemID = itemID;
        data.createBank = true;*/

        BankAccountManagementItem accountItem = new BankAccountManagementItem(itemID, accountNumber, isAdminMode && serverTrusted, canEdit());
        accountItem.setBalance(0);
        createBankData.put(itemID, accountItem);
        bankElementListView.addChild(accountItem);
        accountItem.setBalanceLabel(0);
        accountItem.setLockedBalance(0);
        accountItem.setTotalBalance(0);


        //UpdateBankAccountPacket.sendPacket(accountNumber, bankData);
    }

    private void onAddUserButtonClicked()
    {
        // neither members nor the owner of a personal account
        switchScreen(PlayerPickerPopup.forUsers(this,
                user -> !bankUserWidgets.containsKey(user.userUUID())
                        && (personalBankOwnerData == null || !personalBankOwnerData.userUUID().equals(user.userUUID())),
                user -> {
                    if (bankUserWidgets.containsKey(user.userUUID()))
                        return;
                    BankUserWidget userWidget = createUserWidget(
                            new BankUserData(user.userUUID(), user.userName(), BankPermission.DEPOSIT.getValue()));
                    dirty = true;
                    bankUserWidgets.put(user.userUUID(), userWidget);
                    userElementListView.addChild(userWidget);
                    refreshRemoveButtonStates();
                }));
    }

    /** The new account icon, sent with the next save. Public for the GUI test. */
    public void pickIcon(ItemID id, ItemStack itemStack) {
        pickedIcon = id;
        accountIconChangedFlag = true;
        accountIconButton.setItem(itemStack);
    }

    /** A picked icon the server has not accepted yet. For the GUI test. */
    public boolean iconPending() {
        return accountIconChangedFlag;
    }

    /** Only items that already have an item number: an account icon never creates one. */
    private void onIconButtonClicked() {
        List<ItemStack> items = new ArrayList<>();
        for (ItemID id : ItemIDManager.getItemIDMap().keySet())
            if (ItemIDManager.isResolvableOnThisServer(id))
                items.add(id.getStack());
        ItemSelectionScreen itemSelectionScreen = new ItemSelectionScreen(
                this,
                items,
                (itemStack)->{
                    ItemID id = ItemIDManager.getItemID(itemStack);
                    if (id.isValid())
                        pickIcon(id, itemStack);
                    net.kroia.modutilities.gui.client.ClientCompat.setScreen(this);
                }
        );
        itemSelectionScreen.sortItems();
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(itemSelectionScreen);
    }
    /**
     * Opens {@link BankAccountBindingsScreen} for the current account (Task #33 Stage 3).
     * The bindings screen carries its own MANAGE-permission check + read-only degradation, so
     * this callback merely opens the screen; the button itself is disabled up-front for
     * non-manage viewers to match the existing addUserButton discipline.
     */
    private void onBindingsButtonClicked()
    {
        BankAccountBindingsScreen.openScreen(this, accountNumber, isAdminMode, serverTrusted);
    }
    private void onDeleteAccountButtonClicked()
    {
        if(!canManage)
        {
            error("You do not have permission to delete this bank account.");
            return;
        }
        switchScreen(new QuestionScreen(this,
                BankSystemTextMessages.getDeleteAccountAskPopupTitleMessage(bankAccountName),
                BankSystemTextMessages.getDeleteAccountAskPopupMessage(bankAccountName),
                DELETE_ACCOUNT.getString(),
                () -> getBankManager().deleteBankAccountAsync(accountNumber).thenAccept(success -> runLater(() -> {
                    if (success)
                        closeScreen();
                    else
                        ScreenNotice.show(Component.translatable(PREFIX + "delete_failed"));
                }))).danger());
    }

    /**
     * BS-317 / BS-336: StockMarket answers the admin check asynchronously, so the first call after joining returns
     * false; {@link #tick()} asks again until it says yes. @return true when the button was added.
     */
    private boolean addInvestmentsButtonIfAllowed() {
        if (investmentsButton != null || !net.kroia.banksystem.integration.stockmarket.StockMarketClientBridge.canOpenInvestmentAdminScreen())
            return false;
        investmentsButton = new Button(INVESTMENTS_BUTTON.getString(), () ->
                net.kroia.banksystem.integration.stockmarket.StockMarketClientBridge.openInvestmentAdminScreen(accountNumber, this));
        investmentsButton.setHoverTooltipSupplier(INVESTMENTS_TOOLTIP::getString);
        addElement(investmentsButton);
        return true;
    }

    @Override
    public void tick() {
        ++lastTickCount;
        // BS-224: amber Save while there are unsaved edits; greyed (untrusted / no rights) buttons keep their look.
        if (saveChangesButton != null)
            setButtonColor(saveChangesButton, saveChangesButton.isClickable() && saveChangesButton.isEnabled() && isDirty() ? UNSAVED_COLOR : 0);
        if(!toRemoveUserWidgets.isEmpty())
        {
            for(BankUserWidget widget : toRemoveUserWidgets)
            {
                userElementListView.removeChild(widget);
                bankUserWidgets.remove(widget.getUserData().userUUID);
            }
            toRemoveUserWidgets.clear();
            refreshRemoveButtonStates();
        }
        if(lastTickCount > 20)
        {
            lastTickCount = 0;
            BACKEND_INSTANCES.CLIENT_BANK_MANAGER.getBankAccountDataAsync(accountNumber).thenAccept(this::updateBankData);
            // Only admins can get the button, so only they keep asking (StockMarket throttles the probe to one per 5 s).
            if (isAdminMode && selectAccountButton != null && addInvestmentsButtonIfAllowed())
                updateLayout(getGui());
        }
        if (++cardTickCount >= AUTO_REFRESH_TICKS) {
            cardTickCount = 0;
            loadCards();
        }
    }
}
