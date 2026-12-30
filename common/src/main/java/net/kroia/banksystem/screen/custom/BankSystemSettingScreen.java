package net.kroia.banksystem.screen.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.screen.uiElements.ItemInfoWidget;
import net.kroia.banksystem.util.BankSystemGuiElement;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.ItemUtilities;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.ScreenNotice;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.ItemSelectionView;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.screens.CreativeModeItemSelectionScreen;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

public class BankSystemSettingScreen extends BankSystemGuiScreen {

    private static final class TEXT {
        private static final String PREFIX = "gui." + BankSystemMod.MOD_ID + ".setting_screen.";
        public static final Component TITLE = Component.translatable(PREFIX + "title");
        public static final Component NEW_BANKING_ITEM_BUTTON = Component.translatable(PREFIX + "new_banking_item");
        public static final Component REMOVE_BANKING_ITEM_BUTTON = Component.translatable(PREFIX + "remove_banking_item");
        public static final Component BANKING_ITEMS = Component.translatable(PREFIX + "banking_items");
        public static final Component ASK_TITLE = Component.translatable(PREFIX + "ask_remove_title");
        public static final Component ASK_MSG = Component.translatable(PREFIX + "ask_remove_message");
        public static final Component ASK_ACTION = Component.translatable(PREFIX + "ask_remove_action");
        public static final Component NO_ITEM_SELECTED = Component.translatable(PREFIX + "no_item_selected");
        public static final Component ADD_FAILED = Component.translatable(PREFIX + "add_failed");
        public static final Component REMOVE_FAILED = Component.translatable(PREFIX + "remove_failed");
        public static final Component MOD_SETTINGS_BUTTON = Component.translatable("gui." + BankSystemMod.MOD_ID + ".mod_settings_screen.open_button");
        public static final Component MOD_SETTINGS_BUTTON_TOOLTIP = Component.translatable("gui." + BankSystemMod.MOD_ID + ".mod_settings_screen.open_button.tooltip");

        //public static final Component ASK_ITEM_FRACTION_SCALE_FACTOR_SCREEN_TITLE = Component.translatable(PREFIX + "ask_item_fraction_scale_factor_screen.title");
        //public static final Component ASK_ITEM_FRACTION_SCALE_FACTOR_SCREEN_LABEL = Component.translatable(PREFIX + "ask_item_fraction_scale_factor_screen.label");
        //public static final Component ASK_ITEM_FRACTION_SCALE_FACTOR_SCREEN_TOOLTIP= Component.translatable(PREFIX + "ask_item_fraction_scale_factor_screen.tooltip");
        //public static final Component ASK_ITEM_FRACTION_SCALE_FACTOR_SCREEN_CONFIRM_BUTTON = Component.translatable(PREFIX + "ask_item_fraction_scale_factor_screen.confirm_button");
    }


    private ItemID currentBankingItemID;

    /** One text size for this screen and the windows opened from it. */
    public static final float GUI_SCALE = 0.5f;
    private final Label titleLabel;
    private final Label currentItemNameLabel;
    private final CloseButton closeButton;
    private final Button newBankingItemButton;
    private final Button removeBankingItemButton;

    /**
     * Master-only: opens the {@link ModSettingsScreen} for editing the master's
     * settings.json in-game. Only created/added when the client is connected to the
     * MASTER server (synced isMasterServer flag, see PlayerJoinSyncPacket) — this is
     * UI gating only; the server independently enforces admin + master status in
     * {@code ModSettingsRequest}.
     */
    private final Button modSettingsButton;
    /** Task #112: whole-server balance history (admin check on the master). */
    private final Button serverHistoryButton;
    private final ItemSelectionView currentBankingItemsView;
    private final ItemView currentBankingItemView;

    private final ItemInfoWidget itemInfoWidget;
    private static BankSystemSettingScreen instance;
    private int lastTickCount = 0;
    private static boolean screenIsOpen = false;

    private CreativeModeItemSelectionScreen creativeModeItemSelectionScreen;

