package net.kroia.banksystem.util;


import net.kroia.modutilities.NbtCompat;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.IBankSystemDataHandler;
import net.kroia.banksystem.banking.binding.BankAccountBindings;
import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.minecraft.compat.OldBankDataLoader;
import net.kroia.modutilities.ServerPlayerUtilities;
import net.kroia.modutilities.persistence.DataPersistence;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;


public class BankSystemDataHandler extends DataPersistence implements IBankSystemDataHandler {

    private static BankSystemModBackend.Instances BACKEND_INSTANCES;

    private final String ITEM_IDS_FILE_NAME = "ItemIDs.nbt";
    private final String BANK_DATA_FOLDER_NAME = "Bank_data";
    /** Bank data of 1.x, converted once into {@link #BANK_DATA_FOLDER_NAME}. */
    private final String OLD_BANK_DATA_FILE_NAME = "Bank_data.dat";
    private final String META_DATA_FILE_NAME = "Meta_data.nbt";
    private final String BANK_SETTINGS_FILE_NAME = "settings.json";
    private static final String PRE_REPAIR_BACKUP = "pre-repair backup";
    /** Filename holding the external-currency binding table (Task #33, v2.0.5). */
    private final String BANK_ACCOUNT_BINDINGS_FILE_NAME = "BankAccountBindings.nbt";
    /** Task #43 (v2.1.0): chunked-NBT folder for Company persistence (master only). */
    private final String COMPANIES_FOLDER_NAME = "Companies";
    public static final Path BASE_PATH = Path.of("data", "BankSystem");
    private long tickCounter = 0;
    private int lastPlayerCount = 0;
    /** The ItemID counter at the last {@link #saveNewItemNumbers()}. */
    private int savedShortCounter = -1;
    private static boolean globalSettingsLoaded = false;
    private static boolean bankDataLoaded = false;

    /**
     * Load state of one persisted subsystem for the current session.
     * <p>
     * Used to gate every save: a subsystem may only be written back to disk when its data
     * was either successfully loaded this session ({@link #LOADED}) or genuinely absent on
     * disk at load time ({@link #FRESH} — a brand-new world, where saving creates the very
     * first file). While a subsystem is {@link #NOT_LOADED} (load never ran, or ran and
     * failed on existing data), saving would overwrite the on-disk data with empty or
     * half-initialized in-memory state — exactly the failure that wiped {@code Bank_data/}
     * when the ItemID merge guard aborted startup and the vanilla crash-save
     * ({@code SERVER_LEVEL_SAVE}) fired against the still-empty bank manager.
     */
    private enum LoadState {
        /** Load never ran, or ran and FAILED while data exists on disk — never save. */
        NOT_LOADED,
        /** No data existed on disk at load time — fresh world, saving may create it. */
        FRESH,
        /** Loaded successfully this session — saving persists real in-memory state. */
        LOADED
    }

    private LoadState metadataLoadState = LoadState.NOT_LOADED;
    private LoadState settingsLoadState = LoadState.NOT_LOADED;
    private LoadState itemIDsLoadState = LoadState.NOT_LOADED;
    private LoadState bankLoadState = LoadState.NOT_LOADED;
    /** Load-state gate for {@code BankAccountBindings.nbt} (Task #33, v2.0.5). */
    private LoadState bankAccountBindingsLoadState = LoadState.NOT_LOADED;
    /** Task #43 (v2.1.0): load-state gate for the Companies chunked folder (master only). */
    private LoadState companiesLoadState = LoadState.NOT_LOADED;

    /**
     * Session-wide save kill-switch, set when any startup-abort guard fires
     * ({@link BankSystemStartupAbortException}: the ItemID merge guard, the save-format
     * gate on files written by a newer BankSystem, or the world-repair guard). At that
     * point the ItemID registry is absent or half-initialized in memory and the bank
     * manager is still empty, so NOTHING of this session may ever be saved — including the
     * vanilla crash-save ({@code SERVER_LEVEL_SAVE} during "Saving worlds") and the
     * shutdown save. This flag is what makes the abort reports' "Nothing has been changed
     * or saved" guarantee actually true.
     */
    private boolean savingProhibited = false;

    /**
     * Task #55: persistence dirty flag for {@code Meta_data.nbt}. Set true by the metadata
     * setters (applied-component-set, world-repair audit record, warn-path acknowledgment)
     * and read by {@link #save_metadata(boolean)} alongside the ItemIDManager digest flag.
     * Reset to false only after a confirmed successful write.
     */
    private boolean metadataDirty = false;

    /**
     * The effective volatile/deposit-gated component set (sorted id strings, see
     * {@link VolatileItemComponents#getEffectiveComponentIds()}) as read from
     * {@code Meta_data.nbt} at load time. {@code null} = the world has no record yet
     * (world created before this guard existed, or fresh world) — the startup merge guard
     * then treats the load as a migration and merges silently.
     */
    private List<String> storedEffectiveComponentSet = null;

    /**
     * The effective component set that is currently applied to the ItemID registry.
     * Initialized from {@link #storedEffectiveComponentSet} at load (so slaves and
     * untouched worlds re-save what they read) and overwritten by the startup merge guard
     * after every successful normalization pass. Persisted by {@link #save_metadata()}.
     */
    private List<String> appliedEffectiveComponentSet = null;
    public BankSystemDataHandler() {
        super(JsonFormat.PRETTY, NbtFormat.COMPRESSED, BASE_PATH);
        bankDataLoaded = false;
        globalSettingsLoaded = false;
        setLogger(this::error, this::error, this::info, this::warn);
    }
    public static void setBackend(BankSystemModBackend.Instances backend) {
        BankSystemDataHandler.BACKEND_INSTANCES = backend;


    }

    public static boolean isGlobalSettingsLoaded() {
        return globalSettingsLoaded;
    }
    public static void resetGlobalDataLoaded() {
        globalSettingsLoaded = false;
    }
    public static boolean isBankDataLoaded() {
        return bankDataLoaded;
    }
    public static void resetBankDataLoaded() {
        bankDataLoaded = false;
        // BS-269: called after the shutdown save, so a save suppression held through the stop ends with the session
        suppressBankSave = false;
        suppressBankSaveHeld = false;
    }

    public void tickUpdate()
    {
        saveNewItemNumbers();
        tickCounter++;
        if(tickCounter >= BACKEND_INSTANCES.SERVER_SETTINGS.UTILITIES.SAVE_INTERVAL_SECONDS.get() * 20) // 1 second = 20 ticks
        {
            tickCounter = 0;
            // Check if any player is online
            int playerCount = ServerPlayerUtilities.getOnlinePlayers().size();
            if(playerCount > 0 || lastPlayerCount > 0) {
                lastPlayerCount = playerCount;
                // Task #55: timer path is dirty-gated — only units mutated since their last
                // write are rewritten (forced=false). Shutdown / world-save / recovery paths
                // call the no-arg saveAll() which forces every unit (see saveAll(boolean)).
                saveAll(false);
            }
        }
    }

    /**
     * BS-368: writes ItemIDs.nbt in the tick after new numbers were handed out. Other data (StockMarket's markets, our own
     * bank data, block settings) can reach the disk with a new number at any time; after a crash before the next timed
     * save, the counter would hand the same number to another item.
     * ponytail: rewrites the whole file, once per tick with new numbers; append-only log if big registries make that slow.
     */
    private void saveNewItemNumbers() {
        int next = ItemIDManager.nextShortCounter();
        if (next == savedShortCounter || BACKEND_INSTANCES.isSlaveServer)
            return;
        savedShortCounter = next; // also after a failed write: the timed save retries it (still dirty)
        save_metadata(false); // first, as in saveAll: the ItemID dirty flag also makes it renew its number -> name digest
        save_itemIDs(false);
    }

    /**
     * Runs on every load and save. BS-276: the old Finance/BankSystem move used to run here too, so a failed
     * delete re-copied stale data over live data on every save; it is now data-migration step 1
     * ({@link BankSystemDataMigration}), which runs once.
     */
    @Override
    public void setLevelSavePath(Path path) {
        super.setLevelSavePath(path);
        createSaveFolder();
    }

    /**
     * BS-274: a file written by a newer BankSystem (its version above what this build writes) refuses start-up
     * like a newer Meta_data.nbt, instead of the load-failure recovery that would move it aside and start empty.
     * Every save of this session is prohibited, so the file on disk stays byte-identical.
     */
    private void refuseIfNewer(String name, int savedVersion, int supportedVersion) {
        if (savedVersion <= supportedVersion)
            return;
        savingProhibited = true;
        throw new BankSystemStartupAbortException(name + " has save version " + savedVersion
                + ", but this BankSystem build (v" + BankSystemMod.VERSION + ") only supports versions up to "
                + supportedVersion + ". This world was saved by a newer BankSystem — update the mod. "
                + "Nothing was saved; the world data on disk is untouched.");
    }

    /**
     * BS-378: a save file or folder that exists but cannot be read completely refuses start-up. Going on without it
     * (or with fresh files in its place) would lose accounts, balances or companies at the next save. Every save of
     * this session is prohibited and nothing is moved, so a file that was only locked loads again at the next start.
     */
    private void refuseUnreadable(String name) {
        refuse(name, "exists but could not be read completely; the error above in the log names the damaged part. ");
    }

    private void refuseDamagedEntry(String name, @Nullable String entry) {
        refuse(name, "has a damaged entry" + (entry == null ? "" : ": " + entry) + "; the error above in the log shows its content. "
                + "It can be repaired with an NBT editor: make a copy of the BankSystem data folder first. "
                + "Removing the entry loses its data: without its user entry an account has no owner. "
                + "After removing the last user or account, also set usersCount or bankAccountsCount in the meta folder to 0. ");
    }

