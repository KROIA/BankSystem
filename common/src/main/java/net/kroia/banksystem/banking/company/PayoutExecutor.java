package net.kroia.banksystem.banking.company;

import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bank.BankStatus;
import net.kroia.banksystem.api.bank.ISyncServerBank;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.api.bankmanager.ISyncServerBankManager;
import net.kroia.banksystem.api.event.PayoutExecutedInfo;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.data.table.PayoutHistoryManager;
import net.kroia.banksystem.data.table.record.PayoutHistoryRecord;
import net.kroia.banksystem.data.table.record.TransactionLogRecord;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.util.BankSystemEvents;
import net.kroia.banksystem.util.ItemID;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Task #45 (v2.1.0) — recurring payout tick executor. Master-only.
 * <p>
 * Called every {@link #PAYOUT_TICK_INTERVAL} ticks from
 * {@code BankSystemModBackend.onServerTick}. Iterates every Company via
 * {@code CompanyManager.forEach}; for each schedule that is due and not paused, resolves the
 * source currency bank (company's bank account) and the target's currency bank, attempts
 * a transfer, and writes a {@code PayoutHistory} row with the outcome status. Advances the
 * schedule's {@code nextRunTick} even on failure so a broken schedule does not hammer.
 * <p>
 * Spec A.8/A.9/B.1–B.4 (v2.1.0):
 * <ul>
 *   <li>Typed {@link PayoutFailureReason} set at the actual failure site.</li>
 *   <li>Target player + account names snapshotted into the history row at write time.</li>
 *   <li>Explicit target account (spec B.1) with DEPOSIT-right verification.</li>
 *   <li>{@code DIVIDEND}-mode schedules split the amount across all shareholders
 *       proportional to holdings at fire time (spec B.2).</li>
 *   <li>Non-money currency items (spec B.3) — failure {@code CURRENCY_ITEM_MISSING}.</li>
 *   <li>Failed fires accumulate onto the schedule's missed-payout counter (spec B.4).</li>
 * </ul>
 */
public final class PayoutExecutor {

    /** Interval, in ticks, between payout scheduler evaluations. Default 20 ticks = 1s. */
    public static final long PAYOUT_TICK_INTERVAL = 20L;

    /**
     * Spec A.4 — last server tick observed by the executor. Lets ARRS read handlers
     * translate a schedule's absolute {@code nextRunTick} into a countdown for the UI.
     */
    private static volatile long lastObservedTick = 0L;

    public static long getLastObservedTick() { return lastObservedTick; }

    /** The master (re)starts and its tick counter resets to 0: call before the companies load. */
    public static void onMasterStart() { lastObservedTick = 0L; }

    /** Backend snapshot for logging (BankSystemLogger via Instances). Set on every tick. */
    private static volatile BankSystemModBackend.Instances backend;

    private static void logWarn(String msg) {
        BankSystemModBackend.Instances b = backend;
        if (b != null && b.LOGGER != null) b.LOGGER.warn("[PayoutExecutor] " + msg);
    }

    private static void logInfo(String msg) {
        BankSystemModBackend.Instances b = backend;
        if (b != null && b.LOGGER != null) b.LOGGER.info(msg);
    }

    /** BS-265: a raw fixed-point amount as the real amount plus the currency item, e.g. "9.99 banksystem:money". */
    private static String amountLabel(long raw, ItemID currency) {
        return net.kroia.banksystem.banking.bank.ServerBank.getFormattedAmountStatic(raw) + " " + currency.getName();
    }

    private PayoutExecutor() {}

    /**
     * Run one evaluation pass. Skips work when master state is not yet available (early
     * boot, shutdown). {@code nowTick} is a monotonic tick counter used against
     * {@link PayoutSchedule#getNextRunTick()}.
     */
    public static void tick(long nowTick, BankSystemModBackend.Instances instances) {
        if (instances == null) return;
        if (instances.isSlaveServer) return;
        backend = instances;
        lastObservedTick = nowTick;
        CompanyManager cm = CompanyManager.get();
        if (cm == null) return;
        if (instances.SERVER_BANK_MANAGER == null) return;
        ISyncServerBankManager bm = instances.SERVER_BANK_MANAGER.getSync();
        if (bm == null) return;

        long nowMs = System.currentTimeMillis();
        PayoutHistoryManager historyManager = instances.PAYOUT_HISTORY_MANAGER;
        BankSystemEvents events = (instances.SERVER_EVENTS instanceof BankSystemEvents bse) ? bse : null;
        List<PayoutHistoryRecord> pendingHistoryRows = new ArrayList<>();
        List<TransactionLogRecord> pendingLedgerRows = new ArrayList<>();
        List<PayoutExecutedInfo> pendingEvents = new ArrayList<>();

        cm.forEach(company -> runDue(cm, company, bm, nowTick, nowMs,
                pendingHistoryRows, pendingLedgerRows, pendingEvents));

        if (historyManager != null && !pendingHistoryRows.isEmpty()) {
            historyManager.save(pendingHistoryRows);
        }
        if (instances.TRANSACTION_LOG_MANAGER != null && !pendingLedgerRows.isEmpty()) {
            net.kroia.banksystem.banking.ledger.TransactionLedger.writeAll(pendingLedgerRows); // Task #115: runs the ledger hooks
        }
        if (events != null) {
            for (PayoutExecutedInfo info : pendingEvents) events.PAYOUT_EXECUTED.notifyListeners(info);
        }
    }

    /**
     * Run the due schedules of one company. History rows, ledger legs and events are collected
     * into the lists; the caller writes them. Public for the tests.
     */
    public static void runDue(CompanyManager cm, Company company, ISyncServerBankManager bm, long nowTick,
                              long nowMs, List<PayoutHistoryRecord> historyRows,
                              List<TransactionLogRecord> ledgerRows, List<PayoutExecutedInfo> events) {
        List<PayoutSchedule> schedules = new ArrayList<>(company.getPayoutSchedules());
        for (PayoutSchedule schedule : schedules) {
            if (schedule.isPaused()) continue;
            if (schedule.getNextRunTick() > nowTick) continue;
            Outcome outcome = executeOne(company, schedule, schedule.getAmount(), bm, nowMs, ledgerRows);
            boolean oneTime = schedule.getMode() == PayoutSchedule.Mode.ONE_TIME;
            // BS-293: a failing ONE_TIME schedule records its first failure and each change of reason only.
            OneTimeFailure previous = oneTime ? company.oneTimeFailures.get(schedule.getScheduleId()) : null;
            if (outcome.reason == null || previous == null || previous.reason() != outcome.reason) {
                PayoutHistoryRecord.Status status = outcome.reason == null
                        ? PayoutHistoryRecord.Status.OK : outcome.reason.toStatus();
                historyRows.add(PayoutHistoryRecord.of(
                        company.getCompanyId(), schedule.getScheduleId(),
                        company.getBankAccountNr(), schedule.getTargetUUID(),
                        schedule.getAmount(), nowMs, status,
                        outcome.targetPlayerName, outcome.targetAccountName,
                        schedule.getCurrencyItem(), PayoutHistoryRecord.Type.NORMAL));
                events.add(new PayoutExecutedInfo(company.getCompanyId(),
                        schedule.getScheduleId(), company.getBankAccountNr(),
                        schedule.getTargetUUID(), schedule.getAmount(), status, nowMs));
            }
            if (!oneTime) {
                if (outcome.reason != null && !outcome.receiverFrozen) {
                    // Spec B.4 — accumulate the missed execution (not for ONE_TIME).
                    cm.recordMissedExecution(company.getCompanyId(), schedule.getScheduleId(),
                            schedule.getAmount());
                }
                cm.advanceSchedule(company.getCompanyId(), schedule.getScheduleId(),
                        nowTick + schedule.getIntervalTicks());
            } else if (outcome.reason == null || outcome.receiverFrozen) {
                // Feature C — ONE_TIME success (or skipped, BS-362): self-delete (also drops its failure state).
                cm.deleteSchedule(company.getCompanyId(), schedule.getScheduleId());
            } else {
                // BS-293: ONE_TIME failure retries with a growing delay instead of every second.
                int failures = previous == null ? 1 : previous.count() + 1;
                company.oneTimeFailures.put(schedule.getScheduleId(), new OneTimeFailure(outcome.reason, failures));
                cm.advanceSchedule(company.getCompanyId(), schedule.getScheduleId(),
                        nowTick + oneTimeRetryDelay(failures));
            }
        }
    }

    /** BS-293: first retry delay of a failing ONE_TIME schedule (5 s); doubles per failure. */
    public static final long ONE_TIME_RETRY_TICKS = 100L;
    /** BS-293: longest wait between two tries of a failing ONE_TIME schedule (5 min). */
    public static final long ONE_TIME_RETRY_MAX_TICKS = 6000L;

    /** BS-293: consecutive failures of a ONE_TIME schedule, kept on its Company in memory (a restart starts over). */
    record OneTimeFailure(PayoutFailureReason reason, int count) {}

    /** BS-293: wait after {@code failures} consecutive failures: 5 s, 10 s, 20 s ... capped at 5 min. */
    public static long oneTimeRetryDelay(int failures) {
        return Math.min(ONE_TIME_RETRY_MAX_TICKS, ONE_TIME_RETRY_TICKS << Math.min(Math.max(failures, 1) - 1, 10));
    }

    /**
     * Result of one execution attempt — {@code reason == null} means success.
     * Name snapshots are resolved best-effort even on failure (spec A.9).
     */
    public static final class Outcome {
        public final @Nullable PayoutFailureReason reason;
        public final String targetPlayerName;
        public final String targetAccountName;

        /** BS-362: the receiver is frozen. The money stays with the company: not counted as missed, not retried. */
        public final boolean receiverFrozen;

        Outcome(@Nullable PayoutFailureReason reason, String targetPlayerName, String targetAccountName) {
            this(reason, targetPlayerName, targetAccountName, false);
        }

        Outcome(@Nullable PayoutFailureReason reason, String targetPlayerName, String targetAccountName, boolean receiverFrozen) {
            this.reason = reason;
            this.receiverFrozen = receiverFrozen;
            this.targetPlayerName = targetPlayerName == null ? "" : targetPlayerName;
            this.targetAccountName = targetAccountName == null ? "" : targetAccountName;
        }
    }

    /**
     * Execute a single transfer of {@code amount} for {@code schedule} (mode-aware).
     * Shared between the scheduled tick path and the manual catch-up ARRS handler
     * (spec B.4 — catch-up re-runs the same transfer logic with a caller-chosen amount).
     */
    public static Outcome executeOne(Company company, PayoutSchedule schedule, long amount,
                                     ISyncServerBankManager bm, long nowMs,
                                     List<TransactionLogRecord> ledgerRows) {
        if (schedule.getMode() == PayoutSchedule.Mode.DIVIDEND) {
            return executeDividend(company, schedule, amount, bm, nowMs, ledgerRows);
        }
        return executeFixed(company, schedule, amount, bm, nowMs, ledgerRows);
    }

    /**
     * BS-233: the two ledger legs of one payout / dividend transfer, written like a transfer
     * ({@code ServerBank.logTransferLedger}): {@code -amount} on the paying account, {@code +amount}
     * on the receiver, each naming the other account, with the run's shared {@code ref} and the
     * bank balance (free + locked) after the move. Call after the transfer succeeded.
     */
    public static void addLegs(List<TransactionLogRecord> rows, net.kroia.banksystem.api.ledger.LedgerType type,
                               short item, long amount, net.kroia.banksystem.api.ledger.LedgerActor actor,
                               int companyId, long nowMs, String ref, @Nullable String note,
                               int sourceAccountNr, ISyncServerBank sourceBank,
                               int targetAccountNr, ISyncServerBank targetBank) {
        rows.add(TransactionLogRecord.ofAt(sourceAccountNr, type, item, -amount, actor, targetAccountNr, companyId,
                nowMs, ref, note, sourceBank.getTotalBalance()));
        rows.add(TransactionLogRecord.ofAt(targetAccountNr, type, item, amount, actor, sourceAccountNr, companyId,
                nowMs, ref, note, targetBank.getTotalBalance()));
    }

    /** BS-233: scheduled payouts and their catch-ups are done by the system on behalf of the company. */
    public static net.kroia.banksystem.api.ledger.LedgerActor companyActor(Company company) {
        return new net.kroia.banksystem.api.ledger.LedgerActor(null, company.getName(),
                net.kroia.banksystem.api.ledger.LedgerActor.Source.SYSTEM);
    }

    private static String scheduleNote(PayoutSchedule schedule) {
        return "Payout schedule #" + schedule.getScheduleId();
    }

    /** Resolve the payout currency's ItemID ({@code 0} short → money). */
    private static @Nullable ItemID resolveCurrency(PayoutSchedule schedule) {
        if (schedule.isMoneyCurrency()) return MoneyItem.getItemID();
        // Task #57b — "unset" sentinel means no currency configured: refuse (null → CURRENCY_ITEM_MISSING).
        if (schedule.getCurrencyItem() == Company.CURRENCY_UNSET) return null;
        return new ItemID(schedule.getCurrencyItem());
    }

    private static Outcome executeFixed(Company company, PayoutSchedule schedule, long amount,
                                        ISyncServerBankManager bm, long nowMs,
                                        List<TransactionLogRecord> ledgerRows) {
        UUID target = schedule.getTargetUUID();
        if (target == null) return new Outcome(PayoutFailureReason.TARGET_NOT_FOUND, "", "");
        User targetUser = bm.getUserByUUID(target);
        String playerName = targetUser != null ? targetUser.getName()
                : (schedule.getTargetPlayerName().isEmpty() ? target.toString() : schedule.getTargetPlayerName());

        IServerBankAccount targetAccount;
        if (schedule.getTargetAccountNr() != PayoutSchedule.NO_TARGET_ACCOUNT) {
            targetAccount = bm.getBankAccount(schedule.getTargetAccountNr());
        } else {
            targetAccount = bm.getPersonalBankAccount(target);
        }
        if (targetAccount == null) {
            return new Outcome(PayoutFailureReason.TARGET_NOT_FOUND, playerName,
                    schedule.getTargetAccountName());
        }
        String accountName = targetAccount.getAccountName();
        // Spec B.1 — explicit target accounts require the target to hold DEPOSIT right.
        if (schedule.getTargetAccountNr() != PayoutSchedule.NO_TARGET_ACCOUNT
                && !targetAccount.hasPermission(target, BankPermission.DEPOSIT)) {
            return new Outcome(PayoutFailureReason.TARGET_NO_DEPOSIT_RIGHT, playerName, accountName);
        }

        IServerBankAccount sourceAccount = bm.getBankAccount(company.getBankAccountNr());
        if (sourceAccount == null) return new Outcome(PayoutFailureReason.UNKNOWN, playerName, accountName);
        if (net.kroia.banksystem.banking.ledger.AccountFreeze.isFrozen(company.getBankAccountNr())) // Task #117
            return new Outcome(PayoutFailureReason.ACCOUNT_FROZEN, playerName, accountName);
        if (net.kroia.banksystem.banking.ledger.AccountFreeze.isFrozen(targetAccount.getAccountNumber())) // BS-362
            return new Outcome(PayoutFailureReason.ACCOUNT_FROZEN, playerName, accountName, true);

        ItemID currency = resolveCurrency(schedule);
        boolean money = schedule.isMoneyCurrency();
        if (currency == null) {
            return new Outcome(money ? PayoutFailureReason.UNKNOWN
                    : PayoutFailureReason.CURRENCY_ITEM_MISSING, playerName, accountName);
        }
        ISyncServerBank sourceBank = sourceAccount.getBank(currency);
        if (sourceBank == null) {
            return new Outcome(money ? PayoutFailureReason.INSUFFICIENT_FUNDS
                    : PayoutFailureReason.CURRENCY_ITEM_MISSING, playerName, accountName);
        }
        // BUG 4 fix (v2.1.0) — auto-create the receiver's item bank if it doesn't
        // exist yet. Deposit permission was already verified above; a missing item
        // bank on the target should NEVER surface as CURRENCY_ITEM_MISSING.
        ISyncServerBank targetBank = targetAccount.getBank(currency);
        if (targetBank == null) {
            targetBank = targetAccount.getOrCreateBank(currency);
            if (targetBank == null) {
                return new Outcome(PayoutFailureReason.TARGET_NOT_FOUND, playerName, accountName);
            }
        }
        if (sourceBank.getBalance() < amount) {
            return new Outcome(money ? PayoutFailureReason.INSUFFICIENT_FUNDS
                    : PayoutFailureReason.CURRENCY_ITEM_MISSING, playerName, accountName);
        }
        final ISyncServerBank finalTargetBank = targetBank;
        BankStatus status = net.kroia.banksystem.banking.ledger.TransactionLedger.withoutTransferLog(() -> sourceBank.transfer(amount, finalTargetBank));
        if (status != BankStatus.SUCCESS) {
            return new Outcome(money ? PayoutFailureReason.INSUFFICIENT_FUNDS
                    : PayoutFailureReason.CURRENCY_ITEM_MISSING, playerName, accountName);
        }
        // TransactionLog PAYOUT rows — one on the source account (out), one on the target (in).
        addLegs(ledgerRows, net.kroia.banksystem.api.ledger.LedgerType.PAYOUT, currency.getShort(), amount,
                companyActor(company), company.getCompanyId(), nowMs, UUID.randomUUID().toString(), scheduleNote(schedule),
                company.getBankAccountNr(), sourceBank, targetAccount.getAccountNumber(), finalTargetBank);
        return new Outcome(null, playerName, accountName);
    }

    /**
     * Spec B.2 — dividend-mode execution: {@code amount} is a total, split across all
     * accounts holding the company's stamped share proportional to their holdings at
     * fire time (mirrors {@link net.kroia.banksystem.banking.share.DividendPayer}'s
     * snapshot-then-transfer pattern, but with a fixed total instead of per-share).
     */
    private static Outcome executeDividend(Company company, PayoutSchedule schedule, long amount,
                                           ISyncServerBankManager bm, long nowMs,
                                           List<TransactionLogRecord> ledgerRows) {
        String dividendName = "Shareholders";
        // BS-235: more shares banked than stamped -> skip until an admin acknowledges; schedule stays
        if (company.isShareExcessOpen()) return new Outcome(PayoutFailureReason.SHARES_UNDER_REVIEW, dividendName, "");
        int companyAccountNr = company.getBankAccountNr();
        // BS-238: every share variant counts; one entry per account (free + locked, raw units).
        List<long[]> snapshots = new ArrayList<>(); // {accountNr, shares}
        long totalShares = 0L;
        for (java.util.Map.Entry<Integer, Long> e : CompanyStatsQuery.sharesRawPerAccount(bm, company.getCompanyId()).entrySet()) {
            int accountNr = e.getKey();
            long shares = e.getValue();
            if (accountNr == companyAccountNr || shares <= 0L) continue;
            snapshots.add(new long[]{accountNr, shares});
            totalShares += shares;
        }
        if (totalShares == 0L || snapshots.isEmpty()) {
            return new Outcome(PayoutFailureReason.TARGET_NOT_FOUND, dividendName, "");
        }

        IServerBankAccount sourceAccount = bm.getBankAccount(companyAccountNr);
        if (sourceAccount == null) return new Outcome(PayoutFailureReason.UNKNOWN, dividendName, "");
        if (net.kroia.banksystem.banking.ledger.AccountFreeze.isFrozen(companyAccountNr)) // Task #117
            return new Outcome(PayoutFailureReason.ACCOUNT_FROZEN, dividendName, "");
        ItemID currency = resolveCurrency(schedule);
        boolean money = schedule.isMoneyCurrency();
        if (currency == null) {
            return new Outcome(money ? PayoutFailureReason.UNKNOWN
                    : PayoutFailureReason.CURRENCY_ITEM_MISSING, dividendName, "");
        }
        ISyncServerBank sourceBank = sourceAccount.getBank(currency);
        if (sourceBank == null || sourceBank.getBalance() < amount) {
            return new Outcome(money ? PayoutFailureReason.INSUFFICIENT_FUNDS
                    : PayoutFailureReason.CURRENCY_ITEM_MISSING, dividendName, "");
        }

        short currencyShort = currency.getShort();
        String runRef = UUID.randomUUID().toString(); // BS-233: one ref for every leg of this run
        int paidHolders = 0;
        int frozenHolders = 0;
        long paidTotal = 0L;
        for (long[] snap : snapshots) {
            int accountNr = (int) snap[0];
            long shares = snap[1];
            long payAmount;
            try {
                payAmount = Math.multiplyExact(amount, shares) / totalShares;
            } catch (ArithmeticException e) {
                // Overflow-safe fallback: proportional via double, floored.
                payAmount = (long) Math.floor((double) amount * ((double) shares / (double) totalShares));
            }
            if (payAmount <= 0L) {
                logWarn("dividend schedule " + schedule.getScheduleId() + " company "
                        + company.logLabel() + ": holder account " + accountNr
                        + " share " + shares + "/" + totalShares
                        + " rounds to 0 for amount " + amountLabel(amount, currency) + " — skipped");
                continue;
            }
            IServerBankAccount targetAccount = bm.getBankAccount(accountNr);
            if (targetAccount == null) continue;
            if (net.kroia.banksystem.banking.ledger.AccountFreeze.isFrozen(accountNr)) { // BS-362: its share stays with the company
                frozenHolders++;
                continue;
            }
            // BUG 4 fix (v2.1.0) — auto-create the holder's item bank on demand so
            // dividend distribution can always deposit to a valid target.
            ISyncServerBank targetBank = targetAccount.getBank(currency);
            if (targetBank == null) {
                targetBank = targetAccount.getOrCreateBank(currency);
            }
            if (targetBank == null) {
                logWarn("dividend schedule " + schedule.getScheduleId() + " company "
                        + company.logLabel() + ": holder account " + accountNr
                        + " could not create a bank for the payout currency — skipped");
                continue;
            }
            final ISyncServerBank finalTargetBank = targetBank;
            final long finalPayAmount = payAmount;
            BankStatus status = net.kroia.banksystem.banking.ledger.TransactionLedger.withoutTransferLog(() -> sourceBank.transfer(finalPayAmount, finalTargetBank));
            if (status != BankStatus.SUCCESS) {
                logWarn("dividend schedule " + schedule.getScheduleId() + " company "
                        + company.logLabel() + ": transfer of " + amountLabel(payAmount, currency)
                        + " to account " + accountNr + " failed with status " + status);
                continue;
            }
            paidHolders++;
            paidTotal += payAmount;
            addLegs(ledgerRows, net.kroia.banksystem.api.ledger.LedgerType.DIVIDEND, currencyShort, payAmount,
                    companyActor(company), company.getCompanyId(), nowMs, runRef, scheduleNote(schedule),
                    companyAccountNr, sourceBank, accountNr, finalTargetBank);
        }
        // BUG 4 fix (v2.1.0) — a run that moved no money must not report success.
        // Previously every transfer inside the loop could silently skip (rounding
        // to 0, missing target bank, failed transfer) and the schedule still wrote
        // an OK history row while no balance changed anywhere.
        if (paidHolders == 0 && frozenHolders > 0)
            return new Outcome(PayoutFailureReason.ACCOUNT_FROZEN, dividendName, "", true);
        if (paidHolders == 0) {
            logWarn("dividend schedule " + schedule.getScheduleId() + " company "
                    + company.logLabel() + ": no holder received a payment (amount="
                    + amountLabel(amount, currency) + ", totalShares=" + totalShares + ") — reporting failure");
            return new Outcome(money ? PayoutFailureReason.INSUFFICIENT_FUNDS
                    : PayoutFailureReason.CURRENCY_ITEM_MISSING, dividendName, "");
        }
        logInfo("dividend schedule " + schedule.getScheduleId() + " company "
                + company.logLabel() + ": paid " + amountLabel(paidTotal, currency) + " to " + paidHolders + " holder(s)");
        // Task #52 (v2.1.0) — record the scheduled dividend event for history.
        try {
            BankSystemModBackend.Instances b = backend;
            if (b != null && b.DIVIDEND_HISTORY_STORE != null) {
                b.DIVIDEND_HISTORY_STORE.insert(new DividendEvent(
                        company.getCompanyId(), (int) schedule.getScheduleId(), nowMs,
                        currencyShort, 0L, paidTotal, paidHolders, "SCHEDULE"));
            }
        } catch (Throwable t) {
            logWarn("Failed to record dividend history: " + t.getMessage());
        }
        return new Outcome(null, dividendName, "");
    }
}
