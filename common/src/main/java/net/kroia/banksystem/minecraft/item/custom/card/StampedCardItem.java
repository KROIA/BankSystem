package net.kroia.banksystem.minecraft.item.custom.card;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.minecraft.component.BankSystemDataComponents;
import net.kroia.banksystem.minecraft.component.CardRef;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.modutilities.RegistryCompat;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
//import net.minecraft.world.InteractionResultHolder; // mc<=1.21.1
import net.minecraft.world.InteractionResult; // mc>=1.21.2
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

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

    /** Right-click: the client opens the card info screen (the server answers the CARD_INFO request). */
    @Override
    //public @NotNull InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) { // mc<=1.21.1
    public @NotNull InteractionResult use(Level level, Player player, InteractionHand hand) { // mc>=1.21.2
        ItemStack stack = player.getItemInHand(hand);
        CardRef ref = getCardRef(stack);
        //if (ref == null) return InteractionResultHolder.pass(stack); // mc<=1.21.1
        if (ref == null) return InteractionResult.PASS; // mc>=1.21.2
        if (level.isClientSide())
            net.kroia.banksystem.util.BankSystemClientHooks.openCardInfo(ref);
        //return InteractionResultHolder.success(stack); // mc<=1.21.1
        return InteractionResult.SUCCESS; // mc>=1.21.2
    }

    //@Override // mc<=1.21.4
    //public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) { addTooltipLines(stack, tooltip::add); super.appendHoverText(stack, context, tooltip, flag); } // mc<=1.21.4
    @Override // mc>=1.21.5
    public void appendHoverText(ItemStack stack, TooltipContext context, net.minecraft.world.item.component.TooltipDisplay display, java.util.function.Consumer<Component> tooltip, TooltipFlag flag) { addTooltipLines(stack, tooltip); super.appendHoverText(stack, context, display, tooltip, flag); } // mc>=1.21.5

    /** Account number and card id only: no limits, users or usage (private data). */
    private static void addTooltipLines(ItemStack stack, java.util.function.Consumer<Component> tooltip) {
        CardRef ref = getCardRef(stack);
        if (ref == null) return;
        tooltip.accept(Component.translatable("item." + BankSystemMod.MOD_ID + ".stamped_card.account", ref.accountNr())
                .withStyle(ChatFormatting.GRAY));
        tooltip.accept(Component.translatable("item." + BankSystemMod.MOD_ID + ".stamped_card.card_id", ref.cardId())
                .withStyle(ChatFormatting.DARK_GRAY));
    }
}
