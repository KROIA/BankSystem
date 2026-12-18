package net.kroia.banksystem.networking.entity;

import dev.architectury.networking.NetworkManager;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.minecraft.entity.custom.ShopCounterBlockEntity;
import net.kroia.banksystem.util.BankSystemNetworkPacket;
import net.kroia.banksystem.util.ItemID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
//import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * BS-330 C5: S2C snapshot of one shop counter for the player who has a session on it. The server sends one when a
 * session starts (the client opens the screen for the {@link ShopCounterBlockEntity.Screen} named in it) and after every
 * change; {@code CLOSED} tells the client to close the screen (config mode switched on, block broken, session lost).
 * <p>
 * Privacy: a worker/config view never carries the customer's balance or card limit ({@code balance}, {@code cardLimit},
 * {@code cardUsed} are -1 there) and {@code result} is the worker-side key. Amounts are fixed-point (x100).
 */
public class ShopCounterViewPacket extends BankSystemNetworkPacket {

    public static final Type<ShopCounterViewPacket> TYPE = new Type<>(
            //ResourceLocation.fromNamespaceAndPath(BankSystemMod.MOD_ID, "shop_counter_view")); // mc<=1.21.10
            Identifier.fromNamespaceAndPath(BankSystemMod.MOD_ID, "shop_counter_view")); // mc>=1.21.11

