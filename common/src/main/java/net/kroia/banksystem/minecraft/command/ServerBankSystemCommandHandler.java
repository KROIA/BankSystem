package net.kroia.banksystem.minecraft.command;

import net.kroia.banksystem.util.ServerThread;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bank.BankStatus;
import net.kroia.banksystem.api.bank.ISyncServerBank;
import net.kroia.banksystem.api.bankaccount.IAsyncBankAccount;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.api.bankmanager.IServerBankManager;
import net.kroia.banksystem.api.bankmanager.ISyncServerBankManager;
import net.kroia.banksystem.api.command.IAsyncBankSystemCommandHandler;
import net.kroia.banksystem.api.command.IServerBankSystemCommandHandler;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.banking.bank.ServerBank;
import net.kroia.banksystem.banking.bankaccount.AsyncBankAccount;
import net.kroia.banksystem.banking.bankmanager.ServerBankManager;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.networking.ui.SyncOpenGUIPacket;
import net.kroia.banksystem.networking.multi_server.ClientConsoleMessagePacket;
import net.kroia.banksystem.networking.multi_server.ServerInfoRequest;
import net.kroia.banksystem.networking.multi_server.ServerNetworkInfoRequest;
import net.kroia.banksystem.util.BankSystemTextMessages;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.ServerPlayerUtilities;
import net.kroia.modutilities.UtilitiesPlatform;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public class ServerBankSystemCommandHandler implements IServerBankSystemCommandHandler, IAsyncBankSystemCommandHandler {
    private static BankSystemModBackend.Instances BACKEND_INSTANCES;
    public static void setBackend(BankSystemModBackend.Instances backend) {
        BACKEND_INSTANCES = backend;
    }

    @Override
    public CompletableFuture<Boolean> banksystem_manage_async(@NotNull UUID executor) {
        return ServerThread.call(() -> {
            if(!isPlayerAdmin(executor))
                return CompletableFuture.completedFuture(false);
            ServerPlayer player = ServerPlayerUtilities.getOnlinePlayer(executor);
            if(BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().isBanksystemAdmin(executor))
            {
                // Open screen for settings GUI
                SyncOpenGUIPacket.send_openBankSystemManageScreen(player);
                return CompletableFuture.completedFuture(true);
            }
            else
            {
                ServerPlayerUtilities.printToClientConsole(player, BankSystemTextMessages.getOnlyForAdminsMessage());
                return CompletableFuture.completedFuture(false);
            }
        });
    }






    @Override
    public boolean banksystem_setBankSystemAdminMode_user(@NotNull UUID executor, String userName, boolean isAdmin) {
        //if(!isPlayerAdmin(executor))
        //    return false;
        @Nullable UUID playerUUID = tryGetPlayerUUID(userName);
        if(playerUUID == null)
        {
            sendMessage(executor, BankSystemTextMessages.getPlayerUUIDNotFoundMessage(userName));
            return false;
        }
        if(net.kroia.banksystem.banking.ledger.TransactionLedger.withActor(net.kroia.banksystem.banking.ledger.TransactionLedger.admin(executor), // BS-257: actor of the audit line
                () -> BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().setBanksystemAdminMode(playerUUID, isAdmin)))
        {
            sendMessage(executor, BankSystemTextMessages.getAdminModeSetMessage(isAdmin, userName));
            if(!executor.equals(playerUUID))
                sendMessage(playerUUID, BankSystemTextMessages.getAdminModeSetMessage(isAdmin, userName));
            net.kroia.banksystem.util.AdminFlagSync.pushToLuckPerms(executor, playerUUID, userName, isAdmin); // Task #107
            return true;
        }
        return false;
    }
    //@Override
    //public CompletableFuture<Boolean> banksystem_setBankSystemAdminMode_user_async(@NotNull UUID executor, String userName, boolean isAdmin) {
    //    return CompletableFuture.completedFuture(banksystem_setBankSystemAdminMode_user(executor, userName, isAdmin));
    //}




    @Override
    public boolean banksystem_setSlaveServerTrusted(@NotNull UUID executor, String slaveID, boolean isTrusted)
    {
        IServerBankManager manager = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
        if(manager == null)
            return false;
        if(isTrusted) {
            if (manager.isSlaveServerTrusted(slaveID))
            {
                sendMessage(executor, BankSystemTextMessages.getSlaveAlreadyTrustedMessage(slaveID));
                return true;
            }
            net.kroia.banksystem.banking.ledger.TransactionLedger.withActor(net.kroia.banksystem.banking.ledger.TransactionLedger.admin(executor), () -> { manager.trustSlaveServer(slaveID); return null; }); // BS-257
            sendMessage(executor, BankSystemTextMessages.getSlaveNowTrustedMessage(slaveID));
        }
        else
        {
            if (!manager.isSlaveServerTrusted(slaveID))
            {
                sendMessage(executor, BankSystemTextMessages.getSlaveWasNotTrustedMessage(slaveID));
                return true;
            }
            net.kroia.banksystem.banking.ledger.TransactionLedger.withActor(net.kroia.banksystem.banking.ledger.TransactionLedger.admin(executor), () -> { manager.untrustSlaveServer(slaveID); return null; }); // BS-257
            sendMessage(executor, BankSystemTextMessages.getSlaveNoLongerTrustedMessage(slaveID));
        }
        return true;
    }



    @Override
    public boolean banksystem_setBankSystemAdminMode(@NotNull UUID executor, boolean isAdmin) {
        return banksystem_setBankSystemAdminMode_user(executor, tryGetPlayerName(executor), isAdmin);
    }
    //@Override
    //public CompletableFuture<Boolean> banksystem_setBankSystemAdminMode_async(@NotNull UUID executor, boolean isAdmin) {
    //    return CompletableFuture.completedFuture(banksystem_setBankSystemAdminMode(executor, isAdmin));
    //}




    @Override
    public boolean banksystem_allowItem(@NotNull UUID executor, ItemID itemID) {
        if(!isPlayerAdmin(executor))
            return false;
        if (!itemID.isValid()) {
            sendMessage(executor, BankSystemTextMessages.getInvalidItemIDMessage(itemID.getName()));
            return false;
        }

        if(net.kroia.banksystem.banking.ledger.TransactionLedger.withActor(net.kroia.banksystem.banking.ledger.TransactionLedger.admin(executor), // BS-257: actor of the audit line
                () -> BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().allowItemID(itemID))) {
            sendMessage(executor, BankSystemTextMessages.getItemNowAllowedMessage(itemID.getName(), ServerBank.getFormattedAmountStatic(1)));
            return true;
        }
        else {
            sendMessage(executor, BankSystemTextMessages.getItemNowAllowedFailedMessage(itemID.getName()));
            return false;
        }
    }
    @Override
    public CompletableFuture<Boolean> banksystem_allowItem_async(@NotNull UUID executor, ItemID itemID) {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(banksystem_allowItem(executor,itemID));
        });
    }







    /** Task #117 — mode 0 = off, 1 = on, 2 = toggle. Admin only. */
    @Override
    public boolean banksystem_freeze(@NotNull UUID executor, int accountNumber, int mode) {
        if(!isPlayerAdmin(executor))
            return false;
        ISyncServerBankManager bankManager = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
        if (bankManager.getBankAccount(accountNumber) == null) {
            sendMessage(executor, BankSystemTextMessages.getAccountFreezeFailedMessage(accountNumber));
            return false;
        }
        boolean frozen = mode == 2 ? !bankManager.isAccountFrozen(accountNumber) : mode == 1;
        bankManager.setAccountFrozen(accountNumber, frozen, net.kroia.banksystem.banking.ledger.TransactionLedger.admin(executor));
        sendMessage(executor, frozen ? BankSystemTextMessages.getAccountFreezeSetMessage(accountNumber)
                : BankSystemTextMessages.getAccountFreezeClearedMessage(accountNumber));
        return true;
    }
    @Override
    public CompletableFuture<Boolean> banksystem_freeze_async(@NotNull UUID executor, int accountNumber, int mode) {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(banksystem_freeze(executor, accountNumber, mode));
        });
    }

    /** Task #110 — per-admin chat alerts toggle (audit file and flags are written regardless). */
    @Override
    public boolean banksystem_alerts(@NotNull UUID executor, boolean enabled) {
        if(!isPlayerAdmin(executor))
            return false;
        if(!net.kroia.banksystem.banking.ledger.AdminAudit.setAlertsEnabled(executor, enabled))
            return false;
        sendMessage(executor, enabled ? BankSystemTextMessages.getAlertsOnMessage() : BankSystemTextMessages.getAlertsOffMessage());
        return true;
    }
    @Override
    public CompletableFuture<Boolean> banksystem_alerts_async(@NotNull UUID executor, boolean enabled) {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(banksystem_alerts(executor, enabled));
        });
    }

    /** Task #113 — digest written on the DB worker; the future completes on the server thread. */
    @Override
    public CompletableFuture<String> banksystem_auditreport(@NotNull UUID executor, int hours) {
        return ServerThread.call(() -> {
            if(!isPlayerAdmin(executor))
                return CompletableFuture.completedFuture("");
            return reportOnServerThread(hours);
        });
    }
    @Override
    public CompletableFuture<String> banksystem_auditreport_async(@NotNull UUID executor, int hours) {
        return ServerThread.call(() -> {
            return banksystem_auditreport(executor, hours);
        });
    }

    /** Task #113 — {@link net.kroia.banksystem.banking.ledger.AuditDigest#report}, completed on the server thread ("" on failure). */
    public static CompletableFuture<String> reportOnServerThread(int hours) {
        net.minecraft.server.MinecraftServer srv = dev.architectury.utils.GameInstance.getServer();
        CompletableFuture<String> out = new CompletableFuture<>();
        net.kroia.banksystem.banking.ledger.AuditDigest.report(hours, System.currentTimeMillis()).whenComplete((path, t) -> {
            if (t != null && BACKEND_INSTANCES.LOGGER != null) BACKEND_INSTANCES.LOGGER.warn("[AuditDigest] audit report failed: " + t);
            String result = t == null && path != null ? path.toString() : "";
            if (srv != null && !srv.isSameThread()) srv.execute(() -> out.complete(result));
            else out.complete(result);
        });
        return out;
    }

    @Override
    public boolean banksystem_disallowItem(@NotNull UUID executor, ItemID itemID) {
        if(!isPlayerAdmin(executor))
            return false;
        if (!itemID.isValid()) {
            sendMessage(executor, BankSystemTextMessages.getInvalidItemIDMessage(itemID.getName()));
            return false;
        }

        // Task #57: disallow any item (incl. banksystem:money). The manager writes the full
        // holder dump to the server console and returns the cleared holders for the capped
        // chat summary below.
        java.util.List<net.kroia.banksystem.api.bankmanager.ISyncServerBankManager.DisallowedHolder> cleared =
                net.kroia.banksystem.banking.ledger.TransactionLedger.withActor(net.kroia.banksystem.banking.ledger.TransactionLedger.admin(executor),
                        () -> BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().disallowItemIDAndReport(itemID));
        if (cleared == null) {
            sendMessage(executor, BankSystemTextMessages.getItemNotAllowedFailedMessage(itemID.getName()));
            return false;
        }
        sendMessage(executor, BankSystemTextMessages.getItemNotAllowedMessage(itemID.getName()));
        long total = 0;
        for (var h : cleared) total += h.total();
        sendMessage(executor, BankSystemTextMessages.getDisallowClearedSummaryMessage(
                itemID.getName(), cleared.size(), ServerBank.getFormattedAmountStatic(total)));
        int cap = Math.min(cleared.size(), 20); // cap chat flood; console has the full dump
        for (int i = 0; i < cap; i++) {
            var h = cleared.get(i);
            sendMessage(executor, BankSystemTextMessages.getDisallowClearedRowMessage(
                    h.accountNr(), h.ownerName(),
                    ServerBank.getFormattedAmountStatic(h.free()),
                    ServerBank.getFormattedAmountStatic(h.locked())));
        }
        if (cleared.size() > cap) {
            sendMessage(executor, BankSystemTextMessages.getDisallowClearedMoreMessage(cleared.size() - cap));
        }

        // Task #57b — capped company-currency / schedule-pause summary (console has the full dump).
        net.kroia.banksystem.banking.company.CompanyManager cm =
                net.kroia.banksystem.banking.company.CompanyManager.get();
        if (cm != null) {
            var report = cm.getLastCurrencyBanReport();
            if (report != null && (!report.affectedCompanies().isEmpty() || report.pausedSchedules() > 0)) {
                java.util.List<String> names = report.affectedCompanies();
                int nameCap = Math.min(names.size(), 20);
                String joined = String.join(", ", names.subList(0, nameCap));
                if (names.size() > nameCap) joined += ", …";
                sendMessage(executor, BankSystemTextMessages.getCurrencyBanSummaryMessage(
                        names.size(), report.pausedSchedules(), joined));
            }
        }
        return true;
    }
    @Override
    public CompletableFuture<Boolean> banksystem_disallowItem_async(@NotNull UUID executor, ItemID itemID) {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(banksystem_disallowItem(executor,itemID));
        });
    }

    @Override
    public CompletableFuture<Boolean> banksystem_serverInfo_async(@NotNull UUID executor)
    {
        return ServerThread.call(() -> {
            MinecraftServer server = UtilitiesPlatform.getServer();
            if(server == null)
                return CompletableFuture.completedFuture(false);

            ServerPlayerUtilities.printToClientConsole(executor, ServerInfoRequest.createInfo(server).toString());
            return CompletableFuture.completedFuture(true);
        });
    }
    @Override
    public CompletableFuture<Boolean> banksystem_serverNetworkInfo_async(@NotNull UUID executor)
    {
        return ServerThread.call(() -> {
            if(!isPlayerAdmin(executor)) // BS-292: lists every server's address and players
                return CompletableFuture.completedFuture(false);
            MinecraftServer server = UtilitiesPlatform.getServer();
            if(server == null)
                return CompletableFuture.completedFuture(false);
            CompletableFuture<Boolean> future = new CompletableFuture<>();
            ServerNetworkInfoRequest.sendRequest().thenAccept(serverNetworkInfo -> {
                StringBuilder builder = new StringBuilder();
                builder.append("§8============================================\n");
                List<ServerInfoRequest.ServerInfo> servers = serverNetworkInfo.servers();
                for(int i = 0; i < servers.size(); i++)
                {
                    builder.append(servers.get(i));
                    if(i < servers.size()-1)
                        builder.append("\n");
                }
                builder.append("\n§8============================================");
                ServerPlayerUtilities.printToClientConsole(executor, builder.toString());
                future.complete(true);
            });
            return future;
        });
    }




    @Override
    public boolean money(@NotNull UUID executor)
    {
        ISyncServerBankManager bankManager = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
        ISyncServerBank bank = bankManager.getOrCreatePersonalBank(executor, MoneyItem.getItemID());
        if(bank == null)
        {
            User user = bankManager.getUserByUUID(executor);
            if (user == null) {
                sendMessage(executor, BankSystemTextMessages.getUserNotFoundMessage(executor.toString()));
                return false;
            }
            String playerName = user.getName();
            sendMessage(executor, BankSystemTextMessages.getBankNotFoundMessage(playerName, MoneyItem.getMoneyItemName()));
            return false;
        }
        long balance = bank.getBalance();
        sendMessage(executor, BankSystemTextMessages.getYourBalanceMessage(ServerBank.getFormattedAmountStatic(balance)));
        return true;
    }
    @Override
    public CompletableFuture<Boolean> money_async(@NotNull UUID executor)
    {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(money(executor));
        });
    }


    /** BS-380: the executor's own name always means the executor, also when another stored player has the same name. */
    private static @Nullable User resolveUser(UUID executor, String userName) {
        ISyncServerBankManager bankManager = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
        User self = bankManager.getUserByUUID(executor);
        return self != null && self.getName().equals(userName) ? self : bankManager.getUserByName(userName);
    }
    private static @Nullable ISyncServerBank personalMoneyBank(@Nullable User user) {
        return user == null ? null : BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().getOrCreatePersonalBank(user.getUUID(), MoneyItem.getItemID());
    }

    @Override
    public boolean money_add(@NotNull UUID executor, double amount) {
        String userName = tryGetPlayerName(executor);
        return money_add_user(executor, userName, amount);
    }
    @Override
    public CompletableFuture<Boolean> money_add_async(@NotNull UUID executor, double amount) {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(money_add(executor, amount));
        });
    }





    @Override
    public boolean money_add_user(@NotNull UUID executor, String userName, double amount) {
        if(!isPlayerAdmin(executor))
            return false;
        ISyncServerBank bank = personalMoneyBank(resolveUser(executor, userName));
        if(bank == null)
        {
            ClientConsoleMessagePacket.sendMessageFromMaster(executor, BankSystemTextMessages.getBankNotFoundMessage(userName, MoneyItem.getMoneyItemName()));
            return false;
        }

        BankStatus status = net.kroia.banksystem.banking.ledger.TransactionLedger.withoutRawLog(() -> bank.depositReal(amount)); // BS-254: ADMIN_ADD row below
        if(status == BankStatus.SUCCESS)
            net.kroia.banksystem.banking.ledger.TransactionLedger.logBank(bank, net.kroia.banksystem.api.ledger.LedgerType.ADMIN_ADD, bank.convertToRawAmount(amount),
                    net.kroia.banksystem.banking.ledger.TransactionLedger.admin(executor), "money add " + userName);
        if(status != BankStatus.SUCCESS){
            sendMessage(executor,
                    BankSystemTextMessages.getCantAddMessage(
                            bank.getFormattedAmount(amount),
                            MoneyItem.getMoneyItemName(),
                            userName,
                            status.toString()));
            return false;
        }
        return true;
    }
    @Override
    public CompletableFuture<Boolean> money_add_user_async(@NotNull UUID executor, String userName, double amount) {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(money_add_user(executor, userName, amount));
        });
    }





    @Override
    public boolean money_set(@NotNull UUID executor, double amount) {
        return money_set_user(executor, tryGetPlayerName(executor), amount);
    }
    @Override
    public CompletableFuture<Boolean> money_set_async(@NotNull UUID executor, double amount) {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(money_set(executor, amount));
        });
    }





    @Override
    public boolean money_set_user(@NotNull UUID executor, String userName, double amount) {
        if(!isPlayerAdmin(executor))
            return false;
        ISyncServerBank bank = personalMoneyBank(resolveUser(executor, userName));
        if(bank == null)
        {
            sendMessage(executor, BankSystemTextMessages.getBankNotFoundMessage(userName, MoneyItem.getMoneyItemName()));
            return false;
        }
        long oldBalance = bank.getBalance();
        net.kroia.banksystem.banking.ledger.TransactionLedger.withoutRawLog(() -> bank.setRealBalance(amount)); // BS-254: ADMIN_SET row below
        net.kroia.banksystem.banking.ledger.TransactionLedger.logBank(bank, net.kroia.banksystem.api.ledger.LedgerType.ADMIN_SET, Math.abs(bank.getBalance() - oldBalance),
                net.kroia.banksystem.banking.ledger.TransactionLedger.admin(executor), "money set " + userName + ": " + oldBalance + "->" + bank.getBalance());
        User owner = resolveUser(executor, userName);
        if (owner == null) {
            sendMessage(executor, BankSystemTextMessages.getUserNotFoundMessage(userName));
            return true;
        }
        UUID bankOwner = owner.getUUID();
        String message = BankSystemTextMessages.getSetBalanceMessage(bank.getFormattedAmount(amount), MoneyItem.getMoneyItemName(), userName);
        sendMessage(executor, message);
        if(!executor.equals(bankOwner))
            sendMessage(bankOwner, message);
        return true;
    }
    @Override
    public CompletableFuture<Boolean> money_set_user_async(@NotNull UUID executor, String userName, double amount) {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(money_set_user(executor, userName, amount));
        });
    }




    @Override
    public boolean money_remove(@NotNull UUID executor, double amount) {
        return money_remove_user(executor, tryGetPlayerName(executor), amount);
    }
    @Override
    public CompletableFuture<Boolean> money_remove_async(@NotNull UUID executor, double amount) {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(money_remove(executor, amount));
        });
    }





    @Override
    public boolean money_remove_user(@NotNull UUID executor, String userName, double amount) {
        if(!isPlayerAdmin(executor))
            return false;
        ISyncServerBank bank = personalMoneyBank(resolveUser(executor, userName));
        if(bank == null)
        {
            sendMessage(executor, BankSystemTextMessages.getBankNotFoundMessage(userName, MoneyItem.getMoneyItemName()));
            return false;
        }
        if(bank.getRealBalance() >= amount) {
            if(net.kroia.banksystem.banking.ledger.TransactionLedger.withoutRawLog(() -> bank.withdrawReal(amount)) == BankStatus.SUCCESS) // BS-254: row below
                net.kroia.banksystem.banking.ledger.TransactionLedger.logBank(bank, net.kroia.banksystem.api.ledger.LedgerType.ADMIN_REMOVE, bank.convertToRawAmount(amount),
                        net.kroia.banksystem.banking.ledger.TransactionLedger.admin(executor), "money remove " + userName);
        }
        else {
            sendMessage(executor, BankSystemTextMessages.getNotEnoughInAccountMessage(userName, MoneyItem.getMoneyItemName()));
            return false;
        }
        return true;
    }
    @Override
    public CompletableFuture<Boolean> money_remove_user_async(@NotNull UUID executor, String userName, double amount) {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(money_remove_user(executor, userName, amount));
        });
    }





    @Override
    public boolean money_send_user(@NotNull UUID executor, String toUserName, double amount) {
        String fromUserName = tryGetPlayerName(executor);
        ISyncServerBankManager bankManager = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
        ISyncServerBank fromBank = bankManager.getOrCreatePersonalBank(executor, MoneyItem.getItemID());
        if(fromBank == null)
        {
            sendMessage(executor, BankSystemTextMessages.getBankNotFoundMessage(fromUserName, MoneyItem.getMoneyItemName()));
            return false;
        }
        User toUser = resolveUser(executor, toUserName);
        ISyncServerBank toBank = personalMoneyBank(toUser);
        if(toBank == null)
        {
            sendMessage(executor, BankSystemTextMessages.getBankNotFoundMessage(toUserName, MoneyItem.getMoneyItemName()));
            return false;
        }

        if(fromBank == toBank)
        {
            sendMessage(executor, BankSystemTextMessages.getTransferToSameAccountMessage(MoneyItem.getMoneyItemName()));
            return false;
        }
        // BS-329: the shared payment service checks WITHDRAW, frozen accounts (Task #117), allowed item, auto-accept
        // and the queue limit, and moves the money as a tagged TRANSFER.
        net.kroia.banksystem.banking.payment.PaymentResult result = net.kroia.banksystem.banking.payment.PaymentService.send(
                executor, bankManager.getOrCreatePersonalBankAccount(executor).getAccountNumber(),
                bankManager.getOrCreatePersonalBankAccount(toUser.getUUID()).getAccountNumber(),
                MoneyItem.getItemID(), fromBank.convertToRawAmount(amount));
        switch (result) {
            case PAID:
                return true;
            case QUEUED:
                sendMessage(executor, BankSystemTextMessages.getPaymentResultMessage(result, toUserName,
                        fromBank.getFormattedAmount(amount), MoneyItem.getMoneyItemName()));
                return true;
            case FROZEN:
                return false; // the player was already told
            case NOT_ENOUGH_FUNDS:
                sendMessage(executor, BankSystemTextMessages.getNotEnoughMoneyForTransfer(fromUserName, toUserName, fromBank.getFormattedAmount(amount), MoneyItem.getMoneyItemName()));
                return false;
            default:
                sendMessage(executor, BankSystemTextMessages.getPaymentResultMessage(result, toUserName,
                        fromBank.getFormattedAmount(amount), MoneyItem.getMoneyItemName()));
                return false;
        }
    }
    @Override
    public CompletableFuture<Boolean> money_send_user_async(@NotNull UUID executor, String toUserName, double amount) {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(money_send_user(executor, toUserName, amount));
        });
    }




    @Override
    public boolean money_circulation(@NotNull UUID executor) {
        double circulation = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().getRealMoneyCirculation();
        sendMessage(executor, BankSystemTextMessages.getCirculationMessage(ServerBank.getFormattedAmountStatic(circulation), MoneyItem.getMoneyItemName()));
        return true;
    }
    @Override
    public CompletableFuture<Boolean> money_circulation_async(@NotNull UUID executor) {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(money_circulation(executor));
        });
    }





















    @Override
    public boolean bank_manage(@NotNull UUID executor)
    {
        IServerBankAccount account = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().getOrCreatePersonalBankAccount(executor);
        boolean isAdmin = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().isBanksystemAdmin(executor);

        if(account == null)
        {
            return false;
        }
        ServerPlayer player = ServerPlayerUtilities.getOnlinePlayer(executor);
        SyncOpenGUIPacket.send_openBankAccountScreen(player, player.getUUID(), account.getAccountNumberAsync(), isAdmin);
        return true;
    }
    @Override
    public CompletableFuture<Boolean> bank_manage_async(@NotNull UUID executor)
    {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(bank_manage(executor));
        });
    }




    @Override
    public boolean bank_manage_account(@NotNull UUID executor, String accountName)
    {
        IServerBankAccount account = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().getBankAccountByName(accountName);
        if(account == null)
            return false;

        boolean isAdmin = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().isBanksystemAdmin(executor);
        boolean hasPermission = account.hasUser(executor);
        if(!hasPermission && !isAdmin)
            return false;

        ServerPlayer player = ServerPlayerUtilities.getOnlinePlayer(executor);
        if(player != null)
            SyncOpenGUIPacket.send_openBankAccountScreen(player, player.getUUID(), account.getAccountNumberAsync(), isAdmin);
        return true;
    }
    @Override
    public CompletableFuture<Boolean> bank_manage_account_async(@NotNull UUID executor, String accountName)
    {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(bank_manage_account(executor, accountName));
        });
    }




    @Override
    public boolean bank_manage_account(@NotNull UUID executor, int accountNr)
    {
        IServerBankManager manager =  BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
        IServerBankAccount account = manager.getBankAccount(accountNr);
        if(account == null)
            return false;

        boolean isAdmin = manager.isBanksystemAdmin(executor);
        boolean hasPermission = account.hasUser(executor);
        if(!hasPermission && !isAdmin)
            return false;

        ServerPlayer player = ServerPlayerUtilities.getOnlinePlayer(executor);
        if(player != null)
            SyncOpenGUIPacket.send_openBankAccountScreen(player, player.getUUID(), account.getAccountNumberAsync(), isAdmin);
        return true;
    }
    @Override
    public CompletableFuture<Boolean> bank_manage_account_async(@NotNull UUID executor, int accountNr)
    {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(bank_manage_account(executor, accountNr));
        });
    }




    @Override
    public int bank_create(@NotNull UUID executor, String accountName)
    {
        User user = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().getUserByUUID(executor);
        if(user == null)
        {
            sendMessage(executor, BankSystemTextMessages.getUserNotFoundMessage(tryGetPlayerName(executor)));
            return 0;
        }
        // Task #58 — per-player bank-account cap. -1 = unlimited; 0 = none allowed.
        int accountCap = BACKEND_INSTANCES.SERVER_SETTINGS.PLAYER.MAX_BANK_ACCOUNTS_PER_PLAYER.get();
        if(accountCap >= 0 && BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().countAccountsCreatedBy(executor) >= accountCap)
        {
            sendMessage(executor, BankSystemTextMessages.getCapBankAccountsReachedMessage(accountCap));
            return 0;
        }
        IServerBankAccount account = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().createBankAccount(accountName);
        if(account == null)
        {
            sendMessage(executor, BankSystemTextMessages.getCantCreateBankAccountMessage());
            return 0;
        }
        account.setCreatorUUID(executor); // Task #58 — mark creator for the per-player cap
        boolean isAdmin = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().isBanksystemAdmin(executor);
        account.addUser(user, BankPermission.getAllPermissions());
        ServerBankManager.addDefaultBankSlots(account);
        ServerPlayer player = ServerPlayerUtilities.getOnlinePlayer(executor);
        if(player != null)
        {
            SyncOpenGUIPacket.send_openBankAccountScreen(player, player.getUUID(), account.getAccountNumber(), isAdmin);
            //SyncOpenGUIPacket.send_openBankAccountScreen(player, player.getUUID(), account.getAccountNumber(), isAdmin);
        }
        return account.getAccountNumberAsync();
    }
    @Override
    public CompletableFuture<IAsyncBankAccount> bank_create_async(@NotNull UUID executor, String accountName)
    {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(AsyncBankAccount.createSlaveServerBank(bank_create(executor, accountName)));
        });
    }



    @Override
    public boolean bank_show_user(@NotNull UUID executor, String userName)
    {
        IServerBankManager bankManager = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
        User executorUser = bankManager.getUserByUUID(executor);
        String executorUserName = "";
        if(executorUser != null)
        {
            executorUserName = executorUser.getName();
        }
        if(!executorUserName.equals(userName)) {
            if (!isPlayerAdmin(executor))
                return false;
        }

        User user = resolveUser(executor, userName);
        IServerBankAccount account = user == null ? null : bankManager.getOrCreatePersonalBankAccount(user.getUUID());
        if (account == null) {
            sendMessage(executor, BankSystemTextMessages.getBankNotFoundMessage(userName, MoneyItem.getMoneyItemName()));
            return false;
        }
        sendMessage(executor, account.toJsonString());
        return true;
    }
    @Override
    public CompletableFuture<Boolean> bank_show_user_async(@NotNull UUID executor, String userName)
    {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(bank_show_user(executor, userName));
        });
    }


    public static String tryGetPlayerName(UUID player)
    {

        if(UtilitiesPlatform.getServer() != null) {
            ServerPlayer serverPlayer = ServerPlayerUtilities.getOnlinePlayer(player);
            if (serverPlayer != null) {
                return serverPlayer.getName().getString();
            }
        }
        String playerName;
        if(BACKEND_INSTANCES.SERVER_BANK_MANAGER != null) {
            ISyncServerBankManager serverBankManager = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
            if (serverBankManager != null) {
                User user = serverBankManager.getUserByUUID(player);
                if (user != null) {
                    playerName = user.getName();
                } else
                    playerName = player.toString();
            } else
                playerName = player.toString();
        }
        else
        {
            playerName = player.toString();
        }
        return playerName;
    }
    @Nullable UUID tryGetPlayerUUID(String playerName)
    {
        if(UtilitiesPlatform.getServer() != null) {
            ServerPlayer serverPlayer = ServerPlayerUtilities.getOnlinePlayer(playerName);
            if (serverPlayer != null) {
                return serverPlayer.getUUID();
            }
        }
        UUID playerUUID = null;
        if(BACKEND_INSTANCES.SERVER_BANK_MANAGER != null) {
            ISyncServerBankManager serverBankManager = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
            if (serverBankManager != null) {
                User user = serverBankManager.getUserByName(playerName);
                if (user != null) {
                    playerUUID = user.getUUID();
                }
            }
        }
        return playerUUID;
    }
    public static boolean isPlayerAdmin(UUID player)
    {
        if(BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().isBanksystemAdmin(player))
            return true;
        sendNoAdminMessage(player);
        return false;
    }
    public static final String NO_ADMIN_MESSAGE = "This command can only be used by BankSystem admins!";
    public static void sendNoAdminMessage(UUID executor)
    {
        sendMessage(executor, "§c" + NO_ADMIN_MESSAGE); // SM-312: refusals are red (the packet carries plain text)
    }
    /** Test hook (dev suites only, null otherwise): sees every executor message; the packet itself cannot be read back. */
    public static @Nullable java.util.function.BiConsumer<UUID, String> messageListener_forTesting = null;
    public static void sendMessage(UUID player, String message)
    {
        java.util.function.BiConsumer<UUID, String> listener = messageListener_forTesting;
        if (listener != null)
            listener.accept(player, message);
        ClientConsoleMessagePacket.sendMessageFromMaster(player, message);
    }


}