    private void refuse(String name, String problem) {
        savingProhibited = true;
        throw new BankSystemStartupAbortException(name + " " + problem + "Loading the world without it would delete bank data for good. "
                + "This data was not changed or moved, and nothing is saved in this session: " + getAbsoluteSavePath(name).toAbsolutePath().normalize() + "\n"
                + "What to do: if another program (backup, virus scanner, sync tool) may have locked the file, start again. "
                + "Otherwise restore the BankSystem data folder of this world from a backup. "
                + (name.equals(BANK_ACCOUNT_BINDINGS_FILE_NAME)
                ? "Only to go on without the links to other currency mods on purpose: move this file out of that folder."
                : "Only to start with empty bank data on purpose: move Bank_data.dat, " + ITEM_IDS_FILE_NAME + ", " + BANK_DATA_FOLDER_NAME
                + ", " + BANK_ACCOUNT_BINDINGS_FILE_NAME + " and " + COMPANIES_FOLDER_NAME + " out of that folder."));
    }

    /**
     * BS-384: true when a balance in Bank_data is stored by item number. Without ItemIDs.nbt the numbers would be given to
     * other items. Older data stored the item itself. (The folder is read a second time, only when ItemIDs.nbt is missing.)
     */
    private boolean bankNeedsItemIDs() {
        Path folder = getAbsoluteSavePath(BANK_DATA_FOLDER_NAME);
        Map<String, ListTag> data = folderExists(folder) ? readDataCompoundListMap(folder) : null;
        if (data == null) return false; // no data, or unreadable: load_bank refuses that
        ListTag accounts = data.getOrDefault("bankAccounts", new ListTag());
        for (int i = 0; i < accounts.size(); i++) {
            ListTag banks = NbtCompat.getList(NbtCompat.getCompound(accounts, i), "banks", Tag.TAG_COMPOUND);
            for (int j = 0; j < banks.size(); j++)
                if (ItemID.isNumberTag(NbtCompat.getCompound(NbtCompat.getCompound(banks, j), "itemID")))
                    return true;
        }
        return false;
    }

    /**
     * Old 1.x data ({@code Bank_data.dat}) or a world without any bank data loads in compatibility mode. Never while the
     * Bank_data folder is there, it would be replaced: by an empty bank when only Meta_data.nbt is missing (BS-378), or by
     * the older state of a leftover Bank_data.dat (BS-387).
     */
    public boolean needsCompatibilityMode(boolean metadataLoaded) {
        boolean oldFile = fileExists(getAbsoluteSavePath(OLD_BANK_DATA_FILE_NAME));
        if (bankFolderHasData()) {
            if (oldFile)
                warn("Ignoring the old " + OLD_BANK_DATA_FILE_NAME + ": the newer " + BANK_DATA_FOLDER_NAME + " folder is used. The old file can be removed.");
            return false;
        }
        return oldFile || !metadataLoaded;
    }

    /**
     * Only the lists (folders) count, not stray files such as desktop.ini, and not the ".tmp" of a save that was
     * interrupted in its first list; ".old" is data.
     */
    private boolean bankFolderHasData() {
        Path folder = getAbsoluteSavePath(BANK_DATA_FOLDER_NAME);
        if (!folderExists(folder)) return false;
        String[] saved = folder.toFile().list((dir, name) -> !name.endsWith(".tmp") && new java.io.File(dir, name).isDirectory());
        return saved == null || saved.length > 0; // null = can't be listed: load_bank refuses
    }

    /** The {@code version} of the first {@code meta} entry of a chunked folder (Bank_data, Companies); 0 when absent. */
    private static int metaVersion(Map<String, ListTag> data) {
        ListTag meta = data.get("meta");
        return meta == null || meta.isEmpty() ? 0 : NbtCompat.getInt(NbtCompat.getCompound(meta, 0), "version");
    }

    /**
     * Central save gate: decides whether one subsystem may be written to disk this session.
     * A subsystem is saveable only when it was successfully loaded ({@link LoadState#LOADED})
     * or its data was genuinely absent at load time ({@link LoadState#FRESH}), and no
     * session-wide save prohibition (merge-guard abort) is active.
     * Skipped saves are logged as WARN, naming the subsystem and the reason.
     *
     * @param subsystemName human-readable subsystem name for the log message
     * @param state         the subsystem's load state
     * @return {@code true} when saving is allowed
     */
    private boolean canSave(String subsystemName, LoadState state) {
        if (savingProhibited) {
            warn("Skipping save of '" + subsystemName + "': all saves are prohibited for this session " +
                    "(startup was aborted by a BankSystem load guard — ItemID merge guard, save-format " +
                    "gate, or world-repair guard; see the startup log. On-disk data is left untouched).");
            return false;
        }
        if (state == LoadState.NOT_LOADED) {
            warn("Skipping save of '" + subsystemName + "': it was not successfully loaded this session. " +
                    "Saving now would overwrite the on-disk data with empty/incomplete in-memory state.");
            return false;
        }
        return true;
    }

    /**
     * No-arg override reached by the base {@link DataPersistence} contract and by every
     * non-timer save path (world-save {@code SERVER_LEVEL_SAVE}, shutdown save via
     * {@code saveDataToFiles}, load-failure recovery re-save, compatibility-mode re-save).
     * Always {@code forced=true} — a forced save ignores the per-unit dirty flag so a unit
     * skipped by an earlier timer tick can never be lost.
     */
    @Override
    public boolean saveAll()
    {
        return saveAll(true);
    }

    /**
     * Task #55: dirty-gated save-all. When {@code forced} is false (periodic timer path),
     * each save unit is written only if its persistence dirty flag is set; clean units are
     * skipped, sparing the disk churn of rewriting unchanged NBT every interval. When
     * {@code forced} is true every unit is written regardless of its flag (shutdown /
     * world-save / recovery). The existing {@code savingProhibited} and per-unit
     * {@code canSave(...)} load-state gates still apply on top.
     */
    public boolean saveAll(boolean forced)
    {
        // Merge-guard abort: nothing of this session may be saved (see savingProhibited).
        // This intercepts the crash-save (SERVER_LEVEL_SAVE), the shutdown save and the
        // periodic save-interval path in one place; the individual save_* methods repeat
        // the check for callers that bypass saveAll().
        if (savingProhibited) {
            warn("Skipping BankSystem data save: startup was aborted by a BankSystem load guard " +
                    "(ItemID merge guard, save-format gate, or world-repair guard — see the startup " +
                    "log). Nothing is written so the world data on disk stays exactly as it was.");
            return false;
        }
        debug("Saving BankSystem Mod data...");
        boolean success = true;
        success &= save_metadata(forced);
        success &= save_globalSettings();
        if(!BACKEND_INSTANCES.isSlaveServer) {
            success &= save_bank(forced);
            success &= save_itemIDs(forced);
            success &= save_bankAccountBindings(forced);
            success &= save_companies(forced);
        }


        if(success) {
            debug("BankSystem Mod data saved successfully.");
        }
        else
            error("Failed to save BankSystem Mod data.");
        return success;
    }

    @Override
    public boolean loadAll()
    {
        deferredLoadSaves.clear();
        try {
            return loadAllFiles();
        } finally {
            loadSavesDeferred = false;
        }
    }

    /**
     * BS-378: loading the ItemIDs can write files (a format conversion, the record of a confirmed merge, repair or removal,
     * the reset of its one-time confirmation). They wait until the bank data, bindings and companies are loaded too: when
     * one of those refuses the start, nothing on disk has changed and the confirmation still counts at the next start.
     */
    private boolean loadSavesDeferred = false;
    private final java.util.LinkedHashSet<String> deferredLoadSaves = new java.util.LinkedHashSet<>();

    /** @return true when the file must not be written now; it is written after the load */
    private boolean deferLoadSave(String file) {
        if (loadSavesDeferred)
            deferredLoadSaves.add(file);
        return loadSavesDeferred;
    }

    private void writeDeferredLoadSaves() {
        loadSavesDeferred = false;
        if (deferredLoadSaves.contains(PRE_REPAIR_BACKUP)) // a copy of the old ItemIDs.nbt: before it is written
            backupPreRepairItemIDs(getAbsoluteSavePath(ITEM_IDS_FILE_NAME));
        if (deferredLoadSaves.contains(ITEM_IDS_FILE_NAME))
            save_itemIDs();
        if (deferredLoadSaves.contains(META_DATA_FILE_NAME))
            save_metadata();
        if (deferredLoadSaves.contains(BANK_SETTINGS_FILE_NAME))
            save_globalSettings();
        deferredLoadSaves.clear();
    }

    /** No bank data on disk at the start of this load, neither new nor old. */
    private boolean bankDataMissing = false;

