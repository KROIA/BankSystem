package net.kroia.banksystem.minecraft.item.custom.card;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.minecraft.component.BankSystemDataComponents;
import net.kroia.banksystem.minecraft.component.CardRef;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.modutilities.RegistryCompat;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * BS-330: stamped credit card. Carries a {@link CardRef} ({@code banksystem:card_ref}); the card's
 * settings and usage live in the account. Stack size 1. Layer 0 of the item model is tinted with
 * {@link CardRef#tint()}.
 */
public class StampedCardItem extends Item {

    public static final String NAME = "stamped_card";
    /** Tint of a stamped card without a ref (e.g. the creative-tab / template stack). */
    public static final int DEFAULT_TINT = 0xFFFFFF;

    public StampedCardItem() {
        super(RegistryCompat.itemProperties(new Properties().stacksTo(1), BankSystemMod.id(NAME)));
    }

    public static @Nullable CardRef getCardRef(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        return stack.get(BankSystemDataComponents.CARD_REF.get());
    }

    public static int getTint(ItemStack stack) {
        CardRef ref = getCardRef(stack);
        return ref != null ? ref.tint() : DEFAULT_TINT;
    }

    public static ItemStack ofCard(int accountNr, int cardId, int tint) {
        ItemStack stack = new ItemStack(BankSystemItems.STAMPED_CARD.get());
        stack.set(BankSystemDataComponents.CARD_REF.get(), new CardRef(accountNr, cardId, tint & 0xFFFFFF));
        return stack;
    }

    public static boolean isCard(ItemStack stack) {
        return !stack.isEmpty() && (stack.is(BankSystemItems.STAMPED_CARD.get()) || stack.is(BankSystemItems.BLANK_CARD.get()));
    }

    /**
     * True if the ItemID is the blank or the (ref-less) stamped card. Those can never be banked:
     * {@code ServerBankManager.isItemIDBlacklisted} answers true for them, always, independent of
     * the config blacklist and of allowItemID.
     */
    public static boolean isCardItemID(@Nullable ItemID itemID) {
        if (itemID == null) return false;
        ItemStack template = ItemIDManager.getItemStackTemplate(itemID);
        return isCard(template);
    }
}
