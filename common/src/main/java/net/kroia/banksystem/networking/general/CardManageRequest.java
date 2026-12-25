package net.kroia.banksystem.networking.general;

import net.kroia.banksystem.banking.payment.PaymentResult;
import net.kroia.banksystem.networking.BankSystemNetworking;
import net.kroia.banksystem.util.BankSystemGenericRequest;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * BS-361: CARD_EDIT, CARD_DELETE and CARD_RESET from a client (every other op: {@code NO_PERMISSION}). A BankSystem
 * admin without MANAGE on the account may use them in creative mode only. Not routed: the player's own server sets
 * {@code Input.flag} = the player is in creative (the client's flag is dropped), then asks the master itself.
 * The master refuses an untrusted slave.
 */
public class CardManageRequest extends BankSystemGenericRequest<PaymentRequest.Input, PaymentRequest.Output> {

    @Override
    public String getRequestTypeID() {
        return CardManageRequest.class.getSimpleName();
    }

    @Override
    public long getTimeoutMs() { return SLOW_READ_TIMEOUT_MS; }

    @Override
    public boolean needsRoutingToMaster() { return false; }

    @Override
    public CompletableFuture<PaymentRequest.Output> handleOnServer(PaymentRequest.Input in, ServerPlayer sender) {
        PaymentRequest.Input own = new PaymentRequest.Input(in.op(), in.accountNr(), in.targetNr(), in.id(), in.item(),
                in.amount(), in.intervalTicks(), in.runs(), sender.isCreative(), in.text(), in.offset(), in.limit(), in.card());
        if (!BACKEND_INSTANCES.isSlaveServer) return handleOnMasterServer(own, "", sender.getUUID());
        try {
            return BankSystemNetworking.CARD_MANAGE_REQUEST.sendRequestToMaster(sender.getUUID(), own)
                    .handle((out, ex) -> ex != null || out == null ? PaymentRequest.Output.of(PaymentResult.FAILED) : out);
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(PaymentRequest.Output.of(PaymentResult.FAILED));
        }
    }

    /** Only server code gets here (a slave's {@link #handleOnServer} or the local call), so {@code flag} is trusted. */
    @Override
    public CompletableFuture<PaymentRequest.Output> handleOnMasterServer(PaymentRequest.Input in, String slaveID, UUID sender) {
        PaymentRequest.Output out = isBlockedForUntrustedSlave(slaveID) || sender == null || in.op() == null
                ? PaymentRequest.Output.of(PaymentResult.NO_PERMISSION)
                : PaymentRequest.cardOp(in, sender, in.flag());
        if (out.result() != PaymentResult.OK)
            warn("Refused " + in.op() + " of account " + in.accountNr() + " for " + sender + ": " + out.result());
        return CompletableFuture.completedFuture(out);
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, PaymentRequest.Input input) {
        PaymentRequest.Input.CODEC.encode(buf, input);
    }

    @Override
    public PaymentRequest.Input decodeInput(RegistryFriendlyByteBuf buf) {
        return PaymentRequest.Input.CODEC.decode(buf);
    }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, PaymentRequest.Output output) {
        BankSystemNetworking.PAYMENT_REQUEST.encodeOutput(buf, output);
    }

    @Override
    public PaymentRequest.Output decodeOutput(RegistryFriendlyByteBuf buf) {
        return BankSystemNetworking.PAYMENT_REQUEST.decodeOutput(buf);
    }
}
