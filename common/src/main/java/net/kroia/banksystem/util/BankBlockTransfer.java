package net.kroia.banksystem.util;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.BankSystemModSettings;
import net.kroia.banksystem.api.bank.BankStatus;
import net.kroia.banksystem.api.bank.IAsyncBank;
import net.kroia.banksystem.api.bankaccount.IAsyncBankAccount;
import net.kroia.banksystem.api.currency.ExternalCurrencyProvider;
import net.kroia.banksystem.api.ledger.LedgerActor;
import net.kroia.banksystem.api.ledger.LedgerType;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.binding.BankAccountBindings;
import net.kroia.banksystem.banking.binding.BindingRow;
import net.kroia.banksystem.banking.ledger.AdminAudit;
import net.kroia.banksystem.banking.ledger.TransactionLedger;
import net.kroia.banksystem.data.DiagnosticsDatabase;
import net.kroia.banksystem.data.TransferJournal;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Container;
import net.minecraft.world.Containers;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * The deposit and withdraw core of the blocks that move items between a container and one bank account:
 * Bank Upload, Bank Download and the Bank Interface (CC: Tweaked) block. Owner and account, the permission
 * check, the slave-safe async calls with their journal and refund rules, and the ledger rows live here once.
 * A block describes itself through {@link Site}; what happens to a stack that cannot be banked differs per
 * block and is a {@link DepositSite} callback.
 */
public final class BankBlockTransfer {

    private static BankSystemModBackend.Instances BACKEND_INSTANCES;

    public static void setBackend(BankSystemModBackend.Instances backend) {
        BACKEND_INSTANCES = backend;
    }

    private BankBlockTransfer() {}

    /** A block that moves items between a container and one bank account. Read at call time (owner and account may change). */
    public interface Site {
        BlockEntity blockEntity();
        @Nullable UUID owner();
        int accountNumber();
        /** Ledger note prefix, followed by the block position, e.g. "upload block". */
        String noteName();
        /** Journal context prefix, e.g. "upload_block". */
        String journalName();
        /** Prefix of the admin log lines, e.g. "BankDownloadBlockEntity". */
        String logTag();
        void changed();
    }

    /** What a deposit does with a stack it cannot credit. */
    public interface DepositSite extends Site {
        /** The stack is not bankable (damaged, enchanted, gated). It still sits in {@code slot}. */
        void unbankable(int slot, ItemStack stack);
        /** The slot was cleared, then the bank or the amount was refused before any deposit was sent. */
        void failedNoBank(int slot, ItemStack stack);
        /** The slot was cleared, the deposit was sent and refused. {@code journal} is written RETURNED once the stack is back. */
        void restore(int slot, ItemStack stack, @Nullable TransferJournal.Ref journal, @Nullable BankStatus status);
    }

    public enum Access { OK, NO_ACCOUNT, NO_PERMISSION }

    /** @param account the account when {@code access} is OK, else null */
    public record AccountAccess(Access access, @Nullable IAsyncBankAccount account) {}

    /** The account, and whether {@code owner} holds {@code permission} on it. */
    public static CompletableFuture<AccountAccess> checkAccount(@Nullable UUID owner, int accountNumber, BankPermission permission) {
        if (owner == null)
            return CompletableFuture.completedFuture(new AccountAccess(Access.NO_PERMISSION, null));
        return BACKEND_INSTANCES.SERVER_BANK_MANAGER.getAsync().getBankAccountAsync(accountNumber).thenCompose(account -> {
            if (account == null)
                return CompletableFuture.completedFuture(new AccountAccess(Access.NO_ACCOUNT, null));
            return account.hasPermissionAsync(owner, permission.getValue()).thenApply(has ->
                    has ? new AccountAccess(Access.OK, account) : new AccountAccess(Access.NO_PERMISSION, null));
        });
    }

    /** Journal id + context ("upload_block <dim> x y z") for one value-moving call. */
    public static TransferJournal.Ref journalRef(Site site) {
        BlockEntity be = site.blockEntity();
        return TransferJournal.ref(site.journalName() + " " + DiagnosticsDatabase.at(be.getLevel(), be.getBlockPos()));
    }

    /** Ledger note: "<block name> <pos>", plus ", extra". */
    public static String note(Site site, @Nullable String extra) {
        String where = site.noteName() + " " + site.blockEntity().getBlockPos().toShortString();
        return extra == null ? where : where + ", " + extra;
    }

