package net.kroia.banksystem.testing;

import dev.architectury.event.events.common.CommandRegistrationEvent;
import dev.architectury.event.events.common.LifecycleEvent;
import dev.architectury.event.events.common.TickEvent;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.modutilities.networking.client_server.arrs.AsynchronousRequestResponseSystem;
import net.kroia.testkit.autotest.AutoTest;
import net.kroia.testkit.TestCommandRegistration;
import net.kroia.testkit.TestRegistry;

/**
 * The only way release code reaches dev-only code (unit tests, test commands).
 * <p>
 * Release builds ({@code enable_dev_features=false} in gradle.properties) do not compile the
 * {@code testing} package at all, so this class does not exist there. {@link BankSystemMod}
 * detects it and {@code BankSystemModBackend} loads it reflectively, which keeps release code
 * compiling without it.
 */
public final class DevBootstrap {
    private DevBootstrap() {}

    /**
     * Set by the matrix's {@code *-trusted} and {@code slave2} cells: the slave ID(s) this master trusts before any
     * test runs, comma-separated.
     */
    private static final String TRUSTED_SLAVE = System.getProperty("modutilities.autotest.trustedSlave");
    private static boolean trustApplied;

    /** Called once from {@code BankSystemModBackend} during mod setup when dev features are enabled. */
    public static void init() {
        AsynchronousRequestResponseSystem.register(LedgerByRefRequest.INSTANCE); // Task #177: test-only master ledger read
        AsynchronousRequestResponseSystem.register(TransfersGuiFixtureRequest.INSTANCE); // BS-329 P4: GUI test fixture
        AsynchronousRequestResponseSystem.register(CardStamperGuiFixtureRequest.INSTANCE); // BS-330 C3: GUI test fixture
        AsynchronousRequestResponseSystem.register(CardScreensGuiFixtureRequest.INSTANCE); // BS-330 C4: GUI test fixture
        AsynchronousRequestResponseSystem.register(ShopCounterGuiFixtureRequest.INSTANCE); // BS-330 C6: GUI test fixture
        AsynchronousRequestResponseSystem.register(ShareSymbolFixtureRequest.INSTANCE); // BS-328: symbol sync test
        AsynchronousRequestResponseSystem.register(AdminFlagTestRequest.INSTANCE); // BS-209: test-only admin flag from a trusted slave
        AsynchronousRequestResponseSystem.register(net.kroia.banksystem.testing.fixture.FixtureStepRequest.INSTANCE); // BS-269: fixture master steps
        if (TestRegistry.ENABLE_TESTS) {
            BankSystemTestRegistration.register();
            // TK-3/TK-4: GUI suite on the client only, so a dedicated server never loads its client classes
            if (dev.architectury.platform.Platform.getEnvironment() == dev.architectury.utils.Env.CLIENT) {
                TestRegistry.register(new net.kroia.banksystem.testing.tests.AccountSelectionGuiTests());
                TestRegistry.register(new net.kroia.banksystem.testing.tests.PayoutEditGuiTests()); // BS-293
                TestRegistry.register(new net.kroia.banksystem.testing.tests.SmallScreenGuiTests()); // BS-390
                TestRegistry.register(new net.kroia.banksystem.testing.tests.TransfersGuiTests()); // BS-329 P4
                TestRegistry.register(new net.kroia.banksystem.testing.tests.CardStamperGuiTests()); // BS-330 C3
                TestRegistry.register(new net.kroia.banksystem.testing.tests.CardScreensGuiTests()); // BS-330 C4
                TestRegistry.register(new net.kroia.banksystem.testing.tests.ShopCounterGuiTests()); // BS-330 C6
                TestRegistry.register(new net.kroia.banksystem.testing.tests.InterfaceSettingsGuiTests()); // BS-318
                TestRegistry.register(new net.kroia.banksystem.testing.tests.BankDisplayDrawingGuiTests()); // BS-319
                TestRegistry.register(new net.kroia.banksystem.testing.tests.UxScreensGuiTests()); // BS-389
                TestRegistry.register(new net.kroia.banksystem.testing.tests.AtmBlockGuiTests()); // BS-402
                TestRegistry.register(new net.kroia.banksystem.testing.tests.UxSettingsGuiTests()); // BS-389
                TestRegistry.register(new net.kroia.banksystem.testing.tests.DisplayDrawingClientBenchmark()); // BS-319 (on demand)
                // BS-288/BS-291: docs screenshots, on demand (--only banksystem/bs_docs_shots)
                TestRegistry.register(new net.kroia.banksystem.testing.tests.DocsScreenshotSuite());
                TestRegistry.register(new net.kroia.banksystem.testing.tests.DocsWorldShotsSuite());
                TestRegistry.register(new net.kroia.banksystem.testing.tests.DocsCurrencyShotsSuite()); // needs Numismatics
            }
        }
        CommandRegistrationEvent.EVENT.register((dispatcher, registryAccess, environment) ->
                TestCommandRegistration.register(dispatcher, "banksystem", "BankSystem", "banksystem",
                        BankSystemMod.getAPI().isSlave()));
        if (AutoTest.isEnabled() && TRUSTED_SLAVE != null) {
            // First server tick, not SERVER_STARTED: onServerStart (also SERVER_STARTED) creates the manager and
            // loads the world's trust set, and listener order between loaders is not fixed. Any tick is still long
            // before a test: AutoTest starts the suites only after link + player + 40 settle ticks, on either side.
            TickEvent.SERVER_POST.register(server -> trustAutotestSlave());
            LifecycleEvent.SERVER_STOPPING.register(server -> trustApplied = false);
        }
    }

    private static void trustAutotestSlave() {
        if (trustApplied) return;
        BankSystemModBackend.Instances instances = BankSystemModBackend.getInstances_forTesting();
        if (instances.SERVER_BANK_MANAGER == null) return;
        trustApplied = true;
        if (BankSystemMod.getAPI().isSlave()) return;
        for (String id : TRUSTED_SLAVE.split(",")) {
            id = id.trim();
            if (id.isEmpty()) continue;
            instances.SERVER_BANK_MANAGER.getSync().trustSlaveServer(id);
            instances.LOGGER.info("[AutoTest] master trusts slave '" + id + "' (modutilities.autotest.trustedSlave)");
        }
    }
}
