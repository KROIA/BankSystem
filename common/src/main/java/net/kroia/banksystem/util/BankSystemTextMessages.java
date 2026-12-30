package net.kroia.banksystem.util;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.bank.ServerBank;
import net.kroia.banksystem.screen.custom.ATMScreen;
import net.minecraft.network.chat.Component;

public class BankSystemTextMessages {
    private static BankSystemModBackend.Instances BACKEND_INSTANCES;
    private static boolean initialized = false;
    public static void init() {
        if (initialized) {
            return;
        }
        initialized = true;
    }

    private static class Variables
    {
        public static final String AMOUNT = "{amount}";
        public static final String BALANCE = "{balance}";
        public static final String LOCKED_BALANCE = "{locked_balance}";

        public static final String ITEM_NAME = "{item_name}";
        public static final String USER = "{user_name}";
        public static final String RECEIVER = "{receiver}";
        public static final String SENDER = "{sender}";
        public static final String PLAYER = "{player_name}";
        public static final String REASON = "{reason}";
        public static final String ACCOUNT = "{account_number}";
        public static final String COUNT = "{count}";
    }

    private static final String prefix  = "message."+BankSystemMod.MOD_ID+".";


    public static void setBackend(BankSystemModBackend.Instances backend) {
        BankSystemTextMessages.BACKEND_INSTANCES = backend;
    }

    // Task #107: deop could not remove a LuckPerms group grant of banksystem.admin
    private static final Component STILL_ADMIN_VIA_LUCKPERMS_GROUP = Component.translatable(prefix+"still_admin_via_luckperms_group");
    public static String getStillAdminViaLuckPermsGroupMessage(String player)
    {
        return replaceVariable(STILL_ADMIN_VIA_LUCKPERMS_GROUP.getString(), Variables.PLAYER, player);
    }

    private static final Component LUCKPERMS_WRITE_FAILED = Component.translatable(prefix+"luckperms_write_failed");
    public static String getLuckPermsWriteFailedMessage(String node, String player)
    {
        return replaceVariable(LUCKPERMS_WRITE_FAILED.getString().replace("{node}", node), Variables.PLAYER, player);
    }

    // Admin and trust commands (/banksystem op|deop|trust|untrust|manage)
    private static final Component ONLY_FOR_ADMINS = Component.translatable(prefix+"only_for_admins");
    public static String getOnlyForAdminsMessage() { return ONLY_FOR_ADMINS.getString(); }

    private static final Component PLAYER_UUID_NOT_FOUND = Component.translatable(prefix+"player_uuid_not_found");
    public static String getPlayerUUIDNotFoundMessage(String player)
    {
        return replaceVariable(PLAYER_UUID_NOT_FOUND.getString(), Variables.PLAYER, player);
    }

    private static final Component ADMIN_MODE_ON = Component.translatable(prefix+"admin_mode_on");
    private static final Component ADMIN_MODE_OFF = Component.translatable(prefix+"admin_mode_off");
    public static String getAdminModeSetMessage(boolean isAdmin, String player)
    {
        return replaceVariable((isAdmin ? ADMIN_MODE_ON : ADMIN_MODE_OFF).getString(), Variables.PLAYER, player);
    }

    private static final Component SLAVE_ALREADY_TRUSTED = Component.translatable(prefix+"slave_already_trusted");
    private static final Component SLAVE_NOW_TRUSTED = Component.translatable(prefix+"slave_now_trusted");
    private static final Component SLAVE_WAS_NOT_TRUSTED = Component.translatable(prefix+"slave_was_not_trusted");
    private static final Component SLAVE_NO_LONGER_TRUSTED = Component.translatable(prefix+"slave_no_longer_trusted");
    private static final Component SLAVE_NOT_TRUSTED_FOR_WITHDRAW = Component.translatable(prefix+"slave_not_trusted_for_withdraw");
    public static String getSlaveAlreadyTrustedMessage(String slaveID) { return SLAVE_ALREADY_TRUSTED.getString().replace("{slave_id}", slaveID); }
    public static String getSlaveNowTrustedMessage(String slaveID) { return SLAVE_NOW_TRUSTED.getString().replace("{slave_id}", slaveID); }
    public static String getSlaveWasNotTrustedMessage(String slaveID) { return SLAVE_WAS_NOT_TRUSTED.getString().replace("{slave_id}", slaveID); }
    public static String getSlaveNoLongerTrustedMessage(String slaveID) { return SLAVE_NO_LONGER_TRUSTED.getString().replace("{slave_id}", slaveID); }
    public static String getSlaveNotTrustedForWithdrawMessage(String slaveID) { return SLAVE_NOT_TRUSTED_FOR_WITHDRAW.getString().replace("{slave_id}", slaveID); }