    /** UPLOAD_DEPOSIT ledger row on the master, actor = the owner. Best-effort; a no-op on a slave, where the tagged call carries the row. */
    private static void logUpload(Site site, ItemID bankItem, long amount, @Nullable String extra) {
        TransactionLedger.atBlock(site.blockEntity(), () -> { // BS-258
            TransactionLedger.logRow(site.accountNumber(), LedgerType.UPLOAD_DEPOSIT, bankItem, amount,
                    TransactionLedger.player(site.owner()), null, note(site, extra));
            return null;
        });
    }

    /**
     * Issue #82: puts back a stack whose deposit failed. Its slot was cleared when the deposit started, so a hopper or
     * player may have filled it meanwhile: never overwrite, merge or move instead, and drop at the block what does not
     * fit (or everything once the block is gone). Deposit callbacks can complete off the server thread, so this hops onto it.
     *
     * @param journal Task #124: the failed deposit's journal ref; RETURNED is written once the stack is back
     */
    public static void restore(BlockEntity be, Container container, int slot, ItemStack stack,
                               @Nullable TransferJournal.Ref journal, @Nullable BankStatus status) {
        Runnable put = () -> {
            ItemStack rest = be.isRemoved() ? stack : restoreInto(container, slot, stack);
            if (!rest.isEmpty())
                dropItem(be, rest);
            be.setChanged();
            if (journal != null)
                TransferJournal.step(journal.transferId(), TransferJournal.RETURNED, null, String.valueOf(status));
        };
        MinecraftServer server = be.getLevel() == null ? null : be.getLevel().getServer();
        if (server != null)
            server.execute(put); // queued onto the server thread when called from another thread
        else
            put.run();
    }

    /** Placement part of {@link #restore}, public as a test seam. @return what did not fit (to drop). */
    public static ItemStack restoreInto(Container container, int slot, ItemStack stack) {
        if (container.getItem(slot).isEmpty()) {
            container.setItem(slot, stack);
            return ItemStack.EMPTY;
        }
        long placed = ContainerItemInsertion.insertWithdrawnItems(container, stack, stack.getCount());
        return stack.copyWithCount(stack.getCount() - (int) placed);
    }

    public static void dropItem(BlockEntity be, ItemStack stack) {
        BlockPos pos = be.getBlockPos();
        Containers.dropItemStack(Objects.requireNonNull(be.getLevel()), pos.getX(), pos.getY(), pos.getZ(), stack);
    }

