package net.kroia.banksystem.networking.general;

import net.kroia.banksystem.banking.payment.PaymentResult;
import net.minecraft.server.level.ServerPlayer;

import java.util.concurrent.CompletableFuture;

/**
 * CARD_CHARGE and CARD_STAMP of a slave's shop counter / card stamper block. Never routed: a client packet of this type is
 * refused on whatever server it arrives, so only server code ({@code sendRequestToMaster}) reaches the master with it.
 */
public class CardBlockRequest extends PaymentRequest {

    @Override
    public String getRequestTypeID() {
        return CardBlockRequest.class.getSimpleName();
    }

    @Override
    public boolean needsRoutingToMaster() { return false; }

    @Override
    public CompletableFuture<Output> handleOnServer(Input input, ServerPlayer sender) {
        return CompletableFuture.completedFuture(Output.of(PaymentResult.NO_PERMISSION));
    }
}
