package net.kroia.banksystem.integration.computercraft.settings;

import dev.architectury.networking.NetworkManager;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.util.BankSystemNetworkPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
//import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * S2C: opens the settings screen of the computer block at {@code pos}. Carries the block owner's accounts (the opening
 * player may be an admin, so the client cannot look them up itself) and the block's current settings.
 */
public class OpenInterfaceSettingsPacket extends BankSystemNetworkPacket {

    public record Account(int number, String name) {}

    public static final Type<OpenInterfaceSettingsPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(BankSystemMod.MOD_ID, "open_interface_settings")); // mc<=1.21.10
            //Identifier.fromNamespaceAndPath(BankSystemMod.MOD_ID, "open_interface_settings")); // mc>=1.21.11

    public static final StreamCodec<RegistryFriendlyByteBuf, OpenInterfaceSettingsPacket> STREAM_CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeBlockPos(p.pos);
                buf.writeVarInt(p.accounts.size());
                for (Account a : p.accounts) {
                    buf.writeInt(a.number);
                    buf.writeUtf(a.name);
                }
                p.settings.write(buf);
            },
            buf -> {
                BlockPos pos = buf.readBlockPos();
                int n = buf.readVarInt();
                List<Account> accounts = new ArrayList<>(n);
                for (int i = 0; i < n; i++)
                    accounts.add(new Account(buf.readInt(), buf.readUtf()));
                return new OpenInterfaceSettingsPacket(pos, accounts, InterfaceSettings.read(buf));
            });

    private final BlockPos pos;
    private final List<Account> accounts;
    private final InterfaceSettings settings;

    public OpenInterfaceSettingsPacket(BlockPos pos, List<Account> accounts, InterfaceSettings settings) {
        this.pos = pos;
        this.accounts = accounts;
        this.settings = settings;
    }

    public static void send(ServerPlayer player, BlockPos pos, List<Account> accounts, InterfaceSettings settings) {
        new OpenInterfaceSettingsPacket(pos, accounts, settings).sendToClient(player);
    }

    @Override
    protected void handleOnClient(NetworkManager.PacketContext context) {
        net.kroia.banksystem.util.BankSystemClientHooks.openInterfaceSettingsScreen(pos, accounts, settings);
    }

    @Override
    protected void handleOnServer(NetworkManager.PacketContext context) { /* S2C only */ }

    @Override public @NotNull Type<? extends CustomPacketPayload> type() { return TYPE; }
}