    /**
     * Deposits the stack in {@code slot} of {@code inventory} into {@code account}. The slot is cleared at once (no
     * double read on the next call); a refused deposit puts the stack back through {@link DepositSite#restore}.
     * The caller has checked DEPOSIT.
     *
     * @return the raw amount credited (scale 100), 0 when nothing was credited
     */
    public static CompletableFuture<Long> depositSlot(DepositSite site, IAsyncBankAccount account, Container inventory, int slot) {
        ItemStack stack = inventory.getItem(slot);
        if (stack.isEmpty())
            return CompletableFuture.completedFuture(0L);

        // Ignore damaged or enchanted items
        if (stack.isDamaged() || stack.isEnchanted()) {
            site.unbankable(slot, stack);
            return CompletableFuture.completedFuture(0L);
        }

        ItemID itemID = ItemID.of(stack);

        // Deposit gate: automation uploads are a credit boundary too — hoppers
        // must not launder state-gated components (e.g. spoiled tfc:food) into
        // fresh bank credit.
        if (itemID.isValid() && !VolatileItemComponents.isDepositEquivalent(stack, itemID)) {
            site.unbankable(slot, stack);
            return CompletableFuture.completedFuture(0L);
        }

        final int accountNumber = site.accountNumber();
        final CompletableFuture<Long> result = new CompletableFuture<>();

        // Task #38: variant routing — if the account has a binding whose provider
        // accepts this stack (LC coin_iron / Numismatics bevel / etc.), redirect
        // the deposit into the bound base-coin slot at (count * baseUnitsPerItem).
        BindingRow variantBinding = null;
        long variantBaseUnits = 0L;
        BankAccountBindings bindings = BankAccountBindings.get();
        if (bindings != null && !MoneyItem.isMoney(itemID)) {
            variantBinding = bindings.findBindingAcceptingItem(accountNumber, stack);
            if (variantBinding != null) {
                ExternalCurrencyProvider provider =
                        BankSystemMod.getAPI().getCurrencyProvider(variantBinding.ref().providerId());
                variantBaseUnits = provider == null ? 0L : provider.baseUnitsPerItem(stack);
                if (variantBaseUnits <= 0L) variantBinding = null;
            }
        }

        if (variantBinding != null) {
            inventory.setItem(slot, ItemStack.EMPTY);
            long amountToDeposit;
            try {
                amountToDeposit = Math.multiplyExact((long) stack.getCount(), variantBaseUnits);
            } catch (ArithmeticException overflow) {
                site.failedNoBank(slot, stack);
                return CompletableFuture.completedFuture(0L);
            }
            ItemID baseSlotId = new ItemID(variantBinding.itemIdShort());
            final long finalDeposit = amountToDeposit;
            // Issue #79: a failed bank lookup sent no deposit yet, so it falls back like "not created" (null)
            account.getOrCreateBankAsync(baseSlotId).exceptionally(ex -> null).thenAccept(baseBank -> {
                if (baseBank == null) {
                    site.failedNoBank(slot, stack);
                    result.complete(0L);
                    return;
                }
                TransferJournal.Ref journal = journalRef(site);
                CompletableFuture<BankStatus> sent = send(() -> TransactionLedger.atBlock(site.blockEntity(), () -> TransactionLedger.tagged(LedgerType.UPLOAD_DEPOSIT, site.owner(),
                        note(site, "coin " + itemID.getName() + " x" + stack.getCount()), journal,
                        () -> baseBank.depositAsync(finalDeposit))));
                parkIfUnknown(sent, site, accountNumber, baseSlotId, finalDeposit, journal);
                sent.thenAccept(status -> {
                    if (status != BankStatus.SUCCESS) {
                        site.restore(slot, stack, journal, status);
                        result.complete(0L);
                    } else {
                        logUpload(site, baseSlotId, finalDeposit, "coin " + itemID.getName() + " x" + stack.getCount());
                        result.complete(finalDeposit);
                    }
                }).exceptionally(ex -> { result.completeExceptionally(ex); return null; });
            }).exceptionally(ex -> { result.completeExceptionally(ex); return null; });
            return result;
        }

        // Clear the slot immediately to prevent double-read on next tick
        inventory.setItem(slot, ItemStack.EMPTY);

        boolean isMoney = MoneyItem.isMoney(itemID);
        CompletableFuture<@Nullable IAsyncBank> bankFuture;
        if (isMoney) {
            // Denomination-agnostic — target the account's existing money
            // bank regardless of the currently cached money short; matches
            // BankTerminal.sendItemsToBank.
            bankFuture = account.getAllBanksAsync().thenCompose(banks -> {
                for (ItemID bankItemID : banks.keySet()) {
                    if (MoneyItem.isMoney(bankItemID)) {
                        return account.getOrCreateBankAsync(bankItemID);
                    }
                }
                return account.getOrCreateBankAsync(MoneyItem.getItemID());
            });
        } else {
            bankFuture = account.getOrCreateBankAsync(itemID);
        }

        // Issue #79: a failed bank lookup sent no deposit yet, so it falls back like "not created" (null)
        bankFuture.exceptionally(ex -> null).thenAccept(bank -> {
            if (bank == null) {
                site.failedNoBank(slot, stack);
                result.complete(0L);
                return;
            }
            long amount = stack.getCount();
            if (isMoney) {
                long finalAmount = amount * ((MoneyItem) stack.getItem()).worth();
                TransferJournal.Ref journal = journalRef(site);
                CompletableFuture<BankStatus> depositStatusFuture = send(() -> TransactionLedger.atBlock(site.blockEntity(), () -> TransactionLedger.tagged(LedgerType.UPLOAD_DEPOSIT, site.owner(),
                        note(site, "banknote " + itemID.getName() + " x" + amount), journal, () -> bank.depositAsync(finalAmount))));
                parkIfUnknown(depositStatusFuture, site, accountNumber, bank.getItemIDAsync(), finalAmount, journal);
                depositStatusFuture.thenAccept(depositStatus -> {
                    if (depositStatus != BankStatus.SUCCESS) {
                        site.restore(slot, stack, journal, depositStatus); // Restore item on failure
                        result.complete(0L);
                    } else {
                        logUpload(site, bank.getItemIDAsync(), finalAmount, "banknote " + itemID.getName() + " x" + amount);
                        result.complete(finalAmount);
                    }
                }).exceptionally(ex -> { result.completeExceptionally(ex); return null; });
            } else {
                TransferJournal.Ref journal = journalRef(site);
                CompletableFuture<BankStatus> depositStatusFuture = send(() -> TransactionLedger.atBlock(site.blockEntity(), () -> TransactionLedger.tagged(LedgerType.UPLOAD_DEPOSIT, site.owner(),
                        note(site, null), journal, () -> bank.depositRealAsync((double) amount))));
                parkIfUnknown(depositStatusFuture, site, accountNumber, bank.getItemIDAsync(),
                        amount * BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR, journal);
                depositStatusFuture.thenAccept(depositStatus -> {
                    if (depositStatus != BankStatus.SUCCESS) {
                        site.restore(slot, stack, journal, depositStatus); // Restore item on failure
                        result.complete(0L);
                    } else {
                        long credited = amount * BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR;
                        logUpload(site, bank.getItemIDAsync(), credited, null);
                        result.complete(credited);
                    }
                }).exceptionally(ex -> { result.completeExceptionally(ex); return null; });
            }
        }).exceptionally(ex -> { result.completeExceptionally(ex); return null; });
        return result;
    }