    public BankSystemSettingScreen() {
        super(TEXT.TITLE);
        instance = this;
        setGuiScale(GUI_SCALE);
        //RequestPotentialBankItemIDsPacket.sendRequest();


        titleLabel = new Label(TEXT.TITLE.getString());
        closeButton = new CloseButton(this::onClose);
        currentItemNameLabel = new Label("");
        currentItemNameLabel.setEllipsisEnabled(true);

        newBankingItemButton = new Button(TEXT.NEW_BANKING_ITEM_BUTTON.getString());
        newBankingItemButton.setOnFallingEdge(() -> {

            FeatureFlagSet enabledFeatures = minecraft.player.level().enabledFeatures();
            boolean showOperatorTab = false; // Set this to `true` if you need the operator tab

            creativeModeItemSelectionScreen = new CreativeModeItemSelectionScreen(this::onNewBankingItemSelected,()->
            {
                net.kroia.modutilities.gui.client.ClientCompat.setScreen(this);
                creativeModeItemSelectionScreen = null;
            });
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(creativeModeItemSelectionScreen);
        });


        currentBankingItemsView = new ItemSelectionView(this::setCurrentBankingItemID);
        currentBankingItemsView.setItemLabelText(TEXT.BANKING_ITEMS.getString());




        removeBankingItemButton = new Button(TEXT.REMOVE_BANKING_ITEM_BUTTON.getString(), () -> {
            if(currentBankingItemID != null) {
                String name = net.kroia.banksystem.util.ItemDisplayName.of(currentBankingItemID);
                net.kroia.modutilities.gui.client.ClientCompat.setScreen(new QuestionScreen(this,
                        TEXT.ASK_TITLE.getString() + " " + name + "?", TEXT.ASK_MSG.getString(),
                        TEXT.ASK_ACTION.getString(), () -> getBankManager().disallowItemIDAsync(currentBankingItemID)
                        .thenAccept(success -> runLater(() -> {
                            if (success)
                                setCurrentBankingItemID(null);
                            else
                                ScreenNotice.show(TEXT.REMOVE_FAILED);
                            updateCurrentBankingItemsView();
                        }))).danger().width(400));
            }
        });
        GuiColors.setButtonColor(removeBankingItemButton, GuiColors.DANGER);
        removeBankingItemButton.setHoverTooltipSupplier(() -> removeBankingItemButton.isInteractive()
                ? "" : TEXT.NO_ITEM_SELECTED.getString());
        removeBankingItemButton.setInteractive(false);

        currentBankingItemView = new ItemView(null);

        itemInfoWidget = new ItemInfoWidget();

        // Master-only "Mod Settings" button (see field javadoc). On slave servers the
        // button is not created at all — editing settings is only possible against
        // the master's settings.json.
        if (ModSettingsScreen.canOpen()) { // BS-221: master + op level 2 (this screen only opens for admins)
            modSettingsButton = new Button(TEXT.MOD_SETTINGS_BUTTON.getString(), () ->
                    net.kroia.modutilities.gui.client.ClientCompat.setScreen(new ModSettingsScreen(this)));
            modSettingsButton.setHoverTooltipSupplier(TEXT.MOD_SETTINGS_BUTTON_TOOLTIP::getString);
        } else {
            modSettingsButton = null;
        }


        serverHistoryButton = new Button(Component.translatable("gui." + BankSystemMod.MOD_ID + ".balance_history.server_button").getString(), () ->
                net.kroia.modutilities.gui.client.ClientCompat.setScreen(new BalanceHistoryScreen(this,
                        net.kroia.banksystem.networking.general.BalanceHistoryRequest.Query.SERVER_WIDE_ACCOUNT, true)));

        String historyTooltip = Component.translatable("gui." + BankSystemMod.MOD_ID + ".balance_history.server_button.tooltip").getString();
        serverHistoryButton.setHoverTooltipSupplier(() -> historyTooltip);

        addElement(titleLabel);
        addElement(currentItemNameLabel);
        addElement(closeButton);
        addElement(serverHistoryButton);
        addElement(newBankingItemButton);
        addElement(removeBankingItemButton);
        if (modSettingsButton != null)
            addElement(modSettingsButton);
        addElement(currentBankingItemsView);
        addElement(currentBankingItemView);
        addElement(itemInfoWidget);

        updateCurrentBankingItemsView();
    }

    public static void openScreen()
    {
        BankSystemSettingScreen screen = new BankSystemSettingScreen();
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
        screenIsOpen = true;
    }

    @Override
    public void onClose() {
        screenIsOpen = false;
        super.onClose();
    }

