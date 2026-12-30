package net.kroia.banksystem.integration.stockmarket;

import dev.architectury.platform.Platform;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.util.BankSystemLogger;
import net.kroia.banksystem.util.ItemID;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * Task #1 (v2.1.0) — Reflection-based soft-dependency bridge to the StockMarket
 * Market Creation API. This class deliberately contains NO {@code net.kroia.stockmarket.*}
 * imports so BankSystem builds and runs cleanly without StockMarket on the classpath.
 *
 * <p>All methods are <b>server-thread only</b> (SM contract). Callers must marshal.
 */
public final class StockMarketBridge {

    private StockMarketBridge() {}

    // ---- reflection cache ----
    private static volatile boolean initialized = false;
    private static volatile boolean available   = false;
    private static volatile boolean warnedOnce  = false;

    private static Method   mGetAPI;
    private static Method   mGetIntegration;
    private static Method   mOpenMarket;
    private static Method   mMarketExistsFor;
    private static Method   mCloseMarket;
    private static Method   mSetMarketOpen;
    private static Method   mIsMarketOpen;
    /** BS-282: SM-354 reason overloads; null on an older StockMarket. */
    private static Method   mSetMarketOpenReason;
    private static Method   mGetCloseReason;
    /** BS-317: null on a StockMarket without investment accounts. */
    private static Method   mCloseInvestmentAccount;
    /** BS-382: null on a StockMarket that doesn't tell whether its saved data was read. */
    private static Method   mIsAccountDataReadable;
    /** BS-382: in-game tests replace the SM answer; null in production. */
    private static volatile java.util.function.BooleanSupplier accountDataTestHook;
    /** BS-330: SM-492 trading currency; null on a StockMarket without it. Only the Method is cached, never the value. */
    private static Method   mGetTradingCurrency;
    /** BS-330: in-game tests replace the SM answer; null in production. */
    private static volatile java.util.function.Supplier<ItemID> tradingCurrencyTestHook;
    /** BS-317: in-game tests observe the close call without StockMarket; null in production. */
    private static volatile java.util.function.IntConsumer closeInvestmentTestHook;
    private static Method   mResultStatus;
    private static Method   mResultReason;
    private static Constructor<?> ctorMarketConfig;

    public enum Status { SUCCESS, ALREADY_EXISTS, ITEM_BLACKLISTED, FAILED, UNAVAILABLE }
    public record OpenResult(Status status, String reason) {}
    public enum MarketExists { YES, NO, UNAVAILABLE }
    /** Pause/resume state — YES = market exists AND open for trading; NO = exists but paused; UNAVAILABLE = no market or SM absent. */
    public enum MarketOpen   { YES, NO, UNAVAILABLE }

    private static BankSystemLogger logger() {
        try {
            BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
            return i != null ? i.LOGGER : null;
        } catch (Throwable t) { return null; }
    }

    private static void note(Throwable t, String where) {
        BankSystemLogger log = logger();
        String msg = "[StockMarketBridge] " + where + ": " + t.getClass().getSimpleName()
                + (t.getMessage() == null ? "" : (": " + t.getMessage()));
        if (log == null) return;
        if (!warnedOnce) { warnedOnce = true; log.warn(msg); }
        else log.debug(msg);
    }

