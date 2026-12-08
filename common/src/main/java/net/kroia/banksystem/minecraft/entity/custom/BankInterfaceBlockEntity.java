package net.kroia.banksystem.minecraft.entity.custom;

import net.kroia.banksystem.integration.computercraft.BankInterfaceHost;
import net.kroia.banksystem.integration.computercraft.BankInterfaceLogic;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceRight;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettings;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettingsHolder;
import net.kroia.banksystem.minecraft.entity.BankSystemEntities;
import net.kroia.banksystem.util.ContainerSlice;
import net.kroia.banksystem.util.ItemStackNbt;
import net.kroia.modutilities.NbtCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.Containers;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * The Bank Interface block: stores its owner (the player who placed it), the owner's settings (which accounts and rights
 * the scripts get, default none; edited in the screen that right-click opens) and two 27-slot item buffers. The Lua API
 * ({@link BankInterfaceLogic}) is reached through the CC: Tweaked peripheral, which the loader glue registers only when
 * CC is installed.
 * <p>
 * As a {@link WorldlyContainer}, hoppers and pipes may only insert into the input slots (0-26) and only extract from the
 * output slots (27-53), from every side.
 */
public class BankInterfaceBlockEntity extends BlockEntity implements WorldlyContainer, BankInterfaceHost, InterfaceSettingsHolder {

    public static final int BUFFER_SIZE = 27;
    public static final int INPUT_START = 0;
    public static final int OUTPUT_START = BUFFER_SIZE;

    private final SimpleContainer buffers = new SimpleContainer(2 * BUFFER_SIZE) { // 26.x has no container listeners
        @Override
        public void setChanged() {
            super.setChanged();
            BankInterfaceBlockEntity.this.setChanged();
        }
    };
    private final ContainerSlice input = new ContainerSlice(buffers, INPUT_START, BUFFER_SIZE);
    private final ContainerSlice output = new ContainerSlice(buffers, OUTPUT_START, BUFFER_SIZE);
    private final BankInterfaceLogic logic = new BankInterfaceLogic(this);
    private @Nullable UUID owner = null;
    private InterfaceSettings settings = new InterfaceSettings();

    public BankInterfaceBlockEntity(BlockPos pos, BlockState state) {
        super(BankSystemEntities.BANK_INTERFACE_BLOCK_ENTITY.get(), pos, state);
    }

    public BankInterfaceLogic getLogic() {
        return logic;
    }

    // ---------------------------------------------------------------- BankInterfaceHost

    @Override public BlockEntity blockEntity() { return this; }
    @Override public @Nullable UUID owner() { return owner; }
    @Override public net.minecraft.world.Container input() { return input; }
    @Override public net.minecraft.world.Container output() { return output; }

    // ---------------------------------------------------------------- InterfaceSettingsHolder

    @Override public InterfaceSettings settings() { return settings; }
    @Override public void setSettings(InterfaceSettings settings) { this.settings = settings; setChanged(); }
    @Override public List<InterfaceRight> offeredRights() { return List.of(InterfaceRight.DEPOSIT, InterfaceRight.WITHDRAW, InterfaceRight.TRANSFER); }
    @Override public net.minecraft.network.chat.Component settingsTitle() { return net.minecraft.network.chat.Component.translatable("gui.banksystem.interface_settings.title.bank_interface"); }

    /** Set when the block is placed: the placing player, or null (a machine, /setblock) which leaves the block without an owner. */
    public void setOwner(@Nullable UUID owner) {
        this.owner = owner;
        setChanged();
    }

    //@Override // mc>=1.21.5
    //public void preRemoveSideEffects(BlockPos pos, BlockState state) { dropContents(); } // mc>=1.21.5

    public void dropContents() {
        Containers.dropContents(this.getLevel(), this.getBlockPos(), this.buffers);
    }

    // ---------------------------------------------------------------- persistence

    @Override // mc<=1.21.5
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider pRegistries) { super.loadAdditional(tag, pRegistries); loadState(tag, pRegistries); } // mc<=1.21.5
    //@Override // mc>=1.21.6
    //protected void loadAdditional(net.minecraft.world.level.storage.ValueInput input) { super.loadAdditional(input); loadState(net.kroia.modutilities.NbtCompat.readAll(input), input.lookup()); } // mc>=1.21.6

    private void loadState(CompoundTag tag, HolderLookup.Provider pRegistries) {
        ItemStackNbt.fromTag(buffers, NbtCompat.getList(tag, "Items", 10), pRegistries);
        owner = tag.contains("Owner") ? NbtCompat.getUUID(tag, "Owner") : null;
        settings = tag.contains("Settings") ? InterfaceSettings.load(NbtCompat.getCompound(tag, "Settings")) : new InterfaceSettings();
    }

    @Override // mc<=1.21.5
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider pRegistries) { super.saveAdditional(tag, pRegistries); saveState(tag, pRegistries); } // mc<=1.21.5
    //@Override // mc>=1.21.6
    //protected void saveAdditional(net.minecraft.world.level.storage.ValueOutput output) { super.saveAdditional(output); CompoundTag tag = new CompoundTag(); saveState(tag, level != null ? level.registryAccess() : net.kroia.modutilities.UtilitiesPlatform.getRegistryAccess()); net.kroia.modutilities.NbtCompat.writeAll(output, tag); } // mc>=1.21.6

    private void saveState(CompoundTag tag, HolderLookup.Provider pRegistries) {
        tag.put("Items", ItemStackNbt.createTag(buffers, pRegistries));
        if (owner != null)
            NbtCompat.putUUID(tag, "Owner", owner);
        tag.put("Settings", settings.save());
    }

    // ---------------------------------------------------------------- WorldlyContainer: input slots take, output slots give, every side

    private static final int[] ALL_SLOTS = new int[2 * BUFFER_SIZE];
    static {
        for (int i = 0; i < ALL_SLOTS.length; i++)
            ALL_SLOTS[i] = i;
    }

    @Override
    public int @NotNull [] getSlotsForFace(@NotNull Direction side) {
        return ALL_SLOTS;
    }

    @Override
    public boolean canPlaceItemThroughFace(int slot, @NotNull ItemStack stack, @Nullable Direction side) {
        return isInputSlot(slot);
    }

    @Override
    public boolean canTakeItemThroughFace(int slot, @NotNull ItemStack stack, @NotNull Direction side) {
        return !isInputSlot(slot);
    }

    public static boolean isInputSlot(int slot) {
        return slot >= INPUT_START && slot < INPUT_START + BUFFER_SIZE;
    }

    @Override public boolean canPlaceItem(int slot, @NotNull ItemStack stack) { return isInputSlot(slot); }
    @Override public int getContainerSize() { return buffers.getContainerSize(); }
    @Override public boolean isEmpty() { return buffers.isEmpty(); }
    @Override public @NotNull ItemStack getItem(int slot) { return buffers.getItem(slot); }
    @Override public @NotNull ItemStack removeItem(int slot, int amount) { return buffers.removeItem(slot, amount); }
    @Override public @NotNull ItemStack removeItemNoUpdate(int slot) { return buffers.removeItemNoUpdate(slot); }
    @Override public void setItem(int slot, @NotNull ItemStack stack) { buffers.setItem(slot, stack); }
    @Override public boolean stillValid(@NotNull Player player) { return false; } // no container GUI
    @Override public void clearContent() { buffers.clearContent(); }
}
