package net.kroia.banksystem.banking.company;

import net.kroia.modutilities.NbtCompat;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bankmanager.IServerBankManager;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.modutilities.persistence.ServerSaveableChunked;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.function.Consumer;

/**
 * Master-only registry of {@link Company} objects. Owns:
 * <ul>
 *   <li>Three in-memory indices — by id, by bank account nr, by lower-cased name.</li>
 *   <li>Monotonic {@code nextCompanyId}.</li>
 *   <li>Chunked NBT save/load matching {@code ServerBankManager}'s pattern
 *       (see {@code BankSystemDataHandler#save_bank/load_bank}).</li>
 *   <li>The founder-check callback consulted by
 *       {@link net.kroia.banksystem.banking.bankaccount.ServerBankAccount}'s
 *       four-arg {@code enforceManageInvariant} — a founder can never lose MANAGE.</li>
 * </ul>
 *
 * <p>Slaves never touch Company NBT on disk — that's enforced at the {@code
 * BankSystemDataHandler} call site, which only invokes {@link #save(Map)} /
 * {@link #load(Map)} on master. All slave-side reads and writes forward through the
 * ARRS {@code AsyncCompanyManager}.
 */
public final class CompanyManager implements ServerSaveableChunked {

    private static CompanyManager INSTANCE;

    /** {@link BankSystemModBackend.Instances} for logger access — pattern copied from {@code ServerBankManager}. */
    private static BankSystemModBackend.Instances BACKEND_INSTANCES;

    public static void setBackend(BankSystemModBackend.Instances backend) {
        BACKEND_INSTANCES = backend;
    }

    /**
     * Installs the singleton and (once installed) wires the founder-invariant callback
     * into {@link net.kroia.banksystem.banking.bankaccount.ServerBankAccount}. Called from
     * {@code BankSystemModBackend} initialization alongside the other managers.
     */
    public static void install() {
        if (INSTANCE == null) {
            INSTANCE = new CompanyManager();
        }
        net.kroia.banksystem.banking.bankaccount.ServerBankAccount.setFounderChecker(
                (accountNr, uuid) -> {
                    CompanyManager mgr = get();
                    if (mgr == null) return false;
                    return mgr.isFounderOf(accountNr, uuid);
                });
    }

    /** Drops the singleton on server stop so a new world never inherits the previous world's companies. */
    public static void uninstall() {
        INSTANCE = null;
    }

    /** Test hook: puts a saved instance back (e.g. after {@link #uninstall()}). */
    public static void restoreForTest(@Nullable CompanyManager saved) {
        INSTANCE = saved;
    }

    /** {@code null} on slave servers or before install. */
    @Nullable
    public static CompanyManager get() {
        return INSTANCE;
    }

    /**
     * Test hook — resets the singleton to a fresh empty instance so persistence tests
     * are hermetic. Also re-wires the founder callback. Not for production use.
     */
    public static CompanyManager resetForTest() {
        INSTANCE = new CompanyManager();
        install();
        return INSTANCE;
    }

    // ------------------------------------------------------------------
    // Indices
    // ------------------------------------------------------------------
    private final Map<Integer, Company> byId = new HashMap<>();
    private final Map<Integer, Company> byBankAccount = new HashMap<>();
    private final Map<String, Company> byNameLower = new HashMap<>();

    private int nextCompanyId = 1;

    /**
     * When set, {@link #getBankManager()} reports "no bank manager" instead of
     * resolving the live server singleton. Unit tests construct throwaway
     * managers and reference synthetic bank account numbers; without this they
     * would be validated against the running world, where only the accounts of
     * actually-joined players exist. See {@link #detachBankManager()}.
     */
    private boolean bankManagerDetached = false;

    /**
     * Detach this instance from the live bank manager — unit-test seam, never
     * called in production. Once detached, bank-account existence checks and
     * permission grants are skipped, which is the "bank manager unavailable"
     * branch the validation paths already handle.
     */
    public void detachBankManager() {
        bankManagerDetached = true;
    }

    /**
     * Task #51 (v2.1.0) — reverse index of Share Stamper bindings per company.
     * <p>
     * Persisted to NBT via {@link #save(Map)} / {@link #load(Map)} under the
     * {@code stamper_bindings} list tag so the Shares-tab list survives a world
     * reload even when the stamper chunks are not currently loaded. At runtime
     * the index is also maintained by {@link net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity}
     * load/setLevel/unbind hooks (register on chunk load, unregister on unbind
     * or when the block is removed, not on chunk unload: BS-363). Entries carry dimension so cross-dimension stampers with
     * colliding {@link BlockPos} do not collapse into one.
     */
    public record StamperBinding(BlockPos pos, String dim) {
        public StamperBinding {
            pos = pos.immutable();
            dim = dim == null ? "" : dim;
        }
    }
    private final Map<Integer, Set<StamperBinding>> stamperBindings = new HashMap<>();

    /**
     * Task #55: persistence dirty flag for the {@code Companies/} save unit. Set true by
     * every runtime mutation of the persisted state (company create/delete, description /
     * currency / founder / share-visuals / share-count changes, payout-schedule add / update
     * / pause / delete / advance, stamper-binding register / unregister). Read by
     * {@code BankSystemDataHandler.save_companies(boolean)} on the timer path and reset after
     * a confirmed successful write. Deliberately NOT set from {@link #load(Map)} so a freshly
     * loaded, unmutated world stays clean and the first timer save skips it.
     */
    private boolean persistDirty = false;

    /** Task #55: mark the Companies save unit dirty (a persisted-state mutation occurred). */
    public void markPersistDirty() { persistDirty = true; }
    /** Task #55: @return whether the Companies save unit has unsaved changes. */
    public boolean isPersistDirty() { return persistDirty; }
    /** Task #55: clear the flag — called by the data handler after a successful write. */
    public void clearPersistDirty() { persistDirty = false; }

    /** Public for test injection. */
    public CompanyManager() {}

    // ------------------------------------------------------------------
    // Public API (spec §1)
    // ------------------------------------------------------------------

