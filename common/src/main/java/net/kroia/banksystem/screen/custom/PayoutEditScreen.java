package net.kroia.banksystem.screen.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.company.AsyncCompanyManager;
import net.kroia.banksystem.banking.company.PayoutSchedule;
import net.kroia.banksystem.screen.uiElements.ItemBalancePickerPopup;
import net.kroia.banksystem.screen.uiElements.PayoutRowWidget;
import net.kroia.banksystem.screen.uiElements.WrappedLabel;
import net.kroia.banksystem.screen.uiElements.SplitPlayerAccountPickerPopup;
import net.kroia.banksystem.screen.util.PayoutCurrencyPrefs;
import net.kroia.banksystem.util.BankSystemGuiElement;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.banksystem.util.TimeFormat;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.elements.base.ListView;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.UUID;

/**
 * Task #45a (v2.1.0) — modal editor for a single {@link PayoutSchedule}.
 * <p>
 * MANAGE-gated via {@code canManage}: when false the edit widgets render read-only
 * (Save + Delete hidden, target picker disabled).
 * <p>
 * Spec A.5/A.6/A.7/A.8/A.9 + B.1/B.2/B.3 (v2.1.0): right-aligned labels, decimal
 * money input, formatted timestamps, typed failure reasons, name-snapshot target
 * display, split player+account target picker, dividend mode toggle, and a
 * currency-item slot next to the amount input.
 */
public class PayoutEditScreen extends BankSystemGuiScreen {

    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".payout_edit_screen.";
    private static final Component TITLE_EDIT = Component.translatable(PREFIX + "title");
    private static final Component TITLE_NEW = Component.translatable(PREFIX + "title_new");
    private static final Component AMOUNT = Component.translatable(PREFIX + "amount");
    private static final Component AMOUNT_TOOLTIP_MONEY = Component.translatable(PREFIX + "amount_tooltip_money");
    private static final Component AMOUNT_TOOLTIP_ITEM = Component.translatable(PREFIX + "amount_tooltip_item");
    private static final Component CURRENCY_TOOLTIP = Component.translatable(PREFIX + "currency_tooltip");
    private static final Component INTERVAL = Component.translatable(PREFIX + "interval");
    private static final Component INTERVAL_1M = Component.translatable(PREFIX + "interval_1m");
    private static final Component INTERVAL_1H = Component.translatable(PREFIX + "interval_1h");
    private static final Component INTERVAL_1D = Component.translatable(PREFIX + "interval_1d");
    private static final Component INTERVAL_CUSTOM = Component.translatable(PREFIX + "interval_custom");
    private static final Component PAUSED = Component.translatable(PREFIX + "paused");
    private static final Component PAUSED_TOOLTIP = Component.translatable(PREFIX + "paused_tooltip");
    private static final Component ONE_TIME = Component.translatable(PREFIX + "one_time");
    private static final Component ONE_TIME_TOOLTIP = Component.translatable(PREFIX + "one_time_tooltip");
    private static final Component EXECUTE_IN = Component.translatable(PREFIX + "execute_in");
    private static final Component EXECUTE_IN_TOOLTIP = Component.translatable(PREFIX + "execute_in_tooltip");
    private static final Component MODE_DIVIDEND = Component.translatable(PREFIX + "mode_dividend");
    private static final Component MODE_DIVIDEND_TOOLTIP = Component.translatable(PREFIX + "mode_dividend_tooltip");
    private static final Component TARGET = Component.translatable(PREFIX + "target");
    private static final Component PICK_TARGET = Component.translatable(PREFIX + "pick_target");
    private static final Component SAVE = Component.translatable(PREFIX + "save");
    private static final Component CANCEL = Component.translatable(PREFIX + "cancel");
    private static final Component DELETE = Component.translatable(PREFIX + "delete");
    private static final Component HISTORY = Component.translatable(PREFIX + "history");
    private static final String TOTAL_PAID_KEY = PREFIX + "total_paid";
    private static final Component STATUS_OK = Component.translatable(PREFIX + "status_ok");
    private static final Component STATUS_INSUFF = Component.translatable(PREFIX + "status_insufficient_funds");
    private static final Component STATUS_TARGET = Component.translatable(PREFIX + "status_target_missing");
    private static final Component STATUS_NO_DEPOSIT = Component.translatable(PREFIX + "status_no_deposit_right");
    private static final Component STATUS_CURRENCY = Component.translatable(PREFIX + "status_currency_missing");
    private static final Component STATUS_PAUSED = Component.translatable(PREFIX + "status_paused");
    private static final Component STATUS_UNKNOWN = Component.translatable(PREFIX + "status_unknown");
    private static final Component STATUS_FROZEN = Component.translatable(PREFIX + "status_account_frozen");
    private static final Component TYPE_CATCH_UP = Component.translatable(PREFIX + "type_catch_up");

    private static final Component INTERVAL_CUSTOM_TOOLTIP = Component.translatable(PREFIX + "interval_custom_tooltip");

