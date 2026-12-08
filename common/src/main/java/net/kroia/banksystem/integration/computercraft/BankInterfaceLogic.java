package net.kroia.banksystem.integration.computercraft;

import net.kroia.banksystem.BankSystemModSettings;
import net.kroia.banksystem.api.bank.BankStatus;
import net.kroia.banksystem.api.bank.IAsyncBank;
import net.kroia.banksystem.api.bankaccount.IAsyncBankAccount;
import net.kroia.banksystem.api.ledger.LedgerType;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.clientdata.BankData;
import net.kroia.banksystem.banking.ledger.TransactionLedger;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceRight;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.util.BankBlockTransfer;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/**
 * The Lua API of the Bank Interface block as plain Java, so it runs (and is tested) without CC: Tweaked. Every method
 * is one Lua call: account number first, the owner and the ComputerCraft setting are checked per call, and the future
 * completes with the Lua return values ({@link LuaResult}).
 * <p>
 * Amounts are the same units the player sees (items; currency units for money), never raw fixed-point.
 */
public final class BankInterfaceLogic {

    private static final String NOTE_NAME = "computer interface";

    private final BankInterfaceHost host;

    public BankInterfaceLogic(BankInterfaceHost host) {
        this.host = host;
    }

    // ---------------------------------------------------------------- reads

    /** accounts() -> { {nr, name, type}, ... }: the owner's accounts this block exposes */
    public CompletableFuture<Object[]> accounts() {
        return LuaResult.run(host.owner(), () -> LuaAccounts.list(host.owner(), host.settings()::isExposed));
    }

    /** items(search) -> { {id, item, label, tooltip = {line, ...}}, ... }: the bank items whose name contains search */
    public CompletableFuture<Object[]> items(String search) {
        return LuaResult.run(host.owner(), () -> {
            if (search == null || search.isBlank())
                throw new LuaFailure("search text must not be empty");
            return CompletableFuture.completedFuture(LuaItems.search(search, host.blockEntity().getLevel()));
        });
    }

    /** balance(account, item) -> the free (unlocked) balance; item is an ItemID number, a registry name or "money" */
    public CompletableFuture<Object[]> balance(int account, Object item) {
        return LuaResult.run(host.owner(), () -> {
            host.settings().check(account, InterfaceRight.READ);
            ItemID id = item(item);
            return LuaAccounts.member(host.owner(), account)
                    .thenCompose(acc -> acc.getBankDataAsync(id))
                    .thenApply(data -> data == null ? 0.0 : data.getRealBalance());
        });
    }

    /** balances(account) -> { {id, item, label, balance}, ... }: one row per bank item, so variants stay apart */
    public CompletableFuture<Object[]> balances(int account) {
        return LuaResult.run(host.owner(), () -> {
            host.settings().check(account, InterfaceRight.READ);
            return LuaAccounts.member(host.owner(), account)
                .thenCompose(IAsyncBankAccount::getBankDataAsync)
                .thenApply(list -> {
                    List<Map<String, Object>> rows = new ArrayList<>();
                    for (BankData data : list)
                        if (ItemIDManager.isResolvableOnThisServer(data.itemID())) {
                            Map<String, Object> row = LuaItems.row(data.itemID());
                            row.put("balance", data.getRealBalance());
                            rows.add(row);
                        }
                    return LuaResult.array(rows);
                });
        });
    }

    // ---------------------------------------------------------------- deposit

    /**
     * deposit(account [, item [, amount]]) moves items from the input buffer into the account and returns the amount
     * credited. An item that cannot be banked moves from the input to the output buffer instead.
     */
    public CompletableFuture<Object[]> deposit(int account, @Nullable Object item, @Nullable Double amount) {
        return LuaResult.run(host.owner(), () -> {
            host.settings().check(account, InterfaceRight.DEPOSIT);
            Predicate<ItemStack> filter = item == null ? stack -> true : LuaItems.filter(item);
            long limit = amount == null ? Long.MAX_VALUE : count(amount);
            return LuaAccounts.require(host.owner(), account, BankPermission.DEPOSIT).thenCompose(acc -> {
                Container input = host.input();
                Site site = new Site(account);
                List<CompletableFuture<Long>> moves = new ArrayList<>();
                long remaining = limit;
                for (int slot = 0; slot < input.getContainerSize() && remaining > 0; slot++) {
                    ItemStack stack = input.getItem(slot);
                    if (stack.isEmpty() || !filter.test(stack))
                        continue;
                    int take = (int) Math.min(stack.getCount(), remaining);
                    ItemStack surplus = take < stack.getCount() ? stack.split(stack.getCount() - take) : ItemStack.EMPTY;
                    moves.add(BankBlockTransfer.depositSlot(site, acc, input, slot));
                    if (!surplus.isEmpty()) // the slot is cleared by now (or still holds the unbankable stack): put the rest back
                        BankBlockTransfer.restoreInto(input, slot, surplus);
                    remaining -= take;
                }
                host.blockEntity().setChanged();
                return CompletableFuture.allOf(moves.toArray(new CompletableFuture[0])).thenApply(v -> {
                    long raw = 0;
                    for (CompletableFuture<Long> move : moves)
                        raw += move.join();
                    return (double) raw / BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR;
                });
            });
        });
    }

    // ---------------------------------------------------------------- withdraw

