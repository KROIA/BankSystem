package net.kroia.banksystem.api.command;

import net.kroia.banksystem.api.bankaccount.IAsyncBankAccount;
import net.kroia.banksystem.util.ItemID;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface IAsyncBankSystemCommandHandler {

    CompletableFuture<Boolean> banksystem_manage_async(@NotNull UUID executor);
    //CompletableFuture<Boolean> banksystem_setBankSystemAdminMode_async(@NotNull UUID executor, boolean isAdmin);
    //CompletableFuture<Boolean> banksystem_setBankSystemAdminMode_user_async(@NotNull UUID executor, String userName, boolean isAdmin);
    CompletableFuture<Boolean> banksystem_allowItem_async(@NotNull UUID executor, ItemID itemID);
    CompletableFuture<Boolean> banksystem_disallowItem_async(@NotNull UUID executor, ItemID itemID);
    /** Task #117 — freeze an account; mode 0 = off, 1 = on, 2 = toggle. @since 2.2.0 */
    CompletableFuture<Boolean> banksystem_freeze_async(@NotNull UUID executor, int accountNumber, int mode);
    /** Task #110 — per-admin chat alerts toggle. @since 2.2.0 */
    CompletableFuture<Boolean> banksystem_alerts_async(@NotNull UUID executor, boolean enabled);
    /** Task #113 — writes an audit digest of the last {@code hours} hours on the master. @return absolute path on the master, "" on failure. @since 2.2.0 */
    CompletableFuture<String> banksystem_auditreport_async(@NotNull UUID executor, int hours);
    CompletableFuture<Boolean> banksystem_serverInfo_async(@NotNull UUID executor);
    CompletableFuture<Boolean> banksystem_serverNetworkInfo_async(@NotNull UUID executor);

    CompletableFuture<Boolean> money_async(@NotNull UUID executor);
    CompletableFuture<Boolean> money_add_async(@NotNull UUID executor, double amount);
    CompletableFuture<Boolean> money_add_user_async(@NotNull UUID executor, String userName, double amount);
    CompletableFuture<Boolean> money_set_async(@NotNull UUID executor, double amount);
    CompletableFuture<Boolean> money_set_user_async(@NotNull UUID executor, String userName, double amount);
    CompletableFuture<Boolean> money_remove_async(@NotNull UUID executor, double amount);
    CompletableFuture<Boolean> money_remove_user_async(@NotNull UUID executor, String userName, double amount);
    CompletableFuture<Boolean> money_send_user_async(@NotNull UUID executor, String toUserName, double amount);
    CompletableFuture<Boolean> money_circulation_async(@NotNull UUID executor);



    CompletableFuture<Boolean> bank_manage_async(@NotNull UUID executor);
    CompletableFuture<Boolean> bank_manage_account_async(@NotNull UUID executor, String accountName);
    CompletableFuture<Boolean> bank_manage_account_async(@NotNull UUID executor, int accountNr);
    CompletableFuture<IAsyncBankAccount> bank_create_async(@NotNull UUID executor, String accountName);
    CompletableFuture<Boolean> bank_show_user_async(@NotNull UUID executor, String userName);
}
