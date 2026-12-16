package net.kroia.banksystem.integration.computercraft.drawing;

import net.kroia.banksystem.integration.computercraft.ComputerCraftSupport;
import net.kroia.banksystem.integration.computercraft.LuaFailure;
import net.kroia.banksystem.integration.computercraft.LuaResult;
import org.jetbrains.annotations.Nullable;

import java.util.function.Supplier;

/**
 * The shared Lua drawing methods of the displays as plain Java (testable without CC: Tweaked). Every method answers
 * the Lua return values: {@code true} (or the values) on success, {@code nil, errorText} on a refusal. The calls are
 * synchronous and thread-safe, so a script can issue hundreds per tick; only render() reaches the game thread.
 */
public final class DrawingLogic {

    private final DrawingHost host;

    public DrawingLogic(DrawingHost host) {
        this.host = host;
    }

    /** getCanvasSize() -> width, height in canvas units */
    public Object[] getCanvasSize() {
        return run(() -> {
            int[] size = host.canvasSize();
            return new Object[]{size[0], size[1]};
        });
    }

    /** getId() -> "x,y,z" of the whole screen, the same for every block of one display */
    public Object[] getId() {
        return run(() -> new Object[]{id()});
    }

    /** The display id without the enabled check (peripheral equality). */
    public String id() {
        var pos = host.displayPos();
        return pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    /** drawLine(x1, y1, x2, y2, color [, space]) */
    public Object[] drawLine(double x1, double y1, double x2, double y2, double color, @Nullable String space) {
        return run(() -> { host.drawing().drawLine(x1, y1, x2, y2, color, space); return LuaResult.ok(true); });
    }

    /** drawLineSeries(points, color [, space]): points = list of {x, y}; a nil or NaN point breaks the line */
    public Object[] drawLineSeries(java.util.Map<?, ?> points, double color, @Nullable String space) {
        return run(() -> { host.drawing().drawLineSeries(points, color, space); return LuaResult.ok(true); });
    }

    /** drawRect(x, y, w, h, color [, filled [, space]]) */
    public Object[] drawRect(double x, double y, double w, double h, double color, boolean filled, @Nullable String space) {
        return run(() -> { host.drawing().drawRect(x, y, w, h, color, filled, space); return LuaResult.ok(true); });
    }

    /** drawPoint(x, y, color [, space]) */
    public Object[] drawPoint(double x, double y, double color, @Nullable String space) {
        return run(() -> { host.drawing().drawPoint(x, y, color, space); return LuaResult.ok(true); });
    }

    /** drawText(x, y, text, color [, space]) */
    public Object[] drawText(double x, double y, String text, double color, @Nullable String space) {
        return run(() -> { host.drawing().drawText(x, y, text, color, space); return LuaResult.ok(true); });
    }

    /** setPlaceholderEnabled(enabled): BS-338, false hides the "Right-click to configure" text of an unconfigured screen */
    public Object[] setPlaceholderEnabled(boolean enabled) {
        return run(() -> { host.setPlaceholderEnabled(enabled); return LuaResult.ok(true); });
    }

    /** isPlaceholderEnabled() -> bool */
    public Object[] isPlaceholderEnabled() {
        return run(() -> new Object[]{host.isPlaceholderEnabled()});
    }

    /** render(): shows the collected calls (replacing the shown frame) and sends them once */
    public Object[] render() {
        return run(() -> {
            host.sendFrame(host.drawing().render());
            return LuaResult.ok(true);
        });
    }

    private Object[] run(Supplier<Object[]> body) {
        if (!ComputerCraftSupport.isEnabled())
            return LuaResult.error(ComputerCraftSupport.ERR_DISABLED);
        try {
            return body.get();
        } catch (LuaFailure e) {
            return LuaResult.error(e.getMessage());
        }
    }
}
