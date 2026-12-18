package net.kroia.banksystem.client.render;

import dev.architectury.registry.client.rendering.ColorHandlerRegistry;
import net.kroia.banksystem.banking.payment.PaymentResult;
import net.kroia.banksystem.minecraft.component.CardRef;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.networking.BankSystemNetworking;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.banksystem.util.ItemID;
import net.minecraft.world.item.ItemStack;
import net.kroia.banksystem.minecraft.item.custom.card.StampedCardItem;

/**
 * BS-330: tints layer 0 of the stamped credit card with the color stored in its card ref.
 * Client only; called from {@code BankSystemModBackend} behind an Env.CLIENT guard.
 * From 1.21.4 item colors are declared in the item model JSON ({@code tints}) instead.
 */
public final class CardColorHandler {
    private CardColorHandler() {}

    private static final long REFRESH_MS = 5_000L;
    /** key = account << 32 | card; value = {tint, fetchedAtMs}. */
    private static final java.util.concurrent.ConcurrentHashMap<Long, long[]> LIVE = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * BS-348: the card's saved tint from the server (refreshed every few seconds while a stack is drawn), so a color change
     * reaches stacks that already exist. Falls back to the tint on the stack until the first answer / for unknown cards.
     */
    public static int liveTint(ItemStack stack) {
        CardRef ref = StampedCardItem.getCardRef(stack);
        if (ref == null) return StampedCardItem.DEFAULT_TINT;
        long key = ((long) ref.accountNr() << 32) | (ref.cardId() & 0xFFFFFFFFL);
        long now = System.currentTimeMillis();
        long[] e = LIVE.get(key);
        if (e == null || now - e[1] > REFRESH_MS) {
            LIVE.put(key, new long[]{e == null ? ref.tint() : e[0], now}); // marks the request in flight
            try {
                BankSystemNetworking.PAYMENT_REQUEST.sendRequestToServer(new PaymentRequest.Input(PaymentRequest.Op.CARD_TINT,
                        ref.accountNr(), 0, ref.cardId(), ItemID.INVALID_ID, 0, 0, 0, false, "", 0, 0))
                        .whenComplete((out, ex) -> {
                            if (ex == null && out != null && out.result() == PaymentResult.OK)
                                LIVE.put(key, new long[]{out.id() & 0xFFFFFF, System.currentTimeMillis()});
                        });
            } catch (RuntimeException ex) {
                // not connected (title screen / creative tab): keep the stack's tint
            }
            e = LIVE.get(key);
        }
        return (int) e[0];
    }

    public static void register() {
        //ColorHandlerRegistry.registerItemColors((stack, layer) -> layer == 0 ? 0xFF000000 | liveTint(stack) : -1, BankSystemItems.STAMPED_CARD); // mc<=1.21.3
    }
}
