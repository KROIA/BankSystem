package net.kroia.banksystem.screen.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.payment.PaymentResult;
import net.kroia.banksystem.minecraft.component.CardRef;
import net.kroia.banksystem.networking.BankSystemNetworking;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.banksystem.networking.general.PaymentRequest.CardLimitView;
import net.kroia.banksystem.networking.general.PaymentRequest.CardView;
import net.kroia.banksystem.screen.uiElements.CardUsageBar;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.banksystem.util.BankSystemTextMessages;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * BS-330 C4: the card info dialog (right-click on a stamped card). Card name with its color, the account, enabled /
 * disabled, a countdown to the next reset and, per limited item, a usage bar. The bar is empty when nothing is used;
 * the used amount is written below the bar at the tip of the filled part, the limit above it on the right, and the
 * account's balance of the item on a line below (only if the server shows account data to this viewer).
 * A player the server refuses (not listed, not a member) sees the refusal text instead.
 */
public class CardInfoScreen extends BankSystemGuiScreen {
    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".card_info.";
    private static final int BLOCK_HEIGHT = 58;
    private static final int OK_COLOR = 0xFF55FF55;
    private static final int ERROR_COLOR = 0xFFFF6655;

    private static String t(String key, Object... args) {
        return Component.translatable(PREFIX + key, args).getString();
    }

    private final CardRef ref;
    private boolean open = true;

    private final Frame panel = new Frame();
    private final Frame swatch = new Frame();
    private final Label titleLabel = new Label("");
    private final CloseButton closeButton = new CloseButton(this::onClose);
    private final Label accountLabel = new Label("");
    private final Label statusLabel = new Label("");
    private final Label resetLabel = new Label("");
    private final Label messageLabel = new Label(t("loading"));
    private final VerticalListView limitList = new VerticalListView();

    private CardView view;
    /** {@code System.nanoTime()} when {@link #view} arrived: the countdown runs from the server's clock reading. */
    private long viewAtNanos;
    private long lastRefreshNanos;
    private int refreshTicks = 0;
    private boolean loading = false;
    private int limitCount = 0;

    public CardInfoScreen(CardRef ref) {
        super(Component.translatable(PREFIX + "title"));
        this.ref = ref;

        panel.setBackgroundColor(0xEE202020);
        panel.setEnableBackground(true);
        panel.setOutlineColor(0xFF666666);
        panel.setEnableOutline(true);
        swatch.setBackgroundColor(0xFF000000 | (ref.tint() & 0xFFFFFF));
        swatch.setEnableBackground(true);
        swatch.setOutlineColor(0xFFDDDDDD);
        swatch.setEnableOutline(true);
        swatch.setHoverTooltipSupplier(() -> String.format("#%06X", ref.tint() & 0xFFFFFF));
        titleLabel.setId("card_info_name");
        accountLabel.setId("card_info_account");
        statusLabel.setId("card_info_status");
        resetLabel.setId("card_info_reset");
        messageLabel.setId("card_info_message");
        closeButton.setId("card_info_close");
        closeButton.setBackgroundColor(0xFFf55a42);
        closeButton.setHoverColor(0xFFe03d24);
        closeButton.setPressedColor(0xFFde2b10);
        closeButton.setOutlineColor(0xFFde2510);

        LayoutGrid layout = new LayoutGrid();
        layout.columns = 1;
        layout.spacing = 2;
        layout.padding = 0;
        layout.stretchX = true;
        layout.stretchY = false;
        layout.alignment = GuiElement.Alignment.TOP;
        limitList.setLayout(layout);

        addElement(panel);
        for (GuiElement e : new GuiElement[]{swatch, titleLabel, closeButton, accountLabel, statusLabel, resetLabel,
                limitList, messageLabel})
            panel.addChild(e); // the panel contains its content (bounds are panel-local, see updateLayout)
        for (GuiElement e : new GuiElement[]{swatch, titleLabel, accountLabel, statusLabel, resetLabel, limitList})
            e.setEnabled(false);
        load();
    }

    /** The data as last received, null until then (tests read it). */
    public CardView getView() { return view; }

    private void load() {
        if (loading) return;
        loading = true;
        lastRefreshNanos = System.nanoTime();
        BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(new PaymentRequest.Input(PaymentRequest.Op.CARD_INFO,
                ref.accountNr(), 0, ref.cardId(), ItemID.INVALID_ID, 0, 0, 0, false, "", 0, 0))
                .whenComplete((out, ex) -> runLater(() -> onAnswer(out, ex != null)));
    }

