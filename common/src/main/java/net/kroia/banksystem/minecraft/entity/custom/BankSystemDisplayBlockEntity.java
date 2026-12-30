package net.kroia.banksystem.minecraft.entity.custom;

import net.kroia.modutilities.NbtCompat;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.BankSystemModSettings;
import net.kroia.banksystem.api.bankmanager.ISyncServerBankManager;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.banking.clientdata.BankData;
import net.kroia.banksystem.data.filter.EqualityFilter;
import net.kroia.banksystem.integration.computercraft.BankDisplayHost;
import net.kroia.banksystem.integration.computercraft.BankDisplayLogic;
import net.kroia.banksystem.integration.computercraft.ComputerCraftSupport;
import net.kroia.banksystem.integration.computercraft.drawing.ChartSpaceMapper;
import net.kroia.banksystem.integration.computercraft.drawing.DisplayDrawing;
import net.kroia.banksystem.integration.computercraft.drawing.DrawFrame;
import net.kroia.banksystem.integration.computercraft.drawing.DrawingLayer;
import net.kroia.banksystem.networking.entity.DisplayFramePacket;
import org.jetbrains.annotations.Nullable;
import net.kroia.banksystem.data.table.record.BalanceHistoryRecord;
import net.kroia.banksystem.minecraft.entity.BankSystemEntities;
import net.kroia.banksystem.networking.BankSystemNetworking;
import net.kroia.banksystem.networking.general.BalanceHistoryRequest;
import net.kroia.banksystem.screen.widgets.BalanceHistoryChart;
import net.kroia.banksystem.util.ItemColorUtil;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.ColorUtilities;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.display.AbstractDisplayBlockEntity;
import net.kroia.modutilities.gui.display.ContentBuilder;
import net.kroia.modutilities.gui.display.DisplayConfig;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.*;
import java.util.concurrent.CompletableFuture;

public class BankSystemDisplayBlockEntity extends AbstractDisplayBlockEntity implements BankDisplayHost {

    // Labels set on the server side render in the server language (English on a dedicated server).
    private static final String PREFIX = "gui.banksystem.display.";
    public static final Component BALANCE_OVERVIEW_TEXT = Component.translatable(PREFIX + "balance_overview");
    public static final Component BALANCE_HISTORY_TEXT = Component.translatable("gui.banksystem.balance_history.title");
    private static final Component TITLE_TEXT = Component.translatable("block.banksystem.banksystem_display_block");
    private static final Component CONFIGURE_HINT_TEXT = Component.translatable(PREFIX + "configure_hint");
    private static final Component LOADING_TEXT = Component.translatable(PREFIX + "loading");
    private static final Component STATUS_LOADING_TEXT = Component.translatable(PREFIX + "status_loading");
    private static final Component STATUS_NO_DATA_TEXT = Component.translatable(PREFIX + "status_no_data");

    public enum DisplayType {
        NONE("none", "Select Display"),
        BALANCE_OVERVIEW("balance_overview", "Balance Overview"),
        BALANCE_HISTORY("balance_history", "Balance History");

        private final String id;
        private final String displayName;

        DisplayType(String id, String displayName) {
            this.id = id;
            this.displayName = displayName;
        }

        public String getId() { return id; }
        public String getDisplayName() { return displayName; }

        public static DisplayType fromId(String id) {
            for (DisplayType type : values()) {
                if (type.id.equals(id)) return type;
            }
            return NONE;
        }
    }

    // ── Display config ──

    private static final DisplayConfig DISPLAY_CONFIG = new DisplayConfig(
            256, 256, 2, 4096,
            -14.0f / 16.0f + 0.001f,
            facing -> switch (facing) {
                case NORTH -> Block.box(0, 0, 14, 16, 16, 16);
                case SOUTH -> Block.box(0, 0, 0, 16, 16, 2);
                case EAST  -> Block.box(0, 0, 0, 2, 16, 16);
                case WEST  -> Block.box(14, 0, 0, 16, 16, 16);
                default -> Block.box(0, 0, 14, 16, 16, 16);
            },
            1, 0
    );

    // ── Balance overview constants ──

    private static final int COLS_PER_DISPLAY = 2;
    private static final int DISPLAY_UNIT = 256;
    private static final int OV_ROW_HEIGHT = 20;
    private static final int OV_MARGIN = 8;
    private static final int OV_FRAME_PAD = 6;
    private static final int OV_HEADER_HEIGHT = 36;
    private static final int OV_FRAME_BG = ColorUtilities.getRGB(20, 20, 30, 180);
    private static final int OV_FRAME_OUTLINE = ColorUtilities.getRGB(80, 100, 140);
    private static final int OV_LABEL_COLOR = ColorUtilities.getRGB(220, 220, 220);
    private static final int OV_COMP_COLOR = ColorUtilities.getRGB(160, 170, 200);
    private static final float OV_COMP_FONT_SCALE = 0.55f;

    // ── Balance history constants ──

    private static final int MAX_LEGEND_ITEMS = 15;
    private static final int LEGEND_ENTRY_SIZE = 20;
    private static final int LEGEND_WIDTH = 24;
    private static final int HIST_MARGIN = 6;

    // ── Backend ──

    private static BankSystemModBackend.Instances BACKEND;

    public static void setBackend(BankSystemModBackend.Instances backend) {
        BACKEND = backend;
    }

    // ── Configuration state ──

    private DisplayType displayType = DisplayType.NONE;
    private int accountNumber = 0;
    private int tickCounter = 0;
    private boolean pendingRebuild = false;

    // ── Who the shown account belongs to ──

    /**
     * The player whose access the shown account depends on: who configured the display (Lua: the block's owner). Null on a
     * display saved before this was stored: it keeps showing its account until it is configured again.
     */
    private @Nullable UUID configuredBy;
    /** That player has no access to the account any more: the display shows a note instead of the data. Saved and synced. */
    private boolean accessLost;
    /** The last poll's answer (false = no access), applied on the next tick. */
    private volatile @Nullable Boolean polledAccess;
    private static final String CONFIGURED_BY_KEY = "ConfiguredBy";
    private static final String ACCESS_LOST_KEY = "accessLost";
    /** Client: {@link #accessLost} changed in the last loaded tag, so afterLoad rebuilds the screen. */
    private boolean accessChanged;

    // ── Lua / drawing state (BS-319) ──

    private @Nullable UUID owner = null;
    private final DisplayDrawing drawing = new DisplayDrawing(ComputerCraftSupport.DISPLAY_LIMITS);
    private final BankDisplayLogic logic = new BankDisplayLogic(this);
    private @Nullable DrawingLayer drawingLayer;

    // ── Balance overview state ──

    private int slotCount = 0;
    private volatile boolean overviewDataPending = false;
    private volatile BankAccountData pendingOverviewData = null;
    private Label overviewAccountLabel;
    private final List<ItemView> overviewIcons = new ArrayList<>();
    private final List<Label> overviewLabels = new ArrayList<>();
    private final List<Label> overviewCompLabels = new ArrayList<>();
    private String pendingOverviewAccountText = null;
    private ListTag pendingOverviewSlotData = null;
    /** Icon stacks decoded from the update tag (ItemView is DISPLAY-only, its stack is not synced by the GUI input). */
    private List<ItemStack> pendingOverviewStacks = null;

