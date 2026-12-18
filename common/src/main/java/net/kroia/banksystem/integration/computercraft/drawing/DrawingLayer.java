package net.kroia.banksystem.integration.computercraft.drawing;

import net.kroia.modutilities.gui.elements.base.GuiElement;
import org.jetbrains.annotations.Nullable;

import java.util.function.Supplier;

/**
 * The client renderer helper of the display drawing interface: a transparent element a display adds as the LAST element of
 * its GUI, covering the whole canvas ({@code setBounds(0, 0, canvasWidth, canvasHeight)}), so the shown frame draws on top of
 * the display's own content. Register it once with {@code GuiElementRegistry.register(TYPE_KEY, DrawingLayer.class, DrawingLayer::new)}
 * (done by the BankSystem backend) so it survives the display's GUI sync. The display then calls {@link #bind} on every
 * (re)built or loaded GUI and {@link #invalidate()} when a new frame arrived.
 * <p>
 * Canvas-space calls draw at their pixels. Chart-space calls go through the mapper and are clipped to its plot area; with no
 * mapper (no chart view showing) or while it returns null they are skipped. A point is a 2x2 square centered on the position.
 */
public class DrawingLayer extends GuiElement {

    public static final String TYPE_KEY = "banksystem_drawing_layer";
    public static final String ID = "draw_layer";

    /** Dev profiling (benchmark suite only): total nanoseconds spent in render() and the number of calls. */
    public static volatile boolean profiling = false;
    public static final java.util.concurrent.atomic.AtomicLong profileNanos = new java.util.concurrent.atomic.AtomicLong();
    public static final java.util.concurrent.atomic.AtomicLong profileFrames = new java.util.concurrent.atomic.AtomicLong();

    private @Nullable DisplayDrawing drawing;
    private Supplier<@Nullable ChartSpaceMapper> mapper = () -> null;

    public DrawingLayer() {
        setId(ID);
        // no background, outline or non-interactive dimming: the layer must not tint the display
        setEnableBackground(false);
        setEnableOutline(false);
        setOverlay(true); // drawn over its siblings on purpose: the layout overlap check skips it
    }

    /** @param drawing the display's drawing state (its shown frame is drawn); mapper: the display's chart view right now, or null */
    public void bind(DisplayDrawing drawing, Supplier<@Nullable ChartSpaceMapper> mapper) {
        this.drawing = drawing;
        this.mapper = mapper;
        markDirty();
    }

    /** A new frame arrived: the display redraws its texture. */
    public void invalidate() {
        markDirty();
    }

    @Override
    protected void render() {
        if (drawing == null)
            return;
        boolean timed = profiling; // read once: the benchmark may switch it on mid-frame
        long start = timed ? System.nanoTime() : 0;
        DrawFrame frame = drawing.shown();
        ChartSpaceMapper chartMapper = frame.isEmpty() ? null : mapper.get();
        boolean scissored = false;
        for (DrawCall call : frame.calls()) {
            if (call.chart()) {
                if (chartMapper == null)
                    continue;
                if (!scissored) {
                    int[] area = chartMapper.plotArea();
                    enableScissor(area[0], area[1], area[2], area[3]);
                    scissored = true;
                }
            } else if (scissored) {
                disableScissor();
                scissored = false;
            }
            draw(call, chartMapper);
        }
        if (scissored)
            disableScissor();
        if (timed) {
            profileNanos.addAndGet(System.nanoTime() - start);
            profileFrames.incrementAndGet();
        }
    }

    /** One drawLine per segment of consecutive valid points; chart segments are clipped by the plot-area scissor. */
    private void drawSeries(DrawCall call, @Nullable ChartSpaceMapper chartMapper) {
        double[] p = call.points();
        int px = 0, py = 0;
        boolean havePrev = false;
        for (int i = 0; i + 1 < p.length; i += 2) {
            int[] a = null;
            if (!Double.isNaN(p[i]) && !Double.isNaN(p[i + 1])) {
                a = call.chart() ? chartMapper.toPixel((long) p[i], p[i + 1])
                        : new int[]{(int) Math.round(p[i]), (int) Math.round(p[i + 1])};
            }
            if (a == null) {
                havePrev = false;
                continue;
            }
            if (havePrev)
                drawLine(px, py, a[0], a[1], 1f, call.color());
            px = a[0];
            py = a[1];
            havePrev = true;
        }
    }

    private void draw(DrawCall call, @Nullable ChartSpaceMapper chartMapper) {
        if (call.kind() == DrawCall.Kind.SERIES) {
            drawSeries(call, chartMapper);
            return;
        }
        int x1, y1, x2 = 0, y2 = 0;
        if (call.chart()) {
            int[] a = chartMapper.toPixel((long) call.x1(), call.y1());
            if (a == null)
                return;
            x1 = a[0];
            y1 = a[1];
            if (call.kind() == DrawCall.Kind.LINE || call.kind() == DrawCall.Kind.RECT) {
                int[] b = chartMapper.toPixel((long) call.x2(), call.y2());
                if (b == null)
                    return;
                x2 = b[0];
                y2 = b[1];
            }
        } else {
            x1 = (int) Math.round(call.x1());
            y1 = (int) Math.round(call.y1());
            x2 = (int) Math.round(call.x2());
            y2 = (int) Math.round(call.y2());
        }
        switch (call.kind()) {
            case LINE -> drawLine(x1, y1, x2, y2, 1f, call.color());
            case RECT -> {
                int x = Math.min(x1, x2), y = Math.min(y1, y2);
                int w = Math.abs(x2 - x1), h = Math.abs(y2 - y1);
                if (call.filled()) drawRect(x, y, w, h, call.color());
                else drawFrame(x, y, w, h, call.color(), 1);
            }
            case POINT -> drawRect(x1 - 1, y1 - 1, 2, 2, call.color());
            case TEXT -> drawText(call.text(), x1, y1, call.color());
        }
    }

    @Override
    protected void layoutChanged() {}
}