    private boolean loadAllFiles()
    {
        bankDataMissing = !bankFolderHasData() && !fileExists(getAbsoluteSavePath(OLD_BANK_DATA_FILE_NAME));
        debug("Loading BankSystem Mod data...");

        // Snapshot the datapack-tag part of the volatile/deposit-gated component sets.
        // From now on identity normalization uses this world-load view of the tags, so a
        // runtime /reload cannot change ItemID identity mid-session (rejected until restart —
        // see VolatileItemComponents#captureTagSnapshot()).
        VolatileItemComponents.captureTagSnapshot();

        boolean success = true;
        boolean metadataLoaded = load_metadata();
        success &= metadataLoaded;
        // BS-271: brand-new world (no metadata, no old or new bank data). Only the log lines
        // differ; the false return value still drives the backend's create-and-retry.
        boolean freshWorld = metadataLoadState == LoadState.FRESH
                && !fileExists(getAbsoluteSavePath(OLD_BANK_DATA_FILE_NAME))
                && !folderExists(getAbsoluteSavePath(BANK_DATA_FOLDER_NAME));

        // Load (or create) the global settings BEFORE the ItemID registry: the startup merge
        // guard inside load_itemIDs() must know the config-sourced part of the component sets
        // (ADDITIONAL_VOLATILE_COMPONENTS / ADDITIONAL_DEPOSIT_GATED_COMPONENTS) and the
        // CONFIRM_ITEMID_MERGE flag to compare the stored effective set against the current one.
        Path settingsFilePath = getGlobalSettingsFilePath();
        if(!fileExists(settingsFilePath)) {
            // BS-271: a new world has no settings file yet; that is normal, not a warning
            info("No settings file yet, creating settings.json with the default settings.");
            // No settings file on disk → genuinely fresh: creating the default file is the
            // one save that must be allowed before a successful load.
            settingsLoadState = LoadState.FRESH;
            success &= save_globalSettings(settingsFilePath);
            // Apply the (default) component lists too: this resets any stale config-sourced
            // set left behind by a previously loaded world in the same session.
            applyVolatileComponentSettings();
        }
        else
            success &= load_globalSettings(settingsFilePath);

        if(!BACKEND_INSTANCES.isSlaveServer) {
            boolean loadInCompatibilityMode = needsCompatibilityMode(metadataLoaded);
            loadSavesDeferred = true;
            success &= load_itemIDs();
            // BS-378: without the item numbers no balance in Bank_data resolves; all would be dropped and saved like that
            if (itemIDsLoadState == LoadState.NOT_LOADED && folderExists(getAbsoluteSavePath(BANK_DATA_FOLDER_NAME)))
                refuseUnreadable(ITEM_IDS_FILE_NAME);
            if (itemIDsLoadState == LoadState.FRESH && bankNeedsItemIDs()) // BS-384
                refuse(ITEM_IDS_FILE_NAME, "is missing, but the balances in " + BANK_DATA_FOLDER_NAME + " need it. ");

            // Register default/registry ItemIDs AFTER the persisted map has loaded so
            // existing items keep their saved shorts (register-if-absent) and only new
            // items get freshly minted appended shorts. Running this before load (the old
            // behaviour) minted fresh low shorts that then collided/merged with the
            // persisted shorts, corrupting item identity (e.g. money 7 -> alias of 6).
            //
            // Skipped while the registration latch is still armed (Task #16): that only
            // happens when ItemIDs.nbt exists but failed to load — minting fresh shorts
            // against a world whose real assignment could not be read is exactly what the
            // latch prevents, and running the pass would just produce ~one refusal per
            // registry item. The recovery flow (backupFailedSubsystemData + saveAll +
            // loadAll retry in BankSystemModBackend.loadDataFromFiles) re-runs this with
            // the latch released.
            if (ItemIDManager.isRegistrationReady()) {
                BACKEND_INSTANCES.ITEM_ID_MANAGER.createDefaultItemIDs();
            } else {
                warn("Skipping default ItemID registration: ItemIDs.nbt exists but failed to "
                        + "load, so the registration latch is still armed. No fresh shorts are "
                        + "minted against the unreadable assignment; the load-failure recovery "
                        + "re-runs this after the unreadable file has been backed up.");
            }

            if (loadInCompatibilityMode) {
                // Issue #60: the compat branch restarts success (the missing metadata already
                // failed it), but must not mask an unreadable ItemIDs.nbt: this branch returns
                // early, so the caller's recovery would never run and the latch would stay armed.
                success = recoverUnreadableItemIDsForCompatMode();
                // load in compatibility mode
                if (!freshWorld)
                    info("Loading BankSystem Mod data in compatibility mode. This is only needed if you updated the mod to a newer version and the old data is not compatible with the new version.");

                success &= load_bank_compatibilityMode();

                // delete old settings file
                Path oldSettingsFilePath = getAbsoluteSavePath("settings.dat");
                if (fileExists(oldSettingsFilePath)) {
                    try {
                        Files.delete(oldSettingsFilePath);
                        info("Deleted old settings file: " + oldSettingsFilePath);
                    } catch (IOException e) {
                        error("Failed to delete old settings file: " + oldSettingsFilePath, e);
                    }
                }
                Path potentialBankableItemsFile = getAbsoluteSavePath("PotentialBankableItems.json");
                if (fileExists(potentialBankableItemsFile)) {
                    try {
                        Files.delete(potentialBankableItemsFile);
                        info("Deleted old potential bankable items file: " + potentialBankableItemsFile);
                    } catch (IOException e) {
                        error("Failed to delete old potential bankable items file: " + potentialBankableItemsFile, e);
                    }
                }

                // BS-386: as in the normal path. Without it both stay NOT_LOADED and are not saved in this session.
                success &= load_bankAccountBindings();
                success &= load_companies();
                writeDeferredLoadSaves();

                if (success) {
                    // Consolidate any healing-merge aliases into the freshly migrated bank
                    // data (see ItemIDManager.consolidatePendingMerges) before re-saving.
                    ItemIDManager.consolidatePendingMerges();
                    // BS-387: the old file is the only copy until the new files are written
                    // The item numbers first: Bank_data can't be read without them
                    if (save_itemIDs() && saveAll()) {
                        try {
                            Files.deleteIfExists(getAbsoluteSavePath(OLD_BANK_DATA_FILE_NAME));
                        } catch (IOException e) {
                            error("Failed to delete old bank data file.", e);
                        }
                    }
                    debug("BankSystem Mod data loaded and saved in new format.");
                } else if (freshWorld)
                    info("No saved BankSystem data yet, starting fresh.");
                else
                    error("Failed to load BankSystem Mod data.");
                return success;
            }
        }

        if(!BACKEND_INSTANCES.isSlaveServer) {
            success &= load_bank();
            // External-currency bindings (Task #33, v2.0.5) — master only. Loaded AFTER
            // Bank_data so a fresh binding on a not-yet-loaded account cannot race, and
            // BEFORE the balance-history snapshot (which reads through ServerBank and
            // would otherwise see 0 for bound slots).
            success &= load_bankAccountBindings();
            // Task #43 (v2.1.0) — Company data. Loaded AFTER bank accounts so companies
            // can resolve their bank-account references (missing bank accounts are logged
            // and the company is dropped rather than crashing the load).
            success &= load_companies();
            writeDeferredLoadSaves();
            // The startup merge pass inside load_itemIDs() ran BEFORE the bank data existed
            // in memory, so its alias→canonical pairs were queued. Now that the banks are
            // loaded, consolidate balances/locked balances/allowed items under the canonical
            // IDs and fire the ITEM_IDS_MERGED event for dependent mods (no-op when nothing
            // was merged).
            ItemIDManager.consolidatePendingMerges();
            // BS-195: a confirmed missing-mod recovery removed ItemIDs; load_bank() dropped
            // their balances (they no longer resolve) — persist that right away.
            if (!ItemIDManager.getLastRemovedMissing().isEmpty())
                save_bank();
            // Renumbering tripwire (Task #16): the load — including default registration,
            // merges and consolidation — is complete; diff the live registry against last
            // session's short→item-name digest and ERROR-report every persisted short that
            // now resolves to a different item. Report-only; silent when identical or when
            // no digest exists yet (older saves / fresh worlds).
            ItemIDManager.reportShortNameDigestMismatches(storedItemIDDigest);
        }



        if(success) {
            debug("BankSystem Mod data loaded successfully.");
            BACKEND_INSTANCES.SERVER_EVENTS.BANK_DATA_LOADED_FROM_FILE.notifyListeners();
        }
        else if (freshWorld)
            info("No saved BankSystem data yet, starting fresh.");
        else
            error("Failed to load BankSystem Mod data.");
        return success;
    }

    public boolean save_itemIDs()
    {
        return save_itemIDs(true);
    }

