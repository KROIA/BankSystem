package net.kroia.banksystem.integration.computercraft;

import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
//import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Items in Lua. An item is named by its bank ItemID number (exact: one item with its components, e.g. one kind of
 * enchanted book), by its registry name ("minecraft:diamond": the item without components), or "money" for the currency.
 * {@code items(search)} lists the numbers with the tooltip text, so players can tell variants apart.
 */
public final class LuaItems {

    public static final String MONEY = "money";

    private LuaItems() {}

    /**
     * One exact bank item. A number is an ItemID; a name is the item without components, which fails with a hint to the
     * numbers when the bank only knows variants with components.
     */
    public static ItemID exact(Object key) {
        if (key instanceof Number n) {
            ItemID id = byNumber(n);
            if (id == null)
                throw new LuaFailure("unknown item " + n.intValue());
            return id;
        }
        String name = String.valueOf(key);
        if (MONEY.equals(name)) {
            ItemID money = validOrNull(MoneyItem.getItemID());
            if (money == null)
                throw new LuaFailure("unknown item " + name);
            return money;
        }
        Item item = item(name);
        ItemID plain = validOrNull(ItemID.of(new ItemStack(item)));
        if (plain != null)
            return plain;
        if (!variants(item).isEmpty())
            throw new LuaFailure("several items are named " + name + ", use a number from items(\"" + name + "\")");
        throw new LuaFailure("unknown item " + name);
    }

    /** A deposit filter: a number or "money" matches exactly; a registry name matches the item with any components. */
    public static Predicate<ItemStack> filter(Object key) {
        if (key instanceof String name && !MONEY.equals(name)) {
            Item item = item(name);
            return stack -> stack.is(item);
        }
        ItemID id = exact(key);
        return MoneyItem.isMoney(id) ? stack -> MoneyItem.isMoney(ItemID.of(stack)) : stack -> id.equals(ItemID.of(stack));
    }

    /** items(search): every bank item whose registry name or display name contains {@code search} (case ignored). */
    public static Map<Integer, Object> search(String search, @Nullable Level level) {
        String needle = search.toLowerCase(Locale.ROOT);
        Item.TooltipContext context = level == null ? Item.TooltipContext.EMPTY : Item.TooltipContext.of(level);
        List<Map<String, Object>> rows = new ArrayList<>();
        ItemIDManager.getItemIDMap().forEach((id, template) -> {
            if (template.isEmpty() || validOrNull(id) == null || !ItemIDManager.isResolvableOnThisServer(id))
                return;
            String label = template.getHoverName().getString();
            if (!name(id).toLowerCase(Locale.ROOT).contains(needle) && !label.toLowerCase(Locale.ROOT).contains(needle))
                return;
            Map<String, Object> row = row(id);
            List<String> lines = new ArrayList<>();
            for (Component line : template.getTooltipLines(context, null, TooltipFlag.Default.NORMAL))
                lines.add(line.getString());
            row.put("tooltip", LuaResult.array(lines));
            rows.add(row);
        });
        rows.sort((a, b) -> Integer.compare((int) a.get("id"), (int) b.get("id")));
        return LuaResult.array(rows);
    }

    /** Old lookup for a name or number: the exact ItemID, or null when unknown or ambiguous. Prefer {@link #exact}. */
    public static @Nullable ItemID parse(@Nullable Object key) {
        if (key == null || (key instanceof String s && s.isBlank()))
            return null;
        try {
            return exact(key);
        } catch (LuaFailure e) {
            return null;
        }
    }

    /** {id, item, label}: the ItemID number, the registry name ("money" for the currency) and the display name. */
    public static Map<String, Object> row(ItemID id) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", (int) id.getShort());
        row.put("item", name(id));
        ItemStack stack = ItemIDManager.getItemStackTemplate(id);
        row.put("label", stack.isEmpty() ? name(id) : stack.getHoverName().getString());
        return row;
    }

    /** The Lua name of a bank ItemID. */
    public static String name(ItemID itemID) {
        return MoneyItem.isMoney(itemID) ? MONEY : itemID.getName();
    }

    private static @Nullable ItemID byNumber(Number n) {
        double d = n.doubleValue();
        if (d != Math.floor(d) || d < 1 || d > Short.MAX_VALUE)
            return null;
        ItemID id = ItemIDManager.resolveAlias(new ItemID((short) d));
        return ItemIDManager.isResolvableOnThisServer(id) && !ItemIDManager.getItemStackTemplate(id).isEmpty() ? id : null;
    }

    private static Item item(String name) {
        //ResourceLocation rl = ResourceLocation.tryParse(name); // mc<=1.21.10
        Identifier rl = Identifier.tryParse(name); // mc>=1.21.11
        Optional<Item> item = rl == null ? Optional.empty() : BuiltInRegistries.ITEM.getOptional(rl);
        if (item.isEmpty())
            throw new LuaFailure("unknown item " + name);
        return item.get();
    }

    private static List<ItemID> variants(Item item) {
        List<ItemID> ids = new ArrayList<>();
        ItemIDManager.getItemIDMap().forEach((id, template) -> {
            if (template.is(item) && validOrNull(id) != null)
                ids.add(id);
        });
        return ids;
    }

    /** Network-style classification: the short value against INVALID_ID, not isValid(). */
    private static @Nullable ItemID validOrNull(@Nullable ItemID id) {
        return id == null || id.getShort() == ItemID.INVALID_ID.getShort() ? null : id;
    }
}
