package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bankmanager.IServerBankManager;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.integration.computercraft.BankDisplayLogic;
import net.kroia.banksystem.integration.computercraft.ComputerCraftSupport;
import net.kroia.banksystem.integration.computercraft.drawing.DisplayDrawing;
import net.kroia.banksystem.integration.computercraft.drawing.DrawCall;
import net.kroia.banksystem.integration.computercraft.drawing.DrawFrame;
import net.kroia.banksystem.integration.computercraft.drawing.DrawingHost;
import net.kroia.banksystem.integration.computercraft.drawing.DrawingLogic;
import net.kroia.banksystem.minecraft.block.BankSystemBlocks;
import net.kroia.banksystem.minecraft.entity.custom.BankSystemDisplayBlockEntity;
import net.kroia.banksystem.minecraft.entity.custom.BankSystemDisplayBlockEntity.DisplayType;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * BS-319: the shared display drawing core and the Bank Display Lua API, tested through the plain classes (no CC: Tweaked
 * needed): frame encode/decode and NBT, collect-then-render, the two caps, argument validation, and the configuration
 * methods against the Configure Display packet's result. Run with {@code --only banksystem/item_bank/BankDisplayLuaTests}.
 */
public class BankDisplayLuaTests extends TestSuite {

    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-00000000d319");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-00000000e319");

    private IServerBankManager manager;
    private int mine;      // OWNER is a user
    private int foreign;   // only OTHER is a user
    private boolean settingBefore;

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.ITEM_BANK;
    }

    @Override
    public void registerTests() {
        addTest("frame_round_trip", this::frameRoundTrip);
        addTest("frame_nbt_round_trip", this::frameNbt);
        addTest("render_moves_collected_calls_and_clears", this::renderMoves);
        addTest("draw_calls_send_nothing", this::drawSendsNothing);
        addTest("draw_call_cap", this::drawCap);
        addTest("line_series_one_call_round_trip", this::seriesRoundTrip);
        addTest("line_series_gaps_nan_and_formats", this::seriesGaps);
        addTest("line_series_point_cap_and_validation", this::seriesCapAndValidation);
        addTest("render_rate_cap", this::renderRate);
        addTest("argument_validation", this::validation);
        addTest("bank_data_needs_owner_drawing_does_not", this::refusals);
        addTest("canvas_size", this::canvasSize);
        addTest("configure_applies_like_the_packet", this::configure);
        addTest("configure_refuses_foreign_account_and_bad_type", this::configureRefused);
        addTest("frame_in_client_sync_tag_owner_not_refresh_without_frame", this::syncTag);
        addTest("placeholder_switch_saved_and_synced", this::placeholder);
        addTest("display_blanks_while_configuring_player_has_no_access", this::accessLost); // BS-379
        addTest("history_display_checks_access_between_reads", this::historyAccessLost);
        addTest("display_blanks_for_deleted_account", this::deletedAccount);
        addTest("late_answer_for_old_configuration_is_dropped", this::lateAnswer);
    }

    @Override
    public void setup() {
        manager = BankSystemMod.getAPI().getServerBankManager().getSync();
        settingBefore = settings().INTEGRATIONS.COMPUTERCRAFT_ENABLED.get();
        settings().INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(true);
        manager.addUser(new User(OWNER, "BankDisplayOwner"));
        manager.addUser(new User(OTHER, "BankDisplayOther"));
        mine = manager.createBankAccount("bd_mine").getAccountNumber();
        manager.getBankAccount(mine).addUser(manager.getUserByUUID(OWNER), BankPermission.DEPOSIT.getValue());
        foreign = manager.createBankAccount("bd_foreign").getAccountNumber();
        manager.getBankAccount(foreign).addUser(manager.getUserByUUID(OTHER), BankPermission.DEPOSIT.getValue());
    }

    @Override
    public void teardown() {
        settings().INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(settingBefore);
        if (manager == null)
            return;
        manager.deleteBankAccount(mine);
        manager.deleteBankAccount(foreign);
        manager.removeUser(OWNER);
        manager.removeUser(OTHER);
    }

    private static net.kroia.banksystem.BankSystemModSettings settings() {
        return BankSystemModBackend.getInstances_forTesting().SERVER_SETTINGS;
    }

    // ---------------------------------------------------------------- helpers

    /** A drawing host without a block: counts the frames it is asked to send. */
    private static final class TestHost implements DrawingHost {
        final DisplayDrawing drawing;
        final List<DrawFrame> sent = new ArrayList<>();

        TestHost(DisplayDrawing.Limits limits, java.util.function.LongSupplier clock) {
            this.drawing = new DisplayDrawing(limits, clock);
        }

        @Override public BlockEntity blockEntity() { throw new UnsupportedOperationException(); }
        @Override public BlockPos displayPos() { return BlockPos.ZERO; }
        @Override public DisplayDrawing drawing() { return drawing; }
        @Override public int[] canvasSize() { return new int[]{256, 256}; }
        @Override public void sendFrame(DrawFrame frame) { sent.add(frame); }
        @Override public void applyFrame(DrawFrame frame) {}
        boolean placeholder = true;
        @Override public boolean isPlaceholderEnabled() { return placeholder; }
        @Override public void setPlaceholderEnabled(boolean enabled) { placeholder = enabled; }
    }

    private static DisplayDrawing.Limits limits(int maxCalls, int maxRenders) {
        return new DisplayDrawing.Limits() {
            @Override public int maxDrawCallsPerFrame() { return maxCalls; }
            @Override public int maxRendersPerSecond() { return maxRenders; }
        };
    }

    private static boolean isError(Object[] result, String text) {
        return result.length == 2 && result[0] == null && text.equals(result[1]);
    }

    private static Object[] call(CompletableFuture<Object[]> future) {
        try {
            return future.get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("Lua call did not complete: " + e, e);
        }
    }

    private BankSystemDisplayBlockEntity display(@Nullable UUID owner) {
        BankSystemDisplayBlockEntity be = new BankSystemDisplayBlockEntity(BlockPos.ZERO, BankSystemBlocks.BANKSYSTEM_DISPLAY_BLOCK.get().defaultBlockState());
        be.setOwner(owner);
        return be;
    }

    // ---------------------------------------------------------------- tests

    private TestResult frameRoundTrip() {
        DisplayDrawing d = new DisplayDrawing(DrawingTestData.UNLIMITED);
        d.drawLine(1.5, 2.25, 100, 200.75, 0xFF0000, null);
        d.drawRect(10, 20, 30, 40, 0x80112233L, true, null);
        d.drawRect(10, 20, -30, 40, 0x00FF00, false, "chart");
        d.drawPoint(5, 6, 0x0000FF, "canvas");
        d.drawText(7, 8, "hello", 0xFFFFFF, null);
        d.drawLine(1_700_000_000_123.0, 12.345678, 1_700_000_060_000.0, -3.5, 0xABCDEF, "chart");
        d.drawText(1_700_000_000_000.0, 99.5, "chart text", 0xABCDEF, "chart");
        DrawFrame frame = d.render();
        DrawFrame back = DrawFrame.fromBytes(frame.toBytes());
        if (!frame.equals(back)) return fail("decoded frame differs: " + frame.calls() + " vs " + back.calls());
        if (back.calls().size() != 7) return fail("expected 7 calls, got " + back.calls().size());
        DrawCall alpha = back.calls().get(1);
        if (alpha.color() != 0x80112233) return fail("alpha color lost: " + Integer.toHexString(alpha.color()));
        if (back.calls().get(0).color() != 0xFFFF0000) return fail("0xRRGGBB must become opaque: " + Integer.toHexString(back.calls().get(0).color()));
        if (!DrawFrame.fromBytes(DrawFrame.EMPTY.toBytes()).isEmpty()) return fail("empty frame round trip");
        return assertThrows("garbage bytes are refused", IllegalArgumentException.class, () -> DrawFrame.fromBytes(new byte[]{(byte) 0x7F, 1, 2}));
    }

    private TestResult frameNbt() {
        DrawFrame frame = DrawingTestData.frame(40, 7);
        CompoundTag tag = new CompoundTag();
        frame.save(tag);
        if (!frame.equals(DrawFrame.load(tag))) return fail("NBT round trip differs");
        CompoundTag none = new CompoundTag();
        DrawFrame.EMPTY.save(none);
        if (!none.isEmpty()) return fail("the empty frame must write nothing");
        if (!DrawFrame.load(none).isEmpty()) return fail("a tag without a frame must load empty");
        CompoundTag corrupt = new CompoundTag();
        corrupt.putByteArray("drawFrame", new byte[]{(byte) 0xFF, (byte) 0xFF, 0x7F});
        return assertTrue("a corrupt frame loads empty", DrawFrame.load(corrupt).isEmpty());
    }

    private TestResult renderMoves() {
        TestHost host = new TestHost(DrawingTestData.UNLIMITED, System::currentTimeMillis);
        DrawingLogic lua = new DrawingLogic(host);
        lua.drawLine(0, 0, 10, 10, 0xFF0000, null);
        lua.drawRect(1, 1, 5, 5, 0x00FF00, true, null);
        lua.drawText(2, 2, "x", 0xFFFFFF, null);
        if (host.drawing.pendingCount() != 3) return fail("3 calls must be collected, got " + host.drawing.pendingCount());
        if (!host.drawing.shown().isEmpty()) return fail("nothing may be shown before render()");
        Object[] r = lua.render();
        if (r.length != 1 || !Boolean.TRUE.equals(r[0])) return fail("render() answered " + java.util.Arrays.toString(r));
        if (host.drawing.pendingCount() != 0) return fail("render() must clear the collected list");
        if (host.drawing.shown().calls().size() != 3) return fail("shown frame holds " + host.drawing.shown().calls().size() + " calls");
        if (host.sent.size() != 1 || !host.sent.get(0).equals(host.drawing.shown())) return fail("the shown frame must be sent exactly once");
        lua.render(); // nothing collected: an empty frame clears the drawing
        if (!host.drawing.shown().isEmpty() || host.sent.size() != 2 || !host.sent.get(1).isEmpty())
            return fail("an empty render() must show and send an empty frame");
        return pass("collect 3 -> render shows 3 and sends once, list cleared; empty render clears");
    }

    private TestResult drawSendsNothing() {
        TestHost host = new TestHost(DrawingTestData.UNLIMITED, System::currentTimeMillis);
        DrawingLogic lua = new DrawingLogic(host);
        for (int i = 0; i < 100; i++) lua.drawPoint(i, i, 0xFFFFFF, null);
        return assertEquals("frames sent by 100 draw calls", 0, host.sent.size());
    }

    private TestResult drawCap() {
        TestHost host = new TestHost(limits(3, 100), System::currentTimeMillis);
        DrawingLogic lua = new DrawingLogic(host);
        for (int i = 0; i < 3; i++)
            if (!Boolean.TRUE.equals(lua.drawPoint(i, 0, 0xFFFFFF, null)[0])) return fail("call " + i + " within the cap was refused");
        if (!isError(lua.drawLine(0, 0, 1, 1, 0xFFFFFF, null), "too many draw calls (max 3)")) return fail("4th call must be refused with the cap text");
        if (host.drawing.pendingCount() != 3) return fail("the refused call must not be collected");
        lua.render();
        return assertTrue("after render() the cap is free again", Boolean.TRUE.equals(lua.drawPoint(0, 0, 0xFFFFFF, null)[0]));
    }

    /** A Lua list as CC hands it over: 1-based Double keys to {x, y} tables. */
    private static java.util.Map<Object, Object> series(Object... points) {
        java.util.Map<Object, Object> m = new java.util.HashMap<>();
        for (int i = 0; i < points.length; i++) m.put((double) (i + 1), points[i]);
        return m;
    }

    private static java.util.Map<Object, Object> pt(double x, double y) {
        return series(x, y);
    }

    private TestResult seriesRoundTrip() {
        DisplayDrawing d = new DisplayDrawing(DrawingTestData.UNLIMITED);
        d.drawLineSeries(series(pt(1, 2), pt(3.5, 4), pt(5, 6)), 0xFF8800, null);
        d.drawLineSeries(series(pt(1_700_000_000_000.0, 10.5), pt(1_700_000_060_000.0, 11.25)), 0x80112233L, "chart");
        if (d.pendingCount() != 2) return fail("two series must be two draw calls, got " + d.pendingCount());
        DrawFrame frame = d.render();
        DrawFrame back = DrawFrame.fromBytes(frame.toBytes());
        if (!frame.equals(back)) return fail("decoded series differs");
        DrawCall s = back.calls().get(0);
        if (s.kind() != DrawCall.Kind.SERIES || s.points().length != 6 || s.points()[2] != 3.5) return fail("series points lost: " + java.util.Arrays.toString(s.points()));
        if (s.color() != 0xFFFF8800) return fail("0xRRGGBB must become opaque");
        CompoundTag tag = new CompoundTag();
        frame.save(tag);
        return assertTrue("series survives the NBT round trip", frame.equals(DrawFrame.load(tag)));
    }

    private TestResult seriesGaps() {
        DisplayDrawing d = new DisplayDrawing(DrawingTestData.UNLIMITED);
        java.util.Map<Object, Object> xy = new java.util.HashMap<>(); // {x = , y = } keys
        xy.put("x", 7.0); xy.put("y", 8.0);
        // index 2 missing (nil), index 3 NaN, index 4 lacks y, index 5 uses x/y keys, index 1 normal
        d.drawLineSeries(series(pt(1, 1), null, pt(Double.NaN, 3), series(4.0), xy), 0xFFFFFF, "chart");
        double[] p = d.render().calls().get(0).points();
        if (p.length != 10) return fail("expected 5 slots, got " + p.length / 2);
        if (p[0] != 1 || p[1] != 1) return fail("first point wrong");
        for (int i = 1; i <= 3; i++)
            if (!Double.isNaN(p[2 * i]) || !Double.isNaN(p[2 * i + 1])) return fail("slot " + (i + 1) + " must be a gap");
        if (p[8] != 7 || p[9] != 8) return fail("x/y keyed point lost");
        // the Lua wrapper path answers true, and a long-keyed table (other CC versions) is read too
        DrawingLogic lua = new DrawingLogic(new TestHost(DrawingTestData.UNLIMITED, System::currentTimeMillis));
        java.util.Map<Object, Object> longs = new java.util.HashMap<>();
        longs.put(1L, java.util.Map.of(1L, 2.0, 2L, 3.0));
        return assertTrue("Long keys", Boolean.TRUE.equals(lua.drawLineSeries(longs, 0xFFFFFF, null)[0]));
    }

    private TestResult seriesCapAndValidation() {
        DisplayDrawing.Limits cap = new DisplayDrawing.Limits() {
            @Override public int maxDrawCallsPerFrame() { return 2; }
            @Override public int maxRendersPerSecond() { return 100; }
            @Override public int maxSeriesPoints() { return 3; }
        };
        DrawingLogic lua = new DrawingLogic(new TestHost(cap, System::currentTimeMillis));
        if (!Boolean.TRUE.equals(lua.drawLineSeries(series(pt(1, 1), pt(2, 2), pt(3, 3)), 0xFFFFFF, null)[0])) return fail("3 points within the cap refused");
        if (!isError(lua.drawLineSeries(series(pt(1, 1), pt(2, 2), pt(3, 3), pt(4, 4)), 0xFFFFFF, null), "too many points (max 3)")) return fail("4 points must be refused");
        if (!isError(lua.drawLineSeries(series(pt(1, 1), null, null, null, null, pt(5, 5)), 0xFFFFFF, null), "too many points (max 3)")) return fail("a sparse list counts its highest index");
        java.util.Map<Object, Object> sparse = new java.util.HashMap<>();
        sparse.put(1.0e9, pt(1, 1));
        if (!isError(lua.drawLineSeries(sparse, 0xFFFFFF, null), "too many points (max 3)")) return fail("a huge index must be refused without allocating");
        if (!isError(lua.drawLineSeries(series(pt(1, 1)), 0xFFFFFF, "nope"), "space must be \"canvas\" or \"chart\"")) return fail("bad space");
        if (lua.drawLineSeries(series(pt(1, 1)), -1, null)[0] != null) return fail("bad color accepted");
        if (lua.drawLineSeries(series("text"), 0xFFFFFF, null)[0] != null) return fail("a non-table point accepted");
        if (!Boolean.TRUE.equals(lua.drawLineSeries(series(), 0xFFFFFF, null)[0])) return fail("an empty list is a (blank) call");
        return assertTrue("the series draw-call counts against the call cap", isError(lua.drawLineSeries(series(pt(1, 1)), 0xFFFFFF, null), "too many draw calls (max 2)"));
    }

    private TestResult renderRate() {
        AtomicLong now = new AtomicLong(1000);
        TestHost host = new TestHost(limits(100, 2), now::get);
        DrawingLogic lua = new DrawingLogic(host);
        lua.drawPoint(0, 0, 0xFFFFFF, null);
        if (!Boolean.TRUE.equals(lua.render()[0])) return fail("1st render refused");
        now.addAndGet(100);
        lua.drawPoint(1, 1, 0xFFFFFF, null);
        if (!Boolean.TRUE.equals(lua.render()[0])) return fail("2nd render refused");
        now.addAndGet(100);
        lua.drawPoint(2, 2, 0xFFFFFF, null);
        if (!isError(lua.render(), "render() called too often (max 2 per second)")) return fail("3rd render within a second must be refused");
        if (host.drawing.pendingCount() != 1 || host.sent.size() != 2) return fail("a refused render() must keep the collected calls and send nothing");
        now.addAndGet(900); // 1.1 s after the first
        return assertTrue("render() works again after the window", Boolean.TRUE.equals(lua.render()[0]));
    }

    private TestResult validation() {
        TestHost host = new TestHost(DrawingTestData.UNLIMITED, System::currentTimeMillis);
        DrawingLogic lua = new DrawingLogic(host);
        String finite = " must be a finite number";
        String color = "color must be a whole number from 0 to 0xFFFFFFFF (0xRRGGBB or 0xAARRGGBB)";
        Object[][] cases = {
                {lua.drawLine(Double.NaN, 0, 1, 1, 0, null), "x1" + finite},
                {lua.drawLine(0, Double.POSITIVE_INFINITY, 1, 1, 0, null), "y1" + finite},
                {lua.drawLine(0, 0, Double.NEGATIVE_INFINITY, 1, 0, null), "x2" + finite},
                {lua.drawLine(0, 0, 1, Double.NaN, 0, null), "y2" + finite},
                {lua.drawRect(0, 0, Double.NaN, 1, 0, true, null), "w" + finite},
                {lua.drawRect(0, 0, 1, Double.POSITIVE_INFINITY, 0, true, null), "h" + finite},
                {lua.drawPoint(Double.NaN, 0, 0, null), "x" + finite},
                {lua.drawText(0, Double.NaN, "t", 0, null), "y" + finite},
                {lua.drawPoint(0, 0, -1, null), color},
                {lua.drawPoint(0, 0, 1.5, null), color},
                {lua.drawPoint(0, 0, 4294967296.0, null), color},
                {lua.drawPoint(0, 0, Double.NaN, null), color},
                {lua.drawPoint(0, 0, 0, "world"), "space must be \"canvas\" or \"chart\""},
                {lua.drawText(0, 0, "x".repeat(DrawCall.MAX_TEXT_LENGTH + 1), 0, null), "text too long (max " + DrawCall.MAX_TEXT_LENGTH + " characters)"},
        };
        for (int i = 0; i < cases.length; i++)
            if (!isError((Object[]) cases[i][0], (String) cases[i][1])) return fail("case #" + i + " answered " + java.util.Arrays.toString((Object[]) cases[i][0]) + ", expected \"" + cases[i][1] + "\"");
        if (host.drawing.pendingCount() != 0) return fail("a refused call must collect nothing");
        if (!Boolean.TRUE.equals(lua.drawText(0, 0, "x".repeat(DrawCall.MAX_TEXT_LENGTH), 0xFFFFFFFFL, "chart")[0])) return fail("max length text with 0xFFFFFFFF in chart space must pass");
        return pass(cases.length + " invalid calls refused with their error texts");
    }

    private TestResult refusals() {
        BankSystemDisplayBlockEntity noOwner = display(null);
        DrawingLogic lua = noOwner.getLogic().drawing();
        if (!Boolean.TRUE.equals(lua.drawPoint(0, 0, 0, null)[0])) return fail("drawPoint without owner must work");
        if (!"0,0,0".equals(lua.getId()[0])) return fail("getId must be the controller position, got " + java.util.Arrays.toString(lua.getId()));
        BankDisplayLogic cfg = noOwner.getLogic();
        if (!isError(call(cfg.getType()), "no owner") || !isError(call(cfg.getAccount()), "no owner")
                || !isError(call(cfg.accounts()), "no owner") || !isError(call(cfg.configure("overview", mine)), "no owner"))
            return fail("a configuration method answered something else than \"no owner\"");
        if (noOwner.getDisplayType() != DisplayType.NONE) return fail("a refused configure() must change nothing");
        BankSystemDisplayBlockEntity owned = display(OWNER);
        settings().INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(false);
        try {
            if (!isError(owned.getLogic().drawing().drawPoint(0, 0, 0, null), ComputerCraftSupport.ERR_DISABLED)) return fail("drawPoint while off");
            if (!isError(call(owned.getLogic().configure("overview", mine)), ComputerCraftSupport.ERR_DISABLED)) return fail("configure while off");
        } finally {
            settings().INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(true);
        }
        return pass("drawing works without owner; bank data needs one; the disabled setting refuses both");
    }

    private TestResult canvasSize() {
        Object[] size = display(OWNER).getLogic().drawing().getCanvasSize();
        return assertEquals("getCanvasSize() of a single block", java.util.List.of(256, 256), java.util.Arrays.asList(size));
    }

    private TestResult configure() {
        BankSystemDisplayBlockEntity be = display(OWNER);
        BankDisplayLogic l = be.getLogic();
        if (!"none".equals(call(l.getType())[0])) return fail("a new display has type none");
        if (call(l.getAccount()).length != 0) return fail("a new display has no account (nil)");
        Object[] accounts = call(l.accounts());
        java.util.Set<Object> numbers = new java.util.HashSet<>();
        if (accounts.length == 1 && accounts[0] instanceof java.util.Map<?, ?> t)
            for (Object r : t.values())
                if (r instanceof java.util.Map<?, ?> row) numbers.add(row.get("nr"));
        if (!numbers.contains(mine) || numbers.contains(foreign))
            return fail("accounts() must list the owner's account and not a foreign one: " + numbers);
        if (!Boolean.TRUE.equals(call(l.configure("history", mine))[0])) return fail("configure(history) refused");
        BankSystemDisplayBlockEntity viaPacket = display(OWNER);
        viaPacket.setConfig(DisplayType.BALANCE_HISTORY, mine); // what UpdateDisplayBlockConfigPacket does after its checks
        if (be.getDisplayType() != viaPacket.getDisplayType() || be.getAccountNumber() != viaPacket.getAccountNumber())
            return fail("Lua result " + be.getDisplayType() + "/" + be.getAccountNumber() + " differs from the packet's " + viaPacket.getDisplayType() + "/" + viaPacket.getAccountNumber());
        if (!"history".equals(call(l.getType())[0]) || !Integer.valueOf(mine).equals(call(l.getAccount())[0])) return fail("getters after configure");
        if (!Boolean.TRUE.equals(call(l.configure("overview", mine))[0]) || be.getDisplayType() != DisplayType.BALANCE_OVERVIEW) return fail("switching to overview");
        return pass("configure sets type + account exactly like the Configure Display packet; getters and accounts() agree");
    }

    private TestResult configureRefused() {
        BankSystemDisplayBlockEntity be = display(OWNER);
        BankDisplayLogic l = be.getLogic();
        l.configure("overview", mine).join();
        if (!isError(call(l.configure("history", foreign)), "no access to account " + foreign)) return fail("an account the owner is no user of must be refused");
        if (!isError(call(l.configure("history", 999_999_999)), "no access to account 999999999")) return fail("an unknown account must answer like a foreign one");
        if (!isError(call(l.configure("none", mine)), "type must be \"overview\" or \"history\"")) return fail("type none must be refused");
        if (!isError(call(l.configure("chart", mine)), "type must be \"overview\" or \"history\"")) return fail("an unknown type must be refused");
        return assertEquals("state after the refusals", DisplayType.BALANCE_OVERVIEW + "/" + mine, be.getDisplayType() + "/" + be.getAccountNumber());
    }

    private TestResult syncTag() {
        BankSystemDisplayBlockEntity be = display(OWNER);
        be.getLogic().drawing().drawLine(0, 0, 5, 5, 0xFF0000, null);
        be.getLogic().drawing().render();
        var registries = getServer().registryAccess();
        CompoundTag tag = be.getUpdateTag(registries);
        if (tag.contains("Owner")) return fail("the owner must not be sent to clients");
        if (!tag.contains("drawFrame")) return fail("the frame must be in the client sync tag");
        BankSystemDisplayBlockEntity client = display(null);
        //client.loadWithComponents(tag, registries); // mc<=1.21.5
        client.loadWithComponents(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING, registries, tag)); // mc>=1.21.6
        if (!client.drawing().shown().equals(be.drawing().shown())) return fail("the client did not read the frame");
        CompoundTag refresh = be.refreshTag(registries);
        if (refresh.contains("drawFrame")) return fail("a display refresh must not resend the frame");
        if (!be.getUpdateTag(registries).contains("drawFrame")) return fail("the frame must be back in the update tag after a refresh");
        //client.loadWithComponents(refresh, registries); // mc<=1.21.5
        client.loadWithComponents(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING, registries, refresh)); // mc>=1.21.6
        if (!client.drawing().shown().equals(be.drawing().shown())) return fail("the client lost its frame on a refresh without one");
        return pass("update tag carries the frame, not the owner; a refresh leaves the frame out and the client keeps it");
    }

    /** BS-338: setPlaceholderEnabled(false) is kept in the block's tag (saved and client sync); a tag without it means on. */
    private TestResult placeholder() {
        BankSystemDisplayBlockEntity be = display(OWNER);
        DrawingLogic lua = new DrawingLogic(be);
        if (!Boolean.TRUE.equals(lua.isPlaceholderEnabled()[0])) return fail("a new display must show the placeholder");
        var registries = getServer().registryAccess();
        if (be.getUpdateTag(registries).contains("placeholderEnabled")) return fail("the default must not be written");
        Object[] r = lua.setPlaceholderEnabled(false);
        if (!Boolean.TRUE.equals(r[0])) return fail("setPlaceholderEnabled(false) answered " + java.util.Arrays.toString(r));
        if (be.isPlaceholderEnabled()) return fail("the flag was not stored");
        BankSystemDisplayBlockEntity client = display(null);
        //client.loadWithComponents(be.getUpdateTag(registries), registries); // mc<=1.21.5
        client.loadWithComponents(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING, registries, be.getUpdateTag(registries))); // mc>=1.21.6
        if (client.isPlaceholderEnabled()) return fail("the client did not get the switched-off placeholder");
        lua.setPlaceholderEnabled(true);
        //client.loadWithComponents(be.getUpdateTag(registries), registries); // mc<=1.21.5
        client.loadWithComponents(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING, registries, be.getUpdateTag(registries))); // mc>=1.21.6
        if (!client.isPlaceholderEnabled()) return fail("switching it back on did not reach the client");
        return pass("placeholder flag via Lua, in the sync tag, default on");
    }

    /** BS-379: a placed display drops its data while the player who set it up has no access; without a stored player it does not. */
    private TestResult accessLost() {
        if (getServer() == null) return skip("no server");
        net.minecraft.server.level.ServerLevel level = getServer().overworld();
        BlockPos pos = new BlockPos(40_308, 100, 40_308);
        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(pos, BankSystemBlocks.BANKSYSTEM_DISPLAY_BLOCK.get().defaultBlockState());
        var account = manager.getBankAccount(mine);
        try {
            if (!(level.getBlockEntity(pos) instanceof BankSystemDisplayBlockEntity be)) return fail("no display placed");
            account.getOrCreateBank(net.kroia.banksystem.minecraft.item.custom.money.MoneyItem.getItemID()).deposit(100L);
            be.setOwner(OWNER);
            be.applyConfig(BankSystemDisplayBlockEntity.DisplayType.BALANCE_OVERVIEW, mine); // the Lua path: the owner
            if (!be.saveWithoutMetadata(level.registryAccess()).contains("ConfiguredBy")) return fail("configuring player not saved");
            if (be.refreshTag(level.registryAccess()).contains("ConfiguredBy")) return fail("configuring player sent to clients");
            if (!be.captureTransferState().contains("ConfiguredBy")) return fail("configuring player lost on a group rebuild");
            tick(be);
            if (slots(be, level) != 1) return fail("expected 1 slot with access, got " + slots(be, level));
            account.removeUser(OWNER);
            tick(be);
            CompoundTag blank = be.refreshTag(level.registryAccess());
            if (!blank.contains("accessLost") || slots(be, level) != 0 || blank.contains("ovAccountText"))
                return fail("data still shown after losing access: " + blank);
            account.addUser(manager.getUserByUUID(OWNER), BankPermission.DEPOSIT.getValue());
            tick(be);
            if (slots(be, level) != 1) return fail("data not back with the access: " + be.refreshTag(level.registryAccess()));
            be.setConfig(BankSystemDisplayBlockEntity.DisplayType.BALANCE_OVERVIEW, mine); // saved before the player was stored
            account.removeUser(OWNER);
            tick(be);
            return assertEquals("display without a stored player keeps showing", 1, slots(be, level));
        } finally {
            if (!account.hasUser(OWNER)) account.addUser(manager.getUserByUUID(OWNER), BankPermission.DEPOSIT.getValue());
            level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        }
    }

    /** A history display reads its data once a minute, but notices a removed member within 100 ticks. */
    private TestResult historyAccessLost() {
        var account = manager.getBankAccount(mine);
        return withDisplay(be -> {
            be.setConfig(DisplayType.BALANCE_HISTORY, mine, OWNER);
            tick(be); // the first read is done
            if (lost(be)) return fail("blank although the player has access");
            account.removeUser(OWNER);
            try {
                for (int i = 0; i < 100; i++) be.serverTick();
                return assertTrue("history still shown 100 ticks after losing access", lost(be));
            } finally {
                account.addUser(manager.getUserByUUID(OWNER), BankPermission.DEPOSIT.getValue());
            }
        });
    }

    /** Admin-configured or old displays (no membership to lose) go blank when their account is deleted. */
    private TestResult deletedAccount() {
        return withDisplay(be -> {
            for (DisplayType type : new DisplayType[]{DisplayType.BALANCE_OVERVIEW, DisplayType.BALANCE_HISTORY}) {
                int temp = manager.createBankAccount("bd_temp").getAccountNumber();
                be.setConfig(type, temp);
                tick(be);
                if (lost(be)) return fail(type + " blank although the account exists");
                manager.deleteBankAccount(temp);
                for (int i = 0; i < 100; i++) be.serverTick();
                if (!lost(be)) return fail(type + " still shows the deleted account");
            }
            return pass("blank after the account was deleted");
        });
    }

    private TestResult lateAnswer() {
        return withDisplay(be -> {
            for (int change = 0; change < 2; change++) {
                be.setConfig(DisplayType.BALANCE_OVERVIEW, mine, OWNER);
                CompletableFuture<String> read = new CompletableFuture<>();
                CompletableFuture<String> answer = be.ifAccessible(() -> read);
                if (change == 0) be.setConfig(DisplayType.BALANCE_OVERVIEW, foreign, OWNER); // other account
                else be.setConfig(DisplayType.BALANCE_OVERVIEW, mine, OTHER);                // other player
                read.complete("old balances");
                if (!answer.isCompletedExceptionally())
                    return fail("a late answer was accepted after change " + change);
            }
            return pass("late answers for the old configuration are dropped");
        });
    }

    private TestResult withDisplay(java.util.function.Function<BankSystemDisplayBlockEntity, TestResult> test) {
        if (getServer() == null) return skip("no server");
        net.minecraft.server.level.ServerLevel level = getServer().overworld();
        BlockPos pos = new BlockPos(40_316, 100, 40_308);
        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(pos, BankSystemBlocks.BANKSYSTEM_DISPLAY_BLOCK.get().defaultBlockState());
        try {
            if (!(level.getBlockEntity(pos) instanceof BankSystemDisplayBlockEntity be)) return fail("no display placed");
            return test.apply(be);
        } finally {
            level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        }
    }

    private boolean lost(BankSystemDisplayBlockEntity be) {
        return be.refreshTag(getServer().registryAccess()).contains("accessLost");
    }

    private static void tick(BankSystemDisplayBlockEntity be) {
        for (int i = 0; i < 45; i++) be.serverTick(); // more than two overview polls
    }

    private static int slots(BankSystemDisplayBlockEntity be, net.minecraft.server.level.ServerLevel level) {
        return net.kroia.modutilities.NbtCompat.getList(be.refreshTag(level.registryAccess()), "ovSlots", 10).size();
    }
}