    public boolean save_itemIDs(boolean forced)
    {
        // Save gate: never overwrite ItemIDs.nbt when it was not successfully loaded this
        // session (see LoadState / savingProhibited).
        if (!canSave("ItemIDs", itemIDsLoadState))
            return false;
        if (deferLoadSave(ITEM_IDS_FILE_NAME))
            return true;
        // Task #55: timer path skips a clean registry. A forced save always writes.
        if (!forced && !ItemIDManager.isPersistDirty())
            return true;
        boolean success = true;
        CompoundTag tag  = new CompoundTag();
        success = BACKEND_INSTANCES.ITEM_ID_MANAGER.save(tag);

        success &= saveDataCompound(getAbsoluteSavePath(ITEM_IDS_FILE_NAME), tag); // Issue #80

        if(success)
        {
            // Only a confirmed successful write clears the dirty flag.
            ItemIDManager.clearPersistDirty();
           // BACKEND_INSTANCES.SERVER_EVENTS.BANK_DATA_SAVED_TO_FILE.notifyListeners();
        }
        return success;
    }
    public boolean load_itemIDs()
    {
        Path filePath = getAbsoluteSavePath(ITEM_IDS_FILE_NAME);
        boolean fileWasPresent = fileExists(filePath);
        CompoundTag tag = fileWasPresent ? readDataCompound(filePath) : null;
        try {
            boolean success = tag != null && BACKEND_INSTANCES.ITEM_ID_MANAGER.load(tag);
            if (success) {
                itemIDsLoadState = LoadState.LOADED;
                // Pre-repair backup: when a CONFIRMED world repair was applied during
                // load(), COPY the still-corrupted ItemIDs.nbt aside before the one-shot
                // re-save below overwrites it with the repaired state. A copy (not a move)
                // — the live file must remain in place until the new one is written, so a
                // crash between here and the save leaves a loadable file either way.
                if (ItemIDManager.consumeRepairWasApplied()) {
                    if (!deferLoadSave(PRE_REPAIR_BACKUP))
                        backupPreRepairItemIDs(filePath);
                    // Deferred one-shot flag persist: the repair guard consumed
                    // CONFIRM_ITEMID_REPAIR in memory only — persisting the reset is
                    // deliberately delayed until HERE, after the whole load (including the
                    // merge guard, which can still abort) succeeded. If the load had
                    // aborted, the settings file would keep the flag true and the admin's
                    // confirmation would not be burned without the repair persisting.
                    save_globalSettings();
                }
                // BS-195: same deferred persist for the consumed CONFIRM_ITEMID_REMOVE_MISSING.
                if (!ItemIDManager.getLastRemovedMissing().isEmpty())
                    save_globalSettings();
                // One-shot durability: persist the post-load state immediately when either
                // the alias-table repair pass touched entries (Task #13 Fix D) or the load
                // requires a format-conversion re-save (legacy version-less file,
                // migration-seeded counter, applied world repair). Both consume* helpers
                // clear their flag after reading — idempotent across multiple loadAll()
                // invocations in the same session.
                int repaired = ItemIDManager.consumeLastLoadRepairCount();
                boolean formatResave = ItemIDManager.consumeLastLoadRequiresResave();
                if (repaired > 0 || formatResave) {
                    info("Persisting ItemIDs via one-shot save_itemIDs() ("
                            + (repaired > 0 ? repaired + " alias-table repairs" : "no alias repairs")
                            + (formatResave ? ", format/repair conversion re-save" : "") + ").");
                    save_itemIDs();
                }
            }
            else {
                // Absent file → fresh world (saving may create it); present but
                // unreadable/invalid → never overwrite it with in-memory state.
                itemIDsLoadState = fileWasPresent ? LoadState.NOT_LOADED : LoadState.FRESH;
                // Fresh world: there is nothing to load, so the load phase is complete —
                // release the master-side registration latch so the default registration
                // that follows (createDefaultItemIDs / setupDefaultItems) may mint shorts.
                // A PRESENT but unreadable file keeps the latch armed: its subsystem is
                // save-prohibited anyway, and minting fresh shorts against a world whose
                // real assignment could not be read is exactly what the latch prevents.
                if (!fileWasPresent)
                    ItemIDManager.markRegistryReady();
            }
            return success;
        } catch (BankSystemStartupAbortException e) {
            // A startup-abort guard fired: the merge guard (unconfirmed collapse merge),
            // the format gate (file written by a newer BankSystem), or the world-repair
            // guard (unconfirmed cent-shift repair). In every case the in-memory registry
            // is absent or half-initialized, so ItemIDs deliberately do NOT count as
            // "loaded" — and because the bank data was never loaded either (load_bank runs
            // after load_itemIDs), the whole session is marked save-prohibited. This keeps
            // the vanilla crash-save ("Saving worlds" after the startup failure) and the
            // shutdown save from writing the empty bank manager or the half-initialized
            // registry over the world data on disk.
            itemIDsLoadState = LoadState.NOT_LOADED;
            savingProhibited = true;
            throw e;
        }
    }

    /**
     * Copies the current (still-corrupted) {@code ItemIDs.nbt} to
     * {@code ItemIDs.nbt.pre-repair-<timestamp>} right before a confirmed world repair's
     * one-shot re-save overwrites it. Copy failures are logged but do not abort the repair
     * — the admin explicitly confirmed via {@code CONFIRM_ITEMID_REPAIR}, and the repair
     * report has already instructed them to take a full world backup first.
     *
     * @param filePath the live {@code ItemIDs.nbt} path
     */
    private void backupPreRepairItemIDs(Path filePath) {
        if (!Files.exists(filePath))
            return; // nothing to back up (should not happen — repair implies a loaded file)
        Path backupPath = filePath.resolveSibling(
                filePath.getFileName().toString() + ".pre-repair-" + System.currentTimeMillis());
        try {
            Files.copy(filePath, backupPath, StandardCopyOption.REPLACE_EXISTING);
            info("World repair: copied the pre-repair ItemIDs.nbt aside to " + backupPath
                    + " (restore it to undo the repair mapping).");
        } catch (IOException e) {
            error("World repair: failed to copy the pre-repair ItemIDs.nbt to " + backupPath
                    + " — continuing with the repair (the admin-confirmed repair takes precedence; "
                    + "a full world backup was requested by the repair report).", e);
        }
    }

    @Override
    public boolean save_bank()
    {
        return save_bank(true);
    }

    /** BS-269: dev-only "stop without a final save": bank data is not written and bank_last_save_ms stays behind. */
    private static volatile boolean suppressBankSave;
    /** BS-269: the suppression ignores "off" until the server stops (the fixture world copy is taken after the stop). */
    private static volatile boolean suppressBankSaveHeld;

    /** Dev builds only (a release jar refuses). Also holds for the shutdown save, which is the point. Off is ignored while held. */
    public static void suppressBankSave_forTesting(boolean on) {
        if (!BankSystemMod.ENABLE_DEV_FEATURES)
            throw new IllegalStateException("save suppression exists in dev builds only");
        if (!suppressBankSaveHeld)
            suppressBankSave = on;
    }

    /** Dev builds only: an active suppression now holds through the server stop. @return whether it is held */
    public static boolean holdBankSaveSuppressionUntilStop_forTesting() {
        if (!BankSystemMod.ENABLE_DEV_FEATURES)
            throw new IllegalStateException("save suppression exists in dev builds only");
        return suppressBankSaveHeld = suppressBankSave;
    }

    public boolean save_bank(boolean forced)
    {
        if (suppressBankSave) // BS-269: the bank stays dirty; callers see no failure
            return true;
        // Save gate: never overwrite Bank_data/ when the bank data was not successfully
        // loaded this session — an aborted/failed load would otherwise be crash-saved as
        // an EMPTY bank manager, destroying every account (see LoadState).
        if (!canSave("Bank_data", bankLoadState))
            return false;
        ServerBankManager bankManager = (ServerBankManager)BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
        if(bankManager == null)
            return false;
        // Task #55: timer path skips clean bank data. A forced save always writes.
        if (!forced && !bankManager.isPersistDirty())
            return true;
        boolean success = true;
        Map<String, ListTag> bankData = new java.util.LinkedHashMap<>(); // written in this order: meta last
        success = bankManager.save(bankData);
        boolean written = saveDataCompoundListMap(getAbsoluteSavePath(BANK_DATA_FOLDER_NAME), bankData);
        success = success && written; // Issue #80: a failed disk write keeps the bank dirty for the next save
        if(success)
        {
            // Only a confirmed successful write clears the dirty flag.
            bankManager.clearPersistDirty();
            BACKEND_INSTANCES.SERVER_EVENTS.BANK_DATA_SAVED_TO_FILE.notifyListeners();
            // Task #123: the bank NBT has no timestamp; the audit tool reads it from here.
            if (written && BACKEND_INSTANCES.DIAGNOSTICS_DB != null)
                BACKEND_INSTANCES.DIAGNOSTICS_DB.setMeta(net.kroia.banksystem.data.DiagnosticsDatabase.META_BANK_LAST_SAVE_MS,
                        Long.toString(System.currentTimeMillis()));
        }
        return success;
    }

