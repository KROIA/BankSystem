package net.kroia.banksystem.util;

import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/** A window onto {@code size} slots of another container, starting at {@code offset}. Reads and writes go to the base container. */
public final class ContainerSlice implements Container {
    private final Container base;
    private final int offset;
    private final int size;

    public ContainerSlice(Container base, int offset, int size) {
        this.base = base;
        this.offset = offset;
        this.size = size;
    }

    @Override public int getContainerSize() { return size; }
    @Override public boolean isEmpty() {
        for (int i = 0; i < size; i++)
            if (!getItem(i).isEmpty()) return false;
        return true;
    }
    @Override public ItemStack getItem(int slot) { return base.getItem(offset + slot); }
    @Override public ItemStack removeItem(int slot, int amount) { return base.removeItem(offset + slot, amount); }
    @Override public ItemStack removeItemNoUpdate(int slot) { return base.removeItemNoUpdate(offset + slot); }
    @Override public void setItem(int slot, ItemStack stack) { base.setItem(offset + slot, stack); }
    @Override public void setChanged() { base.setChanged(); }
    @Override public boolean stillValid(Player player) { return base.stillValid(player); }
    @Override public void clearContent() {
        for (int i = 0; i < size; i++)
            base.setItem(offset + i, ItemStack.EMPTY);
    }
}
