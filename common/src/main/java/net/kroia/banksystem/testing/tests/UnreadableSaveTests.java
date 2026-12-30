package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.banking.bank.ServerBank;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.bankmanager.BankManager;
import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.banking.binding.BankAccountBindings;
import net.kroia.banksystem.banking.company.CompanyManager;
import net.kroia.banksystem.banking.ledger.TransactionLedger;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.testing.LiveStateGuard;
import net.kroia.banksystem.util.BankSystemDataHandler;
import net.kroia.banksystem.util.BankSystemEvents;
import net.kroia.banksystem.util.BankSystemStartupAbortException;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.modutilities.NbtCompat;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * BS-378: one unreadable save file must never cost bank data. Each test runs the real load and save paths of the backend
 * on a scratch world in a temp folder, with scratch managers swapped in; "restart" is a new handler and new managers.
 * Dedicated server only: in singleplayer the client reads the ItemID registry that is swapped meanwhile.
 */
public class UnreadableSaveTests extends TestSuite {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000037801");
    private static final long BALANCE = 123_456L;

    private interface Body { TestResult run(Path root) throws Exception; }

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.DATA_PERSISTENCE;
    }

    @Override
    public void registerTests() {
        addTest("restart_keeps_account_and_company", () -> inScratchWorld(root -> expectLoaded(root)));
        addTest("damaged_bank_chunk_refuses_start", () -> damaged("Bank_data", "Bank_data/bankAccounts"));
        addTest("damaged_users_chunk_refuses_start", () -> damaged("Bank_data", "Bank_data/users"));
        addTest("damaged_companies_refuses_start", () -> damaged("Companies", "Companies/companies"));
        addTest("damaged_bindings_refuses_start", () -> damaged("BankAccountBindings.nbt", "BankAccountBindings.nbt"));
        addTest("damaged_item_ids_refuses_start", () -> damaged("ItemIDs.nbt", "ItemIDs.nbt"));
        // BS-383: one damaged entry in readable files
        addTest("damaged_account_refuses_start", () -> damagedEntry("Bank_data has a damaged entry: account entry 0", "bankAccounts", e -> e.remove("banks")));
        addTest("damaged_balance_refuses_start", () -> damagedEntry("Bank_data", "bankAccounts", e -> firstBank(e).remove("balance")));
        addTest("damaged_member_list_refuses_start", () -> damagedEntry("Bank_data", "bankAccounts", e -> e.putString("users", "x")));
        addTest("damaged_user_refuses_start", () -> damagedEntry("Bank_data has a damaged entry: user entry 0 'BS378Player'", "users", e -> e.remove("userUUID")));
        addTest("damaged_company_refuses_start", () -> damagedEntry("Companies has a damaged entry: company entry 0", "companies", e -> e.remove("name")));
        addTest("balance_of_removed_item_still_starts", () -> inScratchWorld(root -> {
            editEntry(root, "Bank_data", "bankAccounts", e -> NbtCompat.getCompound(firstBank(e), "itemID").putShort("id", (short) 32000));
            String refusal = restart(root);
            return refusal == null ? pass("started without the balance of an item that no longer exists") : fail("start refused: " + refusal);
        }));
        // BS-384
        addTest("missing_item_ids_refuses_start", () -> inScratchWorld(root -> {
            Files.delete(data(root).resolve("ItemIDs.nbt"));
            return refusedUnchanged(root, "ItemIDs.nbt is missing");
        }));
        addTest("missing_metadata_keeps_accounts", () -> inScratchWorld(root -> {
            Files.delete(data(root).resolve("Meta_data.nbt"));
            return expectLoaded(root);
        }));
        addTest("damaged_metadata_keeps_accounts", () -> inScratchWorld(root -> {
            Files.write(data(root).resolve("Meta_data.nbt"), garbage());
            return expectLoaded(root);
        }));
        addTest("damaged_old_format_refuses_start", () -> inScratchWorld(root -> {
            delete(data(root));
            Files.createDirectories(data(root));
            Files.write(data(root).resolve("Bank_data.dat"), garbage());
            Files.writeString(data(root).resolve("settings.json"), "{}"); // else the default settings are created
            return refusedUnchanged(root, "Bank_data.dat");
        }));
        addTest("old_format_world_still_starts", () -> inScratchWorld(this::oldFormat));
        addTest("old_format_first_session_saves_companies", () -> inScratchWorld(this::oldFormatFirstSession)); // BS-386
        // BS-387
        addTest("leftover_old_file_is_ignored", () -> inScratchWorld(root -> {
            writeOldFormat(root);
            TestResult r = expectLoaded(root);
            return r.passed() ? assertTrue("the old file is left alone", Files.exists(data(root).resolve("Bank_data.dat"))) : r;
        }));
        addTest("failed_conversion_keeps_old_file", () -> inScratchWorld(root -> {
            delete(data(root));
            writeOldFormat(root);
            Files.write(data(root).resolve("Bank_data"), garbage()); // a file where the folder must go: the save fails
            String refusal = restart(root);
            if (refusal != null) return fail("start refused: " + refusal);
            return assertTrue("Bank_data.dat is still there", Files.exists(data(root).resolve("Bank_data.dat")));
        }));
        addTest("conversion_interrupted_in_first_list_starts_again", () -> inScratchWorld(root -> {
            delete(data(root));
            writeOldFormat(root);
            Files.createDirectories(data(root).resolve("Bank_data/meta.tmp"));
            Files.write(data(root).resolve("Bank_data/meta.tmp/chunk_0.nbt"), garbage());
            return convertedDiamonds(root);
        }));
        addTest("stray_file_does_not_hide_old_format", () -> inScratchWorld(root -> {
            delete(data(root));
            writeOldFormat(root);
            Files.createDirectories(data(root).resolve("Bank_data"));
            Files.writeString(data(root).resolve("Bank_data/desktop.ini"), "x");
            return convertedDiamonds(root);
        }));
        addTest("interrupted_first_save_of_new_world_starts", () -> inScratchWorld(root -> {
            delete(data(root));
            String refusal = restart(root);
            if (refusal != null) return fail("new world refused: " + refusal);
            BankSystemModBackend.getInstances_forTesting().SERVER_DATA_HANDLER.saveAll();
            for (String later : new String[]{"Bank_data/meta", "ItemIDs.nbt", "BankAccountBindings.nbt", "Companies"}) // written after users
                delete(data(root).resolve(later));
            refusal = restart(root);
            if (refusal != null) return fail("start refused: " + refusal);
            manager().onPlayerJoin(PLAYER, "BS378Player");
            return assertTrue("the first player gets a personal account", manager().getPersonalBankAccount(PLAYER) != null);
        }));
        addTest("cut_off_copy_with_bindings_refuses_start", () -> inScratchWorld(root -> {
            delete(data(root));
            String refusal = restart(root);
            if (refusal != null) return fail("new world refused: " + refusal);
            BankSystemModBackend.getInstances_forTesting().SERVER_DATA_HANDLER.saveAll();
            if (!Files.exists(data(root).resolve("BankAccountBindings.nbt"))) return fail("setup: no bindings file");
            for (String lost : new String[]{"Bank_data/meta", "ItemIDs.nbt", "Companies"}) delete(data(root).resolve(lost));
            return refusedUnchanged(root, "its folder meta is missing");
        }));
        addTest("missing_bank_data_with_companies_refuses_start", () -> inScratchWorld(root -> {
            delete(data(root).resolve("Bank_data"));
            return refusedUnchanged(root, "Bank_data is missing");
        }));
        addTest("copy_without_empty_folders_starts", () -> inScratchWorld(root -> {
            delete(data(root));
            String refusal = restart(root);
            if (refusal != null) return fail("new world refused: " + refusal);
            BankSystemModBackend.getInstances_forTesting().SERVER_DATA_HANDLER.saveAll();
            Path meta = data(root).resolve("Bank_data/meta/chunk_0.nbt");
            CompoundTag tag = NbtIo.readCompressed(meta, NbtAccounter.unlimitedHeap());
            NbtCompat.getCompound(NbtCompat.getList(tag, "data", 10), 0).putInt("nextAccountNumber", 5); // all accounts were deleted again
            NbtIo.writeCompressed(tag, meta);
            for (String empty : new String[]{"users", "bankAccounts"}) delete(data(root).resolve("Bank_data").resolve(empty));
            refusal = restart(root);
            return refusal == null ? pass("started") : fail("start refused: " + refusal);
        }));
        addTest("crash_before_meta_is_written_starts", () -> inScratchWorld(root -> {
            Path meta = data(root).resolve("Bank_data/meta/chunk_0.nbt");
            CompoundTag tag = NbtIo.readCompressed(meta, NbtAccounter.unlimitedHeap());
            CompoundTag old = NbtCompat.getCompound(NbtCompat.getList(tag, "data", 10), 0); // as the save before the first account wrote it
            old.putInt("usersCount", 0);
            old.putInt("bankAccountsCount", 0);
            old.putInt("nextAccountNumber", 1);
            NbtIo.writeCompressed(tag, meta);
            TestResult r = expectLoaded(root);
            if (!r.passed()) return r;
            Map<String, ListTag> lists = new java.util.LinkedHashMap<>();
            manager().save(lists);
            CompoundTag saved = NbtCompat.getCompound(lists.get("meta"), 0);
            r = assertTrue("the next account number is above every used one", NbtCompat.getInt(saved, "nextAccountNumber")
                    > manager().getPersonalBankAccount(PLAYER).getAccountNumber());
            return r.passed() ? assertEquals("meta is written last", "meta", new java.util.ArrayList<>(lists.keySet()).getLast()) : r;
        }));
        for (String missing : new String[]{"meta", "users", "bankAccounts"})
            addTest("missing_" + missing + "_folder_refuses_start", () -> inScratchWorld(root -> {
                delete(data(root).resolve("Bank_data").resolve(missing));
                return refusedUnchanged(root, "Bank_data is not complete");
            }));
        for (String emptied : new String[]{"users", "bankAccounts"})
            addTest("emptied_" + emptied + "_folder_refuses_start", () -> inScratchWorld(root -> {
                Files.delete(data(root).resolve("Bank_data").resolve(emptied).resolve("chunk_0.nbt"));
                return refusedUnchanged(root, "Bank_data is not complete");
            }));
        addTest("empty_bank_still_starts", () -> inScratchWorld(root -> {
            delete(data(root));
            for (int i = 0; i < 3; i++) {
                String refusal = restart(root);
                if (refusal != null) return fail("start " + i + " refused: " + refusal);
                BankSystemModBackend.getInstances_forTesting().SERVER_DATA_HANDLER.saveAll();
            }
            return pass("a world without any account starts again");
        }));
        addTest("refused_start_writes_no_item_ids", () -> inScratchWorld(root -> {
            editItemIDs(root, tag -> tag.remove("formatVersion")); // an older file: it is saved again after the load
            Files.delete(data(root).resolve("Meta_data.nbt"));
            Files.write(data(root).resolve("Companies/companies/chunk_0.nbt"), garbage());
            return refusedUnchanged(root, "Companies");
        }));
        addTest("refused_start_keeps_removal_confirmation", () -> inScratchWorld(this::removalConfirmation));
    }

    /** Damages the file (or the first chunk of the folder) {@code target}; the start must be refused and no byte may change. */
    private TestResult damaged(String named, String target) {
        return inScratchWorld(root -> {
            Path file = data(root).resolve(target);
            if (Files.isDirectory(file)) {
                try (Stream<Path> chunks = Files.list(file)) {
                    file = chunks.filter(p -> p.toString().endsWith(".nbt")).sorted().findFirst().orElseThrow();
                }
            }
            Files.write(file, garbage());
            return refusedUnchanged(root, named);
        });
    }

    private TestResult refusedUnchanged(Path root, String named) throws Exception {
        Map<String, String> before = snapshot(root);

        String refusal = restart(root);
        // the saves that can still run in the stopping server: world save and stop (forced), timer, new item numbers
        BankSystemDataHandler handler = BankSystemModBackend.getInstances_forTesting().SERVER_DATA_HANDLER;
        handler.saveAll();
        handler.saveAll(false);
        handler.tickUpdate();
        handler.save_bank();
        handler.save_companies();
        handler.save_itemIDs();
        Map<String, String> after = snapshot(root);

        if (!before.equals(after)) {
            Map<String, String> gone = new TreeMap<>(before);
            gone.entrySet().removeAll(after.entrySet());
            Map<String, String> added = new TreeMap<>(after);
            added.entrySet().removeAll(before.entrySet());
            return fail("files changed (start " + (refusal == null ? "NOT refused" : "refused") + "): gone or changed "
                    + gone.keySet() + ", new or changed " + added.keySet());
        }
        if (refusal == null) return fail("the start was not refused");
        if (!refusal.contains(named) || !refusal.contains("backup"))
            return fail("the report does not name " + named + " and the backup: " + refusal);
        return pass("start refused, every file unchanged: " + named);
    }

    private TestResult expectLoaded(Path root) {
        String refusal = restart(root);
        if (refusal != null) return fail("start refused: " + refusal);
        TestResult r = checkData("after the restart");
        if (!r.passed()) return r;
        BankSystemModBackend.getInstances_forTesting().SERVER_DATA_HANDLER.saveAll();
        refusal = restart(root);
        if (refusal != null) return fail("second start refused: " + refusal);
        return checkData("after a save and a second restart");
    }

    private TestResult checkData(String when) {
        ServerBankManager manager = manager();
        ServerBankAccount account = (ServerBankAccount) manager.getPersonalBankAccount(PLAYER);
        if (account == null) return fail(when + ": the account is gone");
        ServerBank bank = account.getBank(MoneyItem.getItemID());
        if (bank == null || bank.getBalance() != BALANCE)
            return fail(when + ": balance " + (bank == null ? "gone" : bank.getBalance()) + " instead of " + BALANCE);
        if (CompanyManager.get().getByName("BS378 Company") == null) return fail(when + ": the company is gone");
        return pass(when + ": account, balance and company are there");
    }

    /** @param named "folder ..." as the refusal must name it */
    private TestResult damagedEntry(String named, String list, java.util.function.Consumer<CompoundTag> edit) {
        return inScratchWorld(root -> {
            editEntry(root, named.split(" ")[0], list, edit);
            return refusedUnchanged(root, named);
        });
    }

    /** Changes the first entry of a saved list; the file stays a valid save file. */
    private static void editEntry(Path root, String folder, String list, java.util.function.Consumer<CompoundTag> edit) throws java.io.IOException {
        Path file = data(root).resolve(folder).resolve(list).resolve("chunk_0.nbt");
        CompoundTag tag = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
        edit.accept(NbtCompat.getCompound(NbtCompat.getList(tag, "data", 10), 0));
        NbtIo.writeCompressed(tag, file);
    }

    private static CompoundTag firstBank(CompoundTag account) {
        return NbtCompat.getCompound(NbtCompat.getList(account, "banks", 10), 0);
    }

    private static void editItemIDs(Path root, java.util.function.Consumer<CompoundTag> edit) throws java.io.IOException {
        Path file = data(root).resolve("ItemIDs.nbt");
        CompoundTag tag = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
        edit.accept(tag);
        NbtIo.writeCompressed(tag, file);
    }

    /** The confirmed removal of a missing mod's items is used up by the start that succeeds, not by a refused one. */
    private TestResult removalConfirmation(Path root) throws Exception {
        var inst = BankSystemModBackend.getInstances_forTesting();
        var confirm = inst.SERVER_SETTINGS.BANK.CONFIRM_ITEMID_REMOVE_MISSING;
        boolean before = confirm.get();
        try {
            editItemIDs(root, tag -> {
                CompoundTag number = new CompoundTag(), stack = new CompoundTag(), entry = new CompoundTag();
                number.putShort("id", (short) 31000);
                stack.putString("id", "bs378missing:thing");
                stack.putInt("count", 1);
                entry.put("itemID", number);
                entry.put("itemStack", stack);
                NbtCompat.getList(tag, "itemIDs", 10).add(entry);
            });
            confirm.set(true);
            if (!inst.SERVER_DATA_HANDLER.save_globalSettings()) return fail("setup: settings not saved");
            Path chunk = data(root).resolve("Bank_data/bankAccounts/chunk_0.nbt");
            byte[] good = Files.readAllBytes(chunk);
            Files.write(chunk, garbage());
            Map<String, String> files = snapshot(root);
            String refusal = restart(root);
            if (refusal == null || !refusal.contains("Bank_data")) return fail("not refused for Bank_data: " + refusal);
            Map<String, String> after = snapshot(root); // the backup copy before the removal is allowed
            if (!after.entrySet().containsAll(files.entrySet())) return fail("the refused start changed files");
            Files.write(chunk, good);
            refusal = restart(root);
            if (refusal != null) return fail("start refused after the repair: " + refusal);
            TestResult r = assertEquals("items removed by the start that succeeds", 1, ItemIDManager.getLastRemovedMissing().size());
            if (!r.passed()) return r;
            refusal = restart(root);
            if (refusal != null) return fail("next start refused: " + refusal);
            return assertFalse("the confirmation is used up", confirm.get());
        } finally {
            confirm.set(before);
        }
    }

    /** What is created in the session that converts a 1.x world is saved. */
    private TestResult oldFormatFirstSession(Path root) throws Exception {
        delete(data(root));
        writeOldFormat(root);
        String refusal = restart(root);
        if (refusal != null) return fail("start refused: " + refusal);
        var handler = BankSystemModBackend.getInstances_forTesting().SERVER_DATA_HANDLER;
        CompanyManager.get().createCompany("BS386 Company", manager().getPersonalBankAccount(PLAYER).getAccountNumber(), PLAYER, 100L);
        TestResult r = assertTrue("save in the first session", handler.saveAll());
        if (!r.passed()) return r;
        r = assertTrue("account links are saved", handler.save_bankAccountBindings());
        if (!r.passed()) return r;
        refusal = restart(root);
        if (refusal != null) return fail("second start refused: " + refusal);
        return assertNotNull("the company after the restart", CompanyManager.get().getByName("BS386 Company"));
    }

    /** A 1.4 world: only Bank_data.dat, items by name. It is converted, not refused, and keeps its balances. */
    private TestResult oldFormat(Path root) throws Exception {
        delete(data(root));
        writeOldFormat(root);
        return convertedDiamonds(root);
    }

    private TestResult convertedDiamonds(Path root) throws Exception {
        for (String start : new String[]{"conversion", "restart after it"}) {
            String refusal = restart(root);
            if (refusal != null) return fail(start + ": start refused: " + refusal);
            ServerBankAccount account = (ServerBankAccount) manager().getPersonalBankAccount(PLAYER);
            ServerBank bank = account == null ? null : account.getBank(ItemID.of(Items.DIAMOND.getDefaultInstance()));
            if (bank == null || bank.getBalance() != 500 || bank.getLockedBalance() != 200)
                return fail(start + ": expected 5 + 2 locked diamonds, got " + (bank == null ? "no bank" : bank.getBalance() + " + " + bank.getLockedBalance()));
        }
        TestResult r = assertTrue("Bank_data is written in the new format", Files.isDirectory(data(root).resolve("Bank_data")));
        return r.passed() ? assertFalse("Bank_data.dat is converted and gone", Files.exists(data(root).resolve("Bank_data.dat"))) : r;
    }

    private static void writeOldFormat(Path root) throws java.io.IOException {
        Files.createDirectories(data(root));
        CompoundTag diamonds = new CompoundTag();
        diamonds.putString("itemID", "minecraft:diamond");
        diamonds.putLong("balance", 5);
        diamonds.putLong("lockedBalance", 2);
        ListTag banks = new ListTag();
        banks.add(diamonds);
        CompoundTag player = new CompoundTag();
        NbtCompat.putUUID(player, "userUUID", PLAYER);
        player.putString("userName", "BS378Player");
        player.put("bankMap", banks);
        ListTag users = new ListTag();
        users.add(player);
        CompoundTag banking = new CompoundTag();
        banking.put("users", users);
        CompoundTag tag = new CompoundTag();
        tag.put("banking", banking);
        NbtIo.writeCompressed(tag, data(root).resolve("Bank_data.dat"));
    }

    // ------------------------------------------------------------------ scratch world

    /** A new handler and new managers load the world below {@code root}, as at a server start. @return the refusal, null = started */
    private static @Nullable String restart(Path root) {
        BankSystemModBackend.Instances inst = BankSystemModBackend.getInstances_forTesting();
        if (inst.SERVER_BANK_MANAGER.getSync() instanceof ServerBankManager old && old != liveManager)
            old.shutdown();
        ItemIDManager.clear();
        CompanyManager.uninstall();
        inst.SERVER_BANK_MANAGER = BankManager.createMaster();
        inst.BANK_ACCOUNT_BINDINGS = new BankAccountBindings();
        inst.SERVER_DATA_HANDLER = new BankSystemDataHandler();
        MoneyItem.resetItemID();
        try {
            BankSystemModBackend.loadDataFromFiles(root);
        } catch (BankSystemStartupAbortException e) {
            return e.getMessage();
        }
        MoneyItem.resetItemID();
        return null;
    }

    private static ServerBankManager liveManager;

    private TestResult inScratchWorld(Body body) {
        BankSystemModBackend.Instances inst = BankSystemModBackend.getInstances_forTesting();
        if (inst == null || inst.isSlaveServer || inst.SERVER_DATA_HANDLER == null || inst.SERVER_BANK_MANAGER == null)
            return skip("needs a master server");
        if (getServer() == null || !getServer().isDedicatedServer())
            return skip("needs a dedicated server");

        var manager = inst.SERVER_BANK_MANAGER;
        var handler = inst.SERVER_DATA_HANDLER;
        var bindings = inst.BANK_ACCOUNT_BINDINGS;
        var events = inst.SERVER_EVENTS;
        var diagnostics = inst.DIAGNOSTICS_DB;
        CompanyManager companies = CompanyManager.get();
        boolean bankLoaded = BankSystemDataHandler.isBankDataLoaded(), settingsLoaded = BankSystemDataHandler.isGlobalSettingsLoaded();
        liveManager = (ServerBankManager) manager.getSync();
        LiveStateGuard guard = LiveStateGuard.capture(liveManager);
        Path root = null;
        try {
            root = Files.createTempDirectory("bs378_");
            inst.SERVER_EVENTS = new BankSystemEvents(); // other mods must not hear of the scratch world
            inst.DIAGNOSTICS_DB = null;
            String refusal = restart(root); // empty folder = new world
            if (refusal != null) return fail("a new world was refused: " + refusal);
            manager().onPlayerJoin(PLAYER, "BS378Player");
            ServerBankAccount account = (ServerBankAccount) manager().getPersonalBankAccount(PLAYER);
            if (account == null) return fail("setup: no personal account");
            TransactionLedger.withoutRawLog(() -> account.getOrCreateBank(MoneyItem.getItemID()).setBalance(BALANCE));
            CompanyManager.get().createCompany("BS378 Company", account.getAccountNumber(), PLAYER, 100L);
            if (!inst.SERVER_DATA_HANDLER.saveAll()) return fail("setup: the scratch world was not saved");
            return body.run(root);
        } catch (Exception e) {
            return fail("unexpected " + e);
        } finally {
            if (inst.SERVER_BANK_MANAGER.getSync() instanceof ServerBankManager scratch && scratch != liveManager)
                scratch.shutdown();
            inst.SERVER_BANK_MANAGER = manager;
            inst.SERVER_DATA_HANDLER = handler;
            inst.BANK_ACCOUNT_BINDINGS = bindings;
            inst.SERVER_EVENTS = events;
            inst.DIAGNOSTICS_DB = diagnostics;
            CompanyManager.restoreForTest(companies);
            setLoaded("bankDataLoaded", bankLoaded);
            setLoaded("globalSettingsLoaded", settingsLoaded);
            LiveStateGuard.restore(guard);
            ItemIDManager.markRegistryReady();
            MoneyItem.resetItemID();
            liveManager = null;
            if (root != null) delete(root);
        }
    }

    private static ServerBankManager manager() {
        return (ServerBankManager) BankSystemModBackend.getInstances_forTesting().SERVER_BANK_MANAGER.getSync();
    }

    /** The handler's constructor resets these static flags of the live session. */
    private static void setLoaded(String field, boolean value) {
        try {
            Field f = BankSystemDataHandler.class.getDeclaredField(field);
            f.setAccessible(true);
            f.setBoolean(null, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Path data(Path root) {
        return root.resolve(BankSystemDataHandler.BASE_PATH);
    }

    private static byte[] garbage() {
        return new byte[]{1, 2, 3, 4, 5, 6, 7, 8};
    }

    /** Path -> content of every file, and every folder. */
    private static Map<String, String> snapshot(Path root) throws java.io.IOException {
        Map<String, String> files = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : (Iterable<Path>) walk::iterator)
                files.put(root.relativize(p).toString(), Files.isDirectory(p) ? "" : Arrays.toString(Files.readAllBytes(p)));
        }
        return files;
    }

    private static void delete(Path root) {
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (java.io.IOException ignored) {
        }
    }
}
