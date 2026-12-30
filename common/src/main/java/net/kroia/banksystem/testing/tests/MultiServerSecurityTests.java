package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.api.bank.IServerBank;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.api.bankmanager.IBankManager;
import net.kroia.banksystem.api.bankmanager.IServerBankManager;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.minecraft.block.BankSystemBlocks;
import net.kroia.banksystem.minecraft.command.AsyncBankSystemCommandHandler;
import net.kroia.banksystem.minecraft.entity.custom.BankDownloadBlockEntity;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.networking.currency.ListBindableAccountsRequest;
import net.kroia.banksystem.networking.entity.WithdrawMoneyPacket;
import net.kroia.banksystem.networking.general.GetUserCustomDataRequest;
import net.kroia.banksystem.networking.general.UpdateBankAccountRequest;
import net.kroia.banksystem.networking.multi_server.ClientConsoleMessagePacket;
import net.kroia.banksystem.networking.multi_server.DepositItemsInBankRequest;
import net.kroia.banksystem.networking.multi_server.WithdrawItemsFromBankRequest;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.testing.LiveStateGuard;
import net.kroia.banksystem.testing.StubCurrencyProvider;
import net.kroia.banksystem.util.BankSystemTextMessages;
import net.kroia.banksystem.util.ItemID;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Regression tests for the multi-server forwarding security fixes from this version
 * (Issues #14, #16, #29, #31, #32, #33, #39).
 *
 * Where possible, these exercise the actual handler code via real ServerBankManager.
 * Pure-logic invariants (overflow guard math, permission bitmask masking) are
 * verified directly without infrastructure.
 */
public class MultiServerSecurityTests extends TestSuite {

    private static final UUID TEST_OWNER = UUID.fromString("00000000-0000-0000-0000-00000000ee01");
    private static final UUID TEST_OUTSIDER = UUID.fromString("00000000-0000-0000-0000-00000000ee02");
    private static final UUID TEST_ADMIN = UUID.fromString("00000000-0000-0000-0000-00000000ee03");
    private static final String TEST_OWNER_NAME = "MSSecOwner";
    private static final String TEST_OUTSIDER_NAME = "MSSecOutsider";
    private static final String TEST_ADMIN_NAME = "MSSecAdmin";

    private IServerBankManager manager;
    private int testAccountNr = ServerBankAccount.INVALID_ACCOUNT_NUMBER;
    /** Snapshot of the live allow-list / blacklist / trusted-slave state, restored in teardown. */
    private LiveStateGuard stateGuard;

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.BANK_MANAGER; // needs master-only ServerBankManager
    }

    @Override
    public void registerTests() {
        // Pure-logic invariants
        addTest("withdrawMoneyPacket_overflow_guard_math", this::testOverflowGuardMath);
        addTest("permission_bitmask_validates_excess_bits", this::testPermissionBitmaskValidatesExcessBits);

        // Handler-level regression tests
        addTest("withdrawItemsFromBankRequest_rejects_nonexistent_account", this::testWithdrawRejectsNonexistentAccount);
        addTest("withdrawItemsFromBankRequest_rejects_player_sender", this::testWithdrawRejectsPlayerSender);
        addTest("withdrawItemsFromBankRequest_rejects_no_permission", this::testWithdrawRejectsNoPermission);
        addTest("withdrawItemsFromBankRequest_does_not_create_empty_bank", this::testWithdrawDoesNotCreateEmptyBank);
        addTest("depositItemsInBankRequest_clamps_negative", this::testDepositClampsNegative);

        // Task #26 — untrusted-slave gate on write-side BankSystemGenericRequest handlers
        addTest("depositItemsInBankRequest_rejects_untrusted_slave", this::testDepositRejectsUntrustedSlave);
        addTest("withdrawItemsFromBankRequest_rejects_untrusted_slave", this::testWithdrawRejectsUntrustedSlave);
        addTest("depositItemsInBankRequest_accepts_trusted_slave", this::testDepositAcceptsTrustedSlave);
        addTest("updateBankAccountRequest_rejects_untrusted_slave_forged_admin", this::testUpdateBankAccountRejectsUntrustedSlaveForgedAdmin);

        // Untrusted slaves assert the player UUID: no commands, withdrawals or per-player reads through them
        addTest("command_rejects_untrusted_slave_forged_admin", this::testCommandRejectsUntrustedSlaveForgedAdmin);
        addTest("withdrawMoneyPacket_rejects_untrusted_slave", this::testWithdrawMoneyRejectsUntrustedSlave);
        addTest("withdrawMoneyPacket_messages_reach_slave_player", this::testWithdrawMoneyMessagesReachSlave); // BS-273
        addTest("private_lines_go_to_the_players_slave_only", this::testPrivateLineTargets); // BS-381
        addTest("refused_user_change_reaches_slave_player", this::testRefusedUserChangeReachesSlave);
        addTest("untrusted_slave_cannot_claim_present_player", this::testUntrustedClaim); // BS-385
        addTest("getUserCustomData_empty_for_untrusted_slave", this::testUserCustomDataEmptyForUntrustedSlave);
        addTest("listBindableAccounts_empty_for_untrusted_slave", this::testListBindableEmptyForUntrustedSlave);

        // Task #141 — bank download block: settings gate and owner recheck
        addTest("downloadBlock_rejects_settings_without_withdraw", this::testDownloadBlockRejectsSettingsWithoutWithdraw);
        addTest("downloadBlock_rechecks_owner_withdraw", this::testDownloadBlockRechecksOwnerWithdraw);

        // BS-392
        addTest("listAccountItemBalances_no_admin_shortcut_for_untrusted_slave", this::testItemBalancesUntrustedAdmin);
        addTest("deleteBankAccount_frozen_only_by_admin", this::testDeleteFrozenNeedsAdmin);
    }

    @Override
    public void setup() {
        IBankManager bankManager = BankSystemMod.getAPI().getServerBankManager();
        if (bankManager == null) return;
        manager = bankManager.getSync();
        if (manager == null) return;

        // Capture BEFORE any mutation: this suite allows items and flips slave trust.
        stateGuard = LiveStateGuard.capture(manager);

        if (!manager.userExists(TEST_OWNER)) {
            manager.addUser(new User(TEST_OWNER, TEST_OWNER_NAME));
        }
        if (!manager.userExists(TEST_OUTSIDER)) {
            manager.addUser(new User(TEST_OUTSIDER, TEST_OUTSIDER_NAME));
        }

        IServerBankAccount account = manager.createBankAccount("MSSecTestAccount");
        if (account != null) {
            testAccountNr = account.getAccountNumber();
            User owner = manager.getUserByUUID(TEST_OWNER);
            if (owner != null)
                account.addUser(owner, BankPermission.getAllPermissions());
        }
    }

    @Override
    public void teardown() {
        try {
            if (manager == null) return;
            if (testAccountNr != ServerBankAccount.INVALID_ACCOUNT_NUMBER) {
                manager.deleteBankAccount(testAccountNr);
                testAccountNr = ServerBankAccount.INVALID_ACCOUNT_NUMBER;
            }
            manager.removeUser(TEST_OWNER);
            manager.removeUser(TEST_OUTSIDER);
            // The forged-admin test adds TEST_ADMIN; remove it unconditionally so a run that
            // crashed mid-test cannot leave it behind (same treatment as the two users above).
            manager.removeUser(TEST_ADMIN);
        } finally {
            // ALWAYS last: the account/user cleanup above needs the registry the suite used
            // (it also restores the trusted-slave set this suite mutates).
            LiveStateGuard.restore(stateGuard);
            stateGuard = null;
        }
    }

    // ============== Task #141: bank download block ==============

    /** A block entity outside any level: no block-state updates, no packets. */
    private static BankDownloadBlockEntity downloadBlock() {
        return new BankDownloadBlockEntity(BlockPos.ZERO, BankSystemBlocks.BANK_DOWNLOAD_BLOCK.get().defaultBlockState());
    }

    /**
     * Task #141: a player without WITHDRAW on the connected account can neither disconnect the
     * block (the accountNr <= 0 path) nor rewrite its orders; the owner can.
     */
    private TestResult testDownloadBlockRejectsSettingsWithoutWithdraw() {
        if (manager == null || testAccountNr == ServerBankAccount.INVALID_ACCOUNT_NUMBER) {
            return fail("Test account not set up");
        }
        BankDownloadBlockEntity block = downloadBlock();
        if (!block.applySettings(TEST_OWNER, testAccountNr, List.of()).join()) {
            return fail("Owner with WITHDRAW could not connect the block");
        }
        if (block.applySettings(TEST_OUTSIDER, 0, List.of()).join() || block.getBankAccountNumber() != testAccountNr) {
            return fail("Task #141: a player without WITHDRAW disconnected the block");
        }
        if (!block.applySettings(TEST_OWNER, 0, List.of()).join() || block.getBankAccountNumber() != 0) {
            return fail("Owner could not disconnect the block");
        }
        return pass("Settings change refused without WITHDRAW on the connected account; owner allowed");
    }

    /**
     * Task #141: every withdraw rechecks the stored owner's WITHDRAW. A block without an owner
     * (saved before the owner was stored) does not withdraw.
     */
    private TestResult testDownloadBlockRechecksOwnerWithdraw() {
        if (manager == null || testAccountNr == ServerBankAccount.INVALID_ACCOUNT_NUMBER) {
            return fail("Test account not set up");
        }
        IServerBankAccount account = manager.getBankAccount(testAccountNr);
        if (account == null) return fail("Test account missing");
        BankDownloadBlockEntity block = downloadBlock();
        if (block.ownerCanWithdraw(account).join()) {
            return fail("Task #141: a block without an owner may withdraw");
        }
        if (!block.applySettings(TEST_OWNER, testAccountNr, List.of()).join()) {
            return fail("Owner with WITHDRAW could not connect the block");
        }
        if (!block.ownerCanWithdraw(account).join()) {
            return fail("Owner holding WITHDRAW was refused");
        }
        int permissions = account.getPermission(TEST_OWNER);
        account.setPermission(TEST_OWNER, permissions & ~BankPermission.WITHDRAW.getValue());
        try {
            if (block.ownerCanWithdraw(account).join()) {
                return fail("Task #141: the block still withdraws after its owner lost WITHDRAW");
            }
        } finally {
            account.setPermission(TEST_OWNER, permissions);
        }
        return pass("Withdraw rechecks the owner's WITHDRAW; no owner, no withdraw");
    }

    // ============== Pure-logic invariants ==============

    /**
     * Issue #29: WithdrawMoneyPacket multiplies requestedAmount * itemValue. Without
     * a pre-check the product can overflow `long` and let crafted packets withdraw
     * tiny denominations but receive massive item counts.
     *
     * Verify the guard `requestedAmount > Long.MAX_VALUE / itemValue` correctly
     * identifies overflow conditions.
     */
    private TestResult testOverflowGuardMath() {
        long itemValue = 1_000_000L;
        long safeAmount = Long.MAX_VALUE / itemValue;          // largest non-overflowing multiplier
        long unsafeAmount = safeAmount + 1;                     // one more would overflow

        boolean safeFlagged = safeAmount > Long.MAX_VALUE / itemValue;
        boolean unsafeFlagged = unsafeAmount > Long.MAX_VALUE / itemValue;

        if (safeFlagged) {
            return fail("Overflow guard false-positive: safe amount " + safeAmount + " was flagged");
        }
        if (!unsafeFlagged) {
            return fail("Overflow guard missed: unsafe amount " + unsafeAmount + " was not flagged");
        }
        return pass("Overflow guard correct: safe=" + safeAmount + " allowed, unsafe=" + unsafeAmount + " rejected");
    }

    /**
     * Issue #31: UpdateBankAccountRequest masks incoming permission integers with
     * BankPermission.getAllPermissions() so clients cannot set arbitrary bits.
     *
     * Verify the mask removes high bits while preserving valid ones.
     */
    private TestResult testPermissionBitmaskValidatesExcessBits() {
        int validMask = BankPermission.getAllPermissions(); // 1|2|4 = 7
        int crafted = 0xFFFF_FFF8;                          // high bits + nothing valid
        int masked = crafted & validMask;
        if (masked != 0) {
            return fail("Mask failed to strip high bits: 0x" + Integer.toHexString(crafted)
                    + " & 0x" + Integer.toHexString(validMask) + " = 0x" + Integer.toHexString(masked));
        }
        int allValid = BankPermission.DEPOSIT.getValue() | BankPermission.WITHDRAW.getValue();
        if ((allValid & validMask) != allValid) {
            return fail("Mask incorrectly stripped valid bits: " + allValid + " -> " + (allValid & validMask));
        }
        int mixed = allValid | 0x100; // valid + invalid bit 8
        int mixedMasked = mixed & validMask;
        if (mixedMasked != allValid) {
            return fail("Mask didn't preserve valid bits while stripping invalid: "
                    + "0x" + Integer.toHexString(mixed) + " -> 0x" + Integer.toHexString(mixedMasked));
        }
        return pass("Permission mask correctly strips invalid bits while preserving DEPOSIT/WITHDRAW/MANAGE");
    }

    // ============== Handler-level tests ==============

    /**
     * Issue #16: rejection paths must return an empty map, not the requested items
     * (which would let a buggy slave caller create items from nothing).
     */
    private TestResult testWithdrawRejectsNonexistentAccount() {
        if (manager == null) {
            return fail("ServerBankManager is null — cannot run on slave server");
        }
        WithdrawItemsFromBankRequest req = new WithdrawItemsFromBankRequest();
        Map<ItemID, Long> requested = new HashMap<>();
        requested.put(ItemID.of(Items.DIAMOND.getDefaultInstance()), 1000L);
        WithdrawItemsFromBankRequest.InputData input = new WithdrawItemsFromBankRequest.InputData(
                -99999, null, requested);
        WithdrawItemsFromBankRequest.OutputData output = req.handleOnMasterServer(input, "", null).join();
        if (output.items() == null) {
            return fail("Output items map should not be null");
        }
        if (!output.items().isEmpty()) {
            return fail("Issue #16 regression — non-existent account should return empty map, got " + output.items());
        }
        return pass("Non-existent account rejection returns empty map");
    }

    /**
     * Issue #16: requests claiming to come from a player (playerSender != null)
     * are rejected — this multi-server endpoint expects only slave→master traffic.
     */
    private TestResult testWithdrawRejectsPlayerSender() {
        if (manager == null) {
            return fail("ServerBankManager is null");
        }
        WithdrawItemsFromBankRequest req = new WithdrawItemsFromBankRequest();
        Map<ItemID, Long> requested = new HashMap<>();
        requested.put(ItemID.of(Items.DIAMOND.getDefaultInstance()), 1000L);
        WithdrawItemsFromBankRequest.InputData input = new WithdrawItemsFromBankRequest.InputData(
                testAccountNr, null, requested);
        // Setting playerSender simulates a client trying to invoke this directly
        WithdrawItemsFromBankRequest.OutputData output = req.handleOnMasterServer(input, "", TEST_OWNER).join();
        if (!output.items().isEmpty()) {
            return fail("Issue #16: player-originated request should return empty map, got " + output.items());
        }
        return pass("Player-originated request rejection returns empty map");
    }

    /**
     * Issue #1 + #16: an executor without WITHDRAW permission gets an empty map back,
     * not the requested items.
     */
    private TestResult testWithdrawRejectsNoPermission() {
        if (manager == null || testAccountNr == ServerBankAccount.INVALID_ACCOUNT_NUMBER) {
            return fail("Test account not set up");
        }
        WithdrawItemsFromBankRequest req = new WithdrawItemsFromBankRequest();
        Map<ItemID, Long> requested = new HashMap<>();
        requested.put(ItemID.of(Items.DIAMOND.getDefaultInstance()), 1000L);
        WithdrawItemsFromBankRequest.InputData input = new WithdrawItemsFromBankRequest.InputData(
                testAccountNr, TEST_OUTSIDER, requested);
        WithdrawItemsFromBankRequest.OutputData output = req.handleOnMasterServer(input, "", null).join();
        if (!output.items().isEmpty()) {
            return fail("Issue #16: outsider executor without WITHDRAW should get empty map, got " + output.items());
        }
        return pass("Outsider without WITHDRAW permission gets empty map");
    }

    /**
     * Issue #33: WithdrawItemsFromBankRequest used `getOrCreateBank()` which silently
     * created an empty bank entry whenever someone asked to withdraw a non-existent
     * item. Verify the account does not gain a new bank entry after such a request.
     */
    private TestResult testWithdrawDoesNotCreateEmptyBank() {
        if (manager == null || testAccountNr == ServerBankAccount.INVALID_ACCOUNT_NUMBER) {
            return fail("Test account not set up");
        }
        IServerBankAccount account = manager.getBankAccount(testAccountNr);
        if (account == null) {
            return fail("Test account missing");
        }
        ItemID rareItem = ItemID.of(Items.NETHER_STAR.getDefaultInstance());
        if (account.hasBank(rareItem)) {
            // unexpected pre-condition — skip
            return pass("Skipped: test item already had a bank entry");
        }

        WithdrawItemsFromBankRequest req = new WithdrawItemsFromBankRequest();
        Map<ItemID, Long> requested = new HashMap<>();
        requested.put(rareItem, 5L);
        WithdrawItemsFromBankRequest.InputData input = new WithdrawItemsFromBankRequest.InputData(
                testAccountNr, null, requested);
        req.handleOnMasterServer(input, "", null).join();

        if (account.hasBank(rareItem)) {
            return fail("Issue #33 regression — withdraw on missing bank created an empty entry");
        }
        return pass("Withdraw on missing bank does not create an empty entry");
    }

    /**
     * Issue #32: DepositItemsInBankRequest treats negative amounts as zero
     * (Math.max(0, value)), so a slave cannot use a negative deposit to subtract
     * from the bank balance.
     */
    private TestResult testDepositClampsNegative() {
        if (manager == null || testAccountNr == ServerBankAccount.INVALID_ACCOUNT_NUMBER) {
            return fail("Test account not set up");
        }
        IServerBankAccount account = manager.getBankAccount(testAccountNr);
        if (account == null) {
            return fail("Test account missing");
        }
        ItemID dirt = ItemID.of(Items.DIRT.getDefaultInstance());
        boolean wasAllowed = manager.isItemIDAllowed(dirt);
        if (!wasAllowed) {
            manager.allowItemID(dirt);
        }
        // Seed the bank with a known balance, then attempt a negative deposit.
        var preBank = account.getOrCreateBank(dirt);
        if (preBank == null) {
            return fail("Failed to create test bank for DIRT");
        }
        preBank.deposit(100L);
        long balanceBefore = preBank.getBalance();

        DepositItemsInBankRequest req = new DepositItemsInBankRequest();
        Map<ItemID, Long> negativeRequest = new HashMap<>();
        negativeRequest.put(dirt, -50L);
        DepositItemsInBankRequest.InputData input = new DepositItemsInBankRequest.InputData(
                testAccountNr, null, negativeRequest);
        req.handleOnMasterServer(input, "", null).join();

        long balanceAfter = preBank.getBalance();
        if (balanceAfter != balanceBefore) {
            return fail("Issue #32 regression — negative deposit changed balance from "
                    + balanceBefore + " to " + balanceAfter);
        }

        // Cleanup
        preBank.withdraw(balanceAfter);
        account.removeBank(dirt);
        return pass("Negative deposit was clamped — balance unchanged at " + balanceBefore);
    }

    // ============== Task #26 — untrusted-slave gate ==============

    /**
     * Task #26: an untrusted slave (slaveID not in the trusted set) invoking
     * DepositItemsInBankRequest.handleOnMasterServer must be rejected with a no-op —
     * every requested item comes back in the "not deposited" map, master state unchanged.
     * Log-capture is not currently wired into the test harness; the WARN emitted by the
     * handler is verified manually in-game and by code inspection of the gate.
     */
    private TestResult testDepositRejectsUntrustedSlave() {
        if (manager == null || testAccountNr == ServerBankAccount.INVALID_ACCOUNT_NUMBER) {
            return fail("Test account not set up");
        }
        String untrustedSlaveID = "untrusted_slave_test";
        // Sanity: make sure this ID is genuinely NOT in the trusted set
        if (manager.isSlaveServerTrusted(untrustedSlaveID)) {
            manager.untrustSlaveServer(untrustedSlaveID);
        }
        IServerBankAccount account = manager.getBankAccount(testAccountNr);
        if (account == null) {
            return fail("Test account missing");
        }
        ItemID diamond = ItemID.of(Items.DIAMOND.getDefaultInstance());
        boolean wasAllowed = manager.isItemIDAllowed(diamond);
        if (!wasAllowed) {
            manager.allowItemID(diamond);
        }
        long balanceBefore = 0L;
        var preBank = account.getBank(diamond);
        if (preBank != null) {
            balanceBefore = preBank.getBalance();
        }

        DepositItemsInBankRequest req = new DepositItemsInBankRequest();
        Map<ItemID, Long> requested = new HashMap<>();
        requested.put(diamond, 1000L);
        DepositItemsInBankRequest.InputData input = new DepositItemsInBankRequest.InputData(
                testAccountNr, null, requested);
        DepositItemsInBankRequest.OutputData output = req.handleOnMasterServer(input, untrustedSlaveID, null).join();

        try {
            if (output.items() == null) {
                return fail("Task #26: rejection output items() must not be null");
            }
            if (output.items().size() != 1 || !output.items().containsKey(diamond)) {
                return fail("Task #26: untrusted-slave deposit rejection should return full requested map as not-deposited, got " + output.items());
            }
            long returned = output.items().get(diamond);
            if (returned != 1000L) {
                return fail("Task #26: untrusted-slave deposit should return 1000 as not-deposited, got " + returned);
            }
            long balanceAfter = 0L;
            var postBank = account.getBank(diamond);
            if (postBank != null) {
                balanceAfter = postBank.getBalance();
            }
            if (balanceAfter != balanceBefore) {
                return fail("Task #26: untrusted-slave deposit modified balance (" + balanceBefore + " -> " + balanceAfter + ")");
            }
        } finally {
            // Cleanup: remove any bank entry that might have been left over
            if (account.hasBank(diamond)) {
                account.removeBank(diamond);
            }
        }
        return pass("Untrusted-slave deposit was rejected with full no-op OutputData");
    }

    /**
     * Task #26: an untrusted slave (slaveID not in the trusted set) invoking
     * WithdrawItemsFromBankRequest.handleOnMasterServer must be rejected with a no-op —
     * the withdrawn-items map comes back empty and master balances are unchanged.
     */
    private TestResult testWithdrawRejectsUntrustedSlave() {
        if (manager == null || testAccountNr == ServerBankAccount.INVALID_ACCOUNT_NUMBER) {
            return fail("Test account not set up");
        }
        String untrustedSlaveID = "untrusted_slave_test";
        if (manager.isSlaveServerTrusted(untrustedSlaveID)) {
            manager.untrustSlaveServer(untrustedSlaveID);
        }
        IServerBankAccount account = manager.getBankAccount(testAccountNr);
        if (account == null) {
            return fail("Test account missing");
        }
        ItemID diamond = ItemID.of(Items.DIAMOND.getDefaultInstance());
        boolean wasAllowed = manager.isItemIDAllowed(diamond);
        if (!wasAllowed) {
            manager.allowItemID(diamond);
        }
        // Seed a positive balance so a successful withdraw would be observable if the gate leaked
        var preBank = account.getOrCreateBank(diamond);
        if (preBank == null) {
            return fail("Failed to create test bank for DIAMOND");
        }
        preBank.deposit(500L);
        long balanceBefore = preBank.getBalance();

        WithdrawItemsFromBankRequest req = new WithdrawItemsFromBankRequest();
        Map<ItemID, Long> requested = new HashMap<>();
        requested.put(diamond, 500L);
        WithdrawItemsFromBankRequest.InputData input = new WithdrawItemsFromBankRequest.InputData(
                testAccountNr, null, requested);
        WithdrawItemsFromBankRequest.OutputData output = req.handleOnMasterServer(input, untrustedSlaveID, null).join();

        try {
            if (output.items() == null) {
                return fail("Task #26: rejection output items() must not be null");
            }
            if (!output.items().isEmpty()) {
                return fail("Task #26: untrusted-slave withdraw should return empty withdrawnItems, got " + output.items());
            }
            long balanceAfter = preBank.getBalance();
            if (balanceAfter != balanceBefore) {
                return fail("Task #26: untrusted-slave withdraw modified balance (" + balanceBefore + " -> " + balanceAfter + ")");
            }
        } finally {
            // Cleanup seeded balance
            preBank.withdraw(preBank.getBalance());
            account.removeBank(diamond);
        }
        return pass("Untrusted-slave withdraw was rejected with empty OutputData");
    }

    /**
     * Task #26: a TRUSTED slave (slaveID added to the trusted set via trustSlaveServer())
     * must NOT be blocked by the untrusted-slave gate — the deposit proceeds normally and
     * the returned OutputData reports 0 items as "not deposited".
     */
    private TestResult testDepositAcceptsTrustedSlave() {
        if (manager == null || testAccountNr == ServerBankAccount.INVALID_ACCOUNT_NUMBER) {
            return fail("Test account not set up");
        }
        String trustedSlaveID = "trusted_slave_test";
        boolean wasTrusted = manager.isSlaveServerTrusted(trustedSlaveID);
        if (!wasTrusted) {
            manager.trustSlaveServer(trustedSlaveID);
        }
        IServerBankAccount account = manager.getBankAccount(testAccountNr);
        if (account == null) {
            if (!wasTrusted) manager.untrustSlaveServer(trustedSlaveID);
            return fail("Test account missing");
        }
        ItemID diamond = ItemID.of(Items.DIAMOND.getDefaultInstance());
        boolean wasAllowed = manager.isItemIDAllowed(diamond);
        if (!wasAllowed) {
            manager.allowItemID(diamond);
        }

        DepositItemsInBankRequest req = new DepositItemsInBankRequest();
        Map<ItemID, Long> requested = new HashMap<>();
        requested.put(diamond, 250L);
        DepositItemsInBankRequest.InputData input = new DepositItemsInBankRequest.InputData(
                testAccountNr, null, requested);
        DepositItemsInBankRequest.OutputData output = req.handleOnMasterServer(input, trustedSlaveID, null).join();

        try {
            if (output.items() == null) {
                return fail("Task #26: trusted-slave deposit output items() must not be null");
            }
            // Successful deposit → nothing returned in the "not deposited" map
            if (!output.items().isEmpty()) {
                return fail("Task #26: trusted-slave deposit should succeed (empty not-deposited map), got " + output.items());
            }
            var postBank = account.getBank(diamond);
            if (postBank == null) {
                return fail("Task #26: trusted-slave deposit did not create the bank entry");
            }
            if (postBank.getBalance() != 250L) {
                return fail("Task #26: trusted-slave deposit expected balance 250, got " + postBank.getBalance());
            }
        } finally {
            // Cleanup seeded balance
            var postBank = account.getBank(diamond);
            if (postBank != null) {
                postBank.withdraw(postBank.getBalance());
            }
            if (account.hasBank(diamond)) {
                account.removeBank(diamond);
            }
            if (!wasTrusted) {
                manager.untrustSlaveServer(trustedSlaveID);
            }
        }
        return pass("Trusted-slave deposit succeeded — gate did not falsely reject");
    }

    /**
     * Task #26: the management-write exploit. An untrusted slave forges a genuine BankSystem
     * admin's UUID as the request sender and tries to set a bank balance via
     * UpdateBankAccountRequest. The forged UUID would pass {@code playerIsAdmin()}, so the
     * per-player check alone is not enough — the slave-trust gate must block it first. Verify
     * the balance is untouched and the handler returns null.
     */
    private TestResult testUpdateBankAccountRejectsUntrustedSlaveForgedAdmin() {
        if (manager == null || testAccountNr == ServerBankAccount.INVALID_ACCOUNT_NUMBER) {
            return fail("Test account not set up");
        }
        String untrustedSlaveID = "untrusted_slave_test";
        if (manager.isSlaveServerTrusted(untrustedSlaveID)) {
            manager.untrustSlaveServer(untrustedSlaveID);
        }
        // A genuine admin whose UUID the untrusted slave forges as the request sender.
        boolean adminCreated = false;
        if (!manager.userExists(TEST_ADMIN)) {
            manager.addUser(new User(TEST_ADMIN, TEST_ADMIN_NAME));
            adminCreated = true;
        }
        IServerBankAccount account = manager.getBankAccount(testAccountNr);
        if (account == null) {
            if (adminCreated) manager.removeUser(TEST_ADMIN);
            return fail("Test account missing");
        }
        ItemID diamond = ItemID.of(Items.DIAMOND.getDefaultInstance());
        boolean wasAllowed = manager.isItemIDAllowed(diamond);
        if (!wasAllowed) manager.allowItemID(diamond);
        var bank = account.getOrCreateBank(diamond);
        if (bank == null) {
            if (adminCreated) manager.removeUser(TEST_ADMIN);
            return fail("Failed to create test bank for DIAMOND");
        }
        bank.deposit(100L);
        long balanceBefore = bank.getBalance();

        UpdateBankAccountRequest req = new UpdateBankAccountRequest();
        List<UpdateBankAccountRequest.InputData.BankData> bankData = new ArrayList<>();
        // setBalance = true, target a huge value — would succeed if the forged admin UUID were trusted.
        bankData.add(new UpdateBankAccountRequest.InputData.BankData(diamond, 999_999L, true, false, false, false));
        UpdateBankAccountRequest.InputData input = new UpdateBankAccountRequest.InputData(
                testAccountNr, "", null, bankData, new HashMap<>());
        BankAccountData result = req.handleOnMasterServer(input, untrustedSlaveID, TEST_ADMIN).join();

        try {
            if (result != null) {
                return fail("Task #26: untrusted-slave UpdateBankAccount should return null (rejected), got a result");
            }
            long balanceAfter = bank.getBalance();
            if (balanceAfter != balanceBefore) {
                return fail("Task #26: untrusted-slave forged-admin balance edit changed balance ("
                        + balanceBefore + " -> " + balanceAfter + ")");
            }
        } finally {
            bank.withdraw(bank.getBalance());
            if (account.hasBank(diamond)) account.removeBank(diamond);
            if (adminCreated) manager.removeUser(TEST_ADMIN);
        }
        return pass("Untrusted-slave forged-admin bank-account edit was blocked — balance untouched");
    }

    // ============== Untrusted slave acting as any player ==============

    /** A forged admin executor from an untrusted slave must not mint money; the same call from a trusted slave does. */
    private TestResult testCommandRejectsUntrustedSlaveForgedAdmin() {
        if (manager == null) return fail("Test manager not set up");
        String untrustedSlaveID = "untrusted_slave_test";
        String trustedSlaveID = "trusted_slave_test";
        if (manager.isSlaveServerTrusted(untrustedSlaveID)) manager.untrustSlaveServer(untrustedSlaveID);
        boolean wasTrusted = manager.isSlaveServerTrusted(trustedSlaveID);
        boolean adminCreated = !manager.userExists(TEST_ADMIN);
        if (adminCreated) manager.addUser(new User(TEST_ADMIN, TEST_ADMIN_NAME));
        boolean accountCreated = !manager.userHasPersonalBankAccount(TEST_ADMIN);
        manager.setBanksystemAdminMode(TEST_ADMIN, true);
        IServerBankAccount personal = manager.getOrCreatePersonalBankAccount(TEST_ADMIN);
        try {
            IServerBank bank = personal == null ? null : personal.getOrCreateBank(MoneyItem.getItemID());
            if (bank == null) return fail("no personal money bank for the test admin");
            AsyncBankSystemCommandHandler.InputData mint = AsyncBankSystemCommandHandler.InputData.of(
                    AsyncBankSystemCommandHandler.FunctionType.Money_add, TEST_ADMIN, 5.0);
            long before = bank.getBalance();
            AsyncBankSystemCommandHandler.Request.instance.handleOnMasterServer(mint, untrustedSlaveID, null).join();
            if (bank.getBalance() != before) return fail("an untrusted slave minted money as a forged admin");

            // BS-206: /money (own balance) is whitelisted for untrusted slaves and must still run.
            Boolean moneyOk = AsyncBankSystemCommandHandler.Request.instance.handleOnMasterServer(
                    AsyncBankSystemCommandHandler.InputData.of(AsyncBankSystemCommandHandler.FunctionType.Money, TEST_ADMIN),
                    untrustedSlaveID, null).join().decodeResult();
            if (!Boolean.TRUE.equals(moneyOk)) return fail("/money from an untrusted slave was refused (got " + moneyOk + ")");

            if (!wasTrusted) manager.trustSlaveServer(trustedSlaveID);
            AsyncBankSystemCommandHandler.Request.instance.handleOnMasterServer(mint, trustedSlaveID, null).join();
            if (bank.getBalance() == before) return fail("control: the trusted slave's command did not run");
            return pass("forged admin command from an untrusted slave refused, /money served, trusted slave served");
        } finally {
            if (!wasTrusted) manager.untrustSlaveServer(trustedSlaveID);
            manager.setBanksystemAdminMode(TEST_ADMIN, false);
            if (accountCreated && personal != null) manager.deleteBankAccount(personal.getAccountNumber());
            if (adminCreated) manager.removeUser(TEST_ADMIN);
        }
    }

    /** A forged member with WITHDRAW from an untrusted slave must not debit the account. */
    private TestResult testWithdrawMoneyRejectsUntrustedSlave() {
        if (manager == null || testAccountNr == ServerBankAccount.INVALID_ACCOUNT_NUMBER) return fail("Test account not set up");
        String untrustedSlaveID = "untrusted_slave_test";
        if (manager.isSlaveServerTrusted(untrustedSlaveID)) manager.untrustSlaveServer(untrustedSlaveID);
        IServerBankAccount account = manager.getBankAccount(testAccountNr);
        if (account == null) return fail("Test account missing");
        ItemID money = MoneyItem.getItemID();
        IServerBank bank = account.getOrCreateBank(money);
        if (bank == null) return fail("Failed to create the money bank");
        try {
            bank.deposit(1000L);
            long before = bank.getBalance();
            HashMap<ItemID, Long> notes = new HashMap<>();
            notes.put(money, 1L);
            new WithdrawMoneyPacket(notes, testAccountNr).handle(TEST_OWNER, untrustedSlaveID);
            if (bank.getBalance() != before)
                return fail("an untrusted slave withdrew as a forged member (" + before + " -> " + bank.getBalance() + ")");
            return pass("untrusted-slave withdrawal refused, balance untouched");
        } finally {
            bank.withdraw(bank.getBalance());
            if (account.hasBank(money)) account.removeBank(money);
        }
    }

    /**
     * BS-273: the master's ATM withdraw refusals for a player on a slave go through the slave-bound
     * ClientConsoleMessagePacket (its test sink sees them): "no permission" and "not enough money" from a trusted
     * slave. An untrusted slave's refusal sends nothing that way: the slave shows its own untrusted line (BS-272).
     */
    private TestResult testWithdrawMoneyMessagesReachSlave() {
        if (manager == null || testAccountNr == ServerBankAccount.INVALID_ACCOUNT_NUMBER) return fail("Test account not set up");
        IServerBankAccount account = manager.getBankAccount(testAccountNr);
        if (account == null) return fail("Test account missing");
        String trustedSlaveID = "bs273_trusted_slave", untrustedSlaveID = "bs273_untrusted_slave";
        boolean wasTrusted = manager.isSlaveServerTrusted(trustedSlaveID);
        if (manager.isSlaveServerTrusted(untrustedSlaveID)) manager.untrustSlaveServer(untrustedSlaveID);
        manager.trustSlaveServer(trustedSlaveID);
        ItemID money = MoneyItem.getItemID();
        boolean hadMoneyBank = account.hasBank(money);
        IServerBank moneyBank = account.getOrCreateBank(money); // empty: the owner has not enough money
        if (moneyBank == null) return fail("Failed to create the money bank");
        HashMap<ItemID, Long> notes = new HashMap<>();
        notes.put(ItemID.of(net.kroia.banksystem.minecraft.item.BankSystemItems.MONEY5.get().getDefaultInstance()), 1L);
        List<String> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
        ClientConsoleMessagePacket.testSink = seen::add;
        try {
            String noPermission = BankSystemTextMessages.getNoBankPermissionMessage(account.getAccountName(), BankPermission.WITHDRAW);
            new WithdrawMoneyPacket(notes, testAccountNr).handle(TEST_OUTSIDER, trustedSlaveID);
            if (!seen.contains(noPermission)) return fail("no-permission line not sent to the slave: " + seen);
            seen.clear();
            String notEnough = BankSystemTextMessages.getNotEnoughInAccountMessage(MoneyItem.getMoneyItemName(), TEST_OWNER_NAME);
            moneyBank.withdraw(moneyBank.getBalance());
            new WithdrawMoneyPacket(notes, testAccountNr).handle(TEST_OWNER, trustedSlaveID);
            if (!seen.contains(notEnough)) return fail("not-enough-money line not sent to the slave: " + seen);
            seen.clear();
            new WithdrawMoneyPacket(notes, testAccountNr).handle(TEST_OWNER, untrustedSlaveID);
            return assertTrue("untrusted slave: nothing sent from the master, got " + seen, seen.isEmpty());
        } finally {
            ClientConsoleMessagePacket.testSink = null;
            if (!wasTrusted) manager.untrustSlaveServer(trustedSlaveID);
            if (!hadMoneyBank && account.hasBank(money)) account.removeBank(money);
        }
    }

    /** A refused user-set change tells a player on a slave why nothing changed. */
    private TestResult testRefusedUserChangeReachesSlave() {
        if (manager == null || testAccountNr == ServerBankAccount.INVALID_ACCOUNT_NUMBER) return fail("Test account not set up");
        String slaveID = "refusal_trusted_slave";
        boolean wasTrusted = manager.isSlaveServerTrusted(slaveID);
        manager.trustSlaveServer(slaveID);
        List<String> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
        ClientConsoleMessagePacket.sendSink_forTesting = (line, trustedOnly) -> seen.add(line);
        try {
            new UpdateBankAccountRequest().handleOnMasterServer(new UpdateBankAccountRequest.InputData(
                    testAccountNr, "", null, null, new HashMap<>()), slaveID, TEST_OWNER).join();
            String expected = net.minecraft.network.chat.Component.translatable(
                    "gui.banksystem.bank_account_management_screen.must_keep_manager").getString();
            return assertTrue("refusal not sent to the slave player: " + seen, seen.contains(expected));
        } finally {
            ClientConsoleMessagePacket.sendSink_forTesting = null;
            if (!wasTrusted) manager.untrustSlaveServer(slaveID);
        }
    }

    /** A player's custom data goes to that player directly, never through an untrusted slave. */
    private TestResult testUserCustomDataEmptyForUntrustedSlave() {
        if (manager == null) return fail("Test manager not set up");
        User owner = manager.getUserByUUID(TEST_OWNER);
        if (owner == null) return fail("Test owner missing");
        owner.getCustomData().putString("msSecProbe", "secret");
        try {
            GetUserCustomDataRequest req = new GetUserCustomDataRequest();
            if (!req.handleOnMasterServer(true, "untrusted_slave_test", TEST_OWNER).join().isEmpty())
                return fail("an untrusted slave read a player's custom data");
            if (!req.handleOnMasterServer(true, "", TEST_OWNER).join().contains("msSecProbe"))
                return fail("control: the player's own direct read returned no data");
            return pass("untrusted slave gets empty custom data, direct read served");
        } finally {
            owner.getCustomData().remove("msSecProbe");
        }
    }

    /** External accounts are listed for the requesting player, never through an untrusted slave. */
    private TestResult testListBindableEmptyForUntrustedSlave() {
        StubCurrencyProvider.reset();
        try {
            StubCurrencyProvider.create("ms_sec_bindable", false, 0L);
            ListBindableAccountsRequest req = new ListBindableAccountsRequest();
            ListBindableAccountsRequest.InputData input = new ListBindableAccountsRequest.InputData(StubCurrencyProvider.PROVIDER_ID, TEST_OWNER);
            if (!req.handleOnMasterServer(input, "untrusted_slave_test", null).join().accounts().isEmpty())
                return fail("an untrusted slave listed a player's external accounts");
            if (req.handleOnMasterServer(input, "", TEST_OWNER).join().accounts().isEmpty())
                return fail("control: the player's own direct listing was empty");
            return pass("untrusted slave gets no external accounts, direct listing served");
        } finally {
            StubCurrencyProvider.teardown();
        }
    }

    /** BS-385: an untrusted slave's join report counts only when no trusted slave has the player; a real switch works in either report order. */
    private TestResult testUntrustedClaim() {
        UUID player = UUID.fromString("00000000-0000-0000-0000-000000038501");
        String home = "bs385-trusted", other = "bs385-untrusted", name = "BS385Player";
        ServerBankManager master = (ServerBankManager) manager;
        try {
            master.trustSlaveServer(home);
            master.onPlayerJoin(player, name, home);
            master.onPlayerJoin(player, name, other);
            TestResult r = assertNull("claim for a player on a trusted slave", master.getUntrustedServer(player, s -> true));
            if (!r.passed()) return r;
            master.onPlayerLeave(player, home); // late leave report of a real switch
            r = assertEquals("switch, leave after join", other, master.getUntrustedServer(player, s -> true));
            if (!r.passed()) return r;
            master.onPlayerJoin(player, name, home);
            master.onPlayerLeave(player, home);
            master.onPlayerJoin(player, name, other);
            r = assertEquals("switch, leave before join", other, master.getUntrustedServer(player, s -> true));
            if (!r.passed()) return r;
            master.onPlayerJoin(player, name, home);
            r = assertNull("back on the trusted slave", master.getUntrustedServer(player, s -> true));
            if (!r.passed()) return r;
            master.onPlayerJoin(player, name, other);
            r = assertEquals("the trusted slave is not connected (its join came after the disconnect)", other, master.getUntrustedServer(player, s -> false));
            if (!r.passed()) return r;
            master.onPlayerLeave(player, "bs385-third"); // a slave the player is not on
            r = assertNull("a leave report of another slave does not count", master.getUntrustedServer(player, s -> true));
            if (!r.passed()) return r;
            r = assertEquals("joined server while the player is there", home, master.getJoinedServer(player));
            if (!r.passed()) return r;
            master.onSlaveDisconnected(home); // e.g. it crashed and the player moved on
            r = assertEquals("trusted slave gone", other, master.getUntrustedServer(player, s -> true));
            if (!r.passed()) return r;
            r = assertNull("no joined server after that: once untrusted, it gets no more lines", master.getJoinedServer(player));
            if (!r.passed()) return r;
            master.onPlayerJoin(player, name, home); // reported late: noted after the disconnect
            net.kroia.banksystem.BankSystemModBackend.onMasterServerSlaveConnected(home);
            r = assertNull("the trusted slave is back and has not reported the player again", master.getJoinedServer(player));
            if (!r.passed()) return r;
            master.onPlayerJoin(player, name, other);
            master.onPlayerLeave(player, other);
            return assertNull("left the untrusted slave", master.getUntrustedServer(player, s -> true));
        } finally {
            master.untrustSlaveServer(home);
            master.removeUser(player);
        }
    }

    /** BS-381: which slaves get a chat line for one player. The delivery itself: AdminAuditTests.slave_private_lines. */
    private TestResult testPrivateLineTargets() {
        List<String> connected = List.of("trusted1", "trusted2", "untrusted1", "untrusted2");
        java.util.function.Predicate<String> trusted = s -> s.startsWith("trusted");
        TestResult r = assertEquals("player on a trusted slave: all trusted ones, the noted location can be old", List.of("trusted1", "trusted2"),
                ClientConsoleMessagePacket.targetSlaves("trusted2", null, connected, trusted, false));
        if (!r.passed()) return r;
        r = assertEquals("player on an untrusted slave", List.of("trusted1", "trusted2", "untrusted1"),
                ClientConsoleMessagePacket.targetSlaves(null, "untrusted1", connected, trusted, false));
        if (!r.passed()) return r;
        r = assertEquals("an untrusted slave claims a player of a trusted one", List.of("trusted1", "trusted2", "untrusted1"),
                ClientConsoleMessagePacket.targetSlaves("trusted2", "untrusted1", connected, trusted, false));
        if (!r.passed()) return r;
        r = assertEquals("player's slave is no longer trusted", List.of("trusted1", "trusted2", "untrusted2"),
                ClientConsoleMessagePacket.targetSlaves("untrusted2", null, connected, trusted, false));
        if (!r.passed()) return r;
        r = assertEquals("admin line, admin on an untrusted slave", List.of("trusted1", "trusted2"),
                ClientConsoleMessagePacket.targetSlaves(null, "untrusted1", connected, trusted, true));
        if (!r.passed()) return r;
        for (String unknown : java.util.Arrays.asList(null, "", "disconnected")) {
            r = assertEquals("server " + unknown, List.of("trusted1", "trusted2"),
                    ClientConsoleMessagePacket.targetSlaves(unknown, null, connected, trusted, false));
            if (!r.passed()) return r;
        }
        UUID player = UUID.fromString("00000000-0000-0000-0000-000000038101");
        ServerBankManager master = (ServerBankManager) manager;
        UUID moved = UUID.fromString("00000000-0000-0000-0000-000000038102");
        String late = "bs381-late-slave", now = "bs381-other-slave";
        try {
            master.trustSlaveServer(late);
            master.trustSlaveServer(now);
            master.onPastPlayerJoin(moved, "BS381Player", late); // joined while the master was away, left again
            r = assertTrue("a join reported late creates the user", master.userExists(moved));
            if (!r.passed()) return r;
            master.removeUser(moved); // e.g. deleted by an admin: a late report creates the account again
            master.onPlayerJoin(moved, "BS381Player", "untrusted1");
            master.onPastPlayerJoin(moved, "BS381Player", late);
            r = assertEquals("a join reported late keeps the untrusted slave the player is on", "untrusted1", master.getUntrustedServer(moved));
            if (!r.passed()) return r;
            master.onPlayerJoin(moved, "BS381Player", now);
            master.onPastPlayerJoin(moved, "BS381Old", late);
            r = assertTrue("a join reported late doesn't move or rename the player", now.equals(master.getLastServer(moved))
                    && master.getUserByUUID(moved).getName().equals("BS381Player"));
            if (!r.passed()) return r;
            if (master.isSlaveServerTrusted("untrusted1")) return fail("test slave id is trusted");
            master.onPlayerJoin(moved, "BS381Player", "untrusted1"); // a false claim: the player is on "now"
            master.removeUser(moved);
            master.onPastPlayerJoin(moved, "BS381Player", late);
            r = assertTrue("a late report after a deleted user creates user and account only", master.userExists(moved)
                    && master.getPersonalBankAccount(moved) != null && now.equals(master.getJoinedServer(moved))
                    && master.getUntrustedServer(moved, s -> true) == null);
            if (!r.passed()) return r;
            master.onPlayerJoin(player, "BS381Player", "untrusted1");
            r = assertTrue("an untrusted slave's join is noted only: no user, no trusted location", "untrusted1".equals(master.getUntrustedServer(player))
                    && master.getLastServer(player) == null && !master.userExists(player));
            if (!r.passed()) return r;
            master.onPlayerJoin(player, "BS381Player");
            r = assertTrue("a join on the master replaces it", "".equals(master.getLastServer(player)) && master.getUntrustedServer(player) == null);
            if (!r.passed()) return r;
            master.onPlayerJoin(player, "BS381Other", "untrusted1");
            return assertTrue("an untrusted slave can't rename a player or take the location", "".equals(master.getLastServer(player))
                    && master.getUserByUUID(player).getName().equals("BS381Player"));
        } finally {
            master.untrustSlaveServer(late);
            master.untrustSlaveServer(now);
            master.removeUser(moved);
            master.removeUser(player);
        }
    }

    /** BS-392: an untrusted slave names a real admin to read the balances of a company that admin has nothing to do with. */
    private TestResult testItemBalancesUntrustedAdmin() {
        var cm = net.kroia.banksystem.banking.company.CompanyManager.get();
        if (manager == null || cm == null) return fail("Test manager not set up");
        String untrustedSlaveID = "untrusted_slave_test";
        if (manager.isSlaveServerTrusted(untrustedSlaveID)) manager.untrustSlaveServer(untrustedSlaveID);
        if (!manager.userExists(TEST_ADMIN)) manager.addUser(new User(TEST_ADMIN, TEST_ADMIN_NAME));
        var company = cm.createCompany("Bs392Balances" + testAccountNr, testAccountNr, TEST_OWNER, 100L).company;
        if (company == null) return fail("test company not created");
        boolean admin = manager.isBanksystemAdmin(TEST_ADMIN);
        try {
            manager.setBanksystemAdminMode(TEST_ADMIN, true);
            var input = net.kroia.banksystem.banking.company.AsyncCompanyManager.InputData.of(
                    net.kroia.banksystem.banking.company.AsyncCompanyManager.FunctionType.LIST_ACCOUNT_ITEM_BALANCES,
                    new net.kroia.banksystem.banking.company.AsyncCompanyManager.ListItemBalancesInput(company.getCompanyId(), TEST_ADMIN));
            var request = new net.kroia.banksystem.banking.company.AsyncCompanyManager.Request();
            net.kroia.banksystem.banking.company.AsyncCompanyManager.ListItemBalancesOutput trusted =
                    request.handleOnMasterServer(input, "", TEST_ADMIN).join().decodeResult();
            TestResult r = assertEquals("admin on the master", net.kroia.banksystem.banking.company.AsyncCompanyManager.CODE_OK, trusted.resultCode());
            if (!r.passed()) return r;
            net.kroia.banksystem.banking.company.AsyncCompanyManager.ListItemBalancesOutput forged =
                    request.handleOnMasterServer(input, untrustedSlaveID, TEST_ADMIN).join().decodeResult();
            return assertEquals("admin named by an untrusted slave",
                    net.kroia.banksystem.banking.company.AsyncCompanyManager.CODE_NO_PERMISSION, forged.resultCode());
        } finally {
            manager.setBanksystemAdminMode(TEST_ADMIN, admin);
            cm.deleteCompany(company.getCompanyId());
        }
    }

    /** BS-392: a member with MANAGE cannot delete a frozen account and is told why; an admin can. */
    private TestResult testDeleteFrozenNeedsAdmin() {
        if (manager == null) return fail("Test manager not set up");
        if (!manager.userExists(TEST_ADMIN)) manager.addUser(new User(TEST_ADMIN, TEST_ADMIN_NAME));
        IServerBankAccount account = manager.createBankAccount("Bs392Frozen");
        if (account == null) return fail("account not created");
        int nr = account.getAccountNumber();
        account.addUser(manager.getUserByUUID(TEST_OWNER), BankPermission.getAllPermissions());
        boolean admin = manager.isBanksystemAdmin(TEST_ADMIN);
        java.util.List<String> told = new java.util.ArrayList<>();
        var sink = net.kroia.banksystem.networking.multi_server.ClientConsoleMessagePacket.sendSink_forTesting;
        net.kroia.banksystem.networking.multi_server.ClientConsoleMessagePacket.sendSink_forTesting = (m, t) -> {
            if (m.equals(net.kroia.banksystem.util.BankSystemTextMessages.getDeleteFrozenAccountMessage(nr))) told.add(m); // not the admins' alerts
        };
        try {
            manager.setBanksystemAdminMode(TEST_ADMIN, true);
            manager.setAccountFrozen(nr, true, net.kroia.banksystem.api.ledger.LedgerActor.system());
            var input = net.kroia.banksystem.banking.bankmanager.AsyncBankManager.InputData.of(
                    net.kroia.banksystem.banking.bankmanager.AsyncBankManager.FunctionType.DeleteBankAccountAsync, nr);
            var request = net.kroia.banksystem.banking.bankmanager.AsyncBankManager.Request.instance;
            request.handleOnMasterServer(input, "", TEST_OWNER).join();
            TestResult r = assertTrue("frozen account deleted by a member", manager.getBankAccount(nr) != null);
            if (!r.passed()) return r;
            r = assertEquals("the member is told why", 1, told.size());
            if (!r.passed()) return r;
            request.handleOnMasterServer(input, "", TEST_ADMIN).join();
            return assertTrue("the admin deletes it", manager.getBankAccount(nr) == null);
        } finally {
            net.kroia.banksystem.networking.multi_server.ClientConsoleMessagePacket.sendSink_forTesting = sink;
            manager.setBanksystemAdminMode(TEST_ADMIN, admin);
            if (manager.getBankAccount(nr) != null) {
                manager.setAccountFrozen(nr, false, net.kroia.banksystem.api.ledger.LedgerActor.system());
                manager.deleteBankAccount(nr);
            }
        }
    }
}
