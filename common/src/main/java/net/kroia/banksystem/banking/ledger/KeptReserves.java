package net.kroia.banksystem.banking.ledger;

import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.data.table.SuspicionFlagManager;
import net.kroia.banksystem.data.table.record.SuspicionFlagRecord;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SM-542: which accounts have an open {@link SuspicionChecks#TRANSFER_PARKED} flag that keeps a lock, per item. While one is open, money
 * may be kept locked on purpose (the items were handed out, the debit is unknown or was refused), so nobody may treat
 * the lock as left over. Memory copy of the flag table, because the answer is needed at once on the server thread.
 * Master only; thread-safe (flags are raised on network threads too).
 */
public final class KeptReserves {
    /** Item number of a flag that doesn't name its item (raised before 2.4.0): it counts for every item. */
    private static final short ANY_ITEM = ItemID.INVALID_ID.getShort();

    private static final Map<Integer, Set<Short>> OPEN = new HashMap<>();
    private static boolean loaded;

    private KeptReserves() {}

    /** Master start: reads the open flags. Until they are read (or if that fails) {@link #isOpen} answers true. */
    public static void load(SuspicionFlagManager flags) {
        reset();
        flags.getOpen(SuspicionChecks.TRANSFER_PARKED).whenComplete((rows, error) -> {
            if (error != null) {
                var instances = BankSystemModBackend.getInstances_forTesting();
                if (instances != null && instances.LOGGER != null)
                    instances.LOGGER.error("[KeptReserves] open flags could not be read; no account's reserved money can be told apart", error);
                return;
            }
            synchronized (OPEN) {
                for (SuspicionFlagRecord r : rows)
                    if (r.keepsLock()) add(r.accountNumber(), r.itemId());
                loaded = true;
            }
        });
    }

    /** Server stop. */
    public static void reset() {
        synchronized (OPEN) {
            OPEN.clear();
            loaded = false;
        }
    }

    static void add(int accountNumber, short item) {
        synchronized (OPEN) {
            OPEN.computeIfAbsent(accountNumber, k -> new HashSet<>()).add(item);
        }
    }

    /** @return true if locked {@code item} of the account may be kept on purpose, or if that isn't known (yet) */
    public static boolean isOpen(int accountNumber, ItemID item) {
        synchronized (OPEN) {
            if (!loaded) return true;
            for (short open : OPEN.getOrDefault(accountNumber, Set.of()))
                if (open == ANY_ITEM || same(open, item)) return true;
            return false;
        }
    }

    /**
     * An admin reset the locked balance of {@code item}: its open flags are settled and acknowledged in the table.
     *
     * @param nothingLocked true if no item of the account is locked any more: then every flag of the account is settled
     * @return number of items settled
     */
    public static int settle(int accountNumber, ItemID item, boolean nothingLocked) {
        List<Short> settled;
        synchronized (OPEN) {
            Set<Short> open = OPEN.get(accountNumber);
            if (open == null) return 0;
            settled = open.stream().filter(o -> nothingLocked || (o != ANY_ITEM && same(o, item))).toList();
            settled.forEach(open::remove);
            if (open.isEmpty()) OPEN.remove(accountNumber);
        }
        var instances = BankSystemModBackend.getInstances_forTesting();
        SuspicionFlagManager flags = instances == null ? null : instances.SUSPICION_FLAG_MANAGER;
        for (short s : settled) {
            if (flags != null) flags.acknowledgeAll(accountNumber, SuspicionChecks.TRANSFER_PARKED, s).exceptionally(t -> {
                if (instances.LOGGER != null) instances.LOGGER.error("[KeptReserves] flag of account " + accountNumber + " not acknowledged", t);
                return null;
            });
            AdminAudit.adminChange("FLAG_ACK", "account " + accountNumber + " flag TRANSFER_PARKED item " + s, "acknowledged", TransactionLedger.currentActor());
        }
        return settled.size();
    }

    /** Items can be merged after the flag was raised. */
    private static boolean same(short open, ItemID item) {
        return ItemIDManager.resolveAlias(new ItemID(open)).equals(ItemIDManager.resolveAlias(item));
    }
}
