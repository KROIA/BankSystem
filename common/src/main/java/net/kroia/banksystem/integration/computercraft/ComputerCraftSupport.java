package net.kroia.banksystem.integration.computercraft;

import dev.architectury.platform.Platform;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.integration.computercraft.drawing.DisplayDrawing;
import net.kroia.banksystem.util.BankSystemLogger;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Entry point of the CC: Tweaked integration, free of CC classes so it loads without CC. The blocks that talk to
 * computers (Bank Interface here, Market Interface in StockMarket) stay registered without CC; only the peripheral classes
 * in {@code integration.computercraft.cc} need it, and the loader glue touches those only when {@link #isInstalled()}.
 * <p>
 * Convention for every Lua method of a block: check {@link #refusal(UUID)} first, then return {@code nil, errorText} on any
 * failure ({@link LuaResult}). Invalid arguments are the exception: they throw a Lua error.
 */
public final class ComputerCraftSupport {

    public static final String MOD_ID = "computercraft";
    public static final String ERR_DISABLED = "disabled on this server";
    public static final String ERR_NO_OWNER = "no owner";

    private static BankSystemModBackend.Instances BACKEND_INSTANCES;

    public static void setBackend(BankSystemModBackend.Instances backend) {
        BACKEND_INSTANCES = backend;
    }

    private ComputerCraftSupport() {}

    /** BS-322: one INFO line once the peripherals are registered, so a log shows the integration is active. */
    public static void logActive() {
        if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.LOGGER != null)
            BACKEND_INSTANCES.LOGGER.info("[ComputerCraft] integration active: Bank Interface and Bank Display peripherals registered");
    }

    /** True when CC: Tweaked is loaded. Gate every reference to a {@code cc} class with this. */
    public static boolean isInstalled() {
        return Platform.isModLoaded(MOD_ID);
    }

    /** The admin setting Integrations.COMPUTERCRAFT_ENABLED, read on every call (no restart needed). */
    public static boolean isEnabled() {
        return BACKEND_INSTANCES != null && BACKEND_INSTANCES.SERVER_SETTINGS != null
                && BACKEND_INSTANCES.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.get();
    }

    /** The display drawing limits from the admin settings (read per call); the defaults until the backend is up. */
    public static final DisplayDrawing.Limits DISPLAY_LIMITS = new DisplayDrawing.Limits() {
        @Override public int maxDrawCallsPerFrame() {
            return BACKEND_INSTANCES != null && BACKEND_INSTANCES.SERVER_SETTINGS != null
                    ? BACKEND_INSTANCES.SERVER_SETTINGS.INTEGRATIONS.DISPLAY_MAX_DRAW_CALLS.get() : 256;
        }
        @Override public int maxSeriesPoints() {
            return BACKEND_INSTANCES != null && BACKEND_INSTANCES.SERVER_SETTINGS != null
                    ? BACKEND_INSTANCES.SERVER_SETTINGS.INTEGRATIONS.DISPLAY_MAX_SERIES_POINTS.get() : 1024;
        }
        @Override public int maxRendersPerSecond() {
            return BACKEND_INSTANCES != null && BACKEND_INSTANCES.SERVER_SETTINGS != null
                    ? BACKEND_INSTANCES.SERVER_SETTINGS.INTEGRATIONS.DISPLAY_MAX_RENDERS_PER_SECOND.get() : 5;
        }
    };

    /** @return why a call of a block owned by {@code owner} must be refused ("disabled on this server", "no owner"), or null */
    public static @Nullable String refusal(@Nullable UUID owner) {
        if (!isEnabled())
            return ERR_DISABLED;
        if (owner == null)
            return ERR_NO_OWNER;
        return null;
    }

    static BankSystemLogger logger() {
        return BACKEND_INSTANCES.LOGGER;
    }
}
