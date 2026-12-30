package net.kroia.banksystem.screen.custom;

import dev.architectury.event.events.common.TickEvent;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.clientdata.BankData;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.networking.entity.ConverterDropAllPacket;
import net.kroia.banksystem.networking.entity.GetConverterCachePacket;
import net.kroia.banksystem.screen.custom.atm.ConverterView;
import net.kroia.banksystem.screen.custom.atm.WithdrawView;
import net.kroia.banksystem.util.BankSystemGuiScreen;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.TabElement;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;

/**
 * ATM screen — Task #39 refactor. Container hosting a tab bar ({@link TabElement}) and two
 * panels ({@link WithdrawView}, {@link ConverterView}).
 *
 * <p>The {@code selectAccountButton} lives at the screen level and drives both:
 * <ul>
 *     <li>{@link WithdrawView} — the account whose money balance is dispensed.</li>
 *     <li>{@link ConverterView} — carried through to the "deposit remainder to bank"
 *         button so the player doesn't have to re-pick.</li>
 * </ul>
 *
 * <p>On close, if the server-side converter cache is nonzero, a
 * {@link ConverterDropAllPacket} is fired so the player never loses the remainder.
 * Backend also hooks {@code PlayerEvent.PLAYER_QUIT} as an authoritative safety net
 * for crashed / force-killed clients.
 */
public class ATMScreen extends BankSystemGuiScreen {
    private static final String PREFIX = "gui.";
    private static final String NAME = ".atm_screen.";
    public static final String COMPONENT_STR_START = PREFIX + BankSystemMod.MOD_ID + NAME;
    public static final Component TITLE = Component.translatable(COMPONENT_STR_START + "title");

    public static final Component TAB_WITHDRAW = Component.translatable(COMPONENT_STR_START + "tab_withdraw");
    public static final Component TAB_CONVERT = Component.translatable(COMPONENT_STR_START + "tab_convert");

    // Tooltip keys added by the backend agent — see task instructions.
    private static final String TOOLTIP_TAB_WITHDRAW_KEY   = COMPONENT_STR_START + "tooltip.tab_withdraw";
    private static final String TOOLTIP_TAB_CONVERT_KEY    = COMPONENT_STR_START + "tooltip.tab_convert";
    private static final String TOOLTIP_SELECT_ACCOUNT_KEY = COMPONENT_STR_START + "tooltip.select_account";

    private final Frame rootElement;

    private final TabElement tabs = new TabElement();

    private final BankAccountSelectionScreen.AccountButton selectAccountButton;

    private final WithdrawView withdrawView;
    private final ConverterView converterView;

    private static ATMScreen instance = null;
    private static boolean tickListenerRegistered = false;
    private static long lastTickCount = 0;

    private int currentSelectedAccountNumber = 0;

    public ATMScreen() {
        super(TITLE);
        rootElement = new Frame();
        addElement(rootElement);

        // Zero the client-side cache mirror on open — the previous ATMScreen may
        // have left a stale value that would flash for up to 1 s before the first
        // poll response overwrites it. Fire an immediate poll so the first display
        // value is authoritative rather than a static 0. Polish-round item 2.
        ConverterView.ClientCache.clear();
        try {
            GetConverterCachePacket.sendRequest().thenAccept(ConverterView.ClientCache::set);
        } catch (Throwable t) {
            if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.LOGGER != null)
                BACKEND_INSTANCES.LOGGER.warn(
                        "[ATMScreen] Failed to send initial GetConverterCachePacket: " + t.getMessage());
        }

        // --- Shared: account selector ------------------------------------------------
        selectAccountButton = new BankAccountSelectionScreen.AccountButton();
        selectAccountButton.setOnFallingEdge(() -> {
            BankAccountSelectionScreen selectionScreen = new BankAccountSelectionScreen(
                    this, minecraft.player.getUUID(),
                    (accountNumber) -> this.currentSelectedAccountNumber = accountNumber);
            net.kroia.modutilities.gui.client.ClientCompat.setScreen(selectionScreen);
        });
        applyTopTooltip(selectAccountButton, TOOLTIP_SELECT_ACCOUNT_KEY);
        // drawn over the free right part of the tab title row
        selectAccountButton.setOverlay(true);

        // --- Panels ------------------------------------------------------------------
        withdrawView  = new WithdrawView(() -> currentSelectedAccountNumber);
        converterView = new ConverterView(() -> currentSelectedAccountNumber);

