package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.networking.general.SyncItemIDsPacket;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.banksystem.util.ItemStackNbt;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * BS-370: a client's request for an item number always ends. Sync packets are fed to the
 * singleplayer client path, which leaves the live registry alone; nothing is sent.
 */
public class ItemIDRequestTests extends TestSuite {

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.ITEM_ID;
    }

    @Override
    public void registerTests() {
        addTest("two_requests_for_one_item_both_complete", this::testTwoRequests);
        addTest("list_request_waits_for_its_own_items", this::testList);
        addTest("refused_item_is_answered", this::testRefused);
        addTest("unsendable_stack_completes_at_once", this::testUnsendable);
        addTest("leaving_the_world_ends_requests", this::testCancel);
    }

    private static ItemStack unknownPaper() {
        ItemStack stack = new ItemStack(Items.PAPER);
        CompoundTag nbt = new CompoundTag();
        nbt.putString("banksystem_request_test", UUID.randomUUID().toString());
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(nbt));
        return stack;
    }

    private static CompletableFuture<List<ItemID>> request(ItemStack... stacks) {
        return ItemIDManager.requestItemIDs(List.of(stacks), sent -> {});
    }

    private static void sync(int number, ItemStack stack) {
        ItemIDManager.receiveSyncPacket(new SyncItemIDsPacket(Map.of(new ItemID((short) number), stack), false), false);
    }

    /** The numbers of a finished request, or "waiting". */
    private static String numbers(CompletableFuture<List<ItemID>> future) {
        if (!future.isDone())
            return "waiting";
        return future.join().stream().map(id -> String.valueOf(id.getShort())).toList().toString();
    }

    private TestResult testTwoRequests() {
        ItemStack stack = unknownPaper();
        var first = request(stack);
        var second = request(stack);
        sync(31000, stack);
        TestResult r = assertEquals("first request", "[31000]", numbers(first));
        if (!r.passed()) return r;
        return assertEquals("second request", "[31000]", numbers(second));
    }

    private TestResult testList() {
        ItemStack a = unknownPaper();
        ItemStack b = unknownPaper();
        ItemStack known = new ItemStack(Items.STONE);
        int stone = ItemIDManager.getItemID(known).getShort();
        var list = request(a, known, b);
        sync(31001, unknownPaper());
        TestResult r = assertEquals("after a packet about another item", "waiting", numbers(list));
        if (!r.passed()) return r;
        sync(31002, b);
        sync(31003, a);
        return assertEquals("numbers in request order", "[31003, " + stone + ", 31002]", numbers(list));
    }

    private TestResult testRefused() {
        RegistryAccess access = UtilitiesPlatform.getRegistryAccessServerSide();
        ItemStack refused = unknownPaper();
        var waiting = request(refused);
        CompoundTag tag = (CompoundTag) ItemStackNbt.save(refused, access, new CompoundTag());
        ItemIDManager.registrationAnswers(List.of(tag), access)
                .forEach(answer -> ItemIDManager.receiveSyncPacket(answer, false));
        TestResult r = assertEquals("refused item", "[0]", numbers(waiting));
        if (!r.passed()) return r;

        CompoundTag stone = (CompoundTag) ItemStackNbt.save(new ItemStack(Items.STONE), access, new CompoundTag());
        CompoundTag missingMod = new CompoundTag();
        missingMod.putString("id", "banksystem:no_such_item");
        var answers = ItemIDManager.registrationAnswers(List.of(stone, missingMod), access);
        r = assertEquals("one answer per entry", 2, answers.size());
        if (!r.passed()) return r;
        r = assertTrue("a known item is answered with its number",
                answers.get(0).getItems().containsKey(ItemIDManager.getItemID(new ItemStack(Items.STONE))));
        if (!r.passed()) return r;
        r = assertTrue("an undecodable item is answered as refused",
                answers.get(1).getItems().containsKey(ItemID.INVALID_ID));
        if (!r.passed()) return r;
        int limit = ItemIDManager.PLAYER_REGISTRATION_BUDGET;
        return assertEquals("a huge request gets a limited number of answers", limit,
                ItemIDManager.registrationAnswers(java.util.Collections.nCopies(limit + 50, missingMod), access).size());
    }

    private TestResult testUnsendable() {
        RegistryAccess access = UtilitiesPlatform.getRegistryAccess();
        // an enchantment that is in no registry cannot be written, like one from another world
        var sharpness = access.lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.SHARPNESS).value();
        var stored = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
        stored.set(Holder.direct(sharpness), 1);
        ItemStack book = new ItemStack(Items.ENCHANTED_BOOK);
        book.set(DataComponents.STORED_ENCHANTMENTS, stored.toImmutable());

        boolean[] sent = {false};
        var future = ItemIDManager.requestItemIDs(List.of(book, ItemStack.EMPTY), stacks -> sent[0] = true);
        TestResult r = assertEquals("both refused at once", "[0, 0]", numbers(future));
        if (!r.passed()) return r;
        return assertFalse("nothing was sent", sent[0]);
    }

    private TestResult testCancel() {
        var future = request(unknownPaper());
        ItemIDManager.cancelPendingRequests();
        return assertTrue("the request ended without a result", future.isCompletedExceptionally());
    }
}