    // ── Balance history state ──

    private BalanceHistoryChart historyChart;
    private Label historyStatusLabel;
    private final List<Frame> legendFrames = new ArrayList<>();
    private final List<ItemView> legendIcons = new ArrayList<>();
    private volatile boolean historyDataPending = false;
    private volatile List<BalanceHistoryRecord> pendingHistoryRecords = null;
    private CompoundTag pendingChartState = null;
    private String pendingStatusText = null;
    private ListTag pendingLegendData = null;
    private List<ItemStack> pendingLegendStacks = null;
    private int[] legendOutlineColors = new int[0];
    private int[] legendBgColors = new int[0];
    private boolean[] legendVisible = new boolean[0];

    public BankSystemDisplayBlockEntity(BlockPos pos, BlockState blockState) {
        super(BankSystemEntities.BANKSYSTEM_DISPLAY_BLOCK_ENTITY.get(), pos, blockState);
    }

    // ── Public API ──

    /** Set when the block is placed: the placing player, or null (a machine, /setblock) which leaves the block without an owner. */
    public void setOwner(@Nullable UUID owner) {
        this.owner = owner;
        setChanged();
    }

    public BankDisplayLogic getLogic() { return logic; }

    // ── BankDisplayHost (Lua side): a multi-block screen answers with its controller ──

    /** The controller, noted every server tick: Lua calls run on the computer thread, where level.getBlockEntity gives null. */
    private volatile @Nullable BankSystemDisplayBlockEntity controllerRef;

    @Override
    public void serverTick() {
        super.serverTick();
        controllerRef = isController() ? null
                : getControllerEntity() instanceof BankSystemDisplayBlockEntity ctrl ? ctrl : null;
    }

    private BankSystemDisplayBlockEntity target() {
        if (getControllerEntity() instanceof BankSystemDisplayBlockEntity ctrl) return ctrl;
        BankSystemDisplayBlockEntity c = controllerRef; // off the server thread
        return c != null && !c.isRemoved() && c.getBlockPos().equals(getControllerPos()) ? c : this;
    }

    @Override public BlockEntity blockEntity() { return this; }
    @Override public BlockPos displayPos() { return target().getBlockPos(); }
    @Override public @Nullable UUID owner() { return owner; }
    @Override public DisplayDrawing drawing() { return target().drawing; }
    @Override public DisplayType displayType() { return target().displayType; }
    @Override public int accountNumber() { return target().accountNumber; }

    @Override
    public int[] canvasSize() {
        BankSystemDisplayBlockEntity t = target();
        return new int[]{Math.max(1, t.groupWidth) * DISPLAY_CONFIG.virtualWidth(), Math.max(1, t.groupHeight) * DISPLAY_CONFIG.virtualHeight()};
    }

    /** BS-338: the unconfigured screen shows "Right-click to configure"; a Lua script can switch it off. */
    private static final String PLACEHOLDER_KEY = "placeholderEnabled";
    private boolean placeholderEnabled = true;
    /** Client: the flag changed in the last loaded tag, so afterLoad rebuilds the screen. */
    private boolean placeholderChanged;

    @Override public boolean isPlaceholderEnabled() { return target().placeholderEnabled; }

    @Override
    public void setPlaceholderEnabled(boolean enabled) {
        BankSystemDisplayBlockEntity t = target();
        runOnServerThread(() -> {
            if (t.placeholderEnabled == enabled) return;
            t.placeholderEnabled = enabled;
            t.setChanged();
            t.propagateConfigToGroup(); // a later controller of the group keeps it
            if (t.displayType == DisplayType.NONE) t.rebuildGui(); // rebuilds and syncs
            else t.syncToClientPublic();
        });
    }

    /** Called on the script's thread: the frame is stored and sent from the server thread. */
    @Override
    public void sendFrame(DrawFrame frame) {
        BankSystemDisplayBlockEntity t = target();
        runOnServerThread(() -> {
            t.setChanged();
            DisplayFramePacket.sendToTracking(t, frame);
        });
    }

    @Override
    public void applyFrame(DrawFrame frame) {
        if (drawing.setShown(frame) && drawingLayer != null)
            drawingLayer.invalidate();
    }

    @Override
    public void applyConfig(DisplayType type, int account) {
        BankSystemDisplayBlockEntity t = target();
        UUID by = owner; // the Lua API checked this block's owner against the account
        runOnServerThread(() -> t.setConfig(type, account, by));
    }

    private void runOnServerThread(Runnable action) {
        if (level == null || level.getServer() == null || level.getServer().isSameThread())
            action.run();
        else
            level.getServer().execute(action);
    }

    private @Nullable ChartSpaceMapper chartMapper() {
        return displayType == DisplayType.BALANCE_HISTORY && historyChart != null ? historyChart.asChartSpaceMapper() : null;
    }

    private static void addDrawingLayer(Gui gui, int w, int h) {
        DrawingLayer layer = new DrawingLayer();
        layer.setBounds(0, 0, w, h);
        gui.addElement(layer);
    }

    public DisplayType getDisplayType() { return displayType; }
    public int getAccountNumber() { return accountNumber; }

    public void adoptConfig(DisplayType type, int account) {
        this.displayType = type;
        this.accountNumber = account;
        setChanged();
    }

    /** A new block next to a configured one shows the same, under the same player's access. */
    public void adoptConfig(BankSystemDisplayBlockEntity other) {
        adoptConfig(other.displayType, other.accountNumber);
        this.configuredBy = other.configuredBy;
    }

    /** Without a configuring player: no access check, like a display saved before the player was stored. */
    public void setConfig(DisplayType type, int account) {
        setConfig(type, account, null);
    }

    public void setConfig(DisplayType type, int account, @Nullable UUID configuredBy) {
        this.configuredBy = configuredBy;
        this.accessLost = false;
        this.polledAccess = null;
        this.pendingOverviewData = null;
        this.pendingHistoryRecords = null;
        DisplayType oldType = this.displayType;
        this.displayType = type;
        this.accountNumber = account;
        this.tickCounter = 0;

        if (level != null && !level.isClientSide()) {
            propagateConfigToGroup();
            if (oldType != type) {
                net.minecraft.core.Direction facing = getBlockState().getValue(HorizontalDirectionalBlock.FACING);
                AbstractDisplayBlockEntity.recalculateGroups(level, getBlockPos(), facing);
            }
            rebuildGui();
        }
    }

    private void propagateConfigToGroup() {
        if (level == null || !isController()) return;
        BlockPos myPos = getBlockPos();
        int radius = getGroupWidth() + getGroupHeight();
        for (BlockPos checkPos : BlockPos.betweenClosed(
                myPos.offset(-radius, -radius, -radius),
                myPos.offset(radius, radius, radius))) {
            if (checkPos.equals(myPos)) continue;
            BlockEntity be = level.getBlockEntity(checkPos);
            if (be instanceof BankSystemDisplayBlockEntity other) {
                BlockPos otherCtrl = other.getControllerPos();
                if (myPos.equals(otherCtrl)) {
                    other.displayType = this.displayType;
                    other.accountNumber = this.accountNumber;
                    other.configuredBy = this.configuredBy;
                    other.accessLost = false;
                    other.placeholderEnabled = this.placeholderEnabled;
                    other.setChanged();
                }
            }
        }
    }

