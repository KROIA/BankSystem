package net.kroia.banksystem.util;

import net.kroia.banksystem.integration.vinery.VineryWineStages;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffectUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import org.jetbrains.annotations.Nullable;

/**
 * Item names for item rows (balance history, displays, pickers): an enchanted book shows its
 * enchantments ("Sharpness V") and a potion its effects ("Speed II (8:00)") instead of the
 * generic "Enchanted Book" / "Potion of Swiftness"; enchanted gear gets its enchantments appended.
 */
public final class ItemDisplayName {
    private ItemDisplayName() {}

    /** Display name of a bank item; the raw id string only when the item is unknown here. */
    public static String of(@Nullable ItemID id) {
        if (id == null) return "";
        String name = of(ItemIDManager.getItemStackTemplate(id));
        return name.isEmpty() ? id.getName() : name;
    }

    public static String of(ItemStack stack) {
        if (stack == null || stack.isEmpty())
            return "";
        ItemEnchantments stored = stack.get(DataComponents.STORED_ENCHANTMENTS);
        if (stored != null && !stored.isEmpty())
            return formatEnchantments(stored);
        String effects = potionEffects(stack);
        if (effects != null)
            return effects;
        String name = stack.getHoverName().getString();
        String wineStage = wineStage(stack);
        if (wineStage != null)
            return name + " (" + wineStage + ")";
        ItemEnchantments enchants = stack.get(DataComponents.ENCHANTMENTS);
        return enchants != null && !enchants.isEmpty() ? name + " (" + formatEnchantments(enchants) + ")" : name;
    }

    /** Enchantments, potion effects or the wine stage only, or {@code null} when the item has none. */
    public static @Nullable String details(ItemStack stack) {
        if (stack == null || stack.isEmpty())
            return null;
        ItemEnchantments stored = stack.get(DataComponents.STORED_ENCHANTMENTS);
        if (stored != null && !stored.isEmpty())
            return formatEnchantments(stored);
        ItemEnchantments enchants = stack.get(DataComponents.ENCHANTMENTS);
        if (enchants != null && !enchants.isEmpty())
            return formatEnchantments(enchants);
        String effects = potionEffects(stack);
        return effects != null ? effects : wineStage(stack);
    }

    /** BS-358: the stage of banked Vinery wine, {@code null} for anything else. */
    private static @Nullable String wineStage(ItemStack stack) {
        int stage = VineryWineStages.stage(stack);
        return stage == 0 ? null : Component.translatable("item_name.banksystem.wine_stage", stage).getString();
    }

    private static @Nullable String potionEffects(ItemStack stack) {
        PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
        if (contents == null)
            return null;
        // Same duration factors as the vanilla tooltips.
        float factor = stack.is(Items.TIPPED_ARROW) ? 0.125f : stack.is(Items.LINGERING_POTION) ? 0.25f : 1.0f;
        StringBuilder sb = new StringBuilder();
        for (MobEffectInstance effect : contents.getAllEffects()) {
            if (!sb.isEmpty()) sb.append(", ");
            sb.append(effect.getEffect().value().getDisplayName().getString());
            if (effect.getAmplifier() > 0)
                sb.append(' ').append(Component.translatable("potion.potency." + effect.getAmplifier()).getString());
            if (!effect.getEffect().value().isInstantenous()) // mc<=26.1
            //if (!effect.getEffect().value().isInstantaneous()) // mc>=26.2
                sb.append(" (").append(MobEffectUtil.formatDuration(effect, factor, 20.0f).getString()).append(')');
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    private static String formatEnchantments(ItemEnchantments enchantments) {
        StringBuilder sb = new StringBuilder();
        for (var entry : enchantments.entrySet()) {
            if (!sb.isEmpty()) sb.append(", ");
            sb.append(Enchantment.getFullname(entry.getKey(), entry.getIntValue()).getString());
        }
        return sb.toString();
    }
}
