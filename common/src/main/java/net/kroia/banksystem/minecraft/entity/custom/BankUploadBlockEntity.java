package net.kroia.banksystem.minecraft.entity.custom;

import net.kroia.banksystem.util.ItemStackNbt;
import net.kroia.modutilities.NbtCompat;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bank.BankStatus;
import net.kroia.banksystem.api.bank.IAsyncBank;
import net.kroia.banksystem.api.bankaccount.IAsyncBankAccount;
import net.kroia.banksystem.api.currency.ExternalCurrencyProvider;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.binding.BankAccountBindings;
import net.kroia.banksystem.banking.binding.BindingRow;
import net.kroia.banksystem.data.DiagnosticsDatabase;
import net.kroia.banksystem.data.TransferJournal;
import net.kroia.banksystem.minecraft.block.custom.BankUploadBlock;
import net.kroia.banksystem.minecraft.entity.BankSystemEntities;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.minecraft.menu.custom.BankUploadContainerMenu;
import net.kroia.banksystem.networking.entity.SyncBankUploadDataPacket;
import net.kroia.banksystem.networking.entity.UpdateBankUploadBlockEntityPacket;
import net.kroia.banksystem.util.BankBlockTransfer;
import net.kroia.banksystem.util.ContainerItemInsertion;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.VolatileItemComponents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.Containers;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public class BankUploadBlockEntity extends BaseContainerBlockEntity implements MenuProvider {

    // Single-instance project convention; set once during mod initialization
    private static BankSystemModBackend.Instances BACKEND_INSTANCES;
    private class ControlledContainer extends SimpleContainer {
        public ControlledContainer(int size) {
            super(size);
        }

        @Override
        public void setChanged() {
            super.setChanged();
            inventoryContentChanged();
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            super.setItem(slot, stack);
            setChanged();
        }
    }

    private static final Component TITLE =
            Component.translatable("container." + BankSystemMod.MOD_ID + ".bank_upload_block");

    private final SimpleContainer inventory = new ControlledContainer(27); // 27 slots like a chest
    private boolean sendingEnabled = false;
    private boolean dropIfNotBankable = false;
    private int bankAccountNumber = 0; // target account for uploaded items (NBT "BankAccountNumber")

    private UUID playerOwner = null;

    private int tickCounter = 0;

    public static void setBackend(BankSystemModBackend.Instances backend) {
        BankUploadBlockEntity.BACKEND_INSTANCES = backend;
    }


    public BankUploadBlockEntity(BlockPos pos, BlockState state) {
        super(BankSystemEntities.BANK_UPLOAD_BLOCK_ENTITY.get(), pos, state);
    }

    public Container getInventory() {
        return inventory;
    }
    public int getBankAccountNumber() {
        return bankAccountNumber;
    }

    public void update()
    {
        sendInventoryToBank();
    }

    // The tick method
    public static <T extends BlockEntity> void tick(Level level, BlockPos blockPos, BlockState blockState, T t) {
        if(t instanceof BankUploadBlockEntity blockEntity)
        {
            if (!level.isClientSide()) { // Ensure this only runs on the server
                blockEntity.tickCounter++;

                int targetTickCount = BACKEND_INSTANCES.SERVER_SETTINGS.BANK.BANK_UPLOAD_BLOCK_UPDATE_TICK_INTERVAL.get();
                if (blockEntity.tickCounter >= targetTickCount) {
                    blockEntity.tickCounter = 0;
                    blockEntity.update();
                }
            }
        }
    }
    @Override
    public void setRemoved() {
        super.setRemoved();
        this.inventory.stopOpen(null);
    }

    @Override // mc<=1.21.5
    public void loadAdditional(CompoundTag tag, HolderLookup.Provider pRegistries) { super.loadAdditional(tag, pRegistries); loadState(tag, pRegistries); } // mc<=1.21.5
    //@Override // mc>=1.21.6
    //public void loadAdditional(net.minecraft.world.level.storage.ValueInput input) { super.loadAdditional(input); loadState(net.kroia.modutilities.NbtCompat.readAll(input), input.lookup()); } // mc>=1.21.6

    /** Version-neutral load of this block entity's data (called from loadAdditional). */
    private void loadState(CompoundTag tag, HolderLookup.Provider pRegistries) {
        ItemStackNbt.fromTag(inventory, NbtCompat.getList(tag, "Items", 10), pRegistries);
        sendingEnabled = NbtCompat.getBoolean(tag, "SendingEnabled");
        dropIfNotBankable = NbtCompat.getBoolean(tag, "DropIfNotBankable");
        if(tag.contains("BankAccountNumber"))
        {
            bankAccountNumber = NbtCompat.getInt(tag, "BankAccountNumber");
        }
        else
            bankAccountNumber = 0;
        playerOwner = null;
        if(tag.contains("PlayerOwner"))
        {
            playerOwner = NbtCompat.getUUID(tag, "PlayerOwner");
        }
    }

    @Override // mc<=1.21.5
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider pRegistries) { super.saveAdditional(tag, pRegistries); saveState(tag, pRegistries); } // mc<=1.21.5
    //@Override // mc>=1.21.6
    //protected void saveAdditional(net.minecraft.world.level.storage.ValueOutput output) { super.saveAdditional(output); CompoundTag tag = new CompoundTag(); saveState(tag, level != null ? level.registryAccess() : net.kroia.modutilities.UtilitiesPlatform.getRegistryAccess()); net.kroia.modutilities.NbtCompat.writeAll(output, tag); } // mc>=1.21.6

    /** Version-neutral save of this block entity's data (called from saveAdditional). */
    private void saveState(CompoundTag tag, HolderLookup.Provider pRegistries) {
        tag.put("Items", ItemStackNbt.createTag(inventory, pRegistries));
        tag.putBoolean("SendingEnabled", sendingEnabled);
        tag.putBoolean("DropIfNotBankable", dropIfNotBankable);
        tag.putInt("BankAccountNumber", bankAccountNumber);
        if(playerOwner != null)
        {
            NbtCompat.putUUID(tag, "PlayerOwner", playerOwner);
        }
    }

    @Override
    protected Component getDefaultName() {
        return Component.translatable("container.banksystem.bank_upload");
    }



    @Override
    protected AbstractContainerMenu createMenu(int containerId, Inventory inventory) {
        return createMenu(containerId, inventory, null);
    }

    @Override
    public int getContainerSize() {
        return inventory.getContainerSize();
    }

    @Override
    public boolean isEmpty() {
        return inventory.isEmpty();
    }

    @Override
    public ItemStack getItem(int slot) {
        return inventory.getItem(slot);
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        return inventory.removeItem(slot, amount);
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        return inventory.removeItemNoUpdate(slot);
    }



    @Override
    public void setItem(int slot, ItemStack stack) {
        inventory.setItem(slot, stack);
    }

    @Override
    protected NonNullList<ItemStack> getItems() {
        return inventory.getItems();
    }

    @Override
    protected void setItems(NonNullList<ItemStack> items) {
        for(int i = 0; i < inventory.getContainerSize(); i++)
        {
            if(i < items.size())
                inventory.setItem(i, items.get(i));
            else
                inventory.setItem(i, ItemStack.EMPTY);
        }
    }

    @Override
    public boolean stillValid(Player player) {
        return inventory.stillValid(player);
    }

    @Override
    public void clearContent() {
        inventory.clearContent();
    }

    private void inventoryContentChanged()
    {
        /*if(this.sendingEnabled)
        {
            sendInventoryToBank();
        }*/
    }

    //@Override // mc>=1.21.5
    //public void preRemoveSideEffects(BlockPos pos, BlockState state) { dropContents(); } // mc>=1.21.5

    public void dropContents() {
        Containers.dropContents(this.getLevel(), this.getBlockPos(), this.inventory);
    }
    public void dropItem(ItemStack stack) {
        Containers.dropItemStack(Objects.requireNonNull(this.getLevel()), this.getBlockPos().getX(), this.getBlockPos().getY(), this.getBlockPos().getZ(), stack);
    }

    /** Issue #82: puts back a stack whose deposit failed (see {@link BankBlockTransfer#restore}). */
    private void restore(int slot, ItemStack stack) {
        restore(slot, stack, null, null);
    }

    /** @param journal Task #124: the failed deposit's journal ref; RETURNED is written once the stack is back */
    private void restore(int slot, ItemStack stack, @Nullable TransferJournal.Ref journal, @Nullable BankStatus status) {
        BankBlockTransfer.restore(this, inventory, slot, stack, journal, status);
    }

    /** Placement part of {@link #restore}, public as a test seam. @return what did not fit (to drop). */
    public static ItemStack restoreInto(Container container, int slot, ItemStack stack) {
        return BankBlockTransfer.restoreInto(container, slot, stack);
    }

    public void redstoneSignalChanged(boolean isPowered) {
        this.sendingEnabled = isPowered;
        if (level == null) return;
        BlockState blockState = level.getBlockState(worldPosition);
        if (blockState.getBlock() instanceof BankUploadBlock) {
            level.setBlock(worldPosition, blockState.setValue(BankUploadBlock.SENDING_STATE, (this.sendingEnabled?BankUploadBlock.SendingState.SENDING:BankUploadBlock.SendingState.NOT_SENDING)), 3);
        }
        if(this.sendingEnabled)
        {
            this.tickCounter = BACKEND_INSTANCES.SERVER_SETTINGS.BANK.BANK_UPLOAD_BLOCK_UPDATE_TICK_INTERVAL.get();
        }
        /*if(this.sendingEnabled) {
            sendInventoryToBank();
        }*/
    }

    private void setPlayerOwner(UUID playerOwner) {
        this.playerOwner = playerOwner;
        if(this.playerOwner != null)
        {
            if(level != null)
            {
                BlockState blockState = level.getBlockState(worldPosition);
                if (blockState.getBlock() instanceof BankUploadBlock) {
                    level.setBlock(worldPosition, blockState.setValue(BankUploadBlock.CONNECTION_STATE, BankUploadBlock.ConnectionState.CONNECTED), 3);
                }
                if(this.sendingEnabled)
                {
                    this.tickCounter = BACKEND_INSTANCES.SERVER_SETTINGS.BANK.BANK_UPLOAD_BLOCK_UPDATE_TICK_INTERVAL.get();
                }
            }
        }
        else
        {
            if(level != null)
            {
                BlockState blockState = level.getBlockState(worldPosition);
                if (blockState.getBlock() instanceof BankUploadBlock) {
                    level.setBlock(worldPosition, blockState.setValue(BankUploadBlock.CONNECTION_STATE, BankUploadBlock.ConnectionState.NOT_CONNECTED), 3);
                }
            }
        }
    }
    public UUID getPlayerOwner() {
        return playerOwner;
    }

    public boolean isSendingEnabled() {
        return sendingEnabled;
    }
    public boolean doesDropIfNotBankable() {
        return dropIfNotBankable;
    }

    private void sendInventoryToBank()
    {
        if(!this.sendingEnabled)
            return;
        if(playerOwner == null || !hasItemsInInventory())
            return;
        BankBlockTransfer.checkAccount(playerOwner, bankAccountNumber, BankPermission.DEPOSIT).thenAccept(access -> {
            if(access.account() == null)
                return; // no such account, or the owner may not deposit
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                BankBlockTransfer.depositSlot(depositSite, access.account(), inventory, i);
            }
            setChanged();
        });
    }

    /** What the shared deposit core does with a stack that is not bankable or whose deposit was refused. */
    private final BankBlockTransfer.DepositSite depositSite = new BankBlockTransfer.DepositSite() {
        @Override public BlockEntity blockEntity() { return BankUploadBlockEntity.this; }
        @Override public @Nullable UUID owner() { return playerOwner; }
        @Override public int accountNumber() { return bankAccountNumber; }
        @Override public String noteName() { return "upload block"; }
        @Override public String journalName() { return "upload_block"; }
        @Override public String logTag() { return "BankUploadBlockEntity"; }
        @Override public void changed() { setChanged(); }

        @Override
        public void unbankable(int slot, ItemStack stack) {
            if(dropIfNotBankable){
                dropItem(stack);
                inventory.setItem(slot, ItemStack.EMPTY);
            }
            // Skip in both cases — a dropped stack must never fall through to the deposit (it would be dropped AND credited).
        }

        @Override
        public void failedNoBank(int slot, ItemStack stack) {
            if(dropIfNotBankable){
                dropItem(stack);
            } else {
                BankUploadBlockEntity.this.restore(slot, stack); // Restore item on failure
            }
        }

        @Override
        public void restore(int slot, ItemStack stack, @Nullable TransferJournal.Ref journal, @Nullable BankStatus status) {
            BankUploadBlockEntity.this.restore(slot, stack, journal, status);
        }
    };

    boolean hasItemsInInventory()
    {
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if(!stack.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    public MenuProvider getMenuProvider() {
        return this;
    }

    @Override
    public Component getDisplayName() {
        return TITLE;
    }

    @Override
    public AbstractContainerMenu createMenu(int pContainerId, Inventory pPlayerInventory, Player pPlayer) {
        return new BankUploadContainerMenu(pContainerId, pPlayerInventory, this);
    }

    public void handlePacket(ServerPlayer sender, UpdateBankUploadBlockEntityPacket packet)
    {
        UUID playerOwner = getPlayerOwner();
        boolean sendUpdate = false;
        if(playerOwner == null || playerOwner.equals(sender.getUUID())) {
            dropIfNotBankable = packet.isDropIfNotBankable();
            bankAccountNumber = packet.getBankAccountNumber();
            setPlayerOwner(packet.isOwned() ? sender.getUUID() : null);
            sendUpdate = true;
        }
       /* if(sendingEnabled && getPlayerOwner() != null)
        {
            sendInventoryToBank();
        }*/


        setChanged();
        if(sendUpdate)
        {
            SyncBankUploadDataPacket.sendPacket(sender, this);
        }
    }
}