    private static final Component MASTER_REQUEST_FAILED = Component.translatable(prefix+"master_request_failed");
    public static String getMasterRequestFailedMessage() { return MASTER_REQUEST_FAILED.getString(); }

    private static final Component TRANSFERED_TO_USER = Component.translatable(prefix+"transferred_to_user");
    public static String getTransferedMessage(String amount, String itemName, String receiver)
    {
        String msg = TRANSFERED_TO_USER.getString();
        msg = replaceVariable(msg, Variables.AMOUNT, amount);
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        msg = replaceVariable(msg, Variables.RECEIVER, receiver);
        return msg;
    }


    private static final Component RECEIVED_FROM_USER = Component.translatable(prefix+"received_from_user");
    public static String getReceivedMessage(String amount, String itemName, String sender)
    {
        String msg = RECEIVED_FROM_USER.getString();
        msg = replaceVariable(msg, Variables.AMOUNT, amount);
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        msg = replaceVariable(msg, Variables.SENDER, sender);
        return msg;
    }

    private static final Component REMOVED_FROM_USER = Component.translatable(prefix+"removed_from_user");
    public static String getRemovedMessage(String amount, String itemName, String user)
    {
        String msg = REMOVED_FROM_USER.getString();
        msg = replaceVariable(msg, Variables.AMOUNT, amount);
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        msg = replaceVariable(msg, Variables.USER, user);
        return msg;
    }
    private static final Component BANK_BALANCE_LOST = Component.translatable(prefix+"bank_balance_lost");
    public static String getBankBalanceLostMessage(String amount, String itemName)
    {
        String msg = BANK_BALANCE_LOST.getString();
        msg = replaceVariable(msg, Variables.AMOUNT, amount);
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }

    private static final Component ADDED_TO_USER = Component.translatable(prefix+"added_to_user");
    public static String getAddedMessage(String amountStr, String itemName, String user)
    {
        String msg = ADDED_TO_USER.getString();
        msg = replaceVariable(msg, Variables.AMOUNT, amountStr);
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        msg = replaceVariable(msg, Variables.USER, user);
        return msg;
    }
    private static final Component CANT_ADD_TO_USER = Component.translatable(prefix+"cant_add_to_user");
    public static String getCantAddMessage(String amountStr, String itemName, String user, String reason)
    {
        String msg = CANT_ADD_TO_USER.getString();
        msg = replaceVariable(msg, Variables.AMOUNT, amountStr);
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        msg = replaceVariable(msg, Variables.USER, user);
        msg = replaceVariable(msg, Variables.REASON, reason);
        return msg;
    }

    private static final Component SET_BALANCE_TO = Component.translatable(prefix+"set_balance_to");
    public static String getSetBalanceMessage(String amountStr, String itemName, String user)
    {
        String msg = SET_BALANCE_TO.getString();
        msg = replaceVariable(msg, Variables.AMOUNT, amountStr);
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        msg = replaceVariable(msg, Variables.USER, user);
        return msg;
    }

    private static final Component PROBLEM_WHILE_TRYING_SET_BALANCE = Component.translatable(prefix+"problem_while_trying_set_balance");
    public static String getProblemWhileTryingSetBalanceMessage(String itemName, String currentBalance, String targetBalance, String lockedBalance, String newLockedBalance)
    {
        String msg = PROBLEM_WHILE_TRYING_SET_BALANCE.getString();
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        msg = replaceVariable(msg, Variables.AMOUNT, targetBalance);
        msg = replaceVariable(msg, Variables.LOCKED_BALANCE, lockedBalance);
        msg = replaceVariable(msg, Variables.BALANCE, currentBalance);
        msg = replaceVariable(msg, Variables.LOCKED_BALANCE, newLockedBalance);
        return msg;
    }

    private static final Component NOT_ENOUGH_TO_TRANSFER = Component.translatable(prefix+"not_enough_to_transfer");
    public static String getNotEnoughMoneyForTransfer(String sender, String receiver, String amount, String itemName)
    {
        String msg = NOT_ENOUGH_TO_TRANSFER.getString();
        msg = replaceVariable(msg, Variables.SENDER, sender);
        msg = replaceVariable(msg, Variables.RECEIVER, receiver);
        msg = replaceVariable(msg, Variables.AMOUNT, amount);
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }

    private static final Component NOT_ENOUGH_IN_ACCOUNT = Component.translatable(prefix+"not_enough_in_account");
    public static String getNotEnoughInAccountMessage(String itemName, String user)
    {
        String msg = NOT_ENOUGH_IN_ACCOUNT.getString();
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        msg = replaceVariable(msg, Variables.USER, user);
        return msg;
    }


    private static final Component TRANSFER_FAILED = Component.translatable(prefix+"transfer_failed");
    public static String getTransferFailedMessage(String sender, String receiver, String amount, String itemName, String reason)
    {
        String msg = TRANSFER_FAILED.getString();
        msg = replaceVariable(msg, Variables.AMOUNT, amount);
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        msg = replaceVariable(msg, Variables.SENDER, sender);
        msg = replaceVariable(msg, Variables.RECEIVER, receiver);
        msg = replaceVariable(msg, Variables.REASON, reason);
        return msg;
    }
    private static final Component TRANSFER_TO_SAME_ACCOUNT = Component.translatable(prefix+"transfer_to_same_account");
    public static String getTransferToSameAccountMessage(String itemName)
    {
        String msg = TRANSFER_TO_SAME_ACCOUNT.getString();
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }


    private static final Component YOUR_BALANCE = Component.translatable(prefix+"your_balance");
    public static String getYourBalanceMessage(String amount)
    {
        String msg = YOUR_BALANCE.getString();
        msg = replaceVariable(msg, Variables.AMOUNT, String.valueOf(amount));
        return msg;
    }

    private static final Component BALANCE = Component.translatable(prefix+"balance");
    public static String getBalanceMessage(String amount)
    {
        String msg = BALANCE.getString();
        msg = replaceVariable(msg, Variables.AMOUNT, String.valueOf(amount));
        return msg;
    }
    private static final Component BALANCE_DETAILED = Component.translatable(prefix+"balance_detailed");

    // (1000 means 10.00 currency units)
    public static String getBalanceDetailedMessage(String balance, String lockedBalance)
    {
        String msg = BALANCE_DETAILED.getString();
        msg = replaceVariable(msg, Variables.AMOUNT, balance);
        msg = replaceVariable(msg, Variables.LOCKED_BALANCE, lockedBalance);
        return msg;
    }


    private static final Component USER_NOT_FOUND = Component.translatable(prefix+"user_not_found");
    public static String getUserNotFoundMessage(String user)
    {
        String msg = USER_NOT_FOUND.getString();
        msg = replaceVariable(msg, Variables.USER, user);
        return msg;
    }
    private static final Component BANKACCOUNT_NOT_FOUND = Component.translatable(prefix+"bankaccount_not_found");
    public static String getBankAccountNotFoundMessage(String user)
    {
        String msg = BANKACCOUNT_NOT_FOUND.getString();
        msg = replaceVariable(msg, Variables.USER, user);
        return msg;
    }

    private static final Component CANT_CREATE_BANK_ACCOUNT = Component.translatable(prefix+"cant_create_bank_account");
    public static String getCantCreateBankAccountMessage()
    {
        return CANT_CREATE_BANK_ACCOUNT.getString();
    }

    // Task #58 (v2.1.1) — per-player cap rejection messages.
    private static final Component CAP_BANK_ACCOUNTS_REACHED = Component.translatable(prefix+"cap_bank_accounts_reached");
    public static String getCapBankAccountsReachedMessage(int limit)
    {
        return replaceVariable(CAP_BANK_ACCOUNTS_REACHED.getString(), Variables.AMOUNT, String.valueOf(limit));
    }
    private static final Component CAP_COMPANIES_REACHED = Component.translatable(prefix+"cap_companies_reached");
    public static String getCapCompaniesReachedMessage(int limit)
    {
        return replaceVariable(CAP_COMPANIES_REACHED.getString(), Variables.AMOUNT, String.valueOf(limit));
    }
    private static final Component CAP_COMPANY_BLOCKED_BY_ACCOUNT_LIMIT = Component.translatable(prefix+"cap_company_blocked_by_account_limit");
    public static String getCapCompanyBlockedByAccountLimitMessage(int limit)
    {
        return replaceVariable(CAP_COMPANY_BLOCKED_BY_ACCOUNT_LIMIT.getString(), Variables.AMOUNT, String.valueOf(limit));
    }