    /** Result of {@link #createCompany}. */
    public enum CreateResult {
        OK,
        NAME_TAKEN,
        INVALID_NAME,
        INVALID_MAX_SUPPLY,
        BANK_ACCOUNT_MISSING,
        BANK_ACCOUNT_ALREADY_HAS_COMPANY,
        /** Task #58 — caller already founds the max number of companies allowed per player. */
        PER_PLAYER_COMPANY_LIMIT,
        /** Task #58 — caller is already at the per-player bank-account cap (a company create needs a slot). */
        PER_PLAYER_ACCOUNT_LIMIT
    }

    public static final class CreateOutcome {
        public final CreateResult result;
        @Nullable public final Company company;

        public CreateOutcome(CreateResult result, @Nullable Company company) {
            this.result = result;
            this.company = company;
        }
    }

    /**
     * Create a Company. Founders start with the single caller UUID. Validates:
     * <ul>
     *   <li>{@code name} non-empty and not currently taken (case-insensitive).</li>
     *   <li>{@code maxSupply > 0 && maxSupply <= 1_000_000_000}.</li>
     *   <li>{@code bankAccountNr} corresponds to a live bank account.</li>
     *   <li>The bank account is not already bound to another Company.</li>
     * </ul>
     */
    public CreateOutcome createCompany(String name, int bankAccountNr, UUID callerUUID, long maxSupply) {
        if (name == null || name.isBlank()) return new CreateOutcome(CreateResult.INVALID_NAME, null);
        if (maxSupply <= 0 || maxSupply > 1_000_000_000L) {
            return new CreateOutcome(CreateResult.INVALID_MAX_SUPPLY, null);
        }
        String key = name.toLowerCase(Locale.ROOT);
        if (byNameLower.containsKey(key)) {
            return new CreateOutcome(CreateResult.NAME_TAKEN, null);
        }
        if (byBankAccount.containsKey(bankAccountNr)) {
            return new CreateOutcome(CreateResult.BANK_ACCOUNT_ALREADY_HAS_COMPANY, null);
        }
        // Bank-account existence check — the manager may be null in unit tests.
        IServerBankManager bankManager = getBankManager();
        if (bankManager != null && bankManager.getBankAccount(bankAccountNr) == null) {
            return new CreateOutcome(CreateResult.BANK_ACCOUNT_MISSING, null);
        }

        // Task #58 — per-player caps. Both gates run here so they cover the master direct
        // path AND the slave→master ARRS dispatch (both call createCompany). The caller's
        // just-created bank account is NOT yet counted: its creatorUUID is set only after a
        // successful create, so the account-count gate correctly excludes the in-flight slot.
        if (callerUUID != null) {
            int companyCap = perPlayerCompanyCap();
            if (companyCap >= 0 && listCompaniesFounderedBy(callerUUID).size() >= companyCap) {
                return new CreateOutcome(CreateResult.PER_PLAYER_COMPANY_LIMIT, null);
            }
            int accountCap = perPlayerAccountCap();
            if (accountCap >= 0 && bankManager != null
                    && bankManager.countAccountsCreatedBy(callerUUID) >= accountCap) {
                return new CreateOutcome(CreateResult.PER_PLAYER_ACCOUNT_LIMIT, null);
            }
        }

        Set<UUID> founders = new HashSet<>();
        if (callerUUID != null) founders.add(callerUUID);

        int id = nextCompanyId++;
        Company company = new Company(id, name, bankAccountNr, maxSupply,
                System.currentTimeMillis(), "", founders, 0L, ShareVisuals.EMPTY, new ArrayList<>());
        byId.put(id, company);
        byBankAccount.put(bankAccountNr, company);
        byNameLower.put(key, company);
        markPersistDirty(); // Task #55
        if (bankManager != null && callerUUID != null) {
            IServerBankAccount account = bankManager.getBankAccount(bankAccountNr);
            if (account != null) {
                account.setPermission(callerUUID, BankPermission.getAllPermissions());
            }
        }
        if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.LOGGER != null)
            BACKEND_INSTANCES.LOGGER.info(net.kroia.banksystem.util.async_function_forwarding.AsyncForwardingRequest.tryGetPlayerName(callerUUID)
                    + " created company \"" + name + "\" (#" + id + ")");