    @Override
    public boolean load_bank()
    {
        Map<String, ListTag> bankData = readDataCompoundListMap(getAbsoluteSavePath(BANK_DATA_FOLDER_NAME));
        if (bankData == null) {
            bankDataLoaded = false;
            bankLoadState = LoadState.NOT_LOADED;
            refuseUnreadable(BANK_DATA_FOLDER_NAME); // BS-378
        }
        refuseIfNewer(BANK_DATA_FOLDER_NAME, metaVersion(bankData), ServerBankManager.SAVE_VERSION);
        // Every save writes meta (last), users and bankAccounts. A lost one means a cut-off copy (BS-378); an empty one may be
        // missing, some copy tools leave out empty folders. Saves before 2.4.0 have no counts: there the next number tells.
        if (!bankData.isEmpty()) {
            ListTag metaList = bankData.getOrDefault("meta", new ListTag());
            CompoundTag meta = NbtCompat.getCompound(metaList, 0);
            // the first save of a new world, interrupted before meta: nothing was saved yet that could be lost
            boolean interruptedFirstSave = bankData.getOrDefault("users", new ListTag()).isEmpty()
                    && bankData.getOrDefault("bankAccounts", new ListTag()).isEmpty()
                    && !fileExists(getAbsoluteSavePath(ITEM_IDS_FILE_NAME)) && !fileExists(getAbsoluteSavePath(OLD_BANK_DATA_FILE_NAME))
                    && !fileExists(getAbsoluteSavePath(BANK_ACCOUNT_BINDINGS_FILE_NAME)) && !folderExists(getAbsoluteSavePath(COMPANIES_FOLDER_NAME));
            String lost = metaList.isEmpty() && !interruptedFirstSave ? "meta" : null;
            for (String list : new String[]{"users", "bankAccounts"}) {
                // only "empty" is compared, not the number: a crash can leave lists of two saves
                boolean expected = meta.contains(list + "Count") ? NbtCompat.getInt(meta, list + "Count") > 0
                        : !bankData.containsKey(list) && NbtCompat.getInt(meta, "nextAccountNumber") > 1;
                if (lost == null && expected && bankData.getOrDefault(list, new ListTag()).isEmpty())
                    lost = list;
            }
            if (lost != null) {
                bankLoadState = LoadState.NOT_LOADED;
                refuse(BANK_DATA_FOLDER_NAME, "is not complete: its folder " + lost + " is missing or empty. "
                        + (fileExists(getAbsoluteSavePath(OLD_BANK_DATA_FILE_NAME)) ? "The old " + OLD_BANK_DATA_FILE_NAME + " is still there: if the "
                        + "update of this world from version 1.x was interrupted, remove the " + BANK_DATA_FOLDER_NAME + " folder and start again. " : ""));
            }
        }
        ServerBankManager bankManager = (ServerBankManager) BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
        if(bankData.isEmpty() || !bankData.containsKey("itemCentScaleFactors")) {

            if(bankManager != null)
                bankManager.setupDefaultItems();
            //return false;
        }

        if(bankManager != null) {
            if (bankManager.load(bankData)) {
                bankDataLoaded = true;
                bankLoadState = LoadState.LOADED;
                return true;
            }
            bankDataLoaded = false;
            bankLoadState = LoadState.NOT_LOADED;
            refuseDamagedEntry(BANK_DATA_FOLDER_NAME, bankManager.getLoadProblem()); // BS-383
        }
        bankDataLoaded = false;
        // Folder absent → fresh world (saving creates it); folder present but unreadable →
        // never overwrite it (see LoadState).
        bankLoadState = folderExists(getAbsoluteSavePath(BANK_DATA_FOLDER_NAME))
                ? LoadState.NOT_LOADED : LoadState.FRESH;
        return false;
    }
    /**
     * Persists the external-currency binding table (Task #33, v2.0.5) to
     * {@code BankAccountBindings.nbt}. Master only — slaves don't own the table.
     * Gated by the shared save-load-state discipline so a failed load can never
     * be silently overwritten with an empty state.
     */
    public boolean save_bankAccountBindings()
    {
        return save_bankAccountBindings(true);
    }

    public boolean save_bankAccountBindings(boolean forced)
    {
        if (!canSave("BankAccountBindings", bankAccountBindingsLoadState))
            return false;
        if (BACKEND_INSTANCES.BANK_ACCOUNT_BINDINGS == null)
            return false;
        // Task #55: timer path skips a clean binding table. A forced save always writes.
        // BankAccountBindings already tracks a single dirty flag (hasChanges/clearChanges);
        // this just stops honouring it on the timer path only when nothing changed.
        if (!forced && !BACKEND_INSTANCES.BANK_ACCOUNT_BINDINGS.hasChanges())
            return true;
        CompoundTag tag = new CompoundTag();
        boolean success = BACKEND_INSTANCES.BANK_ACCOUNT_BINDINGS.save(tag);
        if (success)
            success = saveDataCompound(getAbsoluteSavePath(BANK_ACCOUNT_BINDINGS_FILE_NAME), tag); // Issue #80
        if (success)
            BACKEND_INSTANCES.BANK_ACCOUNT_BINDINGS.clearChanges();
        return success;
    }

    /**
     * Loads {@code BankAccountBindings.nbt}. A missing file is treated as a fresh
     * world (state becomes {@link LoadState#FRESH} so saves may create it); a
     * present-but-unreadable file refuses the start (BS-378).
     */
    public boolean load_bankAccountBindings()
    {
        if (BACKEND_INSTANCES.BANK_ACCOUNT_BINDINGS == null)
            return false;
        Path filePath = getAbsoluteSavePath(BANK_ACCOUNT_BINDINGS_FILE_NAME);
        boolean fileWasPresent = fileExists(filePath);
        if (!fileWasPresent) {
            // Fresh world / first boot on the feature — clean-slate empty table is fine.
            BACKEND_INSTANCES.BANK_ACCOUNT_BINDINGS.clear();
            bankAccountBindingsLoadState = LoadState.FRESH;
            return true;
        }
        CompoundTag tag = readDataCompound(filePath);
        if (tag != null)
            refuseIfNewer(BANK_ACCOUNT_BINDINGS_FILE_NAME, tag.contains(BankAccountBindings.NBT_VERSION)
                    ? NbtCompat.getInt(tag, BankAccountBindings.NBT_VERSION) : 1, BankAccountBindings.SCHEMA_VERSION);
        if (tag != null && BACKEND_INSTANCES.BANK_ACCOUNT_BINDINGS.load(tag)) {
            bankAccountBindingsLoadState = LoadState.LOADED;
            return true;
        }
        // BS-378: the file holds the locked and leftover amounts of linked accounts
        bankAccountBindingsLoadState = LoadState.NOT_LOADED;
        refuseUnreadable(BANK_ACCOUNT_BINDINGS_FILE_NAME);
        return false;
    }

    /**
     * Task #43 (v2.1.0). Persists the {@code CompanyManager} to
     * {@code <world>/data/BankSystem/Companies/} as a chunked-NBT folder mirroring
     * {@code Bank_data/}. Master only.
     */
    public boolean save_companies() {
        return save_companies(true);
    }

    public boolean save_companies(boolean forced) {
        if (!canSave("Companies", companiesLoadState)) return false;
        net.kroia.banksystem.banking.company.CompanyManager mgr =
                net.kroia.banksystem.banking.company.CompanyManager.get();
        if (mgr == null) return true; // Slave / not installed — nothing to save.
        // Task #55: timer path skips a clean company store. A forced save always writes.
        if (!forced && !mgr.isPersistDirty())
            return true;
        Map<String, ListTag> data = new HashMap<>();
        boolean success = mgr.save(data);
        success &= saveDataCompoundListMap(getAbsoluteSavePath(COMPANIES_FOLDER_NAME), data); // Issue #80
        if (success)
            mgr.clearPersistDirty();
        return success;
    }

    /**
     * Task #43 (v2.1.0). Loads the Companies chunked-NBT folder. Missing folder →
     * fresh world (LoadState.FRESH so the first save may create it). Unreadable → start refused
     * (BS-378). Called from {@link #loadAll()} after {@code load_bank()} +
     * {@code load_bankAccountBindings()} so Company bank-account references can resolve.
     */
    public boolean load_companies() {
        net.kroia.banksystem.banking.company.CompanyManager mgr =
                net.kroia.banksystem.banking.company.CompanyManager.get();
        if (mgr == null) {
            // Slave or CompanyManager not installed yet — treat as clean-slate.
            companiesLoadState = LoadState.FRESH;
            return true;
        }
        Path folder = getAbsoluteSavePath(COMPANIES_FOLDER_NAME);
        if (!folderExists(folder)) {
            companiesLoadState = LoadState.FRESH;
            return true;
        }
        Map<String, ListTag> data = readDataCompoundListMap(folder);
        if (data == null) {
            companiesLoadState = LoadState.NOT_LOADED;
            refuseUnreadable(COMPANIES_FOLDER_NAME); // BS-378
        }
        refuseIfNewer(COMPANIES_FOLDER_NAME, metaVersion(data), net.kroia.banksystem.banking.company.CompanyManager.SAVE_VERSION);
        if (bankDataMissing && !data.getOrDefault("companies", new ListTag()).isEmpty()) {
            companiesLoadState = LoadState.NOT_LOADED;
            refuse(BANK_DATA_FOLDER_NAME, "is missing, but the companies in " + COMPANIES_FOLDER_NAME + " need their accounts. ");
        }
        boolean success = mgr.load(data);
        companiesLoadState = success ? LoadState.LOADED : LoadState.NOT_LOADED;
        if (!success)
            refuseDamagedEntry(COMPANIES_FOLDER_NAME, mgr.getLoadProblem()); // BS-383
        return success;
    }

    /**
     * Compatibility-mode counterpart of the {@link #backupFailedSubsystemData()} recovery for
     * the ItemIDs subsystem (Issue #60): when ItemIDs.nbt was present but unreadable, move it
     * aside, release the registration latch and register the default items, so the compat
     * migration runs against a usable registry.
     *
     * @return {@code false} only when the unreadable file could not be moved aside (the
     *         subsystem then stays save-prohibited and the latch armed)
     */
    public boolean recoverUnreadableItemIDsForCompatMode()
    {
        if (itemIDsLoadState != LoadState.NOT_LOADED)
            return true;
        if (!backupPath(getAbsoluteSavePath(ITEM_IDS_FILE_NAME), ".corrupt-" + System.currentTimeMillis()))
            return false;
        itemIDsLoadState = LoadState.FRESH;
        ItemIDManager.markRegistryReady();
        BACKEND_INSTANCES.ITEM_ID_MANAGER.createDefaultItemIDs();
        return true;
    }

