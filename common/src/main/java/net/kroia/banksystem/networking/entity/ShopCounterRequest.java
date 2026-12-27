package net.kroia.banksystem.networking.entity;

import dev.architectury.networking.NetworkManager;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.minecraft.component.CardRef;
import net.kroia.banksystem.minecraft.entity.custom.ShopCounterBlockEntity;
import net.kroia.banksystem.minecraft.item.custom.card.StampedCardItem;
import net.kroia.banksystem.util.BankSystemNetworkPacket;
import net.kroia.banksystem.util.ItemID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
//import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * BS-330 C5: C2S action on a shop counter. The packet only checks distance and finds the card in the player's hands;
 * who may do what (session, owner, worker, config mode, redstone, card) is decided in {@link ShopCounterBlockEntity}.
 * Refusals reach the player as a screen notice, results come back as {@link ShopCounterViewPacket}.
 * <p>
 * Field use per op: {@code number} = amount (SET_AMOUNT, x100), account number (SET_TARGET), 0/1 (SET_CONFIG_MODE);
 * ACCEPT: {@code number} + {@code item} = the offer the customer saw (BS-372);
 * {@code item} = SET_ITEM (INVALID_ID = default); {@code uuid} = ADD_WORKER / REMOVE_WORKER.
 * <ul>
 *   <li>staff session: SET_AMOUNT, SEND, CANCEL, BACK (any worker), SET_CONFIG_MODE (owner/admin), SET_TARGET, SET_ITEM,
 *       ADD_WORKER, REMOVE_WORKER (owner/admin, config mode on)</li>
 *   <li>customer session: ACCEPT, DECLINE</li>
 *   <li>CLOSE: ends whichever session the player holds</li>
 * </ul>
 */
public class ShopCounterRequest extends BankSystemNetworkPacket {

    public enum Op { CLOSE, SET_AMOUNT, SEND, CANCEL, BACK, SET_CONFIG_MODE, SET_TARGET, SET_ITEM, ADD_WORKER, REMOVE_WORKER, ACCEPT, DECLINE }

    public static final Type<ShopCounterRequest> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(BankSystemMod.MOD_ID, "shop_counter_request")); // mc<=1.21.10
            //Identifier.fromNamespaceAndPath(BankSystemMod.MOD_ID, "shop_counter_request")); // mc>=1.21.11

    public static final StreamCodec<RegistryFriendlyByteBuf, ShopCounterRequest> STREAM_CODEC = StreamCodec.of(
            (buf, p) -> {
                BlockPos.STREAM_CODEC.encode(buf, p.pos);
                ByteBufCodecs.VAR_INT.encode(buf, p.op.ordinal());
                ByteBufCodecs.VAR_LONG.encode(buf, p.number);
                ItemID.STREAM_CODEC.encode(buf, p.item);
                UUIDUtil.STREAM_CODEC.encode(buf, p.uuid);
                ByteBufCodecs.STRING_UTF8.encode(buf, p.text);
            },
            buf -> {
                BlockPos pos = BlockPos.STREAM_CODEC.decode(buf);
                int ord = ByteBufCodecs.VAR_INT.decode(buf);
                Op op = ord >= 0 && ord < Op.values().length ? Op.values()[ord] : Op.CLOSE;
                return new ShopCounterRequest(pos, op, ByteBufCodecs.VAR_LONG.decode(buf), ItemID.STREAM_CODEC.decode(buf),
                        UUIDUtil.STREAM_CODEC.decode(buf), ByteBufCodecs.STRING_UTF8.decode(buf));
            });

    private static final UUID NONE = new UUID(0, 0);

    private final BlockPos pos;
    private final Op op;
    private final long number;
    private final ItemID item;
    private final UUID uuid;
    private final String text;

    public ShopCounterRequest(BlockPos pos, Op op, long number, ItemID item, UUID uuid, String text) {
        this.pos = pos;
        this.op = op;
        this.number = number;
        this.item = item == null ? ItemID.INVALID_ID : item;
        this.uuid = uuid == null ? NONE : uuid;
        this.text = text == null ? "" : text.length() > 64 ? text.substring(0, 64) : text;
    }

    public static void send(BlockPos pos, Op op) { send(pos, op, 0, ItemID.INVALID_ID, NONE, ""); }
    public static void send(BlockPos pos, Op op, long number) { send(pos, op, number, ItemID.INVALID_ID, NONE, ""); }
    public static void sendAccept(BlockPos pos, long amount, ItemID item) { send(pos, Op.ACCEPT, amount, item, NONE, ""); }
    public static void send(BlockPos pos, ItemID item) { send(pos, Op.SET_ITEM, 0, item, NONE, ""); }
    public static void send(BlockPos pos, Op op, UUID worker) { send(pos, op, 0, ItemID.INVALID_ID, worker, ""); }
    /** ADD_WORKER by exact player name; the server resolves it (works for non-admins). */
    public static void sendAddWorker(BlockPos pos, String name) { send(pos, Op.ADD_WORKER, 0, ItemID.INVALID_ID, NONE, name); }
    private static void send(BlockPos pos, Op op, long number, ItemID item, UUID uuid, String text) {
        new ShopCounterRequest(pos, op, number, item, uuid, text).sendToServer();
    }

    @Override
    protected boolean needsRoutingToMaster() { return false; }

    @Override
    protected void handleOnServer(NetworkManager.PacketContext context) {
        ServerPlayer player = (ServerPlayer) context.getPlayer();
        if (player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5)
                > BankSystemMod.MAX_INTERACT_DISTANCE_SQR) return;
        if (!(player.level().getBlockEntity(pos) instanceof ShopCounterBlockEntity be)) return;
        UUID u = player.getUUID();
        CompletableFuture<@Nullable Component> async = null;
        Component refusal = null;
        switch (op) {
            case CLOSE -> be.close(u);
            case SET_AMOUNT -> refusal = be.setAmount(u, number);
            case SEND -> refusal = be.sendOffer(u);
            case CANCEL -> refusal = be.cancelOffer(u);
            case BACK -> refusal = be.backToEntry(u);
            case SET_CONFIG_MODE -> refusal = be.setConfigMode(u, number != 0);
            case SET_TARGET -> async = be.setTarget(u, (int) Math.max(0, Math.min(Integer.MAX_VALUE, number)));
            case SET_ITEM -> async = be.setItem(u, item);
            case ADD_WORKER -> async = text.isEmpty() ? be.addWorker(u, uuid) : be.addWorkerByName(u, text);
            case REMOVE_WORKER -> refusal = be.removeWorker(u, uuid);
            case DECLINE -> refusal = be.decline(u);
            case ACCEPT -> refusal = be.accept(u, heldCard(player), number, item);
        }
        notice(player, refusal);
        if (async != null) async.thenAccept(c -> notice(player, c));
    }

    private static @Nullable CardRef heldCard(ServerPlayer player) {
        CardRef main = StampedCardItem.getCardRef(player.getItemInHand(InteractionHand.MAIN_HAND));
        return main != null ? main : StampedCardItem.getCardRef(player.getItemInHand(InteractionHand.OFF_HAND));
    }

    private static void notice(ServerPlayer player, @Nullable Component refusal) {
        if (refusal != null) net.kroia.modutilities.gui.ScreenNotice.send(player, refusal);
    }

    @Override public @NotNull Type<? extends CustomPacketPayload> type() { return TYPE; }
}
