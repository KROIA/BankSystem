package net.kroia.banksystem.testing.tests;

import net.kroia.modutilities.gui.client.GuiContainerScreen;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.elements.base.ListView;
import net.kroia.testkit.compat.InputCompat;
import net.minecraft.client.gui.screens.Screen;

import java.awt.Rectangle;
import java.util.List;

/** Client thread only: finds shown elements that are cut off by their parent or the window (a hidden button can't be clicked). */
final class Inside {
    private Inside() {}

    /** Lays the screen out {@code width} x {@code height} GUI units big; 427x240 is Minecraft's default window. */
    static void resize(Screen screen, int width, int height) {
        float scale = gui(screen).getGuiScale();
        InputCompat.resize(screen, Math.round(width * scale), Math.round(height * scale));
    }

    /** Every enabled element not fully inside all its parents and the window, "" if none. Scrolled list content is skipped. */
    static String cutOff(Screen screen) {
        float scale = gui(screen).getGuiScale();
        StringBuilder out = new StringBuilder();
        check(gui(screen).getElements(), new Rectangle(0, 0, Math.round(screen.width / scale), Math.round(screen.height / scale)), out);
        return out.toString();
    }

    private static net.kroia.modutilities.gui.Gui gui(Screen screen) {
        return screen instanceof GuiContainerScreen<?> c ? c.getGui() : ((GuiScreen) screen).getGui();
    }

    private static void check(List<GuiElement> elements, Rectangle area, StringBuilder out) {
        for (GuiElement e : elements) {
            if (!e.isEnabled() || e.getWidth() <= 0 || e.getHeight() <= 0) continue;
            Rectangle r = new Rectangle(e.getGlobalPosition().x, e.getGlobalPosition().y, e.getWidth(), e.getHeight());
            if (!area.contains(r))
                out.append(name(e)).append(" [").append(r.x).append(',').append(r.y).append(' ').append(r.width).append('x').append(r.height)
                        .append("] not in [").append(area.x).append(',').append(area.y).append(' ').append(area.width).append('x').append(area.height).append("]; ");
            else if (!(e instanceof ListView)) check(e.getRenderedChilds(), r, out);
        }
    }

    private static String name(GuiElement e) {
        String text = e instanceof net.kroia.modutilities.gui.elements.Button b ? b.getText()
                : e instanceof net.kroia.modutilities.gui.elements.Label l ? l.getText()
                : e instanceof net.kroia.modutilities.gui.elements.CheckBox c ? c.getText() : "";
        return e.getClass().getSimpleName() + (e.getId() == null ? "" : "#" + e.getId()) + " '" + text + "'";
    }
}
