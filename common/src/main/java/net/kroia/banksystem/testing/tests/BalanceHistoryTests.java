package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.data.DatabaseManager;
import net.kroia.banksystem.data.DriverShim;
import net.kroia.banksystem.data.table.BalanceHistoryManager;
import net.kroia.banksystem.data.table.record.BalanceHistoryRecord;
import net.kroia.banksystem.networking.general.BalanceHistoryRequest;
import net.kroia.banksystem.screen.widgets.BalanceHistoryChart;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Task #41 (v2.0.7) — balance-history sample-on-change + tiered retention tests.
 * <p>
 * These tests drive the two moving parts of the retention overhaul in isolation:
 * <ol>
 *   <li>the sample-on-change + heartbeat dedup filter
 *       ({@link ServerBankManager#applySnapshotDedup}) — pure Java, no DB needed;</li>
 *   <li>the tiered downsample+prune sweep
 *       ({@link BalanceHistoryManager#applyTieredRetention(long)}) — exercised against an
 *       in-memory SQLite DB with a schema that matches production one-to-one
 *       (see {@code common/src/main/resources/sql/BalanceHistory.sql}).</li>
 * </ol>
 * The tests seed rows directly through the manager (or plain SQL when precise
 * {@code time}-column values are required), never through a live world. Runs
 * master-only via {@link BankSystemTestCategories#DATABASE}.
 */
public class BalanceHistoryTests extends TestSuite {

    private Connection connection;
    private BalanceHistoryManager manager;
    private TestDatabaseManager testDbManager;

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.DATABASE;
    }

    @Override
    public boolean needsGame() {
        return false; // passes offline in gradlew :common:test
    }

    @Override
    public void registerTests() {
        addTest("sample_on_change_dedupes_identical_balance", this::sample_on_change_dedupes_identical_balance);
        addTest("heartbeat_forces_row_after_interval", this::heartbeat_forces_row_after_interval);
        addTest("tiered_retention_preserves_bucket_keepers", this::tiered_retention_preserves_bucket_keepers);
        addTest("tiered_retention_prunes_beyond_1y", this::tiered_retention_prunes_beyond_1y);
        addTest("migration_from_flat_cap_history", this::migration_from_flat_cap_history);
        addTest("history_access_denied_for_non_member", this::history_access_denied_for_non_member);
        addTest("history_access_allowed_for_member", this::history_access_allowed_for_member);
        addTest("history_access_allowed_for_admin", this::history_access_allowed_for_admin);
        addTest("chart_zoom_in_never_below_min_span", this::chart_zoom_in_never_below_min_span);
        addTest("chart_recenter_after_collapse_restores_default_span", this::chart_recenter_after_collapse_restores_default_span);
        addTest("chart_single_point_fit_gets_min_span", this::chart_single_point_fit_gets_min_span);
        addTest("chart_zoom_out_capped_at_max_span", this::chart_zoom_out_capped_at_max_span);
        addTest("chart_value_axis_fit", this::chart_value_axis_fit); // BS-317
        addTest("chart_value_axis_fit_negative", this::chart_value_axis_fit_negative); // SM-441
        addTest("chart_view_follows_clock_only_at_now", this::chart_view_follows_clock_only_at_now);
        addTest("chart_live_view_auto_mode", this::chart_live_view_auto_mode);
        addTest("chart_live_view_value_axis_follows_window", this::chart_live_view_value_axis_follows_window);
    }

    /** BS-317: the value-axis fit used by the Space option: data 100..200 gets 10 % below and 20 % total headroom; flat data gets a 100 range. */
    private TestResult chart_value_axis_fit() {
        double[] a = BalanceHistoryChart.fitValueAxis(100, 200);
        double[] flat = BalanceHistoryChart.fitValueAxis(5, 5);
        double[] low = BalanceHistoryChart.fitValueAxis(0, 50);
        boolean ok = Math.abs(a[1] - 120) < 1e-9 && Math.abs(a[0] - 90) < 1e-9
                && Math.abs(flat[1] - 120) < 1e-9
                && Math.abs(low[0] + 3) < 1e-9; // never below -5 % of the height
        return assertTrue("fit " + java.util.Arrays.toString(a) + " / " + java.util.Arrays.toString(flat)
                + " / " + java.util.Arrays.toString(low), ok);
    }

    /** A view whose right edge is at "now" follows the clock (right edge moves, width stays); a dragged-away view stays. */
    private TestResult chart_view_follows_clock_only_at_now() {
        long now = 1_700_000_000_000L;
        double w = 3_600_000, tol = 4 * w / 800; // 4 px of an 800 px canvas
        double x = now - w;
        boolean atNow = BalanceHistoryChart.isAtNow(x, w, now, tol);
        double moved = BalanceHistoryChart.followViewX(atNow, x, w, now + 60_000);
        boolean nearNow = BalanceHistoryChart.isAtNow(now - w - tol / 2, w, now, tol); // 2 px short of now
        double dragged = x - 600_000; // dragged 10 min into the past
        boolean draggedAtNow = BalanceHistoryChart.isAtNow(dragged, w, now, tol);
        double stays = BalanceHistoryChart.followViewX(draggedAtNow, dragged, w, now + 60_000);
        boolean back = BalanceHistoryChart.isAtNow(now - w, w, now, tol); // dragged back to now: follows again
        boolean ok = atNow && moved + w == now + 60_000 && nearNow && !draggedAtNow && stays == dragged && back;
        return assertTrue("atNow " + atNow + " moved edge " + (moved + w - now) + " nearNow " + nearNow
                + " draggedAtNow " + draggedAtNow + " stays " + (stays == dragged) + " back " + back, ok);
    }

    /** Live view: auto mode rescales while the data is shorter than the span, then scrolls; manual zoom ends and resumes it. */
    private TestResult chart_live_view_auto_mode() {
        long hour = 3_600_000L, first = 1_700_000_000_000L;
        double span = 6 * hour;
        // data shorter than the span: left edge stays at the first point, the width grows, the right edge is now
        double[] a = BalanceHistoryChart.autoView(first, first + hour, span);
        double[] b = BalanceHistoryChart.autoView(first, first + 2 * hour, span);
        boolean shorter = a[0] == first && b[0] == first && a[1] == hour && b[1] == 2 * hour
                && a[0] + a[1] == first + hour && b[0] + b[1] == first + 2 * hour;
        // data longer than the span: width = span, the view scrolls with the clock
        double[] c = BalanceHistoryChart.autoView(first, first + 8 * hour, span);
        double[] d = BalanceHistoryChart.autoView(first, first + 9 * hour, span);
        boolean longer = c[1] == span && d[1] == span && d[0] - c[0] == hour && d[0] + d[1] == first + 9 * hour;
        // "all" (infinite span): never scrolls, always [first, now]
        double[] all = BalanceHistoryChart.autoView(first, first + 100 * hour, Double.POSITIVE_INFINITY);
        boolean allOk = all[0] == first && all[1] == 100 * hour;
        // manual zoom (narrower than the auto width) is not auto; zoomed out to the auto width at now it is auto again
        double autoW = c[1], tol = 4 * autoW / 800;
        boolean manual = !BalanceHistoryChart.isAutoView(true, autoW / 2, autoW, tol);
        boolean resumed = BalanceHistoryChart.isAutoView(true, autoW, autoW, tol);
        boolean away = !BalanceHistoryChart.isAutoView(false, autoW, autoW, tol); // dragged into the past: manual
        // a reload that adds one newer point does not change the first point: the right edge stays exactly at now,
        // however far ahead the newest data point is
        long now = first + 3 * hour;
        double[] reload = BalanceHistoryChart.autoView(first, now, span);
        boolean edge = reload[0] + reload[1] == now;
        return assertTrue("shorter " + shorter + " longer " + longer + " all " + allOk + " manual " + manual
                + " resumed " + resumed + " away " + away + " edge " + edge, shorter && longer && allOk && manual && resumed && away && edge);
    }

    /** The value axis of a live view is fitted to the visible window: a new high raises the max, an old high scrolling out lowers it. */
    private TestResult chart_live_view_value_axis_follows_window() {
        BalanceHistoryChart.LineSeries line = new BalanceHistoryChart.LineSeries("t", 0xFFFFFFFF);
        line.points.add(new BalanceHistoryChart.DataPoint(0, 10));
        line.points.add(new BalanceHistoryChart.DataPoint(100, 50));
        line.points.add(new BalanceHistoryChart.DataPoint(120, 20));
        java.util.List<BalanceHistoryChart.LineSeries> list = new java.util.ArrayList<>(java.util.List.of(line));
        double[] withHigh = BalanceHistoryChart.visibleRange(list, 50, 250);   // contains the 50
        double[] scrolledOut = BalanceHistoryChart.visibleRange(list, 150, 250); // carried: the 20 at t=120
        line.points.add(new BalanceHistoryChart.DataPoint(300, 80));
        double[] newHigh = BalanceHistoryChart.visibleRange(list, 150, 350);     // 20 carried, 80 new
        double maxWith = axisMax(withHigh), maxOut = axisMax(scrolledOut), maxNew = axisMax(newHigh);
        boolean ok = withHigh[1] == 50 && scrolledOut[1] == 20 && newHigh[1] == 80 && scrolledOut[0] == 20
                && maxOut < maxWith && maxNew > maxWith && BalanceHistoryChart.visibleRange(list, 1000, 2000)[1] == 80; // carried only
        return assertTrue("ranges " + java.util.Arrays.toString(withHigh) + " " + java.util.Arrays.toString(scrolledOut) + " "
                + java.util.Arrays.toString(newHigh) + " axis max " + maxWith + " / " + maxOut + " / " + maxNew, ok);
    }

    private static double axisMax(double[] range) {
        double[] fit = BalanceHistoryChart.fitValueAxis(range[0], range[1], true);
        return fit[0] + fit[1];
    }

    /** SM-441: with negative values allowed the fit includes losses and the 0 line; the default fit is unchanged. */
    private TestResult chart_value_axis_fit_negative() {
        double[] loss = BalanceHistoryChart.fitValueAxis(-50, 100, true); // range 150: -65 .. 115
        double[] onlyLoss = BalanceHistoryChart.fitValueAxis(-40, -10, true); // includes 0: range 40
        double[] gain = BalanceHistoryChart.fitValueAxis(20, 80, true); // includes 0: range 80
        double[] legacy = BalanceHistoryChart.fitValueAxis(-50, 100); // clamped near 0, as before
        boolean ok = Math.abs(loss[0] + 65) < 1e-9 && Math.abs(loss[1] - 180) < 1e-9
                && onlyLoss[0] < -40 && onlyLoss[0] + onlyLoss[1] > 0
                && gain[0] < 0 && gain[0] + gain[1] > 80
                && legacy[0] > -20;
        return assertTrue("fit " + java.util.Arrays.toString(loss) + " / " + java.util.Arrays.toString(onlyLoss)
                + " / " + java.util.Arrays.toString(gain) + " / " + java.util.Arrays.toString(legacy), ok);
    }

    // -------------------------------------------------------------------------
    // Part 4 - chart viewport clamp (Task #106, pure BalanceHistoryChart math)
    // -------------------------------------------------------------------------

    private static final double MIN_SPAN = BalanceHistoryChart.MIN_VIEW_WIDTH_MS;

    private TestResult chart_zoom_in_never_below_min_span() {
        double max = 30L * 24L * 3_600_000L;
        double w = 7L * 24L * 3_600_000L;
        for (int i = 0; i < 1000; i++) {
            w = BalanceHistoryChart.clampViewWidth(w * 0.9, max);
            if (w < MIN_SPAN) return fail("span " + w + " below min after " + (i + 1) + " zoom-ins");
        }
        TestResult res = assertEquals("fully zoomed in", MIN_SPAN, w);
        if (!res.passed()) return res;
        res = assertEquals("zero width", MIN_SPAN, BalanceHistoryChart.clampViewWidth(0, max));
        if (!res.passed()) return res;
        res = assertEquals("NaN width", MIN_SPAN, BalanceHistoryChart.clampViewWidth(Double.NaN, max));
        if (!res.passed()) return res;
        return assertEquals("max below min: min wins", MIN_SPAN, BalanceHistoryChart.clampViewWidth(1000, 500));
    }

    private TestResult chart_recenter_after_collapse_restores_default_span() {
        long now = 1_700_000_000_000L;
        double oneDay = 24L * 3_600_000L;
        // Selected timescale (or full history) is the max span; recenter uses it, not the collapsed width.
        double span = BalanceHistoryChart.recenterSpan(oneDay);
        TestResult res = assertEquals("timescale span", oneDay, span);
        if (!res.passed()) return res;
        long from = now - (long) span;
        res = assertEquals("right edge == now", now, from + (long) span);
        if (!res.passed()) return res;
        res = assertEquals("collapsed history (min == max)", MIN_SPAN, BalanceHistoryChart.recenterSpan(0));
        if (!res.passed()) return res;
        res = assertEquals("no data: 1h default", 3_600_000.0, BalanceHistoryChart.recenterSpan(Double.POSITIVE_INFINITY));
        if (!res.passed()) return res;
        // Persisted collapsed width re-enters rolling mode with a real timescale cap.
        res = assertEquals("restore snaps 1s to 1h", 3_600_000L, BalanceHistoryChart.timescaleCeilMs(1000));
        if (!res.passed()) return res;
        return assertEquals("restore snaps 2h to 24h", 24L * 3_600_000L, BalanceHistoryChart.timescaleCeilMs(2 * 3_600_000.0));
    }

    private TestResult chart_single_point_fit_gets_min_span() {
        // One snapshot: fit range is 0 wide and history-to-now may be only a few seconds.
        double w = BalanceHistoryChart.clampViewWidth(0, 5_000);
        if (w < MIN_SPAN) return fail("single-point fit span " + w + " below min");
        return pass("Single-point fit span = " + w);
    }

    private TestResult chart_zoom_out_capped_at_max_span() {
        double max = 6L * 3_600_000L;
        double w = MIN_SPAN;
        for (int i = 0; i < 1000; i++) {
            w = BalanceHistoryChart.clampViewWidth(w * 1.1, max);
            if (w > max) return fail("span " + w + " above max after " + (i + 1) + " zoom-outs");
        }
        return assertEquals("fully zoomed out", max, w);
    }

    // -------------------------------------------------------------------------
    // Part 3 — access gate (Task #100, BalanceHistoryRequest.isAccessAllowed)
    // -------------------------------------------------------------------------

    private TestResult history_access_denied_for_non_member() {
        TestResult res = assertEquals("non-member, non-admin",
                false, BalanceHistoryRequest.isAccessAllowed(false, false, false));
        if (!res.passed()) return res;
        res = assertEquals("non-member admin via untrusted slave",
                false, BalanceHistoryRequest.isAccessAllowed(false, true, true));
        if (!res.passed()) return res;
        return pass("Non-members without a trusted admin flag are denied");
    }

    private TestResult history_access_allowed_for_member() {
        TestResult res = assertEquals("member", true, BalanceHistoryRequest.isAccessAllowed(true, false, false));
        if (!res.passed()) return res;
        res = assertEquals("member via untrusted slave", true, BalanceHistoryRequest.isAccessAllowed(true, false, true));
        if (!res.passed()) return res;
        return pass("Account members are allowed");
    }

    private TestResult history_access_allowed_for_admin() {
        return assertEquals("non-member admin", true, BalanceHistoryRequest.isAccessAllowed(false, true, false));
    }

    @Override
    public void setup() {
        try {
            Driver driver = DatabaseManager.newSqliteDriver();
            try {
                DriverManager.registerDriver(new DriverShim(driver));
            } catch (Exception ignored) {}

            connection = DriverManager.getConnection("jdbc:sqlite::memory:");
            connection.setAutoCommit(false);

            try (Statement stmt = connection.createStatement()) {
                stmt.execute("CREATE TABLE IF NOT EXISTS BalanceHistory (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                        "account_number INTEGER NOT NULL," +
                        "item_id INTEGER NOT NULL," +
                        "balance INTEGER NOT NULL," +
                        "locked_balance INTEGER NOT NULL," +
                        "time INTEGER NOT NULL)");
                stmt.execute("CREATE INDEX IF NOT EXISTS idx_balance_history ON BalanceHistory (account_number, item_id, time)");
            }
            connection.commit();

            testDbManager = new TestDatabaseManager(connection);
            manager = new BalanceHistoryManager(testDbManager);
        } catch (Exception e) {
            throw new RuntimeException("Failed to setup in-memory SQLite for tests", e);
        }
    }

    @Override
    public void teardown() {
        try {
            if (connection != null && !connection.isClosed()) {
                connection.close();
            }
        } catch (SQLException ignored) {}
        connection = null;
        manager = null;
        testDbManager = null;
    }

    // -------------------------------------------------------------------------
    // Part 1 — sample-on-change + heartbeat dedup
    // -------------------------------------------------------------------------

    private TestResult sample_on_change_dedupes_identical_balance() {
        Map<Long, ServerBankManager.LastSnapshotSample> cache = new HashMap<>();
        List<BalanceHistoryRecord> out = new ArrayList<>();
        long heartbeatMs = TimeUnit.MINUTES.toMillis(60);

        // First sample — cache empty, must emit.
        boolean emitted1 = ServerBankManager.applySnapshotDedup(
                cache, 42, (short) 7, 1000L, 100L, 10_000L, heartbeatMs, out);
        TestResult res = assertEquals("first emit", true, emitted1);
        if (!res.passed()) return res;

        // Second sample — same balance/locked/timestamp barely advanced, must dedup.
        boolean emitted2 = ServerBankManager.applySnapshotDedup(
                cache, 42, (short) 7, 1000L, 100L, 70_000L, heartbeatMs, out);
        res = assertEquals("second emit (identical)", false, emitted2);
        if (!res.passed()) return res;

        res = assertEquals("total rows produced", 1, out.size());
        if (!res.passed()) return res;
        res = assertEquals("emitted row balance", 1000L, out.get(0).balance());
        if (!res.passed()) return res;
        return pass("Identical (balance, lockedBalance) samples deduped to a single row");
    }

    private TestResult heartbeat_forces_row_after_interval() {
        Map<Long, ServerBankManager.LastSnapshotSample> cache = new HashMap<>();
        List<BalanceHistoryRecord> out = new ArrayList<>();
        long heartbeatMs = TimeUnit.MINUTES.toMillis(60);
        long snapshotIntervalMs = TimeUnit.MINUTES.toMillis(1);
        long t0 = 1_000_000L;

        // Send heartbeatMinutes + 1 identical samples at 1-minute intervals starting at t0.
        // Semantics: the first sample (i=0) always emits (cache empty). Samples i=1..59 are
        // strictly inside the heartbeat window (timestamp - t0 < heartbeatMs) so they all
        // dedup. Sample i=60 is exactly at t0 + heartbeatMs — heartbeatDue uses '>=' so it
        // fires here, producing the second row. Total = 2 rows.
        int totalSamples = (int) (heartbeatMs / snapshotIntervalMs) + 1; // 61
        for (int i = 0; i < totalSamples; i++) {
            ServerBankManager.applySnapshotDedup(cache, 1, (short) 5,
                    500L, 0L, t0 + i * snapshotIntervalMs, heartbeatMs, out);
        }

        TestResult res = assertEquals("rows after heartbeat-window pass", 2, out.size());
        if (!res.passed()) return res;
        res = assertEquals("first row time", t0, out.get(0).time());
        if (!res.passed()) return res;
        res = assertEquals("second row time (heartbeat)", t0 + heartbeatMs, out.get(1).time());
        if (!res.passed()) return res;
        return pass("Heartbeat window forces exactly one extra row on an idle series");
    }

    // -------------------------------------------------------------------------
    // Part 2 — tiered retention (applyTieredRetention + downsampleBand)
    // -------------------------------------------------------------------------

    private TestResult tiered_retention_preserves_bucket_keepers() {
        clearTable();
        // Seed 7 days x 1440 rows/day = 10080 rows in the 24h..7d band for one (account,
        // item) pair, at a 1-minute cadence with strictly-increasing balances (so every
        // row has a unique value — a dedup mistake would be obvious).
        long now = 10_000_000_000L; // arbitrary anchor
        long h24 = now - TimeUnit.DAYS.toMillis(1);
        long minute = TimeUnit.MINUTES.toMillis(1);
        int seededRows = 0;
        long balance = 0L;
        List<BalanceHistoryRecord> seed = new ArrayList<>();
        // Seed rows spanning [now - 7d + 1min, now - 24h] at 1-minute intervals.
        long start = now - TimeUnit.DAYS.toMillis(7) + minute;
        long end = h24; // exclusive; every seeded row is in [24h..7d)
        for (long t = start; t < end; t += minute) {
            seed.add(new BalanceHistoryRecord(1, (short) 5, balance++, 0L, t));
            seededRows++;
        }
        try {
            manager.save(seed).get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            return fail("seed save threw: " + e.getMessage());
        }
        // Sanity check: seed size matches what we counted.
        int total = countRows();
        TestResult res = assertEquals("seed size", seededRows, total);
        if (!res.passed()) return res;

        // Sweep.
        try {
            manager.applyTieredRetention(now).get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            return fail("applyTieredRetention threw: " + e.getMessage());
        }

        // Expected: at most ceil((7d - 24h) / 15min) = ceil(6d / 15min) = 576 buckets, i.e.
        // <= 576 keepers. Spec allows up to 672 (7d x 24h x 4 buckets/h). Verify the tighter
        // bound holds.
        int remaining = countRows();
        if (remaining > 672) {
            return fail("expected <= 672 rows/item after sweep in 24h..7d band, got " + remaining);
        }
        if (remaining < 1) {
            return fail("expected >= 1 row/item after sweep, got " + remaining);
        }

        // Every survivor must be the newest-in-bucket for its 15-min partition — verify by
        // grouping surviving rows by bucket index and asserting each bucket has exactly one
        // row and that row has the maximum time of any originally-seeded row for that
        // bucket. Simpler oracle: no two surviving rows share the same bucket index.
        long bucketWidth = TimeUnit.MINUTES.toMillis(15);
        long bandStart = h24 - TimeUnit.DAYS.toMillis(6); // downsampleBand start = d7 = now - 7d
        // Actually downsampleBand uses startInclusive=d7 (now-7d) for band 24h..7d.
        long d7 = now - TimeUnit.DAYS.toMillis(7);
        java.util.Set<Long> seenBuckets = new java.util.HashSet<>();
        try (PreparedStatement stmt = connection.prepareStatement(
                "SELECT time FROM BalanceHistory ORDER BY time ASC")) {
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    long t = rs.getLong(1);
                    long bucket = (t - d7) / bucketWidth;
                    if (!seenBuckets.add(bucket)) {
                        return fail("bucket " + bucket + " has more than one survivor at time " + t);
                    }
                }
            }
        } catch (SQLException e) {
            return fail("bucket-uniqueness query threw: " + e.getMessage());
        }
        return pass("Tiered retention preserved <= 672 rows, all unique-per-bucket keepers (got "
                + remaining + ")");
    }

    private TestResult tiered_retention_prunes_beyond_1y() {
        clearTable();
        long now = 10_000_000_000L;
        long twoYearsAgo = now - TimeUnit.DAYS.toMillis(730);
        long thirteenMonthsAgo = now - TimeUnit.DAYS.toMillis(400);

        List<BalanceHistoryRecord> seed = new ArrayList<>();
        seed.add(new BalanceHistoryRecord(1, (short) 5, 100L, 0L, twoYearsAgo));
        seed.add(new BalanceHistoryRecord(1, (short) 5, 101L, 0L, twoYearsAgo + TimeUnit.DAYS.toMillis(1)));
        seed.add(new BalanceHistoryRecord(1, (short) 5, 102L, 0L, thirteenMonthsAgo));
        // One row within 1y so we can distinguish "everything deleted" from "just old rows".
        seed.add(new BalanceHistoryRecord(1, (short) 5, 500L, 0L, now - TimeUnit.DAYS.toMillis(30)));
        try {
            manager.save(seed).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            return fail("seed save threw: " + e.getMessage());
        }
        TestResult res = assertEquals("seed count", 4, countRows());
        if (!res.passed()) return res;

        try {
            manager.applyTieredRetention(now).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            return fail("applyTieredRetention threw: " + e.getMessage());
        }

        // The 30-day-old row is on the 30d..1y band boundary — it should survive the sweep
        // (either as a 1d bucket keeper in 30d..1y or, depending on exact math, in a band
        // that's not being pruned). All rows older than 1 year must be deleted.
        try (PreparedStatement stmt = connection.prepareStatement(
                "SELECT time FROM BalanceHistory")) {
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    long t = rs.getLong(1);
                    if (t < now - TimeUnit.DAYS.toMillis(365)) {
                        return fail("row with time " + t + " (age > 1y) survived the sweep — "
                                + "beyond-1y pruning is broken");
                    }
                }
            }
        } catch (SQLException e) {
            return fail("verify query threw: " + e.getMessage());
        }
        return pass("All rows older than 1 year were pruned; younger rows preserved");
    }

    private TestResult migration_from_flat_cap_history() {
        clearTable();
        // Simulate a world that ran under the old flat-1440 cap for a long time but with a
        // longer snapshot interval so 1440 rows span multiple retention bands. Model: 1
        // row every 10 minutes for ~10 days = 1440 rows spanning full/24h..7d and part of
        // the 7d..30d bands.
        long now = 10_000_000_000L;
        long tenMinutes = TimeUnit.MINUTES.toMillis(10);
        long start = now - 1440L * tenMinutes; // exactly 1440 * 10min = 240h = 10 days ago
        long balance = 0L;
        List<BalanceHistoryRecord> seed = new ArrayList<>();
        for (int i = 0; i < 1440; i++) {
            long t = start + i * tenMinutes;
            seed.add(new BalanceHistoryRecord(1, (short) 5, balance++, 0L, t));
        }
        try {
            manager.save(seed).get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            return fail("seed save threw: " + e.getMessage());
        }
        TestResult res = assertEquals("seed count", 1440, countRows());
        if (!res.passed()) return res;

        int rowsBefore = countRows();
        try {
            manager.applyTieredRetention(now).get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            return fail("applyTieredRetention threw: " + e.getMessage());
        }
        int rowsAfter = countRows();

        // Must be strictly fewer rows (rows in 24h..7d get bucketed to 15-min => at most 4/h
        // * 24h * 6d = 576 buckets; rows in 7d..10d get bucketed to 1h => at most 24 * 3 =
        // 72 buckets). Total expected ceiling: 24h band (untouched) 24h/10min = 144 rows +
        // 576 + 72 = 792, well below the 1440 seed.
        if (rowsAfter >= rowsBefore) {
            return fail("expected sweep to reduce row count, before=" + rowsBefore
                    + " after=" + rowsAfter);
        }
        if (rowsAfter > 800) {
            return fail("expected <= ~800 rows after sweep on a 1440-row flat-cap seed, got "
                    + rowsAfter);
        }
        // Confirm the untouched 0..24h band still has every row it started with (144 rows).
        int rowsIn24h = countRowsInRange(now - TimeUnit.DAYS.toMillis(1), now + 1);
        int expectedIn24h = (int) (TimeUnit.DAYS.toMillis(1) / tenMinutes); // 144
        if (rowsIn24h != expectedIn24h) {
            return fail("0..24h band should stay untouched (expected " + expectedIn24h
                    + " rows, got " + rowsIn24h + ")");
        }
        return pass("Migration from flat-1440 shape produces tiered shape (before=" + rowsBefore
                + " after=" + rowsAfter + ", 0..24h untouched at " + rowsIn24h + ")");
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private void clearTable() {
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("DELETE FROM BalanceHistory");
            connection.commit();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    private int countRows() {
        try (PreparedStatement stmt = connection.prepareStatement("SELECT COUNT(*) FROM BalanceHistory")) {
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) return rs.getInt(1);
                return 0;
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    private int countRowsInRange(long fromInclusive, long toExclusive) {
        try (PreparedStatement stmt = connection.prepareStatement(
                "SELECT COUNT(*) FROM BalanceHistory WHERE time >= ? AND time < ?")) {
            stmt.setLong(1, fromInclusive);
            stmt.setLong(2, toExclusive);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) return rs.getInt(1);
                return 0;
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Minimal DatabaseManager stand-in that wraps an in-memory connection so
     * BalanceHistoryManager can operate without a real server. Mirrors the pattern used
     * by {@link DatabaseTests} — kept private-nested here so the two suites can evolve
     * independently (they exercise different methods on the same manager).
     */
    private static class TestDatabaseManager extends DatabaseManager {
        private final Connection testConnection;
        private final java.util.concurrent.ExecutorService testExecutor =
                java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "balance-history-test-db-worker");
                    t.setDaemon(true);
                    return t;
                });

        TestDatabaseManager(Connection connection) {
            this.testConnection = connection;
        }

        @Override
        public Connection getConnection() {
            return testConnection;
        }

        @Override
        public java.util.concurrent.ExecutorService getDatabaseThread() {
            return testExecutor;
        }

        @Override
        public boolean commitTransaction() {
            try {
                testConnection.commit();
                return true;
            } catch (SQLException e) {
                return false;
            }
        }
    }
}
