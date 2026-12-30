package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.BankSystemModSettings;
import net.kroia.banksystem.banking.company.Company;
import net.kroia.banksystem.banking.company.CompanyManager;
import net.kroia.banksystem.banking.company.ShareVisuals;
import net.kroia.banksystem.api.bankmanager.IServerBankManager;
import net.kroia.banksystem.api.bankmanager.ISyncServerBankManager;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.banking.company.AsyncCompanyManager;
import net.kroia.banksystem.banking.company.PayoutExecutor;
import net.kroia.banksystem.banking.company.PayoutFailureReason;
import net.kroia.banksystem.banking.company.PayoutSchedule;
import net.kroia.banksystem.banking.company.ShareIntegrity;
import net.kroia.banksystem.data.table.record.PayoutHistoryRecord;
import net.kroia.banksystem.data.table.record.TransactionLogRecord;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Task #43 (v2.1.0) Phase 1 — {@link CompanyManager} persistence + validation tests.
 * Master-only. All tests use a fresh in-memory {@link CompanyManager} — no world state.
 */
public class CompanyManagerTests extends TestSuite {

    private static final UUID FOUNDER_A = UUID.fromString("00000000-0000-0000-0000-0000AAAA0001");
    private static final UUID FOUNDER_B = UUID.fromString("00000000-0000-0000-0000-0000AAAA0002");

    /** BS-205: slave half, the founder transfer forwarded to the master. */
    private static final TestCategory COMPANY_SLAVE = new TestCategory(
            "banksystem", "company_slave", "Company requests forwarded from a slave to the master",
            TestCategory.ServerType.SLAVE_ONLY, true);

    private final boolean slave;

    public CompanyManagerTests(boolean slave) {
        this.slave = slave;
    }

    @Override
    public TestCategory getCategory() {
        return slave ? COMPANY_SLAVE : BankSystemTestCategories.COMPANY;
    }

    @Override
    public void registerTests() {
        if (slave) {
            addTest("transfer_founder_forwarded_from_slave", this::testTransferFounderFromSlave); // BS-205
            addTest("stamper_apply_counted_once_on_master", this::testStamperApplyFromSlave); // BS-262
            return;
        }
        addTest("case_insensitive_name_uniqueness", this::testCaseInsensitiveNameUniqueness);
        addTest("max_supply_validation", this::testMaxSupplyValidation);
        addTest("monotonic_ids", this::testMonotonicIds);
        addTest("nbt_round_trip_preserves_fields", this::testNbtRoundTripPreservesFields);
        addTest("nbt_round_trip_keeps_layered_share_look", this::testNbtRoundTripShareLook); // BS-328
        addTest("nbt_load_tolerates_missing_optional_fields", this::testNbtLoadTolerantMissingFields);
        addTest("load_drops_duplicate_name_keeping_older", this::testLoadDropsDuplicateNameKeepingOlder);
        addTest("transfer_founder_moves_uuid", this::testTransferFounderMovesUuid);
        addTest("transfer_founder_requires_worker", this::testTransferFounderRequiresWorker); // BS-251
        addTest("transfer_founder_request_path", this::testTransferFounderRequestPath); // BS-205
        addTest("transfer_founder_same_names_by_uuid", this::testTransferFounderSameNames);
        addTest("is_founder_of_accounts", this::testIsFounderOfAccounts);
        addTest("delete_company_removes_from_indices", this::testDeleteCompanyRemovesFromIndices);
        addTest("get_by_name_case_insensitive", this::testGetByNameCaseInsensitive);
        addTest("list_all_companies_returns_all", this::testListAllCompaniesReturnsAll);
        addTest("list_companies_foundered_by_filters", this::testListCompaniesFounderedByFilters);
        addTest("list_companies_managed_by_falls_back_to_founder", this::testListCompaniesManagedByFallsBackToFounder);
        // Task #58 — per-player company cap
        addTest("per_player_company_cap_at_over_unlimited", this::testPerPlayerCompanyCap);
        // BS-235 — share integrity
        addTest("share_excess_raised_once_per_level", this::testShareExcessRaisedOnce);
        addTest("share_dividends_paused_until_acknowledge", this::testShareDividendsPaused);
        addTest("share_destroy_lowers_issued", this::testShareDestroyLowersIssued);
        addTest("share_market_close_reason_api", this::testShareMarketCloseReasonApi);
        addTest("share_excess_refuses_dividend_schedules", this::testShareExcessRefusesDividendSchedules); // BS-241
        addTest("share_acknowledge_rights_and_suggestions", this::testShareAcknowledgeRights);
        addTest("stamper_needs_company_manage", this::testStamperNeedsCompanyManage); // BS-261
        addTest("stamper_listed_and_unbound_while_unloaded", this::testStamperInUnloadedChunk); // BS-363
        addTest("uninstall_drops_companies_of_previous_world", this::testUninstallDropsCompanies); // BS-275
        // BS-238 — dividends count every share variant
        addTest("dividend_holdings_sum_all_share_variants", this::testDividendHoldingsSumAllVariants);
        addTest("one_time_payout_unfunded_backs_off_live", this::testOneTimeUnfundedLive); // BS-293
        addTest("overdue_payouts_pay_once", this::testOverduePayoutsPayOnce);
        addTest("payout_needs_target_deposit_right", this::testPayoutNeedsDepositRight);
        addTest("dividend_split_never_pays_more_than_amount", this::testDividendSplit);
        addTest("share_stamper_stops_at_max_supply_and_full_output", this::testStamperLimits);
    }

    /**
     * BS-293 on the live bank: a one-time payout from an empty company account, evaluated every second for 30 s
     * (the executor's cadence), tries 3 times and records 1 failure; once the account is funded the next try pays,
     * the schedule goes away, and the saved payout history shows the failure and the payment.
     */
    private TestResult testOneTimeUnfundedLive() {
        BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
        IServerBankManager bm = i == null || i.SERVER_BANK_MANAGER == null ? null : i.SERVER_BANK_MANAGER.getSync();
        CompanyManager cm = CompanyManager.get();
        if (bm == null || cm == null || i.PAYOUT_HISTORY_MANAGER == null) return fail("no master bank, company or history manager");
        UUID target = UUID.fromString("00000000-0000-0000-0000-0000AAAA0293");
        boolean addedUser = !bm.userExists(target);
        if (addedUser) bm.addUser(new User(target, "Bs293Target"));
        net.kroia.banksystem.api.bankaccount.IServerBankAccount source = bm.createBankAccount("__bs293_source");
        net.kroia.banksystem.api.bankaccount.IServerBankAccount dest = bm.createBankAccount("__bs293_target");
        Company c = null;
        try {
            if (source == null || dest == null) return fail("could not create test accounts");
            dest.addUser(bm.getUserByUUID(target), net.kroia.banksystem.banking.BankPermission.DEPOSIT.getValue());
            c = cm.createCompany("Bs293OneTime" + source.getAccountNumber(), source.getAccountNumber(), null, 100L).company;
            if (c == null) return fail("test company not created");
            long amount = 1_000L;
            PayoutSchedule s = cm.createSchedule(c.getCompanyId(), target, amount, CompanyManager.MIN_INTERVAL_TICKS, 0L, null,
                    dest.getAccountNumber(), "Bs293Target", "__bs293_target", PayoutSchedule.Mode.ONE_TIME,
                    PayoutSchedule.MONEY_CURRENCY).schedule;
            if (s == null) return fail("one-time schedule refused");
            long sid = s.getScheduleId(), first = s.getNextRunTick(), step = PayoutExecutor.PAYOUT_TICK_INTERVAL;
            List<PayoutHistoryRecord> history = new ArrayList<>();
            List<TransactionLogRecord> ledgerRows = new ArrayList<>();
            List<net.kroia.banksystem.api.event.PayoutExecutedInfo> events = new ArrayList<>();
            int tries = 0;
            for (long tick = first; tick < first + 600; tick += step) {
                if (c.findSchedule(sid).getNextRunTick() <= tick) tries++;
                PayoutExecutor.runDue(cm, c, bm, tick, System.currentTimeMillis(), history, ledgerRows, events);
            }
            if (c.findSchedule(sid) == null) return fail("unfunded one-time payout was removed");
            if (tries != 3 || history.size() != 1 || events.size() != 1)
                return fail("30 s unfunded: " + tries + " tries, " + history.size() + " history rows, " + events.size()
                        + " events; expected 3 tries (5 s then 10 s apart), 1 row, 1 event");
            if (history.get(0).status() != PayoutHistoryRecord.Status.INSUFFICIENT_FUNDS)
                return fail("failure recorded as " + history.get(0).status());

            source.getOrCreateBank(net.kroia.banksystem.minecraft.item.custom.money.MoneyItem.getItemID()).deposit(amount);
            for (long tick = first + 600; tick <= first + 700; tick += step)
                PayoutExecutor.runDue(cm, c, bm, tick, System.currentTimeMillis(), history, ledgerRows, events);
            if (c.findSchedule(sid) != null) return fail("funded one-time payout did not run at its next try (tick +700)");
            var paid = dest.getBank(net.kroia.banksystem.minecraft.item.custom.money.MoneyItem.getItemID());
            if (paid == null || paid.getTotalBalance() != amount) return fail("target got " + (paid == null ? 0 : paid.getTotalBalance()));

            await(i.PAYOUT_HISTORY_MANAGER.save(history), 30_000);
            List<PayoutHistoryRecord> saved = await(i.PAYOUT_HISTORY_MANAGER.getByScheduleId(sid, 50), 30_000);
            if (saved == null) return fail("payout history read timed out");
            int companyId = c.getCompanyId();
            List<PayoutHistoryRecord.Status> statuses = saved.stream()
                    .filter(r -> r.companyId() == companyId).map(PayoutHistoryRecord::status).sorted().toList();
            if (!statuses.equals(List.of(PayoutHistoryRecord.Status.OK, PayoutHistoryRecord.Status.INSUFFICIENT_FUNDS)))
                return fail("saved history " + statuses + ", expected one OK and one INSUFFICIENT_FUNDS");
            return pass("unfunded: 3 tries in 30 s, 1 history row; funded: paid once, schedule removed, history saved");
        } finally {
            if (c != null) cm.deleteCompany(c.getCompanyId());
            if (source != null) bm.deleteBankAccount(source.getAccountNumber());
            if (dest != null) bm.deleteBankAccount(dest.getAccountNumber());
            if (addedUser && bm.userExists(target)) bm.removeUser(target);
        }
    }

