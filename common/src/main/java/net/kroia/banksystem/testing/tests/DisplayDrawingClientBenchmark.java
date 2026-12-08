package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.integration.computercraft.drawing.DisplayDrawing;
import net.kroia.banksystem.integration.computercraft.drawing.DrawingLayer;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.gui.Gui;

/**
 * BS-319 benchmark, client part (on demand: {@code --only banksystem/bs_benchmark}): the time {@link DrawingLayer} needs per
 * frame to draw N calls, averaged over the frames the game renders while the screen is open (about 3 s each). It measures
 * the recording of the draw commands in the render thread, not the GPU. The numbers are in the pass messages.
 */
public class DisplayDrawingClientBenchmark extends TestSuite {

    private static final int[] SIZES = {64, 256, 512, 1024, 2048};
    private static final int TICKS = 60;

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.BENCHMARK;
    }

    @Override
    public Side side() {
        return Side.CLIENT;
    }

    @Override
    public boolean onDemand() {
        return true;
    }

    @Override
    public void registerTests() {
        for (int n : SIZES)
            addTest("client_" + n + "_calls", () -> measure(n));
    }

    @Override
    public void teardown() {
        DrawingLayer.profiling = false;
        if (Gui.screen() instanceof BankDisplayDrawingGuiTests.DrawingScreen) Gui.close();
    }

    private TestResult measure(int n) {
        DisplayDrawing drawing = new DisplayDrawing(DrawingTestData.UNLIMITED);
        DrawingTestData.collect(drawing, n, 42);
        drawing.render();
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(new BankDisplayDrawingGuiTests.DrawingScreen(drawing)));
        Gui.waitForScreen(BankDisplayDrawingGuiTests.DrawingScreen.class, 20);
        Gui.waitTicks(10); // let the first frames (texture upload, JIT) pass
        DrawingLayer.profileNanos.set(0);
        DrawingLayer.profileFrames.set(0);
        DrawingLayer.profiling = true;
        Gui.waitTicks(TICKS);
        DrawingLayer.profiling = false;
        long frames = DrawingLayer.profileFrames.get();
        long nanos = DrawingLayer.profileNanos.get();
        Gui.close();
        if (frames == 0)
            return fail("no frame was drawn while the screen was open");
        return pass(String.format("%d draw calls: %.1f us per frame (%.2f us per call), average of %d frames",
                n, nanos / 1000.0 / frames, nanos / 1000.0 / frames / n, frames));
    }
}
