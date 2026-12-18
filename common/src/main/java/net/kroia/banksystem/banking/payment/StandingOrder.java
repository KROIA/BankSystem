package net.kroia.banksystem.banking.payment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.modutilities.NbtCompat;
import net.minecraft.nbt.CompoundTag;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * BS-329: a recurring payment from the account that stores it (the sender) to {@code targetAccountNr}.
 * The order belongs to the account, not to the player who created it.
 * <p>
 * {@code nextRunTick} is relative to the master's {@code payoutTickCounter}, which restarts at 0 on
 * every server start. After load the payment service must re-base it like
 * {@code Company.renormalizeSchedulesAfterLoad}: {@code nextRunTick = baseTick + intervalTicks}
 * (use {@link #withNextRunTick}); the persisted value is only meaningful within one run.
 *
 * @param id             unique per sending account (see {@code ServerBankAccount#allocatePaymentId})
 * @param targetAccountNr receiving account
 * @param itemID         item paid on every run
 * @param amount         fixed-point amount (x100) per run
 * @param intervalTicks  ticks between runs
 * @param remainingRuns  runs left, {@link #FOREVER} (-1) = never ends
 * @param nextRunTick    tick of the next run (see above)
 * @param paused         a paused order is skipped by the tick
 * @param creator        player who created it (informational)
 * @param missedCount    runs skipped because the sender could not cover them
 */
public record StandingOrder(long id, int targetAccountNr, ItemID itemID, long amount, long intervalTicks,
                            int remainingRuns, long nextRunTick, boolean paused, UUID creator, int missedCount) {

    public static final int FOREVER = -1;

    public StandingOrder withNextRunTick(long tick) {
        return new StandingOrder(id, targetAccountNr, itemID, amount, intervalTicks, remainingRuns, tick, paused, creator, missedCount);
    }
    public StandingOrder withRemainingRuns(int runs) {
        return new StandingOrder(id, targetAccountNr, itemID, amount, intervalTicks, runs, nextRunTick, paused, creator, missedCount);
    }
    public StandingOrder withPaused(boolean paused) {
        return new StandingOrder(id, targetAccountNr, itemID, amount, intervalTicks, remainingRuns, nextRunTick, paused, creator, missedCount);
    }
    public StandingOrder withMissedCount(int missed) {
        return new StandingOrder(id, targetAccountNr, itemID, amount, intervalTicks, remainingRuns, nextRunTick, paused, creator, missed);
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putLong("id", id);
        tag.putInt("target", targetAccountNr);
        CompoundTag itemTag = new CompoundTag();
        itemID.save(itemTag);
        tag.put("item", itemTag);
        tag.putLong("amount", amount);
        tag.putLong("interval", intervalTicks);
        tag.putInt("runs", remainingRuns);
        tag.putLong("next", nextRunTick);
        if (paused)
            tag.putBoolean("paused", true);
        NbtCompat.putUUID(tag, "creator", creator);
        if (missedCount > 0)
            tag.putInt("missed", missedCount);
        return tag;
    }

    /** @return the order, or null if the tag is incomplete or its item no longer exists. */
    public static @Nullable StandingOrder load(CompoundTag tag) {
        if (!tag.contains("id") || !tag.contains("target") || !tag.contains("item")
                || !tag.contains("amount") || !tag.contains("interval") || !tag.contains("creator"))
            return null;
        ItemID item = ItemIDManager.resolveAlias(ItemID.createFromTag(NbtCompat.getCompound(tag, "item")));
        if (!item.isValid())
            return null;
        return new StandingOrder(
                NbtCompat.getLong(tag, "id"),
                NbtCompat.getInt(tag, "target"),
                item,
                NbtCompat.getLong(tag, "amount"),
                NbtCompat.getLong(tag, "interval"),
                tag.contains("runs") ? NbtCompat.getInt(tag, "runs") : FOREVER,
                tag.contains("next") ? NbtCompat.getLong(tag, "next") : 0L,
                tag.contains("paused") && NbtCompat.getBoolean(tag, "paused"),
                NbtCompat.getUUID(tag, "creator"),
                tag.contains("missed") ? NbtCompat.getInt(tag, "missed") : 0);
    }
}
