package net.kroia.banksystem.testing;

import dev.architectury.registry.menu.MenuRegistry;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.banking.card.CardSpec;
import net.kroia.banksystem.minecraft.block.BankSystemBlocks;
import net.kroia.banksystem.minecraft.component.CardRef;
import net.kroia.banksystem.minecraft.entity.custom.CardStamperBlockEntity;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.minecraft.item.custom.card.StampedCardItem;
import net.kroia.banksystem.util.BankSystemGenericRequest;
import net.kroia.modutilities.ServerPlayerUtilities;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * BS-330 C3, test only: fixture of {@code CardStamperGuiTests}. PREPARE gives the requesting player an
 * account (all rights), places a card stamper two blocks in front of them and fills its blank slot; OPEN opens the
 * menu; MOVE_OUTPUT_TO_COPY puts the output card into the copy slot; STATE reads the output card and the card spec;
 * CLEANUP removes block and account. The block part (place, open, move, read slots) runs on the server the player is on, even a slave;
 * the account part (account, spec) runs on the master, asked with the player's UUID. Answered for
 * the requesting player only, never for an untrusted slave. Registered by {@link DevBootstrap}.
 */
public class CardStamperGuiFixtureRequest extends BankSystemGenericRequest<CardStamperGuiFixtureRequest.Input, CardStamperGuiFixtureRequest.Output> {

    public static final CardStamperGuiFixtureRequest INSTANCE = new CardStamperGuiFixtureRequest();
    public static final String ACCOUNT = "B330StampAcc";
    public static final int BLANKS = 8;

    public enum Op { PREPARE, OPEN, MOVE_OUTPUT_TO_COPY, STATE, CLEANUP }

    /** {@code card}: id of the card the master part reads the spec of (the ref seen in the block, 0 = none). */
    public record Input(Op op, int card) {
        static final StreamCodec<RegistryFriendlyByteBuf, Input> CODEC = StreamCodec.of(
                (buf, i) -> {
                    ByteBufCodecs.VAR_INT.encode(buf, i.op.ordinal());
                    ByteBufCodecs.INT.encode(buf, i.card);
                },
                buf -> {
                    int ord = ByteBufCodecs.VAR_INT.decode(buf);
                    return new Input(ord >= 0 && ord < Op.values().length ? Op.values()[ord] : Op.STATE, ByteBufCodecs.INT.decode(buf));
                });
    }

    /**
     * {@code account} 0 = none. {@code outAccount}/{@code outCard}: ref of the output card (else the copy card; 0 = none).
     * {@code cards}: specs of the account; {@code specName}/{@code specUsers}/{@code specLimits} of the spec the card
     * points at ("" / -1 when it has none); {@code blanks} left in the input slot.
     */
    public record Output(int account, int outAccount, int outCard, int cards, String specName, int specUsers,
                         int specLimits, int blanks) {
        static final StreamCodec<RegistryFriendlyByteBuf, Output> CODEC = StreamCodec.of(
                (buf, o) -> {
                    ByteBufCodecs.INT.encode(buf, o.account);
                    ByteBufCodecs.INT.encode(buf, o.outAccount);
                    ByteBufCodecs.INT.encode(buf, o.outCard);
                    ByteBufCodecs.INT.encode(buf, o.cards);
                    ByteBufCodecs.STRING_UTF8.encode(buf, o.specName);
                    ByteBufCodecs.INT.encode(buf, o.specUsers);
                    ByteBufCodecs.INT.encode(buf, o.specLimits);
                    ByteBufCodecs.INT.encode(buf, o.blanks);
                },
                buf -> new Output(ByteBufCodecs.INT.decode(buf), ByteBufCodecs.INT.decode(buf), ByteBufCodecs.INT.decode(buf),
                        ByteBufCodecs.INT.decode(buf), ByteBufCodecs.STRING_UTF8.decode(buf), ByteBufCodecs.INT.decode(buf),
                        ByteBufCodecs.INT.decode(buf), ByteBufCodecs.INT.decode(buf)));
        static final Output NONE = new Output(0, 0, 0, 0, "", -1, -1, 0);
    }

    private @Nullable BlockPos stamperPos;

    @Override
    public String getRequestTypeID() {
        return CardStamperGuiFixtureRequest.class.getName();
    }

    /** The block lives on the server the player is on, so a slave handles its own part instead of routing to the master. */
    @Override
    public boolean needsRoutingToMaster() { return false; }

    @Override
    public CompletableFuture<Output> handleOnServer(Input in, ServerPlayer sender) {
        MinecraftServer server = dev.architectury.utils.GameInstance.getServer();
        if (server == null) return CompletableFuture.completedFuture(Output.NONE);
        UUID uuid = sender.getUUID();
        Output block = blockPart(in, sender);
        int ref = block.outCard();
        if (!BACKEND_INSTANCES.isSlaveServer)
            return CompletableFuture.supplyAsync(() -> merge(block, accountPart(in.op(), uuid, ref)), server);
        // slave: the account part is the master's; its answer comes back on a network thread
        CompletableFuture<Output> out = new CompletableFuture<>();
        sendRequestToMaster(uuid, new Input(in.op(), ref)).whenComplete((m, ex) ->
                out.complete(ex != null || m == null ? Output.NONE : merge(block, m)));
        return out;
    }

