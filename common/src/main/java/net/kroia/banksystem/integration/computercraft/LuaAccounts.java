package net.kroia.banksystem.integration.computercraft;

import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bankaccount.IAsyncBankAccount;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.banking.company.CompanyManager;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Owner and account access for the computer blocks. Every call checks the stored block owner (online or offline) against
 * the account it names; the account number is always the first Lua argument. Failures complete with a {@link LuaFailure}.
 * The owner is a UUID parameter throughout, so slaves need nothing but the existing async bank API.
 */
public final class LuaAccounts {

    private static BankSystemModBackend.Instances BACKEND_INSTANCES;

    public static void setBackend(BankSystemModBackend.Instances backend) {
        BACKEND_INSTANCES = backend;
    }

    private LuaAccounts() {}

    /** All accounts of {@code owner}, see {@link #list(UUID, java.util.function.IntPredicate)}. */
    public static CompletableFuture<Object> list(UUID owner) {
        return list(owner, nr -> true);
    }

    /** accounts(): the accounts {@code owner} can use, as {nr, name, type} where {@code filter} accepts the number; type is "personal", "company" or "shared". */
    public static CompletableFuture<Object> list(UUID owner, java.util.function.IntPredicate filter) {
        return BACKEND_INSTANCES.SERVER_BANK_MANAGER.getAsync().getBankAccountsDataAsync(owner).thenApply(accounts -> {
            List<Object> rows = new ArrayList<>();
            for (BankAccountData data : accounts) {
                if (!filter.test(data.accountNumber))
                    continue;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("nr", data.accountNumber);
                row.put("name", data.accountName);
                row.put("type", typeOf(data));
                rows.add(row);
            }
            return LuaResult.array(rows);
        });
    }

    private static String typeOf(BankAccountData data) {
        if (data.personalBankOwnerData != null)
            return "personal";
        try { // the company table lives on the master; a slave sees "shared"
            return CompanyManager.get().getByBankAccount(data.accountNumber) != null ? "company" : "shared";
        } catch (RuntimeException e) {
            return "shared";
        }
    }

    /** Any existing account (null if there is none), for the target of a transfer. */
    public static CompletableFuture<@Nullable IAsyncBankAccount> get(int accountNumber) {
        return BACKEND_INSTANCES.SERVER_BANK_MANAGER.getAsync().getBankAccountAsync(accountNumber);
    }

    /** The account, if {@code owner} is a member of it (read access). */
    public static CompletableFuture<IAsyncBankAccount> member(@Nullable UUID owner, int accountNumber) {
        return require(owner, accountNumber, null);
    }

    /**
     * The account, if {@code owner} holds {@code permission} on it and it is not frozen. A missing account and a missing
     * membership answer alike, so a computer cannot probe other players' accounts.
     */
    public static CompletableFuture<IAsyncBankAccount> require(@Nullable UUID owner, int accountNumber, @Nullable BankPermission permission) {
        if (owner == null)
            return CompletableFuture.failedFuture(new LuaFailure(ComputerCraftSupport.ERR_NO_OWNER));
        String noAccess = "no access to account " + accountNumber;
        return BACKEND_INSTANCES.SERVER_BANK_MANAGER.getAsync().getBankAccountAsync(accountNumber).thenCompose(account -> {
            if (account == null)
                return CompletableFuture.<IAsyncBankAccount>failedFuture(new LuaFailure(noAccess));
            return account.hasUserAsync(owner).thenCompose(isMember -> {
                if (!isMember)
                    return CompletableFuture.<IAsyncBankAccount>failedFuture(new LuaFailure(noAccess));
                if (permission == null)
                    return CompletableFuture.completedFuture(account);
                return account.hasPermissionAsync(owner, permission).thenCompose(has -> {
                    if (!has)
                        return CompletableFuture.<IAsyncBankAccount>failedFuture(new LuaFailure(
                                "no permission to " + permission.name().toLowerCase() + " on account " + accountNumber));
                    return notFrozen(accountNumber).thenApply(v -> account);
                });
            });
        });
    }

    /** Completes, or fails with "account N is frozen". */
    public static CompletableFuture<Void> notFrozen(int accountNumber) {
        return BACKEND_INSTANCES.SERVER_BANK_MANAGER.getAsync().isAccountFrozenAsync(accountNumber).thenCompose(frozen ->
                frozen ? CompletableFuture.<Void>failedFuture(new LuaFailure("account " + accountNumber + " is frozen"))
                        : CompletableFuture.<Void>completedFuture(null));
    }
}
