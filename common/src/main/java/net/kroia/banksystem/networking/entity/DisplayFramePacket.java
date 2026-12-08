package net.kroia.banksystem.networking.entity;

import dev.architectury.networking.NetworkManager;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.integration.computercraft.drawing.DrawFrame;
import net.kroia.banksystem.util.BankSystemNetworkPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
//import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * S2C: the new drawing frame of the display at {@code pos} (BS-319). Sent once per render() call to the players tracking the
 * display's chunk, never in between. Any display with a {@link net.kroia.banksystem.integration.computercraft.drawing.DrawingHost}
 * can use it.
 */
public class DisplayFramePacket extends BankSystemNetworkPacket {

    public static final Type<DisplayFramePacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(BankSystemMod.MOD_ID, "display_frame")); // mc<=1.21.10
            //Identifier.fromNamespaceAndPath(BankSystemMod.MOD_ID, "display_frame")); // mc>=1.21.11

    public static final StreamCodec<RegistryFriendlyByteBuf, DisplayFramePacket> STREAM_CODEC = StreamCodec.composite(
            BlockPos.STREAM_CODEC, p -> p.pos,
            ByteBufCodecs.BYTE_ARRAY, p -> p.frame.toBytes(),
            (pos, bytes) -> new DisplayFramePacket(pos, DrawFrame.fromBytes(bytes)));

    private final BlockPos pos;
    private final DrawFrame frame;

    public DisplayFramePacket(BlockPos pos, DrawFrame frame) {
        this.pos = pos;
        this.frame = frame;
    }

    /** Test hook (dev suites only, null otherwise): sees every frame the server sends. */
    public static volatile @org.jetbrains.annotations.Nullable java.util.function.BiConsumer<BlockPos, DrawFrame> sent_forTesting;

    /** Sends {@code frame} to the players tracking the chunk of {@code be}. Server thread only. */
    public static void sendToTracking(BlockEntity be, DrawFrame frame) {
        java.util.function.BiConsumer<BlockPos, DrawFrame> hook = sent_forTesting;
        if (hook != null) hook.accept(be.getBlockPos(), frame);
        if (!(be.getLevel() instanceof ServerLevel level))
            return;
        // ChunkMap.getPlayers is a public method of the mojmap server classes; recheck when porting to 1.21.2+
        List<ServerPlayer> players = level.getChunkSource().chunkMap.getPlayers(new ChunkPos(be.getBlockPos().getX() >> 4, be.getBlockPos().getZ() >> 4), false);
        if (!players.isEmpty())
            new DisplayFramePacket(be.getBlockPos(), frame).sendToClients(players);
    }

    @Override
    protected void handleOnClient(NetworkManager.PacketContext context) {
        net.kroia.banksystem.util.BankSystemClientHooks.applyDisplayFrame(pos, frame);
    }

    @Override
    protected void handleOnServer(NetworkManager.PacketContext context) { /* S2C only */ }

    @Override
    protected boolean needsRoutingToMaster() { return false; }

    @Override public @NotNull Type<? extends CustomPacketPayload> type() { return TYPE; }
}
