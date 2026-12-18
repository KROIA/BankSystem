package net.kroia.banksystem.integration.computercraft.cc;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.lua.MethodResult;
import dan200.computercraft.api.peripheral.IPeripheral;
import net.kroia.banksystem.integration.computercraft.drawing.DrawingLogic;
import org.jetbrains.annotations.Nullable;

/**
 * The shared Lua drawing methods of the displays (Bank Display here, the StockMarket display extends it too). The calls
 * only collect and run on the computer's own thread, so a script can issue hundreds of them without waiting for a tick;
 * render() shows them. A failed call returns {@code nil, errorText}; a missing or mistyped argument throws a Lua error.
 * <p>
 * Canvas space: pixels of the display, origin top-left, see getCanvasSize(). Chart space ({@code "chart"}): x is epoch
 * ms, y a value of the display's chart, converted on the client.
 */
public abstract class DrawingPeripheral implements IPeripheral {

    protected abstract DrawingLogic drawingLogic();

    /** Every block of one display is the same peripheral: same type and same controller position. */
    @Override
    public boolean equals(@Nullable IPeripheral other) {
        return other instanceof DrawingPeripheral p && getType().equals(p.getType()) && drawingLogic().id().equals(p.drawingLogic().id());
    }

    @LuaFunction
    public final MethodResult getId() {
        return MethodResult.of(drawingLogic().getId());
    }

    @LuaFunction
    public final MethodResult getCanvasSize() {
        return MethodResult.of(drawingLogic().getCanvasSize());
    }

    @LuaFunction
    public final MethodResult drawLine(IArguments args) throws LuaException {
        return MethodResult.of(drawingLogic().drawLine(args.getDouble(0), args.getDouble(1), args.getDouble(2), args.getDouble(3),
                args.getDouble(4), args.optString(5, null)));
    }

    /**
     * drawLineSeries(points, color [, space]): one polyline through a list of {x, y} points, one draw call. A nil or NaN
     * point leaves a gap. Moving average over closes[] (chart space, times[] in ms):
     * <pre>
     * local pts = {}
     * for i = 1, #closes do
     *   if i >= 5 then
     *     local sum = 0
     *     for j = i - 4, i do sum = sum + closes[j] end
     *     pts[i] = {times[i], sum / 5}   -- the first 4 entries stay nil: a gap
     *   end
     * end
     * display.drawLineSeries(pts, 0xFFAA00, "chart")
     * display.render()
     * </pre>
     */
    @LuaFunction
    public final MethodResult drawLineSeries(IArguments args) throws LuaException {
        return MethodResult.of(drawingLogic().drawLineSeries(args.getTable(0), args.getDouble(1), args.optString(2, null)));
    }

    @LuaFunction
    public final MethodResult drawRect(IArguments args) throws LuaException {
        return MethodResult.of(drawingLogic().drawRect(args.getDouble(0), args.getDouble(1), args.getDouble(2), args.getDouble(3),
                args.getDouble(4), args.optBoolean(5, false), args.optString(6, null)));
    }

    @LuaFunction
    public final MethodResult drawPoint(IArguments args) throws LuaException {
        return MethodResult.of(drawingLogic().drawPoint(args.getDouble(0), args.getDouble(1), args.getDouble(2), args.optString(3, null)));
    }

    @LuaFunction
    public final MethodResult drawText(IArguments args) throws LuaException {
        return MethodResult.of(drawingLogic().drawText(args.getDouble(0), args.getDouble(1), args.getString(2),
                args.getDouble(3), args.optString(4, null)));
    }

    /**
     * setPlaceholderEnabled(enabled): false hides the "Right-click to configure" text of an unconfigured screen, so a
     * script can use the whole screen without configuring it. Saved with the block; true brings the text back.
     */
    @LuaFunction
    public final MethodResult setPlaceholderEnabled(boolean enabled) {
        return MethodResult.of(drawingLogic().setPlaceholderEnabled(enabled));
    }

    @LuaFunction
    public final MethodResult isPlaceholderEnabled() {
        return MethodResult.of(drawingLogic().isPlaceholderEnabled());
    }

    @LuaFunction
    public final MethodResult render() {
        return MethodResult.of(drawingLogic().render());
    }
}
