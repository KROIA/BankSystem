package net.kroia.banksystem.util;

import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bankmanager.IClientBankManager;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.kroia.modutilities.gui.elements.TextBox;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics; // mc<=1.21.11
//import net.minecraft.client.gui.GuiGraphicsExtractor; // mc>=26.1
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;

import java.util.UUID;

public abstract class BankSystemGuiScreen extends GuiScreen {

    protected static BankSystemModBackend.Instances BACKEND_INSTANCES;

    private static boolean jeiModLoaded = false;
    public static void setJeiModLoaded(boolean loaded) { jeiModLoaded = loaded; }
    public static boolean isJeiModLoaded() { return jeiModLoaded; }
    public static final float guiScale = 0.8f;
    /** Interval (client ticks, 5 s) at which open history / log / order screens re-request their data. */
    public static final int AUTO_REFRESH_TICKS = 100;
    protected BankSystemGuiScreen(Component pTitle) {
        super(pTitle);
        setGuiScale(guiScale);
    }
    protected BankSystemGuiScreen(Component pTitle, Screen parent) {
        super(pTitle, parent);
        setGuiScale(guiScale);
    }

    public static void setBackend(BankSystemModBackend.Instances backend) {
        BACKEND_INSTANCES = backend;
    }

    /**
     * v2.1.0 hotfix (crash on unpause/save) — swap the active screen from inside a
     * GUI event callback. {@code Minecraft.setScreen} mutates the screen/GUI tree;
     * calling it while ModUtilities is still iterating element children (click
     * dispatch, {@code GuiElement.init}) throws {@link java.util.ConcurrentModificationException}.
     * {@code tell(...)} always enqueues (unlike {@code execute(...)}, which runs
     * inline when already on the render thread), so the swap happens after the
     * current event pass completes.
     */
    public static void switchScreen(Screen newScreen) {
        runLater(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(newScreen));
    }

    /**
     * Enqueues {@code task} on the client thread (FIFO, after the current event
     * pass). Tasks run in the order they were queued, so a task queued after a
     * {@link #switchScreen} call runs once that screen swap has happened.
     */
    public static void runLater(Runnable task) {
        //Minecraft.getInstance().tell(task); // mc<=1.21.1
        Minecraft.getInstance().schedule(task); // mc>=1.21.2
    }

    /** Fixes the side of an element's tooltip; without it ModUtilities picks the side by the mouse position. */
    public static void pinTooltipAlignment(net.kroia.modutilities.gui.elements.base.GuiElement element,
                                           net.kroia.modutilities.gui.elements.base.GuiElement.Alignment alignment) {
        element.setHoverTooltipMousePositionAlignment(alignment);
    }

    protected IClientBankManager getBankManager() {
        return BACKEND_INSTANCES.CLIENT_BANK_MANAGER;
    }

    /** Amber of a Save button while there are unsaved edits. */
    public static final int UNSAVED_COLOR = GuiColors.UNSAVED;

    /**
     * Recolors a button including its hover/pressed shades. {@code color} 0 restores the default
     * button colors. Cheap enough to call every frame.
     */
    public static void setButtonColor(net.kroia.modutilities.gui.elements.EmptyButton button, int color) {
        GuiColors.setButtonColor(button, color);
    }

    /**
     * @return true if the server this client is connected to is the MASTER server
     *         (or a regular single server, which acts as its own master). Synced at
     *         player join via {@code PlayerJoinSyncPacket}; used to gate master-only
     *         UI such as the "Mod Settings" button. UI gating only — the server
     *         independently enforces admin + master status in {@code ModSettingsRequest}.
     */
    protected static boolean isMasterServer() {
        return BACKEND_INSTANCES.CLIENT_SETTINGS.isMasterServer();
    }

    /**
     * Invisible vanilla {@link EditBox} that mirrors the focus state of the
     * ModUtilities text-input elements for OTHER mods' benefit — same mechanism
     * as in {@code BankSystemGuiContainerScreen}, see the detailed javadoc
     * there. Covers the standalone screens (e.g. the BalanceHistory search box).
     */
    private final EditBox modTextInputFocusProxy =
            new EditBox(Minecraft.getInstance().font, 0, 0, 0, 0, Component.empty());

    @Override
    public void render(GuiGraphics pGuiGraphics, int pMouseX, int pMouseY, float pPartialTick) { // mc<=1.21.11
    //public void render(GuiGraphicsExtractor pGuiGraphics, int pMouseX, int pMouseY, float pPartialTick) { // mc>=26.1
        modTextInputFocusProxy.setFocused(getGui().getFocusedElement() instanceof TextBox);
        super.render(pGuiGraphics, pMouseX, pMouseY, pPartialTick);
    }

    protected LocalPlayer getThisPlayer()
    {
        return Minecraft.getInstance().player;
    }
    protected UUID getThisPlayerUUID()
    {
        return getThisPlayer().getUUID();
    }
    protected String getThisPlayerName()
    {
        return getThisPlayer().getDisplayName().getString();
    }


    protected void info(String msg)
    {
        BACKEND_INSTANCES.LOGGER.debug("[BankSystemGuiScreen] " + msg);
    }
    protected void error(String msg)
    {
        BACKEND_INSTANCES.LOGGER.error("[BankSystemGuiScreen] " + msg);
    }
    protected void error(String msg, Throwable e)
    {
        BACKEND_INSTANCES.LOGGER.error("[BankSystemGuiScreen] " + msg, e);
    }
    protected void warn(String msg)
    {
        BACKEND_INSTANCES.LOGGER.warn("[BankSystemGuiScreen] " + msg);
    }
    protected void debug(String msg)
    {
        BACKEND_INSTANCES.LOGGER.debug("[BankSystemGuiScreen] " + msg);
    }
}