    private static synchronized boolean initReflection() {
        if (initialized) return available;
        initialized = true;
        try {
            if (!Platform.isModLoaded("stockmarket")) return false;

            Class<?> smMod       = Class.forName("net.kroia.stockmarket.StockMarketMod");
            Class<?> apiCls      = Class.forName("net.kroia.stockmarket.api.StockMarketAPI");
            Class<?> integCls    = Class.forName("net.kroia.stockmarket.api.integration.IStockMarketIntegration");
            Class<?> cfgCls      = Class.forName("net.kroia.stockmarket.api.integration.MarketConfig");
            Class<?> resultCls   = Class.forName("net.kroia.stockmarket.api.integration.MarketOpenResult$Result");

            mGetAPI          = smMod.getMethod("getAPI");
            mGetIntegration  = apiCls.getMethod("getIntegration");
            mOpenMarket      = integCls.getMethod("openMarket", ItemID.class, cfgCls);
            mMarketExistsFor = integCls.getMethod("marketExistsFor", ItemID.class);
            mCloseMarket     = integCls.getMethod("closeMarket", ItemID.class);
            mSetMarketOpen   = integCls.getMethod("setMarketOpen", ItemID.class, boolean.class);
            mIsMarketOpen    = integCls.getMethod("isMarketOpen", ItemID.class);
            mResultStatus    = resultCls.getMethod("status");
            mResultReason    = resultCls.getMethod("reason");
            ctorMarketConfig = cfgCls.getConstructor(boolean.class, float.class, float.class, boolean.class);
            mSetMarketOpenReason = optionalMethod(integCls, "setMarketOpen", ItemID.class, boolean.class, String.class);
            mGetCloseReason      = optionalMethod(integCls, "getMarketCloseReason", ItemID.class);
            mCloseInvestmentAccount = optionalMethod(integCls, "closeInvestmentAccount", int.class);
            mIsAccountDataReadable = optionalMethod(integCls, "isAccountDataReadable");
            mGetTradingCurrency = optionalMethod(integCls, "getTradingCurrency");

            available = true;
            return true;
        } catch (NoClassDefFoundError | ClassNotFoundException e) {
            note(e, "init (SM classes not on classpath)");
            return false;
        } catch (Throwable t) {
            note(t, "init");
            return false;
        }
    }

    private static Method optionalMethod(Class<?> cls, String name, Class<?>... params) {
        try { return cls.getMethod(name, params); } catch (NoSuchMethodException e) { return null; }
    }

    /** BS-282: true when the loaded StockMarket supports close reasons (SM-354). */
    public static boolean hasCloseReasonApi() {
        return initReflection() && mSetMarketOpenReason != null && mGetCloseReason != null;
    }

    private static Object getIntegration() {
        try {
            Object api = mGetAPI.invoke(null);
            if (api == null) return null;
            return mGetIntegration.invoke(api);
        } catch (Throwable t) {
            note(t, "getIntegration");
            return null;
        }
    }

    public static boolean isAvailable() {
        if (!Platform.isModLoaded("stockmarket")) return false;
        if (!initReflection()) return false;
        return getIntegration() != null;
    }

    public static MarketExists marketExistsFor(ItemID subject) {
        if (subject == null) return MarketExists.UNAVAILABLE;
        if (!initReflection()) return MarketExists.UNAVAILABLE;
        Object integ = getIntegration();
        if (integ == null) return MarketExists.UNAVAILABLE;
        try {
            boolean b = (boolean) mMarketExistsFor.invoke(integ, subject);
            return b ? MarketExists.YES : MarketExists.NO;
        } catch (NoClassDefFoundError e) {
            note(e, "marketExistsFor");
            return MarketExists.UNAVAILABLE;
        } catch (Throwable t) {
            note(t, "marketExistsFor");
            return MarketExists.UNAVAILABLE;
        }
    }

    /**
     * Open a share-style market: no synthetic orderbook, no plugin auto-subscribe,
     * abundance zero, starting price = {@code initialPrice}.
     */
    public static OpenResult openMarket(ItemID subject, float initialPrice) {
        if (subject == null) return new OpenResult(Status.UNAVAILABLE, "null subject");
        if (!initReflection()) return new OpenResult(Status.UNAVAILABLE, "SM not present");
        Object integ = getIntegration();
        if (integ == null) return new OpenResult(Status.UNAVAILABLE, "SM integration null");
        try {
            Object cfg = ctorMarketConfig.newInstance(false, initialPrice, 0.0f, true);
            Object result = mOpenMarket.invoke(integ, subject, cfg);
            if (result == null) return new OpenResult(Status.FAILED, "null result");
            Object statusEnum = mResultStatus.invoke(result);
            Object reasonObj  = mResultReason.invoke(result);
            String name = statusEnum == null ? "FAILED" : ((Enum<?>) statusEnum).name();
            Status mapped = switch (name) {
                case "SUCCESS" -> Status.SUCCESS;
                case "ALREADY_EXISTS" -> Status.ALREADY_EXISTS;
                case "ITEM_BLACKLISTED" -> Status.ITEM_BLACKLISTED;
                default -> Status.FAILED;
            };
            return new OpenResult(mapped, reasonObj == null ? null : reasonObj.toString());
        } catch (NoClassDefFoundError e) {
            note(e, "openMarket");
            return new OpenResult(Status.UNAVAILABLE, e.getClass().getSimpleName());
        } catch (Throwable t) {
            note(t, "openMarket");
            return new OpenResult(Status.FAILED, t.getClass().getSimpleName());
        }
    }