    /** withdraw(account, item, amount) takes from the account only what fits into the output buffer; returns the item count.
     * Money is withdrawn as money items, like the Download block does it. */
    public CompletableFuture<Object[]> withdraw(int account, Object item, double amount) {
        return LuaResult.run(host.owner(), () -> {
            host.settings().check(account, InterfaceRight.WITHDRAW);
            ItemID id = item(item);
            long count = count(amount);
            if (count > Integer.MAX_VALUE)
                throw new LuaFailure("amount too large");
            return LuaAccounts.require(host.owner(), account, BankPermission.WITHDRAW).thenCompose(acc ->
                    acc.getBankAsync(id).thenCompose(bank -> {
                        if (bank == null)
                            return CompletableFuture.completedFuture(0);
                        return BankBlockTransfer.withdrawIntoContainer(new Site(account), host.output(), id, (int) count, bank);
                    }));
        });
    }

    // ---------------------------------------------------------------- transfer

    /**
     * transfer(from, to, item, amount): the block needs TRANSFER and the owner WITHDRAW on {@code from}; {@code to} may be any existing account,
     * as for a player's own transfer. Same checks as ISyncServerBank.transfer (balance, frozen accounts).
     */
    public CompletableFuture<Object[]> transfer(int from, int to, Object item, double amount) {
        return LuaResult.run(host.owner(), () -> {
            host.settings().check(from, InterfaceRight.TRANSFER);
            ItemID id = item(item);
            if (!(amount > 0) || Double.isInfinite(amount))
                throw new LuaFailure("amount must be positive");
            if (from == to)
                throw new LuaFailure("cannot transfer to the same account");
            UUID owner = host.owner();
            return LuaAccounts.require(owner, from, BankPermission.WITHDRAW).thenCompose(source ->
                    LuaAccounts.notFrozen(to).thenCompose(v ->
                            source.getBankAsync(id)).thenCompose(bank -> {
                        if (bank == null)
                            return CompletableFuture.<Boolean>failedFuture(new LuaFailure("not enough funds"));
                        return targetBank(to, id).thenCompose(target -> sendTransfer(owner, bank, to, amount));
                    }));
        });
    }

    private CompletableFuture<IAsyncBank> targetBank(int to, ItemID id) {
        return LuaAccounts.get(to).thenCompose(target -> {
            if (target == null)
                return CompletableFuture.<IAsyncBank>failedFuture(new LuaFailure("account " + to + " not found"));
            return target.getOrCreateBankAsync(id).thenApply(bank -> {
                if (bank == null)
                    throw new LuaFailure("account " + to + " cannot hold this item");
                return bank;
            });
        });
    }

    private CompletableFuture<Boolean> sendTransfer(UUID owner, IAsyncBank from, int to, double amount) {
        String note = NOTE_NAME + " " + host.blockEntity().getBlockPos().toShortString();
        CompletableFuture<BankStatus> status = TransactionLedger.atBlock(host.blockEntity(), () ->
                TransactionLedger.withActor(TransactionLedger.player(owner), () ->
                        TransactionLedger.tagged(LedgerType.TRANSFER, owner, note, () -> from.transferRealAsync(amount, to))));
        return status.thenApply(s -> {
            if (s != BankStatus.SUCCESS)
                throw new LuaFailure(statusText(s));
            return true;
        });
    }

    private static String statusText(BankStatus status) {
        return switch (status) {
            case FAILED_NOT_ENOUGH_FUNDS -> "not enough funds";
            case FAILED_ACCOUNT_FROZEN -> "account is frozen";
            case FAILED_NO_MASTER_CONNECTION -> "no connection to the bank master";
            case FAILED_NEGATIVE_VALUE -> "amount must be positive";
            default -> status.name().toLowerCase().replace("failed_", "").replace('_', ' ');
        };
    }

    // ---------------------------------------------------------------- helpers

    private static ItemID item(Object key) {
        return LuaItems.exact(key);
    }

    /** A whole, positive item count. */
    private static long count(double amount) {
        if (!(amount >= 1) || Double.isInfinite(amount) || amount != Math.floor(amount))
            throw new LuaFailure("amount must be a whole number of at least 1");
        return (long) amount;
    }

    /** The block as seen by the shared deposit and withdraw core, for one account. */
    private final class Site implements BankBlockTransfer.DepositSite {
        private final int account;

        Site(int account) {
            this.account = account;
        }

        @Override public BlockEntity blockEntity() { return host.blockEntity(); }
        @Override public @Nullable UUID owner() { return host.owner(); }
        @Override public int accountNumber() { return account; }
        @Override public String noteName() { return NOTE_NAME; }
        @Override public String journalName() { return "computer_interface"; }
        @Override public String logTag() { return "BankInterfaceBlockEntity"; }
        @Override public void changed() { host.blockEntity().setChanged(); }

        /** Not bankable: out of the input buffer, into the output buffer. It stays in the input when the output is full. */
        @Override
        public void unbankable(int slot, ItemStack stack) {
            Container input = host.input();
            input.setItem(slot, ItemStack.EMPTY);
            ItemStack rest = moveToOutput(stack);
            if (!rest.isEmpty())
                input.setItem(slot, rest);
            changed();
        }

        @Override
        public void failedNoBank(int slot, ItemStack stack) {
            ItemStack rest = moveToOutput(stack);
            if (!rest.isEmpty())
                BankBlockTransfer.restore(host.blockEntity(), host.input(), slot, rest, null, null);
        }

        @Override
        public void restore(int slot, ItemStack stack, @Nullable net.kroia.banksystem.data.TransferJournal.Ref journal, @Nullable BankStatus status) {
            BankBlockTransfer.restore(host.blockEntity(), host.input(), slot, stack, journal, status);
        }

        private ItemStack moveToOutput(ItemStack stack) {
            long placed = net.kroia.banksystem.util.ContainerItemInsertion.insertWithdrawnItems(host.output(), stack, stack.getCount());
            return stack.copyWithCount(stack.getCount() - (int) placed);
        }
    }
}
