package net.kroia.banksystem.screen.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModSettings;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.banking.clientdata.BankData;
import net.kroia.banksystem.banking.payment.PaymentResult;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.networking.BankSystemNetworking;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.banksystem.networking.general.PaymentRequest.Op;
import net.kroia.banksystem.screen.uiElements.AccountBrowserPopup;
import net.kroia.banksystem.screen.uiElements.BankAccountManagementItem;
import net.kroia.banksystem.screen.uiElements.CompanyPickerPopup;
import net.kroia.banksystem.screen.uiElements.PlayerPickerPopup;
import net.kroia.banksystem.util.BankSystemGuiElement;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.banksystem.util.BankSystemTextMessages;
import net.kroia.banksystem.util.ItemDisplayName;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.banksystem.util.TimeFormat;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TabElement;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.modutilities.gui.screens.ItemSelectionScreen;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * BS-329 P4: the Transfers screen of one account. Four tabs (BS-337: MU TabElement): "New transfer" (one-time transfer or
 * standing order), "Standing orders", "Queue" (payments waiting for this account to accept, and this account's own
 * waiting payments to cancel) and "History". Everything goes through {@link PaymentRequest}; the server decides
 * (permissions, frozen, queue limit), the screen shows the {@link PaymentResult} text and reloads.
 */
public class TransfersScreen extends BankSystemGuiScreen {
    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".transfers_screen.";
    private static final String PAYOUT_PREFIX = "gui." + BankSystemMod.MOD_ID + ".payout_edit_screen.";
    private static final Component TITLE = Component.translatable(PREFIX + "title");

    private static final long TICKS_PER_MINUTE = 1200L;
    private static final long[] INTERVAL_PRESETS = {1200L, 24000L, 72000L}; // shortest first; a Minecraft day is 20 min
    private static final int DEFAULT_INTERVAL = 2; // 1 hour
    private static final int HISTORY_PAGE = 20;

    private static String t(String key) {
        return Component.translatable(PREFIX + key).getString();
    }

    private static Label loadingLabel() {
        return new Label(Component.translatable("gui." + BankSystemMod.MOD_ID + ".loading").getString());
    }

    private final GuiScreen parent;
    private final int accountNr;
    private boolean open = true;
    private BankAccountData accountData;

    // chrome
    private final Label titleLabel = new Label(TITLE.getString());
    private final CloseButton closeButton = new CloseButton(this::onClose);
    /** BS-337: MU's tab widget; tab order new transfer, queue, history, standing orders. */
    private final TabElement tabs = new TabElement();
    private final Frame[] tabFrames = {new Frame(), new Frame(), new Frame(), new Frame()};
    private final Label statusLabel = new Label("");

    // tab 0: new transfer, laid out as numbered steps (BS-337: the three receiver choices are alternatives)
    private final Label stepTargetLabel = new Label(t("step_target"));
    private final Label orLabel1 = new Label(t("or"));
    private final Label orLabel2 = new Label(t("or"));
    private final Label stepItemLabel = new Label(t("step_item"));
    private final Label stepRepeatLabel = new Label(t("step_repeat"));
    private final Label targetLabel = new Label("");
    private final Button pickPlayerButton = new Button(t("pick_player"), this::onPickPlayer);
    private final Button pickCompanyButton = new Button(t("pick_company"), this::onPickCompany);
    private final TextBox lookupBox = new TextBox();
    private final Button lookupButton = new Button(t("lookup"), this::onLookup);
    private final Button browseButton = new Button(t("browse"), this::onBrowse);
    private final Button itemButton = new Button("", this::onPickItem);
    private final ItemView itemIcon = new ItemView();
    private final TextBox amountBox = new TextBox();
    private final CheckBox repeatCheckBox = new CheckBox(t("repeat"));
    private final Button[] intervalButtons = new Button[4];
    private final TextBox customMinutesBox = new TextBox();
    private final CheckBox foreverCheckBox = new CheckBox(t("forever"));
    private final TextBox runsBox = new TextBox();
    private final Label everyLabel = new Label(t("every"));
    private final Label minutesLabel = new Label(t("minutes"));
    private final Label runsLabel = new Label(t("runs"));
    private final Button submitButton = new Button("", this::onSubmit);
    private final Button cancelEditButton = new Button(t("cancel_edit"), this::clearForm);
    private final Label ordersLabel = new Label(t("orders"));
    private final VerticalListView ordersList = newList();

    // tab 1: queue
    private final Label incomingLabel = new Label(t("incoming"));
    private final VerticalListView incomingList = newList();
    private final Label outgoingLabel = new Label(t("outgoing"));
    private final VerticalListView outgoingList = newList();

    // tab 2: history
    private final VerticalListView historyList = newList();
    private final Button moreHistoryButton = new Button(t("more"), this::loadMoreHistory);

