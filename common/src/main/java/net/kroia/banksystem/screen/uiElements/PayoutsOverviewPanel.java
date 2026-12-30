package net.kroia.banksystem.screen.uiElements;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.company.AsyncCompanyManager;
import net.kroia.banksystem.banking.company.PayoutSchedule;
import net.kroia.banksystem.screen.custom.PayDividendScreen;
import net.kroia.banksystem.screen.custom.PayoutEditScreen;
import net.kroia.banksystem.util.BankSystemGuiElement;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.elements.base.ListView;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Task #45a / #51 — the payout list of a company with its totals and the New Payout / Pay Dividend actions. Shown in
 * {@code PayoutsOverviewScreen} and in the Payouts tab of the company screen.
 */
public class PayoutsOverviewPanel extends BankSystemGuiElement {

    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".payouts_overview_screen.";
    private static final Component NEW_PAYOUT = Component.translatable(PREFIX + "new_payout");
    private static final Component PAY_DIVIDEND = Component.translatable(PREFIX + "pay_dividend");
    private static final String TOTAL_PER_HOUR_KEY = PREFIX + "total_per_hour";
    private static final String COUNT_KEY = PREFIX + "schedule_count";
    private static final String FAILED_KEY = PREFIX + "failed_24h";
    private static final Component NO_SCHEDULES = Component.translatable(PREFIX + "no_schedules");
    private static final Component LOADING = Component.translatable(
            "gui." + BankSystemMod.MOD_ID + ".company_management_screen.stats_loading");

    private final GuiScreen host;
    private final int companyId;
    private final boolean canManage;

    private final Button newPayoutButton;
    private final Button payDividendButton;
    private final Label totalLabel = new Label("");
    private final Label countLabel = new Label("");
    private final Label failedLabel = new Label("");
    private final Label emptyLabel = new Label(LOADING.getString());
    private final Label[] headers = new Label[5];
    private final ListView listView = new VerticalListView();
    private boolean missedSlot;

    /** @param host the screen that the editor and the popups return to */
    public PayoutsOverviewPanel(GuiScreen host, int companyId, boolean canManage) {
        super();
        this.host = host;
        this.companyId = companyId;
        this.canManage = canManage;

        newPayoutButton = new Button(NEW_PAYOUT.getString(), this::onNewPayoutClicked);
        newPayoutButton.setEnabled(canManage);
        // Task #49 (v2.1.0) — one-shot dividend distribution entry-point.
        payDividendButton = new Button(PAY_DIVIDEND.getString(), this::onPayDividendClicked);
        payDividendButton.setEnabled(canManage);
        totalLabel.setHoverTooltipSupplier(() ->
                Component.translatable(PREFIX + "total_per_hour_tooltip").getString());
        // Spec A.4 — column legend above the schedule list.
        String[] columns = {"col_target", "col_amount", "col_interval", "col_next", "col_status"};
        for (int i = 0; i < columns.length; i++) {
            headers[i] = new Label(Component.translatable(PREFIX + columns[i]).getString());
            headers[i].setTextFontScale(PayoutRowWidget.ROW_FONT_SCALE);
        }
        LayoutGrid layout = new LayoutGrid();
        layout.columns = 1;
        layout.spacing = 0;
        layout.padding = 0;
        layout.stretchX = true;
        layout.stretchY = false;
        layout.alignment = GuiElement.Alignment.TOP;
        listView.setLayout(layout);

        addChild(newPayoutButton);
        addChild(payDividendButton);
        addChild(totalLabel);
        addChild(countLabel);
        addChild(failedLabel);
        addChild(emptyLabel);
        for (Label header : headers) addChild(header);
        addChild(listView);
        refresh();
    }

    public void refresh() {
        // Bug D fix (v2.1.0) — mutate on the render thread, after the current event pass.
        AsyncCompanyManager.listSchedulesAsync(companyId).thenAccept(out ->
                BankSystemGuiScreen.runLater(() -> showSchedules(out)));
        AsyncCompanyManager.getFailureCount24hAsync(companyId).thenAccept(out ->
                BankSystemGuiScreen.runLater(() -> {
                    if (out != null) failedLabel.setText(Component.translatable(FAILED_KEY, out.failedCount()).getString());
                }));
    }

