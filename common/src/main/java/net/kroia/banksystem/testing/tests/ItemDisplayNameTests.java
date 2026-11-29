package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.banksystem.util.ItemDisplayName;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.EnchantedBookItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentInstance;
import net.minecraft.world.item.enchantment.Enchantments;

/** Item rows name an enchanted book by its enchantment and a potion by its effect. */
public class ItemDisplayNameTests extends TestSuite {

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.ITEM_ID;
    }

    @Override
    public void registerTests() {
        addTest("enchanted_book_and_potion_names", this::names);
    }

    private TestResult names() {
        RegistryAccess access = UtilitiesPlatform.getRegistryAccessServerSide();
        if (access == null) return fail("no registry access");
        Holder<Enchantment> sharpness = access.lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.SHARPNESS);
        ItemStack book = EnchantedBookItem.createForEnchantment(new EnchantmentInstance(sharpness, 5));
        TestResult r = assertEquals("book shows its enchantment",
                Enchantment.getFullname(sharpness, 5).getString(), ItemDisplayName.of(book));
        if (!r.passed()) return r;

        String strong = ItemDisplayName.of(PotionContents.createItemStack(Items.POTION, Potions.STRONG_SWIFTNESS));
        String normal = ItemDisplayName.of(PotionContents.createItemStack(Items.POTION, Potions.SWIFTNESS));
        String speed = MobEffects.MOVEMENT_SPEED.value().getDisplayName().getString();
        String level2 = Component.translatable("potion.potency.1").getString();
        r = assertTrue("potions show effect and level: '" + strong + "' / '" + normal + "'",
                strong.startsWith(speed + " " + level2) && normal.startsWith(speed) && !normal.equals(strong));
        if (!r.passed()) return r;
        return pass("book: " + ItemDisplayName.of(book) + ", potion: " + strong);
    }
}
