package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.integration.vinery.VineryWineStages;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.util.ContainerItemInsertion;
import net.kroia.banksystem.util.ItemDisplayName;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.banksystem.util.VolatileItemComponents;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * BS-358: wine of Let's Do Vinery is banked as one item per effect stage ({@link VineryWineStages}). Runs only with
 * Vinery installed (the queue's {@code --extra-mods}). Bottles are aged with Vinery's own methods and its config.
 */
public class VineryWineStageTests extends TestSuite {
    /** Vinery's default config: 24 days per year, 6 years per effect level, 5 levels. */
    private static final int STAGE_DAYS = 144;

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.BANK_MANAGER; // needs the master: registers ItemIDs
    }

    @Override
    public List<String> requiredMods() {
        return List.of("vinery");
    }

    @Override
    public void registerTests() {
        addTest("young_wine_is_the_plain_item", this::testYoungWine);
        addTest("one_item_per_stage", this::testOneItemPerStage);
        addTest("withdrawn_bottle_is_at_the_start_of_its_stage", this::testWithdrawal);
        addTest("bank_form_is_stable", this::testBankFormIsStable);
        addTest("wine_banked_per_day_before_is_kept", this::testOldTemplateKept);
    }

    private TestResult testYoungWine() {
        ItemID plain = ItemIDManager.registerItemStackServerSide_direct(wine());
        TestResult r = assertTrue("plain wine is registered", plain.isValid());
        if (!r.passed()) return r;
        for (int days : new int[]{0, 1, STAGE_DAYS - 1}) {
            r = assertEquals("wine aged " + days + " days is the plain item", plain, ItemIDManager.getItemID(aged(days)));
            if (!r.passed()) return r;
        }
        r = assertTrue("plain wine leaves the bank as it is", ItemStack.isSameItemSameComponents(wine(), plain.getWithdrawalStack()));
        if (!r.passed()) return r;
        return pass("stage 0 is the plain wine item");
    }

    private TestResult testOneItemPerStage() {
        ItemID previous = ItemIDManager.registerItemStackServerSide_direct(wine());
        for (int stage = 1; stage <= 5; stage++) {
            ItemID first = ItemIDManager.registerItemStackServerSide_direct(aged(stage * STAGE_DAYS));
            TestResult r = assertTrue("stage " + stage + " is registered", first.isValid());
            if (!r.passed()) return r;
            r = assertFalse("stage " + stage + " is its own item", first.equals(previous));
            if (!r.passed()) return r;
            r = assertEquals("last day of stage " + stage, first, ItemIDManager.getItemID(aged((stage + 1) * STAGE_DAYS - 1)));
            if (!r.passed()) return r;
            r = assertTrue("name shows stage " + stage + ": " + ItemDisplayName.of(first), !ItemDisplayName.of(first).equals(ItemDisplayName.of(wine())));
            if (!r.passed()) return r;
            previous = first;
        }
        TestResult r = assertEquals("older wine stays at the last stage", previous, ItemIDManager.getItemID(aged(40 * STAGE_DAYS)));
        if (!r.passed()) return r;
        return pass("six stages, one item each");
    }

    private TestResult testWithdrawal() {
        ItemID id = ItemIDManager.registerItemStackServerSide_direct(aged(2 * STAGE_DAYS + 50));
        SimpleContainer container = new SimpleContainer(3);
        TestResult r = assertEquals("one bottle handed out", 1L, ContainerItemInsertion.insertWithdrawnItems(container, id, 1));
        if (!r.passed()) return r;
        ItemStack bottle = container.getItem(0);
        r = assertEquals("age in days", 2 * STAGE_DAYS, vinery("getWineAgeDays", bottle));
        if (!r.passed()) return r;
        r = assertEquals("effect level", 2, vinery("getEffectLevel", bottle));
        if (!r.passed()) return r;
        r = assertEquals("a real bottle, not the bank form (that one would never age)", 0, VineryWineStages.stage(bottle));
        if (!r.passed()) return r;
        r = assertEquals("deposited again it is the same item", id, ItemIDManager.getItemID(bottle));
        if (!r.passed()) return r;
        return pass("withdrawn wine starts at its stage and keeps ageing");
    }

    private TestResult testBankFormIsStable() {
        ItemStack once = VolatileItemComponents.normalize(aged(3 * STAGE_DAYS + 7));
        TestResult r = assertEquals("stage of the bank form", 3, VineryWineStages.stage(once));
        if (!r.passed()) return r;
        r = assertEquals("Vinery shows the same level", 3, vinery("getEffectLevel", once));
        if (!r.passed()) return r;
        r = assertTrue("normalizing twice changes nothing", ItemStack.isSameItemSameComponents(once, VolatileItemComponents.normalize(once)));
        if (!r.passed()) return r;
        return pass("the bank form is a stable template");
    }

    private TestResult testOldTemplateKept() {
        ItemStack old = aged(3 * STAGE_DAYS + 7);
        TestResult r = assertTrue("a synced template keeps its brewing day",
                ItemStack.isSameItemSameComponents(old, VolatileItemComponents.normalizeTemplate(old)));
        if (!r.passed()) return r;
        return pass("wine banked per day before BS-358 is not merged");
    }

    private static ItemStack wine() {
        return BuiltInRegistries.ITEM.stream()
                .filter(item -> BuiltInRegistries.ITEM.getKey(item).toString().equals("vinery:red_wine"))
                .findFirst().orElseThrow().getDefaultInstance();
    }

    private ItemStack aged(int days) {
        ItemStack stack = wine();
        try {
            Class.forName("net.satisfy.vinery.core.wine.WineYears").getMethod("setWineAgeDays", ItemStack.class, Level.class, int.class)
                    .invoke(null, stack, getServer().overworld(), days);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return stack;
    }

    private int vinery(String method, ItemStack stack) {
        try {
            return (int) Class.forName("net.satisfy.vinery.core.wine.WineYears").getMethod(method, ItemStack.class, Level.class)
                    .invoke(null, stack, getServer().overworld());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
