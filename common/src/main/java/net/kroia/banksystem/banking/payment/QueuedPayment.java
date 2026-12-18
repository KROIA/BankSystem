package net.kroia.banksystem.banking.payment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.modutilities.NbtCompat;
import net.minecraft.nbt.CompoundTag;
import org.jetbrains.annotations.Nullable;

/**
 * BS-329: a player-initiated payment waiting for the receiving account to accept it. Stored on the
 * RECEIVING account. The funds are reserved (locked) on the sender's item bank until it is accepted,
 * denied or cancelled; that logic lives in the payment service, not here.
 *
 * @param id               unique per receiving account (see {@code ServerBankAccount#allocatePaymentId})
 * @param senderAccountNr  account the funds are reserved on
 * @param itemID           item being paid
 * @param amount           fixed-point amount (x100)
 * @param createdAtMillis  epoch ms the payment was queued
 * @param sourceOrderId    id of the standing order (on the sender account) that created it, 0 = none
 */
public record QueuedPayment(long id, int senderAccountNr, ItemID itemID, long amount,
                            long createdAtMillis, long sourceOrderId) {

    public static final long NO_ORDER = 0L;

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putLong("id", id);
        tag.putInt("sender", senderAccountNr);
        CompoundTag itemTag = new CompoundTag();
        itemID.save(itemTag);
        tag.put("item", itemTag);
        tag.putLong("amount", amount);
        tag.putLong("created", createdAtMillis);
        if (sourceOrderId != NO_ORDER)
            tag.putLong("order", sourceOrderId);
        return tag;
    }

    /** @return the payment, or null if the tag is incomplete or its item no longer exists. */
    public static @Nullable QueuedPayment load(CompoundTag tag) {
        if (!tag.contains("id") || !tag.contains("sender") || !tag.contains("item") || !tag.contains("amount"))
            return null;
        ItemID item = ItemIDManager.resolveAlias(ItemID.createFromTag(NbtCompat.getCompound(tag, "item")));
        if (!item.isValid())
            return null;
        return new QueuedPayment(
                NbtCompat.getLong(tag, "id"),
                NbtCompat.getInt(tag, "sender"),
                item,
                NbtCompat.getLong(tag, "amount"),
                tag.contains("created") ? NbtCompat.getLong(tag, "created") : 0L,
                tag.contains("order") ? NbtCompat.getLong(tag, "order") : NO_ORDER);
    }
}