    private void onAnswer(PaymentRequest.Output out, boolean failed) {
        loading = false;
        if (!open) return;
        if (failed || out == null) {
            showMessage(Component.translatable("gui.banksystem.request.no_answer").getString());
            return;
        }
        if (out.result() != PaymentResult.OK || out.cards().isEmpty()) {
            PaymentResult r = out.result() == PaymentResult.OK ? PaymentResult.CARD_NOT_FOUND : out.result();
            showMessage(BankSystemTextMessages.getPaymentResultMessage(r, "", "", ""));
            return;
        }
        CardView fresh = out.cards().get(0);
        boolean same = view != null && fresh.equals(withNow(view, fresh.serverNowMs()));
        view = fresh;
        viewAtNanos = System.nanoTime();
        if (same) updateCountdown(); // polled and unchanged: keep the list (and its scroll) as it is
        else build();
    }

    private static CardView withNow(CardView v, long nowMs) {
        return new CardView(v.accountNr(), v.accountName(), v.cardId(), v.name(), v.tint(), v.enabled(), v.users(),
                v.limits(), v.periodMs(), v.nextResetMs(), nowMs, v.onlyListed());
    }

    private void showMessage(String text) {
        view = null;
        messageLabel.setText(text);
        messageLabel.setEnabled(true);
        for (GuiElement e : new GuiElement[]{swatch, titleLabel, accountLabel, statusLabel, resetLabel, limitList})
            e.setEnabled(false);
        updateLayout(getGui());
    }

    private void build() {
        messageLabel.setEnabled(false);
        swatch.setBackgroundColor(0xFF000000 | (view.tint() & 0xFFFFFF)); // BS-348: the card's saved color
        titleLabel.setText(view.name().isEmpty() ? t("unnamed") : view.name());
        accountLabel.setText(t("account", view.accountName(), view.accountNr()));
        statusLabel.setText(view.enabled() ? t("enabled") : t("disabled"));
        statusLabel.setTextColor(view.enabled() ? OK_COLOR : ERROR_COLOR);
        limitList.removeChilds();
        limitCount = view.limits().size();
        for (int i = 0; i < limitCount; i++)
            limitList.addChild(new LimitBlock(i, view.limits().get(i)));
        if (limitCount == 0 || !view.onlyListed()) {
            Label none = new Label(t(view.onlyListed() ? "no_limits" : "other_unlimited"));
            none.setId("card_info_other");
            none.setHeight(Label.DEFAULT_HEIGHT);
            limitList.addChild(none);
        }
        for (GuiElement e : new GuiElement[]{swatch, titleLabel, accountLabel, statusLabel, resetLabel, limitList})
            e.setEnabled(true);
        updateCountdown();
        updateLayout(getGui());
    }

    /** One limit: item icon + name, limit on the right, the bar, the used amount below the bar at its tip. */
    private static class LimitBlock extends Frame {
        private static final int PAD = 3;
        private final ItemView icon = new ItemView();
        private final Label nameLabel;
        private final Label limitLabel;
        private final CardUsageBar bar = new CardUsageBar();
        private final Label usedLabel;
        private final Label balanceLabel;

        LimitBlock(int index, CardLimitView l) {
            icon.setItemStack(l.item().getStack());
            nameLabel = new Label(net.kroia.banksystem.util.ItemDisplayName.of(l.item()));
            limitLabel = new Label(t("limit", MoneyFormat.format(l.limit())));
            limitLabel.setAlignment(Alignment.RIGHT);
            usedLabel = new Label(MoneyFormat.format(l.used()));
            usedLabel.setAlignment(Alignment.CENTER);
            usedLabel.setId("card_info_used_" + index);
            // balance -1: the server hides the account data from this viewer
            balanceLabel = new Label(l.balance() < 0 ? "" : t("balance", MoneyFormat.format(l.balance()),
                    net.kroia.banksystem.util.ItemDisplayName.of(l.item())));
            balanceLabel.setId("card_info_balance_" + index);
            balanceLabel.setEnabled(l.balance() >= 0);
            bar.setId("card_info_bar_" + index);
            limitLabel.setId("card_info_limit_" + index);
            nameLabel.setId("card_info_item_" + index);
            bar.setRatio(CardUsageBar.ratioOf(l));
            bar.setHoverTooltipSupplier(() -> Math.round(bar.getRatio() * 100) + " %");
            setBackgroundColor(0xFF262626); // BS-341: a frame separates the items
            setEnableBackground(true);
            setOutlineColor(0xFF666666);
            setEnableOutline(true);
            for (GuiElement e : new GuiElement[]{icon, nameLabel, limitLabel, bar, usedLabel, balanceLabel}) addChild(e);
            setHeight(BLOCK_HEIGHT);
        }