        // --- Tab bar -----------------------------------------------------------------
        String[] tabTooltips = {TOOLTIP_TAB_WITHDRAW_KEY, TOOLTIP_TAB_CONVERT_KEY};
        tabs.setTitleElementHoverTooltipMouseAlignment(GuiElement.Alignment.TOP);
        tabs.setTitleElementHoverTooltipSupplier(i -> Component.translatable(tabTooltips[i]).getString());
        tabs.addTab(TAB_WITHDRAW.getString(), withdrawView); // the first tab is the selected one
        tabs.addTab(TAB_CONVERT.getString(), converterView);
        rootElement.addChild(tabs);
        rootElement.addChild(selectAccountButton); // after the tabs: drawn over them and clicked first

        // --- Tick registration --------------------------------------------------------
        lastTickCount = System.currentTimeMillis();
        if (!tickListenerRegistered) {
            TickEvent.PLAYER_POST.register(ATMScreen::onClientTick);
            tickListenerRegistered = true;
        }
        instance = this;

        updateBalanceView();

        getBankManager().getPersonalBankAccountDataAsync(Minecraft.getInstance().player.getUUID())
                .thenAccept((accountData) -> {
                    if (accountData != null && !accountData.bankData.isEmpty()) {
                        currentSelectedAccountNumber = accountData.accountNumber;
                        selectAccountButton.setAccountData(accountData);
                        updateBalanceView();
                    }
                });
    }

    public static void openScreen() {
        ATMScreen screen = new ATMScreen();
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
    }

    @Override
    public void onClose() {
        super.onClose();
        instance = null;

        // Task #39 acceptance criterion G — auto-drop remainder on close so the
        // player never silently loses cached banknotes. Server has an authoritative
        // PLAYER_QUIT safety net for the crashed / force-killed client case.
        long cache = ConverterView.ClientCache.get();
        if (cache > 0) {
            try {
                ConverterDropAllPacket.sendPacket();
            } catch (Throwable t) {
                if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.LOGGER != null)
                    BACKEND_INSTANCES.LOGGER.warn(
                            "[ATMScreen] Failed to send ConverterDropAllPacket on close (cache="
                                    + cache + "): " + t.getMessage());
            }
        }
        // Polish-round item 2 — unconditionally clear the client mirror so the next
        // ATMScreen open starts from an authoritative 0 (further overwritten by the
        // ctor's immediate poll).
        ConverterView.ClientCache.clear();
    }

    /**
     * Top-of-screen tooltip helper — tooltip renders BELOW the cursor so it clears
     * the screen title area. Applied to the shared account selector.
     */
    private static void applyTopTooltip(GuiElement el, String translationKey) {
        final String text = Component.translatable(translationKey).getString();
        el.setHoverTooltipSupplier(() -> text);
        el.setHoverTooltipMousePositionAlignment(GuiElement.Alignment.TOP);
    }

    @Override
    protected void updateLayout(Gui gui) {
        int width = (getWidth() * 3) / 4;
        int height = getHeight();

        int padding = 5;
        int spacing = 5;

        int leftEdge = (getWidth() - width) / 2 + padding;

        rootElement.setBounds(leftEdge, padding, width - 2 * padding, height - 2 * padding);
        int innerPadding = 5;
        int innerWidth = rootElement.getWidth() - 2 * innerPadding;
        int innerHeight = rootElement.getHeight() - 2 * innerPadding;

        // The tabs fill the frame (their content starts below the 20 px title row); the account selector takes the
        // right half of that row.
        tabs.setBounds(innerPadding, innerPadding, innerWidth, innerHeight);
        int accountWidth = innerWidth / 2 - spacing;
        selectAccountButton.setBounds(innerPadding + innerWidth - accountWidth, innerPadding, accountWidth, 20);
    }

    private static void onClientTick(Player player) {
        if (net.kroia.modutilities.gui.client.ClientCompat.screen() != instance || instance == null)
            return;

        long currentTickCount = System.currentTimeMillis();
        if (currentTickCount - lastTickCount > 1000) {
            lastTickCount = currentTickCount;
            instance.updateBalanceView();
            instance.converterView.tick();
        }
    }

    /**
     * Refresh the withdraw tab's balance from the currently selected account's
     * money bank. Async — completes on the render thread thanks to the client
     * bank manager's futures.
     */
    private void updateBalanceView() {
        getBankManager().getBankAccountDataAsync(currentSelectedAccountNumber).thenAccept((accountData) -> {
            if (instance == null || accountData == null)
                return;

            selectAccountButton.setAccountData(accountData);
            long balance = 0;
            if (accountData.bankData.containsKey(MoneyItem.getItemID())) {
                BankData minimalBankData = accountData.bankData.get(MoneyItem.getItemID());
                balance = minimalBankData.balance();
            }
            withdrawView.setBalance(balance);
        });
    }
}