    private static final Component NO_PERMISSION_DEPOSIT = Component.translatable(prefix+"no_permission_deposit");
    private static final Component NO_PERMISSION_WITHDRAW = Component.translatable(prefix+"no_permission_withdraw");
    private static final Component NO_PERMISSION_MANAGE = Component.translatable(prefix+"no_permission_manage");
    public static String getNoBankPermissionMessage(String accountName, BankPermission permission)
    {
        String msg = switch (permission) {
            case DEPOSIT -> NO_PERMISSION_DEPOSIT.getString();
            case WITHDRAW -> NO_PERMISSION_WITHDRAW.getString();
            case MANAGE -> NO_PERMISSION_MANAGE.getString();
        };
        msg = replaceVariable(msg, Variables.ACCOUNT, accountName);
        return msg;
    }

    private static final Component BANK_NOT_FOUND = Component.translatable(prefix+"bank_not_found");
    public static String getBankNotFoundMessage(String user, String itemName)
    {
        String msg = BANK_NOT_FOUND.getString();
        msg = replaceVariable(msg, Variables.USER, user);
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }


    private static final Component BANK_OF = Component.translatable(prefix+"bank_of");
    public static String getBankOfMessage(String user)
    {
        String msg = BANK_OF.getString();
        msg = replaceVariable(msg, Variables.USER, user);
        return msg;
    }


    private static final Component CANT_CREATE_BANK = Component.translatable(prefix+"cant_create_bank");
    public static String getCantCreateBankMessage(String user, String itemName)
    {
        String msg = CANT_CREATE_BANK.getString();
        msg = replaceVariable(msg, Variables.USER, user);
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }
    private static final Component BANK_CREATED = Component.translatable(prefix+"bank_created");
    public static String getBankCreatedMessage(String user, String itemName)
    {
        String msg = BANK_CREATED.getString();
        msg = replaceVariable(msg, Variables.USER, user);
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }

    private static final Component BANK_DELETED = Component.translatable(prefix+"bank_deleted");
    public static String getBankDeletedMessage(String user, String itemName)
    {
        String msg = BANK_DELETED.getString();
        msg = replaceVariable(msg, Variables.USER, user);
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }

    private static final Component BANK_ALREADY_EXISTS = Component.translatable(prefix+"bank_already_exists");
    public static String getBankAlreadyExistsMessage(String user, String itemName)
    {
        String msg = BANK_ALREADY_EXISTS.getString();
        msg = replaceVariable(msg, Variables.USER, user);
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }
    private static final Component MONEY_BANK_ACCESS_HELP = Component.translatable(prefix+"money_bank_access_help");
    public static String getMoneyBankAccessHelpMessage()
    {
        return MONEY_BANK_ACCESS_HELP.getString();
    }


    // Task #110 — audit / alerts
    private static final Component AUDIT_ALERT = Component.translatable(prefix+"audit_alert");
    private static final Component ALERTS_ON = Component.translatable(prefix+"alerts_on");
    private static final Component ALERTS_OFF = Component.translatable(prefix+"alerts_off");
    private static final Component AUDIT_TARGET_NOT_FOUND = Component.translatable(prefix+"audit_target_not_found");
    public static String getAuditAlertMessage(String line) { return AUDIT_ALERT.getString().replace("{message}", line); }
    public static String getAlertsOnMessage() { return ALERTS_ON.getString(); }
    public static String getAlertsOffMessage() { return ALERTS_OFF.getString(); }
    public static String getAuditTargetNotFoundMessage(String target) { return AUDIT_TARGET_NOT_FOUND.getString().replace("{target}", target); }
    // Task #113 — audit report
    private static final Component AUDIT_REPORT_WRITTEN = Component.translatable(prefix+"audit_report_written");
    private static final Component AUDIT_REPORT_ON_MASTER = Component.translatable(prefix+"audit_report_on_master");
    private static final Component AUDIT_REPORT_FAILED = Component.translatable(prefix+"audit_report_failed");
    public static String getAuditReportWrittenMessage(String path, boolean onMaster) {
        return AUDIT_REPORT_WRITTEN.getString().replace("{path}", path) + (onMaster ? " " + AUDIT_REPORT_ON_MASTER.getString() : "");
    }
    public static String getAuditReportFailedMessage() { return AUDIT_REPORT_FAILED.getString(); }

    /** BS-329: caller-facing text for a payment refusal or "queued"; "" for results that need none (OK, PAID, FROZEN: AccountFreeze tells the player). */
    public static String getPaymentResultMessage(net.kroia.banksystem.banking.payment.PaymentResult result,
                                                 String receiver, String amount, String itemName)
    {
        switch (result) {
            case OK, PAID, FROZEN: return "";
            default: break;
        }
        String msg = Component.translatable(prefix+"payment_result_"+result.name().toLowerCase(java.util.Locale.ROOT)).getString();
        msg = replaceVariable(msg, Variables.RECEIVER, receiver);
        msg = replaceVariable(msg, Variables.AMOUNT, amount);
        return replaceVariable(msg, Variables.ITEM_NAME, itemName);
    }

