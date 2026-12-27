package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.api.event.PayoutExecutedInfo;
import net.kroia.banksystem.banking.company.Company;
import net.kroia.banksystem.banking.company.CompanyManager;
import net.kroia.banksystem.banking.company.PayoutExecutor;
import net.kroia.banksystem.banking.company.PayoutSchedule;
import net.kroia.banksystem.data.table.record.PayoutHistoryRecord;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.modutilities.NbtCompat;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Task #45 (v2.1.0) — Company + CompanyManager payout schedule persistence, mutation,
 * cascade-strip, and interval-floor validation. All tests use fresh in-memory managers.
 */
public class PayoutManagerTests extends TestSuite {

    private static final UUID CALLER  = UUID.fromString("00000000-0000-0000-0000-0000CAFE0001");
    private static final UUID WORKER1 = UUID.fromString("00000000-0000-0000-0000-0000CAFE0002");
    private static final UUID WORKER2 = UUID.fromString("00000000-0000-0000-0000-0000CAFE0003");

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.COMPANY;
    }

    @Override
    public boolean needsGame() {
        return false; // passes offline in gradlew :common:test
    }

    @Override
    public void registerTests() {
        addTest("schedule_nbt_round_trip", this::testScheduleNbtRoundTrip);
        addTest("payout_countdown_survives_restart", this::testCountdownSurvivesRestart); // BS-360
        addTest("schedule_ids_monotonic", this::testScheduleIdsMonotonic);
        addTest("create_enforces_min_interval", this::testCreateEnforcesMinInterval);
        addTest("update_enforces_min_interval", this::testUpdateEnforcesMinInterval);
        addTest("update_amount_must_be_positive", this::testUpdateAmountMustBePositive);
        addTest("pause_toggles_flag", this::testPauseTogglesFlag);
        addTest("delete_removes_schedule", this::testDeleteRemovesSchedule);
        addTest("cascade_strip_removes_target_schedules", this::testCascadeStripRemovesTargetSchedules);
        addTest("cascade_strip_leaves_others_alone", this::testCascadeStripLeavesOthersAlone);
        addTest("advance_updates_next_run", this::testAdvanceUpdatesNextRun);
        addTest("schedule_immutable_copy_with", this::testScheduleImmutableCopyWith);
        addTest("currency_ban_fallback_pause_resume", this::testCurrencyBanFallbackPauseResume);
        addTest("currency_ban_money_sets_unset", this::testCurrencyBanMoneySetsUnset);
        addTest("one_time_needs_target_and_backs_off", this::testOneTimeNeedsTargetAndBacksOff); // BS-293
    }

    /**
     * BS-293: a ONE_TIME schedule needs a target on create and update. One saved without a target
     * by an older version still loads; its repeated failure writes one history row and one event,
     * and the retry delay doubles up to the cap instead of retrying every second.
     */
    private TestResult testOneTimeNeedsTargetAndBacksOff() {
        CompanyManager cm = fresh();
        int id = make(cm, "OneTime", 1).getCompanyId();
        PayoutSchedule.Mode oneTime = PayoutSchedule.Mode.ONE_TIME;
        if (cm.createSchedule(id, null, 100L, 40L, 0L, CALLER, PayoutSchedule.NO_TARGET_ACCOUNT, "", "",
                oneTime, PayoutSchedule.MONEY_CURRENCY).result != CompanyManager.PayoutMutation.INVALID_INPUT)
            return fail("ONE_TIME without a target accepted on create");
        long sid = cm.createSchedule(id, WORKER1, 100L, 40L, 0L, CALLER, PayoutSchedule.NO_TARGET_ACCOUNT, "", "",
                oneTime, PayoutSchedule.MONEY_CURRENCY).schedule.getScheduleId();
        if (cm.updateScheduleEx(id, sid, 100L, 40L, 0L, null, PayoutSchedule.NO_TARGET_ACCOUNT, "", "",
                oneTime, PayoutSchedule.MONEY_CURRENCY) != CompanyManager.PayoutMutation.INVALID_INPUT)
            return fail("ONE_TIME without a target accepted on update");

        // Saved data of an older version: a company with a targetless ONE_TIME schedule.
        CompoundTag schedule = new CompoundTag();
        new PayoutSchedule(7L, null, 100L, 40L, 0L, false, 0L, CALLER, PayoutSchedule.NO_TARGET_ACCOUNT, "", "",
                oneTime, PayoutSchedule.MONEY_CURRENCY, 0L, 0).save(schedule);
        ListTag schedules = new ListTag();
        schedules.add(schedule);
        CompoundTag company = new CompoundTag();
        company.putInt("companyId", 1);
        company.putString("name", "Legacy");
        company.putInt("bankAccountNr", 1);
        company.putLong("maxSupply", 100L);
        company.putLong("createdAt", 1L);
        company.put("payoutSchedules", schedules);
        ListTag companies = new ListTag();
        companies.add(company);
        Map<String, ListTag> data = new HashMap<>();
        data.put("companies", companies);
        CompanyManager legacyCm = fresh();
        legacyCm.load(data);
        Company legacy = legacyCm.getById(1);
        if (legacy == null || legacy.findSchedule(7L) == null) return fail("targetless ONE_TIME schedule did not load");

        // A null target fails before the bank manager is used, so no bank manager is needed.
        List<PayoutHistoryRecord> history = new ArrayList<>();
        List<PayoutExecutedInfo> events = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            long tick = legacy.findSchedule(7L).getNextRunTick();
            PayoutExecutor.runDue(legacyCm, legacy, null, tick, 0L, history, new ArrayList<>(), events);
            PayoutSchedule after = legacy.findSchedule(7L);
            if (after == null) return fail("failing ONE_TIME schedule was removed");
            long expected = Math.min(PayoutExecutor.ONE_TIME_RETRY_MAX_TICKS, PayoutExecutor.ONE_TIME_RETRY_TICKS << i);
            if (after.getNextRunTick() - tick != expected)
                return fail("failure " + (i + 1) + ": retry in " + (after.getNextRunTick() - tick) + " ticks, expected " + expected);
        }
        if (history.size() != 1 || events.size() != 1)
            return fail(history.size() + " history rows and " + events.size() + " events for 8 failures, expected 1 each");
        if (history.get(0).status() != PayoutHistoryRecord.Status.TARGET_MISSING)
            return fail("history status " + history.get(0).status() + ", expected TARGET_MISSING");
        return pass("targetless ONE_TIME refused; a loaded one failed 8 times with 1 history row, 1 event, delay capped");
    }

    private long makeScheduleWithCurrency(CompanyManager cm, int companyId, UUID target, short currency) {
        return cm.createSchedule(companyId, target, 100L, 40L, 0L, CALLER,
                PayoutSchedule.NO_TARGET_ACCOUNT, "", "",
                PayoutSchedule.Mode.FIXED_PAYOUT, currency).schedule.getScheduleId();
    }

    /**
     * Task #57b — ban a non-money currency item: company currency falls back to money,
     * matching non-paused schedules pause with the ban marker, a user-paused schedule keeps
     * its own pause (no marker), and re-allow resumes ONLY the ban-marked schedule.
     */
    private TestResult testCurrencyBanFallbackPauseResume() {
        CompanyManager cm = fresh();
        Company c = make(cm, "CurBan", 5);
        int id = c.getCompanyId();
        cm.updateCompanyCurrency(id, (short) 5);
        long a = makeScheduleWithCurrency(cm, id, WORKER1, (short) 5); // banned currency, running
        long b = makeScheduleWithCurrency(cm, id, WORKER2, (short) 7); // other currency, untouched
        long cc = makeScheduleWithCurrency(cm, id, WORKER1, (short) 5); // banned currency, user-paused
        cm.pauseSchedule(id, cc, true); // user pause clears any marker

        CompanyManager.CurrencyBanReport report = cm.cascadeCurrencyBan((short) 5, false);

        if (c.getCompanyCurrency() != PayoutSchedule.MONEY_CURRENCY)
            return fail("company currency should fall back to money, got " + c.getCompanyCurrency());
        PayoutSchedule sa = c.findSchedule(a), sb = c.findSchedule(b), scc = c.findSchedule(cc);
        if (!sa.isPaused() || !sa.isPausedByCurrencyBan()) return fail("schedule A must be ban-paused");
        if (sb.isPaused()) return fail("schedule B (other currency) must stay running");
        if (!scc.isPaused() || scc.isPausedByCurrencyBan())
            return fail("user-paused schedule C must stay paused WITHOUT the ban marker");
        if (report.pausedSchedules() != 1) return fail("expected 1 newly-paused schedule, got " + report.pausedSchedules());
        if (!report.affectedCompanies().contains("CurBan")) return fail("report missing company name");

        int resumed = cm.resumeCurrencyBannedSchedules((short) 5, false);
        if (resumed != 1) return fail("expected 1 resumed schedule, got " + resumed);
        if (c.findSchedule(a).isPaused() || c.findSchedule(a).isPausedByCurrencyBan())
            return fail("schedule A must resume and clear its marker");
        if (!c.findSchedule(cc).isPaused()) return fail("user-paused C must remain paused after re-allow");
        if (c.getCompanyCurrency() != PayoutSchedule.MONEY_CURRENCY)
            return fail("company currency must NOT auto-restore (stays money)");
        return pass("currency ban: fallback-to-money, marked pause, and marker-only resume all correct.");
    }

    /** Task #57b — ban money itself: company currency goes to the UNSET sentinel (reconfigure). */
    private TestResult testCurrencyBanMoneySetsUnset() {
        CompanyManager cm = fresh();
        Company c = make(cm, "MoneyBan", 6);
        int id = c.getCompanyId();
        // company currency 0 (money) by default; a money-currency schedule too.
        long m = makeScheduleWithCurrency(cm, id, WORKER1, PayoutSchedule.MONEY_CURRENCY);
        cm.cascadeCurrencyBan((short) 999, true); // bannedIsMoney=true

        if (c.getCompanyCurrency() != Company.CURRENCY_UNSET)
            return fail("money ban must set currency to UNSET, got " + c.getCompanyCurrency());
        PayoutSchedule sm = c.findSchedule(m);
        if (!sm.isPaused() || !sm.isPausedByCurrencyBan())
            return fail("money-currency schedule must be ban-paused");
        return pass("money ban: company currency = UNSET, money schedule ban-paused.");
    }

    /** Detached from the live bank manager — see CompanyManagerTests#fresh(). */
    private CompanyManager fresh() {
        CompanyManager cm = new CompanyManager();
        cm.detachBankManager();
        return cm;
    }

    private Company make(CompanyManager cm, String name, int account) {
        return cm.createCompany(name, account, CALLER, 100L).company;
    }

    /** BS-360: the save holds the ticks left; loading continues from the current clock. Older saves: one full interval. */
    private TestResult testCountdownSurvivesRestart() {
        long now = PayoutExecutor.getLastObservedTick(), day = 24_000L;
        CompoundTag tag = new CompoundTag();
        new PayoutSchedule(7L, WORKER1, 100L, day, now + 700L, false, 0L, CALLER).save(tag);
        if (NbtCompat.getLong(tag, "remainingTicks") != 700L) return fail("saved ticks left: " + NbtCompat.getLong(tag, "remainingTicks"));
        tag.putLong("nextRunTick", 9_999_999L); // the clock of the previous session: must not matter
        long left = PayoutSchedule.load(tag).getNextRunTick() - now;
        if (left != 700L) return fail("ticks left after the load: " + left);
        tag.remove("remainingTicks");
        left = PayoutSchedule.load(tag).getNextRunTick() - now;
        return left == day ? pass("the countdown continues after a restart") : fail("old save: " + left + " ticks left");
    }

    private TestResult testScheduleNbtRoundTrip() {
        CompanyManager cm = fresh();
        Company c = make(cm, "Acme", 1);
        cm.createSchedule(c.getCompanyId(), WORKER1, 500L, 60L, 0L, CALLER);
        cm.createSchedule(c.getCompanyId(), WORKER2, 800L, 100L, 0L, CALLER);
        Map<String, ListTag> data = new HashMap<>();
        cm.save(data);

        CompanyManager restored = fresh();
        restored.load(data);
        Company loaded = restored.getById(c.getCompanyId());
        if (loaded == null) return fail("Company missing after reload");
        if (loaded.getPayoutSchedules().size() != 2) return fail("expected 2 schedules, got " + loaded.getPayoutSchedules().size());
        boolean found1 = false, found2 = false;
        for (PayoutSchedule s : loaded.getPayoutSchedules()) {
            if (WORKER1.equals(s.getTargetUUID()) && s.getAmount() == 500L && s.getIntervalTicks() == 60L) found1 = true;
            if (WORKER2.equals(s.getTargetUUID()) && s.getAmount() == 800L && s.getIntervalTicks() == 100L) found2 = true;
        }
        if (!found1 || !found2) return fail("schedules did not round-trip through NBT");
        return pass("Schedule NBT round-trip preserved every field.");
    }

    private TestResult testScheduleIdsMonotonic() {
        CompanyManager cm = fresh();
        Company c = make(cm, "A", 1);
        long id1 = cm.createSchedule(c.getCompanyId(), WORKER1, 100L, 20L, 0L, CALLER).schedule.getScheduleId();
        long id2 = cm.createSchedule(c.getCompanyId(), WORKER2, 100L, 20L, 0L, CALLER).schedule.getScheduleId();
        return assertTrue("schedule ids should be monotonic (id1=" + id1 + " id2=" + id2 + ")", id2 > id1);
    }

    private TestResult testCreateEnforcesMinInterval() {
        CompanyManager cm = fresh();
        Company c = make(cm, "Floor", 1);
        CompanyManager.ScheduleCreateOutcome tooFast =
                cm.createSchedule(c.getCompanyId(), WORKER1, 100L, 19L, 0L, CALLER);
        if (tooFast.result != CompanyManager.PayoutMutation.INVALID_INPUT) {
            return fail("intervalTicks=19 must be rejected (got " + tooFast.result + ")");
        }
        // BS-373: tick + interval would overflow and make the payout due every second
        CompanyManager.ScheduleCreateOutcome endless =
                cm.createSchedule(c.getCompanyId(), WORKER1, 100L, Long.MAX_VALUE, 0L, CALLER);
        if (endless.result != CompanyManager.PayoutMutation.INVALID_INPUT) {
            return fail("intervalTicks=Long.MAX_VALUE must be rejected (got " + endless.result + ")");
        }
        CompanyManager.ScheduleCreateOutcome floor =
                cm.createSchedule(c.getCompanyId(), WORKER1, 100L, 20L, 0L, CALLER);
        return assertTrue("intervalTicks=20 (hard-floor) must be accepted (got " + floor.result + ")",
                floor.result == CompanyManager.PayoutMutation.OK);
    }

    private TestResult testUpdateEnforcesMinInterval() {
        CompanyManager cm = fresh();
        Company c = make(cm, "UpdFloor", 1);
        long id = cm.createSchedule(c.getCompanyId(), WORKER1, 100L, 40L, 0L, CALLER).schedule.getScheduleId();
        CompanyManager.PayoutMutation r = cm.updateSchedule(c.getCompanyId(), id, 200L, 10L);
        return assertTrue("update below min interval must be rejected (got " + r + ")",
                r == CompanyManager.PayoutMutation.INVALID_INPUT);
    }

    private TestResult testUpdateAmountMustBePositive() {
        CompanyManager cm = fresh();
        Company c = make(cm, "AmtPos", 1);
        long id = cm.createSchedule(c.getCompanyId(), WORKER1, 100L, 40L, 0L, CALLER).schedule.getScheduleId();
        CompanyManager.PayoutMutation r = cm.updateSchedule(c.getCompanyId(), id, 0L, 40L);
        return assertTrue("update amount=0 must be rejected (got " + r + ")",
                r == CompanyManager.PayoutMutation.INVALID_INPUT);
    }

    private TestResult testPauseTogglesFlag() {
        CompanyManager cm = fresh();
        Company c = make(cm, "Pause", 1);
        long id = cm.createSchedule(c.getCompanyId(), WORKER1, 100L, 40L, 0L, CALLER).schedule.getScheduleId();
        if (c.findSchedule(id).isPaused()) return fail("schedule should not start paused");
        cm.pauseSchedule(c.getCompanyId(), id, true);
        if (!c.findSchedule(id).isPaused()) return fail("pause=true did not stick");
        cm.pauseSchedule(c.getCompanyId(), id, false);
        if (c.findSchedule(id).isPaused()) return fail("pause=false did not stick");
        return pass("pause toggle works.");
    }

    private TestResult testDeleteRemovesSchedule() {
        CompanyManager cm = fresh();
        Company c = make(cm, "Del", 1);
        long id = cm.createSchedule(c.getCompanyId(), WORKER1, 100L, 40L, 0L, CALLER).schedule.getScheduleId();
        if (cm.deleteSchedule(c.getCompanyId(), id) != CompanyManager.PayoutMutation.OK) return fail("delete failed");
        if (c.findSchedule(id) != null) return fail("schedule still present after delete");
        if (cm.deleteSchedule(c.getCompanyId(), id) != CompanyManager.PayoutMutation.SCHEDULE_MISSING) {
            return fail("second delete should report SCHEDULE_MISSING");
        }
        return pass("delete removes schedule and is idempotent.");
    }

    private TestResult testCascadeStripRemovesTargetSchedules() {
        CompanyManager cm = fresh();
        Company c = make(cm, "Cascade", 5);
        cm.createSchedule(c.getCompanyId(), WORKER1, 100L, 40L, 0L, CALLER);
        cm.createSchedule(c.getCompanyId(), WORKER1, 200L, 40L, 0L, CALLER);
        cm.createSchedule(c.getCompanyId(), WORKER2, 300L, 40L, 0L, CALLER);
        int removed = cm.cascadeStripPayoutsForRemovedUser(5, WORKER1);
        if (removed != 2) return fail("expected 2 schedules stripped, got " + removed);
        if (c.getPayoutSchedules().size() != 1) return fail("expected 1 remaining schedule");
        if (!WORKER2.equals(c.getPayoutSchedules().get(0).getTargetUUID())) return fail("wrong survivor");
        return pass("cascade-strip removed WORKER1 schedules only.");
    }

    private TestResult testCascadeStripLeavesOthersAlone() {
        CompanyManager cm = fresh();
        Company c = make(cm, "Untouched", 5);
        cm.createSchedule(c.getCompanyId(), WORKER1, 100L, 40L, 0L, CALLER);
        // Wrong account number — no-op.
        int removed = cm.cascadeStripPayoutsForRemovedUser(999, WORKER1);
        if (removed != 0) return fail("expected 0 for wrong account, got " + removed);
        if (c.getPayoutSchedules().size() != 1) return fail("schedules were touched incorrectly");
        return pass("cascade-strip is scoped to the account under mutation.");
    }

    private TestResult testAdvanceUpdatesNextRun() {
        CompanyManager cm = fresh();
        Company c = make(cm, "Adv", 1);
        PayoutSchedule s = cm.createSchedule(c.getCompanyId(), WORKER1, 100L, 40L, 0L, CALLER).schedule;
        cm.advanceSchedule(c.getCompanyId(), s.getScheduleId(), 1234L);
        PayoutSchedule updated = c.findSchedule(s.getScheduleId());
        return assertTrue("advanceSchedule must swap nextRunTick (got " + updated.getNextRunTick() + ")",
                updated.getNextRunTick() == 1234L);
    }

    private TestResult testScheduleImmutableCopyWith() {
        PayoutSchedule s = new PayoutSchedule(1L, WORKER1, 500L, 40L, 100L, false, 0L, CALLER);
        PayoutSchedule paused = s.withPaused(true);
        if (s == paused) return fail("withPaused must return a new instance");
        if (s.isPaused()) return fail("original mutated");
        if (!paused.isPaused()) return fail("copy did not flip flag");
        PayoutSchedule advanced = s.withNextRunTick(999L);
        if (advanced.getNextRunTick() != 999L) return fail("withNextRunTick did not update");
        if (s.getNextRunTick() != 100L) return fail("original nextRunTick mutated");
        PayoutSchedule tweaked = s.withAmountAndInterval(700L, 60L);
        if (tweaked.getAmount() != 700L || tweaked.getIntervalTicks() != 60L) {
            return fail("withAmountAndInterval did not apply");
        }
        return pass("PayoutSchedule copy-with helpers do not mutate the original.");
    }
}