    // form state
    private int targetNr = 0;
    private String targetName = "";
    private ItemID item = null;
    private String itemTooltip = "";
    private int intervalIdx = DEFAULT_INTERVAL;
    private long editOrderId = 0;
    private int historyLoaded = 0;
    /** Bumped whenever the history list is reset; a HISTORY answer of an older generation is dropped. */
    private int historyGen = 0;
    /** Edit mode: the order's own interval, kept unless the interval choice or the minutes field changes. */
    private long editOrigTicks = 0;
    private int editOrigIdx = -1;
    private String editOrigMinutes = "";
    /** The form as the edited order filled it; a difference asks before the screen closes. */
    private List<Object> editBaseline = null;
    /** Tab seen by the last {@link #tick()}, to notice a switch. */
    private int shownTab = 0;
    /** Counts ticks up to {@link #AUTO_REFRESH_TICKS}. */
    private int refreshTicks = 0;
    private boolean listRefreshing = false;
    private boolean historyRefreshing = false;
    /** Last shown queue / orders / first history page; an unchanged answer leaves the lists (and their scroll) alone. */
    private List<PaymentRequest.Order> shownOrders = null;
    private List<PaymentRequest.Queued> shownIncoming = null;
    private List<PaymentRequest.Queued> shownOutgoing = null;
    private List<PaymentRequest.HistoryRow> shownHistory = null;

    private static VerticalListView newList() {
        VerticalListView v = new VerticalListView();
        LayoutGrid l = new LayoutGrid();
        l.columns = 1; l.spacing = 1; l.padding = 0;
        l.stretchX = true; l.stretchY = false;
        l.alignment = GuiElement.Alignment.TOP;
        v.setLayout(l);
        return v;
    }

