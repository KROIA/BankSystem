package net.kroia.banksystem.screen.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.minecraft.component.CardRef;
import net.kroia.banksystem.minecraft.item.custom.card.StampedCardItem;
import net.kroia.banksystem.minecraft.menu.custom.CardStamperContainerMenu;
import net.kroia.banksystem.networking.entity.StampCardRequest;
import net.kroia.banksystem.util.BankSystemGuiContainerScreen;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.GuiTexture;
import net.kroia.modutilities.gui.client.ContainerView;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Label;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * BS-330 C3: card stamper. Slots: blank card, copy / edit card, output. "Settings..." opens
 * {@link CardStamperFormScreen}; "Stamp" makes a new card from the form, or - when the form holds an existing card
 * (picked there, or the card in the copy slot) - a physical copy that shares that card's id. A stamped card in the
 * copy slot loads into the form on its own, so it can be edited and copied.
 */
public class CardStamperScreen extends BankSystemGuiContainerScreen<CardStamperContainerMenu> {

    private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".card_stamper.";
    private static final Component INVENTORY_NAME_TEXT = Component.translatable("container." + BankSystemMod.MOD_ID + ".card_stamper");
    private static final GuiTexture BACKGROUND_TEXTURE =
            new GuiTexture(BankSystemMod.MOD_ID, "textures/gui/card_stamper.png", 256, 256);

    private static String t(String key) {
        return Component.translatable(PREFIX + key).getString();
    }

    private final ContainerView<CardStamperContainerMenu> inventoryView;
    private final CardStamperFormScreen form;
    private final Button settingsButton = new Button(t("settings"), this::openForm);
    private final Button stampButton = new Button(t("stamp_new"), this::onStamp);
    private final Label accountLineLabel = new Label(""); // line 1: account
    private final Label summaryLabel = new Label("");     // line 2: card number and name
    private final Label blankLabel = new Label(t("slot_blank"));
    private final Label copyLabel = new Label(t("slot_copy"));
    /** Ref of the copy-slot card last loaded into the form; null = none. */
    private CardRef loadedRef;

    public CardStamperScreen(CardStamperContainerMenu pMenu, Inventory pPlayerInventory, Component pTitle) {
        super(pMenu, pPlayerInventory, pTitle);
        setHideJeiOverlay(true);
        // 12 px taller than vanilla so the "Inventory" label sits below the copy-slot label
        inventoryView = new ContainerView<>(pMenu, pPlayerInventory, INVENTORY_NAME_TEXT, BACKGROUND_TEXTURE) {
            @Override
            protected void layoutChanged() {
                super.layoutChanged();
                this.inventoryLabelY = 84; // player slots start at 96 (see CardStamperContainerMenu)
            }
        };
        inventoryView.setSize(176, 178);
        form = new CardStamperFormScreen(this);

        settingsButton.setId("card_configure");
        stampButton.setId("card_stamp");
        summaryLabel.setId("card_summary");
        for (Label l : new Label[]{accountLineLabel, summaryLabel}) {
            l.setAlignment(Label.Alignment.CENTER);
            l.setAutoScrollEnabled(true); // long names scroll instead of being cut
            l.setHoverTooltipSupplier(l::getText);
        }
        blankLabel.setHoverTooltipSupplier(() -> t("slot_blank_tooltip"));
        copyLabel.setHoverTooltipSupplier(() -> t("slot_copy_tooltip"));

        addElement(inventoryView);
        // children of the ContainerView, so they get the clicks (see ShareStamperScreen)
        inventoryView.addChild(settingsButton);
        inventoryView.addChild(stampButton);
        inventoryView.addChild(accountLineLabel);
        inventoryView.addChild(summaryLabel);
        inventoryView.addChild(blankLabel);
        inventoryView.addChild(copyLabel);
    }

    private void openForm() {
        form.markClean();
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(form);
    }

    private void onStamp() {
        if (form.accountNr() == 0 || form.untrusted()) { stampSkipped("no account or untrusted slave"); return; }
        boolean link = form.cardId() != 0;
        net.kroia.banksystem.networking.general.PaymentRequest.CardEdit edit = link ? CardStamperFormScreen.emptyEdit() : form.toEdit();
        if (edit == null) { stampSkipped("a limit amount is unreadable"); openForm(); return; }
        BACKEND_INSTANCES.LOGGER.debug("[CardStamperScreen] stamp sent: account " + form.accountNr()
                + (link ? ", copy of card " + form.cardId() : ", new card") + " at " + menu.getBlockPos());
        StampCardRequest.send(menu.getBlockPos(), form.accountNr(), form.cardId(), form.tint(), edit);
    }

    /** The form saved card {@code cardId}: the record already has the color (CARD_EDIT, with the rights); the stack in the edit slot is refreshed too. */
    void onCardSaved(int accountNr, int cardId, int tint) {
        CardRef ref = StampedCardItem.getCardRef(menu.getSlot(net.kroia.banksystem.minecraft.entity.custom.CardStamperBlockEntity.SLOT_COPY).getItem());
        if (ref == null || ref.accountNr() != accountNr || ref.cardId() != cardId) return;
        StampCardRequest.sendRetint(menu.getBlockPos(), accountNr, cardId, tint);
    }

    private static void stampSkipped(String why) {
        BACKEND_INSTANCES.LOGGER.warn("[CardStamperScreen] stamp not sent: " + why);
    }

    @Override
    public void containerTick() {
        super.containerTick();
        // a stamped card in the copy slot is the card to edit / copy
        ItemStack copySlot = menu.getSlot(net.kroia.banksystem.minecraft.entity.custom.CardStamperBlockEntity.SLOT_COPY).getItem();
        CardRef ref = StampedCardItem.getCardRef(copySlot);
        if (ref != null && !ref.equals(loadedRef)) {
            loadedRef = ref;
            form.loadCard(ref.accountNr(), ref.cardId(), ref.tint());
        } else if (ref == null && loadedRef != null) {
            loadedRef = null;
            form.startNew();
        }
        boolean link = form.cardId() != 0;
        stampButton.setLabel(link ? t("stamp_copy") + " #" + form.cardId() : t("stamp_new"));
        String blocked = form.accountNr() == 0 ? t(form.noAccounts() ? "no_accounts" : "no_account")
                : form.untrusted() ? BankAccountManagementScreen.UNTRUSTED_SERVER.getString() : null;
        stampButton.setInteractive(blocked == null);
        stampButton.setHoverTooltipSupplier(() -> blocked != null ? blocked : t("stamp_tooltip"));
        accountLineLabel.setText(form.accountNr() == 0 ? t(form.noAccounts() ? "no_accounts_short" : "no_account") : form.accountName());
        summaryLabel.setText(form.accountNr() == 0 ? "" : (link ? "#" + form.cardId() + " " : "") + form.cardName());
    }

    @Override
    protected void updateLayout(Gui gui) {
        inventoryView.setPosition((getWidth() - inventoryView.getWidth()) / 2, (getHeight() - inventoryView.getHeight()) / 2);
        // view-local; slots at (17,18) blank, (17,50) copy, (143,34) output
        settingsButton.setBounds(46, 14, 88, 16);
        accountLineLabel.setBounds(37, 31, 104, 9);
        summaryLabel.setBounds(37, 40, 104, 9);
        stampButton.setBounds(46, 50, 88, 16);
        blankLabel.setBounds(8, 37, 40, 10);
        copyLabel.setBounds(8, 69, 40, 10);
    }

    public List<Rect2i> getJeiExclusionAreas() {
        return isInitialized() ? buildJeiExclusionAreas(inventoryView) : List.of();
    }
}