    // ── AbstractDisplayBlockEntity overrides ──

    @Override
    public DisplayConfig getDisplayConfig() {
        return DISPLAY_CONFIG;
    }

    @Override
    public ContentBuilder getContentBuilder() {
        if (accessLost && displayType != DisplayType.NONE) {
            final Component title = displayType == DisplayType.BALANCE_OVERVIEW ? BALANCE_OVERVIEW_TEXT : BALANCE_HISTORY_TEXT;
            final int account = accountNumber;
            return (gui, w, h) -> { buildNoAccessUI(gui, w, h, title, account); addDrawingLayer(gui, w, h); };
        }
        return switch (displayType) {
            case NONE -> {
                final boolean placeholder = placeholderEnabled;
                yield (gui, w, h) -> { if (placeholder) buildUnconfiguredUI(gui, w, h); addDrawingLayer(gui, w, h); };
            }
            case BALANCE_OVERVIEW -> {
                int count = queryItemCount();
                if (count > 0) slotCount = count;
                final int c = slotCount;
                yield (gui, w, h) -> { buildBalanceOverview(gui, w, h, c); addDrawingLayer(gui, w, h); };
            }
            case BALANCE_HISTORY -> {
                final int[] outColors = legendOutlineColors;
                final int[] bgColors = legendBgColors;
                final boolean[] vis = legendVisible;
                yield (gui, w, h) -> { buildBalanceHistory(gui, w, h, outColors, bgColors, vis); addDrawingLayer(gui, w, h); };
            }
        };
    }

    @Override
    public String getChannelId() {
        return switch (displayType) {
            case NONE -> "10";
            case BALANCE_HISTORY -> "11";
            case BALANCE_OVERVIEW -> "12";
        };
    }

    @Override
    public boolean opensSyncedScreenOnUse() {
        return displayType != DisplayType.NONE && accountNumber > 0;
    }

    @Override
    protected void wireCallbacks(Gui gui) {
        clearGuiReferences();
        for (var el : gui.getElements()) {
            if (el instanceof DrawingLayer layer) {
                drawingLayer = layer;
                layer.bind(drawing, this::chartMapper);
            }
        }
        switch (displayType) {
            case BALANCE_OVERVIEW -> wireOverviewCallbacks(gui);
            case BALANCE_HISTORY -> wireHistoryCallbacks(gui);
            default -> {}
        }
        applyPendingState();
    }

    @Override
    protected void onControllerTick() {
        if (pendingRebuild) {
            pendingRebuild = false;
            tickCounter = 0;
            rebuildGui();
            return;
        }

        tickCounter++;

        Boolean access = polledAccess;
        if (access != null) {
            polledAccess = null;
            if (access == accessLost) { // lost or regained
                setAccessLost(!access);
                return;
            }
        }

        if (displayType == DisplayType.BALANCE_OVERVIEW && accountNumber != 0) {
            BankAccountData ovData = pendingOverviewData;
            if (ovData != null) {
                pendingOverviewData = null;
                overviewDataPending = false;
                applyOverviewData(ovData);
            }
            if (tickCounter % 20 == 0 || tickCounter == 1) {
                requestOverviewData();
            }
        } else if (displayType == DisplayType.BALANCE_HISTORY && accountNumber != 0) {
            List<BalanceHistoryRecord> records = pendingHistoryRecords;
            if (records != null) {
                pendingHistoryRecords = null;
                historyDataPending = false;
                applyHistoryData(records);
            }
            if (tickCounter % 1200 == 0 || tickCounter == 1) {
                requestHistoryData();
            } else if (tickCounter % 100 == 0) {
                // access only: history is read rarely, a removed member must not keep seeing it for a minute
                ifAccessible(() -> CompletableFuture.completedFuture(null));
            }
        }
    }

    /** Marks a refresh tag that leaves the drawn frame out: the client keeps the frame it has. */
    private static final String FRAME_KEPT = "drawFrameKept";
    private boolean frameOmitted;

