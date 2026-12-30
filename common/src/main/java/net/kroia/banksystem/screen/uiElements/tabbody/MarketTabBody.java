package net.kroia.banksystem.screen.uiElements.tabbody;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.company.AsyncCompanyManager;
import net.kroia.banksystem.integration.stockmarket.StockMarketClientBridge;
import net.kroia.banksystem.screen.custom.CompanyManagementScreen;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.screens.InfoScreen;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * Task #51 / Task #1 (v2.1.0, spec §5) — Market tab: create / pause-resume a StockMarket market for the company's
 * share item. Closing it for good is in the Danger Zone tab.
 *
 * <p>Three-state FSM ({@code LOADING → UNAVAILABLE | NO_MARKET | HAS_MARKET}); on
 * {@code HAS_MARKET} an additional {@code marketOpen} boolean toggles the
 * Pause / Resume button. All widgets are created once and shown / hidden per
 * state; positions are set with explicit {@code setBounds} in
 * {@link #layoutChanged()} (spec §5.5).
 *
 * <p>BS-178: with StockMarket's client API present, {@code HAS_MARKET} also shows an
 * "Open in StockMarket" button and SM's live price chart. The chart holds a price
 * stream: it is closed in {@link #closeChart()} (state change, tab rebuild and
 * {@link CompanyManagementScreen#removed()}) and reopened by {@link #openChart()}.
 */
public class MarketTabBody extends TabBody {

    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".company_management_screen.";

    private enum MarketState { LOADING, UNAVAILABLE, NO_MARKET, HAS_MARKET }

    private final Label statusLabel;
    private final Label priceLabel;
    private final TextBox priceBox;
    private final Button createButton;
    private final Button pauseResumeButton;
    private final Button openInStockMarketButton;
    /** SM live price chart (AutoCloseable); null unless HAS_MARKET on the shown screen. */
    private GuiElement chart;
    /** Share ItemID the server keys the market by (from the HAS_MARKET reply); never looked up locally. */
    private ItemID marketItemId = ItemID.INVALID_ID;

    private final boolean authorised;
    private final boolean smClientApi;

    private MarketState state = MarketState.LOADING;
    private boolean marketOpen = true;

    public MarketTabBody(CompanyManagementScreen screen) {
        super(screen);
        this.authorised = screen.canManageNow() || screen.isFounderNow();
        this.smClientApi = StockMarketClientBridge.isAvailable();

        statusLabel = new Label(tr("market_checking"));
        statusLabel.setAlignment(Label.Alignment.LEFT);

        priceLabel = new Label(tr("initial_price") + ":");
        priceLabel.setAlignment(Label.Alignment.RIGHT);
        priceBox = new TextBox();
        priceBox.setText("100");
        priceBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 9, 2));
        priceBox.setHoverTooltipSupplier(() -> tr("initial_price_hint"));

        createButton = new Button(tr("create_market"), this::onCreate);
        pauseResumeButton = new Button(tr("pause_trading"), this::onPauseResume);
        openInStockMarketButton = new Button(tr("open_in_stockmarket"), this::onOpenInStockMarket);

        addChild(statusLabel);
        addChild(priceLabel);
        addChild(priceBox);
        addChild(createButton);
        addChild(pauseResumeButton);
        addChild(openInStockMarketButton);

        applyState(MarketState.LOADING);
        refreshState();
    }

    private static String tr(String key) {
        return Component.translatable(PREFIX + key).getString();
    }

    // ------------------------------------------------------------------
    // FSM
    // ------------------------------------------------------------------

    /** Spec §5.4 — re-probe authoritative SM state and re-render. */
    private void refreshState() {
        AsyncCompanyManager.marketExistsForCompanyAsync(screen.getCompanyId())
                .thenAccept(out -> onClientThread(() -> {
                    int existsCode = out == null ? AsyncCompanyManager.MARKET_EXISTS_UNAV : out.code();
                    switch (existsCode) {
                        case AsyncCompanyManager.MARKET_EXISTS_YES -> {
                            marketItemId = out.shareItemId() == null ? ItemID.INVALID_ID : out.shareItemId();
                            applyState(MarketState.HAS_MARKET);
                            refreshOpenFlag();
                        }
                        case AsyncCompanyManager.MARKET_EXISTS_NO -> applyState(MarketState.NO_MARKET);
                        default -> applyState(MarketState.UNAVAILABLE);
                    }
                }));
    }

    private void refreshOpenFlag() {
        AsyncCompanyManager.isMarketOpenAsync(screen.getCompanyId())
                .thenAccept(code -> onClientThread(() -> {
                    marketOpen = code != null && code == AsyncCompanyManager.MARKET_OPEN_YES;
                    pauseResumeButton.setText(marketOpen ? tr("pause_trading") : tr("resume_trading"));
                    if (!marketOpen) refreshCloseReason();
                }));
    }

    /** BS-282 — shows why the market was closed (e.g. share duplication) in the status line. */
    private void refreshCloseReason() {
        AsyncCompanyManager.getMarketCloseReasonAsync(screen.getCompanyId())
                .thenAccept(reason -> onClientThread(() -> {
                    if (state == MarketState.HAS_MARKET && !marketOpen && !reason.isEmpty())
                        statusLabel.setText(Component.translatable(reason).getString());
                }));
    }

    private void applyState(MarketState newState) {
        state = newState;
        boolean noMarket = state == MarketState.NO_MARKET;
        boolean hasMarket = state == MarketState.HAS_MARKET;
        priceLabel.setEnabled(noMarket);
        priceBox.setEnabled(noMarket && authorised);
        createButton.setEnabled(noMarket);
        setAllowed(createButton, authorised, tr("market_no_permission"));
        pauseResumeButton.setEnabled(hasMarket);
        setAllowed(pauseResumeButton, authorised, tr("market_no_permission"));
        openInStockMarketButton.setEnabled(hasMarket && smClientApi && hasMarketItemId());
        statusLabel.setText(switch (state) {
            case LOADING -> tr("market_checking");
            case UNAVAILABLE -> tr("market_unavailable");
            case NO_MARKET -> tr("market_not_created");
            case HAS_MARKET -> tr("market_exists");
        });
        if (hasMarket) openChart(); else closeChart();
        layoutChangedInternal();
    }

    // ------------------------------------------------------------------
    // StockMarket client integration (BS-178)
    // ------------------------------------------------------------------

    private boolean hasMarketItemId() {
        return marketItemId != null && marketItemId.getShort() != ItemID.INVALID_ID.getShort();
    }

    /** Adds SM's live price chart when the market exists and this body is on screen. Idempotent. */
    public void openChart() {
        if (chart != null || state != MarketState.HAS_MARKET || !smClientApi || !hasMarketItemId()) return;
        // A late async state update on a hidden screen or a replaced body must not start a stream.
        if (net.kroia.modutilities.gui.client.ClientCompat.screen() != screen || !screen.isMarketBody(this)) return;
        chart = StockMarketClientBridge.createPriceChart(marketItemId);
        if (chart == null) return;
        addChild(chart);
        layoutChangedInternal();
    }

    /** Removes the chart and closes its price stream. Safe to call any time. */
    public void closeChart() {
        if (chart == null) return;
        GuiElement old = chart;
        chart = null;
        removeChild(old);
        StockMarketClientBridge.close(old);
        layoutChangedInternal();
    }

    private void onOpenInStockMarket() {
        ItemID market = marketItemId;
        // SM swaps the screen itself: run after the click pass (see BankSystemGuiScreen.switchScreen).
        BankSystemGuiScreen.runLater(() -> {
            if (!StockMarketClientBridge.openTradeScreen(market)) statusLabel.setText(tr("market_not_on_client"));
        });
    }

    // ------------------------------------------------------------------
    // Actions
    // ------------------------------------------------------------------

    private void onCreate() {
        float price;
        try {
            price = Float.parseFloat(priceBox.getText());
        } catch (NumberFormatException e) {
            price = 0f;
        }
        if (price <= 0f) {
            popup(tr("error_title"), tr("invalid_price"));
            return;
        }
        AsyncCompanyManager.openShareMarketAsync(screen.getCompanyId(), price, screen.callerUUID())
                .thenAccept(out -> onClientThread(() -> {
                    int status = out == null ? AsyncCompanyManager.SM_STATUS_UNAVAILABLE : out.status();
                    if (status == AsyncCompanyManager.SM_STATUS_SUCCESS) {
                        popup(tr("tab.market"), tr("create_market_success"));
                    } else {
                        popup(tr("error_title"), errorText(status));
                    }
                    refreshState();
                }));
    }

    static String errorText(int status) {
        return switch (status) {
            case AsyncCompanyManager.SM_STATUS_ALREADY_EXISTS -> tr("create_market_already_exists");
            case AsyncCompanyManager.SM_STATUS_ITEM_BLACKLISTED -> tr("create_market_blacklisted");
            case AsyncCompanyManager.SM_STATUS_NO_PERMISSION -> tr("market_no_permission");
            case AsyncCompanyManager.SM_STATUS_NOT_FOUND -> tr("market_not_found");
            case AsyncCompanyManager.SM_STATUS_UNAVAILABLE -> tr("market_unavailable");
            default -> tr("create_market_failed");
        };
    }

    private void onPauseResume() {
        if (!authorised) return;
        if (!marketOpen) {
            setOpen(true); // resuming can be undone, so it does not ask
            return;
        }
        BankSystemGuiScreen.switchScreen(new QuestionScreen(screen, tr("pause_trading"), tr("pause_confirm_msg"),
                tr("pause_trading"), () -> setOpen(false)).danger());
    }

    private void setOpen(boolean open) {
        AsyncCompanyManager.setMarketOpenAsync(screen.getCompanyId(), open, screen.callerUUID())
                .thenAccept(out -> onClientThread(() -> {
                    int status = out == null ? AsyncCompanyManager.SM_STATUS_UNAVAILABLE : out.status();
                    if (status != AsyncCompanyManager.SM_STATUS_SUCCESS) {
                        popup(tr("error_title"), errorText(status));
                    }
                    // Spec §5.4 — reconcile with authoritative SM state.
                    refreshState();
                }));
    }

    private void popup(String title, String message) {
        BankSystemGuiScreen.switchScreen(new InfoScreen(screen, title, message));
    }

    // ------------------------------------------------------------------
    // Layout (spec §5.5 — explicit positions, no list view)
    // ------------------------------------------------------------------

    @Override
    protected void layoutChanged() {
        int w = getWidth();
        int inputX = PADDING + LABEL_WIDTH + ROW_SPACING;
        int y = PADDING;
        statusLabel.setBounds(PADDING, y, w - 2 * PADDING, ROW_HEIGHT);
        y += ROW_HEIGHT + ROW_SPACING;
        if (state == MarketState.NO_MARKET) {
            priceLabel.setBounds(PADDING, y, LABEL_WIDTH, ROW_HEIGHT);
            priceBox.setBounds(inputX, y, Math.min(120, w - inputX - PADDING), ROW_HEIGHT);
            y += ROW_HEIGHT + ROW_SPACING;
            createButton.setBounds(w - PADDING - 140, y, 140, ROW_HEIGHT);
        } else if (state == MarketState.HAS_MARKET) {
            int buttonWidth = Math.min(160, (w - 2 * PADDING - ROW_SPACING) / 2);
            pauseResumeButton.setBounds(PADDING, y, buttonWidth, ROW_HEIGHT);
            openInStockMarketButton.setBounds(w - PADDING - buttonWidth, y, buttonWidth, ROW_HEIGHT);
            y += ROW_HEIGHT + SECTION_SPACING * 2;
            if (chart != null) {
                // Chart fills the space below the buttons.
                chart.setBounds(PADDING, y, w - 2 * PADDING, Math.max(60, getHeight() - y - PADDING));
            }
        }
    }
}
