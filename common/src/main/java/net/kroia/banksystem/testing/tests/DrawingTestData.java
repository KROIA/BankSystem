package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.integration.computercraft.drawing.DisplayDrawing;
import net.kroia.banksystem.integration.computercraft.drawing.DrawFrame;

import java.util.Random;

/** Test data for the display drawing suites (BS-319): frames with a mix of every draw call kind. */
final class DrawingTestData {

    static final DisplayDrawing.Limits UNLIMITED = new DisplayDrawing.Limits() {
        @Override public int maxDrawCallsPerFrame() { return Integer.MAX_VALUE; }
        @Override public int maxRendersPerSecond() { return Integer.MAX_VALUE; }
    };

    private DrawingTestData() {}

    /** Collects {@code n} calls (lines, outlined and filled rects, points, 12-character text; canvas only) into {@code drawing}. */
    static void collect(DisplayDrawing drawing, int n, long seed) {
        Random random = new Random(seed);
        for (int i = 0; i < n; i++) {
            double x = random.nextInt(256), y = random.nextInt(256);
            double color = 0xFF000000L | random.nextInt(0x1000000);
            switch (i % 4) {
                case 0 -> drawing.drawLine(x, y, random.nextInt(256), random.nextInt(256), color, null);
                case 1 -> drawing.drawRect(x, y, random.nextInt(40), random.nextInt(40), color, i % 8 == 1, null);
                case 2 -> drawing.drawPoint(x, y, color, null);
                default -> drawing.drawText(x, y, "balance 1234", color, null);
            }
        }
    }

    static DrawFrame frame(int n, long seed) {
        DisplayDrawing drawing = new DisplayDrawing(UNLIMITED);
        collect(drawing, n, seed);
        return drawing.render();
    }
}