    public static boolean closeMarket(ItemID subject) {
        if (subject == null) return false;
        if (!initReflection()) return false;
        Object integ = getIntegration();
        if (integ == null) return false;
        try {
            mCloseMarket.invoke(integ, subject);
            return true;
        } catch (NoClassDefFoundError e) {
            note(e, "closeMarket");
            return false;
        } catch (Throwable t) {
            note(t, "closeMarket");
            return false;
        }
    }

    /**
     * Pause / resume trading on an existing market via {@code IStockMarketIntegration.setMarketOpen}.
     * DESTRUCTIVE when {@code open == false}: SM cancels every open player order
     * (refunds locked balances via the banking system) and hides the market from
     * the client trade screen. Resuming reopens the market with an empty order book.
     * Returns {@code true} when SM was reachable and the call was made;
     * {@code false} when SM is not present or the reflected call failed. A
     * {@code false} return does NOT distinguish between "no market exists" and
     * "SM unavailable" — the underlying API treats no-market as a no-op.
     */
    public static boolean setMarketOpen(ItemID subject, boolean open) {
        return setMarketOpen(subject, open, null);
    }

    /**
     * BS-282: like {@link #setMarketOpen(ItemID, boolean)} with a close reason (a BankSystem translation key,
     * null = plain maintenance). Falls back to the 2-arg call on a StockMarket without reasons.
     */
    public static boolean setMarketOpen(ItemID subject, boolean open, String reasonKey) {
        if (subject == null) return false;
        if (!initReflection()) return false;
        Object integ = getIntegration();
        if (integ == null) return false;
        try {
            if (mSetMarketOpenReason != null) mSetMarketOpenReason.invoke(integ, subject, open, reasonKey);
            else mSetMarketOpen.invoke(integ, subject, open);
            return true;
        } catch (NoClassDefFoundError e) {
            note(e, "setMarketOpen");
            return false;
        } catch (Throwable t) {
            note(t, "setMarketOpen");
            return false;
        }
    }

    /**
     * Query whether an existing market is currently open for trading.
     * Returns {@link MarketOpen#YES} only when a market exists AND is open;
     * {@link MarketOpen#NO} when a market exists but is paused;
     * {@link MarketOpen#UNAVAILABLE} when no market exists or SM is absent.
     */
    public static MarketOpen isMarketOpen(ItemID subject) {
        if (subject == null) return MarketOpen.UNAVAILABLE;
        if (!initReflection()) return MarketOpen.UNAVAILABLE;
        Object integ = getIntegration();
        if (integ == null) return MarketOpen.UNAVAILABLE;
        try {
            // isMarketOpen returns false for both "no market" and "paused". We
            // distinguish them by first checking existence.
            boolean exists = (boolean) mMarketExistsFor.invoke(integ, subject);
            if (!exists) return MarketOpen.UNAVAILABLE;
            boolean open = (boolean) mIsMarketOpen.invoke(integ, subject);
            return open ? MarketOpen.YES : MarketOpen.NO;
        } catch (NoClassDefFoundError e) {
            note(e, "isMarketOpen");
            return MarketOpen.UNAVAILABLE;
        } catch (Throwable t) {
            note(t, "isMarketOpen");
            return MarketOpen.UNAVAILABLE;
        }
    }

