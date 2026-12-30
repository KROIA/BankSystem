package net.kroia.banksystem.data;

import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.util.BankSystemLogger;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;


public class DatabaseManager {
    private static BankSystemModBackend.Instances BACKEND_INSTANCES;
    private Connection connection;

    // ThreadPoolExecutor (same as newSingleThreadExecutor) so the queue length can be read.
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(), r -> {
        Thread t = new Thread(r, "banksystem-db-worker");
        t.setDaemon(true);
        return t;
    });

    public static final Path DATABASE_PATH = Path.of("data", "BankSystem", "Database");
    public static final String FILE_NAME = "banksystem.db";

    // ----- Task #42 (v2.0.7) — external-backup pause/resume state -----

    /**
     * Backup-pause state exposed to callers. IDLE = writes flow normally,
     * PAUSED = the db-worker is blocked at the head of its queue and no
     * further tasks execute until {@link #endBackupPause()} is called (or
     * the safety timeout fires).
     */
    public enum BackupState { IDLE, PAUSED }

    /** Default max time a pause session may hold the worker before the safety timer
     *  auto-resumes to prevent a permanent softlock. Overridable per-instance for
     *  tests via {@link #setPauseSafetyTimeoutMillis(long)}. */
    public static final long DEFAULT_PAUSE_SAFETY_TIMEOUT_MS = 120_000L;

    private volatile long pauseSafetyTimeoutMs = DEFAULT_PAUSE_SAFETY_TIMEOUT_MS;

    private final AtomicReference<CountDownLatch> currentPauseLatch = new AtomicReference<>();
    private final AtomicLong pauseStartMs = new AtomicLong();

    private final ScheduledExecutorService pauseTimer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "banksystem-backup-safety-timer");
        t.setDaemon(true);
        return t;
    });
    private volatile @Nullable ScheduledFuture<?> currentSafetyFuture;

    public static void setBackend(BankSystemModBackend.Instances backend) {
        BACKEND_INSTANCES = backend;
    }

    /**
     * Classpath-resource paths of every schema file the DB layer applies at boot.
     * <p>
     * Task #44 (v2.1.0): converted from a single hardcoded path to a list so new
     * tables can be added by appending an entry. Each file is executed via
     * {@link #executeSqlFile(String)} in order; every {@code CREATE TABLE} and
     * {@code CREATE INDEX} statement in these scripts is idempotent
     * ({@code IF NOT EXISTS}), so re-running on an existing world is safe.
     */
    public static final java.util.List<String> SQL_SCHEMA_FILES = java.util.List.of(
            "/sql/BalanceHistory.sql",
            "/sql/TransactionLog.sql",
            "/sql/PayoutHistory.sql",
            "/sql/SuspicionFlag.sql"
    );

    public boolean createDatabase(MinecraftServer server) {
        for (String path : SQL_SCHEMA_FILES) {
            try {
                executeSqlFile(path);
            } catch (SQLException | IOException e) {
                getLogger().error("Failed to create database table from " + path + ": " + e.getMessage());
                return false;
            }
        }
        // BS-274: data-migration step 1 already did this before the server started; this idempotent re-check
        // only matters for a database file restored from an older save into an already migrated world.
        try {
            for (String col : migrateColumns(connection))
                getLogger().info("Column migration: added " + col);
            commitTransaction();
        } catch (SQLException e) {
            getLogger().error("Column migration failed: " + e.getMessage());
        }
        return true;
    }

    /**
     * BS-274: brings every existing table of {@code banksystem.db} up to the current columns
     * (PayoutHistory, TransactionLog, SuspicionFlag). Missing tables are skipped; the schema files create
     * them complete. Run by data-migration step 1 on a plain connection and by {@link #createDatabase}.
     * Idempotent. Does not commit.
     *
     * @return {@code "Table.column"} for each added column
     */
    public static java.util.List<String> migrateColumns(Connection c) throws SQLException {
        java.util.List<String> added = new java.util.ArrayList<>();
        if (tableExists(c, "PayoutHistory"))
            migratePayoutHistory(c).forEach(col -> added.add("PayoutHistory." + col));
        if (tableExists(c, "TransactionLog"))
            migrateTransactionLog(c).forEach(col -> added.add("TransactionLog." + col));
        if (tableExists(c, "SuspicionFlag"))
            migrateSuspicionFlag(c).forEach(col -> added.add("SuspicionFlag." + col));
        return added;
    }

    private static boolean tableExists(Connection c, String table) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * Spec A.9 / B.3 / B.4 (v2.1.0) — column migration for pre-existing worlds.
     * {@code CREATE TABLE IF NOT EXISTS} does not add columns to an existing table,
     * so add the new PayoutHistory columns via {@code ALTER TABLE} when missing.
     * Idempotent: checks {@code PRAGMA table_info} first. Does not commit.
     *
     * @return names of the columns that were added
     */
    private static java.util.List<String> migratePayoutHistory(Connection c) throws SQLException {
        java.util.Map<String, String> wanted = new java.util.LinkedHashMap<>();
        wanted.put("target_player_name", "TEXT NOT NULL DEFAULT ''");
        wanted.put("target_account_name", "TEXT NOT NULL DEFAULT ''");
        wanted.put("currency_item", "INTEGER NOT NULL DEFAULT 0");
        wanted.put("type", "TEXT NOT NULL DEFAULT 'NORMAL'");
        java.util.List<String> added = new java.util.ArrayList<>();
        try (Statement stmt = c.createStatement()) {
            java.util.Set<String> existing = new java.util.HashSet<>();
            try (ResultSet rs = stmt.executeQuery("PRAGMA table_info(PayoutHistory)")) {
                while (rs.next()) existing.add(rs.getString("name"));
            }
            for (var e : wanted.entrySet()) {
                if (existing.contains(e.getKey())) continue;
                stmt.execute("ALTER TABLE PayoutHistory ADD COLUMN " + e.getKey() + " " + e.getValue());
                added.add(e.getKey());
            }
        }
        return added;
    }

    /**
     * v2.1.0 (Task #109) — brings an existing TransactionLog table up to the current schema:
     * adds missing columns, creates the indexes on the new columns and maps legacy
     * {@code kind} values to {@code type_code}. Idempotent: only rows with
     * {@code type_code = 0} are mapped, and TRANSFER_OUT amounts are negated in the same
     * UPDATE that sets the code, so a re-run never negates twice. Does not commit.
     * Public static so the in-game tests can run it on an in-memory database.
     *
     * @return names of the columns that were added
     */
    public static java.util.List<String> migrateTransactionLog(Connection c) throws SQLException {
        java.util.Map<String, String> wanted = new java.util.LinkedHashMap<>();
        wanted.put("source_kind", "TEXT NOT NULL DEFAULT 'UNKNOWN'");
        wanted.put("tag", "TEXT");
        wanted.put("type_code", "INTEGER NOT NULL DEFAULT 0");
        wanted.put("ref", "TEXT");
        wanted.put("money_amount", "INTEGER");
        wanted.put("price", "INTEGER");
        wanted.put("currency_item", "INTEGER");
        wanted.put("actor_name", "TEXT");
        wanted.put("balance_after", "INTEGER");
        wanted.put("virtual_qty", "INTEGER");
        wanted.put("origin_server", "TEXT"); // BS-256: slave id of the request's server, NULL = master
        wanted.put("dimension", "TEXT");     // BS-258: block of the action (dimension, x, y, z), NULL when not at a block
        wanted.put("x", "INTEGER");
        wanted.put("y", "INTEGER");
        wanted.put("z", "INTEGER");
        java.util.List<String> added = new java.util.ArrayList<>();
        try (Statement stmt = c.createStatement()) {
            java.util.Set<String> existing = new java.util.HashSet<>();
            try (ResultSet rs = stmt.executeQuery("PRAGMA table_info(TransactionLog)")) {
                while (rs.next()) existing.add(rs.getString("name"));
            }
            for (var e : wanted.entrySet()) {
                if (existing.contains(e.getKey())) continue;
                stmt.execute("ALTER TABLE TransactionLog ADD COLUMN " + e.getKey() + " " + e.getValue());
                added.add(e.getKey());
            }
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_tx_log_type_ts ON TransactionLog (type_code, ts DESC)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_tx_log_ref ON TransactionLog (ref)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_tx_log_actor_ts ON TransactionLog (actor_uuid, ts DESC)");
            // Legacy kind -> type_code. TRANSFER_OUT becomes a negative TRANSFER row.
            stmt.execute("UPDATE TransactionLog SET type_code = 3, amount = -amount "
                    + "WHERE type_code = 0 AND kind = 'TRANSFER_OUT'");
            for (String kind : new String[]{"DEPOSIT", "WITHDRAW", "TRANSFER_IN", "PAYOUT", "DIVIDEND",
                    "SHARE_STAMP", "SHARE_REDEEM", "SHARE_TRADE"}) {
                int code = net.kroia.banksystem.api.ledger.LedgerType.fromLegacyKind(kind).code();
                stmt.execute("UPDATE TransactionLog SET type_code = " + code
                        + " WHERE type_code = 0 AND kind = '" + kind + "'");
            }
        }
        return added;
    }

    /**
     * Task #110 (v2.2.0) — brings an existing SuspicionFlag table up to the current schema
     * (same pattern as {@link #migrateTransactionLog}). Add new columns here, never rename.
     * Idempotent. Does not commit.
     *
     * @return names of the columns that were added
     */
    public static java.util.List<String> migrateSuspicionFlag(Connection c) throws SQLException {
        java.util.Map<String, String> wanted = new java.util.LinkedHashMap<>();
        wanted.put("severity", "INTEGER NOT NULL DEFAULT 0");
        wanted.put("amount", "INTEGER NOT NULL DEFAULT 0");
        wanted.put("ref", "TEXT");
        wanted.put("details", "TEXT");
        wanted.put("acknowledged", "INTEGER NOT NULL DEFAULT 0");
        wanted.put("item_id", "INTEGER NOT NULL DEFAULT 0"); // SM-542
        wanted.put("keeps_lock", "INTEGER NOT NULL DEFAULT 1"); // SM-542: unknown for old rows, so they count
        java.util.List<String> added = new java.util.ArrayList<>();
        try (Statement stmt = c.createStatement()) {
            java.util.Set<String> existing = new java.util.HashSet<>();
            try (ResultSet rs = stmt.executeQuery("PRAGMA table_info(SuspicionFlag)")) {
                while (rs.next()) existing.add(rs.getString("name"));
            }
            for (var e : wanted.entrySet()) {
                if (existing.contains(e.getKey())) continue;
                stmt.execute("ALTER TABLE SuspicionFlag ADD COLUMN " + e.getKey() + " " + e.getValue());
                added.add(e.getKey());
            }
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_flag_account_ts ON SuspicionFlag (account_number, ts DESC)");
        }
        return added;
    }

    public void executeSqlFile(String resourcePath) throws IOException, SQLException {
        try (InputStream is = DatabaseManager.class.getResourceAsStream(resourcePath)) {
            if (is == null) throw new IOException("SQL file not found: " + resourcePath);

            String sql = new String(is.readAllBytes(), StandardCharsets.UTF_8);

            try (Statement stmt = connection.createStatement()) {
                for (String statement : sql.split(";")) {
                    String trimmed = statement.trim();
                    if (!trimmed.isEmpty()) {
                        stmt.execute(trimmed);
                    }
                }
            }
        }
    }

    /**
     * New org.sqlite.JDBC instance, loaded through our mod classloader first (the copy we bundle) and the
     * system classloader only as fallback. System-first ran JDBC's static init against a second log4j on
     * Fabric dev runs (sqlite-jdbc is also on the launch classpath there) and spammed StatusLogger traces.
     */
    public static Driver newSqliteDriver() throws ReflectiveOperationException {
        Class<?> cls;
        try {
            cls = DatabaseManager.class.getClassLoader().loadClass("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            cls = ClassLoader.getSystemClassLoader().loadClass("org.sqlite.JDBC");
        }
        return (Driver) cls.getDeclaredConstructor().newInstance();
    }

    public void connectToDatabase(MinecraftServer server) {
        Path worldPath = server.getWorldPath(LevelResource.ROOT);
        Path dbPath = worldPath.resolve(DATABASE_PATH);
        String url = "jdbc:sqlite:" + Path.of(String.valueOf(dbPath.toAbsolutePath()), FILE_NAME);
        try {
            DriverManager.registerDriver(new DriverShim(newSqliteDriver()));
        } catch (Exception e) {
            getLogger().error("Failed to register JDBC driver", e);
            return;
        }

        try {
            if (!Files.exists(dbPath.toAbsolutePath())) {
                Files.createDirectories(dbPath.toAbsolutePath());
            }
            // WAL + synchronous=NORMAL: one cheap fsync per commit instead of several; a power cut can
            // lose the last commits but never corrupts the file (same as DiagnosticsDatabase).
            java.util.Properties props = new java.util.Properties(); // sqlite-jdbc SQLiteConfig keys
            props.setProperty("journal_mode", "WAL");
            props.setProperty("synchronous", "NORMAL");
            connection = DriverManager.getConnection(url, props);
            connection.setAutoCommit(false);
        } catch (SQLException e) {
            getLogger().error("Failed to connect to database: " + e.getMessage());
            return;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        if (createDatabase(server)) {
            getLogger().info("Database connected: " + url);
        } else {
            getLogger().error("Database connected but table creation failed for: " + url);
        }
    }

    /** Max time {@link #close()} waits for queued DB jobs (ledger rows etc.) to finish. */
    public static final long CLOSE_DRAIN_TIMEOUT_SECONDS = 30L;

    /**
     * Stops accepting jobs, drains every queued job on the db-worker, then commits and
     * closes the connection. Draining first is what keeps ledger rows queued during
     * shutdown from failing with "database connection closed".
     */
    public void close() {
        // A held backup pause would block the worker for the whole drain timeout.
        endBackupPause();

        ExecutorService worker = getDatabaseThread();
        worker.shutdown();
        try {
            if (!worker.awaitTermination(CLOSE_DRAIN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                logError("DB worker did not drain within " + CLOSE_DRAIN_TIMEOUT_SECONDS
                        + "s at shutdown; dropping " + worker.shutdownNow().size() + " queued job(s)");
            }
        } catch (InterruptedException e) {
            worker.shutdownNow();
            Thread.currentThread().interrupt();
        }

        Connection c = getConnection();
        try {
            if (c != null && !c.isClosed()) {
                c.commit();
                c.close();
                if (BACKEND_INSTANCES != null) getLogger().debug("Database connection closed"); // unset: offline JUnit
            }
        } catch (SQLException e) {
            logError("Failed to close database connection: " + e.getMessage());
        }

        // Task #42 — release the backup safety-timer thread so the JVM can exit cleanly.
        pauseTimer.shutdown();
        try {
            if (!pauseTimer.awaitTermination(2, TimeUnit.SECONDS)) {
                pauseTimer.shutdownNow();
            }
        } catch (InterruptedException e) {
            pauseTimer.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    public ExecutorService getDatabaseThread() {
        return executor;
    }

    /** Jobs waiting on the db-worker, not counting the one running. */
    public int getQueuedJobCount() {
        return executor.getQueue().size();
    }

    public Connection getConnection() {
        return connection;
    }

    public boolean commitTransaction() {
        try {
            connection.commit();
            return true;
        } catch (SQLException e) {
            try {
                connection.rollback();
            } catch (SQLException re) {
                getLogger().error("Failed to rollback transaction: " + re.getMessage());
            }
            getLogger().error("Failed to commit transaction, rolled back: " + e.getMessage());
            return false;
        }
    }

    // ========================================================================
    // Task #42 (v2.0.7) — backup pause/resume/status/snapshot
    // ========================================================================

    /**
     * Blocks the {@code banksystem-db-worker} at the head of its queue so an
     * external process (e.g. a {@code tar} of the world directory) can copy
     * {@code banksystem.db} without racing an in-flight commit.
     * <p>
     * The returned future completes with {@code true} <em>after</em> the pause
     * task has actually started running on the worker — this is the ack primitive
     * a backup script can wait on to know the queue has drained. If a pause is
     * already active, the future completes with {@code false} immediately and
     * the worker state is unchanged.
     * <p>
     * A safety timer (see {@link #DEFAULT_PAUSE_SAFETY_TIMEOUT_MS}) auto-resumes
     * the worker if the operator forgets to call {@link #endBackupPause()},
     * warn-logging when it fires. The timer is scoped to <em>this</em> pause
     * session — a subsequent pause installs a fresh latch and any leftover
     * safety task for the previous session no-ops on its CAS attempt.
     */
    public CompletableFuture<Boolean> beginBackupPause() {
        CountDownLatch latch = new CountDownLatch(1);
        if (!currentPauseLatch.compareAndSet(null, latch)) {
            return CompletableFuture.completedFuture(false);
        }
        CompletableFuture<Boolean> ack = new CompletableFuture<>();
        getDatabaseThread().submit(() -> {
            // Belt-and-braces commit before the backup captures the file. Individual
            // write paths already commit as they go, but this ensures no pending
            // transaction is sitting in the rollback journal at snapshot time.
            try {
                Connection c = getConnection();
                if (c != null) c.commit();
            } catch (SQLException e) {
                logWarn("[BankSystem] commit before backup pause failed: " + e.getMessage());
            }
            checkpointWal("backup pause"); // a copied banksystem.db alone is then complete
            pauseStartMs.set(System.currentTimeMillis());
            // Distinctive log line -- external backup scripts can tail-grep for this
            // to know the worker has drained.
            logWarn("[BankSystem] db-worker paused for backup");
            ack.complete(true);
            try {
                latch.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            logWarn("[BankSystem] db-worker resumed");
        });
        // Safety timer -- if the operator forgets to resume, auto-release after
        // pauseSafetyTimeoutMs. Uses compareAndSet(latch, null) so that a resume
        // followed by a re-pause (installing a new latch) makes this task a no-op:
        // the reference identity check prevents releasing an unrelated session.
        currentSafetyFuture = pauseTimer.schedule(() -> {
            if (currentPauseLatch.compareAndSet(latch, null)) {
                logWarn("[BankSystem] Backup pause exceeded " + (pauseSafetyTimeoutMs / 1000L)
                        + "s -- auto-resuming to prevent softlock");
                latch.countDown();
            }
        }, pauseSafetyTimeoutMs, TimeUnit.MILLISECONDS);
        return ack;
    }

    /**
     * Releases the current pause. Returns {@code true} if a pause was active
     * (i.e. we transitioned {@link BackupState#PAUSED} -&gt; {@link BackupState#IDLE}),
     * {@code false} if no pause was in effect.
     */
    public boolean endBackupPause() {
        CountDownLatch latch = currentPauseLatch.getAndSet(null);
        if (latch == null) return false;
        ScheduledFuture<?> f = currentSafetyFuture;
        if (f != null) f.cancel(false);
        currentSafetyFuture = null;
        latch.countDown();
        return true;
    }

    /** @return the current backup state. Cheap; safe to call from any thread. */
    public BackupState getBackupState() {
        return currentPauseLatch.get() == null ? BackupState.IDLE : BackupState.PAUSED;
    }

    /** @return millis elapsed since the current pause started, or {@code 0} if idle. */
    public long getPausedForMs() {
        if (currentPauseLatch.get() == null) return 0L;
        return System.currentTimeMillis() - pauseStartMs.get();
    }

    /**
     * Overrides the pause safety-timeout for this instance. Intended for tests
     * that want to verify auto-resume without waiting 120 seconds. Production
     * callers should not touch this.
     */
    public void setPauseSafetyTimeoutMillis(long ms) {
        this.pauseSafetyTimeoutMs = ms;
    }

    /**
     * Writes a transactionally-consistent snapshot of the live DB to
     * {@code target} using SQLite's {@code VACUUM INTO} (driver-agnostic;
     * available in SQLite 3.27+). Runs on the DB worker thread so it is
     * serialized against writes and needs no pause.
     * <p>
     * The shared connection runs with {@code autoCommit=false}, so an implicit
     * transaction is open by the time we get here and SQLite refuses to VACUUM
     * inside one. Pending work is committed and the connection is taken out of
     * transaction mode for the copy, then restored. Because we hold the DB
     * worker thread, that pending work is our own queued writes -- committing
     * them means the snapshot includes everything written up to this call.
     * <p>
     * Parent directories are created if missing. The target path is
     * interpolated into a SQL literal after doubling single-quotes
     * ({@code '} -&gt; {@code ''}).
     */
    public CompletableFuture<Boolean> snapshotTo(Path target) {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        getDatabaseThread().submit(() -> {
            try {
                Path abs = target.toAbsolutePath();
                Path parent = abs.getParent();
                if (parent != null && !Files.exists(parent)) {
                    Files.createDirectories(parent);
                }
                Connection c = getConnection();
                if (c == null) {
                    logError("[BankSystem] snapshot aborted: connection is null");
                    result.complete(false);
                    return;
                }
                vacuumInto(c, abs);
                logInfo("Snapshot written to " + abs);
                result.complete(true);
            } catch (SQLException | IOException e) {
                logError("[BankSystem] snapshot to " + target + " failed: " + e.getMessage());
                result.complete(false);
            } catch (RuntimeException e) {
                logError("[BankSystem] snapshot to " + target + " threw: " + e.getMessage());
                result.complete(false);
            }
        });
        return result;
    }

    /** Writes the WAL back into banksystem.db (call on the db worker; commits pending work first). */
    private void checkpointWal(String why) {
        Connection c = getConnection();
        if (c == null) return;
        try {
            c.commit();
            c.setAutoCommit(true); // the checkpoint must run outside a transaction
            try (Statement st = c.createStatement()) {
                st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
            } finally {
                c.setAutoCommit(false);
            }
        } catch (SQLException e) {
            logWarn("[BankSystem] WAL checkpoint (" + why + ") failed: " + e.getMessage());
        }
    }

    /**
     * Writes a consistent copy of {@code c}'s database to {@code target} with {@code VACUUM INTO}.
     * Call it on the thread that owns {@code c}. A connection with auto-commit off has its pending
     * work committed first (SQLite refuses VACUUM inside a transaction) and gets auto-commit off back
     * afterwards. The target must not exist yet; single quotes in the path are doubled.
     */
    public static void vacuumInto(Connection c, Path target) throws SQLException {
        String escaped = target.toAbsolutePath().toString().replace("'", "''");
        boolean wasInTransaction = !c.getAutoCommit();
        if (wasInTransaction) {
            c.commit();
            c.setAutoCommit(true);
        }
        try (Statement stmt = c.createStatement()) {
            stmt.execute("VACUUM INTO '" + escaped + "'");
        } finally {
            if (wasInTransaction) c.setAutoCommit(false);
        }
    }

    // ========================================================================
    // Log helpers
    // ========================================================================

    private static BankSystemLogger getLogger() {
        return BACKEND_INSTANCES.LOGGER;
    }

    /** Null-safe wrappers for logs emitted from paths that may run without
     *  {@link BankSystemModBackend#INSTANCES} being wired (unit tests). */
    private static void logInfo(String msg) {
        if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.LOGGER != null) {
            BACKEND_INSTANCES.LOGGER.info(msg);
        }
    }
    private static void logWarn(String msg) {
        if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.LOGGER != null) {
            BACKEND_INSTANCES.LOGGER.warn(msg);
        }
    }
    private static void logError(String msg) {
        if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.LOGGER != null) {
            BACKEND_INSTANCES.LOGGER.error(msg);
        }
    }
}