    /** Live company with a funded account and one payout target; removed afterwards. */
    private TestResult withPayoutFixture(int targetRights, PayoutCase body) {
        BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
        IServerBankManager bm = i == null || i.SERVER_BANK_MANAGER == null ? null : i.SERVER_BANK_MANAGER.getSync();
        CompanyManager cm = CompanyManager.get();
        if (bm == null || cm == null) return fail("no master bank or company manager");
        UUID target = UUID.fromString("00000000-0000-0000-0000-0000AAAA0240");
        boolean added = !bm.userExists(target);
        if (added) bm.addUser(new User(target, "PayTarget"));
        net.kroia.banksystem.api.bankaccount.IServerBankAccount source = bm.createBankAccount("__pay_source");
        net.kroia.banksystem.api.bankaccount.IServerBankAccount dest = bm.createBankAccount("__pay_target");
        Company c = null;
        try {
            if (source == null || dest == null) return fail("could not create test accounts");
            dest.addUser(bm.getUserByUUID(target), targetRights);
            var money = net.kroia.banksystem.minecraft.item.custom.money.MoneyItem.getItemID();
            source.getOrCreateBank(money).deposit(10_000L);
            dest.getOrCreateBank(money);
            c = cm.createCompany("PayTest" + source.getAccountNumber(), source.getAccountNumber(), null, 100L).company;
            if (c == null) return fail("test company not created");
            return body.run(cm, c, bm, target, source, dest);
        } finally {
            if (c != null) cm.deleteCompany(c.getCompanyId());
            if (source != null) bm.deleteBankAccount(source.getAccountNumber());
            if (dest != null) bm.deleteBankAccount(dest.getAccountNumber());
            if (added && bm.userExists(target)) bm.removeUser(target);
        }
    }

    private interface PayoutCase {
        TestResult run(CompanyManager cm, Company c, IServerBankManager bm, UUID target,
                       net.kroia.banksystem.api.bankaccount.IServerBankAccount source,
                       net.kroia.banksystem.api.bankaccount.IServerBankAccount dest);
    }

    private static long money(net.kroia.banksystem.api.bankaccount.IServerBankAccount account) {
        return account.getBank(net.kroia.banksystem.minecraft.item.custom.money.MoneyItem.getItemID()).getTotalBalance();
    }

    private static PayoutSchedule payout(CompanyManager cm, Company c, UUID target, int targetNr, long amount, PayoutSchedule.Mode mode) {
        return cm.createSchedule(c.getCompanyId(), target, amount, CompanyManager.MIN_INTERVAL_TICKS, 0L, null,
                targetNr, "PayTarget", "__pay_target", mode, PayoutSchedule.MONEY_CURRENCY).schedule;
    }