    /** BS-317: test seam. Called with the account number by every {@link #closeInvestmentAccount}; null removes it. */
    public static void setCloseInvestmentTestHook(java.util.function.IntConsumer hook) {
        closeInvestmentTestHook = hook;
    }

    /**
     * BS-317: asks StockMarket to close the investment account of {@code accountNr}: all positions are closed and the
     * money is deposited into the bank account. Called by BankSystem before it deletes an account or pays out a removed
     * user, so the normal flow then handles the money. Server thread, master only. A no-op when StockMarket (or a
     * version without investment accounts) is absent; never throws.
     */
    public static void closeInvestmentAccount(int accountNr) {
        // SM-446: a locked bank account must not refuse the system payout of its investment money
        net.kroia.banksystem.banking.ledger.AccountFreeze.duringSystemClose(accountNr, () -> {
            java.util.function.IntConsumer hook = closeInvestmentTestHook;
            if (hook != null) hook.accept(accountNr);
            if (!initReflection() || mCloseInvestmentAccount == null) return;
            Object integ = getIntegration();
            if (integ == null) return;
            try {
                mCloseInvestmentAccount.invoke(integ, accountNr);
            } catch (Throwable t) {
                note(t, "closeInvestmentAccount");
            }
        });
    }

    /** BS-382: test seam for {@link #isAccountDataReadable}; null removes it. */
    public static void setAccountDataTestHook(java.util.function.BooleanSupplier hook) {
        accountDataTestHook = hook;
    }

    /**
     * BS-382: false while StockMarket could not read its saved markets or investments, or gives no answer: orders and
     * investments of an account may exist that nobody can close now, so no account may be deleted. True without
     * StockMarket and with a version that doesn't have the call. Server thread, master only; never throws.
     */
    public static boolean isAccountDataReadable() {
        java.util.function.BooleanSupplier hook = accountDataTestHook;
        if (hook != null) return hook.getAsBoolean();
        if (!initReflection() || mIsAccountDataReadable == null) return true;
        Object integ = getIntegration();
        if (integ == null) return false;
        try {
            return (boolean) mIsAccountDataReadable.invoke(integ);
        } catch (Throwable t) {
            note(t, "isAccountDataReadable");
            return false;
        }
    }

    /** BS-282: why the market is closed (a translation key), or null when open / plain pause / unsupported. */
    public static String getMarketCloseReason(ItemID subject) {
        if (subject == null || !initReflection() || mGetCloseReason == null) return null;
        Object integ = getIntegration();
        if (integ == null) return null;
        try {
            Object r = mGetCloseReason.invoke(integ, subject);
            return r == null ? null : r.toString();
        } catch (Throwable t) {
            note(t, "getMarketCloseReason");
            return null;
        }
    }

    /** BS-330: test seam for {@link #getTradingCurrency}; null removes it. */
    public static void setTradingCurrencyTestHook(java.util.function.Supplier<ItemID> hook) {
        tradingCurrencyTestHook = hook;
    }

    /**
     * BS-330: StockMarket's trading currency (SM-492). Asked on every call, never cached: a slave's answer changes
     * once the master has answered. Returns {@code ItemID.INVALID_ID} when StockMarket is absent, too old (no such
     * method) or does not know one; callers then fall back to banksystem:money. Never null, never throws.
     */
    public static ItemID getTradingCurrency() {
        java.util.function.Supplier<ItemID> hook = tradingCurrencyTestHook;
        if (hook != null) {
            ItemID r = hook.get();
            return r == null ? ItemID.INVALID_ID : r;
        }
        if (!initReflection() || mGetTradingCurrency == null) return ItemID.INVALID_ID;
        Object integ = getIntegration();
        if (integ == null) return ItemID.INVALID_ID;
        try {
            return mGetTradingCurrency.invoke(integ) instanceof ItemID id ? id : ItemID.INVALID_ID;
        } catch (Throwable t) {
            note(t, "getTradingCurrency");
            return ItemID.INVALID_ID;
        }
    }
}