    private void showSchedules(@Nullable AsyncCompanyManager.ListSchedulesOutput out) {
        if (out == null) { // no answer is not "no payouts"; rows already shown stay
            if (LOADING.getString().equals(emptyLabel.getText()))
                emptyLabel.setText(Component.translatable("gui." + BankSystemMod.MOD_ID + ".request.could_not_load").getString());
            return;
        }
        List<PayoutSchedule> schedules = new ArrayList<>();
        for (AsyncCompanyManager.ScheduleWire w : out.schedules()) schedules.add(w.toSchedule());
        listView.removeChilds();
        missedSlot = schedules.stream().anyMatch(s -> s.getMissedCount() > 0);
        layoutChangedInternal(); // the header columns follow the rows
        long nowTick = out.nowTick();
        long perHour = 0L;
        for (PayoutSchedule s : schedules) {
            PayoutRowWidget row = new PayoutRowWidget(companyId, s, getThisPlayerUUID(), canManage, host, this::refresh, nowTick);
            row.setMissedSlot(missedSlot);
            listView.addChild(row);
            // Money-only recurring schedules — items and one-time are not $-comparable.
            if (!s.isPaused() && s.getIntervalTicks() > 0
                    && s.isMoneyCurrency() && !s.isOneTime()) {
                perHour += s.getAmount() * 72000L / s.getIntervalTicks();
            }
        }
        totalLabel.setText(Component.translatable(TOTAL_PER_HOUR_KEY,
                net.kroia.banksystem.util.MoneyFormat.format(perHour)).getString());
        countLabel.setText(Component.translatable(COUNT_KEY, schedules.size()).getString());
        emptyLabel.setText(schedules.isEmpty() ? NO_SCHEDULES.getString() : "");
    }

    private void onNewPayoutClicked() {
        if (!canManage) return;
        // BUG 1 fix — deferred swaps; direct setScreen inside a click callback CMEs.
        BankSystemGuiScreen.switchScreen(new PayoutEditScreen(host, companyId, null, getThisPlayerUUID(), true, this::refresh));
    }

    private void onPayDividendClicked() {
        if (!canManage) return;
        BankSystemGuiScreen.switchScreen(new PayDividendScreen(host, companyId, getThisPlayerUUID()));
    }

    @Override
    protected void render() {}

    @Override
    protected void layoutChanged() {
        int width = getWidth();
        int newW = getTextWidth(NEW_PAYOUT.getString()) + 2 * spacing;
        newPayoutButton.setBounds(width - newW, 0, newW, 20);
        int divW = getTextWidth(PAY_DIVIDEND.getString()) + 2 * spacing;
        payDividendButton.setBounds(newPayoutButton.getLeft() - spacing - divW, 0, divW, 20);

        totalLabel.setBounds(0, 0, Math.min(width / 2, payDividendButton.getLeft() - spacing), 20);
        countLabel.setBounds(0, totalLabel.getBottom() + spacing, width / 2, 20);
        failedLabel.setBounds(width / 2, totalLabel.getBottom() + spacing, width / 2, 20);

        // Spec A.4: the columns of PayoutRowWidget (18px icon gutter + 2)
        int headerTop = countLabel.getBottom() + spacing;
        int editW = getTextWidth(Component.translatable("gui.banksystem.payout_row_widget.edit").getString()) + 2 * spacing;
        int missedW = missedSlot
                ? getTextWidth(Component.translatable("gui.banksystem.payout_row_widget.pay_missed").getString()) + 2 * spacing : 0;
        // as wide as a row and starting where it starts: inside the list's outline, left of its scrollbar
        int rowW = width - listView.getScrollbarThickness() - 1;
        int[] widths = PayoutRowWidget.columnWidths(this, Math.max(0, rowW - editW - missedW - 20));
        int x = 21;
        for (int i = 0; i < headers.length; i++) {
            headers[i].setBounds(x, headerTop, widths[i], 15);
            x += widths[i];
        }

        int listTop = headerTop + 17;
        listView.setBounds(0, listTop, width, Math.max(0, getHeight() - listTop));
        emptyLabel.setBounds(0, listTop, width, 20);
    }
}
