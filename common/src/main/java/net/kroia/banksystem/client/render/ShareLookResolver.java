package net.kroia.banksystem.client.render;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.company.ShareVisuals;
import net.kroia.banksystem.client.cache.ShareVisualCache;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.minecraft.item.custom.share.StampedShareItem;
import net.kroia.modutilities.layered.LayeredLook;
import net.kroia.modutilities.layered.LayeredLookRegistry;
//import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.world.item.ItemStack;

/**
 * BS-328: the share item as a ModUtilities layered base item. The look of a share is not stored on the stack (a stack
 * only knows its company id); it is resolved per frame from {@link ShareVisualCache}, so editing a company's design
 * changes every share stack at once.
 *
 * <p>Both resolvers run on the render thread every frame: hash lookups only.
 */
public final class ShareLookResolver {
    private ShareLookResolver() {}

    //private static final ResourceLocation BLANK_CARD = BankSystemMod.id("item/blank_share"); // mc<=1.21.10
    private static final Identifier BLANK_CARD = BankSystemMod.id("item/blank_share"); // mc>=1.21.11
    //private static final ResourceLocation STAMPED_CARD = BankSystemMod.id("item/stamped_share"); // mc<=1.21.10
    private static final Identifier STAMPED_CARD = BankSystemMod.id("item/stamped_share"); // mc>=1.21.11
    /** The drawing area of the old two-layer look: 16x16 of the 32 grid at (8,6); layer 1 fills it, a small layer 2 sits in its center. */
    private static final float[] CANVAS = {8f / 32f, 6f / 32f, 24f / 32f, 22f / 32f};

    /** Registers the share item and nothing else; the symbols are registered in {@link BankSystemItems#init()}. */
    public static void register() {
        LayeredLookRegistry.registerBase(BankSystemItems.STAMPED_SHARE::get, BLANK_CARD,
                ShareLookResolver::look, ShareLookResolver::card, CANVAS);
    }

    /** Look of the company the stack is stamped for; the plain card for an unstamped stack or while the cache has no entry yet. */
    static LayeredLook look(ItemStack stack) {
        Integer companyId = StampedShareItem.getCompanyId(stack);
        if (companyId == null) return LayeredLook.EMPTY;
        if (!ShareVisualCache.has(companyId)) {
            ShareVisualCache.tryLookup(companyId); // self-heals: the next frame finds the entry
            return LayeredLook.EMPTY;
        }
        ShareVisuals v = ShareVisualCache.getVisualsOrPlaceholder(companyId);
        return v.getLook();
    }

    /** Stamped card for a stamped stack; the editor's preview stack (it carries the look component) shows the stamped card too. */
    //static ResourceLocation card(ItemStack stack) { // mc<=1.21.10
    static Identifier card(ItemStack stack) { // mc>=1.21.11
        boolean stamped = StampedShareItem.getCompanyId(stack) != null || stack.has(LayeredLookRegistry.COMPONENT.get());
        return stamped ? STAMPED_CARD : BLANK_CARD;
    }
}
