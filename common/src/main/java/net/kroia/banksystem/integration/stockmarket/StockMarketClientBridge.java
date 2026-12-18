package net.kroia.banksystem.integration.stockmarket;

import dev.architectury.platform.Platform;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.util.BankSystemLogger;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.base.GuiElement;

import java.lang.reflect.Method;

/**
 * BS-178 — reflection bridge to StockMarket's client API
 * {@code net.kroia.stockmarket.api.integration.StockMarketClientIntegration}
 * (open the trade screen, embeddable live price chart). No
 * {@code net.kroia.stockmarket.*} imports, so BankSystem runs without StockMarket.
 *
 * <p><b>Client thread only.</b> When StockMarket is missing, or is an older version
 * without this API, {@link #isAvailable()} is false and every call is a no-op.
 */
public final class StockMarketClientBridge {

    private StockMarketClientBridge() {}

    private static boolean initialized = false;
    private static boolean available = false;
    private static Method mOpenTradeScreen;
    private static Method mCreatePriceChart;
    /** BS-317: null on a StockMarket without investment accounts. */
    private static Method mIsInvestmentEnabled;
    private static Method mIsInvestmentAdmin;
    private static Method mOpenInvestmentAdminScreen;

    private static void note(Throwable t, String where) {
        try {
            BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
            BankSystemLogger log = i != null ? i.LOGGER : null;
            if (log != null) log.warn("[StockMarketClientBridge] " + where + ": " + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : (": " + t.getMessage())));
        } catch (Throwable ignored) {}
    }

    private static boolean init() {
        if (initialized) return available;
        initialized = true;
        if (!Platform.isModLoaded("stockmarket")) return false;
        try {
            Class<?> cls = Class.forName("net.kroia.stockmarket.api.integration.StockMarketClientIntegration");
            mOpenTradeScreen = cls.getMethod("openTradeScreen", ItemID.class);
            mCreatePriceChart = cls.getMethod("createPriceChart", ItemID.class);
            available = true;
            try {
                mIsInvestmentEnabled = cls.getMethod("isInvestmentEnabled");
                mIsInvestmentAdmin = cls.getMethod("isInvestmentAdmin");
                mOpenInvestmentAdminScreen = cls.getMethod("openInvestmentAdminScreen", int.class, net.minecraft.client.gui.screens.Screen.class);
            } catch (NoSuchMethodException e) {
                mIsInvestmentEnabled = mIsInvestmentAdmin = mOpenInvestmentAdminScreen = null; // older StockMarket: no investments
            }
        } catch (Throwable t) {
            // Older StockMarket without the client API: no button, no chart.
            note(t, "client API not available");
        }
        return available;
    }

    public static boolean isAvailable() {
        return init();
    }

    /** @return true when StockMarket opened its trade screen for {@code market}. */
    public static boolean openTradeScreen(ItemID market) {
        if (market == null || !init()) return false;
        try {
            return Boolean.TRUE.equals(mOpenTradeScreen.invoke(null, market));
        } catch (Throwable t) {
            note(t, "openTradeScreen");
            return false;
        }
    }

    /**
     * @return a live price chart for {@code market}, or null when unavailable. The
     *         caller must {@link #close} it when the chart leaves the screen.
     */
    public static GuiElement createPriceChart(ItemID market) {
        if (market == null || !init()) return null;
        try {
            return (GuiElement) mCreatePriceChart.invoke(null, market);
        } catch (Throwable t) {
            note(t, "createPriceChart");
            return null;
        }
    }

    /**
     * BS-317: true when StockMarket has the investment feature on (server setting) and the local player is a
     * StockMarket admin, i.e. when {@link #openInvestmentAdminScreen} will do something. False on any failure.
     */
    public static boolean canOpenInvestmentAdminScreen() {
        if (!init() || mIsInvestmentEnabled == null) return false;
        try {
            return Boolean.TRUE.equals(mIsInvestmentEnabled.invoke(null)) && Boolean.TRUE.equals(mIsInvestmentAdmin.invoke(null));
        } catch (Throwable t) {
            note(t, "canOpenInvestmentAdminScreen");
            return false;
        }
    }

    /** BS-317: opens StockMarket's investment admin screen for {@code accountNr}; {@code parent} is reopened on close. No-op when unavailable. */
    public static boolean openInvestmentAdminScreen(int accountNr, net.minecraft.client.gui.screens.Screen parent) {
        if (!init() || mOpenInvestmentAdminScreen == null) return false;
        try {
            mOpenInvestmentAdminScreen.invoke(null, accountNr, parent);
            return true;
        } catch (Throwable t) {
            note(t, "openInvestmentAdminScreen");
            return false;
        }
    }

    /** Stops the chart's price stream. */
    public static void close(GuiElement chart) {
        if (!(chart instanceof AutoCloseable c)) return;
        try {
            c.close();
        } catch (Throwable t) {
            note(t, "close chart");
        }
    }
}