    /** 1 real-time minute / 1 Minecraft day (24000 ticks) / 1 real-time hour, shortest first. */
    private static final long[] INTERVAL_PRESETS = { 1200L, 24000L, 72000L };
    /** Ticks per real-time minute (custom interval is entered in minutes). */
    private static final long TICKS_PER_MINUTE = 1200L;

    private final GuiScreen parent;
    private final int companyId;
    private final PayoutSchedule original;
    private final UUID caller;
    private final boolean canManage;
    private final Runnable onDirty;
    /** Unsaved user edits (the {@code onDirty} callback above refreshes the parent list after a save). */
    private boolean dirty = false;

    private UUID targetUUID;
    private String targetName = "";
    private int targetAccountNr = PayoutSchedule.NO_TARGET_ACCOUNT;
    private String targetAccountName = "";
    private short currencyItem = PayoutSchedule.MONEY_CURRENCY;

    private Label titleLabel;
    private CloseButton closeButton;
    private Label customLabel;
    private Label executeInLabel;
    private Label amountLabel;
    private TextBox amountBox;
    private Button currencyButton;
    private ItemView currencyIcon;
    private Label intervalLabel;
    /** REDESIGN 1 (v2.1.0) — 4 radio-style buttons: 1 min | 1 MC day | 1 hour | Custom. */
    private Button[] intervalButtons;
    private int selectedIntervalIdx;
    private TextBox customMinutesBox;
    private CheckBox pausedCheckBox;
    private CheckBox dividendCheckBox;
    private CheckBox oneTimeCheckBox;
    private TextBox executeInBox;
    private Frame timingFrame;
    private Frame targetFrame;
    private Frame historyFrame;
    private Label targetLabel;
    private Button pickTargetButton;
    private Label historyLabel;
    private Label totalPaidLabel;
    private ListView historyListView;
    private Button saveButton;
    private Button cancelButton;
    private Button deleteButton;
    private Label statusLabel;

    public PayoutEditScreen(GuiScreen parent, int companyId, PayoutSchedule schedule,
                            UUID caller, boolean canManage, Runnable onDirty) {
        super(schedule == null ? TITLE_NEW : TITLE_EDIT);
        this.parent = parent;
        this.companyId = companyId;
        this.original = schedule;
        this.caller = caller;
        this.canManage = canManage;
        this.onDirty = onDirty;
        if (schedule != null) {
            this.targetUUID = schedule.getTargetUUID();
            this.targetName = schedule.getTargetPlayerName();
            this.targetAccountNr = schedule.getTargetAccountNr();
            this.targetAccountName = schedule.getTargetAccountName();
            this.currencyItem = schedule.getCurrencyItem();
            if (targetName.isEmpty() && targetUUID != null) this.targetName = truncate(targetUUID);
        } else {
            // New schedule: pre-select the last used currency for this company.
            this.currencyItem = PayoutCurrencyPrefs.get(companyId);
        }
        setupUi();
    }

    private static String truncate(UUID u) {
        String s = u.toString();
        return s.length() > 8 ? s.substring(0, 8) : s;
    }

    private boolean isMoneyCurrency() {
        return currencyItem == PayoutSchedule.MONEY_CURRENCY;
    }