    @Override
    protected void updateLayout(Gui gui) {
        int p = BankSystemGuiElement.padding;
        int spacing = BankSystemGuiElement.spacing;

        closeButton.setBounds(getWidth() - p - 20, p, 20, 20);
        titleLabel.setBounds(p, p, closeButton.getLeft() - spacing - p, 20);
        int top = titleLabel.getBottom() + spacing;

        currentBankingItemsView.setBounds(p, top, 150, getHeight() - top - p);
        int buttonWidth = 150; // or as wide as the longest text
        for (Button button : new Button[]{newBankingItemButton, removeBankingItemButton, modSettingsButton})
            if (button != null) buttonWidth = Math.max(buttonWidth, button.getTextWidth(button.getText()) + 2 * p);
        newBankingItemButton.setBounds(currentBankingItemsView.getRight()+spacing, top, buttonWidth, 20);
        removeBankingItemButton.setBounds(newBankingItemButton.getLeft(), newBankingItemButton.getBottom()+spacing, newBankingItemButton.getWidth(), newBankingItemButton.getHeight());
        currentBankingItemView.setBounds(newBankingItemButton.getRight()+spacing, top, 20, 20);
        currentItemNameLabel.setBounds(currentBankingItemView.getRight()+spacing, top, 150, 20);
        serverHistoryButton.setBounds(currentItemNameLabel.getRight()+spacing, top,
                Math.max(120, serverHistoryButton.getTextWidth(serverHistoryButton.getText()) + 2 * p), 20);

        int itemInfoTop = removeBankingItemButton.getBottom();
        if (modSettingsButton != null) {
            modSettingsButton.setBounds(removeBankingItemButton.getLeft(), removeBankingItemButton.getBottom()+spacing, removeBankingItemButton.getWidth(), removeBankingItemButton.getHeight());
            itemInfoTop = modSettingsButton.getBottom();
        }

        itemInfoWidget.setPosition(currentBankingItemsView.getRight()+spacing, itemInfoTop+spacing);
        itemInfoWidget.setSize(getWidth() - p - itemInfoWidget.getLeft(), getHeight() - p - itemInfoWidget.getTop());
    }


    private void onNewBankingItemSelected(ItemStack itemStack) {
        CompletableFuture<ItemID> idFuture = ItemID.getOrRegisterFromItemStackClientSide(itemStack);
        idFuture.thenAccept(id -> {
            getBankManager().allowItemIDAsync(id).thenAccept((result) ->
            {
                if(!screenIsOpen)
                    return; // Do not update if the screen is not open
                runLater(() -> {
                    if (!result) {
                        ScreenNotice.show(TEXT.ADD_FAILED);
                        return;
                    }
                    setCurrentBankingItemID(id.getStack());
                    updateCurrentBankingItemsView();
                });
            });
        });
    }
    private void setCurrentBankingItemID(ItemStack itemStack) {
        currentBankingItemID = null;
        removeBankingItemButton.setInteractive(itemStack != null);
        currentItemNameLabel.setText("");

        if(itemStack == null) {
            currentBankingItemView.setItemStack(null);
            itemInfoWidget.setItemInfo(null);
            return;
        }
        currentBankingItemView.setItemStack(null);
        currentBankingItemView.setItemStack(itemStack);
        currentBankingItemID = ItemID.of(itemStack);
        currentItemNameLabel.setText(net.kroia.banksystem.util.ItemDisplayName.of(currentBankingItemID));
        updateItemInfoData();

        /*for(ItemID itemID : getBankManager().getAllowedItemIDs()) {
            String name = itemID.getName();
            if (name.compareTo(ItemUtilities.getItemIDStr(itemStack.getItem())) == 0) {
                currentBankingItemView.setItemStack(itemID.getStack());
                currentBankingItemID = new ItemID(itemStack);
                updateItemInfoData();
                break;
            }
        }*/
    }

    public void updateCurrentBankingItemsView()
    {
        currentBankingItemsView.clearItems();
        getBankManager().getBankManagerDataAsync().thenAccept((minimalBankManagerData) -> {
            if(!screenIsOpen)
                return; // Do not update if the screen is not open
            List<ItemStack> allowedItemStacks;
            if(minimalBankManagerData == null)
            {
                allowedItemStacks = new ArrayList<>();
            }
            else {
                allowedItemStacks = minimalBankManagerData.getAllowedItemStacks();
            }
            currentBankingItemsView.setItems(allowedItemStacks);
            currentBankingItemsView.sortItems();
        });
    }
    public void updateItemInfoData()
    {
        if(currentBankingItemID == null)
            return;
        getBankManager().getItemInfoDataAsync(currentBankingItemID).thenAccept(itemInfoWidget::setItemInfo);
        //itemInfoWidget.setItemID(currentBankingItemID);
    }

    @Override
    public void tick() {
        lastTickCount++;
        if(lastTickCount > 20 && currentBankingItemID != null)
        {
            lastTickCount = 0;
            updateItemInfoData();
        }
    }
}
