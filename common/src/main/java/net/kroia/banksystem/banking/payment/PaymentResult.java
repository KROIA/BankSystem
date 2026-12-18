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
    /** BS-330: the card does not exist (deleted, or its account is gone). */
    CARD_NOT_FOUND,
    /** BS-330: the card is switched off. */
    CARD_DISABLED,
    /** BS-330: the paying player is not listed on the card. */
    CARD_NOT_USER,
    /** BS-330: the card has no limit entry for the item. */
    CARD_ITEM_NOT_ALLOWED,
    /** BS-330: used + amount would pass the card's limit for the item. */
    CARD_LIMIT,
    /** BS-330: card settings refused (bad name, limit, period, too many entries, user not an account member). */
    CARD_INVALID,
    FAILED,
    /** BS-341: the player is not (any more) a member of the card's account: no card info. */
    CARD_NOT_MEMBER;

    public boolean isSuccess() {
        return this == OK || this == PAID || this == QUEUED;
    }
}
