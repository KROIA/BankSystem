package net.kroia.banksystem.networking.entity;

import dev.architectury.networking.NetworkManager;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.minecraft.entity.custom.CardStamperBlockEntity;
import net.kroia.banksystem.minecraft.menu.custom.CardStamperContainerMenu;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.banksystem.util.BankSystemNetworkPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
//import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.NotNull;

/**
 * BS-330 C3: C2S "stamp one card" from the card stamper screen. {@code cardId} 0 = create a new card from
 * {@code card}; else link: stamp a physical copy of that existing card (also what the copy slot does) and ignore
 * {@code card}. The player must have this stamper's menu open; the rights are checked on the master
 * ({@link CardStamperBlockEntity#stamp}). Refusals reach the player as a screen notice; success shows in the output slot. On a slave the master is asked (CARD_STAMP).
 */
public class StampCardRequest extends BankSystemNetworkPacket {

    public static final Type<StampCardRequest> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(BankSystemMod.MOD_ID, "stamp_card_request")); // mc<=1.21.10
            //Identifier.fromNamespaceAndPath(BankSystemMod.MOD_ID, "stamp_card_request")); // mc>=1.21.11

    public static final StreamCodec<RegistryFriendlyByteBuf, StampCardRequest> STREAM_CODEC = StreamCodec.composite(
            BlockPos.STREAM_CODEC, p -> p.pos,
            ByteBufCodecs.INT, p -> p.accountNr,
            ByteBufCodecs.INT, p -> p.cardId,
            ByteBufCodecs.INT, p -> p.tint,
            PaymentRequest.CardEdit.CODEC, p -> p.card,
            ByteBufCodecs.BOOL, p -> p.retint,
            StampCardRequest::new);

    private final BlockPos pos;
    private final int accountNr;
    private final int cardId;
    private final int tint;
    private final PaymentRequest.CardEdit card;
    /** true = no stamping: give the stamped card in the edit slot (this account/card) the color {@code tint}. */
    private final boolean retint;

    public StampCardRequest(BlockPos pos, int accountNr, int cardId, int tint, PaymentRequest.CardEdit card, boolean retint) {
        this.pos = pos;
        this.accountNr = accountNr;
        this.cardId = cardId;
        this.tint = tint;
        this.card = card;
        this.retint = retint;
    }

    public static void send(BlockPos pos, int accountNr, int cardId, int tint, PaymentRequest.CardEdit card) {
        new StampCardRequest(pos, accountNr, cardId, tint, card, false).sendToServer();
    }

    public static void sendRetint(BlockPos pos, int accountNr, int cardId, int tint) {
        new StampCardRequest(pos, accountNr, cardId, tint, net.kroia.banksystem.screen.custom.CardStamperFormScreen.emptyEdit(), true).sendToServer();
    }

    @Override
    protected boolean needsRoutingToMaster() { return false; }

    @Override
    protected void handleOnServer(NetworkManager.PacketContext context) {
        ServerPlayer player = (ServerPlayer) context.getPlayer();
        if (player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5)
                > BankSystemMod.MAX_INTERACT_DISTANCE_SQR) {
            warn("stamp request dropped: stamper at " + pos + " is too far from the player");
            return;
        }
        if (!(player.containerMenu instanceof CardStamperContainerMenu menu)
                || !(player.level().getBlockEntity(pos) instanceof CardStamperBlockEntity stamper)
                || menu.getBlockEntity() != stamper) {
            warn("stamp request dropped: no open stamper menu for the block at " + pos);
            return;
        }
        if (retint) stamper.retintEditCard(accountNr, cardId, tint);
        else stamper.stamp(player, accountNr, cardId, tint, card);
    }

    @Override public @NotNull Type<? extends CustomPacketPayload> type() { return TYPE; }
}
