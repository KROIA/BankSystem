package net.kroia.banksystem.integration.computercraft.settings;

import net.kroia.banksystem.integration.computercraft.LuaFailure;
import net.kroia.modutilities.NbtCompat;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.FriendlyByteBuf;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * What the scripts of a computer block may do: per bank account a set of {@link InterfaceRight}s (empty or absent = the
 * account is not exposed), plus named number limits. The script's rights are the owner's rights intersected with this,
 * checked on every call with {@link #check}. A new block has an empty settings object, so it exposes nothing.
 */
public final class InterfaceSettings {

    private static final int MAX_ENTRIES = 1024;

    private final Map<Integer, EnumSet<InterfaceRight>> rights = new TreeMap<>();
    private final Map<String, Long> limits = new LinkedHashMap<>();

    // ---------------------------------------------------------------- refusal texts (shared with the Market Interface)

    public static String notExposedText(int account) {
        return "account " + account + " is not exposed by this block";
    }

    public static String notAllowedText(InterfaceRight right, int account) {
        return "this block does not allow " + right.key() + " on account " + account;
    }

    // ---------------------------------------------------------------- access

    public synchronized boolean isExposed(int account) {
        EnumSet<InterfaceRight> set = rights.get(account);
        return set != null && !set.isEmpty();
    }

    public synchronized boolean allows(int account, InterfaceRight right) {
        EnumSet<InterfaceRight> set = rights.get(account);
        return set != null && !set.isEmpty() && (right == InterfaceRight.READ || set.contains(right));
    }

    /** Throws the refusal for a script call on {@code account} needing {@code right}: not exposed, or right not given. */
    public void check(int account, InterfaceRight right) {
        if (!isExposed(account))
            throw new LuaFailure(notExposedText(account));
        if (!allows(account, right))
            throw new LuaFailure(notAllowedText(right, account));
    }

    public synchronized Set<Integer> exposedAccounts() {
        Set<Integer> out = new java.util.LinkedHashSet<>();
        for (Map.Entry<Integer, EnumSet<InterfaceRight>> e : rights.entrySet())
            if (!e.getValue().isEmpty())
                out.add(e.getKey());
        return out;
    }

    /** The rights of an account (a copy; READ is included when it is exposed). */
    public synchronized EnumSet<InterfaceRight> rightsOf(int account) {
        EnumSet<InterfaceRight> set = rights.get(account);
        return set == null ? EnumSet.noneOf(InterfaceRight.class) : EnumSet.copyOf(set);
    }

    /** Sets the rights of an account; an empty set removes it, any other set gets READ added. */
    public synchronized void set(int account, java.util.Collection<InterfaceRight> newRights) {
        EnumSet<InterfaceRight> set = EnumSet.noneOf(InterfaceRight.class);
        set.addAll(newRights);
        if (set.isEmpty())
            rights.remove(account);
        else {
            set.add(InterfaceRight.READ);
            rights.put(account, set);
        }
    }

    public synchronized long limit(String key, long fallback) {
        return limits.getOrDefault(key, fallback);
    }

    public synchronized void setLimit(String key, long value) {
        limits.put(key, Math.max(0, value));
    }

    // ---------------------------------------------------------------- NBT

    public synchronized CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        ListTag accounts = new ListTag();
        for (Map.Entry<Integer, EnumSet<InterfaceRight>> e : rights.entrySet()) {
            CompoundTag row = new CompoundTag();
            row.putInt("Nr", e.getKey());
            int mask = 0;
            for (InterfaceRight r : e.getValue())
                mask |= 1 << r.ordinal();
            row.putInt("Rights", mask);
            accounts.add(row);
        }
        tag.put("Accounts", accounts);
        ListTag limitList = new ListTag();
        for (Map.Entry<String, Long> e : limits.entrySet()) {
            CompoundTag row = new CompoundTag();
            row.putString("Key", e.getKey());
            row.putLong("Value", e.getValue());
            limitList.add(row);
        }
        tag.put("Limits", limitList);
        return tag;
    }

    public static InterfaceSettings load(CompoundTag tag) {
        InterfaceSettings s = new InterfaceSettings();
        ListTag accounts = NbtCompat.getList(tag, "Accounts", 10);
        for (int i = 0; i < accounts.size(); i++) {
            CompoundTag row = NbtCompat.getCompound(accounts, i);
            int mask = NbtCompat.getInt(row, "Rights");
            EnumSet<InterfaceRight> set = EnumSet.noneOf(InterfaceRight.class);
            for (InterfaceRight r : InterfaceRight.values())
                if ((mask & (1 << r.ordinal())) != 0)
                    set.add(r);
            s.set(NbtCompat.getInt(row, "Nr"), set);
        }
        ListTag limitList = NbtCompat.getList(tag, "Limits", 10);
        for (int i = 0; i < limitList.size(); i++) {
            CompoundTag row = NbtCompat.getCompound(limitList, i);
            s.setLimit(NbtCompat.getString(row, "Key"), NbtCompat.getLong(row, "Value"));
        }
        return s;
    }

    // ---------------------------------------------------------------- network

    public synchronized void write(FriendlyByteBuf buf) {
        buf.writeVarInt(rights.size());
        for (Map.Entry<Integer, EnumSet<InterfaceRight>> e : rights.entrySet()) {
            buf.writeInt(e.getKey());
            int mask = 0;
            for (InterfaceRight r : e.getValue())
                mask |= 1 << r.ordinal();
            buf.writeVarInt(mask);
        }
        buf.writeVarInt(limits.size());
        for (Map.Entry<String, Long> e : limits.entrySet()) {
            buf.writeUtf(e.getKey());
            buf.writeLong(e.getValue());
        }
    }

    public static InterfaceSettings read(FriendlyByteBuf buf) {
        InterfaceSettings s = new InterfaceSettings();
        int n = Math.min(buf.readVarInt(), MAX_ENTRIES); // ponytail: a longer packet is cut, the rest is mis-parsed and refused as malformed
        for (int i = 0; i < n; i++) {
            int account = buf.readInt();
            int mask = buf.readVarInt();
            EnumSet<InterfaceRight> set = EnumSet.noneOf(InterfaceRight.class);
            for (InterfaceRight r : InterfaceRight.values())
                if ((mask & (1 << r.ordinal())) != 0)
                    set.add(r);
            s.set(account, set);
        }
        int m = Math.min(buf.readVarInt(), MAX_ENTRIES);
        for (int i = 0; i < m; i++)
            s.setLimit(buf.readUtf(), buf.readLong());
        return s;
    }
}
