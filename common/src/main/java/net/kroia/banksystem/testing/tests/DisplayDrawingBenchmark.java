package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.integration.computercraft.drawing.DisplayDrawing;
import net.kroia.banksystem.integration.computercraft.drawing.DrawFrame;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.util.zip.Deflater;

/**
 * BS-319 benchmark, server part (on demand: {@code --only banksystem/bs_benchmark}): the size of the frame packet and the
 * server time of one render() (collecting the calls, building the frame, encoding it) for 64 to 2048 draw calls. The
 * numbers are in the pass messages. The client part is {@link DisplayDrawingClientBenchmark}.
 */
public class DisplayDrawingBenchmark extends TestSuite {

    private static final int[] SIZES = {64, 256, 512, 1024, 2048};
    private static final int WARMUP = 200;
    private static final int RUNS = 1000;
    /** Packet header around the frame bytes: block position (8) and the byte array length (up to 3). */
    private static final int PACKET_OVERHEAD = 11;

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.BENCHMARK;
    }

    @Override
    public boolean onDemand() {
        return true;
    }

    @Override
    public void registerTests() {
        for (int n : SIZES)
            addTest("server_" + n + "_calls", () -> measure(n));
    }

    private TestResult measure(int n) {
        long sink = 0;
        for (int i = 0; i < WARMUP; i++)
            sink += cycle(n, i).length;
        long start = System.nanoTime();
        for (int i = 0; i < RUNS; i++)
            sink += cycle(n, i).length;
        double micros = (System.nanoTime() - start) / 1000.0 / RUNS;
        byte[] bytes = cycle(n, 0);
        return pass(String.format("%d draw calls: frame %d bytes (packet ~%d bytes, ~%d deflated; MC compresses packets over 256 bytes), "
                        + "server time per render() %.1f us (collect + build + encode, avg of %d, sink %d)",
                n, bytes.length, bytes.length + PACKET_OVERHEAD, deflated(bytes) + PACKET_OVERHEAD, micros, RUNS, sink & 1));
    }

    /** One script frame as the server handles it: n draw calls, render(), encode. */
    private static byte[] cycle(int n, long seed) {
        DisplayDrawing drawing = new DisplayDrawing(DrawingTestData.UNLIMITED);
        DrawingTestData.collect(drawing, n, seed);
        DrawFrame frame = drawing.render();
        return frame.toBytes();
    }

    private static int deflated(byte[] bytes) {
        Deflater deflater = new Deflater();
        deflater.setInput(bytes);
        deflater.finish();
        byte[] out = new byte[bytes.length + 64];
        int size = 0;
        while (!deflater.finished())
            size += deflater.deflate(out);
        deflater.end();
        return size;
    }
}
