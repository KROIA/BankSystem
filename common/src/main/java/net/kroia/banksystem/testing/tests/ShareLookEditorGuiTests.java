package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.banking.company.ShareVisuals;
import net.kroia.banksystem.client.cache.ShareVisualCache;
import net.kroia.banksystem.client.company.ClientSymbolRegistry;
import net.kroia.banksystem.screen.custom.ShareLookEditor;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.testing.ShareSymbolFixtureRequest;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.layered.LayeredLookRegistry;
import net.kroia.modutilities.layered.client.LayeredLookEditor;
import net.kroia.modutilities.layered.client.LayeredLookEditorScreen;
import net.kroia.testkit.autotest.AutoTest;
import net.kroia.testkit.autotest.ServerRole;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.gui.Gui;
import net.kroia.testkit.gui.GuiNode;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** BS-328: the company's share design opens the shared layered look editor (the one of the index icons), with a tab for name and description. */
public class ShareLookEditorGuiTests extends TestSuite {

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
        addTest("opens_layered_editor_with_name_tab", this::opens);
        addTest("name_tab_has_its_own_ok", this::okOnNameTab);
        addTest("admin_symbol_syncs_is_selectable_and_disappears", this::symbolSync);
    }

    @Override
    public void teardown() {
        if (Gui.screen() instanceof LayeredLookEditorScreen) Gui.close();
    }

    private static void openEditor() {
        int companyId = 9_000_002; // client cache only
        ShareVisualCache.put(companyId, new ShareVisuals(
                ShareVisuals.fromLegacy("leaf", 0xFF112233, "gear", 0xFF445566, 0xFF778899), "Editor Co", "text"), 1L, 10L);
        Gui.onClient(() -> ShareLookEditor.open(null, companyId, UUID.randomUUID()));
        Gui.waitForScreen(LayeredLookEditorScreen.class, 40);
        Gui.waitTicks(5);
    }

    private static String fixture(boolean add) {
        try {
            return ShareSymbolFixtureRequest.INSTANCE.sendRequestToServer(add).get(60, TimeUnit.SECONDS);
        } catch (Exception e) {
            return e.toString();
        }
    }

    private static boolean offered(String id) {
        return LayeredLookRegistry.symbols(ShareLookEditor.SYMBOL_NAMESPACES).stream().anyMatch(s -> s.id().equals(id));
    }

    /** The server adds a symbol, the client downloads it, the share editor offers it and it can be picked; removed on the server it is gone. */
    private TestResult symbolSync() {
        if (AutoTest.isMasterDown() || AutoTest.serverRole() == ServerRole.SLAVE_UNTRUSTED) return skip("untrusted slave or master down");
        String id = "banksystem:" + ShareSymbolFixtureRequest.SYMBOL;
        if (Gui.onClient(() -> offered(id))) return fail("test symbol already there before the add");
        try {
            String err = fixture(true);
            if (!err.isEmpty()) return fail("add: " + err);
            if (!Gui.waitUntil(() -> offered(id) && ClientSymbolRegistry.hasDynamicTexture(ShareSymbolFixtureRequest.SYMBOL), 200))
                return fail("added symbol did not reach the client's symbol list");
            openEditor();
            pick(id);
            LayeredLookEditor editor = (LayeredLookEditor) Gui.find(n -> n.handle() instanceof LayeredLookEditor, "look editor").handle();
            String picked = Gui.onClient(() -> editor.currentLook().layers().toString());
            if (!picked.contains(id)) return fail("clicking the symbol did not select it: " + picked);
            Gui.close();
        } finally {
            String err = fixture(false);
            if (!err.isEmpty()) System.out.println("[ShareLookEditorGuiTests] remove: " + err);
        }
        if (!Gui.waitUntil(() -> !offered(id), 200)) return fail("removed symbol is still offered on the client");
        return assertTrue("texture entry gone too", !Gui.onClient(() -> ClientSymbolRegistry.hasDynamicTexture(ShareSymbolFixtureRequest.SYMBOL)));
    }

    /** Scrolls the editor's symbol grid to the symbol and clicks its cell (geometry of LayeredLookEditor.SymbolGrid: 21 px cells, 2 px top). */
    private static void pick(String id) {
        List<LayeredLookRegistry.Symbol> all = Gui.onClient(() -> LayeredLookRegistry.symbols(ShareLookEditor.SYMBOL_NAMESPACES));
        int index = 0;
        while (!all.get(index).id().equals(id)) index++;
        GuiNode grid = Gui.find(n -> n.visible() && n.type().contains("SymbolGrid"), "symbol grid");
        GuiElement el = (GuiElement) grid.handle();
        int cols = Math.max(1, el.getWidth() / 21), rows = Math.max(1, (el.getHeight() - 2) / 21);
        int scroll = Math.min(index / cols, Math.max(0, (all.size() + cols - 1) / cols - rows));
        for (int i = 0; i < scroll; i++) Gui.scroll(grid, -1);
        double scale = (double) grid.width() / el.getWidth();
        int left = (el.getWidth() - cols * 21 + 1) / 2;
        Gui.click(grid.x() + (left + index % cols * 21 + 10) * scale, grid.y() + (2 + (index / cols - scroll) * 21 + 10) * scale, 0);
        Gui.waitTicks(2);
    }

    /** OK works on the name tab, without going back to the icon tab. The company does not exist, so nothing is changed. */
    private TestResult okOnNameTab() {
        openEditor();
        String tab = Component.translatable("gui.banksystem.share_visual_editor.tab_texts").getString();
        String ok = Component.translatable("gui.modutilities.ok").getString();
        Gui.click(Gui.find(tab));
        Gui.waitTicks(2);
        if (Gui.findAll(n -> n.visible() && ok.equals(n.text())).isEmpty()) return fail("no OK on the name tab");
        Gui.click(Gui.find(ok));
        Gui.waitTicks(5);
        return assertTrue("OK closed the editor", Gui.screen() == null);
    }

    private TestResult opens() {
        openEditor();
        String tab = Component.translatable("gui.banksystem.share_visual_editor.tab_texts").getString();
        return assertTrue("tab '" + tab + "' for name and description shown",
                !Gui.findAll(n -> n.visible() && tab.equals(n.text())).isEmpty());
    }
}