    public boolean load_bank_compatibilityMode()
    {
        CompoundTag data = readDataCompound(getAbsoluteSavePath(OLD_BANK_DATA_FILE_NAME));
        if (data == null ? fileExists(getAbsoluteSavePath(OLD_BANK_DATA_FILE_NAME)) : !data.contains("banking")) {
            bankLoadState = LoadState.NOT_LOADED;
            refuseUnreadable(OLD_BANK_DATA_FILE_NAME); // BS-378
        }
        ServerBankManager bankManager = (ServerBankManager) BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
        if(bankManager != null) {
            if (data == null) {
                bankManager.setupDefaultItems();
                // No old-format data on disk → fresh from the bank subsystem's perspective.
                bankLoadState = LoadState.FRESH;
                return false;
            }
            CompoundTag bankData = NbtCompat.getCompound(data, "banking");

            OldBankDataLoader oldBankDataLoader = new OldBankDataLoader(bankManager);
            if (oldBankDataLoader.load(bankData)) {
                bankDataLoaded = true;
                bankLoadState = LoadState.LOADED;
                // BACKEND_INSTANCES.SERVER_EVENTS.BANK_DATA_LOADED_FROM_FILE.notifyListeners();

                return true;
            }
            bankLoadState = LoadState.NOT_LOADED;
            refuseDamagedEntry(OLD_BANK_DATA_FILE_NAME, null); // BS-383
        }
        bankDataLoaded = false;
        bankLoadState = LoadState.NOT_LOADED;
        return false;
    }


    public boolean save_globalSettings(Path filePath)
    {
        // Save gate: never overwrite settings.json when it exists but could not be loaded
        // (see LoadState). Fresh worlds (state FRESH) may still create the default file.
        if (!canSave("settings", settingsLoadState))
            return false;
        if (deferLoadSave(BANK_SETTINGS_FILE_NAME))
            return true;
        return BACKEND_INSTANCES.SERVER_SETTINGS.saveSettings(filePath.toString());
    }
    @Override
    public boolean save_globalSettings()
    {
        return save_globalSettings(getGlobalSettingsFilePath());
    }

    public boolean load_globalSettings(Path filePath)
    {
        if(BACKEND_INSTANCES.SERVER_SETTINGS.loadSettings(filePath.toString()))
        {
            globalSettingsLoaded = true;
            settingsLoadState = LoadState.LOADED;
            // Task #119: the pre-2.2.0 Placeholder keys were moved into Integrations by data-migration step 1 (BS-274).
            // Same clamps as the in-game Mod Settings Apply, so a hand-edited file can't bypass them.
            for (String change : net.kroia.banksystem.networking.general.ModSettingsRequest
                    .sanitizeAndListChanges(BACKEND_INSTANCES.SERVER_SETTINGS))
                warn("settings.json value out of range, corrected " + change);
            applyVolatileComponentSettings();
            return true;
        }
        else
        {
            globalSettingsLoaded = false;
            // Existing settings file failed to load — never overwrite it (see LoadState).
            settingsLoadState = LoadState.NOT_LOADED;
            return false;
        }
    }

    /**
     * Applies the config-sourced volatile and deposit-gated component lists
     * ({@code ServerBank.ADDITIONAL_VOLATILE_COMPONENTS} /
     * {@code ServerBank.ADDITIONAL_DEPOSIT_GATED_COMPONENTS}) to {@link VolatileItemComponents}.
     * If either effective set changed, all registered ItemID templates are re-normalized and
     * colliding IDs are merged (see {@link ItemIDManager#renormalizeAndMerge()}) — gated
     * components are stripped at the identity boundary too, so both sets affect identity.
     * <p>
     * Note: on slave servers and clients these local values are later overwritten by the lists
     * carried in the master's SyncItemIDsPacket, so all sides normalize identically.
     * <p>
     * Note on ordering: {@link #loadAll()} calls this <b>before</b> the saved ItemIDs are
     * loaded, so the renormalize below only ever touches this session's freshly created
     * default templates (harmless duplicates). Merges affecting <b>saved</b> world data are
     * exclusively decided by the startup merge guard inside {@code ItemIDManager.load()}.
     */
    private void applyVolatileComponentSettings()
    {
        if(BACKEND_INSTANCES.SERVER_SETTINGS == null)
            return;
        // Non-short-circuiting |: both lists must always be applied.
        boolean changed = VolatileItemComponents.setConfigComponentIds(
                BACKEND_INSTANCES.SERVER_SETTINGS.BANK.ADDITIONAL_VOLATILE_COMPONENTS.get());
        changed |= VolatileItemComponents.setGatedConfigComponentIds(
                BACKEND_INSTANCES.SERVER_SETTINGS.BANK.ADDITIONAL_DEPOSIT_GATED_COMPONENTS.get());
        if(changed)
        {
            ItemIDManager.renormalizeAndMerge();
        }
    }
    @Override
    public boolean load_globalSettings()
    {
        return load_globalSettings(getGlobalSettingsFilePath());
    }

    public Path getGlobalSettingsFilePath()
    {
        return getAbsoluteSavePath(BANK_SETTINGS_FILE_NAME);
    }
    public Path getMetaDataFilePath()
    {
        return getAbsoluteSavePath(META_DATA_FILE_NAME);
    }

    /** NBT key inside {@code Meta_data.nbt} holding the applied effective component set. */
    private static final String APPLIED_COMPONENT_SET_KEY = "appliedComponentSet";
    /** NBT key inside {@code Meta_data.nbt} holding the world-repair audit record. */
    private static final String REPAIR_APPLIED_KEY = "repairApplied";
    /** NBT key inside {@code Meta_data.nbt} holding the warn-path evidence acknowledgment hash. */
    private static final String REPAIR_EVIDENCE_ACK_KEY = "repairEvidenceAcknowledged";

    /**
     * The mod version string read from {@code Meta_data.nbt} at load time — i.e. the
     * BankSystem version that last saved this world. {@code null} until a metadata file
     * with a {@code version} entry has been loaded this session. Report/diagnostic context
     * only (e.g. the world-repair report names it); never used for load decisions.
     */
    private String lastSavedByModVersion = null;

    // World-repair audit record (see recordRepairApplied): loaded from and re-persisted to
    // Meta_data.nbt so the fact that a repair ran survives forever in the world data.
    private long repairAppliedTimestamp = -1;
    private String repairAppliedModVersion = null;
    private int repairAppliedChangedShortCount = -1;

    /**
     * The renumbering-tripwire digest (short→item-name, see
     * {@link ItemIDManager#buildShortNameDigest()}) read from {@code Meta_data.nbt} at load
     * time — i.e. the mapping of the LAST session. {@code null} until a metadata file with
     * a digest has been loaded this session (worlds saved before the tripwire existed, or
     * fresh worlds). Diffed against the live registry by {@link #loadAll()} after the whole
     * load completed; every subsequent {@link #save_metadata()} replaces the on-disk digest
     * with the CURRENT registry state, so healthy renames (confirmed merges, applied world
     * repairs) warn at most once.
     * <p>
     * <b>Retention across loads (Task #16 review):</b> {@code load_metadata()} only
     * OVERWRITES this field when the file actually carries a digest — it never resets it to
     * {@code null}. Safe: the data handler is constructed fresh in every
     * {@code onServerStart} (one instance per world/session), so a stale digest can never
     * leak across worlds. Necessary: on the unreadable-{@code ItemIDs.nbt} recovery path
     * ({@code BankSystemModBackend.loadDataFromFiles()} backup → {@code saveAll()} →
     * second {@code loadAll()}), the intermediate save writes a metadata file WITHOUT a
     * digest (the registry is still empty at that point), so the second pass would
     * otherwise diff against nothing — silencing the tripwire on the one path where every
     * short can change meaning. With retention, the second pass diffs the freshly
     * re-created registry against the PRE-recovery digest and reports the remapping.
     */
    private ListTag storedItemIDDigest = null;

    /**
     * Evidence hash of a cent-shift corruption signature whose repair plan failed
     * cross-validation and was therefore only WARNED about (warn-and-continue path of the
     * world-repair guard). Once recorded, later startups with the SAME evidence log a
     * single WARN line instead of the full ERROR report. Persisted in {@code Meta_data.nbt};
     * cleared (set {@code null}) when a confirmed repair is applied.
     */
    private String acknowledgedRepairEvidenceHash = null;

    public boolean save_metadata()
    {
        return save_metadata(true);
    }

