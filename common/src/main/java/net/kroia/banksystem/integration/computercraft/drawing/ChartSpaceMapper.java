package net.kroia.banksystem.integration.computercraft.drawing;

import org.jetbrains.annotations.Nullable;

/**
 * Client side: converts a chart-space point of a draw call to a pixel of the canvas the {@link DrawingLayer} draws into.
 * The display's renderer supplies it while a chart view is showing; a display without one skips chart-space calls.
 * It is read every frame after the chart was drawn.
 */
public interface ChartSpaceMapper {

    /**
     * @param timeMs epoch ms (a script's x)
     * @param value  a script's y, in the units of the chart's value axis
     * @return {x, y} in canvas pixels, or null while the chart cannot map it (no data yet)
     */
    int @Nullable [] toPixel(long timeMs, double value);

    /** @return the plot area {x, y, width, height} in canvas pixels; chart-space shapes are clipped to it */
    int[] plotArea();
}
