package net.kroia.banksystem.integration.computercraft.drawing;

import net.minecraft.network.FriendlyByteBuf;
import org.jetbrains.annotations.Nullable;

/**
 * One collected draw call of a display script. Coordinates are stored unconverted, with their space: canvas = pixels
 * of the display canvas (top-left origin), chart = x time in epoch ms, y a value of the display's chart. The chart to
 * pixel conversion happens only on the client ({@link ChartSpaceMapper}), the server has no chart data.
 * <p>
 * Rect: (x1, y1) and (x2, y2) are two opposite corners. Point: (x1, y1). Text: (x1, y1) is the top-left of the text.
 */
public record DrawCall(Kind kind, boolean chart, boolean filled, double x1, double y1, double x2, double y2,
                       int color, @Nullable String text) {

    public static final int MAX_TEXT_LENGTH = 64;

    public enum Kind { LINE, RECT, POINT, TEXT }

    /** Canvas coordinates travel as float, so they are rounded to float on creation and survive a round trip unchanged. */
    public static DrawCall of(Kind kind, boolean chart, boolean filled, double x1, double y1, double x2, double y2,
                              int color, @Nullable String text) {
        if (!chart) {
            x1 = (float) x1; y1 = (float) y1; x2 = (float) x2; y2 = (float) y2;
        }
        return new DrawCall(kind, chart, filled, x1, y1, x2, y2, color, text);
    }

    void encode(FriendlyByteBuf buf) {
        buf.writeByte(kind.ordinal() | (chart ? 4 : 0) | (filled ? 8 : 0));
        coord(buf, x1);
        coord(buf, y1);
        if (kind == Kind.LINE || kind == Kind.RECT) {
            coord(buf, x2);
            coord(buf, y2);
        }
        buf.writeInt(color);
        if (kind == Kind.TEXT)
            buf.writeUtf(text == null ? "" : text, MAX_TEXT_LENGTH);
    }

    static DrawCall decode(FriendlyByteBuf buf) {
        int header = buf.readByte();
        Kind kind = Kind.values()[header & 3];
        boolean chart = (header & 4) != 0;
        boolean filled = (header & 8) != 0;
        double x1 = coord(buf, chart), y1 = coord(buf, chart), x2 = 0, y2 = 0;
        if (kind == Kind.LINE || kind == Kind.RECT) {
            x2 = coord(buf, chart);
            y2 = coord(buf, chart);
        }
        int color = buf.readInt();
        String text = kind == Kind.TEXT ? buf.readUtf(MAX_TEXT_LENGTH) : null;
        return new DrawCall(kind, chart, filled, x1, y1, x2, y2, color, text);
    }

    private void coord(FriendlyByteBuf buf, double value) {
        if (chart) buf.writeDouble(value);
        else buf.writeFloat((float) value);
    }

    private static double coord(FriendlyByteBuf buf, boolean chart) {
        return chart ? buf.readDouble() : buf.readFloat();
    }
}