    /**
     * @param screen       which screen the viewer gets
     * @param owner        viewer is the block owner (may switch config mode)
     * @param configMode   counter is in config mode
     * @param state        ENTRY / PENDING / RESULT
     * @param amount       the offer (kept in ENTRY too)
     * @param item         the payment item in use now (the default is resolved at send time)
     * @param itemIsDefault the owner has not chosen an item (SM currency or banksystem:money)
     * @param targetAccount receiver account, 0 = none
     * @param targetName    its name, "" if none / unknown
     * @param workers       owner first, then the other workers (config view only, else empty)
     * @param result        lang key of the result text (RESULT state), "" otherwise; {item_name}/{amount} are filled by the client
     * @param balance       customer view: balance of {@code item} on the card's account, -1 unknown
     * @param cardLimit     customer view: card limit of {@code item}, -1 unknown / card cannot pay it, -2 ({@code ShopCounterBlockEntity.LIMIT_NONE}) the card pays it without a limit
     * @param cardUsed      customer view: used part of the limit, -1 unknown
     * @param cardName      customer view: name of the card, ""
     */
    public record View(BlockPos pos, ShopCounterBlockEntity.Screen screen, boolean owner, boolean configMode,
                       ShopCounterBlockEntity.State state, long amount, ItemID item, boolean itemIsDefault,
                       int targetAccount, String targetName, List<ShopCounterBlockEntity.Worker> workers,
                       String result, long balance, long cardLimit, long cardUsed, String cardName) {
        static final StreamCodec<RegistryFriendlyByteBuf, ShopCounterBlockEntity.Worker> WORKER_CODEC = StreamCodec.of(
                (buf, w) -> {
                    UUIDUtil.STREAM_CODEC.encode(buf, w.uuid());
                    ByteBufCodecs.STRING_UTF8.encode(buf, w.name());
                },
                buf -> new ShopCounterBlockEntity.Worker(UUIDUtil.STREAM_CODEC.decode(buf), ByteBufCodecs.STRING_UTF8.decode(buf)));

        public static final StreamCodec<RegistryFriendlyByteBuf, View> CODEC = StreamCodec.of(
                (buf, v) -> {
                    BlockPos.STREAM_CODEC.encode(buf, v.pos);
                    ByteBufCodecs.VAR_INT.encode(buf, v.screen.ordinal());
                    ByteBufCodecs.BOOL.encode(buf, v.owner);
                    ByteBufCodecs.BOOL.encode(buf, v.configMode);
                    ByteBufCodecs.VAR_INT.encode(buf, v.state.ordinal());
                    ByteBufCodecs.VAR_LONG.encode(buf, v.amount);
                    ItemID.STREAM_CODEC.encode(buf, v.item);
                    ByteBufCodecs.BOOL.encode(buf, v.itemIsDefault);
                    ByteBufCodecs.INT.encode(buf, v.targetAccount);
                    ByteBufCodecs.STRING_UTF8.encode(buf, v.targetName);
                    ByteBufCodecs.VAR_INT.encode(buf, v.workers.size());
                    for (ShopCounterBlockEntity.Worker w : v.workers) WORKER_CODEC.encode(buf, w);
                    ByteBufCodecs.STRING_UTF8.encode(buf, v.result);
                    ByteBufCodecs.VAR_LONG.encode(buf, v.balance);
                    ByteBufCodecs.VAR_LONG.encode(buf, v.cardLimit);
                    ByteBufCodecs.VAR_LONG.encode(buf, v.cardUsed);
                    ByteBufCodecs.STRING_UTF8.encode(buf, v.cardName);
                },
                buf -> {
                    BlockPos pos = BlockPos.STREAM_CODEC.decode(buf);
                    ShopCounterBlockEntity.Screen[] screens = ShopCounterBlockEntity.Screen.values();
                    ShopCounterBlockEntity.Screen screen = screens[Math.floorMod(ByteBufCodecs.VAR_INT.decode(buf), screens.length)];
                    boolean owner = ByteBufCodecs.BOOL.decode(buf);
                    boolean configMode = ByteBufCodecs.BOOL.decode(buf);
                    ShopCounterBlockEntity.State[] states = ShopCounterBlockEntity.State.values();
                    ShopCounterBlockEntity.State state = states[Math.floorMod(ByteBufCodecs.VAR_INT.decode(buf), states.length)];
                    long amount = ByteBufCodecs.VAR_LONG.decode(buf);
                    ItemID item = ItemID.STREAM_CODEC.decode(buf);
                    boolean isDefault = ByteBufCodecs.BOOL.decode(buf);
                    int target = ByteBufCodecs.INT.decode(buf);
                    String targetName = ByteBufCodecs.STRING_UTF8.decode(buf);
                    int n = ByteBufCodecs.VAR_INT.decode(buf);
                    List<ShopCounterBlockEntity.Worker> workers = new ArrayList<>();
                    for (int i = 0; i < n && i < 1024; i++) workers.add(WORKER_CODEC.decode(buf));
                    return new View(pos, screen, owner, configMode, state, amount, item, isDefault, target, targetName, workers,
                            ByteBufCodecs.STRING_UTF8.decode(buf), ByteBufCodecs.VAR_LONG.decode(buf),
                            ByteBufCodecs.VAR_LONG.decode(buf), ByteBufCodecs.VAR_LONG.decode(buf),
                            ByteBufCodecs.STRING_UTF8.decode(buf));
                });
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, ShopCounterViewPacket> STREAM_CODEC =
            View.CODEC.map(ShopCounterViewPacket::new, p -> p.view).cast();

    private final View view;

    public ShopCounterViewPacket(View view) {
        this.view = view;
    }

    /** Test hook (dev suites only, null otherwise): sees each view the server sends. */
    public static volatile @org.jetbrains.annotations.Nullable java.util.function.BiConsumer<UUID, View> sent_forTesting;

    /** Sends {@code view} to the player if online; the test hook sees it either way. */
    public static void deliver(UUID viewer, View view) {
        java.util.function.BiConsumer<UUID, View> hook = sent_forTesting;
        if (hook != null) hook.accept(viewer, view);
        ServerPlayer player = net.kroia.modutilities.ServerPlayerUtilities.getOnlinePlayer(viewer);
        if (player != null) new ShopCounterViewPacket(view).sendToClient(player);
    }

    @Override
    protected void handleOnClient(NetworkManager.PacketContext context) {
        net.kroia.banksystem.util.BankSystemClientHooks.applyShopCounterView(view);
    }

    @Override
    protected void handleOnServer(NetworkManager.PacketContext context) { /* S2C only */ }

    @Override public @NotNull Type<? extends CustomPacketPayload> type() { return TYPE; }
}