    // BS-337: chat notices about waiting payments
    public static String getPaymentQueuedNotice(String sender, String receiver, String amount, String itemName)
    {
        String msg = Component.translatable(prefix+"payment_notice_queued").getString();
        msg = replaceVariable(msg, Variables.SENDER, sender);
        msg = replaceVariable(msg, Variables.RECEIVER, receiver);
        msg = replaceVariable(msg, Variables.AMOUNT, amount);
        return replaceVariable(msg, Variables.ITEM_NAME, itemName);
    }
    public static String getPaymentAcceptedNotice(String receiver, String amount, String itemName)
    {
        return paymentAnswerNotice("payment_notice_accepted", receiver, amount, itemName);
    }
    public static String getPaymentDeniedNotice(String receiver, String amount, String itemName)
    {
        return paymentAnswerNotice("payment_notice_denied", receiver, amount, itemName);
    }
    private static String paymentAnswerNotice(String key, String receiver, String amount, String itemName)
    {
        String msg = Component.translatable(prefix+key).getString();
        msg = replaceVariable(msg, Variables.RECEIVER, receiver);
        msg = replaceVariable(msg, Variables.AMOUNT, amount);
        return replaceVariable(msg, Variables.ITEM_NAME, itemName);
    }

    // Task #117 — account freeze
    private static final Component ACCOUNT_FROZEN = Component.translatable(prefix+"account_frozen");
    private static final Component ACCOUNT_FREEZE_SET = Component.translatable(prefix+"account_freeze_set");
    private static final Component ACCOUNT_FREEZE_CLEARED = Component.translatable(prefix+"account_freeze_cleared");
    private static final Component ACCOUNT_FREEZE_FAILED = Component.translatable(prefix+"account_freeze_failed");
    public static String getAccountFrozenMessage(int accountNumber)
    {
        return replaceVariable(ACCOUNT_FROZEN.getString(), Variables.ACCOUNT, String.valueOf(accountNumber));
    }
    public static String getUnknownIconMessage()
    {
        return Component.translatable(prefix+"account_icon_unknown").getString();
    }
    public static String getDeleteFrozenAccountMessage(int accountNumber)
    {
        return replaceVariable(Component.translatable(prefix+"delete_frozen_account").getString(), Variables.ACCOUNT, String.valueOf(accountNumber));
    }
    public static String getAccountFreezeSetMessage(int accountNumber)
    {
        return replaceVariable(ACCOUNT_FREEZE_SET.getString(), Variables.ACCOUNT, String.valueOf(accountNumber));
    }
    public static String getAccountFreezeClearedMessage(int accountNumber)
    {
        return replaceVariable(ACCOUNT_FREEZE_CLEARED.getString(), Variables.ACCOUNT, String.valueOf(accountNumber));
    }
    public static String getAccountFreezeFailedMessage(int accountNumber)
    {
        return replaceVariable(ACCOUNT_FREEZE_FAILED.getString(), Variables.ACCOUNT, String.valueOf(accountNumber));
    }