    public boolean save_metadata(boolean forced)
    {
        // Save gate: never overwrite Meta_data.nbt when it exists but could not be loaded
        // (its appliedComponentSet record steers the merge guard — see LoadState).
        if (!canSave("Meta_data", metadataLoadState))
            return false;
        if (deferLoadSave(META_DATA_FILE_NAME))
            return true;
        // Task #55: Meta_data.nbt has no manager of its own, so its dirtiness is derived from
        // (a) a handler-local flag flipped by the component-set / repair-record setters and
        // (b) the ItemIDManager dirty flag — the persisted short→name digest is a projection
        // of the ItemID registry, so any registry change must re-stamp the metadata. This
        // check runs BEFORE save_itemIDs() in saveAll(), while the ItemID flag is still set.
        if (!forced && !metadataDirty && !ItemIDManager.isPersistDirty())
            return true;
        CompoundTag data = new CompoundTag();
        // Save-format stamp (BankSystemSaveFormat): legacy files carry no such key and are
        // re-stamped by this very call on their first post-update save (save_metadata()
        // already runs at the end of every startup merge-guard pass).
        data.putInt(BankSystemSaveFormat.KEY_FORMAT_VERSION, BankSystemSaveFormat.META_DATA_FORMAT_CURRENT);
        // The mod version string is kept alongside the format version: the format version
        // gates loading, the mod version provides human-readable provenance ("world last
        // saved by BankSystem x.y.z") for logs and repair reports.
        data.putString("version", BankSystemMod.VERSION);
        // Persist the effective volatile/deposit-gated component set that the ItemID
        // registry was last normalized with. The startup merge guard compares it against
        // the current set on the next load (see ItemIDManager#detectCollapseCollisions).
        if(appliedEffectiveComponentSet != null)
        {
            ListTag setTag = new ListTag();
            for(String id : appliedEffectiveComponentSet)
                setTag.add(StringTag.valueOf(id));
            data.put(APPLIED_COMPONENT_SET_KEY, setTag);
        }
        // World-repair audit record: persisted forever once a repair ran on this world.
        if (repairAppliedTimestamp > 0)
        {
            CompoundTag repairTag = new CompoundTag();
            repairTag.putLong("timestamp", repairAppliedTimestamp);
            repairTag.putString("modVersion", repairAppliedModVersion == null ? "" : repairAppliedModVersion);
            repairTag.putInt("changedShortCount", repairAppliedChangedShortCount);
            data.put(REPAIR_APPLIED_KEY, repairTag);
        }
        // Warn-path acknowledgment: suppresses the repeated full ERROR report for an
        // already-reported (validation-failed) evidence state — see the field Javadoc.
        if (acknowledgedRepairEvidenceHash != null)
            data.putString(REPAIR_EVIDENCE_ACK_KEY, acknowledgedRepairEvidenceHash);
        // Renumbering tripwire (Task #16): persist the CURRENT short→item-name digest on
        // every save so the next load can detect shorts that silently changed meaning.
        // Master only — slaves never load ItemIDs from disk, so a slave-side digest would
        // describe the master's synced registry and could never be meaningfully diffed.
        if (BACKEND_INSTANCES == null || !BACKEND_INSTANCES.isSlaveServer) {
            ListTag digest = ItemIDManager.buildShortNameDigest();
            if (!digest.isEmpty())
                data.put(BankSystemSaveFormat.KEY_ITEM_ID_DIGEST, digest);
        }
        // Save metadata to a separate file
        boolean success = saveDataCompound(getMetaDataFilePath(), data);
        if (success)
            metadataDirty = false; // reset only after a confirmed successful write (Task #55)
        return success;
    }
    public boolean load_metadata()
    {
        storedEffectiveComponentSet = null;
        appliedEffectiveComponentSet = null;
        // NOTE: storedItemIDDigest is deliberately NOT reset here — see its Javadoc. The
        // handler is constructed fresh per server start, so retention cannot leak across
        // worlds; it exists to bridge the unreadable-file recovery retry.
        boolean fileWasPresent = fileExists(getMetaDataFilePath());
        CompoundTag data = readDataCompound(getMetaDataFilePath());
        if(data == null)
        {
            // Absent file → fresh/pre-2.0 world (compat mode creates it); present but
            // unreadable → never overwrite it with in-memory state (see LoadState).
            metadataLoadState = fileWasPresent ? LoadState.NOT_LOADED : LoadState.FRESH;
            if (fileWasPresent)
                error("Metadata file exists but could not be read. Loading in compatibility mode; "
                        + "the unreadable file is not overwritten (see load-state save gate).");
            else
                // A brand-new world (or a pre-2.0 one) simply has no metadata yet — this is
                // the expected first start, NOT an error. The file is created on the first
                // save. (Previously this logged a misleading "you updated the mod" ERROR on
                // every world creation.)
                info("No BankSystem metadata file found - fresh world or pre-2.0 data. "
                        + "The metadata file is created on the first save.");
            return false;
        }
        // Save-format gate (BankSystemSaveFormat): a missing key is the implicit legacy
        // format 1; anything above this build's supported version means the world was
        // saved by a NEWER BankSystem — abort startup exactly like a newer ItemIDs.nbt
        // (save-prohibited so the newer file on disk stays byte-identical).
        int formatVersion = data.contains(BankSystemSaveFormat.KEY_FORMAT_VERSION)
                ? NbtCompat.getInt(data, BankSystemSaveFormat.KEY_FORMAT_VERSION)
                : 1;
        if (formatVersion > BankSystemSaveFormat.META_DATA_FORMAT_CURRENT)
        {
            metadataLoadState = LoadState.NOT_LOADED;
            savingProhibited = true;
            throw new BankSystemStartupAbortException(
                    "Meta_data.nbt has save-format version " + formatVersion
                            + ", but this BankSystem build (v" + BankSystemMod.VERSION
                            + ") only supports versions up to " + BankSystemSaveFormat.META_DATA_FORMAT_CURRENT
                            + ". This world was saved by a newer BankSystem — update the mod. "
                            + "Nothing was loaded or saved; the world data on disk is untouched.");
        }
        metadataLoadState = LoadState.LOADED;
        // Provenance: which BankSystem build last saved this world. INFO on every load;
        // WARN when the saved version is above the running one (likely mod downgrade —
        // the format gate above still guarantees the files are readable, but newer-build
        // behavior differences may surface).
        if (NbtCompat.contains(data, "version", Tag.TAG_STRING))
        {
            lastSavedByModVersion = NbtCompat.getString(data, "version");
            info("World last saved by BankSystem " + lastSavedByModVersion + ".");
            if (isVersionNewerThan(lastSavedByModVersion, BankSystemMod.VERSION))
                warn("This world was last saved by BankSystem " + lastSavedByModVersion
                        + " but the running build is v" + BankSystemMod.VERSION
                        + " — a mod DOWNGRADE is likely. The data formats are compatible, "
                        + "but consider updating the mod back to avoid behavior differences.");
        }
        // Worlds saved before the merge guard existed have no stored set: null signals the
        // guard to treat this load as a migration (silent healing merge + store the set).
        if(NbtCompat.contains(data, APPLIED_COMPONENT_SET_KEY, Tag.TAG_LIST))
        {
            List<String> set = new ArrayList<>();
            ListTag setTag = NbtCompat.getList(data, APPLIED_COMPONENT_SET_KEY, Tag.TAG_STRING);
            for(Tag element : setTag)
                set.add(NbtCompat.asString(element));
            storedEffectiveComponentSet = set;
            // Keep re-saving what we read until the guard applies a newer set (slave servers
            // never run the guard but must not drop the master-era record from the file).
            appliedEffectiveComponentSet = set;
        }
        // World-repair audit record: adopt what we read so every subsequent save_metadata()
        // re-persists it (the record must never be dropped by an unrelated save).
        if (NbtCompat.contains(data, REPAIR_APPLIED_KEY, Tag.TAG_COMPOUND))
        {
            CompoundTag repairTag = NbtCompat.getCompound(data, REPAIR_APPLIED_KEY);
            repairAppliedTimestamp = NbtCompat.getLong(repairTag, "timestamp");
            repairAppliedModVersion = NbtCompat.getString(repairTag, "modVersion");
            repairAppliedChangedShortCount = NbtCompat.getInt(repairTag, "changedShortCount");
        }
        // Warn-path acknowledgment (reset first: a world without the key must not inherit a
        // previously loaded world's acknowledgment in the same session).
        acknowledgedRepairEvidenceHash = NbtCompat.contains(data, REPAIR_EVIDENCE_ACK_KEY, Tag.TAG_STRING)
                ? NbtCompat.getString(data, REPAIR_EVIDENCE_ACK_KEY)
                : null;
        // Renumbering-tripwire digest of the LAST session. Only OVERWRITTEN when the file
        // carries the key; a key-less file RETAINS the previously read digest (see the
        // field Javadoc: per-session handler instance, so no cross-world leakage — the
        // retention bridges the unreadable-ItemIDs recovery retry, where the intermediate
        // saveAll() drops the digest from disk before the second loadAll() pass). Consumed
        // by loadAll() after the whole load completed; null = no record yet (older save) →
        // the tripwire stays silent.
        if (NbtCompat.contains(data, BankSystemSaveFormat.KEY_ITEM_ID_DIGEST, Tag.TAG_LIST))
            storedItemIDDigest = NbtCompat.getList(data, BankSystemSaveFormat.KEY_ITEM_ID_DIGEST, Tag.TAG_COMPOUND);
        return true;
    }

    /**
     * @return the acknowledged evidence hash of an already-reported, validation-failed
     *         cent-shift signature (see the field Javadoc), or {@code null} when no such
     *         report was acknowledged yet. Consumed by the world-repair guard to decide
     *         between the one-time full ERROR report and the recurring single WARN line.
     */
    public String getAcknowledgedRepairEvidenceHash()
    {
        return acknowledgedRepairEvidenceHash;
    }

    /**
     * Records (or clears, with {@code null}) the warn-path evidence acknowledgment hash.
     * Persisted by the next {@link #save_metadata()} — the startup merge guard invokes that
     * at the end of every load, so the acknowledgment is durable before the first tick.
     *
     * @param hash the evidence hash from {@code ItemIDWorldRepair.evidenceFingerprint},
     *             or {@code null} to clear (after a confirmed repair consumed the evidence)
     */
    public void setAcknowledgedRepairEvidenceHash(String hash)
    {
        acknowledgedRepairEvidenceHash = hash;
        metadataDirty = true; // Task #55
    }

    /**
     * @return the BankSystem version string that last saved this world (read from
     *         {@code Meta_data.nbt}), or {@code null} if not known this session.
     *         Consumed by the world-repair guard for report provenance.
     */
    public String getLastSavedByModVersion()
    {
        return lastSavedByModVersion;
    }

