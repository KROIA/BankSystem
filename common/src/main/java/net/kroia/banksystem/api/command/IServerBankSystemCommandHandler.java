package net.kroia.banksystem.api.command;

import net.kroia.banksystem.util.ItemID;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

public interface IServerBankSystemCommandHandler {

    //boolean banksystem_manage(@NotNull UUID executor);
    boolean banksystem_setBankSystemAdminMode(@NotNull UUID executor, boolean isAdmin);
    boolean banksystem_setBankSystemAdminMode_user(@NotNull UUID executor, String userName, boolean isAdmin);
    boolean banksystem_setSlaveServerTrusted(@NotNull UUID executor, String slaveID, boolean isTrusted);
    boolean banksystem_allowItem(@NotNull UUID executor, ItemID itemID);
    boolean banksystem_disallowItem(@NotNull UUID executor, ItemID itemID);
    /** Task #117 — freeze an account; mode 0 = off, 1 = on, 2 = toggle. @since 2.2.0 */
    boolean banksystem_freeze(@NotNull UUID executor, int accountNumber, int mode);
    /** Task #110 — per-admin chat alerts toggle. @since 2.2.0 */
    boolean banksystem_alerts(@NotNull UUID executor, boolean enabled);
    /** Task #113 — audit digest of the last {@code hours} hours; completes on the server thread. @return absolute path, "" on failure. @since 2.2.0 */
    java.util.concurrent.CompletableFuture<String> banksystem_auditreport(@NotNull UUID executor, int hours);

    boolean money(@NotNull UUID executor);
    boolean money_add(@NotNull UUID executor, double amount);
    boolean money_add_user(@NotNull UUID executor, String userName, double amount);
    boolean money_set(@NotNull UUID executor, double amount);
    boolean money_set_user(@NotNull UUID executor, String userName, double amount);
    boolean money_remove(@NotNull UUID executor, double amount);
    boolean money_remove_user(@NotNull UUID executor, String userName, double amount);
    boolean money_send_user(@NotNull UUID executor, String toUserName, double amount);
    boolean money_circulation(@NotNull UUID executor);



    boolean bank_manage(@NotNull UUID executor);
    boolean bank_manage_account(@NotNull UUID executor, String accountName);
    boolean bank_manage_account(@NotNull UUID executor, int accountNr);
    int bank_create(@NotNull UUID executor, String accountName);
    boolean bank_show_user(@NotNull UUID executor, String userName);

}