    private static final Component ITEM_NOT_ALLOWED = Component.translatable(prefix+"item_not_allowed");
    public static String getItemNotAllowedMessage(String itemName)
    {
        String msg = ITEM_NOT_ALLOWED.getString();
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }
    private static final Component DEPOSIT_REJECTED_ITEM_CONDITION = Component.translatable(prefix+"deposit_rejected_item_condition");
    /**
     * Message shown when the deposit gate refuses an item because its state-gated
     * components (e.g. spoiled food) don't match what the bank would hand back.
     */
    public static String getDepositRejectedItemConditionMessage(String itemName)
    {
        String msg = DEPOSIT_REJECTED_ITEM_CONDITION.getString();
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }
    private static final Component DEPOSIT_ITEM_UNKNOWN_ON_MASTER = Component.translatable(prefix+"deposit_item_unknown_on_master");
    /**
     * Message shown on a slave when a player tries to deposit an item whose identity is
     * unknown to the master server's registry (e.g. a mod installed only on the slave).
     * Unlike the deposit-gate rejection, such an item can never be banked on this setup at
     * all. Emitted from the deposit action so it fires on every attempt, per player — not
     * from the ID-registration path, which is deduplicated by the slave's negative cache.
     */
    public static String getDepositItemUnknownOnMasterMessage(String itemName)
    {
        String msg = DEPOSIT_ITEM_UNKNOWN_ON_MASTER.getString();
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }
    private static final Component CRAFTING_MISSING_BANK_ITEMS = Component.translatable(prefix+"crafting_missing_bank_items");
    /**
     * Message shown when a bank-assisted craft is aborted because a required
     * ingredient could not be locked in the bank (all-or-nothing deduction).
     */
    public static String getCraftingMissingBankItemsMessage(String itemName)
    {
        String msg = CRAFTING_MISSING_BANK_ITEMS.getString();
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }
    private static final Component CRAFTING_DEPOSIT_FALLBACK = Component.translatable(prefix+"crafting_deposit_fallback");
    /**
     * Message shown when the crafted output could not be auto-deposited into the
     * bank and was handed to the player inventory instead (never blocked, never
     * silently dropped).
     */
    public static String getCraftingDepositFallbackMessage(String itemName)
    {
        String msg = CRAFTING_DEPOSIT_FALLBACK.getString();
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }
    // BS-267: a transfer whose outcome stayed unknown (parked for an admin)
    private static final Component TRANSFER_UNCONFIRMED = Component.translatable(prefix+"transfer_unconfirmed");
    public static String getTransferUnconfirmedMessage(String transferId) {
        return TRANSFER_UNCONFIRMED.getString().replace("{transfer_id}", transferId);
    }
    // BS-267: admin reset of a locked balance on an account with open parked transfers
    private static final Component RESET_LOCK_PARKED = Component.translatable(prefix+"reset_lock_parked_transfers");
    public static String getResetLockParkedMessage(int accountNumber, int count, String transferIds) {
        return RESET_LOCK_PARKED.getString().replace("{account_number}", String.valueOf(accountNumber))
                .replace("{count}", String.valueOf(count)).replace("{transfer_ids}", transferIds);
    }
    private static final Component ITEM_NOT_ALLOWED_FAILED = Component.translatable(prefix+"item_not_allowed_failed");
    public static String getItemNotAllowedFailedMessage(String itemName)
    {
        String msg = ITEM_NOT_ALLOWED_FAILED.getString();
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }
    // Task #57: disallow-item chat feedback (cleared-holders summary + per-account rows + more).
    private static final Component DISALLOW_CLEARED_SUMMARY = Component.translatable(prefix+"disallow_cleared_summary");
    public static String getDisallowClearedSummaryMessage(String itemName, int count, String amount)
    {
        String msg = DISALLOW_CLEARED_SUMMARY.getString();
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        msg = replaceVariable(msg, Variables.COUNT, Integer.toString(count));
        msg = replaceVariable(msg, Variables.AMOUNT, amount);
        return msg;
    }
    private static final Component DISALLOW_CLEARED_ROW = Component.translatable(prefix+"disallow_cleared_row");
    public static String getDisallowClearedRowMessage(int accountNr, String ownerName, String balance, String locked)
    {
        String msg = DISALLOW_CLEARED_ROW.getString();
        msg = replaceVariable(msg, Variables.ACCOUNT, Integer.toString(accountNr));
        msg = replaceVariable(msg, Variables.USER, ownerName);
        msg = replaceVariable(msg, Variables.BALANCE, balance);
        msg = replaceVariable(msg, Variables.LOCKED_BALANCE, locked);
        return msg;
    }
    private static final Component DISALLOW_CLEARED_MORE = Component.translatable(prefix+"disallow_cleared_more");
    public static String getDisallowClearedMoreMessage(int count)
    {
        String msg = DISALLOW_CLEARED_MORE.getString();
        msg = replaceVariable(msg, Variables.COUNT, Integer.toString(count));
        return msg;
    }
    // Task #57b: currency-ban company/schedule cleanup summary (capped; console has full dump).
    private static final Component CURRENCY_BAN_SUMMARY = Component.translatable(prefix+"currency_ban_summary");
    public static String getCurrencyBanSummaryMessage(int companyCount, int scheduleCount, String companyNames)
    {
        String msg = CURRENCY_BAN_SUMMARY.getString();
        msg = replaceVariable(msg, Variables.COUNT, Integer.toString(companyCount));
        msg = replaceVariable(msg, Variables.AMOUNT, Integer.toString(scheduleCount));
        msg = replaceVariable(msg, Variables.ITEM_NAME, companyNames);
        return msg;
    }
    private static final Component ITEM_NOW_ALLOWED = Component.translatable(prefix+"item_now_allowed");
    public static String getItemNowAllowedMessage(String itemName, String smallestAmount)
    {
        String msg = ITEM_NOW_ALLOWED.getString();
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        msg = replaceVariable(msg, Variables.AMOUNT, smallestAmount);
        return msg;
    }
    private static final Component ITEM_NOW_ALLOWED_FAILED = Component.translatable(prefix+"item_now_allowed_failed");
    public static String getItemNowAllowedFailedMessage(String itemName)
    {
        String msg = ITEM_NOW_ALLOWED_FAILED.getString();
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }

    private static final Component ITEM_ALREADY_ALLOWED = Component.translatable(prefix+"item_already_allowed");
    public static String getItemAlreadyAllowedMessage(String itemName)
    {
        String msg = ITEM_ALREADY_ALLOWED.getString();
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }
    private static final Component INVALID_ITEM_ID = Component.translatable(prefix+"invalid_item_id");
    public static String getInvalidItemIDMessage(String itemName)
    {
        String msg = INVALID_ITEM_ID.getString();
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }

    private static final Component NO_ITEM_IN_HAND = Component.translatable(prefix+"no_item_in_hand");
    public static String getNoItemInHandMessage()
    {
        String msg = NO_ITEM_IN_HAND.getString();
        return msg;
    }



    private static final Component CIRCULATION = Component.translatable(prefix+"circulation");
    public static String getCirculationMessage(String amount, String itemName)
    {
        String msg = CIRCULATION.getString();
        msg = replaceVariable(msg, Variables.AMOUNT, amount);
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }

    private static final Component CURRENCY = Component.translatable("item."+BankSystemMod.MOD_ID+".currency");
    public static String getCurrencyName()
    {
        return CURRENCY.getString();
    }



    private static final Component ITEMINFO_WIDGET_TOTAL_SUPLY = Component.translatable("gui."+BankSystemMod.MOD_ID+".iteminfo_widget.total_supply");
    public static String getItemInfoWidgetTotalSuplyMessage(String suply)
    {
        String msg = ITEMINFO_WIDGET_TOTAL_SUPLY.getString();
        msg = replaceVariable(msg, Variables.AMOUNT, suply);
        return msg;
    }
    private static final Component ITEMINFO_WIDGET_TOTAL_LOCKED = Component.translatable("gui."+BankSystemMod.MOD_ID+".iteminfo_widget.total_locked");
    public static String getItemInfoWidgetTotalLockedMessage(String locked)
    {
        String msg = ITEMINFO_WIDGET_TOTAL_LOCKED.getString();
        msg = replaceVariable(msg, Variables.AMOUNT, locked);
        return msg;
    }


    private static final Component BANK_ACCOUNT_MANAGEMENT_ITEM_ASK_REMOVE_TILE = Component.translatable("gui."+BankSystemMod.MOD_ID+".bank_account_management_item.ask_remove_title");
    public static String getBankAccountManagementItemAskRemoveTitleMessage(String itemName)
    {
        String msg = BANK_ACCOUNT_MANAGEMENT_ITEM_ASK_REMOVE_TILE.getString();
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }

    private static final Component BANK_ACCOUNT_MANAGEMENT_ITEM_ASK_REMOVE_MSG = Component.translatable("gui."+BankSystemMod.MOD_ID+".bank_account_management_item.ask_remove_message");
    public static String getBankAccountManagementItemAskRemoveMessage(String itemName, int accountNumber)
    {
        String  msg = BANK_ACCOUNT_MANAGEMENT_ITEM_ASK_REMOVE_MSG.getString();
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        msg = replaceVariable(msg, Variables.ACCOUNT, String.valueOf(accountNumber));
        msg = replaceVariable(msg, Variables.ITEM_NAME, itemName);
        return msg;
    }

    private static final Component DELETE_ACCOUNT_ASK_POPUP_TITLE = Component.translatable("gui."+BankSystemMod.MOD_ID+".bank_account_management_screen.delete_account_ask_popup_title");
    public static String getDeleteAccountAskPopupTitleMessage(String accountName)
    {
        String msg = DELETE_ACCOUNT_ASK_POPUP_TITLE.getString();
        msg = replaceVariable(msg, Variables.ACCOUNT, accountName);
        return msg;
    }
    private static final Component DELETE_ACCOUNT_ASK_POPUP_MESSAGE = Component.translatable("gui."+BankSystemMod.MOD_ID+".bank_account_management_screen.delete_account_ask_popup_message");
    public static String getDeleteAccountAskPopupMessage(String accountName)
    {
        String msg = DELETE_ACCOUNT_ASK_POPUP_MESSAGE.getString();
        msg = replaceVariable(msg, Variables.ACCOUNT, accountName);
        return msg;
    }


