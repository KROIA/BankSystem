package net.kroia.banksystem.integration.computercraft.drawing;

import net.kroia.banksystem.integration.computercraft.LuaFailure;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * The drawing state of one display (one multi-block screen): the collected draw calls, the shown frame and the render
 * rate. Shared by every display with a drawing interface; free of Minecraft block types so it is tested as a plain class.
 * <p>
 * The draw methods only collect. {@link #render()} replaces the shown frame with the collected calls, clears the list
 * and returns the new frame for the caller to send, once. Scripts run on the computer's thread while the game thread
 * saves and syncs the shown frame, so every method is synchronized.
 */
public final class DisplayDrawing {

    /** The server limits, read on every call so a settings change applies at once. */
    public interface Limits {
        int maxDrawCallsPerFrame();
        int maxRendersPerSecond();
    }

    private static final long WINDOW_MS = 1000;

    private final Limits limits;
    private final LongSupplier clockMs;
    private final List<DrawCall> pending = new ArrayList<>();
    private final ArrayDeque<Long> renderTimes = new ArrayDeque<>();
    private DrawFrame shown = DrawFrame.EMPTY;

    public DisplayDrawing(Limits limits) {
        this(limits, () -> System.nanoTime() / 1_000_000);
    }

    public DisplayDrawing(Limits limits, LongSupplier clockMs) {
        this.limits = limits;
        this.clockMs = clockMs;
    }

    // ---------------------------------------------------------------- collecting (validated, nothing is sent)

    public synchronized void drawLine(double x1, double y1, double x2, double y2, double color, @Nullable String space) {
        boolean chart = chart(space);
        number("x1", x1); number("y1", y1); number("x2", x2); number("y2", y2);
        add(DrawCall.of(DrawCall.Kind.LINE, chart, false, x1, y1, x2, y2, argb(color), null));
    }

    /** The rect spans (x, y) to (x + w, y + h); in chart space w is ms and h value units. Negative w or h are fine. */
    public synchronized void drawRect(double x, double y, double w, double h, double color, boolean filled, @Nullable String space) {
        boolean chart = chart(space);
        number("x", x); number("y", y); number("w", w); number("h", h);
        add(DrawCall.of(DrawCall.Kind.RECT, chart, filled, x, y, x + w, y + h, argb(color), null));
    }

    public synchronized void drawPoint(double x, double y, double color, @Nullable String space) {
        boolean chart = chart(space);
        number("x", x); number("y", y);
        add(DrawCall.of(DrawCall.Kind.POINT, chart, false, x, y, 0, 0, argb(color), null));
    }

    public synchronized void drawText(double x, double y, String text, double color, @Nullable String space) {
        boolean chart = chart(space);
        number("x", x); number("y", y);
        if (text == null)
            throw new LuaFailure("text must be a string");
        if (text.length() > DrawCall.MAX_TEXT_LENGTH)
            throw new LuaFailure("text too long (max " + DrawCall.MAX_TEXT_LENGTH + " characters)");
        add(DrawCall.of(DrawCall.Kind.TEXT, chart, false, x, y, 0, 0, argb(color), text));
    }

    private void add(DrawCall call) {
        int max = limits.maxDrawCallsPerFrame();
        if (pending.size() >= max)
            throw new LuaFailure("too many draw calls (max " + max + ")");
        pending.add(call);
    }

    private static boolean chart(@Nullable String space) {
        if (space == null || space.equals("canvas"))
            return false;
        if (space.equals("chart"))
            return true;
        throw new LuaFailure("space must be \"canvas\" or \"chart\"");
    }

    private static void number(String name, double value) {
        if (Double.isNaN(value) || Double.isInfinite(value))
            throw new LuaFailure(name + " must be a finite number");
    }

    /** 0xRRGGBB is opaque, 0xAARRGGBB (above 0xFFFFFF) carries its alpha. */
    private static int argb(double color) {
        if (Double.isNaN(color) || color < 0 || color > 0xFFFFFFFFL || color != Math.floor(color))
            throw new LuaFailure("color must be a whole number from 0 to 0xFFFFFFFF (0xRRGGBB or 0xAARRGGBB)");
        long c = (long) color;
        return (int) (c <= 0xFFFFFFL ? c | 0xFF000000L : c);
    }

    // ---------------------------------------------------------------- frame

    /**
     * Makes the collected calls the shown frame and clears the list; an empty list shows an empty frame, which clears the
     * drawing. A refused render keeps the collected calls.
     *
     * @return the new frame, to send once to the players tracking the display
     * @throws LuaFailure "render() called too often (max N per second)"
     */
    public synchronized DrawFrame render() {
        long now = clockMs.getAsLong();
        while (!renderTimes.isEmpty() && now - renderTimes.peekFirst() >= WINDOW_MS)
            renderTimes.pollFirst();
        int max = limits.maxRendersPerSecond();
        if (renderTimes.size() >= max)
            throw new LuaFailure("render() called too often (max " + max + " per second)");
        renderTimes.addLast(now);
        shown = new DrawFrame(pending);
        pending.clear();
        return shown;
    }

    public synchronized DrawFrame shown() {
        return shown;
    }

    /** Replaces the shown frame without touching the collected calls (load, client receive). @return true if it changed */
    public synchronized boolean setShown(DrawFrame frame) {
        if (shown.equals(frame))
            return false;
        shown = frame;
        return true;
    }

    public synchronized int pendingCount() {
        return pending.size();
    }
}