    /** A deposit that throws counts as outcome unknown (it may have been applied): parked, never refunded blindly. */
    private static CompletableFuture<BankStatus> send(java.util.function.Supplier<CompletableFuture<BankStatus>> deposit) {
        try {
            return deposit.get();
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** The stack left its slot and the outcome stayed unknown: nothing is put back, the transfer is parked for the admin. */
    private static void parkIfUnknown(CompletableFuture<BankStatus> sent, Site site, int accountNumber, ItemID item, long raw,
                                      TransferJournal.Ref journal) {
        sent.whenComplete((status, ex) -> {
            if (ex != null)
                AdminAudit.parkTransfer(accountNumber, item, raw, journal.transferId(), site.owner(),
                        note(site, null) + " deposit", ex, false);
        });
    }

    /**
     * Withdraws up to {@code amountToFillIn} items of {@code item} from {@code itemBank} into {@code target}: the balance
     * is locked, only what fits into the container is debited, the rest of the lock is released. A refused debit takes the
     * items back out. The caller has checked WITHDRAW.
     *
     * @return the number of items now in the container; 0 when nothing was withdrawn
     */
    public static CompletableFuture<Integer> withdrawIntoContainer(Site site, Container target, ItemID item, final int amountToFillIn, IAsyncBank itemBank) {
        CompletableFuture<Integer> result = new CompletableFuture<>();
        final BlockEntity be = site.blockEntity();
        final String where = be.getBlockPos().toShortString();
        final int accountNumber = site.accountNumber();
        // Task #38b: per-slot raw-units-per-item ratio. For unbound slots this is
        // ITEM_FRACTION_SCALE_FACTOR (100) — unchanged behavior. For bound LC gold
        // slots this is 81 (from CoinAPI's runtime chain data), so 81 raw = 1 gold
        // and the withdraw math produces exactly 1 physical coin with zero dust.
        final long ratio = BankAccountBindings.getRawUnitsPerItem(accountNumber, item);
        CompletableFuture<Long> currentBalanceFuture = itemBank.getBalanceAsync();
        currentBalanceFuture.exceptionally(ex -> { result.complete(0); return null; }); // Issue #79: never leave result pending
        currentBalanceFuture.thenAccept((currentBalance) -> {
            int amountToFill = amountToFillIn;
            long amountToReserve = (long) amountToFill * ratio;
            if (amountToReserve > currentBalance) {
                amountToFill = (int) (currentBalance / ratio);
                amountToReserve = (long) amountToFill * ratio;
            }
            if (amountToReserve <= 0) {
                result.complete(0);
                return;
            }

            CompletableFuture<BankStatus> lockStatusFuture = itemBank.lockAmountAsync(amountToReserve);
            final int amountToFillFinal = amountToFill;
            final long amountToReserveFinal = amountToReserve;
            // Issue #87: whenComplete, so a failed lock still completes the block's result.
            lockStatusFuture.whenComplete((lockStatus, lockError) -> {
                if (lockError != null) {
                    // Nothing inserted. No unlock: the master may have applied the lock, and the lock is one
                    // counter (a blind unlock could free other holders' locks). Left for the admin.
                    BACKEND_INSTANCES.LOGGER.error("[" + site.logTag() + "] Lock of " + amountToReserveFinal + " (raw) " + item
                            + " at " + where + " has an unknown outcome; nothing withdrawn,"
                            + " any applied lock is left for the admin", lockError);
                    result.complete(0);
                    return;
                }
                if (lockStatus != BankStatus.SUCCESS) // Lock the amount to prevent other transactions from interfering
                {
                    result.complete(0);
                    return; // Failed to lock the amount, return 0
                }

                // The block was broken or unloaded while the calls ran: nothing put into it would be kept.
                if (be.isRemoved()) {
                    itemBank.unlockAmountAsync(amountToReserveFinal);
                    BACKEND_INSTANCES.LOGGER.warn("[" + site.logTag() + "] Block at " + where + " is gone, "
                            + amountToReserveFinal + " (raw) " + item + " stays on account " + accountNumber);
                    result.complete(0);
                    return;
                }

                // Try to fill the container with the item. Keep the exact stack we insert so a
                // failed debit can take back the same (component-equal) items.
                ItemStack withdrawalStack = item.getWithdrawalStack();
                int filledAmount = (int) ContainerItemInsertion.insertWithdrawnItems(target, withdrawalStack, amountToFillFinal);
                if (filledAmount > 0) {
                    long amountToWithdraw = (long) filledAmount * ratio;
                    final TransferJournal.Ref journal = journalRef(site);
                    CompletableFuture<BankStatus> withdrawStatusFuture = TransactionLedger.atBlock(be, // BS-258
                            () -> TransactionLedger.tagged(LedgerType.DOWNLOAD_WITHDRAW, site.owner(),
                                    note(site, null), journal,
                                    () -> itemBank.withdrawLockedPreferedAsync(amountToWithdraw)));
                    // whenComplete, not thenAccept: an exceptional (unknown) withdraw must be parked, not skipped.
                    withdrawStatusFuture.whenComplete((withdrawStatus, withdrawError) -> {
                        if (withdrawStatus == BankStatus.SUCCESS) {
                            // Task #109 / BS-235: actor = the block's owner (SYSTEM without one), position in the note.
                            TransactionLedger.atBlock(be, () -> { // BS-258
                                TransactionLedger.logRow(accountNumber, LedgerType.DOWNLOAD_WITHDRAW, item,
                                        amountToWithdraw, site.owner() != null ? TransactionLedger.player(site.owner())
                                                : LedgerActor.system(), null,
                                        note(site, null));
                                return null;
                            });
                            if (filledAmount != amountToFillFinal) {
                                // If we filled less than requested, unlock the remaining amount
                                long remainingAmount = (long) (amountToFillFinal - filledAmount) * ratio;
                                itemBank.unlockAmountAsync(remainingAmount);
                            }
                            site.changed();
                            result.complete(filledAmount);
                            return; // Successfully withdrew and filled the container
                        } else if (withdrawError != null) {
                            // BS-267: still unknown after the master's status check: treated as applied. The items
                            // stay in the block (as after a success) and the whole lock stays (the lock is one
                            // counter; a blind unlock could free other holders' locks). Parked for the admin.
                            AdminAudit.parkTransfer(accountNumber, item, amountToWithdraw,
                                    journal.transferId(), site.owner(), note(site, null)
                                            + " withdraw (lock of " + amountToReserveFinal + " kept)", withdrawError, true);
                            site.changed();
                            result.complete(filledAmount); // the items are in the block, as after a success
                        } else {
                            // Issue #74: the debit was refused (not applied), so take the inserted items back out —
                            // otherwise the block keeps items the account never paid for.
                            long removed = ContainerItemInsertion.removeItems(target, withdrawalStack, filledAmount);
                            // Items that already left the block (hopper) were not paid for: their part stays locked.
                            long escapedRaw = Math.max(0L, filledAmount - removed) * ratio;
                            if (removed < filledAmount) {
                                BACKEND_INSTANCES.LOGGER.error("[" + site.logTag() + "] Withdraw of " + filledAmount + " " + item
                                        + " at " + where + " failed (" + withdrawStatus
                                        + ") and only " + removed + " item(s) could be taken back out of the block; transfer "
                                        + journal.transferId() + ", " + escapedRaw + " (raw) left locked for the admin");
                                AdminAudit.parkUndebited(accountNumber, item, escapedRaw, journal.transferId(), note(site, null) + " withdraw");
                            }
                            long unlock = Math.max(0L, amountToReserveFinal - escapedRaw);
                            if (unlock > 0)
                                itemBank.unlockAmountAsync(unlock); // not applied: release our lock, minus the escaped items
                            site.changed();
                            result.complete(0);
                        }
                    });
                } else {
                    itemBank.unlockAmountAsync(amountToReserveFinal); // Unlock the amount if nothing was filled
                    result.complete(0);
                }
            });
        });

        return result;
    }
}