        // Auto-register and allow the stamped share for this company so players can deposit it.
        // Each company's share is uniquely identified by its company_id data component.
        try {
            net.minecraft.world.item.Item stampedShareItem =
                    net.kroia.banksystem.minecraft.item.BankSystemItems.STAMPED_SHARE.get();
            if (stampedShareItem != null && bankManager != null) {
                net.minecraft.world.item.ItemStack shareStack =
                        net.kroia.banksystem.minecraft.item.custom.share.StampedShareItem
                                .ofCompany(stampedShareItem, id);
                net.kroia.banksystem.util.ItemID shareItemID =
                        net.kroia.banksystem.util.ItemIDManager
                                .registerItemStackServerSide_direct(shareStack);
                if (shareItemID != null && shareItemID.isValid()) {
                    bankManager.allowItemID(shareItemID);
                }
            }
        } catch (Throwable t) {
            if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.LOGGER != null) {
                BACKEND_INSTANCES.LOGGER.warn("[CompanyManager] Failed to auto-allow stamped share for company #"
                        + id + ": " + t.getMessage());
            }
        }

        return new CreateOutcome(CreateResult.OK, company);
    }

    /** Removes the Company object; underlying bank account is untouched. */
    public boolean deleteCompany(int companyId) {
        Company company = byId.remove(companyId);
        if (company == null) return false;
        byBankAccount.remove(company.getBankAccountNr());
        byNameLower.remove(company.getName().toLowerCase(Locale.ROOT));
        markPersistDirty(); // Task #55
        info("Deleted company #" + companyId + " '" + company.getName() + "'");
        return true;
    }

    /** Case-insensitive uniqueness probe. */
    public boolean isNameTaken(String name) {
        if (name == null) return false;
        return byNameLower.containsKey(name.toLowerCase(Locale.ROOT));
    }

    @Nullable public Company getById(int companyId) { return byId.get(companyId); }
    @Nullable public Company getByBankAccount(int accountNr) { return byBankAccount.get(accountNr); }
    @Nullable public Company getByName(String name) {
        if (name == null) return null;
        return byNameLower.get(name.toLowerCase(Locale.ROOT));
    }

    /** True iff {@code uuid} is a founder of the Company bound to {@code accountNr}. */
    public boolean isFounderOf(int accountNr, UUID uuid) {
        Company c = byBankAccount.get(accountNr);
        return c != null && c.isFounder(uuid);
    }

    /** Result of {@link #transferFounder}. */
    public enum TransferResult { OK, COMPANY_MISSING, NOT_A_FOUNDER, ALREADY_A_FOUNDER, NOT_A_WORKER }

    /**
     * Removes {@code from} from the founder set, adds {@code to}, and mirrors the change
     * on the bound bank account's MANAGE bit. {@code to} must already be a worker (a user
     * of the company's bank account, the Workers tab list), else {@link TransferResult#NOT_A_WORKER}.
     * Bank-account checks and updates are best-effort — if the bank manager is unavailable
     * (test harness), only the founder set is mutated.
     */
    public TransferResult transferFounder(int companyId, UUID from, UUID to) {
        Company company = byId.get(companyId);
        if (company == null) return TransferResult.COMPANY_MISSING;
        if (from == null || !company.isFounder(from)) return TransferResult.NOT_A_FOUNDER;
        if (to != null && company.isFounder(to)) return TransferResult.ALREADY_A_FOUNDER;
        IServerBankManager bankManager = getBankManager();
        IServerBankAccount account = bankManager == null ? null : bankManager.getBankAccount(company.getBankAccountNr());
        if (to != null && account != null && !account.hasUser(to)) return TransferResult.NOT_A_WORKER;

        company.removeFounder(from);
        if (to != null) company.addFounder(to);
        markPersistDirty(); // Task #55

        if (account != null) {
            // Grant MANAGE to the new founder (if any) on the bank account.
            if (to != null) account.setPermission(to, account.getPermission(to) | BankPermission.MANAGE.getValue());
            // Strip MANAGE from the departing founder (leave other bits if any).
            if (account.hasUser(from)) {
                int mask = account.getPermission(from);
                int stripped = mask & ~BankPermission.MANAGE.getValue();
                account.setPermission(from, stripped);
            }
        }
        info("Transferred founder of company " + company.logLabel() + " from " + from + " to " + to);
        return TransferResult.OK;
    }

    /**
     * Task #46 (v2.1.0) — MANAGE-gated update of a Company's {@link ShareVisuals}.
     * Permission gating happens at the ARRS entry point (see {@code AsyncCompanyManager});
     * this method is the pure mutator. Master-only.
     *
     * @return {@code true} when the Company exists and was updated; {@code false} otherwise.
     */
    /**
     * Task #47 (v2.1.0) — increment {@link Company#getTotalSharesIssued()} by one,
     * capped by {@link Company#getMaxSupply()}. Master-only; broadcasts a supply update
     * on success. Returns {@code false} if company is missing or cap reached.
     */
    public boolean stampShare(int companyId) {
        Company company = byId.get(companyId);
        if (company == null) return false;
        long cur = company.getTotalSharesIssued();
        if (cur + 1 > company.getMaxSupply()) return false;
        company.setTotalSharesIssued(cur + 1);
        markPersistDirty(); // Task #55
        broadcastSupply(companyId, cur + 1);
        return true;
    }

    /**
     * Task #47 (v2.1.0) — decrement {@link Company#getTotalSharesIssued()} by one,
     * floored at zero. Master-only; broadcasts a supply update on success. Returns
     * {@code false} if company is missing or supply already zero.
     */
    public boolean redeemShare(int companyId) {
        Company company = byId.get(companyId);
        if (company == null) return false;
        long cur = company.getTotalSharesIssued();
        if (cur <= 0L) {
            // Task v2.1.0 — hardening: totalSharesIssued was 0 but a valid stamped share
            // was presented for redemption. Warn (possible share duplication somewhere
            // in the world) but still succeed so the item conversion proceeds.
            if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.LOGGER != null) {
                BACKEND_INSTANCES.LOGGER.warn("[Stamper] redeem underflow for company "
                        + companyId + "/" + company.getName()
                        + ": totalSharesIssued was 0. Possible share duplication elsewhere in the world.");
            }
            return true;
        }
        company.setTotalSharesIssued(cur - 1);
        markPersistDirty(); // Task #55
        broadcastSupply(companyId, cur - 1);
        return true;
    }

    /** BS-235: stores the share integrity state of a company (see {@link ShareIntegrity}). Master-only. */
    public void setShareState(int companyId, long consistentTs, long excessLevel, boolean excessOpen) {
        Company company = byId.get(companyId);
        if (company != null && company.setShareState(consistentTs, excessLevel, excessOpen)) markPersistDirty();
    }

    /**
     * BS-234 — an admin destroyed {@code count} shares held by the company's own account:
     * lower {@link Company#getTotalSharesIssued()} by that count, floored at zero.
     * Master-only; broadcasts a supply update. Returns {@code false} if the company is missing.
     */
    public boolean destroyShares(int companyId, long count) {
        Company company = byId.get(companyId);
        if (company == null || count <= 0) return false;
        long next = Math.max(0L, company.getTotalSharesIssued() - count);
        company.setTotalSharesIssued(next);
        markPersistDirty();
        broadcastSupply(companyId, next);
        return true;
    }

    private static void broadcastSupply(int companyId, long total) {
        net.minecraft.server.MinecraftServer server = dev.architectury.utils.GameInstance.getServer();
        if (server == null) return;
        net.kroia.banksystem.networking.general.S2CCompanyVisualSupplyUpdatePacket
                .broadcast(server, companyId, total);
    }

    public boolean updateShareVisuals(int companyId, ShareVisuals visuals) {
        Company company = byId.get(companyId);
        if (company == null) return false;
        company.setShareVisuals(visuals == null ? ShareVisuals.EMPTY : visuals);
        markPersistDirty(); // Task #55
        return true;
    }

    public boolean updateDescription(int companyId, String newDescription) {
        Company company = byId.get(companyId);
        if (company == null) return false;
        company.setDescription(newDescription);
        markPersistDirty(); // Task #55
        return true;
    }

    public boolean updateCompanyCurrency(int companyId, short currency) {
        Company company = byId.get(companyId);
        if (company == null) return false;
        company.setCompanyCurrency(currency);
        markPersistDirty(); // Task #55
        return true;
    }

    // ------------------------------------------------------------------
    // Task #45 (v2.1.0) — Payout schedule CRUD on Company NBT.
    // ------------------------------------------------------------------

    /** Hard-floor per spec Open Items — no schedule may run more frequently than once per second. */
    public static final long MIN_INTERVAL_TICKS = 20L;
    /** BS-373: 100 years; far longer and {@code tick + interval} overflows, so the payout would always be due. */
    public static final long MAX_INTERVAL_TICKS = 100L * 365 * 24 * 60 * 60 * 20;
    private static boolean badInterval(long ticks) { return ticks < MIN_INTERVAL_TICKS || ticks > MAX_INTERVAL_TICKS; }

    public enum PayoutMutation { OK, COMPANY_MISSING, SCHEDULE_MISSING, INVALID_INPUT }

    public static final class ScheduleCreateOutcome {
        public final PayoutMutation result;
        @Nullable public final PayoutSchedule schedule;
        public ScheduleCreateOutcome(PayoutMutation result, @Nullable PayoutSchedule schedule) {
            this.result = result;
            this.schedule = schedule;
        }
    }

    /**
     * Create a new payout schedule on {@code companyId}. Enforces the minimum-interval
     * hard-floor ({@link #MIN_INTERVAL_TICKS}). {@code amount > 0} required.
     */
    public ScheduleCreateOutcome createSchedule(int companyId, UUID target, long amount,
                                                long intervalTicks, long nowTick,
                                                UUID createdBy) {
        return createSchedule(companyId, target, amount, intervalTicks, nowTick, createdBy,
                PayoutSchedule.NO_TARGET_ACCOUNT, "", "",
                PayoutSchedule.Mode.FIXED_PAYOUT, PayoutSchedule.MONEY_CURRENCY);
    }

    /**
     * Spec B.1–B.3 (v2.1.0) — extended create carrying the explicit target account,
     * display-name snapshots (spec A.9), payout mode, and currency ItemID short.
     * Only DIVIDEND-mode schedules may omit the target.
     */
    public ScheduleCreateOutcome createSchedule(int companyId, UUID target, long amount,
                                                long intervalTicks, long nowTick, UUID createdBy,
                                                int targetAccountNr, String targetPlayerName,
                                                String targetAccountName, PayoutSchedule.Mode mode,
                                                short currencyItem) {
        Company company = byId.get(companyId);
        if (company == null) return new ScheduleCreateOutcome(PayoutMutation.COMPANY_MISSING, null);
        if (mode == null) mode = PayoutSchedule.Mode.FIXED_PAYOUT;
        boolean needsTarget = mode != PayoutSchedule.Mode.DIVIDEND; // BS-293: ONE_TIME pays one target too
        if ((needsTarget && target == null) || amount <= 0 || badInterval(intervalTicks)) {
            return new ScheduleCreateOutcome(PayoutMutation.INVALID_INPUT, null);
        }
        long id = company.allocateScheduleId();
        PayoutSchedule schedule = new PayoutSchedule(id, target, amount, intervalTicks,
                nowTick + intervalTicks, false, System.currentTimeMillis(), createdBy,
                targetAccountNr, targetPlayerName, targetAccountName, mode, currencyItem, 0L, 0);
        company.addSchedule(schedule);
        markPersistDirty(); // Task #55
        return new ScheduleCreateOutcome(PayoutMutation.OK, schedule);
    }

    /** Update amount + interval on an existing schedule. Interval-floor enforced. */
    public PayoutMutation updateSchedule(int companyId, long scheduleId, long newAmount,
                                          long newIntervalTicks) {
        Company company = byId.get(companyId);
        if (company == null) return PayoutMutation.COMPANY_MISSING;
        if (newAmount <= 0 || badInterval(newIntervalTicks)) return PayoutMutation.INVALID_INPUT;
        PayoutSchedule existing = company.findSchedule(scheduleId);
        if (existing == null) return PayoutMutation.SCHEDULE_MISSING;
        boolean ok = company.replaceSchedule(scheduleId, existing.withAmountAndInterval(newAmount, newIntervalTicks));
        if (ok) markPersistDirty(); // Task #55
        return ok ? PayoutMutation.OK : PayoutMutation.SCHEDULE_MISSING;
    }

    /**
     * Spec B.1–B.3 (v2.1.0) — extended update: amount, interval, target (uuid + account
     * + name snapshots), mode, and currency. Interval-floor enforced.
     */
    public PayoutMutation updateScheduleEx(int companyId, long scheduleId, long newAmount,
                                           long newIntervalTicks, long nowTick, UUID newTarget,
                                           int newTargetAccountNr, String newTargetPlayerName,
                                           String newTargetAccountName, PayoutSchedule.Mode newMode,
                                           short newCurrencyItem) {
        Company company = byId.get(companyId);
        if (company == null) return PayoutMutation.COMPANY_MISSING;
        if (newMode == null) newMode = PayoutSchedule.Mode.FIXED_PAYOUT;
        boolean needsTarget = newMode != PayoutSchedule.Mode.DIVIDEND; // BS-293: ONE_TIME pays one target too
        if ((needsTarget && newTarget == null) || newAmount <= 0 || badInterval(newIntervalTicks)) {
            return PayoutMutation.INVALID_INPUT;
        }
        PayoutSchedule existing = company.findSchedule(scheduleId);
        if (existing == null) return PayoutMutation.SCHEDULE_MISSING;
        // Reset the timer whenever the interval changes so the new cadence takes effect immediately.
        long newNextRunTick = (newIntervalTicks != existing.getIntervalTicks() && nowTick > 0)
                ? nowTick + newIntervalTicks : existing.getNextRunTick();
        boolean ok = company.replaceSchedule(scheduleId, existing.withEditableFields(
                newAmount, newIntervalTicks, newNextRunTick, newTarget, newTargetAccountNr,
                newTargetPlayerName, newTargetAccountName, newMode, newCurrencyItem));
        if (ok) markPersistDirty(); // Task #55
        return ok ? PayoutMutation.OK : PayoutMutation.SCHEDULE_MISSING;
    }

    /**
     * Spec B.4 (v2.1.0) — executor hook: accumulate a missed execution
     * ({@code missedAmount += amount}, {@code missedCount++}) after a failed fire.
     */
    public void recordMissedExecution(int companyId, long scheduleId, long missedAmountDelta) {
        Company company = byId.get(companyId);
        if (company == null) return;
        PayoutSchedule existing = company.findSchedule(scheduleId);
        if (existing == null) return;
        company.replaceSchedule(scheduleId, existing.withMissed(
                existing.getMissedAmount() + Math.max(0L, missedAmountDelta),
                existing.getMissedCount() + 1));
        markPersistDirty(); // Task #55
    }

    /**
     * Spec B.4 (v2.1.0) — apply a manual catch-up payment of {@code paidAmount}.
     * Subtracts from {@code missedAmount}; {@code missedCount} floors to the number
     * of full executions still uncovered by the remaining missed amount
     * ({@code ceil(remaining / schedule.amount)}), clearing entirely when the
     * remaining amount reaches zero.
     */
    public PayoutMutation applyCatchUpPayment(int companyId, long scheduleId, long paidAmount) {
        Company company = byId.get(companyId);
        if (company == null) return PayoutMutation.COMPANY_MISSING;
        PayoutSchedule existing = company.findSchedule(scheduleId);
        if (existing == null) return PayoutMutation.SCHEDULE_MISSING;
        if (paidAmount <= 0 || paidAmount > existing.getMissedAmount()) return PayoutMutation.INVALID_INPUT;
        long remaining = existing.getMissedAmount() - paidAmount;
        int newCount;
        if (remaining <= 0L) {
            newCount = 0;
        } else if (existing.getAmount() > 0L) {
            long uncovered = (remaining + existing.getAmount() - 1L) / existing.getAmount();
            newCount = (int) Math.min(existing.getMissedCount(), uncovered);
        } else {
            newCount = existing.getMissedCount();
        }
        boolean ok = company.replaceSchedule(scheduleId, existing.withMissed(remaining, newCount));
        if (ok) markPersistDirty(); // Task #55
        return ok ? PayoutMutation.OK : PayoutMutation.SCHEDULE_MISSING;
    }

    public PayoutMutation pauseSchedule(int companyId, long scheduleId, boolean paused) {
        Company company = byId.get(companyId);
        if (company == null) return PayoutMutation.COMPANY_MISSING;
        PayoutSchedule existing = company.findSchedule(scheduleId);
        if (existing == null) return PayoutMutation.SCHEDULE_MISSING;
        // Task #57b — a user pause/unpause converts the schedule to user-managed: clear the
        // currency-ban marker so a later re-allow never auto-resumes what the user chose.
        PayoutSchedule updated = existing.withPausedByCurrencyBan(paused, false);
        // Un-pausing must restart the countdown from now — otherwise the stale nextRunTick
        // (computed before/during the pause, against however much in-game time has since
        // passed) leaves the resumed schedule reporting a bogus remaining time.
        if (existing.isPaused() && !paused) {
            updated = updated.withNextRunTick(PayoutExecutor.getLastObservedTick() + existing.getIntervalTicks());
        }
        boolean ok = company.replaceSchedule(scheduleId, updated);
        if (ok) markPersistDirty(); // Task #55
        return ok ? PayoutMutation.OK : PayoutMutation.SCHEDULE_MISSING;
    }

    public PayoutMutation deleteSchedule(int companyId, long scheduleId) {
        Company company = byId.get(companyId);
        if (company == null) return PayoutMutation.COMPANY_MISSING;
        if (company.removeSchedule(scheduleId)) {
            markPersistDirty(); // Task #55
            return PayoutMutation.OK;
        }
        return PayoutMutation.SCHEDULE_MISSING;
    }

    /**
     * Executor-only hook — replace a schedule to advance {@code nextRunTick} after a
     * successful (or observed) tick. Does not validate; the executor already resolved
     * the schedule.
     */
    public void advanceSchedule(int companyId, long scheduleId, long newNextRunTick) {
        Company company = byId.get(companyId);
        if (company == null) return;
        PayoutSchedule existing = company.findSchedule(scheduleId);
        if (existing == null) return;
        company.replaceSchedule(scheduleId, existing.withNextRunTick(newNextRunTick));
        markPersistDirty(); // Task #55
    }

    public List<PayoutSchedule> listSchedulesFor(int companyId) {
        Company company = byId.get(companyId);
        if (company == null) return List.of();
        return company.getPayoutSchedules();
    }

    /**
     * Cascade-strip hook called from {@code UpdateBankAccountRequest.setUsers} when a user is
     * removed from an account. Removes every {@link PayoutSchedule} whose {@code targetUUID}
     * equals the removed user on the Company bound to that account (if any).
     *
     * @return number of schedules stripped (0 if none, or if the account has no Company).
     */
    public int cascadeStripPayoutsForRemovedUser(int accountNr, UUID removedUser) {
        Company company = byBankAccount.get(accountNr);
        if (company == null || removedUser == null) return 0;
        int removed = company.stripSchedulesForUser(removedUser);
        if (removed > 0) {
            markPersistDirty(); // Task #55
            info("Cascade-stripped " + removed + " payout schedule(s) from company "
                    + company.logLabel() + " for removed user " + removedUser);
        }
        return removed;
    }

    // ------------------------------------------------------------------
    // Task #57b — currency-ban cleanup / re-allow resume.
    // Master-only; called directly from ServerBankManager's disallow/allow path
    // (no ARRS — PayoutExecutor and this manager are already master-only).
    // ------------------------------------------------------------------

    /** Summary of a currency-ban cascade, surfaced to the admin's chat by the command handler. */
    public record CurrencyBanReport(java.util.List<String> affectedCompanies, int pausedSchedules) {
        public static final CurrencyBanReport EMPTY = new CurrencyBanReport(java.util.List.of(), 0);
    }

    /** Last cascade report — read once by the disallow command handler for the capped chat summary. */
    private CurrencyBanReport lastCurrencyBanReport = CurrencyBanReport.EMPTY;
    public CurrencyBanReport getLastCurrencyBanReport() { return lastCurrencyBanReport; }

    private static boolean scheduleCurrencyMatches(PayoutSchedule s, short bannedShort, boolean bannedIsMoney) {
        return bannedIsMoney ? s.isMoneyCurrency() : s.getCurrencyItem() == bannedShort;
    }

    /**
     * Cascade a currency item ban across all companies. For each company whose configured
     * currency is the banned item, fall back to money — or, when money itself is the banned
     * item, to {@link Company#CURRENCY_UNSET} (owner must reconfigure). Every non-user-paused
     * schedule paying the banned currency is PAUSED and marked {@link PayoutSchedule#isPausedByCurrencyBan()}.
     * Already-paused (user) schedules are left untouched. Full report is logged to the server
     * console; the returned summary backs the capped admin-chat message.
     */
    public CurrencyBanReport cascadeCurrencyBan(short bannedShort, boolean bannedIsMoney) {
        java.util.List<String> affected = new ArrayList<>();
        int pausedCount = 0;
        boolean changed = false;
        for (Company c : byId.values()) {
            boolean nameRecorded = false;
            // 1) Company currency fallback.
            short cur = c.getCompanyCurrency();
            boolean currencyHit = bannedIsMoney
                    ? (cur == PayoutSchedule.MONEY_CURRENCY || cur == bannedShort)
                    : (cur == bannedShort && cur != Company.CURRENCY_UNSET);
            if (currencyHit) {
                short fallback = bannedIsMoney ? Company.CURRENCY_UNSET : PayoutSchedule.MONEY_CURRENCY;
                c.setCompanyCurrency(fallback);
                affected.add(c.getName());
                nameRecorded = true;
                changed = true;
                notice("Currency ban: company #" + c.getCompanyId() + " (" + c.getName()
                        + ") currency was banned item — fell back to "
                        + (bannedIsMoney ? "UNSET (reconfigure required)" : "money"));
            }
            // 2) Pause matching schedules that are not already paused.
            for (PayoutSchedule s : c.getPayoutSchedules()) {
                if (s.isPaused()) continue; // never touch a user-paused schedule
                if (!scheduleCurrencyMatches(s, bannedShort, bannedIsMoney)) continue;
                c.replaceSchedule(s.getScheduleId(), s.withPausedByCurrencyBan(true, true));
                pausedCount++;
                changed = true;
                // A schedule's own currency can be banned independently of the company-wide
                // currency setting (e.g. company currency is money, schedule pays a specific
                // item) — record the company name here too so the chat summary always lists
                // every company it reports a paused schedule for.
                if (!nameRecorded) {
                    affected.add(c.getName());
                    nameRecorded = true;
                }
                notice("Currency ban: company #" + c.getCompanyId() + " (" + c.getName()
                        + ") schedule #" + s.getScheduleId() + " paused (currency banned)");
            }
        }
        if (changed) markPersistDirty();
        lastCurrencyBanReport = new CurrencyBanReport(affected, pausedCount);
        notice("Currency ban: cascade complete — companies re-defaulted=" + affected.size()
                + " schedules paused=" + pausedCount);
        return lastCurrencyBanReport;
    }

    /**
     * Re-allow resume: auto-resume ONLY schedules that were paused by a currency ban
     * ({@link PayoutSchedule#isPausedByCurrencyBan()}) whose currency is the re-allowed item.
     * Never un-pauses a user-paused schedule. Company currency is NOT restored (it already
     * fell back to money / unset). Returns the number of schedules resumed.
     */
    public int resumeCurrencyBannedSchedules(short allowedShort, boolean allowedIsMoney) {
        int resumed = 0;
        long nextRunTick = PayoutExecutor.getLastObservedTick();
        for (Company c : byId.values()) {
            for (PayoutSchedule s : c.getPayoutSchedules()) {
                if (!s.isPausedByCurrencyBan()) continue;
                if (!scheduleCurrencyMatches(s, allowedShort, allowedIsMoney)) continue;
                // Restart the countdown from now (same reasoning as the manual-unpause path in
                // pauseSchedule()) — the schedule may have sat paused across a currency ban for
                // any length of in-game time, so its old nextRunTick is stale.
                PayoutSchedule updated = s.withPausedByCurrencyBan(false, false)
                        .withNextRunTick(nextRunTick + s.getIntervalTicks());
                c.replaceSchedule(s.getScheduleId(), updated);
                resumed++;
                notice("Currency ban: company #" + c.getCompanyId() + " (" + c.getName()
                        + ") schedule #" + s.getScheduleId() + " resumed (currency re-allowed)");
            }
        }
        if (resumed > 0) markPersistDirty();
        return resumed;
    }

    /** Iteration hook for the future payout scheduler (Task #45). */
    public void forEach(Consumer<Company> action) {
        for (Company c : byId.values()) action.accept(c);
    }

    public int size() { return byId.size(); }

    public Collection<Company> getAll() { return java.util.Collections.unmodifiableCollection(byId.values()); }

    // ------------------------------------------------------------------
    // Task #43h — rights-scoped enumeration helpers for tab-completion.
    // ------------------------------------------------------------------

    /** All Company objects (read-only view). Used for {@code /company info} tab-completion. */
    public Set<Company> listAllCompanies() {
        return new HashSet<>(byId.values());
    }

    /** Companies where {@code uuid} appears in the founder set. */
    public Set<Company> listCompaniesFounderedBy(UUID uuid) {
        Set<Company> out = new HashSet<>();
        if (uuid == null) return out;
        for (Company c : byId.values()) {
            if (c.isFounder(uuid)) out.add(c);
        }
        return out;
    }

    /**
     * Companies whose bound bank account grants MANAGE to {@code uuid}. Falls back to the
     * founder set when the bank manager is unavailable (test harness).
     */
    public Set<Company> listCompaniesManagedBy(UUID uuid) {
        Set<Company> out = new HashSet<>();
        if (uuid == null) return out;
        IServerBankManager bankManager = getBankManager();
        for (Company c : byId.values()) {
            if (bankManager != null) {
                IServerBankAccount account = bankManager.getBankAccount(c.getBankAccountNr());
                if (account != null && account.hasPermission(uuid, BankPermission.MANAGE)) {
                    out.add(c);
                    continue;
                }
            }
            // Founders always effectively have MANAGE via the founder invariant.
            if (c.isFounder(uuid)) out.add(c);
        }
        return out;
    }

    /**
     * BS-235: companies {@code uuid} administers (MANAGE or founder, see {@link #listCompaniesManagedBy});
     * every company when {@code trustedAdmin} (BankSystem admin flag, not via an untrusted slave).
     */
    public Set<Company> listCompaniesAdministeredBy(UUID uuid, boolean trustedAdmin) {
        return trustedAdmin ? listAllCompanies() : listCompaniesManagedBy(uuid);
    }

    // ------------------------------------------------------------------
    // Task #51 (v2.1.0) — Share Stamper binding reverse index (runtime-only)
    // ------------------------------------------------------------------
    /** Convenience for callers without dimension info (persistence fallback / legacy paths). */
    public void registerStamper(int companyId, BlockPos pos) {
        registerStamper(companyId, pos, "");
    }

    public void registerStamper(int companyId, BlockPos pos, String dim) {
        if (pos == null) return;
        // Task #55: mark dirty only on a genuinely NEW binding — chunk-load re-registration
        // of an already-persisted stamper is a no-op set.add and must not churn the save.
        boolean added = stamperBindings.computeIfAbsent(companyId, k -> new HashSet<>())
                .add(new StamperBinding(pos, dim));
        Company company = byId.get(companyId);
        boolean companyChanged = company != null && company.addBoundStamper(pos);
        if (added || companyChanged) markPersistDirty();
    }

    /** Convenience — removes any binding at {@code pos} regardless of dimension. */
    public void unregisterStamper(int companyId, BlockPos pos) {
        if (pos == null) return;
        Set<StamperBinding> set = stamperBindings.get(companyId);
        if (set == null) return;
        boolean removed = set.removeIf(b -> b.pos().equals(pos));
        if (set.isEmpty()) stamperBindings.remove(companyId);
        Company company = byId.get(companyId);
        boolean companyChanged = company != null && company.removeBoundStamper(pos);
        if (removed || companyChanged) markPersistDirty(); // Task #55
    }

    public void unregisterStamper(int companyId, BlockPos pos, String dim) {
        if (pos == null) return;
        Set<StamperBinding> set = stamperBindings.get(companyId);
        if (set == null) return;
        boolean removed = set.remove(new StamperBinding(pos, dim == null ? "" : dim));
        if (set.isEmpty()) stamperBindings.remove(companyId);
        Company company = byId.get(companyId);
        boolean companyChanged = company != null && company.removeBoundStamper(pos);
        if (removed || companyChanged) markPersistDirty(); // Task #55
    }

    public List<BlockPos> listStampers(int companyId) {
        // Company NBT is the persisted source of truth; the runtime index adds
        // in-session binds that may not yet be saved.
        LinkedHashSet<BlockPos> result = new LinkedHashSet<>();
        Company company = byId.get(companyId);
        if (company != null) result.addAll(company.getBoundStampers());
        Set<StamperBinding> rt = stamperBindings.get(companyId);
        if (rt != null) for (StamperBinding b : rt) result.add(b.pos());
        return new ArrayList<>(result);
    }

    /** BS-363: whether the list knows a stamper of the company there; an entry without a dimension matches any. */
    public boolean hasStamper(int companyId, BlockPos pos, String dim) {
        Set<StamperBinding> set = stamperBindings.get(companyId);
        return set != null && set.stream().anyMatch(b -> b.pos().equals(pos) && (b.dim().isEmpty() || b.dim().equals(dim)));
    }

    /** Test hook — clears the runtime stamper-binding index. */
    public void clearStamperIndex() { stamperBindings.clear(); }

    // ------------------------------------------------------------------
    // Persistence — chunked NBT (master only; wired from BankSystemDataHandler)
    // ------------------------------------------------------------------
    @Override
    public boolean save(Map<String, ListTag> listTags) {
        CompoundTag meta = new CompoundTag();
        meta.putInt("version", SAVE_VERSION);
        meta.putInt("nextCompanyId", nextCompanyId);
        ListTag metaList = new ListTag();
        metaList.add(meta);
        listTags.put("meta", metaList);

        ListTag companiesList = new ListTag();
        for (Company company : byId.values()) {
            CompoundTag entry = new CompoundTag();
            company.save(entry);
            companiesList.add(entry);
        }
        listTags.put("companies", companiesList);

        // v2.1.0 Bug — persist Share Stamper reverse index so the Shares-tab list
        // survives world reload even when stamper chunks aren't loaded. Written as a
        // flat list of {cid,x,y,z,dim} entries.
        ListTag bindingsList = new ListTag();
        for (Map.Entry<Integer, Set<StamperBinding>> e : stamperBindings.entrySet()) {
            int cid = e.getKey();
            for (StamperBinding b : e.getValue()) {
                CompoundTag entry = new CompoundTag();
                entry.putInt("cid", cid);
                entry.putInt("x", b.pos().getX());
                entry.putInt("y", b.pos().getY());
                entry.putInt("z", b.pos().getZ());
                entry.putString("dim", b.dim() == null ? "" : b.dim());
                bindingsList.add(entry);
            }
        }
        listTags.put("stamper_bindings", bindingsList);
        return true;
    }

    /** Companies meta "version"; a higher saved one refuses start-up (BS-274, BankSystemDataHandler.load_companies). */
    public static final int SAVE_VERSION = 1;

    /** The damaged entry that made {@link #load} return false. */
    private @Nullable String loadProblem = null;

    public @Nullable String getLoadProblem() {
        return loadProblem;
    }

    /** @return false when an entry is damaged: this manager must then not be used or saved (BS-383) */
    @Override
    public boolean load(Map<String, ListTag> listTags) {
        boolean intact = true;
        byId.clear();
        byBankAccount.clear();
        byNameLower.clear();
        stamperBindings.clear();
        nextCompanyId = 1;

        if (listTags == null || listTags.isEmpty()) return true;

        if (listTags.containsKey("meta")) {
            ListTag metaList = listTags.get("meta");
            if (!metaList.isEmpty()) {
                CompoundTag meta = NbtCompat.getCompound(metaList, 0);
                if (meta.contains("nextCompanyId")) nextCompanyId = NbtCompat.getInt(meta, "nextCompanyId");
            }
        }

        if (listTags.containsKey("companies")) {
            ListTag companiesList = listTags.get("companies");
            IServerBankManager bankManager = getBankManager();
            // First pass: parse + drop duplicates keeping older createdAt.
            List<Company> parsed = new ArrayList<>();
            for (int i = 0; i < companiesList.size(); i++) {
                Company company = null;
                try {
                    company = Company.load(NbtCompat.getCompound(companiesList, i));
                } catch (RuntimeException e) {
                    error("Company entry " + i + ": " + e);
                }
                if (company == null) { // BS-383: skipping it would delete it at the next save
                    loadProblem = "company entry " + i + " '" + NbtCompat.getString(NbtCompat.getCompound(companiesList, i), "name") + "'";
                    error("Companies: " + loadProblem + " is damaged: " + NbtCompat.getCompound(companiesList, i));
                    intact = false;
                    continue;
                }
                parsed.add(company);
            }
            // Sort by createdAt ascending so on duplicate-name the older wins insertion.
            parsed.sort(Comparator.comparingLong(Company::getCreatedAt));

            for (Company company : parsed) {
                // Log-and-drop if the referenced bank account is missing.
                if (bankManager != null && bankManager.getBankAccount(company.getBankAccountNr()) == null) {
                    warn("Dropping company #" + company.getCompanyId() + " '" + company.getName()
                            + "': bank account " + company.getBankAccountNr() + " does not exist.");
                    continue;
                }
                String key = company.getName().toLowerCase(Locale.ROOT);
                if (byNameLower.containsKey(key)) {
                    warn("Dropping company #" + company.getCompanyId() + " '" + company.getName()
                            + "': name collision with existing company #"
                            + byNameLower.get(key).getCompanyId() + " (older entry kept).");
                    continue;
                }
                if (byBankAccount.containsKey(company.getBankAccountNr())) {
                    warn("Dropping company #" + company.getCompanyId() + " '" + company.getName()
                            + "': bank account " + company.getBankAccountNr()
                            + " is already bound to another company.");
                    continue;
                }
                byId.put(company.getCompanyId(), company);
                byBankAccount.put(company.getBankAccountNr(), company);
                byNameLower.put(key, company);
                if (company.getCompanyId() >= nextCompanyId) {
                    nextCompanyId = company.getCompanyId() + 1;
                }
            }
        }

        // v2.1.0 Bug — restore persisted stamper reverse index. Runtime BE hooks
        // (setLevel / loadAdditional) will re-add entries on chunk load; Set dedupes.
        if (listTags.containsKey("stamper_bindings")) {
            ListTag bindingsList = listTags.get("stamper_bindings");
            for (int i = 0; i < bindingsList.size(); i++) {
                CompoundTag entry = NbtCompat.getCompound(bindingsList, i);
                if (entry == null) continue;
                int cid = NbtCompat.getInt(entry, "cid");
                if (!byId.containsKey(cid)) continue; // orphaned binding — drop
                BlockPos pos = new BlockPos(NbtCompat.getInt(entry, "x"), NbtCompat.getInt(entry, "y"), NbtCompat.getInt(entry, "z"));
                String dim = entry.contains("dim") ? NbtCompat.getString(entry, "dim") : "";
                stamperBindings.computeIfAbsent(cid, k -> new HashSet<>())
                        .add(new StamperBinding(pos, dim));
                // Migration: populate Company.boundStampers from legacy stamper_bindings
                // (old saves that predate Company-embedded persistence).
                Company migCo = byId.get(cid);
                if (migCo != null) migCo.addBoundStamper(pos);
            }
        }
        return intact;
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------
    @Nullable
    private IServerBankManager getBankManager() {
        if (bankManagerDetached) return null;
        if (BACKEND_INSTANCES == null || BACKEND_INSTANCES.SERVER_BANK_MANAGER == null) return null;
        return BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
    }

    /** Task #58 — per-player company cap ({@code -1} = unlimited; unavailable settings = unlimited). */
    public static int perPlayerCompanyCap() {
        if (BACKEND_INSTANCES == null || BACKEND_INSTANCES.SERVER_SETTINGS == null) return -1;
        return BACKEND_INSTANCES.SERVER_SETTINGS.PLAYER.MAX_COMPANIES_PER_PLAYER.get();
    }

    /** Task #58 — per-player bank-account cap ({@code -1} = unlimited; unavailable settings = unlimited). */
    public static int perPlayerAccountCap() {
        if (BACKEND_INSTANCES == null || BACKEND_INSTANCES.SERVER_SETTINGS == null) return -1;
        return BACKEND_INSTANCES.SERVER_SETTINGS.PLAYER.MAX_BANK_ACCOUNTS_PER_PLAYER.get();
    }

    private static void info(String msg) {
        if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.LOGGER != null)
            BACKEND_INSTANCES.LOGGER.debug("[CompanyManager] " + msg);
    }

    /** Rare data-changing event: one plain INFO line. */
    private static void notice(String msg) {
        if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.LOGGER != null)
            BACKEND_INSTANCES.LOGGER.info(msg);
    }

    private static void warn(String msg) {
        if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.LOGGER != null)
            BACKEND_INSTANCES.LOGGER.warn("[CompanyManager] " + msg);
    }

    private static void error(String msg) {
        if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.LOGGER != null)
            BACKEND_INSTANCES.LOGGER.error("[CompanyManager] " + msg);
    }
}
