package net.kroia.banksystem.testing;

import net.kroia.testkit.TestRegistry;
import net.kroia.banksystem.testing.tests.AdminFlagSyncTests;
import net.kroia.banksystem.testing.tests.ArithmeticTests;
import net.kroia.banksystem.testing.tests.AsyncForwardingTests;
import net.kroia.banksystem.testing.tests.AsyncMethodAuditTests;
import net.kroia.banksystem.testing.tests.BackupCommandTests;
import net.kroia.banksystem.testing.tests.BankAccountTests;
import net.kroia.banksystem.testing.tests.AccountReadAccessTests;
import net.kroia.banksystem.testing.tests.BalanceHistoryTests;
import net.kroia.banksystem.testing.tests.BankChangeStreamPublishTests;
import net.kroia.banksystem.testing.tests.CompanyFounderInvariantTests;
import net.kroia.banksystem.testing.tests.CompanyManagerTests;
import net.kroia.banksystem.testing.tests.BankCraftingMatcherTests;
import net.kroia.banksystem.testing.tests.BankManagerTests;
import net.kroia.banksystem.testing.tests.BankPermissionTests;
import net.kroia.banksystem.testing.tests.ConverterCacheTests;
import net.kroia.banksystem.testing.tests.DatabaseTests;
import net.kroia.banksystem.testing.tests.DepositGateTests;
import net.kroia.banksystem.testing.tests.MoneyDenominationOptimizerTests;
import net.kroia.banksystem.testing.tests.ExampleTests;
import net.kroia.banksystem.testing.tests.ExternalCurrencyBindingTests;
import net.kroia.banksystem.testing.tests.ItemIDCounterTests;
import net.kroia.banksystem.testing.tests.ItemIDFormatAndRepairTests;
import net.kroia.banksystem.testing.tests.ItemIDIdentityTests;
import net.kroia.banksystem.testing.tests.ItemIDMergeGuardTests;
import net.kroia.banksystem.testing.tests.ItemIDSlaveDelegationTests;
import net.kroia.banksystem.testing.tests.LifecycleTests;
import net.kroia.banksystem.testing.tests.ModSettingsTests;
import net.kroia.banksystem.testing.tests.MultiServerSecurityTests;
import net.kroia.banksystem.testing.tests.NetworkingValidationTests;
import net.kroia.banksystem.testing.tests.NumismaticsAdapterTests;
import net.kroia.banksystem.testing.tests.LightmansCurrencyAdapterTests;
import net.kroia.banksystem.testing.tests.SerializationTests;
import net.kroia.banksystem.testing.tests.ServerBankTests;
import net.kroia.banksystem.testing.tests.WithdrawMergeTests;

public class BankSystemTestRegistration {

    private static boolean registered = false;