    @Override
    public CompletableFuture<Output> handleOnMasterServer(Input in, String slaveID, @Nullable UUID player) {
        MinecraftServer server = dev.architectury.utils.GameInstance.getServer();
        if (player == null || isFromUntrustedSlave(slaveID) || server == null)
            return CompletableFuture.completedFuture(Output.NONE);
        return CompletableFuture.supplyAsync(() -> accountPart(in.op(), player, in.card()), server);
    }

    private static Output merge(Output block, Output account) {
        return new Output(account.account(), block.outAccount(), block.outCard(), account.cards(), account.specName(),
                account.specUsers(), account.specLimits(), block.blanks());
    }

    /** Block part, on the player's server: place / open / move / read the stamper's slots. */
    private Output blockPart(Input in, ServerPlayer player) {
        if (in.op() == Op.CLEANUP) {
            clearBlock(player);
            return Output.NONE;
        }
        if (in.op() == Op.PREPARE) {
            clearBlock(player);
            BlockPos pos = player.blockPosition().relative(player.getDirection(), 2);
            player.level().setBlockAndUpdate(pos, BankSystemBlocks.CARD_STAMPER_BLOCK.get().defaultBlockState());
            stamperPos = pos;
            if (player.level().getBlockEntity(pos) instanceof CardStamperBlockEntity be)
                be.setItem(CardStamperBlockEntity.SLOT_BLANK, new ItemStack(BankSystemItems.BLANK_CARD.get(), BLANKS));
        }
        CardStamperBlockEntity be = stamperPos != null && player.level().getBlockEntity(stamperPos) instanceof CardStamperBlockEntity b ? b : null;
        if (be == null) return Output.NONE;
        if (in.op() == Op.OPEN) MenuRegistry.openExtendedMenu(player, be, buf -> buf.writeBlockPos(be.getBlockPos()));
        if (in.op() == Op.MOVE_OUTPUT_TO_COPY) {
            be.setItem(CardStamperBlockEntity.SLOT_COPY, be.getItem(CardStamperBlockEntity.SLOT_OUTPUT));
            be.setItem(CardStamperBlockEntity.SLOT_OUTPUT, ItemStack.EMPTY);
        }
        ItemStack card = !be.getItem(CardStamperBlockEntity.SLOT_OUTPUT).isEmpty()
                ? be.getItem(CardStamperBlockEntity.SLOT_OUTPUT) : be.getItem(CardStamperBlockEntity.SLOT_COPY);
        CardRef ref = StampedCardItem.getCardRef(card);
        return new Output(0, ref == null ? 0 : ref.accountNr(), ref == null ? 0 : ref.cardId(), 0, "", -1, -1,
                be.getItem(CardStamperBlockEntity.SLOT_BLANK).getCount());
    }

    /** Account part, on the master: the player's test account and the spec of card {@code cardId}. */
    private Output accountPart(Op op, UUID playerUuid, int cardId) {
        var bm = BankSystemMod.getAPI().getServerBankManager();
        if (bm == null || !(bm.getSync() instanceof ServerBankManager m) || m.getUserByUUID(playerUuid) == null)
            return Output.NONE;
        if (op == Op.CLEANUP) {
            deleteAccount(m);
            restoreAdmin(m, playerUuid);
            return Output.NONE;
        }
        if (op == Op.PREPARE) {
            deleteAccount(m);
            // runs as a plain owner; an aborted earlier run keeps its saved value
            if (savedAdmin == null) savedAdmin = m.isBanksystemAdmin(playerUuid);
            m.setBanksystemAdminMode(playerUuid, false);
            if (!(m.createBankAccount(ACCOUNT) instanceof ServerBankAccount created)) return Output.NONE;
            created.addUser(m.getUserByUUID(playerUuid), BankPermission.getAllPermissions());
        }
        if (!(m.getBankAccountByName(ACCOUNT) instanceof ServerBankAccount acc)) return Output.NONE;
        CardSpec spec = cardId == 0 ? null : acc.getCard(cardId);
        return new Output(acc.getAccountNumber(), 0, 0, acc.getCards().size(), spec == null ? "" : spec.name(),
                spec == null ? -1 : spec.users().size(), spec == null ? -1 : spec.limits().size(), 0);
    }

    /** The test player's admin flag before PREPARE (null = nothing to restore); master only. */
    private static volatile Boolean savedAdmin;

    private static void restoreAdmin(ServerBankManager m, UUID playerUuid) {
        Boolean was = savedAdmin;
        if (was == null) return;
        savedAdmin = null;
        m.setBanksystemAdminMode(playerUuid, was);
    }

    private void clearBlock(ServerPlayer player) {
        if (stamperPos != null) player.level().removeBlock(stamperPos, false);
        stamperPos = null;
    }

    private static void deleteAccount(ServerBankManager m) {
        var a = m.getBankAccountByName(ACCOUNT);
        if (a != null) m.deleteBankAccount(a.getAccountNumber());
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, Input input) { Input.CODEC.encode(buf, input); }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, Output output) { Output.CODEC.encode(buf, output); }

    @Override
    public Input decodeInput(RegistryFriendlyByteBuf buf) { return Input.CODEC.decode(buf); }

    @Override
    public Output decodeOutput(RegistryFriendlyByteBuf buf) { return Output.CODEC.decode(buf); }
}