        @Override
        protected void layoutChanged() {
            if (balanceLabel == null) return; // super constructor
            int w = getWidth() - 2 * PAD;
            int o = PAD;
            icon.setBounds(o, o, 16, 16);
            int limitW = Math.min(w / 2, getTextWidth(limitLabel.getText()) + 6);
            limitLabel.setBounds(o + w - limitW, o + 1, limitW, 15);
            nameLabel.setBounds(o + 18, o + 1, Math.max(0, w - 18 - limitW - 2), 15);
            bar.setBounds(o + 2, o + 18, Math.max(0, w - 4), 8);
            // used amount: centered under the tip of the filled part, kept inside the row
            int usedW = Math.min(w, getTextWidth(usedLabel.getText()) + 6);
            int x = bar.getLeft() + bar.tipX() - usedW / 2;
            usedLabel.setBounds(Math.max(bar.getLeft(), Math.min(x, bar.getRight() - usedW)), o + 28, usedW, 12);
            balanceLabel.setBounds(o + 2, o + 41, Math.max(0, w - 4), 12);
        }
    }

    @Override
    protected void updateLayout(Gui gui) {
        int pad = 6, sp = 4, rowH = Label.DEFAULT_HEIGHT;
        int pw = Math.min(getWidth() - 10, 300);
        int px = (getWidth() - pw) / 2;
        if (view == null) {
            int ph = rowH + 2 * pad + 20;
            int py = (getHeight() - ph) / 2;
            panel.setBounds(px, py, pw, ph);
            px = 0; py = 0; // children are laid out relative to the panel
            closeButton.setBounds(px + pw - 20 - pad, py + pad, 20, 20);
            messageLabel.setAlignment(GuiElement.Alignment.LEFT);
            messageLabel.setBounds(px + pad, py + pad + 22, pw - 2 * pad, rowH);
            return;
        }
        int fixedH = pad + 20 + sp + 3 * rowH + sp;
        int limitsH = limitCount * (BLOCK_HEIGHT + 2) + (limitCount == 0 || !view.onlyListed() ? rowH : 0);
        int ph = Math.min(getHeight() - 10, fixedH + limitsH + pad);
        int py = (getHeight() - ph) / 2;
        panel.setBounds(px, py, pw, ph);
        px = 0; py = 0; // children are laid out relative to the panel
        closeButton.setBounds(px + pw - 20 - pad, py + pad, 20, 20);
        swatch.setBounds(px + pad, py + pad + 2, 28, 16);
        titleLabel.setBounds(swatch.getRight() + sp, py + pad + 2, closeButton.getLeft() - swatch.getRight() - 2 * sp, 16);
        int y = py + pad + 20 + sp;
        accountLabel.setBounds(px + pad, y, pw - 2 * pad, rowH);
        statusLabel.setBounds(px + pad, y + rowH, pw - 2 * pad, rowH);
        resetLabel.setBounds(px + pad, y + 2 * rowH, pw - 2 * pad, rowH);
        int listTop = y + 3 * rowH + sp;
        limitList.setBounds(px + pad, listTop, pw - 2 * pad, py + ph - pad - listTop);
    }

    private static String formatDuration(long ms) {
        long s = Math.max(0, ms) / 1000;
        long d = s / 86400, h = s / 3600 % 24, m = s / 60 % 60, sec = s % 60;
        return d > 0 ? String.format(java.util.Locale.ROOT, "%dd %02d:%02d:%02d", d, h, m, sec)
                : String.format(java.util.Locale.ROOT, "%02d:%02d:%02d", h, m, sec);
    }

    /** Remaining time of the period, counted from the server clock reading the data came with. */
    private long remainingMs() {
        return view.nextResetMs() - view.serverNowMs() - (System.nanoTime() - viewAtNanos) / 1_000_000L;
    }

    private void updateCountdown() {
        if (view == null) return;
        resetLabel.setText(view.nextResetMs() < 0 ? t("never_resets") : t("resets_in", formatDuration(remainingMs())));
    }

    @Override
    public void tick() {
        if (view == null) return;
        if (++refreshTicks >= AUTO_REFRESH_TICKS) { // the usage changes while the card is used
            refreshTicks = 0;
            load();
        }
        updateCountdown();
        // period ended: fetch the zeroed counters (at most every 3 s while the server clock is still behind)
        if (view.nextResetMs() >= 0 && remainingMs() <= 0 && System.nanoTime() - lastRefreshNanos > 3_000_000_000L)
            load();
    }

    @Override
    public void onClose() {
        open = false;
        super.onClose();
    }
}
