package net.kroia.banksystem.networking.multi_server;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.util.BankSystemNetworkPacket;
import net.kroia.modutilities.ServerPlayerUtilities;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.modutilities.gui.ScreenNotice;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.kroia.modutilities.networking.multi_server.ForwardPacketContext;
import net.kroia.modutilities.networking.multi_server.MultiServerManager;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
//import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

public class ClientConsoleMessagePacket extends BankSystemNetworkPacket {
    public static final Type<ClientConsoleMessagePacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(BankSystemMod.MOD_ID, "client_console_message_packet")); // mc<=1.21.10
    //public static final Type<ClientConsoleMessagePacket> TYPE = new Type<>(Identifier.fromNamespaceAndPath(BankSystemMod.MOD_ID, "client_console_message_packet")); // mc>=1.21.11
    public static final StreamCodec<RegistryFriendlyByteBuf, ClientConsoleMessagePacket> STREAM_CODEC = StreamCodec.composite(
            ExtraCodecUtils.nullable(UUIDUtil.STREAM_CODEC), p -> p.receivingPlayer,
            ByteBufCodecs.STRING_UTF8, p -> p.message,
            ByteBufCodecs.BOOL, p -> p.notice,
            ClientConsoleMessagePacket::new
    );
    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }


    public static void sendMessageFromMaster(UUID targetPlayer, String message)
    {
        sendMessageFromMaster(targetPlayer, message, false);
    }

    /**
     * MU-168: a refusal of a GUI action. Besides the chat line, the target player also gets it as a ScreenNotice over
     * the open screen, where the chat is hidden. Only for a known target player; broadcasts stay chat-only.
     */
    public static void sendRefusalFromMaster(UUID targetPlayer, String message)
    {
        sendMessageFromMaster(targetPlayer, message, true);
    }

    private static void sendMessageFromMaster(UUID targetPlayer, String message, boolean notice)
    {
        send(new ClientConsoleMessagePacket(targetPlayer, message, notice), false);
    }

    /** BS-381: a line with data only admins may see (alerts). An untrusted slave never gets it, not even for an admin on it. */
    public static void sendAdminMessageFromMaster(UUID admin, String message)
    {
        send(new ClientConsoleMessagePacket(admin, message, false), true);
    }

    /** Test seam: every line for one player with its "admins only" mark, before it is sent. */
    public static volatile @Nullable java.util.function.BiConsumer<String, Boolean> sendSink_forTesting = null;

    private static void send(ClientConsoleMessagePacket packet, boolean trustedOnly)
    {
        var sink = sendSink_forTesting;
        if (sink != null) sink.accept(packet.message, trustedOnly);
        UUID player = packet.receivingPlayer;
        if (player == null)
            packet.broadcastToSlaves();
        else if (ServerPlayerUtilities.getOnlinePlayer(player) == null
                && BACKEND_INSTANCES.SERVER_BANK_MANAGER != null
                && BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync() instanceof ServerBankManager manager)
            for (String slave : targetSlaves(manager.getJoinedServer(player), manager.getUntrustedServer(player),
                    MultiServerManager.getConnectedSlaveIDs(), manager::isSlaveServerTrusted, trustedOnly))
                packet.sendToSlave(slave);
        packet.handle(); // Print to players that are on this server
    }

    /**
     * BS-381: the slaves that get a line for one player who is not on the master: every trusted one (the noted location can
     * be out of date), and an untrusted one only when the player is there: it says so ({@code untrustedServer}), or it was
     * trusted when the player joined it ({@code joinedServer}).
     */
    public static List<String> targetSlaves(@Nullable String joinedServer, @Nullable String untrustedServer,
                                            Collection<String> connected, Predicate<String> trusted, boolean trustedOnly)
    {
        return connected.stream()
                .filter(s -> trusted.test(s) || (!trustedOnly && (s.equals(joinedServer) || s.equals(untrustedServer))))
                .toList();
    }
    public static void sendMessageFromMaster(String message)
    {
        sendMessageFromMaster(null, message);
    }

    /**
     * Sends a chat message from master to a specific slave, broadcast to all players
     * currently online on that slave. Use when the master identifies the slave that
     * originated a rejected/failing request but does not know which player on that
     * slave initiated it (e.g. because ARRS does not propagate the player UUID from
     * slave to master for server-initiated requests). All players on that slave will
     * see the message — acceptable tradeoff for a rejection notification pending a
     * proper UUID propagation.
     */
    public static void sendMessageFromMasterToSlave(String slaveID, String message)
    {
        ClientConsoleMessagePacket packet = new ClientConsoleMessagePacket(null, message, false);
        packet.sendToSlave(slaveID);
    }


    private final @Nullable UUID receivingPlayer;
    private final String message;
    /** MU-168: also show the message as a ScreenNotice to {@link #receivingPlayer}. */
    private final boolean notice;


    public ClientConsoleMessagePacket(@Nullable UUID receivingPlayer, String message, boolean notice) {
        this.receivingPlayer = receivingPlayer;
        this.message = message;
        this.notice = notice;
    }

    @Override
    protected void handleOnSlave(ForwardPacketContext context)
    {
        handle();
    }

    /** Dev-only test hook (BS-209): sees every message printed here. Set only by in-game tests; null otherwise. */
    public static volatile @Nullable java.util.function.Consumer<String> testSink;

    private void handle()
    {
        MinecraftServer server = UtilitiesPlatform.getServer();
        if (server == null)
            return;
        java.util.function.Consumer<String> sink = testSink;
        if (sink != null)
            sink.accept(message);
        if(receivingPlayer == null)
        {
            ServerPlayerUtilities.printToClientConsole(message);
        }
        else
        {
            ServerPlayerUtilities.printToClientConsole(receivingPlayer, message);
            ServerPlayer online = notice ? ServerPlayerUtilities.getOnlinePlayer(receivingPlayer) : null;
            if (online != null)
                ScreenNotice.send(online, Component.literal(ChatFormatting.stripFormatting(message)));
        }
    }
}
