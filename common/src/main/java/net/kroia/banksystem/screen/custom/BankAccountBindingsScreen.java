package net.kroia.banksystem.screen.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.screen.uiElements.BankAccountManagementItem;
import net.kroia.banksystem.api.bank.BankStatus;
import net.kroia.banksystem.api.currency.ExternalAccountRef;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.banking.clientdata.BankData;
import net.kroia.banksystem.networking.currency.BindExternalAccountRequest;
import net.kroia.banksystem.networking.currency.ListBindableAccountsRequest;
import net.kroia.banksystem.networking.currency.ListBindingsForAccountRequest;
import net.kroia.banksystem.networking.currency.ListCurrencyProvidersRequest;
import net.kroia.banksystem.networking.currency.UnbindExternalAccountRequest;
import net.kroia.banksystem.screen.uiElements.PickerPopup;
import net.kroia.banksystem.util.BankSystemGuiElement;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.QuestionWindow;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.elements.base.ListView;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.modutilities.gui.screens.InfoScreen;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Currency-binding management screen (Task #33 Stage 3, v2.0.5).
 * <p>
 * Reached from {@link BankAccountManagementScreen} via a "Bindings" button. Shows one row per
 * {@code IServerBank} slot on the account, letting the manager bind each slot to an external
 * currency-mod account (Numismatics, Lightman's, ...) or unbind an existing binding.
 * <p>
 * All server writes go through {@link BindExternalAccountRequest} /
 * {@link UnbindExternalAccountRequest}; the master enforces the same MANAGE-permission +
 * untrusted-slave gate that the bind service itself enforces. Non-MANAGE viewers see the screen
 * in read-only mode: bind/unbind buttons are grayed out via {@code setClickable(false)} + a hover
 * tooltip explaining the missing right (matching the FR-002 discipline).
 * <p>
 * <b>Client staleness note.</b> Bound-slot balances change externally without triggering the
 * BankSystem change stream (a Numismatics/LC deposit doesn't call {@code hasChanges()}). The
 * screen mitigates this with a manual Refresh button. A push-based invalidation path is a
 * Task #34/#35 polish item — see the Stage 3 spec, Part D.
 */
public class BankAccountBindingsScreen extends BankSystemGuiScreen {

    // ---------------------------------------------------------------------------------------
    // Translation keys
    // ---------------------------------------------------------------------------------------
    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".bank_account_bindings_screen.";
    private static final Component TITLE = Component.translatable(PREFIX + "title");
    private static final String KEY_TITLE = PREFIX + "title";
    private static final String KEY_NOT_BOUND = PREFIX + "not_bound";
    private static final String KEY_BIND_BUTTON = PREFIX + "bind_button";
    private static final String KEY_UNBIND_BUTTON = PREFIX + "unbind_button";
    private static final String KEY_PICK_PROVIDER = PREFIX + "pick_provider";
    private static final String KEY_PICK_ACCOUNT = PREFIX + "pick_account";
    private static final String KEY_CONFIRM_BIND_TITLE = PREFIX + "confirm_bind_title";
    private static final String KEY_CONFIRM_BIND_BODY = PREFIX + "confirm_bind_body";
    private static final String KEY_UNBIND_DIALOG_TITLE = PREFIX + "unbind_dialog.title";
    private static final String KEY_UNBIND_DIALOG_MESSAGE = PREFIX + "unbind_dialog.message";
    private static final String KEY_UNBIND_DIALOG_KEEP_ON_BANKSYSTEM = PREFIX + "unbind_dialog.keep_on_banksystem";
    private static final String KEY_UNBIND_DIALOG_KEEP_ON_PROVIDER = PREFIX + "unbind_dialog.keep_on_provider";
    private static final String KEY_UNBIND_DIALOG_KEEP_ON_PROVIDER_WARNING = PREFIX + "unbind_dialog.keep_on_provider.warning";
    private static final String KEY_BIND_ERROR_TITLE = PREFIX + "bind_error.title";
    private static final String KEY_BIND_ERROR_OVERFLOW = PREFIX + "bind_error.overflow";
    private static final String KEY_BIND_ERROR_ITEM_MISMATCH = PREFIX + "bind_error.item_mismatch";
    private static final String KEY_UNBIND_ERROR_TITLE = PREFIX + "unbind_error.title";
    private static final String KEY_UNBIND_ERROR_OVERFLOW = PREFIX + "unbind_error.overflow";
    private static final String KEY_UNBIND_ERROR_GENERIC = PREFIX + "unbind_error.generic";
    private static final String KEY_NO_PROVIDERS = PREFIX + "no_providers";
    private static final String KEY_PROVIDER_UNAVAILABLE = PREFIX + "provider_unavailable";
    private static final String KEY_SUSPENDED = PREFIX + "suspended";
    private static final String KEY_REQUIRES_MANAGE = PREFIX + "requires_manage";
    private static final String KEY_SHARED_BADGE = PREFIX + "shared_badge";
    private static final String KEY_REFRESH = PREFIX + "refresh";
    private static final String KEY_STATUS_SUCCESS = PREFIX + "status.success";
    private static final String KEY_STATUS_INVALID_ACCOUNT = PREFIX + "status.invalid_account";
    private static final String KEY_STATUS_SHARED_MISMATCH = PREFIX + "status.shared_mismatch";
    private static final String KEY_STATUS_INVALID_REQUEST = PREFIX + "status.invalid_request";
    private static final String KEY_STATUS_EXTERNAL_UNAVAILABLE = PREFIX + "status.external_unavailable";
    private static final String KEY_STATUS_NO_MASTER = PREFIX + "status.no_master";
    private static final String KEY_STATUS_GENERIC_FAILURE = PREFIX + "status.generic_failure";
    private static final String KEY_NO_ANSWER = "gui." + BankSystemMod.MOD_ID + ".request.no_answer";
    private static final String KEY_COULD_NOT_LOAD = "gui." + BankSystemMod.MOD_ID + ".request.could_not_load";

    // ---------------------------------------------------------------------------------------
    // State
    // ---------------------------------------------------------------------------------------
    private final GuiScreen parent;
    private final int accountNumber;
    private final boolean isAdminMode;
    /** Task #105: false on an untrusted slave; bind/unbind are then refused by the master. */
    private final boolean serverTrusted;

    private @org.jetbrains.annotations.Nullable BankAccountData accountData;
    private final Map<ItemID, ExternalAccountRef> activeBindings = new HashMap<>();
    /** Task #148: slots whose binding is suspended until an admin restores it. */
    private final java.util.Set<ItemID> suspendedBindings = new java.util.HashSet<>();
    /** Cached provider list from the master. Populated on open + refresh. */
    private final List<ListCurrencyProvidersRequest.ProviderInfo> availableProviders = new ArrayList<>();
    private boolean canManage = false;
    /** Issue #95: the last refresh got no answer for the account, the providers or the bindings. */
    private boolean accountFailed, providersFailed, bindingsFailed;
    private static boolean screenIsOpen = false;

    // ---------------------------------------------------------------------------------------
    // Widgets
    // ---------------------------------------------------------------------------------------
    private Label titleLabel;
    private CloseButton closeButton;
    private Button refreshButton;
    private Label emptyLabel;
    private ListView rowListView;

    private boolean providersLoaded = false;

    private final Map<ItemID, BindingRow> rowWidgets = new HashMap<>();

    public BankAccountBindingsScreen(GuiScreen parent, int accountNumber, boolean isAdminMode, boolean serverTrusted) {
        super(TITLE, parent);
        this.parent = parent;
        this.accountNumber = accountNumber;
        this.isAdminMode = isAdminMode;
        this.serverTrusted = serverTrusted;

        titleLabel = new Label("");
        addElement(titleLabel);

        closeButton = new CloseButton(this::onClose);
        closeButton.setBackgroundColor(0xFFf55a42);
        closeButton.setHoverColor(0xFFe03d24);
        closeButton.setPressedColor(0xFFde2b10);
        closeButton.setOutlineColor(0xFFde2510);
        addElement(closeButton);

        refreshButton = new Button(Component.translatable(KEY_REFRESH).getString(), this::refreshAll);
        addElement(refreshButton);

        rowListView = new VerticalListView();
        LayoutGrid layout = new LayoutGrid();
        layout.columns = 1;
        layout.spacing = 0;
        layout.padding = 0;
        layout.stretchX = true;
        layout.stretchY = false;
        layout.alignment = GuiElement.Alignment.TOP;
        rowListView.setLayout(layout);
        addElement(rowListView);

        emptyLabel = new Label(Component.translatable("gui." + BankSystemMod.MOD_ID + ".loading").getString());
        emptyLabel.setId("bindings_note");
        emptyLabel.setAlignment(GuiElement.Alignment.CENTER);
        addElement(emptyLabel);
    }

    public static void openScreen(GuiScreen parent, int accountNumber, boolean isAdminMode, boolean serverTrusted) {
        screenIsOpen = true;
        BankAccountBindingsScreen screen = new BankAccountBindingsScreen(parent, accountNumber, isAdminMode, serverTrusted);
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
        screen.refreshAll();
    }

    // ---------------------------------------------------------------------------------------
    // Data loading
    // ---------------------------------------------------------------------------------------

    /**
     * Kicks off a full refresh cycle: account data + binding list + provider list. Called on open
     * and via the Refresh button, and again after any bind/unbind action.
     */
    private void refreshAll() {
        BACKEND_INSTANCES.CLIENT_BANK_MANAGER
                .getBankAccountDataAsync(accountNumber)
                .whenComplete((data, ex) -> {
                    accountFailed = ex != null;
                    onAccountDataReceived(data);
                });
        ListCurrencyProvidersRequest.sendRequest()
                .thenAccept(this::onProvidersReceived);
        ListBindingsForAccountRequest.sendRequest(accountNumber)
                .thenAccept(this::onBindingsReceived);
    }

    private void onAccountDataReceived(@org.jetbrains.annotations.Nullable BankAccountData data) {
        if (!screenIsOpen) return;
        this.accountData = data;
        if (data == null) {
            titleLabel.setText(Component.translatable(KEY_TITLE).getString().replace("{account}", "#" + accountNumber));
            canManage = false;
            rowListView.removeChilds();
            rowWidgets.clear();
            showCouldNotLoadIfFailed();
            return;
        }
        UUID me = getThisPlayerUUID();
        canManage = serverTrusted && (isAdminMode || data.hasPermission(me, BankPermission.MANAGE));
        titleLabel.setText(Component.translatable(KEY_TITLE).getString()
                .replace("{account}", (data.accountName != null ? data.accountName : "") + " (#" + data.accountNumber + ")"));
        rebuildRows();
    }

    private void onProvidersReceived(List<ListCurrencyProvidersRequest.ProviderInfo> providers) {
        if (!screenIsOpen) return;
        availableProviders.clear();
        providersLoaded = true;
        providersFailed = providers == null;
        if (providers != null) availableProviders.addAll(providers);
        // No-providers empty state visibility is decided in rebuildRows().
        rebuildRows();
    }

    private void onBindingsReceived(List<ListBindingsForAccountRequest.BindingEntry> bindings) {
        if (!screenIsOpen) return;
        activeBindings.clear();
        suspendedBindings.clear();
        bindingsFailed = bindings == null;
        if (bindings != null) {
            for (ListBindingsForAccountRequest.BindingEntry entry : bindings) {
                activeBindings.put(entry.itemId(), entry.ref());
                if (entry.suspended()) suspendedBindings.add(entry.itemId());
            }
        }
        rebuildRows();
    }

    /**
     * Rebuilds the visible per-slot rows from {@link #accountData} + {@link #activeBindings}.
     * Called after every data-refresh callback. Row widgets are re-created wholesale rather than
     * patched — the row set is tiny (a handful of slots) so the simpler approach beats a diff.
     */
    private void rebuildRows() {
        rowListView.removeChilds();
        rowWidgets.clear();
        if (showCouldNotLoadIfFailed() || accountData == null || !providersLoaded) return; // "Loading..." stays
        for (Map.Entry<ItemID, BankData> entry : accountData.bankData.entrySet()) {
            ItemID itemId = entry.getKey();
            BankData bank = entry.getValue();
            if (bank == null) continue;
            // Task #24: skip slots the client can't resolve locally (mod present on master but
            // not here). Consistent with BankAccountManagementScreen's own display filter.
            if (!ItemIDManager.isResolvableOnThisServer(itemId)) continue;
            ExternalAccountRef ref = activeBindings.get(itemId);
            BindingRow row = new BindingRow(itemId, bank, ref);
            rowWidgets.put(itemId, row);
            rowListView.addChild(row);
        }
        boolean noRows = rowWidgets.isEmpty();
        emptyLabel.setText(Component.translatable(availableProviders.isEmpty() ? KEY_NO_PROVIDERS : PREFIX + "no_items").getString());
        emptyLabel.setEnabled(noRows || availableProviders.isEmpty());
        updateLayout(getGui());
    }

    /**
     * Issue #95: a failed load shows "could not load" instead of rows built from missing data
     * (which would read as "not bound" / "no providers"). Refresh retries.
     */
    private boolean showCouldNotLoadIfFailed() {
        if (!accountFailed && !providersFailed && !bindingsFailed) return false;
        rowListView.removeChilds();
        rowWidgets.clear();
        emptyLabel.setText(Component.translatable(KEY_COULD_NOT_LOAD).getString());
        emptyLabel.setEnabled(true);
        return true;
    }

    // ---------------------------------------------------------------------------------------
    // Layout
    // ---------------------------------------------------------------------------------------

    @Override
    protected void updateLayout(Gui gui) {
        int padding = 5;
        int spacing = 5;
        int width = getWidth();
        int height = getHeight();
        if (closeButton == null) return;

        closeButton.setBounds(width - 20 - padding, padding, 20, 20);
        int refreshWidth = closeButton.getTextWidth(Component.translatable(KEY_REFRESH).getString()) + 20;
        refreshButton.setBounds(closeButton.getLeft() - spacing - refreshWidth, padding, refreshWidth, 20);

        titleLabel.setBounds(padding, padding, refreshButton.getLeft() - spacing - padding, 20);

        int listWidth = Math.min(width - 2 * padding, 380);
        int listX = (width - listWidth) / 2;
        int listY = titleLabel.getBottom() + spacing;
        int listH = height - listY - padding;
        rowListView.setBounds(listX, listY, listWidth, listH);

        emptyLabel.setBounds(listX, listY + listH / 2 - 10, listWidth, 20);
    }

    @Override
    public void onClose() {
        screenIsOpen = false;
        if (parent != null && this.minecraft != null) {
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(parent);
        } else {
            super.onClose();
        }
    }

    // ---------------------------------------------------------------------------------------
    // Bind flow
    // ---------------------------------------------------------------------------------------

    /**
     * Entry point for the "Bind..." button on a row. Walks through provider pick, account pick,
     * and confirmation dialog before firing the request. Skips step 1 when only one provider is
     * available; refuses to open at all when zero providers are available.
     * <p>
     * Auto-transfer: The server now auto-transfers any local free balance to external
     * (Task #33 v2.0.5 refinement). No client-side balance check here — the server
     * handles overflow / locked-balance refusal and returns the appropriate status.
     */
    private void beginBindFlow(BindingRow row) {
        if (!canManage) return;
        if (availableProviders.isEmpty()) {
            showInfoPopup(
                    Component.translatable(KEY_BIND_ERROR_TITLE).getString(),
                    Component.translatable(KEY_NO_PROVIDERS).getString());
            return;
        }
        if (availableProviders.size() == 1) {
            openAccountPicker(row, availableProviders.get(0));
        } else {
            switchScreen(providerPicker(row));
        }
    }

    private void openAccountPicker(BindingRow row, ListCurrencyProvidersRequest.ProviderInfo provider) {
        // Client-side item-match pre-check: refuse instantly with a clear message rather than
        // walking the user through the picker only to fail on the server. Server still enforces
        // the same rule as defense-in-depth.
        String providerCurrency = provider.baseCurrencyItemIdOrNull();
        if (providerCurrency != null && !providerCurrency.equals(row.itemId.getName())) {
            showInfoPopup(
                    Component.translatable(KEY_BIND_ERROR_TITLE).getString(),
                    Component.translatable(KEY_BIND_ERROR_ITEM_MISMATCH).getString()
                            .replace("{item}", net.kroia.banksystem.util.ItemDisplayName.of(row.itemId))
                            .replace("{provider}", provider.displayName())
                            .replace("{provider_currency}", providerCurrency));
            return;
        }
        boolean accountIsShared = accountData != null && accountData.personalBankOwnerData == null;
        switchScreen(accountPicker(provider, accountIsShared, ref -> confirmBind(row, provider, ref)));
    }

    private void confirmBind(BindingRow row, ListCurrencyProvidersRequest.ProviderInfo provider, ExternalAccountRef ref) {
        String title = Component.translatable(KEY_CONFIRM_BIND_TITLE).getString();
        String body = Component.translatable(KEY_CONFIRM_BIND_BODY).getString()
                .replace("{item}", net.kroia.banksystem.util.ItemDisplayName.of(row.itemId))
                .replace("{provider}", provider.displayName())
                .replace("{account}", ref.label().isEmpty() ? ref.accountKey() : ref.label())
                .replace("{balance}", BankAccountManagementItem.formatAmount(row.itemId, row.bank.balance()));
        switchScreen(new QuestionScreen(this, title, body, Component.translatable(PREFIX + "bind_action").getString(),
                () -> BindExternalAccountRequest.sendRequest(row.accountNumber(), row.itemId, ref)
                        .thenAccept(status -> runLater(() -> {
                            if (!isBankStatusSuccess(status)) {
                                showInfoPopup(
                                        Component.translatable(KEY_BIND_ERROR_TITLE).getString(),
                                        mapBindStatusToMessage(status, row, provider));
                            }
                            refreshAll();
                        }))).width(420));
    }

    // ---------------------------------------------------------------------------------------
    // Unbind flow
    // ---------------------------------------------------------------------------------------

    private void beginUnbindFlow(BindingRow row, ExternalAccountRef ref) {
        if (!canManage) return;
        switchScreen(new QuestionScreen(this,
                Component.translatable(KEY_UNBIND_DIALOG_TITLE).getString(),
                Component.translatable(KEY_UNBIND_DIALOG_MESSAGE).getString() + "\n"
                        + Component.translatable(KEY_UNBIND_DIALOG_KEEP_ON_PROVIDER_WARNING).getString(),
                Component.translatable(KEY_UNBIND_DIALOG_KEEP_ON_BANKSYSTEM).getString(),
                () -> unbind(row, true))
                .option(Component.translatable(KEY_UNBIND_DIALOG_KEEP_ON_PROVIDER).getString().replace("%s", ref.providerId()),
                        () -> unbind(row, false))
                .width(420));
    }

    private void unbind(BindingRow row, boolean keepOnBankSystem) {
        UnbindExternalAccountRequest.sendRequest(row.accountNumber(), row.itemId, keepOnBankSystem)
                .thenAccept(status -> runLater(() -> {
                    refreshAll();
                    if (!isBankStatusSuccess(status))
                        showInfoPopup(Component.translatable(KEY_UNBIND_ERROR_TITLE).getString(),
                                mapUnbindStatusToMessage(status));
                }));
    }

    // ---------------------------------------------------------------------------------------
    // Status mapping + generic popup
    // ---------------------------------------------------------------------------------------

    private static boolean isBankStatusSuccess(BankStatus status) {
        return status == BankStatus.SUCCESS;
    }

    /**
     * Bind-response status → user-facing message with contextual filling. For the shared /
     * item-mismatch overload of {@code FAILED_WRONG_INSTANCE_TYPE} we compare the slot's item
     * against the provider's declared base currency to decide which of the two flavors to show —
     * client-side item pre-check catches this case first anyway, so this branch is only hit when
     * the provider's base-currency changed between provider-list fetch and bind, or when a
     * mismatch snuck through some other path.
     */
    private static String mapBindStatusToMessage(BankStatus status, BindingRow row,
                                                 ListCurrencyProvidersRequest.ProviderInfo provider) {
        if (status == null) return Component.translatable(KEY_NO_ANSWER).getString(); // Issue #95: timeout
        return switch (status) {
            case SUCCESS -> Component.translatable(KEY_STATUS_SUCCESS).getString();
            case FAILED_NO_BANK -> Component.translatable(KEY_STATUS_INVALID_ACCOUNT).getString();
            case FAILED_WRONG_INSTANCE_TYPE -> {
                String providerCurrency = provider.baseCurrencyItemIdOrNull();
                if (providerCurrency != null && row != null && !providerCurrency.equals(row.itemId.getName())) {
                    yield Component.translatable(KEY_BIND_ERROR_ITEM_MISMATCH).getString()
                            .replace("{item}", net.kroia.banksystem.util.ItemDisplayName.of(row.itemId))
                            .replace("{provider}", provider.displayName())
                            .replace("{provider_currency}", providerCurrency);
                }
                yield Component.translatable(KEY_STATUS_SHARED_MISMATCH).getString();
            }
            case FAILED_OVERFLOW -> Component.translatable(KEY_BIND_ERROR_OVERFLOW).getString();
            case FAILED_INVALID_ITEM_ID -> Component.translatable(KEY_STATUS_INVALID_REQUEST).getString();
            case FAILED_EXTERNAL_UNAVAILABLE -> Component.translatable(KEY_STATUS_EXTERNAL_UNAVAILABLE).getString();
            case FAILED_NO_MASTER_CONNECTION -> Component.translatable(KEY_STATUS_NO_MASTER).getString();
            default -> Component.translatable(KEY_STATUS_GENERIC_FAILURE).getString();
        };
    }

    /**
     * Unbind-response status → user-facing message. No item/provider context needed here — the
     * failure modes are simpler than bind.
     */
    private static String mapUnbindStatusToMessage(BankStatus status) {
        if (status == null) return Component.translatable(KEY_NO_ANSWER).getString(); // Issue #95: timeout
        return switch (status) {
            case SUCCESS -> Component.translatable(KEY_STATUS_SUCCESS).getString();
            case FAILED_NO_BANK -> Component.translatable(KEY_STATUS_INVALID_ACCOUNT).getString();
            case FAILED_OVERFLOW -> Component.translatable(KEY_UNBIND_ERROR_OVERFLOW).getString();
            case FAILED_EXTERNAL_UNAVAILABLE -> Component.translatable(KEY_STATUS_EXTERNAL_UNAVAILABLE).getString();
            case FAILED_NO_MASTER_CONNECTION -> Component.translatable(KEY_STATUS_NO_MASTER).getString();
            default -> Component.translatable(KEY_UNBIND_ERROR_GENERIC).getString() + " (" + status + ")";
        };
    }

    /** An error the player has to read: one OK button back to this screen. */
    private void showInfoPopup(String title, String message) {
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(new InfoScreen(this, title, message));
    }

    // ---------------------------------------------------------------------------------------
    // Per-row widget
    // ---------------------------------------------------------------------------------------

    private class BindingRow extends BankSystemGuiElement {
        private static final int HEIGHT = 30;
        private final ItemID itemId;
        private final BankData bank;
        private final @org.jetbrains.annotations.Nullable ExternalAccountRef ref;
        private final ItemView itemView;
        private final Label nameLabel;
        private final Label balanceLabel;
        private final Label statusLabel;
        private final Button actionButton;

        BindingRow(ItemID itemId, BankData bank, @org.jetbrains.annotations.Nullable ExternalAccountRef ref) {
            super();
            setHeight(HEIGHT);
            this.itemId = itemId;
            this.bank = bank;
            this.ref = ref;

            itemView = new ItemView();
            itemView.setItemStack(itemId.getStack());
            addChild(itemView);

            nameLabel = new Label(net.kroia.banksystem.util.ItemDisplayName.of(itemId));
            nameLabel.setAlignment(Alignment.LEFT);
            addChild(nameLabel);

            balanceLabel = new Label(BankAccountManagementItem.formatAmount(itemId, bank.balance()));
            balanceLabel.setAlignment(Alignment.LEFT);
            balanceLabel.setTextFontScale(0.8f);
            addChild(balanceLabel);

            statusLabel = new Label();
            statusLabel.setAlignment(Alignment.LEFT);
            statusLabel.setTextFontScale(0.8f);
            addChild(statusLabel);

            if (ref == null) {
                statusLabel.setText(Component.translatable(KEY_NOT_BOUND).getString());
                actionButton = new Button(Component.translatable(KEY_BIND_BUTTON).getString(),
                        () -> beginBindFlow(this));
                if (availableProviders.isEmpty()) disable(actionButton, Component.translatable(KEY_NO_PROVIDERS).getString());
            } else {
                boolean providerAvailable = isProviderAvailable(ref.providerId());
                String providerLabel = ref.providerId() + ": " + (ref.label().isEmpty() ? ref.accountKey() : ref.label());
                boolean suspended = suspendedBindings.contains(itemId);
                if (!providerAvailable || suspended) {
                    statusLabel.setText(providerLabel);
                    statusLabel.setTextColor(GuiColors.DISABLED_TEXT);
                    final String unavailableTooltip = Component.translatable(
                            suspended ? KEY_SUSPENDED : KEY_PROVIDER_UNAVAILABLE).getString();
                    statusLabel.setHoverTooltipSupplier(() -> unavailableTooltip);
                } else {
                    statusLabel.setText(providerLabel);
                }
                actionButton = new Button(Component.translatable(KEY_UNBIND_BUTTON).getString(),
                        () -> beginUnbindFlow(this, ref));
                if (suspended) { // Task #148: the master refuses it until an admin restores the binding
                    disable(actionButton, Component.translatable(KEY_SUSPENDED).getString());
                }
            }
            addChild(actionButton);

            // Read-only mode: gray out the action button, keep it hoverable for the tooltip.
            if (!canManage) {
                final String reason = serverTrusted
                        ? Component.translatable(KEY_REQUIRES_MANAGE).getString()
                        : BankAccountManagementScreen.UNTRUSTED_SERVER.getString();
                disable(actionButton, reason);
            }
        }

        private void disable(Button button, String reason) {
            button.setInteractive(false);
            button.setHoverTooltipSupplier(() -> reason);
        }

        int accountNumber() {
            return BankAccountBindingsScreen.this.accountNumber;
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged() {
            int padding = 3;
            int width = getWidth();
            int height = getHeight();
            int iconSize = height - 2 * padding;
            itemView.setBounds(padding, padding, iconSize, iconSize);

            int actionWidth = 70;
            actionButton.setBounds(width - padding - actionWidth, (height - 18) / 2, actionWidth, 18);

            int textLeft = itemView.getRight() + padding;
            int textRight = actionButton.getLeft() - padding;
            int textWidth = Math.max(0, textRight - textLeft);
            int lineHeight = (height - 2 * padding) / 2;
            nameLabel.setBounds(textLeft, padding, textWidth * 3 / 5, lineHeight);
            balanceLabel.setBounds(nameLabel.getRight(), padding, textWidth - nameLabel.getWidth(), lineHeight);
            statusLabel.setBounds(textLeft, nameLabel.getBottom(), textWidth, lineHeight);
        }
    }

    private boolean isProviderAvailable(String providerId) {
        for (ListCurrencyProvidersRequest.ProviderInfo info : availableProviders) {
            if (info.providerId().equals(providerId)) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------------------------------
    // Pick windows of the bind flow
    // ---------------------------------------------------------------------------------------

    /** Step 1 of the bind flow, only with 2+ providers: pick the currency mod. */
    private PickerPopup<ListCurrencyProvidersRequest.ProviderInfo> providerPicker(BindingRow row) {
        List<ListCurrencyProvidersRequest.ProviderInfo> providers = List.copyOf(availableProviders);
        return new PickerPopup<>(this, Component.translatable(KEY_PICK_PROVIDER), pickerCancel(),
                Component.translatable(KEY_NO_PROVIDERS), ListCurrencyProvidersRequest.ProviderInfo::displayName,
                // deferred: the picker's own return to this screen is queued first
                provider -> runLater(() -> openAccountPicker(row, provider))) {
            {
                setItems(providers);
            }
        };
    }

    /**
     * Step 2: pick an external account of the provider. Only accounts of the same kind (personal / shared) as this one;
     * the master enforces the same rule in bindExternalAccount.
     */
    private PickerPopup<ExternalAccountRef> accountPicker(ListCurrencyProvidersRequest.ProviderInfo provider,
                                                          boolean bankAccountIsShared,
                                                          java.util.function.Consumer<ExternalAccountRef> onPicked) {
        String shared = "  [" + Component.translatable(KEY_SHARED_BADGE).getString() + "]";
        return new PickerPopup<>(this,
                Component.literal(Component.translatable(KEY_PICK_ACCOUNT).getString() + " (" + provider.displayName() + ")"),
                pickerCancel(), Component.translatable(PREFIX + "no_accounts"),
                ref -> (ref.label().isEmpty() ? ref.accountKey() : ref.label()) + (ref.shared() ? shared : ""),
                ref -> runLater(() -> onPicked.accept(ref))) {
            {
                ListBindableAccountsRequest.sendRequest(provider.providerId(), getThisPlayerUUID())
                        .thenAccept(refs -> runLater(() -> {
                            if (refs == null) fail(Component.translatable(KEY_COULD_NOT_LOAD)); // Issue #95: no answer
                            else setItems(refs.stream().filter(r -> r.shared() == bankAccountIsShared).toList());
                        }));
            }
        };
    }

    private static Component pickerCancel() {
        return Component.literal(QuestionWindow.word("cancel"));
    }
}
