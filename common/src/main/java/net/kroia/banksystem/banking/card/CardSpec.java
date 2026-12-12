package net.kroia.banksystem.banking.card;

import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.modutilities.NbtCompat;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * BS-330: settings and usage of one credit card, stored in the owning account
 * ({@code ServerBankAccount#getCards}). Physical cards point at it with {@code (accountNr, cardId)};
 * copies and linked cards share the spec, so they share the limits and the used counters.
 * <p>
 * The spec holds no rights: at every charge the payment service checks that the paying player is
 * listed in {@link #users}, is a member with WITHDRAW, that the card is {@link #enabled} and that
 * the account is not frozen. Amounts are fixed-point (x100).
 *
 * @param cardId      unique per account (see {@code ServerBankAccount#allocateCardId})
 * @param name        label chosen at stamp time
 * @param tint        default card color 0xRRGGBB (the stamped item carries its own tint)
 * @param enabled     false = card refused everywhere (lost / stolen)
 * @param users       players allowed to pay with the card
 * @param limits      per-item limit and used counter; an item without an entry cannot be charged unless {@code onlyListed} is false
 * @param periodMs    reset period in real time, {@link #PERIOD_NEVER} = never
 * @param anchorMs    start of the period grid (stamp time, epoch ms); resets happen at {@code anchor + n * period}
 * @param lastResetMs start of the period in which {@code used} was last zeroed (epoch ms)
 * @param creator     player who stamped the card (informational)
 * @param onlyListed  true = only items in {@code limits} can be charged; false = every other item of the account
 *                    can be charged too, without a limit and without a used counter
 */
public record CardSpec(int cardId, String name, int tint, boolean enabled, List<UUID> users, List<ItemLimit> limits,
                       long periodMs, long anchorMs, long lastResetMs, UUID creator, boolean onlyListed) {

    public static final long PERIOD_NEVER = 0L;
    public static final long PERIOD_HOUR = 3_600_000L;
    public static final long PERIOD_DAY = 24 * PERIOD_HOUR;
    public static final long PERIOD_WEEK = 7 * PERIOD_DAY;
    public static final long PERIOD_MONTH = 30 * PERIOD_DAY;

    /** @param limit fixed-point (x100) maximum per period; @param used fixed-point amount already charged this period */
    public record ItemLimit(ItemID itemID, long limit, long used) {}

    public CardSpec {
        users = List.copyOf(users);
        limits = List.copyOf(limits);
    }

    /** New spec stamped at {@code nowMs}: enabled, nothing used. */
    public static CardSpec create(int cardId, String name, int tint, List<UUID> users, List<ItemLimit> limits,
                                  long periodMs, long nowMs, UUID creator, boolean onlyListed) {
        return new CardSpec(cardId, name, tint, true, users, limits, periodMs, nowMs, nowMs, creator, onlyListed);
    }

    /** Like above with {@code onlyListed} true (the default of a new card). */
    public static CardSpec create(int cardId, String name, int tint, List<UUID> users, List<ItemLimit> limits,
                                  long periodMs, long nowMs, UUID creator) {
        return create(cardId, name, tint, users, limits, periodMs, nowMs, creator, true);
    }

    public CardSpec withName(String n) { return new CardSpec(cardId, n, tint, enabled, users, limits, periodMs, anchorMs, lastResetMs, creator, onlyListed); }
    public CardSpec withTint(int t) { return new CardSpec(cardId, name, t, enabled, users, limits, periodMs, anchorMs, lastResetMs, creator, onlyListed); }
    public CardSpec withEnabled(boolean e) { return new CardSpec(cardId, name, tint, e, users, limits, periodMs, anchorMs, lastResetMs, creator, onlyListed); }
    public CardSpec withOnlyListed(boolean o) { return new CardSpec(cardId, name, tint, enabled, users, limits, periodMs, anchorMs, lastResetMs, creator, o); }
    public CardSpec withUsers(List<UUID> u) { return new CardSpec(cardId, name, tint, enabled, u, limits, periodMs, anchorMs, lastResetMs, creator, onlyListed); }
    public CardSpec withLimits(List<ItemLimit> l) { return new CardSpec(cardId, name, tint, enabled, users, l, periodMs, anchorMs, lastResetMs, creator, onlyListed); }
    /** Changes the period; the anchor stays, so the reset grid is only re-spaced. */
    public CardSpec withPeriod(long p) { return new CardSpec(cardId, name, tint, enabled, users, limits, p, anchorMs, lastResetMs, creator, onlyListed); }

    public boolean isUser(UUID player) { return users.contains(player); }

    public @Nullable ItemLimit getLimit(ItemID item) {
        for (ItemLimit l : limits)
            if (l.itemID().equals(item)) return l;
        return null;
    }

    /** Copy with the used counter of {@code item} set (entry must exist, else unchanged). */
    public CardSpec withUsed(ItemID item, long used) {
        List<ItemLimit> out = new ArrayList<>(limits.size());
        for (ItemLimit l : limits)
            out.add(l.itemID().equals(item) ? new ItemLimit(l.itemID(), l.limit(), used) : l);
        return withLimits(out);
    }

    /** Start (epoch ms) of the period that contains {@code nowMs}; {@link #anchorMs} for {@link #PERIOD_NEVER}. */
    public long currentPeriodStart(long nowMs) {
        if (periodMs <= 0 || nowMs <= anchorMs) return anchorMs;
        return anchorMs + ((nowMs - anchorMs) / periodMs) * periodMs;
    }

    /** Epoch ms of the next reset, or -1 if the card never resets. */
    public long nextResetMs(long nowMs) {
        return periodMs <= 0 ? -1L : currentPeriodStart(nowMs) + periodMs;
    }

    /** Zeroes all used counters if a period boundary passed since the last reset; otherwise returns {@code this}. */
    public CardSpec resetIfDue(long nowMs) {
        long start = currentPeriodStart(nowMs);
        if (periodMs <= 0 || start <= lastResetMs) return this;
        List<ItemLimit> out = new ArrayList<>(limits.size());
        for (ItemLimit l : limits) out.add(new ItemLimit(l.itemID(), l.limit(), 0L));
        return new CardSpec(cardId, name, tint, enabled, users, out, periodMs, anchorMs, start, creator, onlyListed);
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("id", cardId);
        tag.putString("name", name);
        tag.putInt("tint", tint);
        if (!enabled)
            tag.putBoolean("disabled", true);
        ListTag userList = new ListTag();
        for (UUID u : users) {
            CompoundTag ut = new CompoundTag();
            NbtCompat.putUUID(ut, "u", u);
            userList.add(ut);
        }
        tag.put("users", userList);
        ListTag limitList = new ListTag();
        for (ItemLimit l : limits) {
            CompoundTag lt = new CompoundTag();
            CompoundTag itemTag = new CompoundTag();
            l.itemID().save(itemTag);
            lt.put("item", itemTag);
            lt.putLong("limit", l.limit());
            if (l.used() != 0)
                lt.putLong("used", l.used());
            limitList.add(lt);
        }
        tag.put("limits", limitList);
        tag.putLong("period", periodMs);
        tag.putLong("anchor", anchorMs);
        tag.putLong("lastReset", lastResetMs);
        NbtCompat.putUUID(tag, "creator", creator);
        tag.putBoolean("onlyListed", onlyListed);
        return tag;
    }

    /** @return the spec, or null if the tag is incomplete. Limits of items that no longer exist are dropped. */
    public static @Nullable CardSpec load(CompoundTag tag) {
        if (!tag.contains("id") || !tag.contains("anchor") || !tag.contains("creator"))
            return null;
        List<UUID> users = new ArrayList<>();
        if (tag.contains("users")) {
            ListTag list = NbtCompat.getList(tag, "users", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++)
                users.add(NbtCompat.getUUID(NbtCompat.getCompound(list, i), "u"));
        }
        List<ItemLimit> limits = new ArrayList<>();
        if (tag.contains("limits")) {
            ListTag list = NbtCompat.getList(tag, "limits", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                CompoundTag lt = NbtCompat.getCompound(list, i);
                if (!lt.contains("item") || !lt.contains("limit")) continue;
                ItemID item = ItemIDManager.resolveAlias(ItemID.createFromTag(NbtCompat.getCompound(lt, "item")));
                if (!item.isValid()) continue;
                limits.add(new ItemLimit(item, NbtCompat.getLong(lt, "limit"), lt.contains("used") ? NbtCompat.getLong(lt, "used") : 0L));
            }
        }
        long anchor = NbtCompat.getLong(tag, "anchor");
        return new CardSpec(
                NbtCompat.getInt(tag, "id"),
                tag.contains("name") ? NbtCompat.getString(tag, "name") : "",
                tag.contains("tint") ? NbtCompat.getInt(tag, "tint") : 0xFFFFFF,
                !(tag.contains("disabled") && NbtCompat.getBoolean(tag, "disabled")),
                users, limits,
                tag.contains("period") ? NbtCompat.getLong(tag, "period") : PERIOD_NEVER,
                anchor,
                tag.contains("lastReset") ? NbtCompat.getLong(tag, "lastReset") : anchor,
                NbtCompat.getUUID(tag, "creator"),
                !tag.contains("onlyListed") || NbtCompat.getBoolean(tag, "onlyListed")); // missing = old card = listed only
    }
}
