package net.kroia.banksystem.banking.payment;

/**
 * BS-329: outcome of a {@link PaymentService} call. The name (lower case) is the lang key suffix
 * {@code message.banksystem.payment_result_<name>} used by {@code BankSystemTextMessages#getPaymentResultMessage};
 * the GUI can translate the same keys.
 */
public enum PaymentResult {
    /** Operation done (accept, deny, cancel, order create/edit/pause/delete). */
    OK,
    /** The payment arrived at once. */
    PAID,
    /** The payment waits in the recipient's queue, funds reserved on the sender. */
    QUEUED,
    INVALID_AMOUNT,
    /** Bad interval or run count of a standing order. */
    INVALID_ORDER,
    NO_SENDER_ACCOUNT,
    NO_TARGET_ACCOUNT,
    SAME_ACCOUNT,
    /** The player lacks WITHDRAW (send, cancel, orders) or DEPOSIT (accept, deny) on the account. */
    NO_PERMISSION,
    /** Sender or recipient account is frozen (the player was already told by AccountFreeze). */
    FROZEN,
    ITEM_NOT_ALLOWED,
    QUEUE_FULL,
    NOT_ENOUGH_FUNDS,
    /** Unknown queued payment or standing order id. */
    NOT_FOUND,
    /** Accept found no reserve on the sender any more; the entry was dropped. */
    RESERVE_LOST,
    FAILED;

    public boolean isSuccess() {
        return this == OK || this == PAID || this == QUEUED;
    }
}
