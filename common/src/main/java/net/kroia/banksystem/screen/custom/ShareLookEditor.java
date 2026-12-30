package net.kroia.banksystem.screen.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.company.AsyncCompanyManager;
import net.kroia.banksystem.banking.company.ShareVisuals;
import net.kroia.banksystem.client.cache.ShareVisualCache;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.util.BankSystemGuiElement;
import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.layered.LayeredLook;
import net.kroia.modutilities.layered.LayeredLookRegistry;
import net.kroia.modutilities.layered.client.LayeredLookEditor;
import net.kroia.modutilities.layered.client.LayeredLookEditorScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.UUID;

/**
 * BS-328: opens the shared layered look editor of ModUtilities (the one the index icons use) for a company's share:
 * base item = the share, card colour on, all symbols of BankSystem (bundled and admin-added) and StockMarket, and a
 * second tab for the display name and description. OK saves the look together with both texts.
 */
public final class ShareLookEditor {
    private ShareLookEditor() {}

    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".share_visual_editor.";
    /** Caps of the server (see {@code AsyncCompanyManager#handleUpdateShareVisuals}). */
    static final int MAX_NAME = 24, MAX_DESCRIPTION = 120;

    /** Namespaces whose symbols the share editor offers. */
    public static final List<String> SYMBOL_NAMESPACES = List.of(BankSystemMod.MOD_ID, "stockmarket");

    /**
     * @param parent    screen to return to
     * @param companyId the company whose share design is edited
     * @param caller    the player saving
     */
    public static void open(Screen parent, int companyId, UUID caller) {
        ShareVisuals current = ShareVisualCache.getVisualsOrPlaceholder(companyId);
        NameTab tab = new NameTab(current.getDisplayName(), current.getDescription());
        ClientCompat.setScreen(new LayeredLookEditorScreen(parent, BankSystemItems.STAMPED_SHARE.get(), current.getLook(),
                LayeredLookRegistry.symbols(SYMBOL_NAMESPACES),
                new LayeredLookEditor.ExtraTab(Component.translatable(PREFIX + "tab_texts").getString(), tab),
                true, look -> save(companyId, look, tab, caller)));
    }

    private static void save(int companyId, LayeredLook look, NameTab tab, UUID caller) {
        AsyncCompanyManager.updateShareVisualsAsync(companyId, look, tab.name(), tab.description(), caller);
    }

    /** Second tab of the editor: display name and description of the share. */
    private static final class NameTab extends Frame {
        private final Label nameLabel = new Label(Component.translatable(PREFIX + "display_name").getString());
        private final TextBox nameBox = new TextBox();
        private final Label descriptionLabel = new Label(Component.translatable(PREFIX + "description").getString());
        private final TextBox descriptionBox = new TextBox();

        NameTab(String name, String description) {
            setEnableBackground(false);
            nameBox.setMaxChars(MAX_NAME);
            nameBox.setText(name == null ? "" : name);
            nameBox.setHoverTooltipSupplier(() -> Component.translatable(PREFIX + "display_name.tooltip").getString());
            descriptionBox.setMaxChars(MAX_DESCRIPTION);
            descriptionBox.setText(description == null ? "" : description);
            descriptionBox.setHoverTooltipSupplier(() -> Component.translatable(PREFIX + "description.tooltip").getString());
            nameLabel.setAlignment(Label.Alignment.LEFT);
            descriptionLabel.setAlignment(Label.Alignment.LEFT);
            addChild(nameLabel);
            addChild(nameBox);
            addChild(descriptionLabel);
            addChild(descriptionBox);
            setSize(LayeredLookEditor.WIDTH, LayeredLookEditor.HEIGHT);
        }

        String name() { return nameBox.getText(); }
        String description() { return descriptionBox.getText(); }

        @Override
        protected void layoutChanged() {
            int w = getWidth();
            int p = BankSystemGuiElement.padding, sp = BankSystemGuiElement.spacing, rowH = 20;
            int labelW = Math.min(w / 2, Math.max(getTextWidth(nameLabel.getText()), getTextWidth(descriptionLabel.getText())) + 4);
            int fx = p + labelW + sp;
            nameLabel.setBounds(p, p, labelW, rowH);
            nameBox.setBounds(fx, p, w - fx - p, rowH);
            descriptionLabel.setBounds(p, p + rowH + sp, labelW, rowH);
            descriptionBox.setBounds(fx, p + rowH + sp, w - fx - p, rowH);
        }
    }
}