    /**
     * Records the audit entry for an applied ItemID world repair; persisted into
     * {@code Meta_data.nbt} by the next {@link #save_metadata()} (the startup merge guard
     * calls it at the end of every load) and re-persisted on every save thereafter.
     * Called by {@code ItemIDManager.applyCorruptionRepairGuard()} right after a confirmed
     * repair was applied.
     *
     * @param timestamp         epoch millis at which the repair was applied
     * @param modVersion        the BankSystem version that applied the repair
     * @param changedShortCount how many shorts changed meaning (the plan's changed-short set)
     */
    public void recordRepairApplied(long timestamp, String modVersion, int changedShortCount)
    {
        repairAppliedTimestamp = timestamp;
        repairAppliedModVersion = modVersion;
        repairAppliedChangedShortCount = changedShortCount;
        metadataDirty = true; // Task #55
    }

    /**
     * Loose "is version A newer than version B" comparison on dotted version strings
     * (numeric segment-wise; non-numeric segments compared lexicographically). Used for
     * the downgrade WARN and, in ItemIDManager, to tell pre-2.2.0 saves apart (BS-308),
     * where a parse oddity falls back to the safe "source unknown" path.
     */
    static boolean isVersionNewerThan(String a, String b)
    {
        if (a == null || b == null)
            return false;
        String[] partsA = a.trim().split("\\.");
        String[] partsB = b.trim().split("\\.");
        int len = Math.max(partsA.length, partsB.length);
        for (int i = 0; i < len; i++)
        {
            String segA = i < partsA.length ? partsA[i] : "0";
            String segB = i < partsB.length ? partsB[i] : "0";
            int cmp;
            try {
                cmp = Integer.compare(Integer.parseInt(segA), Integer.parseInt(segB));
            } catch (NumberFormatException e) {
                cmp = segA.compareTo(segB);
            }
            if (cmp != 0)
                return cmp > 0;
        }
        return false;
    }

    /**
     * @return the effective component set read from {@code Meta_data.nbt} at load time,
     *         or {@code null} if this world has no record yet (pre-guard world / fresh world).
     *         Consumed by the startup merge guard in {@link ItemIDManager}.
     */
    public List<String> getStoredEffectiveComponentSet()
    {
        return storedEffectiveComponentSet;
    }

    /**
     * Records the effective component set that the ItemID registry has just been normalized
     * with. Called by the startup merge guard after every successful normalization pass;
     * persisted by the next {@link #save_metadata()}.
     *
     * @param set sorted id strings from {@link VolatileItemComponents#getEffectiveComponentIds()}
     */
    public void setAppliedEffectiveComponentSet(List<String> set)
    {
        appliedEffectiveComponentSet = set == null ? null : new ArrayList<>(set);
        metadataDirty = true; // Task #55
    }

    /**
     * Read-only view of the effective component set that the ItemID registry has been
     * normalized with in this session (as assigned by the startup merge guard).
     * Intended for in-game tests only — production code has no need to inspect it.
     *
     * @return an unmodifiable copy of the applied effective component set, or {@code null}
     *         if the guard has not yet written the field this session
     */
    public List<String> getAppliedEffectiveComponentSet_forTesting()
    {
        return appliedEffectiveComponentSet == null ? null : List.copyOf(appliedEffectiveComponentSet);
    }

    /**
     * Moves the on-disk data of every subsystem whose load FAILED this session
     * ({@link LoadState#NOT_LOADED} while data exists on disk) aside to
     * {@code <name>.corrupt-<timestamp>}, so a subsequent fresh-state save can never
     * silently destroy the unreadable original. Subsystems whose backup succeeded are
     * re-marked {@link LoadState#FRESH} (saving may now create new files); subsystems
     * whose backup failed stay {@link LoadState#NOT_LOADED} and therefore stay
     * save-prohibited.
     * <p>
     * Called by the load-failure fallback in
     * {@code BankSystemModBackend.loadDataFromFiles()} before it re-initializes with
     * fresh files. Never reached after a startup abort (merge guard, or unreadable bank data:
     * BS-378) — the {@link BankSystemStartupAbortException} propagates out of
     * {@link #loadAll()} first.
     */
    public void backupFailedSubsystemData() {
        String suffix = ".corrupt-" + System.currentTimeMillis();
        if (metadataLoadState == LoadState.NOT_LOADED && backupPath(getMetaDataFilePath(), suffix))
            metadataLoadState = LoadState.FRESH;
        if (settingsLoadState == LoadState.NOT_LOADED && backupPath(getGlobalSettingsFilePath(), suffix))
            settingsLoadState = LoadState.FRESH;
        if (itemIDsLoadState == LoadState.NOT_LOADED && backupPath(getAbsoluteSavePath(ITEM_IDS_FILE_NAME), suffix)) {
            itemIDsLoadState = LoadState.FRESH;
            // The unreadable file was moved aside — the world is now officially fresh from
            // the ItemID subsystem's perspective, so the load phase is complete: release
            // the registration latch (same release the no-file path performs).
            ItemIDManager.markRegistryReady();
        }
        if (bankLoadState == LoadState.NOT_LOADED && backupPath(getAbsoluteSavePath(BANK_DATA_FOLDER_NAME), suffix))
            bankLoadState = LoadState.FRESH;
        // Only when the compatibility mode skipped load_bankAccountBindings(); an unreadable file refuses the start (BS-378).
        if (bankAccountBindingsLoadState == LoadState.NOT_LOADED
                && backupPath(getAbsoluteSavePath(BANK_ACCOUNT_BINDINGS_FILE_NAME), suffix))
            bankAccountBindingsLoadState = LoadState.FRESH;
        // Task #43 (v2.1.0) — Companies folder must also be backed up when it was never
        // loaded this session (companiesLoadState stays NOT_LOADED when loadAll() took the
        // compatibility-mode early-return path and skipped load_companies()).  Without this,
        // the retry loadAll() in loadDataFromFiles() finds the existing on-disk Companies/
        // folder and loads it, giving stale company data from a previous world/session.
        if (companiesLoadState == LoadState.NOT_LOADED
                && backupPath(getAbsoluteSavePath(COMPANIES_FOLDER_NAME), suffix))
            companiesLoadState = LoadState.FRESH;
    }

    /**
     * Moves a file or folder aside by appending the given suffix to its name.
     *
     * @param path   the file/folder to back up
     * @param suffix backup suffix (e.g. {@code .corrupt-<timestamp>})
     * @return {@code true} when nothing exists at the path (nothing to back up — the
     *         subsystem is genuinely fresh) or when the move succeeded; {@code false}
     *         when the move failed (the caller must keep the subsystem save-prohibited)
     */
    /**
     * BS-195: copies the whole BankSystem data folder to a sibling
     * {@code BankSystem_backup-<label>-<timestamp>} before a confirmed destructive recovery.
     * The open SQLite {@code Database} folder is skipped (the recovery does not touch it).
     *
     * @return {@code true} when the copy succeeded or there is nothing to copy
     */
    public boolean backupDataFolder(String label) {
        Path folder = getAbsoluteSavePath(ITEM_IDS_FILE_NAME).getParent();
        if (folder == null || !Files.isDirectory(folder))
            return true;
        Path target = folder.resolveSibling(folder.getFileName() + "_backup-" + label + "-" + System.currentTimeMillis());
        try (java.util.stream.Stream<Path> entries = Files.list(folder)) {
            Files.createDirectories(target);
            for (Path entry : (Iterable<Path>) entries::iterator) {
                if (entry.getFileName().toString().equals("Database"))
                    continue;
                if (Files.isDirectory(entry))
                    copyFolder(entry, target.resolve(entry.getFileName().toString()));
                else
                    Files.copy(entry, target.resolve(entry.getFileName().toString()));
            }
            warn("Backed up the BankSystem data folder to " + target + " before " + label + ".");
            return true;
        } catch (IOException e) {
            error("Failed to back up the BankSystem data folder to " + target, e);
            return false;
        }
    }

    private boolean backupPath(Path path, String suffix) {
        if (!Files.exists(path))
            return true; // nothing on disk — genuinely fresh
        Path target = path.resolveSibling(path.getFileName().toString() + suffix);
        try {
            Files.move(path, target);
            error("Backed up unreadable BankSystem data: " + path + " -> " + target + ". " +
                    "A fresh file will be created in its place; restore the backup manually if this data matters.");
            return true;
        } catch (IOException e) {
            error("Failed to back up unreadable BankSystem data at " + path +
                    " — it will NOT be overwritten (saves of this subsystem stay disabled).", e);
            return false;
        }
    }



    public static void copyFolder(Path source, Path target) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Path targetDir = target.resolve(source.relativize(dir));
                if (!Files.exists(targetDir)) {
                    Files.createDirectories(targetDir);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Path targetFile = target.resolve(source.relativize(file));
                Files.copy(file, targetFile, StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }
    public static void deleteFolderContents(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) {
            throw new IllegalArgumentException("Provided path is not a directory: " + folder);
        }

        Files.walkFileTree(folder, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                if (!dir.equals(folder)) {
                    Files.delete(dir); // delete subdirectory
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }



    protected void info(String msg)
    {
        BACKEND_INSTANCES.LOGGER.info(msg);
    }
    protected void error(String msg)
    {
        BACKEND_INSTANCES.LOGGER.error("[BankSystemDataHandler] " + msg);
    }
    protected void error(String msg, Throwable e)
    {
        BACKEND_INSTANCES.LOGGER.error("[BankSystemDataHandler] " + msg, e);
    }
    protected void warn(String msg)
    {
        BACKEND_INSTANCES.LOGGER.warn("[BankSystemDataHandler] " + msg);
    }
    protected void debug(String msg)
    {
        BACKEND_INSTANCES.LOGGER.debug("[BankSystemDataHandler] " + msg);
    }
    
}