    /**
     * A display refresh (balance, history, config) leaves the drawn frame out: render() already sent it with
     * DisplayFramePacket. Chunk loading still uses getUpdateTag, so a joining player gets the frame there.
     */
    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return withoutFrame(super::getUpdatePacket);
    }

    /** The tag a display refresh sends (the update tag without the frame). */
    public CompoundTag refreshTag(HolderLookup.Provider registries) {
        return withoutFrame(() -> getUpdateTag(registries));
    }

    private <T> T withoutFrame(java.util.function.Supplier<T> body) {
        frameOmitted = true;
        try {
            return body.get();
        } finally {
            frameOmitted = false;
        }
    }

    @Override
    protected void saveCustomData(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putString("displayType", displayType.getId());
        tag.putInt("accountNumber", accountNumber);
        if (!placeholderEnabled) tag.putBoolean(PLACEHOLDER_KEY, false);
        if (accessLost) tag.putBoolean(ACCESS_LOST_KEY, true);
        if (frameOmitted)
            tag.putBoolean(FRAME_KEPT, true);
        else
            drawing.shown().save(tag);

        if (displayType == DisplayType.BALANCE_OVERVIEW) {
            saveOverviewData(tag, registries);
        } else if (displayType == DisplayType.BALANCE_HISTORY) {
            saveHistoryData(tag, registries);
        }
    }

    @Override
    protected void loadCustomData(CompoundTag tag, HolderLookup.Provider registries) {
        if (tag.contains("displayType")) {
            displayType = DisplayType.fromId(NbtCompat.getString(tag, "displayType"));
        }
        if (tag.contains("accountNumber")) {
            accountNumber = NbtCompat.getInt(tag, "accountNumber");
        }
        // here and not in afterLoad: the screen built right after this already asks for data; never in the client sync tag
        if (tag.contains(CONFIGURED_BY_KEY)) configuredBy = NbtCompat.getUUID(tag, CONFIGURED_BY_KEY);
        boolean placeholder = !tag.contains(PLACEHOLDER_KEY) || NbtCompat.getBoolean(tag, PLACEHOLDER_KEY);
        placeholderChanged = placeholder != placeholderEnabled;
        placeholderEnabled = placeholder;
        boolean lost = tag.contains(ACCESS_LOST_KEY) && NbtCompat.getBoolean(tag, ACCESS_LOST_KEY);
        accessChanged = lost != accessLost;
        accessLost = lost;
        if (!tag.contains(FRAME_KEPT))
            drawing.setShown(DrawFrame.load(tag));
        loadOverviewData(tag, registries);
        loadHistoryData(tag, registries);
    }

    //@Override // mc<=1.21.5
    //protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) { DisplayType oldType = displayType; int oldAccount = accountNumber; int oldSlotCount = slotCount; super.loadAdditional(tag, registries); afterLoad(tag, registries, oldType, oldAccount, oldSlotCount); } // mc<=1.21.5
    @Override // mc>=1.21.6
    protected void loadAdditional(net.minecraft.world.level.storage.ValueInput input) { DisplayType oldType = displayType; int oldAccount = accountNumber; int oldSlotCount = slotCount; super.loadAdditional(input); afterLoad(net.kroia.modutilities.NbtCompat.readAll(input), input.lookup(), oldType, oldAccount, oldSlotCount); } // mc>=1.21.6

    // The players are written by saveAdditional only: the client update tag (writeState) does not carry them.
    //@Override // mc<=1.21.5
    //protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) { super.saveAdditional(tag, registries); savePlayers(tag); } // mc<=1.21.5
    @Override // mc>=1.21.6
    protected void saveAdditional(net.minecraft.world.level.storage.ValueOutput output) { super.saveAdditional(output); CompoundTag tag = new CompoundTag(); savePlayers(tag); net.kroia.modutilities.NbtCompat.writeAll(output, tag); } // mc>=1.21.6

    private void savePlayers(CompoundTag tag) {
        if (owner != null) NbtCompat.putUUID(tag, "Owner", owner);
        if (configuredBy != null) NbtCompat.putUUID(tag, CONFIGURED_BY_KEY, configuredBy);
    }

    /** Client controller refresh after the base class loaded the tag (version-neutral part of loadAdditional). */
    private void afterLoad(CompoundTag tag, HolderLookup.Provider registries, DisplayType oldType, int oldAccount, int oldSlotCount) {
        if (tag.contains("Owner")) owner = NbtCompat.getUUID(tag, "Owner"); // saved with the block, never in the client sync tag
        if (level != null && level.isClientSide() && isController()) {
            // Re-load pending data: super.loadAdditional calls buildAndInitGui→wireCallbacks
            // →applyPendingState which consumes it, then gui.deserializeTree replaces all
            // elements with componentless copies. Re-loading ensures the data is available
            // for the final applyPendingState below.
            loadOverviewData(tag, registries);
            loadHistoryData(tag, registries);

            if (oldType != this.displayType || oldAccount != this.accountNumber || oldSlotCount != this.slotCount || placeholderChanged || accessChanged) {
                rebuildGui();
            }
            if (gui != null) {
                wireCallbacks(gui);
                applyPendingState();
            }
        }
    }

    @Override
    public void onInputSynced() {}

    // ── Access of the configuring player ──

    /**
     * Reads the account data only while the account exists and the configuring player (if stored) may still show it,
     * and notes that answer for the next tick. Null = no access. An answer that arrives after the display was
     * configured again fails, so it is dropped.
     */
    public <T> CompletableFuture<T> ifAccessible(java.util.function.Supplier<CompletableFuture<T>> read) { // public: test seam
        UUID player = configuredBy;
        int account = accountNumber;
        // without the master the check would answer "no member": fail instead, so the screen keeps what it shows
        if (masterMissing())
            return CompletableFuture.failedFuture(new IllegalStateException("no connection to the master"));
        var manager = BACKEND.SERVER_BANK_MANAGER.getAsync();
        CompletableFuture<Boolean> check = player == null ? manager.bankAccountExistsAsync(account)
                : net.kroia.banksystem.networking.entity.UpdateDisplayBlockConfigPacket.checkShowAccount(player, account)
                        .thenCompose(may -> may ? manager.bankAccountExistsAsync(account) : CompletableFuture.completedFuture(false));
        return check.thenCompose(allowed -> {
            requireConfig(player, account);
            if (!allowed && masterMissing()) // the link dropped during the check
                throw new IllegalStateException("no connection to the master");
            polledAccess = allowed;
            return allowed ? read.get() : CompletableFuture.<T>completedFuture(null);
        }).thenApply(result -> {
            requireConfig(player, account);
            return result;
        });
    }

    private static boolean masterMissing() {
        return BACKEND.isSlaveServer && !net.kroia.banksystem.util.MultiServerUtils.canInteractWithBankSystem();
    }

    private void requireConfig(@Nullable UUID player, int account) {
        if (!Objects.equals(player, configuredBy) || account != accountNumber)
            throw new IllegalStateException("the display was configured again");
    }

    /** Rebuilds the screen with or without the data; the rebuilt tag carries none of it, so clients drop it too. */
    private void setAccessLost(boolean lost) {
        accessLost = lost;
        tickCounter = 0;
        slotCount = 0;
        pendingOverviewData = null;
        pendingOverviewAccountText = null;
        pendingOverviewSlotData = null;
        pendingOverviewStacks = null;
        pendingHistoryRecords = null;
        pendingChartState = null;
        pendingStatusText = null;
        pendingLegendData = null;
        pendingLegendStacks = null;
        legendOutlineColors = new int[0];
        legendBgColors = new int[0];
        legendVisible = new boolean[0];
        clearGuiReferences();
        rebuildGui();
    }

    private static void buildNoAccessUI(Gui gui, int w, int h, Component heading, int account) {
        Label title = new Label(heading.getString());
        title.setBounds(0, h / 2 - 16, w, 14);
        title.setAlignment(GuiElement.Alignment.CENTER);
        title.setTextColor(ColorUtilities.getRGB(200, 220, 255));
        gui.addElement(title);

        Label note = new Label(Component.translatable(PREFIX + "no_access", account).getString());
        note.setBounds(0, h / 2 + 2, w, 12);
        note.setAlignment(GuiElement.Alignment.CENTER);
        note.setTextColor(ColorUtilities.getRGB(140, 140, 160));
        gui.addElement(note);
    }

    /** The configuring player travels with the account to a new controller when the group is rebuilt. */
    @Override
    public CompoundTag captureTransferState() {
        CompoundTag tag = super.captureTransferState();
        if (configuredBy != null) NbtCompat.putUUID(tag, CONFIGURED_BY_KEY, configuredBy);
        return tag;
    }

    @Override
    public void applyTransferState(CompoundTag state) {
        if (state != null && level != null) {
            configuredBy = state.contains(CONFIGURED_BY_KEY) ? NbtCompat.getUUID(state, CONFIGURED_BY_KEY) : null;
            pendingRebuild = true; // the screen was built before the state arrived
        }
        super.applyTransferState(state);
    }

    // ── Internal helpers ──

    private void clearGuiReferences() {
        drawingLayer = null;
        overviewAccountLabel = null;
        overviewIcons.clear();
        overviewLabels.clear();
        overviewCompLabels.clear();
        overviewDataPending = false;
        historyChart = null;
        historyStatusLabel = null;
        legendFrames.clear();
        legendIcons.clear();
        historyDataPending = false;
    }

    private void applyPendingState() {
        // Overview pending state
        if (pendingOverviewAccountText != null && overviewAccountLabel != null) {
            overviewAccountLabel.setText(pendingOverviewAccountText);
            pendingOverviewAccountText = null;
        }
        if (pendingOverviewSlotData != null) {
            int count = Math.min(pendingOverviewSlotData.size(), Math.min(overviewIcons.size(), overviewLabels.size()));
            for (int i = 0; i < count; i++) {
                CompoundTag entry = NbtCompat.getCompound(pendingOverviewSlotData, i);
                if (entry.contains("text")) {
                    overviewLabels.get(i).setText(NbtCompat.getString(entry, "text"));
                }
                if (i < overviewCompLabels.size()) {
                    overviewCompLabels.get(i).setText(entry.contains("compText") ? NbtCompat.getString(entry, "compText") : "");
                }
                overviewIcons.get(i).setItemStack(iconAt(pendingOverviewStacks, i));
            }
            for (int i = count; i < overviewIcons.size(); i++) {
                overviewIcons.get(i).setItemStack(null);
            }
            pendingOverviewSlotData = null;
            pendingOverviewStacks = null;
        }

        // History pending state
        if (pendingChartState != null && historyChart != null) {
            historyChart.deserializeState(pendingChartState);
            pendingChartState = null;
        }
        if (pendingStatusText != null && historyStatusLabel != null) {
            historyStatusLabel.setText(pendingStatusText);
            pendingStatusText = null;
        }
        if (pendingLegendData != null) {
            int count = Math.min(pendingLegendData.size(), Math.min(legendFrames.size(), legendIcons.size()));
            for (int i = 0; i < count; i++) {
                CompoundTag entry = NbtCompat.getCompound(pendingLegendData, i);
                Frame f = legendFrames.get(i);
                f.setOutlineColor(NbtCompat.getInt(entry, "color"));
                f.setBackgroundColor(NbtCompat.getInt(entry, "bgColor"));
                f.setEnableOutline(NbtCompat.getBoolean(entry, "visible"));
                f.setEnableBackground(NbtCompat.getBoolean(entry, "visible"));
                legendIcons.get(i).setItemStack(iconAt(pendingLegendStacks, i));
            }
            for (int i = count; i < legendFrames.size(); i++) {
                legendFrames.get(i).setEnableOutline(false);
                legendFrames.get(i).setEnableBackground(false);
            }
            for (int i = count; i < legendIcons.size(); i++) {
                legendIcons.get(i).setItemStack(null);
            }
            pendingLegendData = null;
            pendingLegendStacks = null;
        }

        if (level != null && level.isClientSide() && historyChart != null) {
            recalculateClientColors();
        }
    }

    private void recalculateClientColors() {
        List<BalanceHistoryChart.LineSeries> series = historyChart.getSeries();
        int count = Math.min(series.size(), legendIcons.size());
        for (int i = 0; i < count; i++) {
            ItemStack stack = legendIcons.get(i).getItemStack();
            if (stack == null || stack.isEmpty()) continue;
            ItemID itemId = ItemID.getFromItemStack(stack);
            if (itemId == null) continue;
            int color = ItemColorUtil.getColor(itemId.getShort(), stack, i);
            series.get(i).color = color;
            int bgColor = ColorUtilities.getRGB(
                    (color >> 16) & 0xFF, (color >> 8) & 0xFF, color & 0xFF, 40);
            if (i < legendFrames.size()) {
                legendFrames.get(i).setOutlineColor(color);
                legendFrames.get(i).setBackgroundColor(bgColor);
            }
            if (i < legendOutlineColors.length) {
                legendOutlineColors[i] = color;
            }
            if (i < legendBgColors.length) {
                legendBgColors[i] = bgColor;
            }
        }
    }

    private static int parseIndex(String id) {
        int u = id.lastIndexOf('_');
        if (u < 0) return 0;
        try { return Integer.parseInt(id.substring(u + 1)); }
        catch (NumberFormatException e) { return 0; }
    }

    private static String getItemDisplayName(short itemId) {
        ItemID id = new ItemID(itemId);
        ItemStack stack = id.getStack();
        return stack.isEmpty() ? id.getName() : net.kroia.banksystem.util.ItemDisplayName.of(stack);
    }

    // =========================================================================
    // Unconfigured UI
    // =========================================================================

    private static void buildUnconfiguredUI(Gui gui, int w, int h) {
        Label title = new Label(TITLE_TEXT.getString());
        title.setBounds(0, h / 2 - 16, w, 14);
        title.setAlignment(GuiElement.Alignment.CENTER);
        title.setTextColor(ColorUtilities.getRGB(200, 220, 255));
        gui.addElement(title);

        Label hint = new Label(CONFIGURE_HINT_TEXT.getString());
        hint.setBounds(0, h / 2 + 2, w, 12);
        hint.setAlignment(GuiElement.Alignment.CENTER);
        hint.setTextColor(ColorUtilities.getRGB(140, 140, 160));
        gui.addElement(hint);
    }

    // =========================================================================
    // Balance Overview
    // =========================================================================

    private void wireOverviewCallbacks(Gui gui) {
        for (var el : gui.getElements()) {
            if (el instanceof Label l) {
                String id = l.getId();
                if ("account_label".equals(id)) {
                    overviewAccountLabel = l;
                } else if (id != null && id.startsWith("bal_")) {
                    overviewLabels.add(l);
                } else if (id != null && id.startsWith("comp_")) {
                    overviewCompLabels.add(l);
                }
            } else if (el instanceof ItemView iv) {
                String id = iv.getId();
                if (id != null && id.startsWith("icon_")) {
                    overviewIcons.add(iv);
                }
            }
        }
        overviewIcons.sort(Comparator.comparingInt(a -> parseIndex(a.getId())));
        overviewLabels.sort(Comparator.comparingInt(a -> parseIndex(a.getId())));
        overviewCompLabels.sort(Comparator.comparingInt(a -> parseIndex(a.getId())));
        if (level == null || !level.isClientSide()) {
            requestOverviewData();
        }
    }

    private int queryItemCount() {
        if (BACKEND == null || BACKEND.SERVER_BANK_MANAGER == null) return 0;
        ISyncServerBankManager mgr = BACKEND.SERVER_BANK_MANAGER.getSync();
        if (mgr != null) {
            var account = mgr.getBankAccount(accountNumber);
            if (account != null) {
                int maxSlots = calculateMaxSlots();
                return Math.min(account.getAccountData().bankData.size(), maxSlots);
            }
        }
        return slotCount;
    }

    private int calculateMaxSlots() {
        int w = Math.max(DISPLAY_UNIT, getGroupWidth() * getDisplayConfig().virtualWidth());
        int h = Math.max(DISPLAY_UNIT, getGroupHeight() * getDisplayConfig().virtualHeight());
        int totalCols = COLS_PER_DISPLAY * Math.max(1, w / DISPLAY_UNIT);
        int availableH = h - OV_MARGIN - OV_HEADER_HEIGHT - OV_MARGIN;
        int maxRows = Math.max(0, (availableH - OV_FRAME_PAD * 2) / OV_ROW_HEIGHT);
        return totalCols * maxRows;
    }

    private void requestOverviewData() {
        if (BACKEND == null || BACKEND.SERVER_BANK_MANAGER == null) return;
        if (overviewDataPending) return;
        overviewDataPending = true;

        int account = accountNumber;
        ifAccessible(() -> BACKEND.SERVER_BANK_MANAGER.getAsync().getBankAccountDataAsync(account))
                .whenComplete((data, ex) -> {
                    if (data != null && !accessLost) pendingOverviewData = data;
                    else overviewDataPending = false; // Issue #79: failed or empty reply, retry on the next poll
                });
    }

    private void applyOverviewData(BankAccountData data) {
        if (data == null) {
            if (slotCount != 0) {
                slotCount = 0;
                pendingRebuild = true;
                return;
            }
            String notFoundText = Component.translatable(PREFIX + "account_not_found", accountNumber).getString();
            if (overviewAccountLabel != null && !notFoundText.equals(overviewAccountLabel.getText())) {
                overviewAccountLabel.setText(notFoundText);
                syncToClientPublic();
            }
            return;
        }

        List<Map.Entry<ItemID, BankData>> sorted = new ArrayList<>(data.bankData.entrySet());
        sorted.sort((a, b) -> Long.compare(b.getValue().balance(), a.getValue().balance()));

        int maxSlots = calculateMaxSlots();
        int needed = Math.min(sorted.size(), maxSlots);
        if (needed != slotCount) {
            slotCount = needed;
            pendingRebuild = true;
            return;
        }

        boolean changed = false;

        if (overviewAccountLabel != null && !data.accountName.equals(overviewAccountLabel.getText())) {
            overviewAccountLabel.setText(data.accountName);
            changed = true;
        }

        for (int i = 0; i < needed; i++) {
            Map.Entry<ItemID, BankData> entry = sorted.get(i);
            ItemID itemId = entry.getKey();
            BankData bankData = entry.getValue();

            if (i < overviewIcons.size()) {
                ItemStack current = overviewIcons.get(i).getItemStack();
                ItemStack next = itemId.getStack();
                if (current == null || !ItemStack.isSameItemSameComponents(current, next)) {
                    overviewIcons.get(i).setItemStack(next);
                    changed = true;
                }
            }
            if (i < overviewLabels.size()) {
                // Task #38b: per-slot ratio (bound LC gold slot = 81; unbound = 100).
                String newText = formatCompact(bankData.balance(), bankData.rawUnitsPerItem());
                if (!newText.equals(overviewLabels.get(i).getText())) {
                    overviewLabels.get(i).setText(newText);
                    changed = true;
                }
            }
            if (i < overviewCompLabels.size()) {
                String compText = net.kroia.banksystem.util.ItemDisplayName.details(itemId.getStack());
                String newCompText = compText != null ? compText : "";
                if (!newCompText.equals(overviewCompLabels.get(i).getText())) {
                    overviewCompLabels.get(i).setText(newCompText);
                    changed = true;
                }
            }
        }
        if (changed) {
            syncToClientPublic();
        }
    }

    /** Writes an icon with all components ("stack") plus the plain item id ("item", legacy readers). */
    private static void writeIcon(CompoundTag entry, ItemStack stack, HolderLookup.Provider registries) {
        if (stack == null || stack.isEmpty())
            return;
        entry.putString("item", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        ItemStack.OPTIONAL_CODEC.encodeStart(registries.createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE), stack)
                .result().ifPresent(t -> entry.put("stack", t));
    }

    /** Decodes the icon of every entry; EMPTY when the entry has none. */
    private static List<ItemStack> readIcons(ListTag entries, HolderLookup.Provider registries) {
        if (entries == null)
            return null;
        List<ItemStack> out = new ArrayList<>(entries.size());
        for (int i = 0; i < entries.size(); i++) {
            CompoundTag entry = NbtCompat.getCompound(entries, i);
            ItemStack stack = ItemStack.EMPTY;
            if (entry.contains("stack")) {
                stack = ItemStack.OPTIONAL_CODEC.parse(registries.createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE), entry.get("stack"))
                        .result().orElse(ItemStack.EMPTY);
            } else if (entry.contains("item")) { // data saved before full stacks were written
                net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.tryParse(NbtCompat.getString(entry, "item")); // mc<=1.21.10
                //net.minecraft.resources.Identifier id = net.minecraft.resources.Identifier.tryParse(NbtCompat.getString(entry, "item")); // mc>=1.21.11
                if (id != null)
                    stack = new ItemStack(BuiltInRegistries.ITEM.getOptional(id).orElse(net.minecraft.world.item.Items.AIR));
            }
            out.add(stack);
        }
        return out;
    }

    private static ItemStack iconAt(List<ItemStack> stacks, int i) {
        ItemStack stack = stacks != null && i < stacks.size() ? stacks.get(i) : ItemStack.EMPTY;
        return stack.isEmpty() ? null : stack;
    }

    private void saveOverviewData(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putInt("slotCount", slotCount);
        if (overviewAccountLabel != null) {
            tag.putString("ovAccountText", overviewAccountLabel.getText());
        }
        ListTag slots = new ListTag();
        int count = Math.min(overviewIcons.size(), overviewLabels.size());
        for (int i = 0; i < count; i++) {
            CompoundTag entry = new CompoundTag();
            writeIcon(entry, overviewIcons.get(i).getItemStack(), registries);
            entry.putString("text", overviewLabels.get(i).getText());
            if (i < overviewCompLabels.size()) {
                entry.putString("compText", overviewCompLabels.get(i).getText());
            }
            slots.add(entry);
        }
        tag.put("ovSlots", slots);
    }

    private void loadOverviewData(CompoundTag tag, HolderLookup.Provider registries) {
        if (tag.contains("slotCount")) {
            slotCount = NbtCompat.getInt(tag, "slotCount");
        }
        pendingOverviewAccountText = tag.contains("ovAccountText") ? NbtCompat.getString(tag, "ovAccountText") : null;
        pendingOverviewSlotData = tag.contains("ovSlots") ? NbtCompat.getList(tag, "ovSlots", 10) : null;
        pendingOverviewStacks = readIcons(pendingOverviewSlotData, registries);
    }

    static String formatCompact(long rawAmount) {
        return formatCompact(rawAmount, BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR);
    }

    static String formatCompact(long rawAmount, long rawUnitsPerItem) {
        long ratio = rawUnitsPerItem > 0 ? rawUnitsPerItem : BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR;
        double value = rawAmount / (double) ratio;
        if (value <= 0) return "0";

        String[] suffixes = {"", "k", "M", "G", "T", "P"};
        int idx = 0;
        double d = value;
        while (d >= 1000 && idx < suffixes.length - 1) {
            d /= 1000;
            idx++;
        }

        String result;
        if (idx == 0) {
            if (d == Math.floor(d)) {
                result = String.valueOf((long) d);
            } else {
                result = String.format(Locale.ROOT, "%.2f", d);
                result = result.replaceAll("0+$", "").replaceAll("\\.$", "");
            }
        } else {
            if (d >= 100) result = String.format(Locale.ROOT, "%.0f", d);
            else if (d >= 10) result = String.format(Locale.ROOT, "%.1f", d);
            else result = String.format(Locale.ROOT, "%.2f", d);
            if (result.contains(".")) {
                result = result.replaceAll("0+$", "").replaceAll("\\.$", "");
            }
            result += suffixes[idx];
        }
        return result;
    }

    private static void buildBalanceOverview(Gui gui, int w, int h, int itemCount) {
        int iconSize = 16;
        int iconLabelGap = 3;
        int y = OV_MARGIN;

        Label title = new Label(BALANCE_OVERVIEW_TEXT.getString());
        title.setBounds(0, y, w, 14);
        title.setAlignment(GuiElement.Alignment.CENTER);
        title.setTextColor(ColorUtilities.getRGB(200, 220, 255));
        gui.addElement(title);
        y += 18;

        Label accountLabel = new Label(LOADING_TEXT.getString());
        accountLabel.setId("account_label");
        accountLabel.setBounds(0, y, w, 12);
        accountLabel.setAlignment(GuiElement.Alignment.CENTER);
        accountLabel.setTextColor(ColorUtilities.getRGB(170, 170, 190));
        gui.addElement(accountLabel);
        y += 18;

        if (itemCount <= 0) return;

        int displaysWide = Math.max(1, w / DISPLAY_UNIT);
        int totalCols = COLS_PER_DISPLAY * displaysWide;
        int rows = (int) Math.ceil((double) itemCount / totalCols);
        int frameH = rows * OV_ROW_HEIGHT + OV_FRAME_PAD * 2;

        int gridWidth = displaysWide * DISPLAY_UNIT;
        int offsetX = (w - gridWidth) / 2;
        int frameSideMargin = 10;

        Frame frame = new Frame();
        frame.setBounds(offsetX + frameSideMargin, y, gridWidth - 2*frameSideMargin, frameH);
        frame.setEnableBackground(true);
        frame.setBackgroundColor(OV_FRAME_BG);
        frame.setEnableOutline(true);
        frame.setOutlineColor(OV_FRAME_OUTLINE);
        gui.addElement(frame);

        int cellContentW = iconSize + iconLabelGap + 50;
        int slotW = DISPLAY_UNIT / COLS_PER_DISPLAY;
        int slotOffset = (slotW - cellContentW) / 2;

        for (int i = 0; i < itemCount; i++) {
            int col = i % totalCols;
            int row = i / totalCols;

            int displayIdx = col / COLS_PER_DISPLAY;
            int colInDisplay = col % COLS_PER_DISPLAY;

            int cellX = offsetX + displayIdx * DISPLAY_UNIT + colInDisplay * slotW + slotOffset;
            int cellY = y + OV_FRAME_PAD + row * OV_ROW_HEIGHT;

            ItemView icon = new ItemView(cellX, cellY + 2, iconSize, iconSize);
            icon.setId("icon_" + i);
            icon.setShowTooltip(true);
            icon.setHoverTooltipMousePositionAlignment(GuiElement.Alignment.TOP_RIGHT);
            gui.addElement(icon);

            int labelW = slotW - iconSize - iconLabelGap - slotOffset;
            int labelX = cellX + iconSize + iconLabelGap;

            Label label = new Label("");
            label.setId("bal_" + i);
            label.setBounds(labelX, cellY, labelW, 11);
            label.setAlignment(GuiElement.Alignment.LEFT);
            label.setTextColor(OV_LABEL_COLOR);
            gui.addElement(label);

            Label compLabel = new Label("");
            compLabel.setId("comp_" + i);
            compLabel.setBounds(labelX, cellY + 11, labelW, 9);
            compLabel.setAlignment(GuiElement.Alignment.LEFT);
            compLabel.setTextColor(OV_COMP_COLOR);
            compLabel.setTextFontScale(OV_COMP_FONT_SCALE);
            gui.addElement(compLabel);
        }
    }

    // =========================================================================
    // Balance History
    // =========================================================================

    private void wireHistoryCallbacks(Gui gui) {
        for (var el : gui.getElements()) {
            if (el instanceof BalanceHistoryChart c) historyChart = c;
            if (el instanceof Label l && l.getId() != null && l.getId().equals("status"))
                historyStatusLabel = l;
            if (el instanceof Frame f && f.getId() != null && f.getId().startsWith("lf_"))
                legendFrames.add(f);
            if (el instanceof ItemView iv && iv.getId() != null && iv.getId().startsWith("li_"))
                legendIcons.add(iv);
        }
        legendFrames.sort(Comparator.comparingInt(a -> parseIndex(a.getId())));
        legendIcons.sort(Comparator.comparingInt(a -> parseIndex(a.getId())));
        if (level == null || !level.isClientSide()) {
            requestHistoryData();
        }
    }

    private void requestHistoryData() {
        if (BACKEND == null || BACKEND.SERVER_BANK_MANAGER == null) return;
        if (historyDataPending) return;
        historyDataPending = true;

        java.util.function.Supplier<CompletableFuture<List<BalanceHistoryRecord>>> read;
        if (BACKEND.BALANCE_HISTORY_MANAGER != null) {
            int account = accountNumber;
            read = () -> BACKEND.BALANCE_HISTORY_MANAGER.getHistory(
                    Optional.empty(),
                    Optional.of(new EqualityFilter(account)),
                    Optional.empty(),
                    0
            );
        } else if (BACKEND.isSlaveServer) {
            // Display blocks fetch the full history (0 = unlimited); Task #40's bucketed
            // downsampling is opt-in via a positive maxPoints — kept off here so the
            // display block continues to render every recorded sample.
            BalanceHistoryRequest.Query query = new BalanceHistoryRequest.Query(
                    accountNumber,
                    BalanceHistoryRequest.Query.ALL_HISTORY_SENTINEL,
                    Long.MAX_VALUE,
                    0
            );
            read = () -> BankSystemNetworking.BALANCE_HISTORY_REQUEST.sendRequestToMaster(query);
        } else {
            return;
        }
        ifAccessible(read).whenComplete((records, ex) -> {
            if (accessLost) historyDataPending = false;
            else if (ex == null) pendingHistoryRecords = (records != null) ? records : List.of();
            else historyDataPending = false; // Issue #85: failed or timed-out reply, retry on the next poll
        });
    }

    private void applyHistoryData(List<BalanceHistoryRecord> records) {
        if (historyChart == null) return;

        if (records.isEmpty()) {
            historyChart.clearSeries();
            clearLegend(0);
            if (historyStatusLabel != null) historyStatusLabel.setText(STATUS_NO_DATA_TEXT.getString());
            syncToClientPublic();
            return;
        }

        Map<Short, List<BalanceHistoryRecord>> grouped = new LinkedHashMap<>();
        for (BalanceHistoryRecord r : records) {
            if (r.itemId() == BalanceHistoryRecord.WEALTH_ITEM_ID) continue;
            grouped.computeIfAbsent(r.itemId(), k -> new ArrayList<>()).add(r);
        }

        List<Map.Entry<Short, List<BalanceHistoryRecord>>> sortedItems = new ArrayList<>(grouped.entrySet());
        sortedItems.sort((a, b) -> {
            long balA = a.getValue().isEmpty() ? 0 : a.getValue().get(a.getValue().size() - 1).balance();
            long balB = b.getValue().isEmpty() ? 0 : b.getValue().get(b.getValue().size() - 1).balance();
            return Long.compare(balB, balA);
        });

        boolean firstLoad = historyChart.getSeries().isEmpty();
        historyChart.clearSeries();
        historyChart.clearHoverBindings();

        legendOutlineColors = new int[sortedItems.size()];
        legendBgColors = new int[sortedItems.size()];
        legendVisible = new boolean[sortedItems.size()];

        int ci = 0;
        for (var entry : sortedItems) {
            short itemId = entry.getKey();
            List<BalanceHistoryRecord> itemRecords = entry.getValue();
            int color = ItemColorUtil.getColor(itemId, ci);
            String name = getItemDisplayName(itemId);

            // Task #38b: per-slot ratio. Server-side resolves bound-slot ratios
            // (e.g. LC gold = 81); client-side falls back to ITEM_FRACTION_SCALE_FACTOR (100).
            long ratio = net.kroia.banksystem.banking.binding.BankAccountBindings
                    .getRawUnitsPerItem(accountNumber, new ItemID(itemId));
            double scale = ratio > 0 ? (double) ratio : BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR;
            BalanceHistoryChart.LineSeries s = new BalanceHistoryChart.LineSeries(name, color);
            for (BalanceHistoryRecord r : itemRecords) {
                s.points.add(new BalanceHistoryChart.DataPoint(r.time(),
                        (r.balance() + r.lockedBalance()) / scale));
            }
            historyChart.addSeries(s);

            int bgColor = ColorUtilities.getRGB(
                    (color >> 16) & 0xFF, (color >> 8) & 0xFF, color & 0xFF, 40);
            legendOutlineColors[ci] = color;
            legendBgColors[ci] = bgColor;
            legendVisible[ci] = true;

            if (ci < legendFrames.size()) {
                Frame f = legendFrames.get(ci);
                f.setOutlineColor(color);
                f.setBackgroundColor(bgColor);
                f.setEnableOutline(true);
                f.setEnableBackground(true);
                historyChart.bindHoverElement(f, s);
            }
            if (ci < legendIcons.size()) {
                ItemID id = new ItemID(itemId);
                legendIcons.get(ci).setItemStack(id.getStack());
                historyChart.bindHoverElement(legendIcons.get(ci), s);
            }
            ci++;
        }

        clearLegend(ci);

        if (firstLoad) {
            historyChart.autoCenterView();
        }
        historyChart.scrollToPresent();

        if (historyStatusLabel != null) {
            historyStatusLabel.setText(Component.translatable(PREFIX + "status_items", sortedItems.size()).getString());
        }

        syncToClientPublic();
    }

    private void clearLegend(int fromIndex) {
        for (int i = fromIndex; i < legendFrames.size(); i++) {
            legendFrames.get(i).setEnableOutline(false);
            legendFrames.get(i).setEnableBackground(false);
        }
        for (int i = fromIndex; i < legendIcons.size(); i++) {
            legendIcons.get(i).setItemStack(null);
        }
    }

    private void saveHistoryData(CompoundTag tag, HolderLookup.Provider registries) {
        if (historyChart != null && !historyChart.getSeries().isEmpty()) {
            tag.put("chartState", historyChart.serializeState());
        }
        if (historyStatusLabel != null) {
            tag.putString("statusText", historyStatusLabel.getText());
        }
        ListTag legend = new ListTag();
        int count = Math.min(legendFrames.size(), legendIcons.size());
        for (int i = 0; i < count; i++) {
            CompoundTag entry = new CompoundTag();
            entry.putInt("color", legendFrames.get(i).getOutlineColor());
            entry.putInt("bgColor", legendFrames.get(i).getBackgroundColor());
            entry.putBoolean("visible", legendFrames.get(i).isOutlineEnabled());
            writeIcon(entry, legendIcons.get(i).getItemStack(), registries);
            legend.add(entry);
        }
        tag.put("legend", legend);
    }

    private void loadHistoryData(CompoundTag tag, HolderLookup.Provider registries) {
        pendingChartState = tag.contains("chartState") ? NbtCompat.getCompound(tag, "chartState") : null;
        pendingStatusText = tag.contains("statusText") ? NbtCompat.getString(tag, "statusText") : null;
        pendingLegendData = tag.contains("legend") ? NbtCompat.getList(tag, "legend", 10) : null;
        pendingLegendStacks = readIcons(pendingLegendData, registries);
        if (pendingLegendData != null) {
            int n = pendingLegendData.size();
            legendOutlineColors = new int[n];
            legendBgColors = new int[n];
            legendVisible = new boolean[n];
            for (int i = 0; i < n; i++) {
                CompoundTag entry = NbtCompat.getCompound(pendingLegendData, i);
                legendOutlineColors[i] = NbtCompat.getInt(entry, "color");
                legendBgColors[i] = NbtCompat.getInt(entry, "bgColor");
                legendVisible[i] = NbtCompat.getBoolean(entry, "visible");
            }
        }
    }

    private static void buildBalanceHistory(Gui gui, int w, int h,
                                               int[] outColors, int[] bgColors, boolean[] vis) {
        int y = HIST_MARGIN;
        int legendX = w - HIST_MARGIN - LEGEND_WIDTH;
        int chartWidth = legendX - HIST_MARGIN * 2;

        Label title = new Label(BALANCE_HISTORY_TEXT.getString());
        title.setBounds(0, y, w, 14);
        title.setAlignment(GuiElement.Alignment.CENTER);
        title.setTextColor(ColorUtilities.getRGB(200, 220, 255));
        gui.addElement(title);
        y += 18;

        Label status = new Label(STATUS_LOADING_TEXT.getString());
        status.setId("status");
        status.setBounds(HIST_MARGIN, y, chartWidth, 10);
        status.setAlignment(GuiElement.Alignment.LEFT);
        status.setTextColor(ColorUtilities.getRGB(170, 170, 190));
        gui.addElement(status);
        y += 14;

        int chartHeight = h - y - HIST_MARGIN;
        BalanceHistoryChart chart = new BalanceHistoryChart();
        chart.setId("chart");
        chart.setBounds(HIST_MARGIN, y, chartWidth, chartHeight);
        gui.addElement(chart);

        int legendY = y;
        int legendEntryPad = 2;
        for (int i = 0; i < MAX_LEGEND_ITEMS; i++) {
            int entryY = legendY + i * LEGEND_ENTRY_SIZE;
            if (entryY + LEGEND_ENTRY_SIZE > h - HIST_MARGIN) break;

            Frame frame = new Frame(legendX, entryY, LEGEND_WIDTH, LEGEND_ENTRY_SIZE - legendEntryPad);
            frame.setId("lf_" + i);
            if (i < vis.length && vis[i]) {
                frame.setOutlineColor(outColors[i]);
                frame.setBackgroundColor(bgColors[i]);
                frame.setEnableOutline(true);
                frame.setEnableBackground(true);
            } else {
                frame.setEnableOutline(false);
                frame.setEnableBackground(false);
            }
            gui.addElement(frame);

            int iconPad = (LEGEND_WIDTH - 16) / 2;
            int iconYPad = (LEGEND_ENTRY_SIZE - legendEntryPad - 16) / 2;
            ItemView icon = new ItemView(legendX + iconPad, entryY + iconYPad, 16, 16);
            icon.setId("li_" + i);
            icon.setShowTooltip(true);
            icon.setHoverTooltipMousePositionAlignment(GuiElement.Alignment.TOP_RIGHT);
            gui.addElement(icon);
        }
    }
}
