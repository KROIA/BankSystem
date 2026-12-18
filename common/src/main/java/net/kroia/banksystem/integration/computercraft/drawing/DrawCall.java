package net.kroia.banksystem.integration.computercraft.drawing;

import net.minecraft.network.FriendlyByteBuf;
import org.jetbrains.annotations.Nullable;

/**
 * One collected draw call of a display script. Coordinates are stored unconverted, with their space: canvas = pixels
 * of the display canvas (top-left origin), chart = x time in epoch ms, y a value of the display's chart. The chart to
 * pixel conversion happens only on the client ({@link ChartSpaceMapper}), the server has no chart data.
 * <p>
 * Rect: (x1, y1) and (x2, y2) are two opposite corners. Point: (x1, y1). Text: (x1, y1) is the top-left of the text.
 * Series: {@code points} = x0, y0, x1, y1, ... of one polyline; a NaN pair is a gap that breaks the line.
 */
public record DrawCall(Kind kind, boolean chart, boolean filled, double x1, double y1, double x2, double y2,
                       int color, @Nullable String text, double @Nullable [] points) {

    public static final int MAX_TEXT_LENGTH = 64;
    private static final int SERIES_BIT = 16;

    public enum Kind { LINE, RECT, POINT, TEXT, SERIES }

    /** Canvas coordinates travel as float, so they are rounded to float on creation and survive a round trip unchanged. */
    public static DrawCall of(Kind kind, boolean chart, boolean filled, double x1, double y1, double x2, double y2,
                              int color, @Nullable String text) {
        if (!chart) {
            x1 = (float) x1; y1 = (float) y1; x2 = (float) x2; y2 = (float) y2;
        }
        return new DrawCall(kind, chart, filled, x1, y1, x2, y2, color, text, null);
    }

    /** A polyline; canvas points are rounded to float like every canvas coordinate. */
    public static DrawCall series(boolean chart, double[] points, int color) {
        double[] p = points.clone();
        if (!chart)
            for (int i = 0; i < p.length; i++) p[i] = (float) p[i];
        return new DrawCall(Kind.SERIES, chart, false, 0, 0, 0, 0, color, null, p);
    }

    void encode(FriendlyByteBuf buf) {
        // the 2 kind bits hold LINE..TEXT; a series is its own bit (older saved frames stay readable)
        buf.writeByte((kind == Kind.SERIES ? SERIES_BIT : kind.ordinal()) | (chart ? 4 : 0) | (filled ? 8 : 0));
        if (kind == Kind.SERIES) {
            buf.writeVarInt(points.length / 2);
            for (double v : points) coord(buf, v);
            buf.writeInt(color);
            return;
        }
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
        boolean chart = (header & 4) != 0;
        if ((header & SERIES_BIT) != 0) {
            int n = buf.readVarInt();
            if (n < 0 || n > buf.readableBytes() / 4) // each point takes at least 8 bytes
                throw new IllegalArgumentException("bad series length " + n);
            double[] p = new double[n * 2];
            for (int i = 0; i < p.length; i++) p[i] = coord(buf, chart);
            return new DrawCall(Kind.SERIES, chart, false, 0, 0, 0, 0, buf.readInt(), null, p);
        }
        Kind kind = Kind.values()[header & 3];
        boolean filled = (header & 8) != 0;
        double x1 = coord(buf, chart), y1 = coord(buf, chart), x2 = 0, y2 = 0;
        if (kind == Kind.LINE || kind == Kind.RECT) {
            x2 = coord(buf, chart);
            y2 = coord(buf, chart);
        }
        int color = buf.readInt();
        String text = kind == Kind.TEXT ? buf.readUtf(MAX_TEXT_LENGTH) : null;
        return new DrawCall(kind, chart, filled, x1, y1, x2, y2, color, text, null);
    }

    // the points array makes the generated equals compare by reference
    @Override
    public boolean equals(Object o) {
        return o instanceof DrawCall c && kind == c.kind && chart == c.chart && filled == c.filled && color == c.color
                && Double.compare(x1, c.x1) == 0 && Double.compare(y1, c.y1) == 0 && Double.compare(x2, c.x2) == 0
                && Double.compare(y2, c.y2) == 0 && java.util.Objects.equals(text, c.text) && java.util.Arrays.equals(points, c.points);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(kind, chart, filled, x1, y1, x2, y2, color, text) * 31 + java.util.Arrays.hashCode(points);
    }

    private void coord(FriendlyByteBuf buf, double value) {
        if (chart) buf.writeDouble(value);
        else buf.writeFloat((float) value);
    }

    private static double coord(FriendlyByteBuf buf, boolean chart) {
        return chart ? buf.readDouble() : buf.readFloat();
    }
}