    /** After a tick jump a recurring and a one-time payout each pay once, not once per missed interval. */
    private TestResult testOverduePayoutsPayOnce() {
        return withPayoutFixture(net.kroia.banksystem.banking.BankPermission.DEPOSIT.getValue(), (cm, c, bm, target, source, dest) -> {
            PayoutSchedule recurring = payout(cm, c, target, dest.getAccountNumber(), 700L, PayoutSchedule.Mode.FIXED_PAYOUT);
            PayoutSchedule once = payout(cm, c, target, dest.getAccountNumber(), 300L, PayoutSchedule.Mode.ONE_TIME);
            if (recurring == null || once == null) return fail("schedules refused");
            long late = 1_000_000L;
            for (long tick : new long[]{late, late, late + CompanyManager.MIN_INTERVAL_TICKS - 1})
                PayoutExecutor.runDue(cm, c, bm, tick, 1L, new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
            if (money(dest) != 1_000L || money(source) != 9_000L)
                return fail("target " + money(dest) + ", source " + money(source) + "; expected 1000 / 9000");
            if (c.findSchedule(once.getScheduleId()) != null) return fail("paid one-time payout still scheduled");
            PayoutExecutor.runDue(cm, c, bm, late + CompanyManager.MIN_INTERVAL_TICKS, 1L, new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
            if (money(dest) != 1_700L) return fail("next interval: target " + money(dest) + ", expected 1700");
            return pass("each overdue payout ran once");
        });
    }

    /** A target who is no longer allowed to deposit on the target account is not paid into it. */
    private TestResult testPayoutNeedsDepositRight() {
        return withPayoutFixture(net.kroia.banksystem.banking.BankPermission.WITHDRAW.getValue(), (cm, c, bm, target, source, dest) -> {
            PayoutSchedule s = payout(cm, c, target, dest.getAccountNumber(), 700L, PayoutSchedule.Mode.FIXED_PAYOUT);
            if (s == null) return fail("schedule refused");
            List<PayoutHistoryRecord> history = new ArrayList<>();
            PayoutExecutor.runDue(cm, c, bm, s.getNextRunTick(), 1L, history, new ArrayList<>(), new ArrayList<>());
            if (money(dest) != 0L || money(source) != 10_000L) return fail("money moved: target " + money(dest));
            if (history.size() != 1 || history.get(0).status() == PayoutHistoryRecord.Status.OK)
                return fail("history " + history);
            if (c.findSchedule(s.getScheduleId()).getMissedAmount() != 700L) return fail("missed amount not recorded");
            return pass("refused, recorded as missed");
        });
    }

    /** 100 split over three equal holders pays 33 each: the company loses exactly what arrived, never more than 100. */
    private TestResult testDividendSplit() {
        BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
        ISyncServerBankManager sync = i == null || i.SERVER_BANK_MANAGER == null ? null : i.SERVER_BANK_MANAGER.getSync();
        if (sync == null) return fail("no master bank manager");
        net.kroia.banksystem.testing.LiveStateGuard guard = net.kroia.banksystem.testing.LiveStateGuard.capture(sync);
        try {
            return withPayoutFixture(net.kroia.banksystem.banking.BankPermission.DEPOSIT.getValue(), (cm, c, bm, target, source, dest) -> {
                net.kroia.banksystem.util.ItemID share = net.kroia.banksystem.util.ItemIDManager.registerItemStackServerSide_direct(
                        net.kroia.banksystem.minecraft.item.custom.share.StampedShareItem.ofCompany(
                                net.kroia.banksystem.minecraft.item.BankSystemItems.STAMPED_SHARE.get(), c.getCompanyId()));
                bm.allowItemID(share);
                List<net.kroia.banksystem.api.bankaccount.IServerBankAccount> holders = new ArrayList<>();
                try {
                    for (int n = 0; n < 3; n++) {
                        var holder = bm.createBankAccount("__pay_holder" + n);
                        if (holder == null) return fail("holder account");
                        holders.add(holder);
                        if (holder.createBank(share, 100L) == null) return fail("share bank");
                    }
                    PayoutSchedule s = payout(cm, c, null, PayoutSchedule.NO_TARGET_ACCOUNT, 100L, PayoutSchedule.Mode.DIVIDEND);
                    if (s == null) return fail("schedule refused");
                    PayoutExecutor.Outcome out = PayoutExecutor.executeOne(c, s, 100L, bm, 1L, new ArrayList<>());
                    if (out.reason != null) return fail("dividend failed: " + out.reason);
                    for (var holder : holders)
                        if (money(holder) != 33L) return fail("holder got " + money(holder) + ", expected 33");
                    if (money(source) != 9_901L) return fail("company has " + money(source) + ", expected 9901");
                    return pass("33 each, 1 stays with the company");
                } finally {
                    for (var holder : holders) {
                        var bank = holder.getBank(share);
                        if (bank != null) bank.setBalance(0L);
                        bm.deleteBankAccount(holder.getAccountNumber());
                    }
                }
            });
        } finally {
            net.kroia.banksystem.testing.LiveStateGuard.restore(guard);
        }
    }

    /**
     * Master stamper, ticked by hand: max supply 2 with 3 blanks makes 2 shares and keeps the third blank; a full
     * output slot takes no blank and counts no share.
     */
    private TestResult testStamperLimits() {
        CompanyManager cm = CompanyManager.get();
        if (cm == null || getServer() == null) return fail("no company manager or server");
        net.minecraft.server.level.ServerLevel level = getServer().overworld();
        net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(40_108, 100, 40_008);
        BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
        IServerBankManager bm = i.SERVER_BANK_MANAGER.getSync();
        net.kroia.banksystem.api.bankaccount.IServerBankAccount account = bm.createBankAccount("__stamp_limits");
        net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity stamper = null;
        Company c = null;
        try {
            if (account == null) return fail("could not create test account");
            c = cm.createCompany("StampLimits" + account.getAccountNumber(), account.getAccountNumber(), null, 2L).company;
            if (c == null) return fail("test company not created");
            level.getChunk(pos);
            level.setBlock(pos, net.kroia.banksystem.minecraft.block.BankSystemBlocks.SHARE_STAMPER_BLOCK.get().defaultBlockState(), 3);
            stamper = (net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity) level.getBlockEntity(pos);
            stamper.bind(c.getCompanyId(), FOUNDER_A);
            var blank = net.kroia.banksystem.minecraft.item.BankSystemItems.BLANK_SHARE.get();
            stamper.setItem(0, new net.minecraft.world.item.ItemStack(blank, 3));
            runStamper(level, pos, stamper);
            if (c.getTotalSharesIssued() != 2 || stamper.getItem(0).getCount() != 1 || stamper.getItem(1).getCount() != 2
                    || stamper.isProcessing())
                return fail("max supply: issued " + c.getTotalSharesIssued() + ", blanks " + stamper.getItem(0).getCount()
                        + ", shares " + stamper.getItem(1).getCount() + ", processing " + stamper.isProcessing());

            cm.destroyShares(c.getCompanyId(), 2);
            net.minecraft.world.item.ItemStack full = stamper.getItem(1).copy();
            full.setCount(full.getMaxStackSize());
            stamper.setItem(1, full);
            runStamper(level, pos, stamper);
            if (c.getTotalSharesIssued() != 0 || stamper.getItem(0).getCount() != 1
                    || stamper.getItem(1).getCount() != full.getMaxStackSize())
                return fail("full output: issued " + c.getTotalSharesIssued() + ", blanks " + stamper.getItem(0).getCount());
            return pass("stops at max supply and at a full output without using a blank");
        } finally {
            if (stamper != null) {
                stamper.clearContent();
                level.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
            }
            if (c != null) cm.deleteCompany(c.getCompanyId());
            if (account != null) bm.deleteBankAccount(account.getAccountNumber());
        }
    }

    /** Presses Start and ticks long enough for three print cycles. */
    private static void runStamper(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos pos,
                                   net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity stamper) {
        stamper.setProcessing(true);
        for (int t = 0; t < 3 * net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity.STAMP_TICKS_PER_CYCLE + 1; t++)
            net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity.tick(level, pos, level.getBlockState(pos), stamper);
    }

    @Nullable
    private BankSystemModSettings settings() {
        BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
        return i == null ? null : i.SERVER_SETTINGS;
    }

    /**
     * Task #58 — company-count gate in {@code createCompany}: at cap rejects, unlimited (-1)
     * and 0 behave correctly. Uses a detached manager (bank-account-count gate skipped) so
     * only the company-count gate is exercised. Restores the live setting afterwards.
     */
    private TestResult testPerPlayerCompanyCap() {
        BankSystemModSettings s = settings();
        if (s == null) return fail("SERVER_SETTINGS null -- cannot run on slave server");
        int original = s.PLAYER.MAX_COMPANIES_PER_PLAYER.get();
        try {
            // cap = 2 -> third company for the same founder is rejected
            s.PLAYER.MAX_COMPANIES_PER_PLAYER.set(2);
            CompanyManager cm = fresh();
            if (cm.createCompany("Cap1", 1, FOUNDER_A, 100L).result != CompanyManager.CreateResult.OK)
                return fail("1st create under cap=2 should be OK");
            if (cm.createCompany("Cap2", 2, FOUNDER_A, 100L).result != CompanyManager.CreateResult.OK)
                return fail("2nd create under cap=2 should be OK");
            CompanyManager.CreateResult third = cm.createCompany("Cap3", 3, FOUNDER_A, 100L).result;
            if (third != CompanyManager.CreateResult.PER_PLAYER_COMPANY_LIMIT)
                return fail("3rd create at cap=2 should be PER_PLAYER_COMPANY_LIMIT, got " + third);
            // A different founder is unaffected by A's count
            if (cm.createCompany("OtherFounder", 4, FOUNDER_B, 100L).result != CompanyManager.CreateResult.OK)
                return fail("different founder should not be blocked by A's cap");

            // cap = 0 -> even the first is rejected
            s.PLAYER.MAX_COMPANIES_PER_PLAYER.set(0);
            CompanyManager cmZero = fresh();
            if (cmZero.createCompany("Zero1", 1, FOUNDER_A, 100L).result != CompanyManager.CreateResult.PER_PLAYER_COMPANY_LIMIT)
                return fail("cap=0 should reject the first create");

            // cap = -1 (unlimited) -> many allowed
            s.PLAYER.MAX_COMPANIES_PER_PLAYER.set(-1);
            CompanyManager cmUnlimited = fresh();
            for (int n = 1; n <= 5; n++) {
                if (cmUnlimited.createCompany("Unl" + n, n, FOUNDER_A, 100L).result != CompanyManager.CreateResult.OK)
                    return fail("unlimited (-1) should allow create #" + n);
            }
            return pass("Per-player company cap enforced at/over/zero/unlimited.");
        } finally {
            s.PLAYER.MAX_COMPANIES_PER_PLAYER.set(original);
        }
    }

    /**
     * A throwaway manager detached from the live bank manager. These tests use
     * synthetic bank account numbers (2, 3, 5, 42, 77, ...) that do not exist in
     * the running world; without detaching, every create but account 1 would be
     * rejected with BANK_ACCOUNT_MISSING.
     */
    private CompanyManager fresh() {
        CompanyManager cm = new CompanyManager();
        cm.detachBankManager();
        return cm;
    }

    // ------------------------------------------------------------------
    private TestResult testUninstallDropsCompanies() {
        CompanyManager live = CompanyManager.get(); // may be the running world's manager: put it back below
        try {
            CompanyManager.resetForTest().detachBankManager();
            if (CompanyManager.get().createCompany("OldWorld", 1, FOUNDER_A, 100L).result != CompanyManager.CreateResult.OK)
                return fail("create failed");
            CompanyManager.uninstall();
            if (CompanyManager.get() != null) return fail("get() must be null after uninstall");
            CompanyManager.install();
            return assertTrue("new manager must start empty", CompanyManager.get().listAllCompanies().isEmpty());
        } finally {
            CompanyManager.restoreForTest(live);
            if (live != null) CompanyManager.install(); // re-wires the founder callback
        }
    }

    private TestResult testCaseInsensitiveNameUniqueness() {
        CompanyManager cm = fresh();
        CompanyManager.CreateOutcome first = cm.createCompany("Acme", 1, FOUNDER_A, 100L);
        if (first.result != CompanyManager.CreateResult.OK) return fail("First create failed: " + first.result);
        CompanyManager.CreateOutcome dup = cm.createCompany("acme", 2, FOUNDER_A, 100L);
        return assertTrue("Case-insensitive collision should be rejected (got " + dup.result + ")",
                dup.result == CompanyManager.CreateResult.NAME_TAKEN);
    }

    private TestResult testMaxSupplyValidation() {
        CompanyManager cm = fresh();
        if (cm.createCompany("Zero", 1, FOUNDER_A, 0L).result != CompanyManager.CreateResult.INVALID_MAX_SUPPLY) {
            return fail("Zero maxSupply must be rejected");
        }
        if (cm.createCompany("Negative", 2, FOUNDER_A, -1L).result != CompanyManager.CreateResult.INVALID_MAX_SUPPLY) {
            return fail("Negative maxSupply must be rejected");
        }
        if (cm.createCompany("TooBig", 3, FOUNDER_A, 1_000_000_001L).result != CompanyManager.CreateResult.INVALID_MAX_SUPPLY) {
            return fail("maxSupply > 1_000_000_000 must be rejected");
        }
        return pass("maxSupply bounds enforced.");
    }

    private TestResult testMonotonicIds() {
        CompanyManager cm = fresh();
        int a = cm.createCompany("A", 1, FOUNDER_A, 100L).company.getCompanyId();
        int b = cm.createCompany("B", 2, FOUNDER_A, 100L).company.getCompanyId();
        int c = cm.createCompany("C", 3, FOUNDER_A, 100L).company.getCompanyId();
        return assertTrue("ids must be monotonic (a=" + a + " b=" + b + " c=" + c + ")",
                a < b && b < c);
    }

    private TestResult testNbtRoundTripPreservesFields() {
        CompanyManager cm = fresh();
        Company original = cm.createCompany("Trip", 42, FOUNDER_A, 12345L).company;
        cm.updateDescription(original.getCompanyId(), "hello world");

        Map<String, ListTag> data = new HashMap<>();
        cm.save(data);

        CompanyManager restored = fresh();
        restored.load(data);
        Company loaded = restored.getById(original.getCompanyId());
        if (loaded == null) return fail("Restored manager missing company id " + original.getCompanyId());
        if (!loaded.getName().equals("Trip")) return fail("name mismatch");
        if (loaded.getBankAccountNr() != 42) return fail("bankAccountNr mismatch");
        if (loaded.getMaxSupply() != 12345L) return fail("maxSupply mismatch");
        if (!"hello world".equals(loaded.getDescription())) return fail("description mismatch");
        if (!loaded.isFounder(FOUNDER_A)) return fail("founder set not preserved");
        if (loaded.getTotalSharesIssued() != 0L) return fail("totalSharesIssued default not preserved");
        if (loaded.getPayoutSchedules().size() != 0) return fail("payoutSchedules default not empty");
        if (loaded.getShareVisuals() == null) return fail("shareVisuals null after load");
        return pass("Company NBT round-trip preserved all fields.");
    }

    /** BS-328: a 4-layer look with a game item layer and a card tint survives the company save/load. */
    private TestResult testNbtRoundTripShareLook() {
        CompanyManager cm = fresh();
        int id = cm.createCompany("LookCo", 43, FOUNDER_A, 100L).company.getCompanyId();
        net.kroia.modutilities.layered.LayeredLook look = new net.kroia.modutilities.layered.LayeredLook(java.util.List.of(
                new net.kroia.modutilities.layered.ItemLayer("banksystem:leaf", 0xFF010203),
                new net.kroia.modutilities.layered.ItemLayer("banksystem:gear", "", 0xFFFFFFFF, true, 4),
                net.kroia.modutilities.layered.ItemLayer.ofItem("minecraft:diamond"),
                new net.kroia.modutilities.layered.ItemLayer("stockmarket:bars", 0xFFABCDEF)), 0xFF334455);
        if (!cm.updateShareVisuals(id, new ShareVisuals(look, "LookCo Share", "d"))) return fail("updateShareVisuals refused");
        Map<String, ListTag> data = new HashMap<>();
        cm.save(data);
        CompanyManager restored = fresh();
        restored.load(data);
        ShareVisuals v = restored.getById(id).getShareVisuals();
        if (!look.equals(v.getLook())) return fail("look changed by the company save/load: " + v.getLook());
        if (!"LookCo Share".equals(v.getDisplayName())) return fail("display name lost");
        return pass("Layered share look round-trips through the company save.");
    }

    private TestResult testNbtLoadTolerantMissingFields() {
        // Craft a minimal Company tag by hand — omit shareVisuals / payoutSchedules.
        CompoundTag tag = new CompoundTag();
        tag.putInt("companyId", 7);
        tag.putString("name", "Minimal");
        tag.putInt("bankAccountNr", 9);
        tag.putLong("maxSupply", 500L);
        tag.putLong("createdAt", 111L);
        Company c = Company.load(tag);
        if (c == null) return fail("Company.load returned null on minimal tag");
        if (c.getShareVisuals() != ShareVisuals.EMPTY) return fail("shareVisuals default must be EMPTY");
        if (!c.getPayoutSchedules().isEmpty()) return fail("payoutSchedules default must be empty");
        if (c.getTotalSharesIssued() != 0L) return fail("totalSharesIssued default must be 0");
        return pass("Company.load tolerated missing optional fields with defaults.");
    }

    private TestResult testLoadDropsDuplicateNameKeepingOlder() {
        // Build a raw NBT map with two entries that collide on name (different createdAt).
        Map<String, ListTag> data = new HashMap<>();
        ListTag meta = new ListTag();
        CompoundTag metaTag = new CompoundTag();
        metaTag.putInt("nextCompanyId", 3);
        meta.add(metaTag);
        data.put("meta", meta);

        ListTag companies = new ListTag();
        CompoundTag older = new CompoundTag();
        older.putInt("companyId", 1);
        older.putString("name", "Dup");
        older.putInt("bankAccountNr", 1);
        older.putLong("maxSupply", 100);
        older.putLong("createdAt", 100L);
        companies.add(older);
        CompoundTag newer = new CompoundTag();
        newer.putInt("companyId", 2);
        newer.putString("name", "dup"); // case-insensitive collision
        newer.putInt("bankAccountNr", 2);
        newer.putLong("maxSupply", 100);
        newer.putLong("createdAt", 200L);
        companies.add(newer);
        data.put("companies", companies);

        CompanyManager cm = fresh();
        cm.load(data);
        if (cm.size() != 1) return fail("Expected 1 company after dup collision, got " + cm.size());
        Company kept = cm.getById(1);
        if (kept == null) return fail("Older company (id=1) should have been kept");
        return pass("Duplicate-name load kept older entry.");
    }

    private TestResult testTransferFounderMovesUuid() {
        CompanyManager cm = fresh();
        Company c = cm.createCompany("Trans", 1, FOUNDER_A, 100L).company;
        CompanyManager.TransferResult r = cm.transferFounder(c.getCompanyId(), FOUNDER_A, FOUNDER_B);
        if (r != CompanyManager.TransferResult.OK) return fail("Transfer failed: " + r);
        if (c.isFounder(FOUNDER_A)) return fail("Old founder should have been removed");
        if (!c.isFounder(FOUNDER_B)) return fail("New founder should have been added");
        return pass("Founder transfer moved UUID correctly.");
    }

    /**
     * BS-251: the founder role only goes to a worker (a user of the company bank account).
     * A non-worker is refused without any change; a worker is accepted and gets MANAGE.
     * Live bank manager; the test account and synthetic users are removed afterwards.
     */
    private TestResult testTransferFounderRequiresWorker() {
        BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
        IServerBankManager bm = i == null || i.SERVER_BANK_MANAGER == null ? null : i.SERVER_BANK_MANAGER.getSync();
        if (bm == null) return fail("no master bank manager");
        UUID worker = UUID.fromString("00000000-0000-0000-0000-0000AAAA0005");
        UUID outsider = UUID.fromString("00000000-0000-0000-0000-0000AAAA0006");
        List<UUID> addedUsers = new ArrayList<>();
        for (UUID u : List.of(FOUNDER_A, worker, outsider)) {
            if (bm.userExists(u)) continue;
            bm.addUser(new User(u, "Bs251User" + u.toString().substring(32)));
            addedUsers.add(u);
        }
        net.kroia.banksystem.api.bankaccount.IServerBankAccount account = bm.createBankAccount("__bs251_transfer");
        try {
            if (account == null) return fail("could not create test account");
            int manage = net.kroia.banksystem.banking.BankPermission.MANAGE.getValue();
            account.addUser(bm.getUserByUUID(FOUNDER_A), manage);
            account.addUser(bm.getUserByUUID(worker), net.kroia.banksystem.banking.BankPermission.DEPOSIT.getValue());
            CompanyManager cm = new CompanyManager(); // not detached: the worker check needs the live account
            Company c = cm.createCompany("Bs251Transfer", account.getAccountNumber(), FOUNDER_A, 100L).company;
            if (c == null) return fail("test company not created");

            CompanyManager.TransferResult r = cm.transferFounder(c.getCompanyId(), FOUNDER_A, outsider);
            if (r != CompanyManager.TransferResult.NOT_A_WORKER) return fail("non-worker target: expected NOT_A_WORKER, got " + r);
            if (!c.isFounder(FOUNDER_A) || c.isFounder(outsider) || account.hasUser(outsider))
                return fail("refused transfer changed founders or account users");

            r = cm.transferFounder(c.getCompanyId(), FOUNDER_A, worker);
            if (r != CompanyManager.TransferResult.OK) return fail("worker target: expected OK, got " + r);
            if (!c.isFounder(worker) || c.isFounder(FOUNDER_A)) return fail("founder not moved to the worker");
            if ((account.getPermission(worker) & manage) == 0) return fail("new founder has no MANAGE on the account");
            return pass("non-worker refused, worker became founder with MANAGE");
        } finally {
            if (account != null) bm.deleteBankAccount(account.getAccountNumber());
            for (UUID u : addedUsers) bm.removeUser(u);
        }
    }

    /** One TRANSFER_FOUNDER request as the Danger tab sends it: a client packet from {@code sender}. */
    private static AsyncCompanyManager.TransferOutput transferRequest(String company, UUID sender, UUID caller, UUID target) {
        return AsyncCompanyManager.Request.instance.handleOnMasterServer(
                AsyncCompanyManager.InputData.of(AsyncCompanyManager.FunctionType.TRANSFER_FOUNDER,
                        new AsyncCompanyManager.TransferInput(company, caller, target)), "", sender).join().decodeResult();
    }

    /**
     * BS-205: the founder transfer through the master request handler (Danger tab path): spoofed caller, non-founder
     * sender and non-worker target are refused without changes; founder to worker succeeds and the new founder can
     * manage and hand the role back through the same request.
     */
    private TestResult testTransferFounderRequestPath() {
        BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
        IServerBankManager bm = i == null || i.SERVER_BANK_MANAGER == null ? null : i.SERVER_BANK_MANAGER.getSync();
        CompanyManager cm = CompanyManager.get();
        if (bm == null || cm == null) return fail("no master bank or company manager");
        UUID founder = UUID.fromString("00000000-0000-0000-0000-0000AAAA0205");
        UUID worker = UUID.fromString("00000000-0000-0000-0000-0000AAAA0206");
        UUID outsider = UUID.fromString("00000000-0000-0000-0000-0000AAAA0207");
        Map<UUID, String> names = Map.of(founder, "Bs205Founder", worker, "Bs205Worker", outsider, "Bs205Outsider");
        List<UUID> addedUsers = new ArrayList<>();
        for (UUID u : names.keySet()) {
            if (bm.userExists(u)) continue;
            bm.addUser(new User(u, names.get(u)));
            addedUsers.add(u);
        }
        net.kroia.banksystem.api.bankaccount.IServerBankAccount account = bm.createBankAccount("__bs205_transfer");
        Company c = null;
        try {
            if (account == null) return fail("could not create test account");
            account.addUser(bm.getUserByUUID(founder), net.kroia.banksystem.banking.BankPermission.MANAGE.getValue());
            account.addUser(bm.getUserByUUID(worker), net.kroia.banksystem.banking.BankPermission.DEPOSIT.getValue());
            c = cm.createCompany("Bs205Transfer" + account.getAccountNumber(), account.getAccountNumber(), founder, 100L).company;
            if (c == null) return fail("test company not created");
            String company = c.getName();

            int code = transferRequest(company, worker, founder, worker).resultCode();
            if (code != AsyncCompanyManager.CODE_INTERNAL) return fail("spoofed caller UUID: expected CODE_INTERNAL, got " + code);
            code = transferRequest(company, worker, worker, worker).resultCode();
            if (code != AsyncCompanyManager.CODE_NOT_FOUNDER) return fail("non-founder sender: expected CODE_NOT_FOUNDER, got " + code);
            code = transferRequest(company, founder, founder, outsider).resultCode();
            if (code != AsyncCompanyManager.CODE_NOT_A_WORKER) return fail("non-worker target: expected CODE_NOT_A_WORKER, got " + code);
            if (!c.isFounder(founder) || c.isFounder(worker) || c.isFounder(outsider))
                return fail("a refused request changed the founders");

            code = transferRequest(company, founder, founder, worker).resultCode();
            if (code != AsyncCompanyManager.CODE_OK) return fail("founder to worker: expected CODE_OK, got " + code);
            if (!c.isFounder(worker) || c.isFounder(founder)) return fail("founder role not moved to the worker");
            code = AsyncCompanyManager.gateManage(c.getCompanyId(), worker, bm, cm);
            if (code != AsyncCompanyManager.CODE_OK) return fail("new founder can't manage: " + code);
            code = transferRequest(company, worker, worker, founder).resultCode();
            if (code != AsyncCompanyManager.CODE_OK || !c.isFounder(founder))
                return fail("new founder could not hand the role back: " + code);
            return pass("spoofed caller, non-founder and non-worker refused; founder to worker OK, new founder manages");
        } finally {
            if (c != null) cm.deleteCompany(c.getCompanyId());
            if (account != null) bm.deleteBankAccount(account.getAccountNumber());
            for (UUID u : addedUsers) bm.removeUser(u);
        }
    }

    /** Two stored users with one name: the request moves the founder role to exactly the UUID sent. */
    private TestResult testTransferFounderSameNames() {
        BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
        IServerBankManager bm = i == null || i.SERVER_BANK_MANAGER == null ? null : i.SERVER_BANK_MANAGER.getSync();
        CompanyManager cm = CompanyManager.get();
        if (bm == null || cm == null) return fail("no master bank or company manager");
        UUID founder = UUID.fromString("00000000-0000-0000-0000-0000AAAA0208");
        UUID stranger = UUID.fromString("00000000-0000-0000-0000-0000AAAA0209");
        UUID worker = UUID.fromString("00000000-0000-0000-0000-0000AAAA020A");
        List<UUID> addedUsers = new ArrayList<>();
        for (UUID u : List.of(founder, stranger, worker)) {
            if (bm.userExists(u)) continue;
            bm.addUser(new User(u, u.equals(founder) ? "SameNameFounder" : "SameNameTwin"));
            addedUsers.add(u);
        }
        net.kroia.banksystem.api.bankaccount.IServerBankAccount account = bm.createBankAccount("__same_name_transfer");
        Company c = null;
        try {
            if (account == null) return fail("could not create test account");
            account.addUser(bm.getUserByUUID(founder), net.kroia.banksystem.banking.BankPermission.MANAGE.getValue());
            account.addUser(bm.getUserByUUID(worker), net.kroia.banksystem.banking.BankPermission.DEPOSIT.getValue());
            c = cm.createCompany("SameName" + account.getAccountNumber(), account.getAccountNumber(), founder, 100L).company;
            if (c == null) return fail("test company not created");
            int code = transferRequest(c.getName(), founder, founder, UUID.randomUUID()).resultCode();
            if (code != AsyncCompanyManager.CODE_MISSING_TARGET) return fail("unknown UUID: " + code);
            code = transferRequest(c.getName(), founder, founder, stranger).resultCode();
            if (code != AsyncCompanyManager.CODE_NOT_A_WORKER) return fail("the twin who is no worker: " + code);
            code = transferRequest(c.getName(), founder, founder, worker).resultCode();
            return assertTrue("the worker of the two became founder (code " + code + ")",
                    code == AsyncCompanyManager.CODE_OK && c.isFounder(worker) && !c.isFounder(stranger));
        } finally {
            if (c != null) cm.deleteCompany(c.getCompanyId());
            if (account != null) bm.deleteBankAccount(account.getAccountNumber());
            for (UUID u : addedUsers) bm.removeUser(u);
        }
    }

    /**
     * BS-205: on a slave the founder transfer goes to the master. A trusted slave reaches the master's handler
     * (unknown company: CODE_NOT_FOUND); an untrusted slave gets the master's refusal (CODE_INTERNAL).
     */
    private TestResult testTransferFounderFromSlave() {
        BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
        if (i == null || !i.isSlaveServer) return skip("not a slave");
        if (!net.kroia.banksystem.util.MultiServerUtils.canInteractWithBankSystem()) return skip("slave not connected to its master");
        boolean trusted = Boolean.TRUE.equals(await(i.SERVER_BANK_MANAGER.getAsync().isSlaveServerTrustedAsync(""), 10_000));
        AsyncCompanyManager.TransferOutput out = await(AsyncCompanyManager.transferFounderAsync(
                "__bs205_no_such_company", FOUNDER_A, FOUNDER_B), 30_000);
        if (out == null) return fail("no answer from the master");
        int expected = trusted ? AsyncCompanyManager.CODE_NOT_FOUND : AsyncCompanyManager.CODE_INTERNAL;
        if (out.resultCode() != expected)
            return fail((trusted ? "trusted" : "untrusted") + " slave: expected code " + expected + ", got " + out.resultCode());
        return pass((trusted ? "trusted slave reached the master's handler (CODE_NOT_FOUND)"
                : "untrusted slave refused by the master (CODE_INTERNAL)"));
    }

    /**
     * BS-262: the slave Share Stamper's master calls. STAMPER_GATE refuses a non-manager and lets the founder in;
     * one STAMPER_APPLY raises the master's issued count by 1 and writes one SHARE_STAMP row (ref = the transfer id,
     * origin = this slave); the same transfer id again is answered from the master's cache, not applied twice; a
     * redeem brings the count back. Needs a slave the master trusts (STAMPER_APPLY is trusted-only), else skips.
     * Removes the company, its account and the synthetic founder; the ledger rows stay (the ledger is append-only).
     */
    private TestResult testStamperApplyFromSlave() {
        BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
        if (i == null || !i.isSlaveServer) return skip("not a slave");
        if (!net.kroia.banksystem.util.MultiServerUtils.canInteractWithBankSystem()) return skip("slave not connected to its master");
        net.kroia.banksystem.api.bankmanager.IAsyncBankManager mgr = i.SERVER_BANK_MANAGER.getAsync();
        if (!Boolean.TRUE.equals(await(mgr.isSlaveServerTrustedAsync(""), 10_000)))
            return skip("master does not trust this slave: STAMPER_APPLY is for trusted slaves only");
        UUID founder = UUID.fromString("00000000-0000-0000-0000-0000AAAA0266");
        UUID outsider = UUID.fromString("00000000-0000-0000-0000-0000AAAA0267");
        String name = "__bs262_" + Long.toString(System.currentTimeMillis(), 36);
        AsyncCompanyManager.CreateOutput created = await(AsyncCompanyManager.createCompanyAsync(name, 10L, founder, "Bs262Founder"), 30_000);
        if (created == null || created.resultCode() != AsyncCompanyManager.CODE_OK) return fail("test company not created: " + created);
        int cid = created.companyId();
        try {
            Integer gate = await(AsyncCompanyManager.stamperGateAsync(cid, outsider), 30_000);
            if (gate == null || gate != AsyncCompanyManager.CODE_NO_PERMISSION) return fail("gate for a non-manager: " + gate);
            gate = await(AsyncCompanyManager.stamperGateAsync(cid, founder), 30_000);
            if (gate == null || gate != AsyncCompanyManager.CODE_OK) return fail("gate for the founder: " + gate);

            String tid = net.kroia.banksystem.data.TransferJournal.newTransferId();
            long sentMs = System.currentTimeMillis();
            Integer code = await(AsyncCompanyManager.stamperApplyAsync(cid, false, founder, tid, sentMs, true), 30_000);
            if (code == null || code != AsyncCompanyManager.CODE_OK) return fail("stamp: " + code);
            code = await(AsyncCompanyManager.stamperApplyAsync(cid, false, founder, tid, sentMs, true), 30_000);
            if (code == null || code != AsyncCompanyManager.CODE_OK) return fail("repeated stamp: " + code);
            AsyncCompanyManager.CompanyInfoOutput info = await(AsyncCompanyManager.getCompanyInfoByIdAsync(cid), 30_000);
            if (info == null || info.totalSharesIssued() != 1L)
                return fail("issued after a stamp and its repeat: " + (info == null ? null : info.totalSharesIssued()) + ", expected 1");

            List<net.kroia.banksystem.testing.LedgerByRefRequest.Row> rows = List.of();
            long end = System.currentTimeMillis() + 10_000; // the ledger write is async
            while (rows.isEmpty() && System.currentTimeMillis() < end) {
                List<net.kroia.banksystem.testing.LedgerByRefRequest.Row> got =
                        await(net.kroia.banksystem.testing.LedgerByRefRequest.INSTANCE.sendRequestToMaster(tid), 30_000);
                if (got != null) rows = got;
                if (rows.isEmpty()) pump(250);
            }
            String me = net.kroia.modutilities.networking.multi_server.MultiServerManager.getSlaveID();
            if (rows.size() != 1 || rows.get(0).type() != net.kroia.banksystem.api.ledger.LedgerType.SHARE_STAMP
                    || rows.get(0).account() != created.bankAccountNr() || !rows.get(0).origin().equals(me))
                return fail("ledger rows for " + tid + ": " + rows + " (this slave: " + me + ")");

            code = await(AsyncCompanyManager.stamperApplyAsync(cid, true, founder,
                    net.kroia.banksystem.data.TransferJournal.newTransferId(), System.currentTimeMillis(), true), 30_000);
            info = await(AsyncCompanyManager.getCompanyInfoByIdAsync(cid), 30_000);
            if (code == null || code != AsyncCompanyManager.CODE_OK || info == null || info.totalSharesIssued() != 0L)
                return fail("redeem: " + code + ", issued " + (info == null ? null : info.totalSharesIssued()));
            return pass("gate refuses a non-manager; one stamp counted once (repeat replayed), SHARE_STAMP row origin "
                    + me + "; redeem back to 0");
        } finally {
            await(AsyncCompanyManager.dissolveCompanyAsync(name, founder), 30_000);
            await(mgr.deleteBankAccountAsync(created.bankAccountNr()), 30_000);
            await(mgr.removeUserAsync(founder), 30_000);
        }
    }

    private TestResult testIsFounderOfAccounts() {
        CompanyManager cm = fresh();
        Company c = cm.createCompany("Query", 77, FOUNDER_A, 100L).company;
        if (!cm.isFounderOf(77, FOUNDER_A)) return fail("Expected isFounderOf(77,A) true");
        if (cm.isFounderOf(77, FOUNDER_B)) return fail("Expected isFounderOf(77,B) false");
        if (cm.isFounderOf(78, FOUNDER_A)) return fail("Expected isFounderOf(78,A) false (no company)");
        return pass("isFounderOf answers correctly for present and absent companies.");
    }

    // ------------------------------------------------------------------
    // Task #43h — name-lookup + rights-scoped enumeration helpers.
    // ------------------------------------------------------------------
    private TestResult testGetByNameCaseInsensitive() {
        CompanyManager cm = fresh();
        Company created = cm.createCompany("Acme", 1, FOUNDER_A, 100L).company;
        if (cm.getByName("Acme") != created) return fail("exact-case lookup failed");
        if (cm.getByName("acme") != created) return fail("lowercase lookup failed");
        if (cm.getByName("ACME") != created) return fail("uppercase lookup failed");
        if (cm.getByName("acMe") != created) return fail("mixed-case lookup failed");
        if (cm.getByName("Other") != null) return fail("unknown name should return null");
        if (cm.getByName(null) != null) return fail("null name should return null");
        return pass("getByName is case-insensitive and null-safe.");
    }

    private TestResult testListAllCompaniesReturnsAll() {
        CompanyManager cm = fresh();
        cm.createCompany("Alpha", 1, FOUNDER_A, 100L);
        cm.createCompany("Beta",  2, FOUNDER_B, 100L);
        cm.createCompany("Gamma", 3, FOUNDER_A, 100L);
        java.util.Set<Company> all = cm.listAllCompanies();
        if (all.size() != 3) return fail("expected 3 companies, got " + all.size());
        return pass("listAllCompanies returned every entry.");
    }

    private TestResult testListCompaniesFounderedByFilters() {
        CompanyManager cm = fresh();
        Company a = cm.createCompany("Alpha", 1, FOUNDER_A, 100L).company;
        Company b = cm.createCompany("Beta",  2, FOUNDER_B, 100L).company;
        Company c = cm.createCompany("Gamma", 3, FOUNDER_A, 100L).company;

        java.util.Set<Company> forA = cm.listCompaniesFounderedBy(FOUNDER_A);
        if (forA.size() != 2 || !forA.contains(a) || !forA.contains(c)) {
            return fail("FOUNDER_A should see Alpha+Gamma, got " + forA);
        }
        java.util.Set<Company> forB = cm.listCompaniesFounderedBy(FOUNDER_B);
        if (forB.size() != 1 || !forB.contains(b)) {
            return fail("FOUNDER_B should see only Beta, got " + forB);
        }
        if (!cm.listCompaniesFounderedBy(null).isEmpty()) {
            return fail("null UUID should return empty set");
        }
        return pass("listCompaniesFounderedBy filtered correctly.");
    }

    private TestResult testListCompaniesManagedByFallsBackToFounder() {
        // In the test harness bank manager is null, so listCompaniesManagedBy falls
        // back to the founder membership check for every entry.
        CompanyManager cm = fresh();
        Company a = cm.createCompany("Alpha", 1, FOUNDER_A, 100L).company;
        cm.createCompany("Beta",  2, FOUNDER_B, 100L);
        java.util.Set<Company> forA = cm.listCompaniesManagedBy(FOUNDER_A);
        if (forA.size() != 1 || !forA.contains(a)) {
            return fail("FOUNDER_A should see only Alpha via founder fallback, got " + forA);
        }
        return pass("listCompaniesManagedBy falls back to founder set when bank manager is null.");
    }

    private TestResult testDeleteCompanyRemovesFromIndices() {
        CompanyManager cm = fresh();
        Company c = cm.createCompany("Del", 5, FOUNDER_A, 100L).company;
        if (!cm.deleteCompany(c.getCompanyId())) return fail("deleteCompany returned false");
        if (cm.getById(c.getCompanyId()) != null) return fail("byId not cleared");
        if (cm.getByBankAccount(5) != null) return fail("byBankAccount not cleared");
        if (cm.getByName("Del") != null) return fail("byNameLower not cleared");
        if (cm.isNameTaken("del")) return fail("isNameTaken still true after delete");
        return pass("deleteCompany cleared all indices.");
    }

    // ------------------------------------------------------------------
    // BS-235 — share integrity (pure state transitions; no flags, no DB)
    // ------------------------------------------------------------------

    /** Company id far above live ones, so supply broadcasts of these tests touch no real company. */
    private static final int SHARE_TEST_ID = 900_001;

    /** Fresh manager holding one company with {@code issued} stamped shares and no bank account. */
    private CompanyManager freshWithIssued(long issued) {
        CompanyManager cm = fresh();
        Map<String, ListTag> data = new HashMap<>();
        ListTag meta = new ListTag();
        CompoundTag metaTag = new CompoundTag();
        metaTag.putInt("nextCompanyId", SHARE_TEST_ID + 1);
        meta.add(metaTag);
        data.put("meta", meta);
        ListTag companies = new ListTag();
        CompoundTag c = new CompoundTag();
        c.putInt("companyId", SHARE_TEST_ID);
        c.putString("name", "ShareIntegrityTest");
        c.putInt("bankAccountNr", 987_654_321);
        c.putLong("maxSupply", 1000);
        c.putLong("createdAt", 1L);
        c.putLong("totalSharesIssued", issued);
        companies.add(c);
        data.put("companies", companies);
        cm.load(data);
        return cm;
    }

    private TestResult testShareExcessRaisedOnce() {
        CompanyManager cm = freshWithIssued(10);
        Company c = cm.getById(SHARE_TEST_ID);
        if (c == null) return fail("test company did not load");
        if (ShareIntegrity.apply(cm, c, 10, 100L) || c.isShareExcessOpen())
            return fail("banked == stamped must not raise");
        if (c.getShareConsistentTs() != 100L) return fail("consistent time not stored at equality");
        if (!ShareIntegrity.apply(cm, c, 12, 200L) || !c.isShareExcessOpen() || c.getShareExcessLevel() != 2)
            return fail("excess 2 must raise once and open the alert");
        if (ShareIntegrity.apply(cm, c, 12, 300L)) return fail("same excess raised twice");
        if (!ShareIntegrity.apply(cm, c, 13, 400L) || c.getShareExcessLevel() != 3)
            return fail("growing excess must raise again");
        if (c.getShareConsistentTs() != 100L) return fail("consistent time moved while in excess");
        if (ShareIntegrity.acknowledge(cm, c, 13, 500L) != 3 || c.isShareExcessOpen())
            return fail("acknowledge must close the alert at excess 3");
        if (ShareIntegrity.apply(cm, c, 13, 600L)) return fail("acknowledged excess raised again");
        if (!ShareIntegrity.apply(cm, c, 14, 700L)) return fail("excess past the acknowledged level must raise");
        if (ShareIntegrity.apply(cm, c, 9, 800L) || c.isShareExcessOpen() || c.getShareExcessLevel() != 0)
            return fail("back under stamped must close and reset");
        return pass("raised at 2 and 3, not repeated, acknowledged at 3, reset when consistent");
    }

    private TestResult testShareDividendsPaused() {
        BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
        ISyncServerBankManager bm = i == null || i.SERVER_BANK_MANAGER == null ? null : i.SERVER_BANK_MANAGER.getSync();
        if (bm == null) return fail("no master bank manager");
        CompanyManager cm = freshWithIssued(5);
        Company c = cm.getById(SHARE_TEST_ID);
        if (c == null) return fail("test company did not load");
        PayoutSchedule dividend = new PayoutSchedule(1L, FOUNDER_A, 100L, 1000L, 0L, false, 1L, FOUNDER_A,
                PayoutSchedule.NO_TARGET_ACCOUNT, "", "", PayoutSchedule.Mode.DIVIDEND, PayoutSchedule.MONEY_CURRENCY, 0L, 0);
        PayoutSchedule fixed = new PayoutSchedule(2L, FOUNDER_A, 100L, 1000L, 0L, false, 1L, FOUNDER_A);
        ShareIntegrity.apply(cm, c, 7, 100L);
        List<TransactionLogRecord> rows = new ArrayList<>();
        PayoutExecutor.Outcome paused = PayoutExecutor.executeOne(c, dividend, 100L, bm, 200L, rows);
        if (paused.reason != PayoutFailureReason.SHARES_UNDER_REVIEW)
            return fail("open excess: dividend reason " + paused.reason);
        if (paused.reason.toStatus() != PayoutHistoryRecord.Status.PAUSED) return fail("history status not PAUSED");
        if (PayoutExecutor.executeOne(c, fixed, 100L, bm, 200L, rows).reason == PayoutFailureReason.SHARES_UNDER_REVIEW)
            return fail("fixed payout must not be paused");
        ShareIntegrity.acknowledge(cm, c, 7, 300L);
        PayoutExecutor.Outcome after = PayoutExecutor.executeOne(c, dividend, 100L, bm, 400L, rows);
        if (after.reason == PayoutFailureReason.SHARES_UNDER_REVIEW) return fail("still paused after acknowledge");
        if (!rows.isEmpty()) return fail("test moved value: " + rows.size() + " ledger rows");
        return pass("dividend paused while open, fixed payout not, resumed after acknowledge (" + after.reason + ")");
    }

    private TestResult testShareExcessRefusesDividendSchedules() {
        CompanyManager cm = freshWithIssued(5);
        Company c = cm.getById(SHARE_TEST_ID);
        if (c == null) return fail("test company did not load");
        byte dividend = (byte) PayoutSchedule.Mode.DIVIDEND.ordinal(), fixed = (byte) PayoutSchedule.Mode.FIXED_PAYOUT.ordinal();
        if (net.kroia.banksystem.banking.company.AsyncCompanyManager.dividendUnderReview(SHARE_TEST_ID, dividend, cm))
            return fail("refused without an open excess");
        ShareIntegrity.apply(cm, c, 7, 100L);
        if (!net.kroia.banksystem.banking.company.AsyncCompanyManager.dividendUnderReview(SHARE_TEST_ID, dividend, cm))
            return fail("dividend schedule allowed while the excess is open");
        if (net.kroia.banksystem.banking.company.AsyncCompanyManager.dividendUnderReview(SHARE_TEST_ID, fixed, cm))
            return fail("fixed payout refused");
        ShareIntegrity.acknowledge(cm, c, 7, 200L);
        if (net.kroia.banksystem.banking.company.AsyncCompanyManager.dividendUnderReview(SHARE_TEST_ID, dividend, cm))
            return fail("still refused after acknowledge");
        return pass("dividend schedules refused only while the excess is open; fixed payouts allowed");
    }

    /** BS-282: with StockMarket loaded, the reason overloads (SM-354) the duplication close relies on resolve. */
    private TestResult testShareMarketCloseReasonApi() {
        if (!dev.architectury.platform.Platform.isModLoaded("stockmarket")) return skip("StockMarket not loaded");
        if (!net.kroia.banksystem.integration.stockmarket.StockMarketBridge.hasCloseReasonApi())
            return fail("StockMarket lacks setMarketOpen(ItemID, boolean, String) / getMarketCloseReason(ItemID)");
        return pass("close-reason API resolved");
    }

    private TestResult testShareDestroyLowersIssued() {
        CompanyManager cm = freshWithIssued(10);
        if (!cm.destroyShares(SHARE_TEST_ID, 3)) return fail("destroyShares refused");
        Company c = cm.getById(SHARE_TEST_ID);
        if (c == null || c.getTotalSharesIssued() != 7) return fail("issued not 7 after destroying 3");
        cm.destroyShares(SHARE_TEST_ID, 50);
        if (c.getTotalSharesIssued() != 0) return fail("issued not floored at 0: " + c.getTotalSharesIssued());
        return pass("10 - 3 = 7, then floored at 0");
    }

    /**
     * BS-235: /company shares acknowledge uses the company admin gate (MANAGE, founder or BankSystem
     * admin) on the master, and its suggestions list only administered companies (all for an admin
     * not coming through an untrusted slave). Synthetic admin user, removed afterwards.
     */
    private TestResult testShareAcknowledgeRights() {
        BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
        IServerBankManager bm = i == null || i.SERVER_BANK_MANAGER == null ? null : i.SERVER_BANK_MANAGER.getSync();
        if (bm == null) return fail("no master bank manager");
        CompanyManager cm = fresh();
        Company alpha = cm.createCompany("ShareAckAlpha", 987_654_321, FOUNDER_A, 100L).company;
        Company beta = cm.createCompany("ShareAckBeta", 987_654_322, FOUNDER_B, 100L).company;
        if (alpha == null || beta == null) return fail("test companies not created");
        UUID outsider = UUID.fromString("00000000-0000-0000-0000-0000AAAA0003");
        UUID admin = UUID.fromString("00000000-0000-0000-0000-0000AAAA0004");
        boolean added = !bm.userExists(admin);
        if (added) bm.addUser(new User(admin, "ShareAckTestAdmin"));
        try {
            bm.setBanksystemAdminMode(admin, true);
            int id = alpha.getCompanyId();
            if (AsyncCompanyManager.gateManage(id, FOUNDER_A, bm, cm) != AsyncCompanyManager.CODE_OK)
                return fail("company admin (founder) refused");
            if (AsyncCompanyManager.gateManage(id, outsider, bm, cm) != AsyncCompanyManager.CODE_NO_PERMISSION)
                return fail("unrelated player allowed");
            if (AsyncCompanyManager.gateManage(id, FOUNDER_B, bm, cm) != AsyncCompanyManager.CODE_NO_PERMISSION)
                return fail("admin of another company allowed");
            if (AsyncCompanyManager.gateManage(id, admin, bm, cm) != AsyncCompanyManager.CODE_OK)
                return fail("BankSystem admin refused");
            if (!cm.listCompaniesAdministeredBy(FOUNDER_A, false).equals(Set.of(alpha)))
                return fail("company admin suggestions: " + cm.listCompaniesAdministeredBy(FOUNDER_A, false));
            if (!cm.listCompaniesAdministeredBy(outsider, false).isEmpty())
                return fail("unrelated player got suggestions");
            if (!cm.listCompaniesAdministeredBy(admin, true).equals(Set.of(alpha, beta)))
                return fail("BankSystem admin did not get every company");
            if (!cm.listCompaniesAdministeredBy(admin, false).isEmpty())
                return fail("admin flag counted without trust");
            return pass("founder + BS admin allowed, outsider + other founder refused; suggestions filtered");
        } finally {
            if (added) bm.removeUser(admin);
            else bm.setBanksystemAdminMode(admin, false);
        }
    }

    /**
     * BS-363: a bound stamper whose chunk unloads stays in the company's list, and Unbind from the company screen still
     * clears the block (its chunk is loaded for it). A second stamper leaves the list when its block is removed.
     */
    private TestResult testStamperInUnloadedChunk() {
        BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
        IServerBankManager bm = i == null || i.SERVER_BANK_MANAGER == null ? null : i.SERVER_BANK_MANAGER.getSync();
        CompanyManager cm = CompanyManager.get();
        if (bm == null || cm == null || getServer() == null) return fail("no master bank, company manager or server");
        net.minecraft.server.level.ServerLevel level = getServer().overworld();
        net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(40_008, 100, 40_008); // no player near: unloads
        net.minecraft.world.level.block.state.BlockState block =
                net.kroia.banksystem.minecraft.block.BankSystemBlocks.SHARE_STAMPER_BLOCK.get().defaultBlockState();
        UUID founder = UUID.fromString("00000000-0000-0000-0000-0000AAAA0363");
        boolean added = !bm.userExists(founder);
        if (added) bm.addUser(new User(founder, "Bs363Founder"));
        net.kroia.banksystem.api.bankaccount.IServerBankAccount account = bm.createBankAccount("__bs363_stamper");
        Company c = null;
        try {
            if (account == null) return fail("could not create test account");
            c = cm.createCompany("Bs363Stamper" + account.getAccountNumber(), account.getAccountNumber(), founder, 100L).company;
            if (c == null) return fail("test company not created");
            int cid = c.getCompanyId();
            level.getChunk(pos);
            level.setBlock(pos, block, 3);
            ((net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity) level.getBlockEntity(pos)).bind(cid, founder);
            long end = System.currentTimeMillis() + 20_000;
            while (level.isLoaded(pos) && System.currentTimeMillis() < end) {
                level.getChunkSource().tick(() -> true, false); // the server doesn't tick while a test runs
                pump(20);
            }
            if (level.isLoaded(pos)) return fail("the chunk did not unload");
            if (!cm.listStampers(cid).contains(pos)) return fail("unloading the chunk removed the stamper from the company's list");

            AsyncCompanyManager.UnbindStamperOutput out = await(AsyncCompanyManager.unbindStamperAsync(cid, pos, founder), 30_000);
            if (out == null || out.resultCode() != AsyncCompanyManager.CODE_OK) return fail("unbind while unloaded: " + out);
            level.getChunk(pos);
            net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity stamper =
                    (net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity) level.getBlockEntity(pos);
            if (stamper.getBoundCompanyId() >= 0) return fail("the block is still bound to company " + stamper.getBoundCompanyId());
            if (cm.listStampers(cid).contains(pos)) return fail("still listed after the unbind");

            stamper.bind(cid, founder);
            level.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
            if (cm.listStampers(cid).contains(pos)) return fail("still listed after the block was removed");
            return pass("listed while unloaded, unbound while unloaded, gone after the block was removed");
        } finally {
            level.getChunk(pos);
            level.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
            if (c != null) cm.deleteCompany(c.getCompanyId());
            if (account != null) bm.deleteBankAccount(account.getAccountNumber());
            if (added) bm.removeUser(founder);
        }
    }

    /**
     * BS-261: a bound Share Stamper (open, stamp/mode/auto-IO, unbind, stillValid all use
     * {@link net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity#hasManagePermission})
     * refuses an outsider and a DEPOSIT-only worker, allows a MANAGE worker, the founder and a BankSystem
     * admin. Live bank + company manager; account, company and synthetic users are removed afterwards.
     */
    private TestResult testStamperNeedsCompanyManage() {
        BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
        IServerBankManager bm = i == null || i.SERVER_BANK_MANAGER == null ? null : i.SERVER_BANK_MANAGER.getSync();
        CompanyManager cm = CompanyManager.get();
        if (bm == null || cm == null) return fail("no master bank or company manager");
        UUID founder = UUID.fromString("00000000-0000-0000-0000-0000AAAA0261");
        UUID manager = UUID.fromString("00000000-0000-0000-0000-0000AAAA0262");
        UUID depositor = UUID.fromString("00000000-0000-0000-0000-0000AAAA0263");
        UUID outsider = UUID.fromString("00000000-0000-0000-0000-0000AAAA0264");
        UUID admin = UUID.fromString("00000000-0000-0000-0000-0000AAAA0265");
        List<UUID> addedUsers = new ArrayList<>();
        for (UUID u : List.of(founder, manager, depositor, outsider, admin)) {
            if (bm.userExists(u)) continue;
            bm.addUser(new User(u, "Bs261User" + u.toString().substring(32)));
            addedUsers.add(u);
        }
        net.kroia.banksystem.api.bankaccount.IServerBankAccount account = bm.createBankAccount("__bs261_stamper");
        Company c = null;
        net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity stamper = null;
        try {
            if (account == null) return fail("could not create test account");
            bm.setBanksystemAdminMode(admin, true);
            account.addUser(bm.getUserByUUID(manager), net.kroia.banksystem.banking.BankPermission.MANAGE.getValue());
            account.addUser(bm.getUserByUUID(depositor), net.kroia.banksystem.banking.BankPermission.DEPOSIT.getValue());
            c = cm.createCompany("Bs261Stamper" + account.getAccountNumber(), account.getAccountNumber(), founder, 100L).company;
            if (c == null) return fail("test company not created");
            stamper = new net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity(new net.minecraft.core.BlockPos(0, -64, 0),
                    net.kroia.banksystem.minecraft.block.BankSystemBlocks.SHARE_STAMPER_BLOCK.get().defaultBlockState());
            stamper.bind(c.getCompanyId(), founder);
            if (stamper.hasManagePermission(outsider)) return fail("outsider allowed");
            if (stamper.hasManagePermission(depositor)) return fail("worker without MANAGE allowed");
            if (!stamper.hasManagePermission(manager)) return fail("MANAGE worker refused");
            if (!stamper.hasManagePermission(founder)) return fail("founder refused");
            net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity.creative_forTesting = u -> false;
            if (stamper.hasManagePermission(admin)) return fail("BankSystem admin in survival allowed");
            net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity.creative_forTesting = u -> true;
            if (!stamper.hasManagePermission(admin)) return fail("BankSystem admin in creative refused");
            return pass("outsider + DEPOSIT worker refused; MANAGE worker, founder, creative BS admin allowed, survival admin refused");
        } finally {
            net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity.creative_forTesting = null;
            if (stamper != null) stamper.unbind();
            if (c != null) cm.deleteCompany(c.getCompanyId());
            if (account != null) bm.deleteBankAccount(account.getAccountNumber());
            if (!addedUsers.contains(admin)) bm.setBanksystemAdminMode(admin, false);
            for (UUID u : addedUsers) bm.removeUser(u);
        }
    }

    /**
     * BS-238: the per-account holdings both dividend paths use count every share ItemID of the
     * company (an anvil-renamed share is its own ItemID), free + locked. Account A holds only the
     * renamed variant and must still be counted. Registry and item filters are restored afterwards.
     */
    private TestResult testDividendHoldingsSumAllVariants() {
        BankSystemModBackend.Instances i = BankSystemModBackend.getInstances_forTesting();
        ISyncServerBankManager bm = i == null || i.SERVER_BANK_MANAGER == null ? null : i.SERVER_BANK_MANAGER.getSync();
        if (bm == null) return fail("no master bank manager");
        if (net.kroia.banksystem.minecraft.item.BankSystemItems.STAMPED_SHARE.get() == null)
            return fail("STAMPED_SHARE not registered");
        final int companyId = 900_238;
        net.kroia.banksystem.testing.LiveStateGuard guard = net.kroia.banksystem.testing.LiveStateGuard.capture(bm);
        List<Integer> accounts = new ArrayList<>();
        try {
            net.minecraft.world.item.ItemStack base = net.kroia.banksystem.minecraft.item.custom.share.StampedShareItem
                    .ofCompany(net.kroia.banksystem.minecraft.item.BankSystemItems.STAMPED_SHARE.get(), companyId);
            net.minecraft.world.item.ItemStack renamed = base.copy();
            renamed.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("Renamed share"));
            net.kroia.banksystem.util.ItemID baseId = net.kroia.banksystem.util.ItemIDManager.registerItemStackServerSide_direct(base);
            net.kroia.banksystem.util.ItemID variantId = net.kroia.banksystem.util.ItemIDManager.registerItemStackServerSide_direct(renamed);
            if (!baseId.isValid() || !variantId.isValid() || baseId.equals(variantId))
                return fail("renamed share did not get its own ItemID: " + baseId + " / " + variantId);
            List<net.kroia.banksystem.util.ItemID> ids = net.kroia.banksystem.banking.company.CompanyStatsQuery.shareItemIds(companyId);
            if (!ids.contains(baseId) || !ids.contains(variantId)) return fail("shareItemIds misses a variant: " + ids);
            bm.allowItemID(baseId);
            bm.allowItemID(variantId);

            net.kroia.banksystem.api.bankaccount.IServerBankAccount a = bm.createBankAccount("__bs238_variant_only");
            net.kroia.banksystem.api.bankaccount.IServerBankAccount b = bm.createBankAccount("__bs238_mixed");
            if (a == null || b == null) return fail("could not create test accounts");
            accounts.add(a.getAccountNumber());
            accounts.add(b.getAccountNumber());
            if (a.createBank(variantId, 300L) == null || b.createBank(baseId, 200L) == null)
                return fail("could not create share banks");
            net.kroia.banksystem.api.bank.IServerBank bVariant = b.createBank(variantId, 100L);
            if (bVariant == null) return fail("could not create variant bank on mixed account");
            bVariant.lockAmount(40L); // locked shares still earn dividends

            Map<Integer, Long> held = net.kroia.banksystem.banking.company.CompanyStatsQuery.sharesRawPerAccount(bm, companyId);
            long heldA = held.getOrDefault(a.getAccountNumber(), 0L);
            long heldB = held.getOrDefault(b.getAccountNumber(), 0L);
            if (heldA != 300L) return fail("variant-only account counted " + heldA + ", expected 300");
            if (heldB != 300L) return fail("mixed account counted " + heldB + ", expected 300 (200 base + 100 variant incl. 40 locked)");
            return pass("variant-only account 300, mixed account 300 (base + variant, locked included)");
        } finally {
            for (int nr : accounts) {
                net.kroia.banksystem.api.bankaccount.IServerBankAccount acct = bm.getBankAccount(nr);
                if (acct != null) {
                    for (net.kroia.banksystem.util.ItemID id : net.kroia.banksystem.banking.company.CompanyStatsQuery.shareItemIds(companyId)) {
                        net.kroia.banksystem.api.bank.IServerBank bank = acct.getBank(id);
                        if (bank != null) { bank.unlockAll(); bank.setBalance(0L); }
                    }
                }
                bm.deleteBankAccount(nr);
            }
            net.kroia.banksystem.testing.LiveStateGuard.restore(guard);
        }
    }
}
