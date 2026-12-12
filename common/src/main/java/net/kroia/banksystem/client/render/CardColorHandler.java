package net.kroia.banksystem.client.render;

import dev.architectury.registry.client.rendering.ColorHandlerRegistry;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.minecraft.item.custom.card.StampedCardItem;

/**
 * BS-330: tints layer 0 of the stamped credit card with the color stored in its card ref.
 * Client only; called from {@code BankSystemModBackend} behind an Env.CLIENT guard.
 * From 1.21.4 item colors are declared in the item model JSON ({@code tints}) instead.
 */
public final class CardColorHandler {
    private CardColorHandler() {}

    public static void register() {
        ColorHandlerRegistry.registerItemColors((stack, layer) -> layer == 0 ? 0xFF000000 | StampedCardItem.getTint(stack) : -1, BankSystemItems.STAMPED_CARD); // mc<=1.21.3
    }
}
