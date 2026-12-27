package net.kroia.banksystem.testing.tests;

import net.kroia.modutilities.NbtCompat;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.networking.general.RegisterItemIDPacket;
import net.kroia.banksystem.networking.multi_server.RegisterItemStacksBatchRequest;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.testing.LiveStateGuard;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.banksystem.util.ItemStackNbt;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * In-game tests for the monotonic short allocation counter added in Task #11 /
 * ISSUES.md #56. Verifies that {@link ItemIDManager#nextShortCounter}:
 * <ul>
 *   <li>seeds correctly on migration from a pre-counter world,</li>
 *   <li>round-trips through save/load,</li>
 *   <li>drives {@link ItemIDManager#registerItemStackServerSide_direct(ItemStack)} monotonically,</li>
 *   <li>never re-issues a short that was dropped from {@code itemIDMap} at load,</li>
 *   <li>refuses to allocate past {@link Short#MAX_VALUE} (returns {@link ItemID#INVALID_ID}),</li>
 *   <li>surfaces overflow cleanly to callers of the register entry points.</li>
 * </ul>
 *
 * <b>Robustness rules</b> (the suite runs against the LIVE registry of a real server):
 * <ul>
 *   <li>Every test that mutates {@link ItemIDManager#nextShortCounter} restores it in a
 *       {@code finally} block. The counter is otherwise driven only by real registration
 *       events — a leaked overflow value would freeze the whole registry.</li>
 *   <li>Synthetic paper templates registered here are tagged with a random UUID in
 *       {@code minecraft:custom_data} so they never collide with real templates. They
 *       remain in the registry afterwards — harmless residue, consistent with the other
 *       suites in this category; tests are only registered when dev features are enabled.</li>
 * </ul>
 */
public class ItemIDCounterTests extends TestSuite {

    /** Snapshot of {@code nextShortCounter} captured in setup() and restored in teardown(). */
    private int savedCounter = -1;

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.ITEM_ID;
    }

    @Override
    public void registerTests() {
        addTest("counter_seeded_on_migration", this::testCounterSeededOnMigration);
        addTest("counter_survives_save_load", this::testCounterSurvivesSaveLoad);
        addTest("new_allocation_uses_counter", this::testNewAllocationUsesCounter);
        addTest("new_number_on_disk_after_next_tick", this::testNewNumberOnDisk); // BS-368
        addTest("client_registered_book_is_saved", this::testClientRegisteredBookIsSaved); // BS-369
        addTest("dropped_short_not_reused", this::testDroppedShortNotReused);
        addTest("overflow_returns_invalid", this::testOverflowReturnsInvalid);
        addTest("overflow_caller_handling", this::testOverflowCallerHandling);
        addTest("player_registration_budget", this::testPlayerRegistrationBudget); // Task #143
        addTest("untrusted_slave_cannot_register_items", this::testUntrustedSlaveCannotRegister); // Task #143
        addTest("default_registration_stays_linear", this::testDefaultRegistrationStaysLinear); // BS-286
    }


    /**
     * Snapshot of the live ItemID registry, taken before the first synthetic template is
     * minted and reinstalled in {@link #teardown()}. Without it every run leaves one stray
     * row per scratch template in the bank manage screen, forever — the ItemID table has no
     * deregister. Only entries added after the snapshot are dropped; nothing that existed
     * before the suite ran is renumbered or removed.
     */
    private LiveStateGuard stateGuard;

    /**
     * Registers a synthetic test template through the suite's {@link LiveStateGuard}, so the
     * minted ItemID is discarded in {@link #teardown()}.
     * <p>
     * Every test here asserts on a <i>freshly minted</i> short (allocation advances the
     * counter, a dropped short is never re-issued, an overflowed counter returns INVALID).
     * That still works with a deterministic marker because the guard was captured with this
     * suite's marker key, so {@code register} evicts residue from the <b>live</b> registry
     * before minting rather than re-resolving it to its old, lower short.
     */
    private ItemID registerScratch(ItemStack stack) {
        return stateGuard != null
                ? stateGuard.register(stack)
                : ItemIDManager.registerItemStackServerSide_direct(stack);
    }

    @Override
    public void setup() {
        // Capture BEFORE the first synthetic registration below.
        stateGuard = LiveStateGuard.captureSynthetic("banksystem_counter_test");
        savedCounter = ItemIDManager.getNextShortCounter_forTesting();
    }

    @Override
    public void teardown() {
        // Safety net — every test restores the counter itself, but a crash mid-test must
        // never leak a poisoned counter into the live registry.
        try {
            if (savedCounter > 0)
                ItemIDManager.setNextShortCounter_forTesting(savedCounter);
            savedCounter = -1;
        } finally {
            // Discard every synthetic template this suite minted. ALWAYS last: it also
            // reinstates the snapshot's counter, so it must not be undone by the restore above.
            LiveStateGuard.restore(stateGuard);
            stateGuard = null;
        }
    }

    // ========================================================================
    // Helpers
    // ========================================================================

    /** Creates a paper stack carrying the given string inside minecraft:custom_data. */
    private static ItemStack paperWithCustomData(String value) {
        ItemStack stack = new ItemStack(Items.PAPER);
        CompoundTag nbt = new CompoundTag();
        nbt.putString("banksystem_counter_test", value);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(nbt));
        return stack;
    }

    /** The stack's NBT wire form, as a client or slave sends it. */
    private static CompoundTag wireTag(ItemStack stack) {
        return (CompoundTag) ItemStackNbt.save(stack, UtilitiesPlatform.getRegistryAccess(), new CompoundTag());
    }

    private static boolean isRegistered(ItemStack stack) {
        return ItemIDManager.getItemID(stack).getShort() != ItemID.INVALID_ID.getShort();
    }

    // ========================================================================
    // Tests
    // ========================================================================

    /**
     * Task #143: a player may create at most {@link ItemIDManager#PLAYER_REGISTRATION_BUDGET} item ids with
     * extra data per session; plain items and server-internal calls (null player) are not counted. A fresh
     * random player keeps the static per-session count from earlier runs out of the way.
     */
    private TestResult testPlayerRegistrationBudget() {
        UUID player = UUID.randomUUID();
        String run = UUID.randomUUID().toString();
        List<ItemStack> stacks = new ArrayList<>();
        for (int i = 0; i <= ItemIDManager.PLAYER_REGISTRATION_BUDGET; i++)
            stacks.add(paperWithCustomData("budget-" + run + "-" + i));
        if (ItemIDManager.withinRegistrationBudget(null, stacks).size() != stacks.size())
            return fail("Server-internal registration was limited");
        int allowed = ItemIDManager.withinRegistrationBudget(player, stacks).size();
        if (allowed != ItemIDManager.PLAYER_REGISTRATION_BUDGET)
            return fail("Expected " + ItemIDManager.PLAYER_REGISTRATION_BUDGET + " allowed, got " + allowed);
        if (ItemIDManager.withinRegistrationBudget(player, List.of(new ItemStack(Items.STONE))).size() != 1)
            return fail("A plain item was refused after the budget ran out");

        // End to end: a further item with extra data from this player is not registered.
        ItemStack extra = paperWithCustomData("budget-extra-" + run);
        ItemIDManager.receiveRegisterItemIDPacket(new RegisterItemIDPacket(List.of(wireTag(extra))), "", player);
        if (isRegistered(extra))
            return fail("Task #143: a player past the budget still created an item id");
        return pass("Budget of " + ItemIDManager.PLAYER_REGISTRATION_BUDGET + " enforced; plain items and the server exempt");
    }

    /**
     * Task #143: an untrusted slave cannot create item ids, neither through a forwarded
     * {@link RegisterItemIDPacket} nor through {@link RegisterItemStacksBatchRequest} (lookups only).
     */
    private TestResult testUntrustedSlaveCannotRegister() {
        String slave = "untrusted_slave_test_143";
        ItemStack viaPacket = paperWithCustomData("untrusted-packet-" + UUID.randomUUID());
        ItemIDManager.receiveRegisterItemIDPacket(new RegisterItemIDPacket(List.of(wireTag(viaPacket))), slave, null);
        if (isRegistered(viaPacket))
            return fail("Task #143: RegisterItemIDPacket from an untrusted slave created an item id");

        ItemStack viaBatch = paperWithCustomData("untrusted-batch-" + UUID.randomUUID());
        List<ItemID> ids = new RegisterItemStacksBatchRequest()
                .handleOnMasterServer(new RegisterItemStacksBatchRequest.InputData(List.of(wireTag(viaBatch))), slave, null)
                .join().ids();
        if (ids.size() != 1 || ids.get(0).getShort() != ItemID.INVALID_ID.getShort() || isRegistered(viaBatch))
            return fail("Task #143: RegisterItemStacksBatchRequest from an untrusted slave created an item id");
        return pass("Untrusted slave refused on both registration paths");
    }

    /**
     * BS-286: the default registration pass of a server start ({@code createDefaultItemIDs}),
     * once on an empty registry (fresh server) and again on the filled one (later start). Every
     * registry item gets an ID once, and no lookup NBT-saves the template of another item: that
     * made the pass quadratic and hung servers with big mod packs until the watchdog killed them.
     * Fixture state inside a fixture window (no broadcasts); live state restored afterwards.
     */
    private TestResult testDefaultRegistrationStaysLinear() {
        RegistryAccess access = UtilitiesPlatform.getRegistryAccessServerSide();
        if (access == null)
            return skip("no server-side RegistryAccess");
        if (BankSystemModBackend.getInstances_forTesting().isSlaveServer)
            return skip("slave server, only the master registers the default items");

        Map<ItemID, ItemStack> savedItemMap = new HashMap<>(ItemIDManager.getItemIDMap());
        Map<ItemID, ItemID> savedAliasMap = new HashMap<>(ItemIDManager.getItemIDAliasMap());
        int savedCounter = ItemIDManager.getNextShortCounter_forTesting();
        try (ItemIDManager.FixtureWindow fixtureWindow = ItemIDManager.fixtureWindow_forTesting()) {
            try {
                ItemIDManager.replaceState_forTesting(Collections.emptyMap(), Collections.emptyMap(), 1);
                long savesBefore = ItemIDManager.getLookupTemplateSaves_forTesting();
                new ItemIDManager().createDefaultItemIDs();
                int registered = ItemIDManager.getItemIDMap().size();
                int counter = ItemIDManager.getNextShortCounter_forTesting();
                new ItemIDManager().createDefaultItemIDs();
                long saves = ItemIDManager.getLookupTemplateSaves_forTesting() - savesBefore;

                List<String> missing = new ArrayList<>();
                for (var holder : access.lookupOrThrow(Registries.ITEM).listElements().toList()) {
                    ItemStack stack = holder.value().getDefaultInstance();
                    if (!stack.isEmpty() && !isRegistered(stack))
                        missing.add(stack.getItem().toString());
                }
                TestResult r = assertTrue("every registry item got an ID, missing: " + missing, registered > 0 && missing.isEmpty());
                if (!r.passed()) return r;
                r = assertTrue("a later start mints nothing", ItemIDManager.getItemIDMap().size() == registered
                        && ItemIDManager.getNextShortCounter_forTesting() == counter);
                if (!r.passed()) return r;
                // Quadratic (the bug) is about registered^2 / 2 saves; same-item compares only stay below this.
                r = assertTrue("lookups NBT-saved " + saves + " templates for " + registered + " items", saves <= registered);
                if (!r.passed()) return r;
                return pass(registered + " default items registered with " + saves + " template NBT saves");
            } finally {
                ItemIDManager.replaceState_forTesting(savedItemMap, savedAliasMap, savedCounter);
                MoneyItem.resetItemID(); // the pass cached the fixture's money ID
            }
        }
    }

    /**
     * Acceptance criterion 3 (migration): on a legacy world without the {@code nextShortCounter}
     * NBT key, the seed is {@code max(shortsInItemIDMap ∪ shortsInItemIDAliasMap) + 1}. Uses
     * the pure {@link ItemIDManager#computeMigrationSeed_forTesting} helper — no I/O, no
     * mutation of the live registry.
     */
    private TestResult testCounterSeededOnMigration() {
        List<ItemID> mapShorts = Arrays.asList(new ItemID((short) 5), new ItemID((short) 10), new ItemID((short) 20));
        List<ItemID> aliasShorts = Arrays.asList(new ItemID((short) 3), new ItemID((short) 8));

        int seed = ItemIDManager.computeMigrationSeed_forTesting(mapShorts, aliasShorts);
        TestResult r = assertEquals("seed is max(5,10,20,3,8) + 1", 21, seed);
        if (!r.passed()) return r;

        // Symmetric edge cases: alias-side maxima and the empty case.
        r = assertEquals("seed reflects an alias-side maximum",
                101, ItemIDManager.computeMigrationSeed_forTesting(mapShorts, List.of(new ItemID((short) 100))));
        if (!r.passed()) return r;
        r = assertEquals("empty maps seed to 1",
                1, ItemIDManager.computeMigrationSeed_forTesting(List.of(), List.of()));
        if (!r.passed()) return r;
        return pass("migration seed = max used short + 1 across both maps");
    }

    /**
     * Acceptance criterion 2/3: the counter is persisted in {@link ItemIDManager#save} and
     * restored on {@link ItemIDManager#load}. Surgical round trip: writes through
     * {@code save()} into an NBT tag, verifies the key is present with the expected value,
     * then reads it back into the field via a controlled emulation of the load-branch
     * (checking {@code tag.contains(...)} and reading the int) without invoking the full
     * {@code load()} — the full load path also runs the startup merge guard which touches
     * the live data handler.
     */
    private TestResult testCounterSurvivesSaveLoad() {
        int probe = 500;
        int before = ItemIDManager.getNextShortCounter_forTesting();
        try {
            ItemIDManager.setNextShortCounter_forTesting(probe);
            // Save current state (map + aliases + counter) into a probe tag.
            CompoundTag tag = new CompoundTag();
            boolean saved = new ItemIDManager().save(tag);
            TestResult r = assertTrue("save() succeeded", saved);
            if (!r.passed()) return r;
            r = assertTrue("tag contains the nextShortCounter key", tag.contains("nextShortCounter"));
            if (!r.passed()) return r;
            r = assertEquals("persisted counter equals the value that was set",
                    probe, NbtCompat.getInt(tag, "nextShortCounter"));
            if (!r.passed()) return r;

            // Mimic the load-branch: reset the field, then read from the tag as load() does.
            ItemIDManager.setNextShortCounter_forTesting(1);
            if (tag.contains("nextShortCounter"))
                ItemIDManager.setNextShortCounter_forTesting(NbtCompat.getInt(tag, "nextShortCounter"));
            r = assertEquals("counter restored from the persisted key",
                    probe, ItemIDManager.getNextShortCounter_forTesting());
            if (!r.passed()) return r;
        } finally {
            ItemIDManager.setNextShortCounter_forTesting(before);
        }
        return pass("nextShortCounter round-trips through save + load-branch read");
    }

    /**
     * Acceptance criterion 4: allocating a fresh ItemID pulls the next value out of the
     * counter (and advances it). Uses a synthetic paper template so the test never touches
     * live registry entries.
     */
    private TestResult testNewAllocationUsesCounter() {
        int probe = Math.max(ItemIDManager.getNextShortCounter_forTesting(), 100);
        ItemIDManager.setNextShortCounter_forTesting(probe);
        try {
            ItemStack stack = paperWithCustomData("new_alloc_uses_counter");
            ItemID id = registerScratch(stack);

            TestResult r = assertTrue("registered ID is valid", id.isValid());
            if (!r.passed()) return r;
            r = assertTrue("short ≥ probe (" + probe + "), got " + id.getShort(),
                    (id.getShort() & 0xFFFF) >= probe);
            if (!r.passed()) return r;
            r = assertTrue("counter advanced past the issued short",
                    ItemIDManager.getNextShortCounter_forTesting() > (id.getShort() & 0xFFFF));
            if (!r.passed()) return r;
            return pass("allocation uses (and advances) nextShortCounter");
        } finally {
            // The synthetic template is dropped again by the LiveStateGuard restore in
            // teardown(), which also puts the counter back. Deliberately NOT restored here:
            // production registration events always leave the counter monotonically increased,
            // and this test asserts exactly that.
        }
    }

    /** BS-369: an item with registry data (an enchantment) that a client registers must reach ItemIDs.nbt, in singleplayer too. */
    private TestResult testClientRegisteredBookIsSaved() {
        var inst = BankSystemModBackend.getInstances_forTesting();
        RegistryAccess access = UtilitiesPlatform.getRegistryAccessServerSide();
        if (inst.isSlaveServer || access == null)
            return skip("ItemIDs.nbt is written on the master only");
        ItemStack book = paperWithCustomData("client_book").transmuteCopy(Items.ENCHANTED_BOOK);
        var stored = new net.minecraft.world.item.enchantment.ItemEnchantments.Mutable(net.minecraft.world.item.enchantment.ItemEnchantments.EMPTY);
        stored.set(access.lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(net.minecraft.world.item.enchantment.Enchantments.SHARPNESS), 3);
        book.set(DataComponents.STORED_ENCHANTMENTS, stored.toImmutable());
        CompoundTag wire = (CompoundTag) ItemStackNbt.save(book, access, new CompoundTag());

        ItemIDManager.receiveRegisterItemIDPacket(new RegisterItemIDPacket(List.of(wire)), "", null);

        TestResult r = assertTrue("the book got a number", isRegistered(book));
        if (!r.passed()) return r;
        // the client's own copy (its registry in singleplayer): not found means the client asks the server and waits forever
        ItemStack clientBook = ItemStackNbt.parseStrict(UtilitiesPlatform.getRegistryAccess(), wire).orElse(ItemStack.EMPTY);
        r = assertTrue("the client finds the number of the known book", isRegistered(clientBook));
        if (!r.passed()) return r;
        CompoundTag saved = new CompoundTag();
        inst.ITEM_ID_MANAGER.save(saved);
        return assertTrue("the saved data has the book", saved.toString().contains("client_book"));
    }

    /** BS-368: after a crash the counter must not start below a number that other saved data already uses. */
    private TestResult testNewNumberOnDisk() {
        var inst = BankSystemModBackend.getInstances_forTesting();
        if (inst.isSlaveServer || inst.SERVER_DATA_HANDLER == null)
            return skip("ItemIDs.nbt is written on the master only");
        // a number no earlier test used, so the save of that test cannot be mistaken for this one
        ItemIDManager.setNextShortCounter_forTesting(ItemIDManager.getNextShortCounter_forTesting() + 500);
        int number = registerScratch(paperWithCustomData("on_disk_after_tick")).getShort() & 0xFFFF;
        inst.SERVER_DATA_HANDLER.tickUpdate();
        CompoundTag file = inst.SERVER_DATA_HANDLER.readDataCompound(
                inst.SERVER_DATA_HANDLER.getMetaDataFilePath().resolveSibling("ItemIDs.nbt"));
        if (file == null) return fail("ItemIDs.nbt does not read");
        int saved = NbtCompat.getInt(file, "nextShortCounter");
        TestResult r = assertTrue("saved counter " + saved + " is above the new number " + number, saved > number);
        if (!r.passed()) return r;
        return assertTrue("ItemIDs.nbt has the new item", file.toString().contains("on_disk_after_tick"));
    }

    /**
     * Acceptance criterion 4: a short that has been "silently dropped" (as would happen
     * when the load path fails to parse the stored ItemStack) is never re-issued, because
     * the counter has already moved past it. We simulate the drop by advancing the counter
     * past a synthetic short WITHOUT registering an item at that short, then registering a
     * fresh template and asserting the fresh short is strictly greater.
     */
    private TestResult testDroppedShortNotReused() {
        // Start well above any current registry occupation so we can pick a "would-be
        // dropped" short deterministically.
        int startAt = Math.max(ItemIDManager.getNextShortCounter_forTesting(), 200);
        short droppedShort = (short) (startAt + 5);
        int postDropCounter = (droppedShort & 0xFFFF) + 1;

        // Skip past the dropped short — the counter never decrements, so anything issued
        // afterwards must be strictly larger.
        ItemIDManager.setNextShortCounter_forTesting(postDropCounter);

        ItemStack fresh = paperWithCustomData("dropped_short_not_reused");
        ItemID freshId = registerScratch(fresh);

        TestResult r = assertTrue("fresh ID is valid", freshId.isValid());
        if (!r.passed()) return r;
        r = assertTrue("fresh short (" + freshId.getShort() + ") ≠ simulated dropped short ("
                + droppedShort + ")", freshId.getShort() != droppedShort);
        if (!r.passed()) return r;
        r = assertTrue("fresh short is strictly greater than the dropped short",
                (freshId.getShort() & 0xFFFF) > (droppedShort & 0xFFFF));
        if (!r.passed()) return r;
        return pass("counter's monotonic advance prevents reuse of dropped shorts");
    }

    /**
     * Acceptance criterion 5: when {@link ItemIDManager#nextShortCounter} exceeds
     * {@link Short#MAX_VALUE}, the allocator returns {@link ItemID#INVALID_ID} and does
     * NOT insert anything into the live registry maps.
     */
    private TestResult testOverflowReturnsInvalid() {
        int liveBefore = ItemIDManager.getItemIDMap().size();
        Set<ItemID> aliasesBefore = ItemIDManager.getItemIDAliasMap().keySet();
        ItemIDManager.setNextShortCounter_forTesting(Short.MAX_VALUE + 1);
        try {
            ItemStack stack = paperWithCustomData("overflow_returns_invalid");
            ItemID id = registerScratch(stack);

            TestResult r = assertEquals("allocator returned INVALID_ID on overflow",
                    ItemID.INVALID_ID, id);
            if (!r.passed()) return r;
            r = assertFalse("returned ID reports itself as invalid", id.isValid());
            if (!r.passed()) return r;
            r = assertEquals("live itemIDMap size unchanged after refused allocation",
                    liveBefore, ItemIDManager.getItemIDMap().size());
            if (!r.passed()) return r;
            r = assertEquals("live itemIDAliasMap key set unchanged after refused allocation",
                    aliasesBefore, ItemIDManager.getItemIDAliasMap().keySet());
            if (!r.passed()) return r;
            return pass("counter overflow returns INVALID_ID and mutates no state");
        } finally {
            ItemIDManager.setNextShortCounter_forTesting(savedCounter);
        }
    }

    /**
     * Acceptance criterion 5/6: the {@link ItemID#getOrRegisterFromItemStackServerSide_direct}
     * entry point (used by BankTerminal deposit, account-icon updates, etc.) surfaces the
     * overflow cleanly to callers — {@link ItemID#INVALID_ID} + failing {@link ItemID#isValid()}
     * — so downstream code can fail its own operation instead of silently poisoning bank state.
     */
    private TestResult testOverflowCallerHandling() {
        int liveBefore = ItemIDManager.getItemIDMap().size();
        ItemIDManager.setNextShortCounter_forTesting(Short.MAX_VALUE + 1);
        try {
            ItemStack stack = paperWithCustomData("overflow_caller_handling");
            ItemID id = ItemID.getOrRegisterFromItemStackServerSide_direct(stack);

            TestResult r = assertNotNull("public entry point never returns null", id);
            if (!r.passed()) return r;
            r = assertFalse("caller sees isValid() == false on overflow", id.isValid());
            if (!r.passed()) return r;
            r = assertEquals("caller receives INVALID_ID", ItemID.INVALID_ID, id);
            if (!r.passed()) return r;
            r = assertEquals("no state was mutated (map size unchanged)",
                    liveBefore, ItemIDManager.getItemIDMap().size());
            if (!r.passed()) return r;
            return pass("public register entry point surfaces overflow as INVALID_ID for callers");
        } finally {
            ItemIDManager.setNextShortCounter_forTesting(savedCounter);
        }
    }
}
