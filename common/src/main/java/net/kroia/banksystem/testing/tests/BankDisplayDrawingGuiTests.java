package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.integration.computercraft.drawing.DisplayDrawing;
import net.kroia.banksystem.integration.computercraft.drawing.DrawingLayer;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.gui.Gui;
import net.kroia.testkit.gui.Screenshots;
import net.minecraft.network.chat.Component;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * BS-319: the client renderer helper of the display drawing interface. A 256 x 256 canvas like one Bank Display block, dark
 * like the display, shows a small frame (lines, rects, points, text) drawn through {@link DrawingLayer}. Client only; the
 * screenshot is {@code banksystem/bank-display-drawing.png}.
 */
public class BankDisplayDrawingGuiTests extends TestSuite {

    /** A screen that shows one {@link DrawingLayer} on a display-like background; also used by the client benchmark. */
    static final class DrawingScreen extends BankSystemGuiScreen {
        private final Frame background = new Frame();
        private final DrawingLayer layer = new DrawingLayer();

        DrawingScreen(DisplayDrawing drawing) {
            super(Component.literal("drawing"));
            background.setEnableBackground(true);
            background.setBackgroundColor(0xFF14141E);
            background.setEnableOutline(true);
            background.setOutlineColor(0xFF50648C);
            layer.bind(drawing, () -> null);
            addElement(background);
            addElement(layer);
        }

        @Override
        protected void updateLayout(net.kroia.modutilities.gui.Gui gui) {
            int x = (getWidth() - 256) / 2, y = (getHeight() - 256) / 2;
            background.setBounds(x - 2, y - 2, 260, 260);
            layer.setBounds(x, y, 256, 256);
        }
    }

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.GUI;
    }

    @Override
    public Side side() {
        return Side.CLIENT;
    }

    @Override
    public void registerTests() {
        addTest("screenshot", this::screenshot);
        addTest("layer_does_not_tint_display", this::layerNoTint);
    }

    @Override
    public void teardown() {
        if (Gui.screen() instanceof DrawingScreen) Gui.close();
    }

    private TestResult screenshot() {
        DisplayDrawing drawing = new DisplayDrawing(DrawingTestData.UNLIMITED);
        drawing.drawText(8, 8, "Drawing demo", 0xC8DCFF, null);
        drawing.drawLine(20, 220, 236, 220, 0x8890A0, null);   // x axis
        drawing.drawLine(20, 30, 20, 220, 0x8890A0, null);     // y axis
        int[] bars = {60, 95, 80, 140, 120, 170};
        for (int i = 0; i < bars.length; i++) {
            drawing.drawRect(32 + i * 34, 220 - bars[i], 24, bars[i], 0x40C060, true, null);
            drawing.drawRect(32 + i * 34, 220 - bars[i], 24, bars[i], 0xA0FFC0, false, null);
        }
        drawing.drawLine(44, 150, 78, 120, 0xFFB030, null);
        drawing.drawLine(78, 120, 112, 130, 0xFFB030, null);
        drawing.drawLine(112, 130, 146, 80, 0xFFB030, null);
        drawing.drawLine(146, 80, 180, 95, 0xFFB030, null);
        drawing.drawLine(180, 95, 214, 50, 0xFFB030, null);
        for (int[] p : new int[][]{{44, 150}, {78, 120}, {112, 130}, {146, 80}, {180, 95}, {214, 50}})
            drawing.drawPoint(p[0], p[1], 0xFFFFFF, null);
        drawing.drawRect(150, 30, 90, 20, 0x80FF4040L, true, null); // translucent: 0xAARRGGBB
        drawing.drawText(156, 36, "alpha 0x80", 0xFFFFFF, null);
        drawing.render();
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(new DrawingScreen(drawing)));
        Gui.waitForScreen(DrawingScreen.class, 20);
        Gui.waitTicks(10);
        Path file = Screenshots.take("banksystem/bank-display-drawing.png");
        return assertTrue("screenshot written: " + file, Files.isRegularFile(file));
    }

    /** The layer covers the whole display: no default background, outline or non-interactive dimming. */
    private TestResult layerNoTint() {
        net.kroia.banksystem.integration.computercraft.drawing.DrawingLayer layer = new net.kroia.banksystem.integration.computercraft.drawing.DrawingLayer();
        return assertTrue("no background, interactive (background " + layer.isBackgroundEnabled() + ", interactive " + layer.isInteractive() + ")",
                !layer.isBackgroundEnabled() && layer.isInteractive());
    }
}
