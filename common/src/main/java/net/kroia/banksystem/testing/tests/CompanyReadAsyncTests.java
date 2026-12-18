package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.banking.company.AsyncCompanyManager;
import net.kroia.banksystem.data.DatabaseManager;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Issue #93 — company history/stats reads complete from the DB future instead of blocking the
 * calling (master) thread while the DB worker is busy.
 * <p>
 * <b>Server type:</b> MASTER_ONLY (DATABASE category). Holds the DB worker for a few seconds.
 */
public class CompanyReadAsyncTests extends TestSuite {

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.DATABASE;
    }

    @Override
    public void registerTests() {
        addTest("history_read_does_not_block_on_busy_db", this::historyDoesNotBlock);
        addTest("main_db_uses_wal", this::mainDbUsesWal);
    }

    /** banksystem.db runs in WAL + synchronous=NORMAL (1), so a commit costs one cheap fsync. */
    private TestResult mainDbUsesWal() {
        DatabaseManager db = BankSystemModBackend.getDatabaseManager();
        if (db == null) return fail("no DatabaseManager");
        try {
            String[] r = db.getDatabaseThread().submit(() -> {
                try (java.sql.Statement st = db.getConnection().createStatement()) {
                    java.sql.ResultSet j = st.executeQuery("PRAGMA journal_mode");
                    String mode = j.next() ? j.getString(1) : "";
                    java.sql.ResultSet y = st.executeQuery("PRAGMA synchronous");
                    return new String[]{mode, y.next() ? y.getString(1) : ""};
                }
            }).get(10, TimeUnit.SECONDS);
            TestResult m = assertEquals("journal_mode", "wal", r[0].toLowerCase());
            if (!m.passed()) return m;
            return assertEquals("synchronous", "1", r[1]);
        } catch (Exception e) {
            return fail("pragma read threw: " + e);
        }
    }

    private TestResult historyDoesNotBlock() {
        DatabaseManager db = BankSystemModBackend.getDatabaseManager();
        if (db == null) return fail("no DatabaseManager");
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch workerHeld = new CountDownLatch(1);
        try {
            db.getDatabaseThread().submit(() -> {
                workerHeld.countDown();
                try { release.await(30, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            });
            if (!workerHeld.await(10, TimeUnit.SECONDS)) return fail("DB worker never picked up the hold task");

            AsyncCompanyManager.InputData in = AsyncCompanyManager.InputData.of(AsyncCompanyManager.FunctionType.GET_HISTORY,
                    new AsyncCompanyManager.GetHistoryInput(-93L, 1));
            // Run the handler on a helper thread: with a blocking .get() it would hang until release.
            CompletableFuture<CompletableFuture<AsyncCompanyManager.OutputData>> call = CompletableFuture.supplyAsync(
                    () -> AsyncCompanyManager.Request.instance.handleOnMasterServer(in, "", null));
            CompletableFuture<AsyncCompanyManager.OutputData> reply;
            try {
                reply = call.get(2, TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                return fail("GET_HISTORY handler blocked while the DB worker was busy");
            }
            if (reply.isDone()) return fail("reply completed before the DB worker ran the query");

            release.countDown();
            AsyncCompanyManager.OutputData out = reply.get(10, TimeUnit.SECONDS);
            AsyncCompanyManager.GetHistoryOutput h = out.decodeResult();
            if (h == null || !h.rows().isEmpty()) return fail("unexpected history rows for an unknown schedule");
            return pass("GET_HISTORY returned at once and completed from the DB future.");
        } catch (Exception e) {
            return fail("exception: " + e);
        } finally {
            release.countDown();
        }
    }
}
