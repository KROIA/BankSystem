package net.kroia.banksystem;


import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.setting.ModSettings;
import net.kroia.modutilities.setting.Setting;
import net.kroia.modutilities.setting.SettingsGroup;
import net.kroia.modutilities.setting.parser.CustomJsonParser;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * All server-side settings of the BankSystem mod, persisted to
 * {@code world/data/BankSystem/settings.json}. The file is loaded at startup by
 * {@link net.kroia.banksystem.util.BankSystemDataHandler}; every server (master AND
 * slave) loads its own local file, but only the MASTER's file is editable in-game.
 * <p>
 * Admins can edit these settings in-game via the "Mod Settings" screen
 * ({@code net.kroia.banksystem.screen.custom.ModSettingsScreen}, reachable from the
 * {@code BankSystemSettingScreen} on the master server).
 * <p>
 * <b>DEVELOPER NOTE — when adding a new setting:</b>
 * <ol>
 *   <li>You MUST also add a matching editing field to the Mod Settings screen
 *       ({@code ModSettingsScreen}). The screen builds its fields generically from
 *       {@link #getEditableGroups()}, so a setting in a registered group with a
 *       supported type (Boolean/Integer/Long/Float/String/ItemStack/List&lt;String&gt;)
 *       appears automatically — but you still must add its
 *       label/tooltip lang keys
 *       ({@code gui.banksystem.mod_settings_screen.setting.<Group>.<NAME>[.tooltip]})
 *       and verify the field renders and applies correctly. Unsupported types need
 *       a dedicated editor row.</li>
 *   <li>If the new setting is only read ONCE (at startup / world load / construction
 *       and cached for the server lifetime), mark the field as restart-required in
 *       {@code ModSettingsScreen.RESTART_REQUIRED_SETTINGS}.</li>
 *   <li>Consider whether the value must be propagated to slave servers after a
 *       change (see the per-group propagation decision documented in
 *       {@code ModSettingsRequest.handleOnMasterServer}).</li>
 * </ol>
 */
public final class BankSystemModSettings extends ModSettings {

    private static BankSystemModBackend.Instances BACKEND_INSTANCES;


    public static final int ITEM_FRACTION_SCALE_FACTOR = 100;

    public final Utilities UTILITIES = createGroup(new Utilities());
    public final Player PLAYER = createGroup(new Player());
    public final Bank BANK = createGroup(new Bank());
    public final Audit AUDIT = createGroup(new Audit());
    public final Integrations INTEGRATIONS = createGroup(new Integrations());

    public static void setBackend(BankSystemModBackend.Instances backend) {
        BACKEND_INSTANCES = backend;
    }

    public BankSystemModSettings() {
        super("BankSystemModSettings");
    }


    public static final class Utilities extends SettingsGroup
    {
        /**
         * Seconds between autosaves. Was minute-based until v2.1.0; a crash between a
         * withdrawal and the next save let the bank keep items the player already had in
         * their inventory (item duplication), so the window is now seconds, not minutes.
         */
        public final Setting<Long> SAVE_INTERVAL_SECONDS = registerSetting("SAVE_INTERVAL_SECONDS",5L, Long.class); // 5 seconds
        public final Setting<Long> BALANCE_SNAPSHOT_INTERVAL_MINUTES = registerSetting("BALANCE_SNAPSHOT_INTERVAL_MINUTES",1L, Long.class); // 1 minute; combined with sample-on-change dedup this is now safe for production.
        /**
         * Task #41 (v2.0.7). Minutes between forced writes when balance hasn't changed.
         * Ensures the chart can still draw a continuous line for idle accounts. 0 = disable
         * heartbeat (only balance changes are recorded — chart lines still connect across
         * gaps but no extra rows are emitted).
         */
        public final Setting<Long> BALANCE_SNAPSHOT_HEARTBEAT_MINUTES = registerSetting("BALANCE_SNAPSHOT_HEARTBEAT_MINUTES", 60L, Long.class);
        /**
         * Task #41 (v2.0.7). How often the tiered downsample+prune sweep runs. Higher = less
         * DB work, larger DB between sweeps. 0 = disable retention (WARNING: unbounded growth).
         */
        public final Setting<Long> BALANCE_HISTORY_RETENTION_SWEEP_MINUTES = registerSetting("BALANCE_HISTORY_RETENTION_SWEEP_MINUTES", 60L, Long.class);
        public final Setting<Boolean> LOGGING_ENABLE_INFO = registerSetting("LOGGING_ENABLE_INFO",true, Boolean.class);
        public final Setting<Boolean> LOGGING_ENABLE_WARNING = registerSetting("LOGGING_ENABLE_WARNING",true, Boolean.class);
        public final Setting<Boolean> LOGGING_ENABLE_ERROR = registerSetting("LOGGING_ENABLE_ERROR",true, Boolean.class);
        public final Setting<Boolean> LOGGING_ENABLE_DEBUG = registerSetting("LOGGING_ENABLE_DEBUG",false, Boolean.class);
        /** Task #110: chat alerts for admin actions / suspicion flags, for admins that never ran /banksystem alerts. */
        public final Setting<Boolean> ALERTS_DEFAULT_ON = registerSetting("ALERTS_DEFAULT_ON", true, Boolean.class);
        //public final Setting<Integer> ADMIN_PERMISSION_LEVEL = registerSetting("ADMIN_PERMISSION_LEVEL",2, Integer.class);

        public Utilities() { super("Utilities"); }
    }
    public static final class Player extends SettingsGroup
    {
        public final Setting<Long> STARTING_BALANCE = registerSetting("STARTING_BALANCE", 0L, Long.class); // Starting balance for new players

        /**
         * Task #58 (v2.1.1). Maximum number of bank accounts a single player may CREATE.
         * The auto-created personal account is NOT counted; membership on someone else's
         * shared account and being a company employee also do NOT count — only accounts the
         * player created via {@code /bank create} or {@code /company create} count.
         * A company create consumes one of these slots too.
         * Sentinel {@code -1} = unlimited; {@code 0} = none allowed. Read live at creation
         * time (no restart required).
         */
        public final Setting<Integer> MAX_BANK_ACCOUNTS_PER_PLAYER = registerSetting("MAX_BANK_ACCOUNTS_PER_PLAYER", 3, Integer.class);

        /**
         * Task #58 (v2.1.1). Maximum number of companies a single player may found.
         * Sentinel {@code -1} = unlimited; {@code 0} = none allowed. Read live at creation
         * time (no restart required).
         */
        public final Setting<Integer> MAX_COMPANIES_PER_PLAYER = registerSetting("MAX_COMPANIES_PER_PLAYER", 3, Integer.class);

        /**
         * BS-329. Maximum number of queued (not yet accepted) payments one account can hold when its
         * auto-accept is off. A new payment to a full queue is refused. Read live on the master.
         */
        public final Setting<Integer> PAYMENT_QUEUE_LIMIT = registerSetting("PAYMENT_QUEUE_LIMIT", 20, Integer.class);

        public Player() { super("Player"); }
    }



    public static final class Bank extends SettingsGroup
    {
        public static final class ItemIDArrayParser implements CustomJsonParser<List<ItemID>>
        {
            //private static final ItemStackJsonParser stackParser = new ItemStackJsonParser();
            @Override
            public JsonElement toJson(List<ItemID> value) {
                JsonArray jsonArray = new JsonArray();
                for (ItemID itemID : value) {
                    jsonArray.add(itemID.toJson());
                }
                return jsonArray;
            }

            @Override
            public List<ItemID> fromJson(JsonElement json) {
                List<ItemID> itemIDs = new ArrayList<>();
                if (json.isJsonArray()) {
                    JsonArray jsonArray = json.getAsJsonArray();
                    for (JsonElement element : jsonArray) {
                        ItemID id = ItemID.fromJson(element);
                        if (id != null) {
                           itemIDs.add(id);
                        }
                    }
                }
                return itemIDs;
            }
        }
        /*public static final class ItemIDAndScaleFactorListParser implements CustomJsonParser<List<ItemIDAndScaleFactor>>
        {

            //private static final ItemStackJsonParser stackParser = new ItemStackJsonParser();
            @Override
            public JsonElement toJson(List<ItemIDAndScaleFactor> value) {
                JsonArray jsonArray = new JsonArray();
                for (ItemIDAndScaleFactor item : value) {
                    JsonObject jsonObject = new JsonObject();
                    jsonObject.add("itemID", item.itemID.toJson());
                    jsonObject.addProperty("itemFractionScaleFactor", item.itemFractionScaleFactor);
                    jsonArray.add(jsonObject);
                }
                return jsonArray;
            }

            @Override
            public List<ItemIDAndScaleFactor> fromJson(JsonElement json) {
                List<ItemIDAndScaleFactor> itemList = new ArrayList<>();
                if (json.isJsonArray()) {
                    JsonArray jsonArray = json.getAsJsonArray();
                    for (JsonElement element : jsonArray) {
                        if (element.isJsonObject()) {
                            JsonObject jsonObject = element.getAsJsonObject();
                            ItemID itemID = ItemID.fromJson(jsonObject.get("itemID"));
                            int scaleFactor = jsonObject.has("itemFractionScaleFactor") ? jsonObject.get("itemFractionScaleFactor").getAsInt() : 1;
                            itemList.add(new ItemIDAndScaleFactor(itemID, scaleFactor));
                        }
                    }
                }
                return itemList;
            }
        }*/

        /**
         * Additional <b>volatile item component</b> type ids (e.g. {@code "tfc:food"}) that are
         * stripped from ItemStacks before they participate in ItemID identity.
         * This list extends the datapack tag {@code banksystem:volatile_item_components}
         * (see {@code data/banksystem/tags/data_component_type/volatile_item_components.json})
         * and is meant for server admins who cannot ship a datapack.
         * The list is synced to clients and forwarded to slave servers automatically.
         */
        public final Setting<List<String>> ADDITIONAL_VOLATILE_COMPONENTS = registerSetting(
                "ADDITIONAL_VOLATILE_COMPONENTS",
                new ArrayList<>(),
                new TypeToken<List<String>>() {}.getType());

        /**
         * Additional <b>deposit-gated item component</b> type ids (e.g. {@code "tfc:food"}).
         * Gated components are ignored for ItemID identity (like volatile components), but a
         * physical stack carrying one may only be deposited if it is equivalent to the fresh
         * stack the bank would hand back — this blocks laundering item state through the bank
         * (deposit rotten food, withdraw fresh).
         * This list extends the datapack tag {@code banksystem:deposit_gated_components}
         * (see {@code data/banksystem/tags/data_component_type/deposit_gated_components.json})
         * and is meant for server admins who cannot ship a datapack.
         * The list is synced to clients and forwarded to slave servers automatically.
         */
        public final Setting<List<String>> ADDITIONAL_DEPOSIT_GATED_COMPONENTS = registerSetting(
                "ADDITIONAL_DEPOSIT_GATED_COMPONENTS",
                new ArrayList<>(),
                new TypeToken<List<String>>() {}.getType());

        /**
         * <b>Blacklist-only mode: allow every non-blacklisted item to be banked.</b>
         * <p>
         * Default {@code false} — existing worlds keep today's whitelist behavior where only
         * items explicitly registered via {@code addAllowedItemID} / {@code setupDefaultItems}
         * (seeded from {@link #INITIAL_ALLOWED_ITEMS}) can carry a balance.
         * <p>
         * When set to {@code true}, {@code ServerBankManager.isItemIDAllowed} bypasses the
         * explicit allow-list and returns {@code true} for every valid, non-blacklisted
         * ItemID. Useful for admins running large modpacks who don't want to curate the
         * allowed-items list item-by-item.
         * <p>
         * <b>Blacklist always wins.</b> Items in {@link #INITIAL_BLACKLIST_ITEMS} (bedrock,
         * barrier, command blocks, debug stick, knowledge book, all sub-denomination money
         * items, ...) remain rejected even with allow-all on — the blacklist exists
         * specifically to block dangerous or degenerate items whose banking would corrupt
         * gameplay or the money system.
         * <p>
         * <b>The explicit allow-list stays functional as advisory data.</b> With allow-all
         * on, {@code addAllowedItemID} / {@code removeAllowedItemID} still work and
         * {@code getAllowedItems()} still returns the explicit set — useful if admins
         * later flip allow-all back off. The predicate branches at read-time; the allow-set
         * is never retroactively populated.
         * <p>
         * Read on every allow-check, not cached — toggling it in-game takes effect
         * immediately, no server restart required.
         */
        public final Setting<Boolean> ALLOW_ALL_ITEMS = registerSetting(
                "ALLOW_ALL_ITEMS", false, Boolean.class);

        /**
         * <b>One-shot confirmation flag for the ItemID merge guard.</b>
         * <p>
         * When the effective volatile/deposit-gated component set (datapack tags + the two
         * config lists above) changed since the world was last normalized AND applying the
         * new set would irreversibly merge genuinely distinct ItemIDs (e.g. two different
         * bank items or markets becoming one), the master server <b>refuses to start</b> and
         * logs a report listing every merge. Setting this flag to {@code true} approves that
         * exact merge on the next startup; after the merge is applied the flag is
         * automatically reset to {@code false} and saved, so it can never act as a standing
         * bypass. Harmless <i>healing</i> merges (duplicates collapsing under an unchanged
         * set) never require confirmation. See {@code ItemIDManager.detectCollapseCollisions}.
         */
        public final Setting<Boolean> CONFIRM_ITEMID_MERGE = registerSetting(
                "CONFIRM_ITEMID_MERGE", false, Boolean.class);

        /**
         * <b>One-shot confirmation flag for the ItemID world-repair guard.</b>
         * <p>
         * When world load detects the cent-shift corruption signature (an
         * {@code ItemIDs.nbt} overwritten by a pre-v2.0.3 buggy build with a fresh
         * cent-shifted default mapping while all other world data still references the old
         * shorts — see {@code ItemIDWorldRepair}), the master server <b>refuses to start</b>
         * and logs a full repair report with the proposed short→item remap table. Setting
         * this flag to {@code true} approves that exact repair on the next startup: the old
         * mapping is restored, the previous {@code ItemIDs.nbt} is copied aside as
         * {@code ItemIDs.nbt.pre-repair-<timestamp>}, and the repaired state is persisted.
         * After the repair is applied the flag is automatically reset to {@code false} and
         * saved, so it can never act as a standing bypass — the exact same one-shot contract
         * as {@link #CONFIRM_ITEMID_MERGE}. Healthy worlds never trigger the guard.
         */
        public final Setting<Boolean> CONFIRM_ITEMID_REPAIR = registerSetting(
                "CONFIRM_ITEMID_REPAIR", false, Boolean.class);

        /**
         * <b>One-shot recovery flag for ItemIDs whose mod is missing.</b>
         * <p>
         * When saved ItemIDs no longer load (their mod was removed, or they carry data from a
         * removed mod), the master refuses to start and names the missing mods. Setting this
         * flag to {@code true} removes those items on the next start: the BankSystem data
         * folder is backed up first, then their balances are dropped from every bank account
         * and the ItemIDs are deleted (their numbers stay reserved). Reset to {@code false}
         * after use, same one-shot contract as {@link #CONFIRM_ITEMID_MERGE}.
         */
        public final Setting<Boolean> CONFIRM_ITEMID_REMOVE_MISSING = registerSetting(
                "CONFIRM_ITEMID_REMOVE_MISSING", false, Boolean.class);


        public final List<ItemStack> INITIAL_ALLOWED_ITEMS = createInitialAllowedItems();

        /**
         * Builds the initial allowed-items list. Static so pure consumers (in particular
         * {@code ItemIDWorldRepair.simulateBootOrderAssignment()}, which reconstructs the
         * historical boot-time ItemID registration order) can obtain the exact list content
         * without a live settings instance. The instance field above is what production
         * code reads; the list content is a build-time constant either way.
         */
        public static List<ItemStack> createInitialAllowedItems() {
            return List.of(
                    BankSystemItems.MONEY.get().getDefaultInstance(),
                    Items.IRON_INGOT.getDefaultInstance(),
                    Items.GOLD_INGOT.getDefaultInstance(),
                    Items.DIAMOND.getDefaultInstance(),
                    Items.EMERALD.getDefaultInstance(),
                    Items.COAL.getDefaultInstance());
        }

        //public final Setting<List<ItemIDAndScaleFactor>> INITIAL_ALLOWED_ITEM_IDS = registerSetting("INITIAL_ALLOWED_ITEM_IDS",
        //        new ArrayList<>(List.of(
        //                new ItemIDAndScaleFactor(new ItemID(BankSystemMod.MOD_ID+":"+MoneyItem.NAME), MoneyItem.ITEM_FRACTION_SCALE_FACTOR),
        //                new ItemIDAndScaleFactor(new ItemID("minecraft:iron_ingot")),
        //                new ItemIDAndScaleFactor(new ItemID("minecraft:gold_ingot")),
        //                new ItemIDAndScaleFactor(new ItemID("minecraft:diamond")),
        //                new ItemIDAndScaleFactor(new ItemID("minecraft:emerald")),
        //                new ItemIDAndScaleFactor(new ItemID("minecraft:coal"))
        //        )), // Default allowed item IDs
        //        new TypeToken<List<ItemIDAndScaleFactor>>() {}.getType(),
        //        new ItemIDAndScaleFactorListParser()); // List of allowed item IDs for bank transactions

        public final List<ItemStack> INITIAL_BLACKLIST_ITEMS = createInitialBlacklistItems();

        /**
         * Builds the initial blacklist list. Static for the same reason as
         * {@link #createInitialAllowedItems()} — the list ORDER is load-bearing for
         * {@code ItemIDWorldRepair}'s boot-order candidate mapping: builds that registered
         * the blacklist pre-load minted shorts in exactly this sequence (bedrock=1, ...,
         * money200=19, ...). Do not reorder without checking that consumer.
         */
        public static List<ItemStack> createInitialBlacklistItems() {
            return List.of(
                    //Items.AIR.getDefaultInstance(),
                    Items.BEDROCK.getDefaultInstance(),
                    Items.BARRIER.getDefaultInstance(),
                    Items.STRUCTURE_VOID.getDefaultInstance(),
                    Items.COMMAND_BLOCK.getDefaultInstance(),
                    Items.REPEATING_COMMAND_BLOCK.getDefaultInstance(),
                    Items.CHAIN_COMMAND_BLOCK.getDefaultInstance(),
                    Items.DEBUG_STICK.getDefaultInstance(),
                    Items.KNOWLEDGE_BOOK.getDefaultInstance(),
                    BankSystemItems.MONEY_CENT1.get().getDefaultInstance(),
                    BankSystemItems.MONEY_CENT5.get().getDefaultInstance(),
                    BankSystemItems.MONEY_CENT10.get().getDefaultInstance(),
                    BankSystemItems.MONEY_CENT20.get().getDefaultInstance(),
                    BankSystemItems.MONEY_CENT50.get().getDefaultInstance(),
                    BankSystemItems.MONEY5.get().getDefaultInstance(),
                    BankSystemItems.MONEY10.get().getDefaultInstance(),
                    BankSystemItems.MONEY20.get().getDefaultInstance(),
                    BankSystemItems.MONEY50.get().getDefaultInstance(),
                    BankSystemItems.MONEY100.get().getDefaultInstance(),
                    BankSystemItems.MONEY200.get().getDefaultInstance(),
                    BankSystemItems.MONEY500.get().getDefaultInstance(),
                    BankSystemItems.MONEY1000.get().getDefaultInstance(),
                    BankSystemItems.MONEY5000.get().getDefaultInstance(),
                    BankSystemItems.MONEY10000.get().getDefaultInstance(),
                    BankSystemItems.MONEY20000.get().getDefaultInstance(),
                    BankSystemItems.MONEY50000.get().getDefaultInstance(),
                    BankSystemItems.MONEY100000.get().getDefaultInstance(),
                    BankSystemItems.MONEY500000.get().getDefaultInstance(),
                    BankSystemItems.MONEY1000000.get().getDefaultInstance()
            );
        }

       /* public final Setting<List<ItemID>> BLACKLIST_ITEM_IDS = registerSetting("BLACKLIST_ITEM_IDS",
                new ArrayList<>(List.of(new ItemID("minecraft:air"),
                                new ItemID("minecraft:bedrock"),
                                new ItemID("minecraft:barrier"),
                                new ItemID("minecraft:structure_void"),
                                new ItemID("minecraft:command_block"),
                                new ItemID("minecraft:repeating_command_block"),
                                new ItemID("minecraft:chain_command_block"),
                                new ItemID("minecraft:debug_stick"),
                                new ItemID("minecraft:knowledge_book"),

                                new ItemID(BankSystemMod.MOD_ID+":"+MoneyItem5.NAME),
                                new ItemID(BankSystemMod.MOD_ID+":"+MoneyItem10.NAME),
                                new ItemID(BankSystemMod.MOD_ID+":"+MoneyItem20.NAME),
                                new ItemID(BankSystemMod.MOD_ID+":"+MoneyItem50.NAME),
                                new ItemID(BankSystemMod.MOD_ID+":"+MoneyItem100.NAME),
                                new ItemID(BankSystemMod.MOD_ID+":"+MoneyItem200.NAME),
                                new ItemID(BankSystemMod.MOD_ID+":"+MoneyItem500.NAME),
                                new ItemID(BankSystemMod.MOD_ID+":"+MoneyItem1000.NAME)
                        )), // Default allowed item IDs
                new TypeToken<List<ItemID>>() {}.getType(),
                new ItemIDArrayParser()); // List of allowed item IDs for bank transactions
*/

        // Task #57: the "not-removable" list was deleted end to end. Any item, including
        // banksystem:money, can now be blacklisted. Money is simply a default-on item that
        // leaves the auto-create schedule when disallowed.

        public final Setting<Integer> BANK_DOWNLOAD_BLOCK_UPDATE_TICK_INTERVAL = registerSetting("BANK_DOWNLOAD_BLOCK_UPDATE_TICK_INTERVAL", 20, Integer.class); // Interval in ticks for bank download block updates
        public final Setting<Integer> BANK_UPLOAD_BLOCK_UPDATE_TICK_INTERVAL = registerSetting("BANK_UPLOAD_BLOCK_UPDATE_TICK_INTERVAL", 20, Integer.class); // Interval in ticks for bank upload block updates

        public Bank()
        {
            super("ServerBank");
        }
    }


    /**
     * Task #119 (v2.2.0): optional integrations with other mods / services. Replaces the old
     * {@code Placeholder} group and takes {@code SYNC_ADMIN_FLAG_WITH_PERMISSION} from
     * {@code Utilities}; old files are migrated once by {@link #migrateIntegrations(Path)}.
     * Only PLACEHOLDERS_ENABLED and TOP_COUNT need a restart; everything else is read live.
     */
    public static final class Integrations extends SettingsGroup
    {
        /** Off: {@code BankSystemPlaceholders.start} is skipped at server start (restart required). */
        public final Setting<Boolean> PLACEHOLDERS_ENABLED = registerSetting("PLACEHOLDERS_ENABLED", true, Boolean.class);
        // Placeholder names are fixed (see BankSystemPlaceholders); only refresh and formatting are configurable.
        public final Setting<Integer> PLAYER_REFRESH_MS = registerSetting("PLAYER_REFRESH_MS", 1000, Integer.class);
        public final Setting<Integer> SERVER_REFRESH_MS = registerSetting("SERVER_REFRESH_MS", 30000, Integer.class);
        public final Setting<Integer> TOP_COUNT = registerSetting("TOP_COUNT", 10, Integer.class);
        /** Money display pattern; {@code %s} is replaced by the formatted number, e.g. "$%s" or "%s €". */
        public final Setting<String> MONEY_FORMAT = registerSetting("MONEY_FORMAT", "$%s", String.class);
        /** Task #107: keep the BankSystem admin flag in sync with the permission node banksystem.admin (see AdminFlagSync). */
        public final Setting<Boolean> SYNC_ADMIN_FLAG_WITH_PERMISSION = registerSetting("SYNC_ADMIN_FLAG_WITH_PERMISSION", false, Boolean.class);
        /** Off: the Numismatics provider behaves exactly like an uninstalled mod (see BankSystemModBackend.providerEnabled). */
        public final Setting<Boolean> NUMISMATICS_ENABLED = registerSetting("NUMISMATICS_ENABLED", true, Boolean.class);
        /** Off: the Lightman's Currency provider behaves exactly like an uninstalled mod. */
        public final Setting<Boolean> LIGHTMANS_CURRENCY_ENABLED = registerSetting("LIGHTMANS_CURRENCY_ENABLED", true, Boolean.class);
        /** Off: the Bank Interface block (CC: Tweaked) answers every call with nil, "disabled on this server". Read live on every call. */
        public final Setting<Boolean> COMPUTERCRAFT_ENABLED = registerSetting("COMPUTERCRAFT_ENABLED", true, Boolean.class);
        /** Display drawing interface (provisional defaults, see the BS-319 benchmark): render() calls per second and block. Read live. */
        public final Setting<Integer> DISPLAY_MAX_RENDERS_PER_SECOND = registerSetting("DISPLAY_MAX_RENDERS_PER_SECOND", 5, Integer.class);
        /** Display drawing interface: draw calls a script may collect per frame (between two render() calls). Read live. */
        public final Setting<Integer> DISPLAY_MAX_DRAW_CALLS = registerSetting("DISPLAY_MAX_DRAW_CALLS", 256, Integer.class);
        /** Display drawing interface: points one drawLineSeries() call may hold. Read live. */
        public final Setting<Integer> DISPLAY_MAX_SERIES_POINTS = registerSetting("DISPLAY_MAX_SERIES_POINTS", 1024, Integer.class);
        /** Discord webhook feed of bank events (master / standalone only). */
        public final Setting<Boolean> DISCORD_ENABLED = registerSetting("DISCORD_ENABLED", false, Boolean.class);

        public Integrations() { super("Integrations"); }
    }

    /**
     * Tasks #111 / #114 / #115 (v2.2.0) — suspicious-activity flags (see {@code SuspicionChecks}).
     * Read live on the master. Money amounts are whole money units (dollars), not cents.
     */
    public static final class Audit extends SettingsGroup
    {
        public final Setting<Boolean> LAUNDERING_FLAG_ENABLED = registerSetting("LAUNDERING_FLAG_ENABLED", true, Boolean.class);
        public final Setting<Long> LAUNDERING_MIN_AMOUNT = registerSetting("LAUNDERING_MIN_AMOUNT", 1_000_000L, Long.class);
        public final Setting<Integer> LAUNDERING_WINDOW_HOURS = registerSetting("LAUNDERING_WINDOW_HOURS", 24, Integer.class);
        public final Setting<Boolean> LARGE_NOTE_WITHDRAWAL_FLAG_ENABLED = registerSetting("LARGE_NOTE_WITHDRAWAL_FLAG_ENABLED", true, Boolean.class);
        public final Setting<Long> LARGE_NOTE_WITHDRAWAL_AMOUNT = registerSetting("LARGE_NOTE_WITHDRAWAL_AMOUNT", 10_000_000L, Long.class);
        public final Setting<Boolean> WEALTH_JUMP_FLAG_ENABLED = registerSetting("WEALTH_JUMP_FLAG_ENABLED", true, Boolean.class);
        public final Setting<Integer> WEALTH_SWEEP_MINUTES = registerSetting("WEALTH_SWEEP_MINUTES", 10, Integer.class);
        public final Setting<Integer> WEALTH_JUMP_PERCENT = registerSetting("WEALTH_JUMP_PERCENT", 100, Integer.class);
        public final Setting<Long> WEALTH_JUMP_AMOUNT = registerSetting("WEALTH_JUMP_AMOUNT", 1_000_000L, Long.class);
        public final Setting<Integer> WEALTH_JUMP_COOLDOWN_HOURS = registerSetting("WEALTH_JUMP_COOLDOWN_HOURS", 6, Integer.class);
        public final Setting<Boolean> NEW_ACCOUNT_TRANSFER_FLAG_ENABLED = registerSetting("NEW_ACCOUNT_TRANSFER_FLAG_ENABLED", true, Boolean.class);
        public final Setting<Long> NEW_ACCOUNT_TRANSFER_AMOUNT = registerSetting("NEW_ACCOUNT_TRANSFER_AMOUNT", 1_000_000L, Long.class);
        public final Setting<Integer> NEW_ACCOUNT_AGE_HOURS = registerSetting("NEW_ACCOUNT_AGE_HOURS", 24, Integer.class);
        // Task #112: money-supply growth flag (checked in the wealth sweep)
        public final Setting<Boolean> MONEY_SUPPLY_FLAG_ENABLED = registerSetting("MONEY_SUPPLY_FLAG_ENABLED", true, Boolean.class);
        public final Setting<Integer> MONEY_SUPPLY_GROWTH_PERCENT = registerSetting("MONEY_SUPPLY_GROWTH_PERCENT", 10, Integer.class);
        public final Setting<Long> MONEY_SUPPLY_GROWTH_AMOUNT = registerSetting("MONEY_SUPPLY_GROWTH_AMOUNT", 10_000_000L, Long.class);
        public final Setting<Integer> MONEY_SUPPLY_COOLDOWN_HOURS = registerSetting("MONEY_SUPPLY_COOLDOWN_HOURS", 6, Integer.class);
        // Task #113: daily audit digest
        public final Setting<Boolean> DAILY_DIGEST_ENABLED = registerSetting("DAILY_DIGEST_ENABLED", true, Boolean.class);
        public final Setting<Integer> DIGEST_TOP_N = registerSetting("DIGEST_TOP_N", 10, Integer.class);

        public Audit() { super("Audit"); }
    }




    /**
     * Returns the list of settings groups that are editable through the in-game
     * "Mod Settings" screen and the {@code ModSettingsRequest} GET/SET payloads.
     * <p>
     * This is exactly the set of groups registered via {@code createGroup(...)}:
     * Utilities, Player, ServerBank, Audit and Integrations — unlike StockMarket, BankSystem
     * has no dead (never-registered) group, so ALL groups are listed here. If a
     * group is ever added without being registered through {@code createGroup},
     * it must NOT be added to this list (it would not be part of settings.json).
     *
     * @return the registered, editable settings groups in display order
     */
    public List<SettingsGroup> getEditableGroups()
    {
        return List.of(UTILITIES, PLAYER, BANK, AUDIT, INTEGRATIONS);
    }

    /**
     * Task #119: one-time move of the pre-2.2.0 keys (group {@code Placeholder} and
     * {@code Utilities.SYNC_ADMIN_FLAG_WITH_PERMISSION}) into the {@code Integrations} group,
     * done on the raw file because the old keys are no longer registered. BS-274: run by
     * data-migration step 1 before the settings load. Idempotent: a file that already has an
     * {@code Integrations} group, or none of the old keys, is left untouched. An unreadable
     * file is left untouched too; the settings load gate refuses it without overwriting.
     *
     * @return true if the file was rewritten
     */
    public static boolean migrateIntegrations(Path file) throws java.io.IOException {
        JsonObject root;
        JsonObject moved;
        try {
            root = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            if (root.has("Integrations")) return false;
            moved = root.has("Placeholder") ? root.getAsJsonObject("Placeholder").deepCopy() : new JsonObject();
            JsonObject utilities = root.getAsJsonObject("Utilities");
            if (utilities != null && utilities.has("SYNC_ADMIN_FLAG_WITH_PERMISSION"))
                moved.add("SYNC_ADMIN_FLAG_WITH_PERMISSION", utilities.remove("SYNC_ADMIN_FLAG_WITH_PERMISSION"));
        } catch (RuntimeException e) {
            return false; // not a JSON object (or old groups of the wrong type)
        }
        if (moved.size() == 0) return false;
        root.remove("Placeholder");
        root.add("Integrations", moved);
        net.kroia.modutilities.persistence.DataPersistence.writeJsonAtomically(file,
                new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root));
        return true;
    }

    /**
     * BS-278: drops {@code Utilities.BALANCE_SNAPSHOT_MAX_RECORDS_PER_ITEM} (no effect since 2.0.7, removed in 2.2.0)
     * from the raw file. Run by data-migration step 2 before the settings load. Idempotent; a file without the key,
     * or one that is not a JSON object, is left untouched.
     *
     * @return true if the file was rewritten
     */
    public static boolean removeObsoleteSettings(Path file) throws java.io.IOException {
        JsonObject root;
        try {
            root = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            JsonObject utilities = root.getAsJsonObject("Utilities");
            if (utilities == null || utilities.remove("BALANCE_SNAPSHOT_MAX_RECORDS_PER_ITEM") == null) return false;
        } catch (RuntimeException e) {
            return false; // not a JSON object (or Utilities of the wrong type)
        }
        net.kroia.modutilities.persistence.DataPersistence.writeJsonAtomically(file,
                new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root));
        return true;
    }

    /**
     * ---------------------------------------------------------------------------------------
     *                Utilities for creating and managing settings groups
     * ---------------------------------------------------------------------------------------
     */

    @Override
    public boolean saveSettings(String filePath) {
        boolean success = super.saveSettings(filePath);
        if (success) {
            BACKEND_INSTANCES.SERVER_EVENTS.SETTINGS_SAVED_TO_FILE.notifyListeners();
        }
        return success;
    }

    @Override
    public boolean loadSettings(String filePaht) {
        boolean success = super.loadSettings(filePaht);
        if (success) {
            BACKEND_INSTANCES.SERVER_EVENTS.SETTINGS_LOADED_FROM_FILE.notifyListeners();
        }
        return success;
    }
}
