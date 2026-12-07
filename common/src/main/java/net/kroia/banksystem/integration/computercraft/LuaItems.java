package net.kroia.banksystem.integration.computercraft;

import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.util.ItemID;
import net.minecraft.core.registries.BuiltInRegistries;
//import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;

/** Item names in Lua: the registry name ("minecraft:diamond"), or "money" for the currency. */
public final class LuaItems {

    public static final String MONEY = "money";

    private LuaItems() {}

    /** @return the bank ItemID for a Lua item name, or null if the name is not an item the bank knows */
    public static @Nullable ItemID parse(@Nullable String name) {
        if (name == null || name.isBlank())
            return null;
        if (MONEY.equals(name))
            return validOrNull(MoneyItem.getItemID());
        //ResourceLocation id = ResourceLocation.tryParse(name); // mc<=1.21.10
        Identifier id = Identifier.tryParse(name); // mc>=1.21.11
        if (id == null)
            return null;
        Optional<Item> item = BuiltInRegistries.ITEM.getOptional(id);
        return item.isEmpty() ? null : validOrNull(ItemID.of(new ItemStack(item.get())));
    }

    /** The Lua name of a bank ItemID. */
    public static String name(ItemID itemID) {
        return MoneyItem.isMoney(itemID) ? MONEY : itemID.getName();
    }

    /** Network-style classification: the short value against INVALID_ID, not isValid(). */
    private static @Nullable ItemID validOrNull(@Nullable ItemID id) {
        return id == null || id.getShort() == ItemID.INVALID_ID.getShort() ? null : id;
    }
}
