package net.kroia.banksystem.minecraft.menu.custom;

import net.kroia.banksystem.minecraft.entity.custom.CardStamperBlockEntity;
import net.kroia.banksystem.minecraft.item.custom.card.BlankCardItem;
import net.kroia.banksystem.minecraft.menu.BankSystemMenus;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/** BS-330 C3: card stamper menu. Slots 0 = blank card, 1 = stamped card (copy / edit), 2 = output; then inventory + hotbar. */
public class CardStamperContainerMenu extends AbstractContainerMenu {

    private final CardStamperBlockEntity blockEntity;

    public CardStamperContainerMenu(int id, Inventory playerInv, FriendlyByteBuf buf) {
        this(id, playerInv, (CardStamperBlockEntity) playerInv.player.level().getBlockEntity(buf.readBlockPos()));
    }

    public CardStamperContainerMenu(int id, Inventory playerInv, CardStamperBlockEntity be) {
        super(BankSystemMenus.CARD_STAMPER_CONTAINER_MENU.get(), id);
        this.blockEntity = be;
        net.minecraft.world.Container c = be != null ? be : new SimpleContainer(3);
        addSlot(new Slot(c, CardStamperBlockEntity.SLOT_BLANK, 17, 18) {
            @Override public boolean mayPlace(ItemStack stack) { return stack.getItem() instanceof BlankCardItem; }
        });
        addSlot(new Slot(c, CardStamperBlockEntity.SLOT_COPY, 17, 50) {
            @Override public boolean mayPlace(ItemStack stack) {
                return stack.is(net.kroia.banksystem.minecraft.item.BankSystemItems.STAMPED_CARD.get());
            }
        });
        addSlot(new Slot(c, CardStamperBlockEntity.SLOT_OUTPUT, 143, 34) {
            @Override public boolean mayPlace(ItemStack stack) { return false; }
        });
        for (int row = 0; row < 3; row++)
            for (int col = 0; col < 9; col++)
                addSlot(new Slot(playerInv, 9 + col + row * 9, 8 + col * 18, 84 + row * 18));
        for (int col = 0; col < 9; col++)
            addSlot(new Slot(playerInv, col, 8 + col * 18, 142));
    }

    public CardStamperBlockEntity getBlockEntity() { return blockEntity; }
    public BlockPos getBlockPos() { return blockEntity != null ? blockEntity.getBlockPos() : BlockPos.ZERO; }

    @Override
    public boolean stillValid(Player player) {
        return blockEntity != null && blockEntity.stillValid(player);
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        Slot slot = this.slots.get(index);
        if (!slot.hasItem()) return ItemStack.EMPTY;
        ItemStack src = slot.getItem();
        ItemStack copy = src.copy();
        final int INV_START = 3, INV_END = 3 + 36;
        if (index < INV_START) {
            if (!moveItemStackTo(src, INV_START, INV_END, true)) return ItemStack.EMPTY;
        } else if (!moveItemStackTo(src, 0, 2, false)) { // into blank / copy slot, whichever accepts the item
            return ItemStack.EMPTY;
        }
        if (src.isEmpty()) slot.set(ItemStack.EMPTY); else slot.setChanged();
        return copy;
    }
}
