package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.banking.company.ShareVisuals;
import net.kroia.banksystem.client.cache.ShareVisualCache;
import net.kroia.banksystem.screen.custom.ShareLookEditor;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.modutilities.layered.client.LayeredLookEditorScreen;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.gui.Gui;
import net.minecraft.network.chat.Component;

import java.util.UUID;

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
    }

    @Override
    public void teardown() {
        if (Gui.screen() instanceof LayeredLookEditorScreen) Gui.close();
    }

    private TestResult opens() {
        int companyId = 9_000_002; // client cache only
        ShareVisualCache.put(companyId, new ShareVisuals(
                ShareVisuals.fromLegacy("leaf", 0xFF112233, "gear", 0xFF445566, 0xFF778899), "Editor Co", "text"), 1L, 10L);
        Gui.onClient(() -> ShareLookEditor.open(null, companyId, UUID.randomUUID()));
        Gui.waitForScreen(LayeredLookEditorScreen.class, 40);
        Gui.waitTicks(5);
        String tab = Component.translatable("gui.banksystem.share_visual_editor.tab_texts").getString();
        return assertTrue("tab '" + tab + "' for name and description shown",
                !Gui.findAll(n -> n.visible() && tab.equals(n.text())).isEmpty());
    }
}