    private void setupUi() {
        titleLabel = new Label(original == null ? TITLE_NEW.getString() : TITLE_EDIT.getString());
        closeButton = new CloseButton(this::onClose);
        amountLabel = new Label(AMOUNT.getString());
        amountLabel.setAlignment(Label.Alignment.RIGHT); // Spec A.5
        amountBox = new TextBox();
        amountBox.setHoverTooltipSupplier(() ->
                (isMoneyCurrency() ? AMOUNT_TOOLTIP_MONEY : AMOUNT_TOOLTIP_ITEM).getString());
        amountBox.setEnabled(canManage);
        amountBox.setOnTextChanged(text -> setDirty(true));

        // Spec B.3 — currency slot next to the amount input.
        currencyButton = new Button("", this::onPickCurrencyClicked);
        currencyButton.setEnabled(canManage);
        currencyButton.setHoverTooltipSupplier(CURRENCY_TOOLTIP::getString);
        currencyIcon = new ItemView();
        currencyIcon.setShowCount(false);
        currencyButton.addChild(currencyIcon);
        // BUG 1 fix (v2.1.0) — fixed-point applies to all currencies (money AND items).
        applyCurrency(currencyItem, original == null ? MoneyFormat.plain(100L * MoneyFormat.SCALE)
                : MoneyFormat.plain(original.getAmount()));

        intervalLabel = new Label(INTERVAL.getString() + ":");
        intervalLabel.setAlignment(Label.Alignment.RIGHT);
        // REDESIGN 1 (v2.1.0) — radio-button row replaces the DropDownMenu.
        int startIdx = 2; // 1h default
        if (original != null) {
            long ticks = original.getIntervalTicks();
            if (ticks == INTERVAL_PRESETS[0]) startIdx = 0;
            else if (ticks == INTERVAL_PRESETS[1]) startIdx = 1;
            else if (ticks == INTERVAL_PRESETS[2]) startIdx = 2;
            else startIdx = 3;
        }
        String[] intervalOptionTexts = {
                INTERVAL_1M.getString(), INTERVAL_1D.getString(),
                INTERVAL_1H.getString(), INTERVAL_CUSTOM.getString()
        };
        intervalButtons = new Button[intervalOptionTexts.length];
        for (int i = 0; i < intervalOptionTexts.length; i++) {
            final int idx = i;
            intervalButtons[i] = new Button(intervalOptionTexts[i], () -> onIntervalSelected(idx));
            intervalButtons[i].setEnabled(canManage);
        }

        // Custom interval is entered in real-time MINUTES (>= 1); stored in ticks.
        customMinutesBox = new TextBox();
        customMinutesBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 9, 0));
        long loadedMinutes = original == null ? 1L
                : Math.max(1L, original.getIntervalTicks() / TICKS_PER_MINUTE);
        customMinutesBox.setText(String.valueOf(loadedMinutes));
        customMinutesBox.setHoverTooltipSupplier(INTERVAL_CUSTOM_TOOLTIP::getString);
        customMinutesBox.setEnabled(canManage);
        customMinutesBox.setOnTextChanged(text -> setDirty(true));
        customLabel = new Label(Component.translatable(PREFIX + "interval_custom_label").getString());
        customLabel.setAlignment(Label.Alignment.RIGHT);
        executeInLabel = new Label(EXECUTE_IN.getString() + ":");
        executeInLabel.setAlignment(Label.Alignment.RIGHT);

        selectedIntervalIdx = startIdx;

        pausedCheckBox = new CheckBox(PAUSED.getString());
        pausedCheckBox.setChecked(original != null && original.isPaused());
        pausedCheckBox.setEnabled(canManage);
        pausedCheckBox.setOnStateChanged(checked -> setDirty(true));
        // Bug batch 3 #3 (v2.1.0) — explain pause semantics on hover. Missed runs
        // are NOT accumulated while paused: PayoutExecutor skips paused schedules
        // via the isPaused() early-continue, and never invokes recordMissedExecution
        // for them (verified in PayoutExecutor.tick loop).
        pausedCheckBox.setHoverTooltipSupplier(PAUSED_TOOLTIP::getString);

        // Spec B.2 — mode toggle. Checked = dividend (split among shareholders); the
        // target picker row is hidden while checked.
        dividendCheckBox = new CheckBox(MODE_DIVIDEND.getString());
        dividendCheckBox.setChecked(original != null && original.getMode() == PayoutSchedule.Mode.DIVIDEND);
        dividendCheckBox.setEnabled(canManage);
        dividendCheckBox.setHoverTooltipSupplier(MODE_DIVIDEND_TOOLTIP::getString);
        dividendCheckBox.setOnStateChanged(checked -> {
            setDirty(true);
            // BS-293: one-time payouts pay one target, so dividend and one-time exclude each other.
            if (checked && oneTimeCheckBox != null) oneTimeCheckBox.setChecked(false);
            applyModeVisibility(checked);
        });

        // Feature C — ONE_TIME mode toggle.
        oneTimeCheckBox = new CheckBox(ONE_TIME.getString());
        oneTimeCheckBox.setChecked(original != null && original.getMode() == PayoutSchedule.Mode.ONE_TIME);
        oneTimeCheckBox.setEnabled(canManage);
        oneTimeCheckBox.setHoverTooltipSupplier(ONE_TIME_TOOLTIP::getString);
        oneTimeCheckBox.setOnStateChanged(checked -> {
            setDirty(true);
            if (checked) dividendCheckBox.setChecked(false); // BS-293
            applyOneTimeModeVisibility(checked);
        });

        // Feature C — delay text box for ONE_TIME mode (entered in real-time minutes).
        executeInBox = new TextBox();
        executeInBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 9, 0));
        executeInBox.setText("1");
        executeInBox.setHoverTooltipSupplier(EXECUTE_IN_TOOLTIP::getString);
        executeInBox.setEnabled(canManage && oneTimeCheckBox.isChecked());
        executeInBox.setOnTextChanged(text -> setDirty(true));

        targetLabel = new Label(targetText());
        targetLabel.setEllipsisEnabled(true);
        // BS-296: the label may show a shortened copy; the tooltip gives the whole target then.
        targetLabel.setHoverTooltipSupplier(() -> targetLabel.getDisplayedText().equals(targetLabel.getText()) ? null : targetLabel.getText());
        pickTargetButton = new Button(PICK_TARGET.getString(), this::onPickTargetClicked);
        pickTargetButton.setEnabled(canManage);
        pickTargetButton.setHoverTooltipSupplier(
                Component.translatable(PREFIX + "pick_target_tooltip")::getString);

        historyLabel = new Label(HISTORY.getString());
        totalPaidLabel = new Label(Component.translatable(TOTAL_PAID_KEY, PayoutRowWidget.amountText(currencyItem, 0)).getString());
        historyListView = new VerticalListView();
        LayoutGrid layout = new LayoutGrid();
        layout.columns = 1;
        layout.spacing = 0;
        layout.padding = 0;
        layout.stretchX = true;
        layout.stretchY = false;
        layout.alignment = GuiElement.Alignment.TOP;
        historyListView.setLayout(layout);

        saveButton = new Button(SAVE.getString(), this::onSaveClicked);
        saveButton.setEnabled(canManage);
        cancelButton = new Button(CANCEL.getString(), this::onClose);
        statusLabel = new WrappedLabel("");
        statusLabel.setTextColor(GuiColors.ERROR_TEXT);
        if (original != null && canManage) {
            deleteButton = new Button(DELETE.getString(), this::onDeleteClicked);
            GuiColors.setButtonColor(deleteButton, GuiColors.DANGER);
        }

        timingFrame = new Frame();
        targetFrame = new Frame();
        historyFrame = new Frame();
        addElement(titleLabel);
        addElement(closeButton);
        addElement(customLabel);
        addElement(executeInLabel);
        addElement(amountLabel);
        addElement(amountBox);
        addElement(currencyButton);
        addElement(timingFrame);
        addElement(intervalLabel);
        for (Button b : intervalButtons) addElement(b);
        addElement(customMinutesBox);
        addElement(pausedCheckBox);
        addElement(targetFrame);
        addElement(dividendCheckBox);
        addElement(oneTimeCheckBox);
        addElement(executeInBox);
        addElement(targetLabel);
        addElement(pickTargetButton);
        addElement(historyFrame);
        addElement(historyLabel);
        addElement(totalPaidLabel);
        addElement(historyListView);
        addElement(saveButton);
        addElement(cancelButton);
        addElement(statusLabel);
        if (deleteButton != null) addElement(deleteButton);

        applyModeVisibility(dividendCheckBox.isChecked());
        applyOneTimeModeVisibility(oneTimeCheckBox.isChecked());
        applyIntervalSelection();

        // Populate total-paid + last-20 history rows best-effort.
        // Bug D fix (v2.1.0) — mutate on render thread; async completion off-thread
        // races GUI init and CMEs during layout iteration.
        if (original != null) {
            AsyncCompanyManager.getHistoryAsync(original.getScheduleId(), 20).thenAccept(out ->
                    //Minecraft.getInstance().tell(() -> { // mc<=1.21.1
                    Minecraft.getInstance().schedule(() -> { // mc>=1.21.2
                        if (out == null) return;
                        totalPaidLabel.setText(Component.translatable(TOTAL_PAID_KEY,
                                PayoutRowWidget.amountText(original.getCurrencyItem(), out.totalPaid())).getString());
                        historyListView.removeChilds();
                        for (AsyncCompanyManager.HistoryRowWire row : out.rows()) {
                            historyListView.addChild(new HistoryRowElement(row));
                        }
                    }));
        }
    }

    /** REDESIGN 1 — radio behavior: exactly one interval button "pressed" at a time. */
    private void onIntervalSelected(int idx) {
        if (!canManage) return;
        selectedIntervalIdx = idx;
        setDirty(true);
        applyIntervalSelection();
    }

    private void applyIntervalSelection() {
        boolean oneTime = oneTimeCheckBox != null && oneTimeCheckBox.isChecked();
        for (int i = 0; i < intervalButtons.length; i++) {
            GuiColors.setButtonColor(intervalButtons[i], i == selectedIntervalIdx ? GuiColors.SELECTED : 0);
            intervalButtons[i].setEnabled(canManage && !oneTime);
        }
        // The custom-minutes TextBox only shows while "Custom" is selected and not ONE_TIME.
        customMinutesBox.setEnabled(canManage && !oneTime && selectedIntervalIdx == intervalButtons.length - 1);
        if (executeInBox != null) executeInBox.setEnabled(canManage && oneTime);
        applyIntervalLabels();
    }

    /** Each minutes box shows its label with it. */
    private void applyIntervalLabels() {
        intervalLabel.setEnabled(oneTimeCheckBox == null || !oneTimeCheckBox.isChecked());
        customLabel.setEnabled(customMinutesBox.isEnabled());
        executeInLabel.setEnabled(executeInBox != null && executeInBox.isEnabled());
    }

    private void applyModeVisibility(boolean dividend) {
        // Hide target row only in dividend mode; ONE_TIME + FIXED still has a target.
        targetLabel.setEnabled(!dividend);
        pickTargetButton.setEnabled(!dividend && canManage);
    }

    private void applyOneTimeModeVisibility(boolean oneTime) {
        // Toggle between preset intervals+custom and the one-time delay box.
        for (Button b : intervalButtons) b.setEnabled(!oneTime && canManage);
        customMinutesBox.setEnabled(!oneTime && canManage && selectedIntervalIdx == intervalButtons.length - 1);
        executeInBox.setEnabled(oneTime && canManage);
        applyIntervalLabels();
        // Re-apply dividend visibility (ONE_TIME always has a target).
        applyModeVisibility(dividendCheckBox.isChecked());
    }

    private String targetText() {
        return TARGET.getString() + ": " + targetDisplay();
    }

    private String targetDisplay() {
        if (targetName.isEmpty()) return "-";
        // Spec A.9 — Player: "<player-name>", Bank: "<bank-account-name>".
        return targetAccountName.isEmpty() ? targetName
                : PayoutRowWidget.playerAndBank(targetName, targetAccountName);
    }

    /** Apply the chosen currency: icon, amount regex (2 decimals for money, integers for items). */
    private void applyCurrency(short newCurrency, String amountText) {
        currencyItem = newCurrency;
        PayoutCurrencyPrefs.set(companyId, newCurrency);
        boolean money = isMoneyCurrency();
        // BUG 1 fix — all currencies use fixed-point with 2 decimals.
        amountBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 2));
        if (amountText != null) amountBox.setText(amountText);
        ItemStack stack;
        if (money) {
            stack = net.kroia.banksystem.minecraft.item.BankSystemItems.MONEY.get().getDefaultInstance();
        } else {
            stack = ItemIDManager.getItemStack(new ItemID(newCurrency));
        }
        currencyIcon.setItemStack(stack);
    }

    private static String statusText(int ordinal) {
        return switch (ordinal) {
            case 0 -> STATUS_OK.getString();
            case 1 -> STATUS_INSUFF.getString();
            case 2 -> STATUS_TARGET.getString();
            case 3 -> STATUS_NO_DEPOSIT.getString();
            case 4 -> STATUS_CURRENCY.getString();
            case 5 -> STATUS_PAUSED.getString();
            case 7 -> STATUS_FROZEN.getString(); // Task #117 (6 = UNKNOWN)
            default -> STATUS_UNKNOWN.getString();
        };
    }

    private static int colorForStatus(int ordinal) {
        return switch (ordinal) {
            case 0 -> GuiColors.SUCCESS_TEXT;
            case 1, 4 -> GuiColors.WARNING_TEXT;
            case 2, 3 -> GuiColors.ERROR_TEXT;
            default -> 0xFFFFFFFF;
        };
    }

    /**
     * Spec A.7/A.8/A.9/B.3 — one history row: item icon (currency), formatted
     * timestamp, amount, snapshot target names, and the typed status text.
     */
    private static class HistoryRowElement extends GuiElement {
        private final ItemView icon;
        private final Label label;

        HistoryRowElement(AsyncCompanyManager.HistoryRowWire row) {
            super();
            setHeight(15);
            boolean money = row.currencyItem() == PayoutSchedule.MONEY_CURRENCY;
            ItemStack stack = money
                    ? net.kroia.banksystem.minecraft.item.BankSystemItems.MONEY.get().getDefaultInstance()
                    : ItemIDManager.getItemStack(new ItemID(row.currencyItem()));
            icon = new ItemView(stack);
            icon.setShowCount(false);
            // BUG 1 fix — fixed-point applies to all currencies.
            String amount = PayoutRowWidget.amountText(row.currencyItem(), row.amount());
            String target = row.targetPlayerName().isEmpty() ? "" :
                    (row.targetAccountName().isEmpty() ? row.targetPlayerName()
                            : PayoutRowWidget.playerAndBank(row.targetPlayerName(), row.targetAccountName()));
            String catchUp = row.typeOrdinal() == 1 ? " [" + TYPE_CATCH_UP.getString() + "]" : "";
            label = new Label(TimeFormat.formatTimestamp(row.time()) + "  " + amount
                    + (target.isEmpty() ? "" : "  " + target)
                    + "  " + statusText(row.statusOrdinal()) + catchUp);
            label.setTextColor(colorForStatus(row.statusOrdinal()));
            label.setEllipsisEnabled(true);
            label.setHoverTooltipSupplier(() -> label.getDisplayedText().equals(label.getText()) ? null : label.getText());
            addChild(icon);
            addChild(label);
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged() {
            icon.setBounds(BankSystemGuiElement.padding, 0, 14, getHeight());
            label.setBounds(icon.getRight() + 2, 0, Math.max(0, getWidth() - icon.getRight() - 2), getHeight());
        }
    }

    private long selectedIntervalTicks() {
        // ONE_TIME: delay is taken from executeInBox (in real-time minutes).
        if (oneTimeCheckBox != null && oneTimeCheckBox.isChecked()) {
            try {
                long minutes = Long.parseLong(executeInBox.getText().trim());
                if (minutes < 1L) return 0L;
                return Math.multiplyExact(minutes, TICKS_PER_MINUTE);
            } catch (NumberFormatException | ArithmeticException e) {
                return 0L;
            }
        }
        int idx = selectedIntervalIdx;
        if (idx >= 0 && idx < INTERVAL_PRESETS.length) return INTERVAL_PRESETS[idx];
        try {
            // Custom is entered in real-time minutes (min 1); storage stays in ticks.
            long minutes = Long.parseLong(customMinutesBox.getText().trim());
            if (minutes < 1L) return 0L;
            return Math.multiplyExact(minutes, TICKS_PER_MINUTE);
        } catch (NumberFormatException | ArithmeticException e) {
            return 0L;
        }
    }

    /** BUG 1 fix (v2.1.0) — fixed-point applies to all currencies (money AND items). */
    private long parsedAmount() {
        return MoneyFormat.parseToRaw(amountBox.getText());
    }

    private void onPickTargetClicked() {
        if (!canManage || dividendCheckBox.isChecked()) return;
        // Spec B.1 — split player + account picker (accounts with DEPOSIT right).
        // Deferred swap (switchScreen) — setScreen inside a click callback CMEs.
        switchScreen(new SplitPlayerAccountPickerPopup(this, companyId, caller,
                (playerUUID, playerName, accountId, accountName) -> {
                    targetUUID = playerUUID;
                    targetName = playerName;
                    targetAccountNr = accountId;
                    targetAccountName = accountName;
                    setDirty(true);
                    targetLabel.setText(targetText());
                }));
    }

    private void onPickCurrencyClicked() {
        if (!canManage) return;
        switchScreen(new ItemBalancePickerPopup(this, companyId, caller,
                picked -> {
                    applyCurrency(picked, null);
                    setDirty(true);
                }));
    }

    private void onSaveClicked() {
        if (!canManage || !saveButton.isClickable()) return;
        long amount = parsedAmount();
        if (amount <= 0L) {
            showError("gui.banksystem.pay_missed_popup.result_invalid");
            return;
        }
        long intervalTicks = selectedIntervalTicks();
        if (intervalTicks <= 0L) {
            showError(PREFIX + "result_invalid_interval");
            return;
        }
        boolean dividend = dividendCheckBox.isChecked();
        boolean oneTime = oneTimeCheckBox.isChecked();
        // ONE_TIME schedules must not be paused (they self-delete after one run).
        boolean paused = !oneTime && pausedCheckBox.isChecked();
        PayoutSchedule.Mode modeEnum = oneTime ? PayoutSchedule.Mode.ONE_TIME
                : (dividend ? PayoutSchedule.Mode.DIVIDEND : PayoutSchedule.Mode.FIXED_PAYOUT);
        byte mode = (byte) modeEnum.ordinal();
        UUID target = dividend ? null : targetUUID;
        int accountNr = dividend ? PayoutSchedule.NO_TARGET_ACCOUNT : targetAccountNr;
        if (modeEnum != PayoutSchedule.Mode.DIVIDEND && target == null) { // BS-293: the server refuses it too
            showError(PREFIX + "result_no_target");
            return;
        }

        // The editor closes only when the server confirmed; callbacks hop to the client thread.
        setBusy(true);
        if (original == null) {
            AsyncCompanyManager.createPayoutAsync(companyId, target, amount, intervalTicks, 0L, caller,
                            accountNr, mode, currencyItem)
                    .exceptionally(t -> null)
                    .thenAccept(out -> Minecraft.getInstance().execute(() -> {
                        if (out == null || out.resultCode() != AsyncCompanyManager.CODE_OK) {
                            showFailure(out == null ? null : out.resultCode());
                        } else if (paused && out.scheduleId() != 0L) {
                            pauseThenClose(out.scheduleId(), true, false);
                        } else {
                            saved();
                        }
                    }));
        } else {
            AsyncCompanyManager.updatePayoutAsync(companyId, original.getScheduleId(), amount, intervalTicks,
                            caller, target, accountNr, mode, currencyItem)
                    .exceptionally(t -> null)
                    .thenAccept(out -> Minecraft.getInstance().execute(() -> {
                        if (out == null || out.resultCode() != AsyncCompanyManager.CODE_OK) {
                            showFailure(out == null ? null : out.resultCode());
                        } else if (paused != original.isPaused()) {
                            pauseThenClose(original.getScheduleId(), paused, true);
                        } else {
                            saved();
                        }
                    }));
        }
    }

    /** The payout is stored; now (un)pause it. A new payout must not be saved twice, so no retry for it. */
    private void pauseThenClose(long scheduleId, boolean paused, boolean retry) {
        AsyncCompanyManager.pausePayoutAsync(companyId, scheduleId, paused, caller)
                .exceptionally(t -> null)
                .thenAccept(out -> Minecraft.getInstance().execute(() -> {
                    if (out != null && out.resultCode() == AsyncCompanyManager.CODE_OK) {
                        saved();
                        return;
                    }
                    setBusy(!retry); // busy clears the status line, so the message comes after it
                    if (!retry) setDirty(false); // stored already: closing must not offer to save it again
                    showError(PREFIX + "result_not_paused");
                    if (onDirty != null) onDirty.run();
                }));
    }

    private void setDirty(boolean unsaved) {
        dirty = unsaved;
        if (saveButton != null) GuiColors.setButtonColor(saveButton, unsaved ? GuiColors.UNSAVED : 0);
    }

    private void saved() {
        setDirty(false);
        if (onDirty != null) onDirty.run();
        closeToParent();
    }

    /** Save and Delete are grayed out while the server has not answered. */
    private void setBusy(boolean busy) {
        saveButton.setClickable(!busy);
        if (deleteButton != null) deleteButton.setClickable(!busy);
        if (busy) statusLabel.setText("");
    }

    private void showError(String key) {
        statusLabel.setText(Component.translatable(key).getString());
    }

    /** {@code code} null = no answer: the change may have been stored, so Save and Delete stay off. */
    private void showFailure(Integer code) {
        if (code == null) {
            showError(PREFIX + "result_no_answer");
            return;
        }
        setBusy(false);
        showError(switch (code) {
            case AsyncCompanyManager.CODE_NO_PERMISSION -> "gui.banksystem.pay_dividend_screen.result_no_permission";
            case AsyncCompanyManager.CODE_NOT_FOUND -> "gui.banksystem.pay_dividend_screen.result_not_found";
            case AsyncCompanyManager.CODE_SCHEDULE_MISSING -> PREFIX + "result_schedule_missing";
            case AsyncCompanyManager.CODE_SHARES_UNDER_REVIEW -> "gui.banksystem.company_shares_under_review";
            case AsyncCompanyManager.CODE_UNTRUSTED_SLAVE -> PREFIX + "result_untrusted";
            default -> PREFIX + "result_refused";
        });
    }

    private void onDeleteClicked() {
        if (!canManage || original == null || !deleteButton.isClickable()) return;
        switchScreen(new QuestionScreen(this, Component.translatable(PREFIX + "delete_question_title").getString(),
                Component.translatable(PREFIX + "delete_question", targetDisplay(), MoneyFormat.format(original.getAmount())).getString(),
                DELETE.getString(), this::delete).danger());
    }

    private void delete() {
        setBusy(true);
        AsyncCompanyManager.deletePayoutAsync(companyId, original.getScheduleId(), caller)
                .exceptionally(t -> null)
                .thenAccept(out -> Minecraft.getInstance().execute(() -> {
                    if (out != null && out.resultCode() == AsyncCompanyManager.CODE_OK) saved();
                    else showFailure(out == null ? null : out.resultCode());
                }));
    }

    /**
     * BUG 1 fix (v2.1.0) — always defer the screen swap via {@link #switchScreen}.
     * The previous direct {@code minecraft.setScreen(parent)} crashed with a
     * ConcurrentModificationException when invoked from inside a click callback
     * (ModUtilities GuiElement.init was still iterating the child list).
     */
    private void closeToParent() {
        if (parent != null) {
            switchScreen(parent);
        } else {
            switchScreen(null);
        }
    }

    @Override
    public void onClose() {
        if (dirty) {
            // Save closes itself once the server answered; invalid input keeps the editor open.
            QuestionScreen question = QuestionScreen.unsavedChanges(this, () -> { dirty = false; closeToParent(); }, this::onSaveClicked);
            // Save is off after a partly stored or unanswered request; the status line says why
            if (!saveButton.isClickable()) question.disableAction(statusLabel.getText());
            switchScreen(question);
            return;
        }
        closeToParent();
    }

    @Override
    protected void updateLayout(Gui gui) {
        int spacing = 5;
        int padding = 5;
        int width = getWidth() - 2 * padding;
        if (titleLabel == null) return;

        // A window too low for the history below the other rows: the rows move together so that one entry fits.
        boolean compact = getHeight() < 300;
        int rowStep = compact ? 21 : 25;
        int y = padding;
        int col = width / 2;
        // Title (1/4 width) shares the row with the amount label + textbox + currency button.
        int titleW = Math.max(width / 4, titleLabel.getTextWidth(titleLabel.getText()) + 2 + spacing);
        int amountLabelW = Math.max(col - titleW - spacing, amountLabel.getTextWidth(amountLabel.getText()) + 2);
        int boxX = Math.max(padding + col, padding + titleW + amountLabelW + spacing);
        titleLabel.setBounds(padding, y, titleW - spacing, 20);
        amountLabel.setBounds(padding + titleW, y, amountLabelW, 20);
        // the close button takes the right end of this row
        closeButton.setBounds(getWidth() - padding - 20, y, 20, 20);
        int amountRight = closeButton.getLeft() - spacing;
        amountBox.setBounds(boxX, y, amountRight - 24 - boxX, 20);
        currencyButton.setBounds(amountRight - 22, y, 22, 20);
        currencyIcon.setBounds(3, 2, 16, 16);
        y += compact ? 24 : 25;

        int fp = 3; // frame inner padding
        int frameY = y - fp;

        // Row A: oneTimeCheckBox (left ~35%) | intervalLabel (narrow) | radio buttons (remaining)
        int oneTimeW = width * 35 / 100;
        int intervalLabelW = col / 3;  // ~1/6 of total width
        oneTimeCheckBox.setBounds(padding + fp, y, oneTimeW - fp - spacing, 20);
        intervalLabel.setBounds(padding + fp + oneTimeW - fp, y, intervalLabelW, 20);
        // Radio buttons start after the interval label:
        int radioStart = padding + fp + oneTimeW + intervalLabelW + spacing;
        int radioAvail = (padding + width - fp) - radioStart;
        int gapTotal = 3 * 2;
        int buttonTotal = radioAvail - gapTotal;
        float[] radioWeights = { 0.9f, 1.4f, 0.9f, 0.8f };
        int[] radioWs = new int[intervalButtons.length];
        int consumed = 0;
        int rowAY = y;
        for (int i = 0; i < intervalButtons.length - 1; i++) {
            radioWs[i] = Math.round(buttonTotal * radioWeights[i] / 4.0f);
            consumed += radioWs[i];
        }
        radioWs[intervalButtons.length - 1] = buttonTotal - consumed;
        // A button too narrow for its text: all four get their own line across the frame.
        for (int i = 0; i < intervalButtons.length; i++) {
            if (radioWs[i] >= intervalButtons[i].getTextWidth(intervalButtons[i].getText()) + 4) continue;
            y += rowStep;
            radioStart = padding + fp;
            buttonTotal = width - 2 * fp - gapTotal;
            consumed = 0;
            for (int j = 0; j < intervalButtons.length - 1; j++) {
                radioWs[j] = Math.round(buttonTotal * radioWeights[j] / 4.0f);
                consumed += radioWs[j];
            }
            radioWs[intervalButtons.length - 1] = buttonTotal - consumed;
            break;
        }
        int rx = radioStart;
        for (int i = 0; i < intervalButtons.length; i++) {
            intervalButtons[i].setBounds(rx, y, radioWs[i], 20);
            rx += radioWs[i] + 2;
        }
        boolean ownRadioRow = y > rowAY;
        y += rowStep;

        // Row B: label (left half) and box (right half); the one-time pair and the custom pair overlap.
        customLabel.setBounds(padding + fp, y, col - spacing - fp, 20);
        executeInLabel.setBounds(padding + fp, y, col - spacing - fp, 20);
        customMinutesBox.setBounds(padding + col, y, col - spacing - fp, 20);
        executeInBox.setBounds(padding + col, y, col - spacing - fp, 20);

        // Row C: pausedCheckBox (1/4 width inside frame); in a low window it takes the place the interval buttons left
        int pausedW = (width - fp * 2) / 4;
        if (compact && ownRadioRow) {
            pausedCheckBox.setBounds(padding + width - fp - pausedW, rowAY, pausedW, 20);
        } else {
            y += rowStep;
            pausedCheckBox.setBounds(padding + fp, y, pausedW, 20);
        }
        int rowCBottom = y + 20;  // actual pixel bottom of the last row
        y += compact ? 20 : 25;

        // Frame covers rows A–C with equal fp padding top and bottom.
        timingFrame.setBounds(padding, frameY, width, rowCBottom - frameY + fp);
        y += fp + spacing;

        // dividendCheckBox + target row inside targetFrame.
        int dividendCheckBoxY = y;
        int dividendW = Math.max(width / 2, dividendCheckBox.getTextWidth(dividendCheckBox.getText()) + 28);
        dividendCheckBox.setBounds(padding + fp, y, Math.min(width - 2 * fp, dividendW), 20);
        y += rowStep;

        // BS-296: the button fits its text at the row's right end; the label gets the rest of the row.
        int pickW = Math.min(col - spacing, pickTargetButton.getTextWidth(pickTargetButton.getText()) + 20);
        int pickX = padding + width - spacing - pickW;
        pickTargetButton.setBounds(pickX, y, pickW, 20);
        targetLabel.setBounds(padding + fp, y, pickX - spacing - padding - fp, 20);
        y += compact ? 20 : 25;

        targetFrame.setBounds(padding, dividendCheckBoxY - fp, width, y - (dividendCheckBoxY - fp) + fp);

        // Clear gap so history frame does not touch target frame.
        y += compact ? 8 : spacing * 2;

        int historyY = y;
        historyLabel.setBounds(padding + fp, y, col - spacing - fp, 20);
        totalPaidLabel.setBounds(padding + col, y, col - spacing, 20);
        y += compact ? 20 : 25;

        // History frame ends just above the button row (buttons at getHeight()-25).
        int btnAreaTop = getHeight() - 25 - 22; // status line above the buttons
        int historyFrameBottom = btnAreaTop - (compact ? 1 : spacing);
        int listHeight = Math.max(0, historyFrameBottom - y);
        historyListView.setBounds(padding, y, width, listHeight);
        historyFrame.setBounds(padding, historyY - fp, width, historyFrameBottom - (historyY - fp));

        statusLabel.setBounds(padding, getHeight() - 25 - 22, width, 20);
        int btnW = (width - 2 * spacing) / 3;
        saveButton.setBounds(padding, getHeight() - 25, btnW, 20);
        cancelButton.setBounds(padding + btnW + spacing, getHeight() - 25, btnW, 20);
        if (deleteButton != null) {
            deleteButton.setBounds(padding + 2 * (btnW + spacing), getHeight() - 25, btnW, 20);
        }
    }
}
