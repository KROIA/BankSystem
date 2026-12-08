package net.kroia.banksystem.integration.computercraft.settings;

import java.util.Locale;

/**
 * A right the owner can give the scripts of a computer block on one account. READ is implied by every other right
 * (an account with any right is "exposed"). Each block kind offers its own subset.
 */
public enum InterfaceRight {
    READ, DEPOSIT, WITHDRAW, TRANSFER, TRADE;

    /** The word used in refusal texts and lang keys, e.g. "deposit". */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }
}