    public static void register() {
        if (registered) return;
        registered = true;

        TestRegistry.register(new ExampleTests());
        TestRegistry.register(new BankPermissionTests());
        TestRegistry.register(new ArithmeticTests());
        TestRegistry.register(new ServerBankTests());
        TestRegistry.register(new AsyncMethodAuditTests());
        TestRegistry.register(new BankAccountTests());
        TestRegistry.register(new BankManagerTests());
        TestRegistry.register(new AsyncForwardingTests());
        TestRegistry.register(new NetworkingValidationTests());
        TestRegistry.register(new MultiServerSecurityTests());
        // Task #103 — account-data read gate
        TestRegistry.register(new AccountReadAccessTests());
        // Task #107 — admin flag / LuckPerms sync decisions
        TestRegistry.register(new AdminFlagSyncTests());
        TestRegistry.register(new SerializationTests());
        TestRegistry.register(new LifecycleTests());
        TestRegistry.register(new DatabaseTests());
        // Task #41 (v2.0.7) — sample-on-change dedup + tiered retention
        TestRegistry.register(new BalanceHistoryTests());
        // Task #42 (v2.0.7) — /banksystem backup pause|resume|status|snapshot
        TestRegistry.register(new BackupCommandTests());
        TestRegistry.register(new ItemIDIdentityTests());
        TestRegistry.register(new ItemIDMergeGuardTests());
        TestRegistry.register(new ItemIDSlaveDelegationTests());
        TestRegistry.register(new net.kroia.banksystem.testing.tests.ItemIDRegistrationRetryTests()); // Task #156
        TestRegistry.register(new net.kroia.banksystem.testing.tests.ItemIDUnchangedSetMergeTests()); // Task #157
        TestRegistry.register(new net.kroia.banksystem.testing.tests.ItemIDMissingModTests()); // BS-194/195
        TestRegistry.register(new net.kroia.banksystem.testing.tests.ItemDisplayNameTests());
        TestRegistry.register(new net.kroia.banksystem.testing.tests.ItemIDMissingNamespaceTests()); // BS-195, offline
        TestRegistry.register(new ItemIDCounterTests());
        TestRegistry.register(new net.kroia.banksystem.testing.tests.ItemIDRequestTests()); // BS-370
        TestRegistry.register(new ItemIDFormatAndRepairTests());
        TestRegistry.register(new DepositGateTests());
        TestRegistry.register(new WithdrawMergeTests());
        TestRegistry.register(new BankCraftingMatcherTests());
        TestRegistry.register(new ModSettingsTests());
        TestRegistry.register(new net.kroia.banksystem.testing.tests.PaymentStoreTests()); // BS-329 P1
        TestRegistry.register(new net.kroia.banksystem.testing.tests.CardTests()); // BS-330 C1
        TestRegistry.register(new net.kroia.banksystem.testing.tests.PaymentServiceTests()); // BS-329 P2
        TestRegistry.register(new net.kroia.banksystem.testing.tests.PaymentRequestTests()); // BS-329 P3
        TestRegistry.register(new net.kroia.banksystem.testing.tests.CardServiceTests()); // BS-330 C2
        TestRegistry.register(new net.kroia.banksystem.testing.tests.ShopCounterTests()); // BS-330 C5
        TestRegistry.register(new ExternalCurrencyBindingTests());
        TestRegistry.register(new NumismaticsAdapterTests());
        TestRegistry.register(new net.kroia.banksystem.testing.tests.VineryWineStageTests()); // BS-358
        TestRegistry.register(new LightmansCurrencyAdapterTests());
        TestRegistry.register(new BankChangeStreamPublishTests());
        // Task #39 (v2.0.7) — ATM Money Converter tab
        TestRegistry.register(new MoneyDenominationOptimizerTests());
        TestRegistry.register(new ConverterCacheTests());
        // Task #43 (v2.1.0) — Company feature Phase 1 (POJO + manager + founder invariant).
        TestRegistry.register(new CompanyManagerTests(false));
        TestRegistry.register(new CompanyManagerTests(true)); // BS-205, SLAVE_ONLY
        TestRegistry.register(new CompanyFounderInvariantTests());
        // Task #43g (v2.1.0) — slave-side ARRS forwarding for /company subcommands.
        TestRegistry.register(new net.kroia.banksystem.testing.tests.CompanyArrsRoundTripTests());
        // Task #45a (v2.1.0) — payout ARRS wire-contract coverage.
        TestRegistry.register(new net.kroia.banksystem.testing.tests.PayoutArrsRoundTripTests());
        // Task #44 (v2.1.0) — SQLite Transaction Ledger round-trip + read API.
        TestRegistry.register(new net.kroia.banksystem.testing.tests.TransactionLogManagerTests());
        TestRegistry.register(new net.kroia.banksystem.testing.tests.TransactionLedgerTests());
        TestRegistry.register(new net.kroia.banksystem.testing.tests.LedgerCompletenessTests()); // BS-254
        TestRegistry.register(new net.kroia.banksystem.testing.tests.AuditExportTests()); // BS-255
        TestRegistry.register(new net.kroia.banksystem.testing.tests.AdminAuditTests(false)); // Task #110
        TestRegistry.register(new net.kroia.banksystem.testing.tests.AdminAuditTests(true)); // BS-209, SLAVE_ONLY
        TestRegistry.register(new net.kroia.banksystem.testing.tests.SuspicionFlagTests()); // Tasks #111/#114/#115
        TestRegistry.register(new net.kroia.banksystem.testing.tests.AuditDigestTests()); // Tasks #112/#113/#116
        TestRegistry.register(new net.kroia.banksystem.testing.tests.DiscordFeedTests()); // Task #119
        TestRegistry.register(new net.kroia.banksystem.testing.tests.DocsDiscordPostsSuite()); // BS-288: docs picture, on demand
        TestRegistry.register(new net.kroia.banksystem.testing.tests.DiagnosticsDatabaseTests()); // Task #123
        TestRegistry.register(new net.kroia.banksystem.testing.tests.DiagnosticsWalTests()); // Task #164, offline
        TestRegistry.register(new net.kroia.banksystem.testing.tests.DataMigrationTests()); // BS-274, offline
        TestRegistry.register(new net.kroia.banksystem.testing.tests.NoteFlowLogTests()); // Task #124, BOTH
        TestRegistry.register(new net.kroia.banksystem.testing.tests.TransferJournalTests(true)); // Task #124, SLAVE_ONLY
        TestRegistry.register(new net.kroia.banksystem.testing.tests.TransferJournalTests(false)); // Task #124, MASTER_ONLY
        TestRegistry.register(new net.kroia.banksystem.testing.tests.TransferStatusTests()); // Task #126, offline
        TestRegistry.register(new net.kroia.banksystem.testing.tests.TransferStatusRetryTests()); // Task #158, offline
        TestRegistry.register(new net.kroia.banksystem.testing.tests.AsyncTransferIdTests()); // Task #162, MASTER_ONLY
        TestRegistry.register(new net.kroia.banksystem.testing.tests.WithdrawOutcomeTests()); // Task #160, offline
        TestRegistry.register(new net.kroia.banksystem.testing.tests.LookupBackoffTests()); // Task #167, offline
        TestRegistry.register(new net.kroia.banksystem.testing.tests.SlaveMasterDownTests()); // Task #174, SLAVE_ONLY
        TestRegistry.register(new net.kroia.banksystem.testing.tests.FixtureStepsTests()); // BS-269, SLAVE_ONLY, opt-in
        // SM T-236 audit join: rows left in the live ledger / journal (autotest only)
        TestRegistry.register(new net.kroia.banksystem.testing.tests.AuditJoinRowsTests(false)); // MASTER_ONLY
        TestRegistry.register(new net.kroia.banksystem.testing.tests.AuditJoinRowsTests(true)); // SLAVE_ONLY
        // Task #45 (v2.1.0) — recurring payouts (schedule mutation, NBT roundtrip, cascade-strip).
        TestRegistry.register(new net.kroia.banksystem.testing.tests.PayoutManagerTests());
        TestRegistry.register(new net.kroia.banksystem.testing.tests.ShareSymbolStoreTests()); // BS-294
        TestRegistry.register(new net.kroia.banksystem.testing.tests.ShareVisualsMigrationTests()); // BS-328
        TestRegistry.register(new net.kroia.banksystem.testing.tests.ShareLayeredLookTests()); // BS-328
        TestRegistry.register(new net.kroia.banksystem.testing.tests.ShareLookEditorGuiTests()); // BS-328
        // Task #48 (v2.1.0) — share ItemID volatility guard (distinct companies, distinct ItemIDs).
        TestRegistry.register(new net.kroia.banksystem.testing.tests.CompanyShareItemIDTests());
        // Task #51 (v2.1.0) — CompanyManagementScreen construct-smoke (client-only; skips on servers).
        TestRegistry.register(new net.kroia.banksystem.testing.tests.CompanyManagementScreenSmokeTests());
        // Task #54 (v2.1.0) — slave-side company visual mirror + LIST_ALL_COMPANY_VISUALS ARRS.
        TestRegistry.register(new net.kroia.banksystem.testing.tests.SlaveCompanyMirrorTests());
        // Task #55 (v2.1.1) — persistence dirty-flag contract (timer-gated save safety).
        TestRegistry.register(new net.kroia.banksystem.testing.tests.SaveDirtyFlagTests());
        TestRegistry.register(new net.kroia.banksystem.testing.tests.CompatItemIDsRecoveryTests()); // Issue #60
        TestRegistry.register(new net.kroia.banksystem.testing.tests.UnreadableSaveTests()); // BS-378
        TestRegistry.register(new net.kroia.banksystem.testing.tests.TerminalInventoryLoadTests()); // Issue #81
        TestRegistry.register(new net.kroia.banksystem.testing.tests.UploadRestoreTests()); // Issue #82
        TestRegistry.register(new net.kroia.banksystem.testing.tests.DownloadLockFailureTests()); // Issue #87
        TestRegistry.register(new net.kroia.banksystem.testing.tests.CompanyReadAsyncTests()); // Issue #93
        TestRegistry.register(new net.kroia.banksystem.testing.tests.PortCheckTests()); // BS-210
        TestRegistry.register(new net.kroia.banksystem.testing.tests.StartupRefusalContributorTests()); // BS-327
        TestRegistry.register(new net.kroia.banksystem.testing.tests.UploadHopperWorldTests()); // TK-5 (scenario side)
        TestRegistry.register(new net.kroia.banksystem.testing.tests.UxTextTests()); // BS-389, offline
        if (net.kroia.banksystem.integration.computercraft.ComputerCraftBuild.INCLUDED)
            TestRegistry.register(new net.kroia.banksystem.testing.tests.BankInterfaceTests()); // BS-300 (MASTER_ONLY)
        if (net.kroia.banksystem.integration.computercraft.ComputerCraftBuild.INCLUDED)
            registerByName("net.kroia.banksystem.testing.tests.BankCcPeripheralTests"); // BS-323 (src/cc; needs CC: Tweaked)
        TestRegistry.register(new net.kroia.banksystem.testing.tests.BankDisplayLuaTests()); // BS-319 (MASTER_ONLY, plain classes)
        TestRegistry.register(new net.kroia.banksystem.testing.tests.DisplayDrawingBenchmark()); // BS-319 (on demand)
        // TK-3/TK-4 GUI suite: registered by DevBootstrap on the client only (no loader in the offline JUnit run)
        // Task #108 — admin flag sync against a real LuckPerms, then "LuckPerms removed" phase 1/2.
        // Last: the removed-suite's phase 1 leaves the sync setting on (autotest runs only).
        TestRegistry.register(new net.kroia.banksystem.testing.tests.AdminFlagSyncLuckPermsTests());
        TestRegistry.register(new net.kroia.banksystem.testing.tests.BankSystemLuckPermsRemovedTests());
    }

    /** Registers a suite that exists only in the CC source set (src/cc); by name so the nocc build still compiles. */
    private static void registerByName(String className) {
        try {
            TestRegistry.register((net.kroia.testkit.TestSuite) Class.forName(className).getDeclaredConstructor().newInstance());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot register " + className, e);
        } catch (LinkageError e) {
            // CC: Tweaked is compileOnly: absent in the offline JUnit run, so the suite is skipped there.
        }
    }
}