    public TransfersScreen(GuiScreen parent, int accountNr) {
        super(TITLE);
        this.parent = parent;
        this.accountNr = accountNr;
        closeButton.setBackgroundColor(0xFFf55a42);
        closeButton.setHoverColor(0xFFe03d24);
        closeButton.setPressedColor(0xFFde2b10);
        closeButton.setOutlineColor(0xFFde2510);

        String[] tabNames = {t("tab_new"), t("tab_queue"), t("tab_history"), t("orders_tab")};
        String[] tabTips = {"tab_new_tooltip", "tab_queue_tooltip", "tab_history_tooltip", "orders_tab_tooltip"};
        for (int i = 0; i < 4; i++) tabs.addTab(tabNames[i], tabFrames[i]);
        tabs.setTitleElementHoverTooltipSupplier(i -> i >= 0 && i < tabTips.length ? t(tabTips[i]) : null);
        addElement(tabs);
        addElement(titleLabel);
        addElement(closeButton);
        addElement(statusLabel);

        // ids for the GUI test (TransfersGuiTests)
        targetLabel.setId("transfers_target");
        statusLabel.setId("transfers_status");
        lookupBox.setId("transfers_lookup");
        browseButton.setId("transfers_browse");
        pickPlayerButton.setId("transfers_pick_player");
        pickCompanyButton.setId("transfers_pick_company");
        itemButton.setId("transfers_item");
        amountBox.setId("transfers_amount");
        submitButton.setId("transfers_submit");
        ordersList.setId("transfers_orders");
        lookupBox.setMaxChars(PaymentRequest.MAX_RESOLVE_TEXT);
        lookupBox.setHoverTooltipSupplier(() -> t("lookup_tooltip"));
        itemButton.addChild(itemIcon);
        itemButton.setHoverTooltipSupplier(() -> itemTooltip);
        itemIcon.setHoverTooltipSupplier(() -> itemTooltip);
        itemIcon.setShowCount(false);
        amountBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 2));
        amountBox.setText("1.00");
        amountBox.setHoverTooltipSupplier(() -> t("amount_tooltip"));
        repeatCheckBox.setHoverTooltipSupplier(() -> t("repeat_tooltip"));
        repeatCheckBox.setOnStateChanged(c -> applyRepeatState());
        String[] intervalNames = {Component.translatable(PAYOUT_PREFIX + "interval_1m").getString(),
                Component.translatable(PAYOUT_PREFIX + "interval_1d").getString(),
                Component.translatable(PAYOUT_PREFIX + "interval_1h").getString(),
                Component.translatable(PAYOUT_PREFIX + "interval_custom").getString()};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            intervalButtons[i] = new Button(intervalNames[i], () -> { intervalIdx = idx; applyRepeatState(); });
        }
        customMinutesBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 9, 0));
        customMinutesBox.setText("1");
        customMinutesBox.setHoverTooltipSupplier(() ->
                Component.translatable(PAYOUT_PREFIX + "interval_custom_tooltip").getString());
        foreverCheckBox.setChecked(true);
        foreverCheckBox.setOnStateChanged(c -> applyRepeatState());
        runsBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 6, 0));
        runsBox.setText("10");
        runsBox.setHoverTooltipSupplier(() -> t("runs_tooltip"));
        foreverCheckBox.setHoverTooltipSupplier(() -> t("forever_tooltip"));
        ordersLabel.setHoverTooltipSupplier(() -> t("orders_tooltip"));

        Frame f = tabFrames[0];
        for (GuiElement e : new GuiElement[]{stepTargetLabel, orLabel1, orLabel2, stepItemLabel, stepRepeatLabel, targetLabel, pickPlayerButton, pickCompanyButton, lookupBox, lookupButton, browseButton,
                itemButton, amountBox, repeatCheckBox, customMinutesBox, foreverCheckBox, runsBox, everyLabel, minutesLabel, runsLabel, submitButton,
                cancelEditButton})
            f.addChild(e);
        for (Button b : intervalButtons) f.addChild(b);
        for (GuiElement e : new GuiElement[]{incomingLabel, incomingList, outgoingLabel, outgoingList})
            tabFrames[1].addChild(e);
        tabFrames[3].addChild(ordersLabel);
        tabFrames[3].addChild(ordersList); // BS-329: own tab, the form leaves it no room on tab 0
        tabFrames[2].addChild(historyList);
        tabFrames[2].addChild(moreHistoryButton);
        for (VerticalListView list : new VerticalListView[]{ordersList, incomingList, outgoingList})
            list.addChild(loadingLabel());

        resetEdit();
        reload();
    }

    // ---- state -------------------------------------------------------------------------------------------------

    /** The history loads its first page when its tab is first shown. */
    @Override
    public void tick() {
        super.tick();
        int sel = tabs.getSelectedTab();
        if (sel != shownTab) {
            shownTab = sel;
            if (sel == 2 && historyLoaded == 0) loadMoreHistory();
        }
        if (++refreshTicks >= AUTO_REFRESH_TICKS) {
            refreshTicks = 0;
            autoRefresh();
        }
    }

    /**
     * Polls the queue and standing orders, and the history while its tab shows only the first page (a longer list
     * keeps its loaded pages and scroll position). No stream pushes this data. One request of each kind in flight.
     */
    private void autoRefresh() {
        if (!listRefreshing) {
            listRefreshing = true;
            BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(PaymentRequest.Input.of(Op.LIST, accountNr))
                    .whenComplete((out, ex) -> runLater(() -> {
                        listRefreshing = false;
                        if (!open || ex != null || out == null || out.result() != PaymentResult.OK) return;
                        if (!out.orders().equals(shownOrders)) fillOrders(out.orders());
                        if (!out.incoming().equals(shownIncoming) || !out.outgoing().equals(shownOutgoing))
                            fillQueue(out.incoming(), out.outgoing());
                    }));
        }
        if (shownTab == 2 && !historyRefreshing && historyLoaded <= HISTORY_PAGE) {
            historyRefreshing = true;
            int gen = historyGen;
            BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(
                            input(Op.HISTORY, accountNr, 0, 0, null, 0, 0, 0, false, "", 0, HISTORY_PAGE))
                    .whenComplete((out, ex) -> runLater(() -> {
                        historyRefreshing = false;
                        // a page request or reset since the poll started makes this answer stale
                        if (!open || ex != null || out == null || out.result() != PaymentResult.OK
                                || gen != historyGen || historyLoaded > HISTORY_PAGE) return;
                        if (out.history().equals(shownHistory)) return;
                        historyList.removeChilds();
                        showHistoryPage(out, 0);
                    }));
        }
    }

    private void applyRepeatState() {
        boolean repeat = repeatCheckBox.isChecked();
        for (int i = 0; i < 4; i++) {
            intervalButtons[i].setEnabled(repeat);
            setButtonColor(intervalButtons[i], i == intervalIdx ? GuiColors.SELECTED : 0);
        }
        boolean custom = repeat && intervalIdx == 3;
        everyLabel.setEnabled(custom);
        customMinutesBox.setEnabled(custom);
        minutesLabel.setEnabled(custom);
        foreverCheckBox.setEnabled(repeat);
        boolean counted = repeat && !foreverCheckBox.isChecked();
        runsLabel.setEnabled(counted);
        runsBox.setEnabled(counted);
        submitButton.setLabel(editOrderId != 0 ? t("save_order") : repeat ? t("create_order") : t("send"));
        cancelEditButton.setEnabled(editOrderId != 0);
        repeatCheckBox.setCheckable(editOrderId == 0); // an order stays an order
    }

    private void resetEdit() {
        editOrderId = 0;
        applyRepeatState();
    }

    /** After a payment or order went through: the next one starts from an empty form (the item stays chosen). */
    private void clearForm() {
        setTarget(0, "");
        lookupBox.setText("");
        amountBox.setText("1.00");
        repeatCheckBox.setChecked(false);
        intervalIdx = DEFAULT_INTERVAL;
        customMinutesBox.setText("1");
        foreverCheckBox.setChecked(true);
        runsBox.setText("10");
        resetEdit();
    }

    private List<Object> formState() {
        return List.of(targetNr, amountBox.getText(), String.valueOf(item), intervalIdx, customMinutesBox.getText(),
                foreverCheckBox.isChecked(), runsBox.getText());
    }

    /** A standing order being set up or changed (a one-time transfer is not "saved", so it is not asked about). */
    private boolean unsavedOrder() {
        return editOrderId != 0 ? !formState().equals(editBaseline) : repeatCheckBox.isChecked() && targetNr != 0;
    }

    /** The chosen item (the GUI test waits for it). */
    public ItemID getItem() {
        return item;
    }

    private void setTarget(int nr, String name) {
        targetNr = nr;
        targetName = name;
        targetLabel.setText(nr == 0 ? t("no_target") : t("target") + ": " + name + " (#" + nr + ")");
    }

    private void setItem(ItemID id) {
        item = id;
        itemIcon.setItemStack(id == null ? ItemStack.EMPTY : id.getStack());
        itemTooltip = id == null ? t("pick_item") : ItemDisplayName.of(id);
    }

    /** Shows the server's answer: success text, or the refusal text of the payment result. */
    private void showResult(PaymentResult r, String receiver, long amount, ItemID id) {
        String text = switch (r) {
            case OK -> t("done");
            case PAID -> t("paid");
            default -> BankSystemTextMessages.getPaymentResultMessage(r, receiver, BankAccountManagementItem.formatAmount(id, amount),
                    ItemDisplayName.of(id));
        };
        statusLabel.setText(text);
        statusLabel.setTextColor(r.isSuccess() ? GuiColors.SUCCESS_TEXT : GuiColors.ERROR_TEXT);
    }

    private void showError(PaymentResult r) {
        showResult(r, targetName, 0, item);
    }

    private void showNoAnswer() {
        statusLabel.setText(Component.translatable("gui." + BankSystemMod.MOD_ID + ".request.no_answer").getString());
        statusLabel.setTextColor(GuiColors.ERROR_TEXT);
    }

    // ---- requests ----------------------------------------------------------------------------------------------

    private static PaymentRequest.Input input(Op op, int account, int target, long id, ItemID item, long amount,
                                              long interval, int runs, boolean flag, String text, int offset, int limit) {
        return new PaymentRequest.Input(op, account, target, id, item == null ? ItemID.INVALID_ID : item, amount,
                interval, runs, flag, text, offset, limit);
    }

    /** Sends one mutation, shows its result and reloads the lists. */
    private void act(PaymentRequest.Input in, String receiver) {
        act(in, receiver, () -> {});
    }

    /** As {@link #act(PaymentRequest.Input, String)}, then runs {@code onOk} if the server did it. */
    private void act(PaymentRequest.Input in, String receiver, Runnable onOk) {
        BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(in).whenComplete((out, ex) -> runLater(() -> {
            if (!open) return;
            if (ex != null || out == null) { // timeout or lost link: the payment may still have gone through
                showNoAnswer();
                return;
            }
            showResult(out.result(), receiver, in.amount(), in.item());
            reload();
            if (out.result().isSuccess()) onOk.run();
        }));
    }

    /** Reloads the account (items), its queues and orders; the history restarts when its tab is open. */
    private void reload() {
        getBankManager().getBankAccountDataAsync(accountNr).thenAccept(data -> runLater(() -> {
            if (!open || data == null) return;
            accountData = data;
            titleLabel.setText(TITLE.getString() + " - " + data.accountName + " (#" + accountNr + ")");
            if (item == null || !data.bankData.containsKey(item))
                setItem(data.bankData.containsKey(MoneyItem.getItemID()) ? MoneyItem.getItemID()
                        : data.bankData.keySet().stream().findFirst().orElse(null));
        }));
        BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(PaymentRequest.Input.of(Op.LIST, accountNr))
                .whenComplete((out, ex) -> runLater(() -> {
                    if (!open) return;
                    if (ex != null || out == null || out.result() != PaymentResult.OK) {
                        if (ex != null || out == null) showNoAnswer();
                        else showError(out.result());
                        if (shownOrders == null) // nothing to show: no "Loading..." for ever
                            for (VerticalListView list : new VerticalListView[]{ordersList, incomingList, outgoingList})
                                list.removeChilds();
                        return;
                    }
                    fillOrders(out.orders());
                    fillQueue(out.incoming(), out.outgoing());
                }));
        historyList.removeChilds();
        shownHistory = null;
        historyLoaded = 0;
        historyGen++;
        if (tabs.getSelectedTab() == 2) loadMoreHistory();
    }

    private void fillOrders(List<PaymentRequest.Order> orders) {
        shownOrders = orders;
        ordersList.removeChilds();
        for (PaymentRequest.Order o : orders) {
            String runs = o.remainingRuns() < 0 ? t("forever") : t("runs_left") + " " + o.remainingRuns();
            String target = o.targetName() + " (#" + o.targetAccount() + ")";
            String text = "  " + BankAccountManagementItem.formatAmount(o.item(), o.amount()) + " "
                    + ItemDisplayName.of(o.item()) + "  / " + TimeFormat.formatTickDuration(o.intervalTicks()) + "  " + runs
                    + (o.paused() ? "  [" + t("paused") + "]" : "")
                    + (o.missedCount() > 0 ? "  " + t("missed") + " " + o.missedCount() : "");
            ordersList.addChild(new Row(o.item(), target, text,
                    new Button(t("edit"), () -> startEdit(o)),
                    new Button(o.paused() ? t("resume") : t("pause"), () ->
                            act(input(Op.PAUSE_ORDER, accountNr, 0, o.id(), null, 0, 0, 0, !o.paused(), "", 0, 0), o.targetName())),
                    new Button(t("delete"), () -> askDelete(o))));
        }
        if (orders.isEmpty()) ordersList.addChild(new Label(t("no_orders")));
        updateLayout(getGui());
    }

    private void askDelete(PaymentRequest.Order o) {
        switchScreen(new QuestionScreen(this, t("delete_title"),
                Component.translatable(PREFIX + "delete_message", BankAccountManagementItem.formatAmount(o.item(), o.amount()),
                        ItemDisplayName.of(o.item()), o.targetName(), o.targetAccount()).getString(),
                t("delete"),
                () -> act(input(Op.DELETE_ORDER, accountNr, 0, o.id(), null, 0, 0, 0, false, "", 0, 0), o.targetName(),
                        () -> { if (editOrderId == o.id()) clearForm(); })).danger());
    }

    private void fillQueue(List<PaymentRequest.Queued> incoming, List<PaymentRequest.Queued> outgoing) {
        shownIncoming = incoming;
        shownOutgoing = outgoing;
        incomingList.removeChilds();
        outgoingList.removeChilds();
        for (PaymentRequest.Queued q : incoming) {
            String text = TimeFormat.formatTimestamp(q.createdAtMillis()) + "  " + q.senderName() + " (#"
                    + q.senderAccount() + ")  " + BankAccountManagementItem.formatAmount(q.item(), q.amount()) + " " + ItemDisplayName.of(q.item());
            incomingList.addChild(new Row(q.item(), text,
                    new Button(t("accept"), () -> act(input(Op.ACCEPT, accountNr, 0, q.id(), null, 0, 0, 0, false, "", 0, 0), q.senderName())),
                    new Button(t("deny"), () -> act(input(Op.DENY, accountNr, 0, q.id(), null, 0, 0, 0, false, "", 0, 0), q.senderName()))));
        }
        if (incoming.isEmpty()) incomingList.addChild(new Label(t("no_incoming")));
        for (PaymentRequest.Queued q : outgoing) {
            String text = TimeFormat.formatTimestamp(q.createdAtMillis()) + "  " + q.receiverName() + " (#"
                    + q.receiverAccount() + ")  " + BankAccountManagementItem.formatAmount(q.item(), q.amount()) + " " + ItemDisplayName.of(q.item());
            outgoingList.addChild(new Row(q.item(), text,
                    new Button(t("cancel"), () -> act(input(Op.CANCEL, q.receiverAccount(), 0, q.id(), null, 0, 0, 0, false, "", 0, 0), q.receiverName()))));
        }
        if (outgoing.isEmpty()) outgoingList.addChild(new Label(t("no_outgoing")));
        updateLayout(getGui());
    }

    private void loadMoreHistory() {
        int offset = historyLoaded;
        int gen = historyGen;
        historyLoaded = Integer.MAX_VALUE / 2; // one page request at a time; set right when the page arrives
        moreHistoryButton.setEnabled(false);
        if (offset == 0) {
            historyList.removeChilds();
            historyList.addChild(loadingLabel());
        }
        BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(
                        input(Op.HISTORY, accountNr, 0, 0, null, 0, 0, 0, false, "", offset, HISTORY_PAGE))
                .whenComplete((out, ex) -> runLater(() -> {
                    if (!open || gen != historyGen) return;
                    if (ex != null || out == null || out.result() != PaymentResult.OK) {
                        if (ex != null || out == null) showNoAnswer();
                        else showError(out.result());
                        historyLoaded = offset;
                        if (offset == 0) historyList.removeChilds(); // no "Loading..." for ever
                        else moreHistoryButton.setEnabled(true);
                        return;
                    }
                    if (offset == 0) historyList.removeChilds();
                    showHistoryPage(out, offset);
                }));
    }

    /** Appends the rows of one history answer (the first page also becomes the polled baseline). */
    private void showHistoryPage(PaymentRequest.Output out, int offset) {
        if (offset == 0) shownHistory = out.history();
        for (PaymentRequest.HistoryRow h : out.history()) {
            String other = h.otherAccount() == 0 ? "-" : h.otherName() + " (#" + h.otherAccount() + ")";
            String text = TimeFormat.formatTimestamp(h.time()) + "  " + BankAccountManagementItem.formatAmount(new ItemID(h.itemId()), h.amount()) + "  "
                    + other + (h.note().isEmpty() ? "" : "  " + h.note())
                    + (h.actor().isEmpty() ? "" : "  [" + h.actor() + "]");
            Row row = new Row(new ItemID(h.itemId()), text);
            row.setLabelColor(h.amount() < 0 ? GuiColors.ERROR_TEXT : GuiColors.SUCCESS_TEXT);
            historyList.addChild(row);
        }
        historyLoaded = offset + out.history().size();
        moreHistoryButton.setEnabled(out.hasMore());
        if (historyLoaded == 0) historyList.addChild(new Label(t("no_history")));
        updateLayout(getGui());
    }

    // ---- form actions ------------------------------------------------------------------------------------------

    private void onPickPlayer() {
        switchScreen(new PlayerPickerPopup(this, name ->
                BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(input(Op.RESOLVE_PLAYER, 0, 0, 0, null, 0, 0, 0, false, name, 0, 0))
                        .thenAccept(out -> runLater(() -> applyResolved(out.accounts())))));
    }

    private void onPickCompany() {
        switchScreen(new CompanyPickerPopup(this, c -> setTarget(c.accountNr(), c.name())));
    }

    private void onBrowse() {
        switchScreen(new AccountBrowserPopup(this, a -> setTarget(a.accountNr(), a.name())));
    }

    private void onLookup() {
        BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(input(Op.RESOLVE, 0, 0, 0, null, 0, 0, 0, false, lookupBox.getText(), 0, 0))
                .thenAccept(out -> runLater(() -> applyResolved(out.accounts())));
    }

    private void applyResolved(List<PaymentRequest.AccountRef> accounts) {
        if (!open) return;
        if (accounts.isEmpty()) {
            statusLabel.setText(BankSystemTextMessages.getPaymentResultMessage(PaymentResult.NO_TARGET_ACCOUNT, "", "", ""));
            statusLabel.setTextColor(GuiColors.ERROR_TEXT);
            return;
        }
        statusLabel.setText("");
        setTarget(accounts.get(0).accountNr(), accounts.get(0).name());
    }

    private void onPickItem() {
        if (accountData == null) return;
        List<ItemStack> stacks = new ArrayList<>();
        for (BankData b : accountData.bankData.values()) stacks.add(b.itemID().getStack());
        ItemSelectionScreen picker = new ItemSelectionScreen(this, stacks, stack -> setItem(ItemID.of(stack)));
        picker.sortItems();
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(picker);
    }

    private long intervalTicks() {
        if (editOrderId != 0 && intervalIdx == editOrigIdx && customMinutesBox.getText().equals(editOrigMinutes))
            return editOrigTicks;
        if (intervalIdx < INTERVAL_PRESETS.length) return INTERVAL_PRESETS[intervalIdx];
        try {
            return Math.multiplyExact(Long.parseLong(customMinutesBox.getText().trim()), TICKS_PER_MINUTE);
        } catch (NumberFormatException | ArithmeticException e) {
            return 0L;
        }
    }

    private int runs() {
        if (foreverCheckBox.isChecked()) return -1;
        try {
            return Integer.parseInt(runsBox.getText().trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void onSubmit() {
        submit(() -> {});
    }

    private void submit(Runnable onDone) {
        long amount = MoneyFormat.parseToRaw(amountBox.getText());
        if (targetNr == 0) { showError(PaymentResult.NO_TARGET_ACCOUNT); return; }
        if (item == null || amount <= 0) { showError(PaymentResult.INVALID_AMOUNT); return; }
        if (!repeatCheckBox.isChecked()) {
            act(input(Op.SEND, accountNr, targetNr, 0, item, amount, 0, 0, false, "", 0, 0), targetName,
                    () -> { clearForm(); onDone.run(); });
            return;
        }
        long interval = intervalTicks();
        int runs = runs();
        if (interval < TICKS_PER_MINUTE || runs == 0) { showError(PaymentResult.INVALID_ORDER); return; }
        act(input(editOrderId != 0 ? Op.EDIT_ORDER : Op.CREATE_ORDER, accountNr, targetNr, editOrderId, item, amount,
                interval, runs, false, "", 0, 0), targetName, () -> { clearForm(); onDone.run(); });
    }

    /** Loads a standing order into the form; Save order replaces it. */
    private void startEdit(PaymentRequest.Order o) {
        editOrderId = o.id();
        setTarget(o.targetAccount(), o.targetName());
        setItem(o.item());
        amountBox.setText(String.format("%d.%02d", o.amount() / BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR,
                o.amount() % BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR));
        repeatCheckBox.setChecked(true);
        intervalIdx = 3;
        for (int i = 0; i < INTERVAL_PRESETS.length; i++) if (INTERVAL_PRESETS[i] == o.intervalTicks()) intervalIdx = i;
        foreverCheckBox.setChecked(o.remainingRuns() < 0);
        customMinutesBox.setText(String.valueOf(Math.max(1L, o.intervalTicks() / TICKS_PER_MINUTE)));
        editOrigTicks = o.intervalTicks();
        editOrigIdx = intervalIdx;
        editOrigMinutes = customMinutesBox.getText();
        if (o.remainingRuns() >= 0) runsBox.setText(String.valueOf(o.remainingRuns()));
        applyRepeatState();
        editBaseline = formState();
        tabs.selectTab(0);
    }

    // ---- layout ------------------------------------------------------------------------------------------------

    @Override
    public void onClose() {
        if (unsavedOrder()) { // Save closes only if the server took the order
            switchScreen(QuestionScreen.unsavedChanges(this, this::leave, () -> submit(this::leave)));
            return;
        }
        leave();
    }

    private void leave() {
        open = false;
        if (parent != null && minecraft != null) net.kroia.modutilities.gui.client.ClientCompat.setScreen(parent);
        else super.onClose();
    }

    private int lw(Label l) {
        return textWidth(l.getText()) + 2 * l.getPadding();
    }

    /** Measured by an element that is always attached: those of a hidden tab may only get an estimate. */
    private int textWidth(String text) {
        return closeButton.getTextWidth(text);
    }

    private int bw(Button b) {
        return textWidth(b.getText()) + 12;
    }

    @Override
    protected void updateLayout(Gui gui) {
        int p = 5, sp = 4, rowH = 20;
        int w = getWidth() - 2 * p;
        closeButton.setBounds(getWidth() - p - 20, p, 20, 20);
        titleLabel.setBounds(p, p, w - 30, 20);
        int tabsTop = p + 24;
        int statusH = Label.DEFAULT_HEIGHT;
        statusLabel.setBounds(p, getHeight() - p - statusH, w, statusH);
        tabs.setBounds(p, tabsTop, w, getHeight() - p - statusH - sp - tabsTop);
        int bodyH = tabs.getHeight() - tabs.getTitleHeight(); // the tab content area (TabElement sets the frames)

        int iw = w - 2 * sp;
        // BS-398: Send and Cancel edit stay in the window: rows get lower until the form fits
        for (int h = rowH; layoutForm(iw, h) > bodyH && h > 12; ) h--;

        for (VerticalListView list : new VerticalListView[]{ordersList, incomingList, outgoingList})
            for (GuiElement e : list.getChilds())
                if (e instanceof Row row) row.fit(iw - 10); // before the list places them

        // tab 3
        ordersLabel.setBounds(sp, sp, iw, Label.DEFAULT_HEIGHT);
        ordersList.setBounds(sp, ordersLabel.getBottom() + 2, iw, Math.max(0, bodyH - ordersLabel.getBottom() - 2 - sp));

        // tab 1
        int half = (bodyH - 3 * sp) / 2;
        incomingLabel.setBounds(sp, sp, iw, Label.DEFAULT_HEIGHT);
        incomingList.setBounds(sp, incomingLabel.getBottom() + 2, iw, Math.max(0, half - Label.DEFAULT_HEIGHT - 2));
        outgoingLabel.setBounds(sp, incomingList.getBottom() + sp, iw, Label.DEFAULT_HEIGHT);
        outgoingList.setBounds(sp, outgoingLabel.getBottom() + 2, iw, Math.max(0, bodyH - outgoingLabel.getBottom() - 2 - sp));

        // tab 2
        moreHistoryButton.setBounds(sp, bodyH - sp - rowH, bw(moreHistoryButton), rowH);
        historyList.setBounds(sp, sp, iw, Math.max(0, bodyH - 3 * sp - rowH));
    }

    /** The "New transfer" form with rows of this height; returns the height it needs. */
    private int layoutForm(int iw, int rowH) {
        // tab 0: 1. receiver (one of three), 2. item and amount, 3. optional repeat
        int sp = 4, gap = Math.max(0, rowH - 16);
        int y = gap;
        int ind = 10; // step contents are indented under their step label
        stepTargetLabel.setBounds(sp, y, iw, rowH);
        y += rowH;
        pickPlayerButton.setBounds(sp + ind, y, bw(pickPlayerButton), rowH);
        orLabel1.setBounds(pickPlayerButton.getRight() + sp, y, lw(orLabel1), rowH);
        pickCompanyButton.setBounds(orLabel1.getRight() + sp, y, bw(pickCompanyButton), rowH);
        orLabel2.setBounds(pickCompanyButton.getRight() + sp, y, lw(orLabel2), rowH);
        browseButton.setBounds(orLabel2.getRight() + sp, y, bw(browseButton), rowH); // BS-351: left of the exact-account field
        lookupButton.setBounds(sp + iw - bw(lookupButton), y, bw(lookupButton), rowH);
        int lookupLeft = browseButton.getRight() + sp;
        lookupBox.setBounds(lookupLeft, y, Math.max(40, lookupButton.getLeft() - sp - lookupLeft), rowH);
        y += rowH + gap / 2;
        targetLabel.setBounds(sp + ind, y, iw - ind, rowH);
        y += rowH + gap;
        int stepW = Math.max(lw(stepItemLabel), lw(stepRepeatLabel));
        stepItemLabel.setBounds(sp, y, stepW, rowH);
        int x = stepItemLabel.getRight() + sp;
        itemButton.setBounds(x, y, rowH, rowH); // BS-351: square item view, the name is its tooltip
        itemIcon.setBounds((rowH - 16) / 2, (rowH - 16) / 2, 16, 16);
        amountBox.setBounds(itemButton.getRight() + sp, y, Math.max(40, Math.min(100, sp + iw - itemButton.getRight() - sp)), rowH);
        y += rowH + gap;
        stepRepeatLabel.setBounds(sp, y, stepW, rowH);
        int cw = Math.max(textWidth(repeatCheckBox.getText()),
                textWidth(foreverCheckBox.getText())) + 24; // BS-351: both boxes the same width
        repeatCheckBox.setBounds(stepRepeatLabel.getRight() + sp, y, cw, rowH);
        x = repeatCheckBox.getRight() + sp;
        // beside the checkbox if all four fit there, else on the next line(s)
        int intervalsW = -sp;
        for (Button b : intervalButtons) intervalsW += bw(b) + sp;
        if (x + intervalsW > sp + iw) {
            x = repeatCheckBox.getLeft();
            y += rowH + gap;
        }
        for (Button b : intervalButtons) {
            if (x > repeatCheckBox.getLeft() && x + bw(b) > sp + iw) {
                x = repeatCheckBox.getLeft();
                y += rowH + gap;
            }
            b.setBounds(x, y, bw(b), rowH);
            x = b.getRight() + sp;
        }
        y += rowH + gap;
        foreverCheckBox.setBounds(repeatCheckBox.getLeft(), y, cw, rowH);
        runsLabel.setBounds(foreverCheckBox.getRight() + sp, y, lw(runsLabel), rowH);
        runsBox.setBounds(runsLabel.getRight() + sp, y, 50, rowH);
        int everyX = runsBox.getRight() + 2 * sp;
        if (everyX + lw(everyLabel) + lw(minutesLabel) + 50 + 2 * sp > sp + iw) {
            everyX = repeatCheckBox.getLeft();
            y += rowH + gap;
        }
        everyLabel.setBounds(everyX, y, lw(everyLabel), rowH); // the own interval ("Custom")
        customMinutesBox.setBounds(everyLabel.getRight() + sp, y, 50, rowH);
        minutesLabel.setBounds(customMinutesBox.getRight() + sp, y, lw(minutesLabel), rowH);
        y += rowH + gap;
        // BS-337: wide enough for every label it can show (Send / Create / Save standing order)
        int submitW = 0;
        for (String k : new String[]{"send", "create_order", "save_order"})
            submitW = Math.max(submitW, textWidth(t(k)) + 30);
        submitButton.setBounds(sp, y, submitW, rowH);
        cancelEditButton.setBounds(submitButton.getRight() + sp, y, bw(cancelEditButton), rowH);
        return y + rowH + gap;
    }

    /** One list row: item icon, a line of text (ellipsis, tooltip with all of it) and optional buttons on the right. */
    private static class Row extends GuiElement {
        private static final int TEXT_X = BankSystemGuiElement.padding + 18; // after the icon
        private final ItemView icon;
        private final Label label;
        private final Label details; // after the label and never shortened for it; empty for a one-part row
        private final Button[] buttons;

        Row(ItemID item, String text, Button... buttons) {
            this(item, text, "", buttons);
        }

        Row(ItemID item, String text, String rest, Button... buttons) {
            super();
            setHeight(20);
            icon = new ItemView(item.getStack());
            icon.setShowCount(false);
            label = new Label(text);
            details = new Label(rest);
            for (Label l : new Label[]{label, details}) {
                l.setEllipsisEnabled(true);
                l.setHoverTooltipSupplier(() -> label.getDisplayedText().equals(label.getText())
                        && details.getDisplayedText().equals(details.getText()) ? null : text + rest);
            }
            this.buttons = buttons;
            addChild(icon);
            addChild(label);
            addChild(details);
            for (Button b : buttons) addChild(b);
        }

        void setLabelColor(int color) {
            label.setTextColor(color);
        }

        /** Height for this width: the buttons go below the text when they would leave it too little room. */
        void fit(int width) {
            int room = width - TEXT_X - 2;
            for (Button b : buttons) room -= b.getTextWidth(b.getText()) + 14;
            int text = label.getTextWidth(label.getText()) + details.getTextWidth(details.getText()) + 4;
            setHeight(buttons.length > 0 && room < Math.min(text, 220) ? 40 : 20);
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged() {
            boolean twoLines = getHeight() > 20;
            int lineH = twoLines ? 20 : getHeight();
            int x = getWidth();
            for (int i = buttons.length - 1; i >= 0; i--) {
                int bw = buttons[i].getTextWidth(buttons[i].getText()) + 12;
                x -= bw;
                buttons[i].setBounds(x, twoLines ? 20 : 0, bw, lineH);
                x -= 2;
            }
            icon.setBounds(BankSystemGuiElement.padding, 2, 16, 16);
            int room = Math.max(0, (twoLines ? getWidth() : x) - TEXT_X - 2);
            int nameW = room;
            if (!details.getText().isEmpty()) // only the name is shortened
                nameW = Math.min(label.getTextWidth(label.getText()) + 2,
                        Math.max(60, room - details.getTextWidth(details.getText()) - 2));
            label.setBounds(TEXT_X, 0, Math.min(nameW, room), lineH);
            details.setBounds(label.getRight(), 0, Math.max(0, TEXT_X + room - label.getRight()), lineH);
        }
    }
}
