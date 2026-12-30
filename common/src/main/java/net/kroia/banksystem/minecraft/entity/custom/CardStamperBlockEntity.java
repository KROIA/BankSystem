package net.kroia.banksystem.minecraft.entity.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.banking.payment.PaymentResult;
import net.kroia.banksystem.banking.payment.PaymentService;
import net.kroia.banksystem.minecraft.entity.BankSystemEntities;
import net.kroia.banksystem.minecraft.item.custom.card.BlankCardItem;
import net.kroia.banksystem.minecraft.item.custom.card.StampedCardItem;
import net.kroia.banksystem.networking.BankSystemNetworking;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.banksystem.util.ItemID;
import net.minecraft.server.level.ServerPlayer;
import net.kroia.banksystem.util.BankSystemTextMessages;
import net.kroia.banksystem.util.ItemStackNbt;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Containers;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * BS-330 C3: card stamper. Three slots: blank card (input), stamped card (copy / edit source, never consumed) and
 * the output. The settings come from the client form ({@link net.kroia.banksystem.networking.entity.StampCardRequest});
 * the master creates the card ({@link PaymentService#createCard}) or links to an existing one and the block turns one
 * blank card into a stamped card. On a slave the master does the card part (CARD_STAMP).
 */
public class CardStamperBlockEntity extends BaseContainerBlockEntity {

    public static final int SLOT_BLANK = 0;
    public static final int SLOT_COPY = 1;
    public static final int SLOT_OUTPUT = 2;

    private static BankSystemModBackend.Instances BACKEND_INSTANCES;
    public static void setBackend(BankSystemModBackend.Instances backend) { BACKEND_INSTANCES = backend; }

    private static final Component TITLE = Component.translatable("container." + BankSystemMod.MOD_ID + ".card_stamper");

    private final NonNullList<ItemStack> items = NonNullList.withSize(3, ItemStack.EMPTY);

    public CardStamperBlockEntity(BlockPos pos, BlockState state) {
        super(BankSystemEntities.CARD_STAMPER_BLOCK_ENTITY.get(), pos, state);
    }

    /** True on a slave server: the card data lives on the master, so the stamper cannot work there. */
    public static boolean isSlaveSide() {
        return BACKEND_INSTANCES != null && BACKEND_INSTANCES.isSlaveServer;
    }

    /** Slave: a CARD_STAMP request is on its way; blocks a second stamp until the answer is back (transient). */
    private boolean stampPending = false;

    /**
     * Stamps one blank card. {@code cardId} 0 = a new card with {@code form}; else a physical copy of that existing
     * card (link; the copy slot just supplies the id on the client, {@code form} is ignored). The master checks the
     * rights ({@link PaymentService}); a slave asks it with {@code CARD_STAMP} and fills the output when the answer
     * comes back, using the blank only then. Refusals reach the player as a screen notice.
     */
    public void stamp(ServerPlayer player, int accountNr, int cardId, int tint, PaymentRequest.CardEdit form) {
        UUID actor = player.getUUID();
        Component refusal = precheck();
        if (refusal != null) { notice(player, refusal); return; }
        if (!isSlaveSide()) {
            int id = cardId;
            PaymentResult r;
            if (id == 0) {
                PaymentService.CardCreated c = PaymentService.createCard(actor, accountNr, form.name(), tint, form.users(),
                        form.limits(), form.periodMs(), form.onlyListed(), player.isCreative());
                r = c.result();
                id = c.cardId();
            } else {
                r = PaymentService.checkLinkCard(actor, accountNr, id, player.isCreative());
            }
            if (r != PaymentResult.OK) { notice(player, resultText(r)); return; }
            finish(accountNr, id, tint);
            return;
        }
        if (stampPending) return; // the answer of the first stamp is still on its way
        if (!net.kroia.banksystem.util.MultiServerUtils.canInteractWithBankSystem(actor)) return; // tells the player
        net.minecraft.server.MinecraftServer srv = level != null ? level.getServer() : null;
        if (srv == null) return;
        stampPending = true;
        java.util.concurrent.CompletableFuture<PaymentRequest.Output> f;
        try {
            f = BankSystemNetworking.CARD_BLOCK_REQUEST.sendRequestToMaster(actor, new PaymentRequest.Input(
                    PaymentRequest.Op.CARD_STAMP, accountNr, 0, cardId, ItemID.INVALID_ID, 0, 0, 0, player.isCreative(), "", 0, 0, form));
        } catch (RuntimeException e) {
            stampPending = false;
            notice(player, resultText(PaymentResult.FAILED));
            return;
        }
        f.whenComplete((out, ex) -> srv.execute(() -> {
            stampPending = false;
            if (ex != null || out == null) {
                if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.LOGGER != null)
                    BACKEND_INSTANCES.LOGGER.warn("[CardStamper] stamp request at " + worldPosition + " got no answer: " + ex);
                notice(player, resultText(PaymentResult.FAILED));
                return;
            }
            if (out.result() != PaymentResult.OK) { notice(player, resultText(out.result())); return; }
            // the card exists now; the block may have changed meanwhile
            Component late = isRemoved() ? Component.translatable("gui.banksystem.card_stamper.no_blank") : precheck();
            if (late != null) { notice(player, late); return; }
            finish(accountNr, (int) out.id(), tint);
        }));
    }

    /**
     * Refreshes the tint on the stamped card in the edit slot. The record's tint (CardSpec, saved by CARD_EDIT with the
     * account right) is the source for every copy; this only updates the stack's fallback value, so it needs no account right.
     */
    public void retintEditCard(int accountNr, int cardId, int tint) {
        net.kroia.banksystem.minecraft.component.CardRef ref = StampedCardItem.getCardRef(items.get(SLOT_COPY));
        if (ref == null || ref.accountNr() != accountNr || ref.cardId() != cardId) return;
        items.set(SLOT_COPY, StampedCardItem.ofCard(accountNr, cardId, tint));
        setChanged();
    }

    private @Nullable Component precheck() {
        if (!(items.get(SLOT_BLANK).getItem() instanceof BlankCardItem))
            return Component.translatable("gui.banksystem.card_stamper.no_blank");
        if (!items.get(SLOT_OUTPUT).isEmpty())
            return Component.translatable("gui.banksystem.card_stamper.output_full");
        return null;
    }

    private void finish(int accountNr, int cardId, int tint) {
        items.get(SLOT_BLANK).shrink(1);
        items.set(SLOT_OUTPUT, StampedCardItem.ofCard(accountNr, cardId, tint));
        setChanged();
        // press comes down and cuts the card out of the blank
        if (level != null) level.playSound(null, worldPosition, net.kroia.banksystem.minecraft.BankSystemSounds.CARD_STAMPER_STAMP.get(),
                net.minecraft.sounds.SoundSource.BLOCKS, 0.6f, 1.0f);
    }

    private static Component resultText(PaymentResult r) {
        return Component.literal(BankSystemTextMessages.getPaymentResultMessage(r, "", "", ""));
    }

    private static void notice(ServerPlayer player, Component msg) {
        if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.LOGGER != null) // every refusal ends here: leave a trace for test runs
            BACKEND_INSTANCES.LOGGER.warn("[CardStamper] stamp refused for " + player.getGameProfile().getName() + ": " + msg.getString()); // mc<=1.21.8
            //BACKEND_INSTANCES.LOGGER.warn("[CardStamper] stamp refused for " + player.getGameProfile().name() + ": " + msg.getString()); // mc>=1.21.9
        net.kroia.modutilities.gui.ScreenNotice.send(player, msg); // chat is hidden behind an open GUI
    }

    // -------- NBT --------
    @Override // mc<=1.21.5
    public void loadAdditional(CompoundTag tag, HolderLookup.Provider p) { super.loadAdditional(tag, p); loadState(tag, p); } // mc<=1.21.5
    //@Override // mc>=1.21.6
    //public void loadAdditional(net.minecraft.world.level.storage.ValueInput input) { super.loadAdditional(input); loadState(net.kroia.modutilities.NbtCompat.readAll(input), input.lookup()); } // mc>=1.21.6

    private void loadState(CompoundTag tag, HolderLookup.Provider p) {
        NonNullList<ItemStack> tmp = NonNullList.withSize(items.size(), ItemStack.EMPTY);
        ItemStackNbt.loadAllItems(tag, tmp, p);
        for (int i = 0; i < tmp.size(); i++) items.set(i, tmp.get(i));
    }

    @Override // mc<=1.21.5
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider p) { super.saveAdditional(tag, p); saveState(tag, p); } // mc<=1.21.5
    //@Override // mc>=1.21.6
    //protected void saveAdditional(net.minecraft.world.level.storage.ValueOutput output) { super.saveAdditional(output); CompoundTag tag = new CompoundTag(); saveState(tag, level != null ? level.registryAccess() : net.kroia.modutilities.UtilitiesPlatform.getRegistryAccess()); net.kroia.modutilities.NbtCompat.writeAll(output, tag); } // mc>=1.21.6

    private void saveState(CompoundTag tag, HolderLookup.Provider p) {
        ItemStackNbt.saveAllItems(tag, items, p);
    }

    // -------- Container --------
    @Override protected Component getDefaultName() { return TITLE; }
    @Override public Component getDisplayName() { return TITLE; }
    @Override public int getContainerSize() { return items.size(); }
    @Override public boolean isEmpty() { for (ItemStack s : items) if (!s.isEmpty()) return false; return true; }
    @Override public ItemStack getItem(int slot) { return items.get(slot); }
    @Override public ItemStack removeItem(int slot, int amount) {
        ItemStack r = ContainerHelper.removeItem(items, slot, amount);
        if (!r.isEmpty()) setChanged();
        return r;
    }
    @Override public ItemStack removeItemNoUpdate(int slot) { return ContainerHelper.takeItem(items, slot); }
    @Override public void setItem(int slot, ItemStack stack) {
        items.set(slot, stack);
        if (stack.getCount() > stack.getMaxStackSize()) stack.setCount(stack.getMaxStackSize());
        setChanged();
    }
    @Override protected NonNullList<ItemStack> getItems() { return items; }
    @Override public void setChanged() {
        super.setChanged();
        if (level == null || level.isClientSide()) return;
        BlockState s = getBlockState();
        boolean card = !items.get(SLOT_BLANK).isEmpty() || !items.get(SLOT_OUTPUT).isEmpty();
        if (s.hasProperty(net.kroia.banksystem.minecraft.block.custom.CardStamperBlock.CARD) && s.getValue(net.kroia.banksystem.minecraft.block.custom.CardStamperBlock.CARD) != card)
            level.setBlock(worldPosition, s.setValue(net.kroia.banksystem.minecraft.block.custom.CardStamperBlock.CARD, card), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
    }
    @Override protected void setItems(NonNullList<ItemStack> n) {
        for (int i = 0; i < items.size(); i++) items.set(i, i < n.size() ? n.get(i) : ItemStack.EMPTY);
    }
    @Override public boolean stillValid(Player p) {
        return level != null && level.getBlockEntity(worldPosition) == this
                && p.distanceToSqr(worldPosition.getX() + 0.5, worldPosition.getY() + 0.5, worldPosition.getZ() + 0.5) <= 64.0;
    }
    @Override public void clearContent() { items.clear(); }

    //@Override // mc>=1.21.5
    //public void preRemoveSideEffects(BlockPos pos, BlockState state) { dropContents(); } // mc>=1.21.5

    public void dropContents() {
        if (level != null) Containers.dropContents(level, worldPosition, items);
    }

    @Override
    protected AbstractContainerMenu createMenu(int id, Inventory inv) {
        return new net.kroia.banksystem.minecraft.menu.custom.CardStamperContainerMenu(id, inv, this);
    }
}
