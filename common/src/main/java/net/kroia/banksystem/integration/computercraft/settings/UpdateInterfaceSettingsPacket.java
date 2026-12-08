package net.kroia.banksystem.integration.computercraft.settings;

import dev.architectury.networking.NetworkManager;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.util.BankSystemNetworkPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
//import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.NotNull;

/** C2S: saves the settings of the computer block at {@code pos}. The server checks owner or admin and reach again. */
public class UpdateInterfaceSettingsPacket extends BankSystemNetworkPacket {

    public static final Type<UpdateInterfaceSettingsPacket> TYPE = new Type<>(
            //ResourceLocation.fromNamespaceAndPath(BankSystemMod.MOD_ID, "update_interface_settings")); // mc<=1.21.10
            Identifier.fromNamespaceAndPath(BankSystemMod.MOD_ID, "update_interface_settings")); // mc>=1.21.11

    public static final StreamCodec<RegistryFriendlyByteBuf, UpdateInterfaceSettingsPacket> STREAM_CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeBlockPos(p.pos);
                p.settings.write(buf);
            },
            buf -> new UpdateInterfaceSettingsPacket(buf.readBlockPos(), InterfaceSettings.read(buf)));

    private final BlockPos pos;
    private final InterfaceSettings settings;

    public UpdateInterfaceSettingsPacket(BlockPos pos, InterfaceSettings settings) {
        this.pos = pos;
        this.settings = settings;
    }

    public static void sendToServer(BlockPos pos, InterfaceSettings settings) {
        new UpdateInterfaceSettingsPacket(pos, settings).sendToServer();
    }

    @Override
    protected boolean needsRoutingToMaster() { return false; } // the block lives on this server

    @Override
    protected void handleOnServer(NetworkManager.PacketContext context) {
        InterfaceSettingsAccess.save((ServerPlayer) context.getPlayer(), pos, settings).thenAccept(saved -> {
            if (!saved)
                warn("Rejected interface settings from " + context.getPlayer().getName().getString() + " for " + pos.toShortString());
        });
    }

    @Override public @NotNull Type<? extends CustomPacketPayload> type() { return TYPE; }
}