    private static final Component BANK_ACCOUNT_MANAGEMENT_BANK_OWNER = Component.translatable("gui."+BankSystemMod.MOD_ID+".bank_account_management_item.account_number");
    public static String getBankAccountManagementBankOwnerMessage(int accountNumber)
    {
        String msg = BANK_ACCOUNT_MANAGEMENT_BANK_OWNER.getString();
        msg = replaceVariable(msg, Variables.ACCOUNT, String.valueOf(accountNumber));
        return msg;
    }

    private static final Component BANK_SETTING_START_BALANCE_SET = Component.translatable(prefix+"bank_setting_start_balance_set");
    public static String getBankSettingStartBalanceSetMessage(String amount)
    {
        String msg = BANK_SETTING_START_BALANCE_SET.getString();
        msg = replaceVariable(msg, Variables.AMOUNT, String.valueOf(amount));
        return msg;
    }

    private static final Component BANK_DATA_SAVED = Component.translatable(prefix+"bank_data_saved");
    public static String getBankDataSavedMessage()
    {
        return BANK_DATA_SAVED.getString();
    }

    private static final Component BANK_DATA_SAVE_FAILED = Component.translatable(prefix+"bank_data_save_failed");
    public static String getBankDataSaveFailedMessage()
    {
        return BANK_DATA_SAVE_FAILED.getString();
    }

    private static final Component BANK_DATA_LOAD_FAILED = Component.translatable(prefix+"bank_data_load_failed");
    public static String getBankDataLoadFailedMessage()
    {
        return BANK_DATA_LOAD_FAILED.getString();
    }

    private static final Component BANK_DATA_LOADED = Component.translatable(prefix+"bank_data_loaded");
    public static String getBankDataLoadedMessage()
    {
        return BANK_DATA_LOADED.getString();
    }


    private static final Component NEED_CREATIVE_MODE_FOR_THIS_SCREEN = Component.translatable(prefix+"need_creative_mode_for_this_screen");
    public static String getNeedCreativeModeForThisScreenMessage()
    {
        return NEED_CREATIVE_MODE_FOR_THIS_SCREEN.getString();
    }


    private static final Component ATM_SUM_TEXT = Component.translatable(ATMScreen.COMPONENT_STR_START + "sum_text");
    public static String getATMSumTextMessage(long sum)
    {
        String msg = ATM_SUM_TEXT.getString();
        String normalized = ServerBank.getFormattedAmountStatic(sum);
        msg = replaceVariable(msg, Variables.AMOUNT, normalized);
        return msg;
    }

    private static final Component ATM_AVAILABLE_TEXT = Component.translatable(ATMScreen.COMPONENT_STR_START + "available_text");
    public static String getATMAvailableTextMessage(long sum)
    {
        String msg = ATM_AVAILABLE_TEXT.getString();
        String normalized = ServerBank.getFormattedAmountStatic(sum);
        msg = replaceVariable(msg, Variables.AMOUNT, normalized);
        return msg;
    }

    private static final Component ATM_NOT_ENOUGH_BALANCE_TEXT = Component.translatable(ATMScreen.COMPONENT_STR_START + "not_enough_money_in_bank");
    public static String getATMNotEnoughBalance(long sum)
    {
        String msg = ATM_NOT_ENOUGH_BALANCE_TEXT.getString();
        String normalized = ServerBank.getFormattedAmountStatic(sum);
        msg = replaceVariable(msg, Variables.AMOUNT, normalized);
        return msg;
    }



    //--------------------------------------------------------------------------------------------------------
    // Helper methods
    //--------------------------------------------------------------------------------------------------------

    private static String replaceVariable(String message, String variable, String replacement)
    {
        if(!message.contains(variable))
        {
            // BACKEND_INSTANCES is always initialized before replaceVariable is called
            BACKEND_INSTANCES.LOGGER.debug("[BankSystemTextMessages] Message: \""+message+"\" does not contain variable: \""+variable+"\" which should be replaced with: \""+replacement+"\"");
            return message;
            //throw new IllegalArgumentException("Message: \""+message+"\" does not contain variable: \""+variable+"\" which should be replaced with: \""+replacement+"\"");
        }
        // Replace first occurrence of variable
        int indexOccurrence = message.indexOf(variable);
        return message.substring(0, indexOccurrence) + replacement + message.substring(indexOccurrence + variable.length());
    }
}
