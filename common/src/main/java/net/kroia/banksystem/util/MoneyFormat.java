package net.kroia.banksystem.util;

import net.kroia.banksystem.BankSystemModSettings;

/**
 * Spec A.6 (v2.1.0) — UI-boundary conversion between the fixed-point money
 * representation (scale {@link BankSystemModSettings#ITEM_FRACTION_SCALE_FACTOR},
 * i.e. raw {@code 12345} = {@code 123.45} currency units) and decimal text.
 * <p>
 * The on-wire / persisted representation stays raw; only parse/format at the UI
 * boundary uses this helper.
 */
public final class MoneyFormat {

    /** Fixed-point scale (100 → 2 decimals). */
    public static final long SCALE = BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR;

    private MoneyFormat() {}

    /**
     * Parse decimal user input ({@code "123.45"}) into raw fixed-point units
     * ({@code 12345}). Accepts up to 2 decimals, {@code '.'} or {@code ','} as
     * separator; grouping apostrophes are ignored. Returns {@code -1} for empty, non-numeric, negative, or
     * more-than-2-decimals input.
     */
    public static long parseToRaw(String text) {
        if (text == null) return -1L;
        String s = text.trim().replace(',', '.').replace("'", "");
        if (s.isEmpty()) return -1L;
        int dot = s.indexOf('.');
        String intPart;
        String fracPart;
        if (dot < 0) {
            intPart = s;
            fracPart = "";
        } else {
            intPart = s.substring(0, dot);
            fracPart = s.substring(dot + 1);
            if (fracPart.indexOf('.') >= 0) return -1L; // second separator
        }
        if (fracPart.length() > 2) return -1L;
        if (intPart.isEmpty() && fracPart.isEmpty()) return -1L;
        if (!intPart.isEmpty() && !intPart.chars().allMatch(Character::isDigit)) return -1L;
        if (!fracPart.isEmpty() && !fracPart.chars().allMatch(Character::isDigit)) return -1L;
        try {
            long whole = intPart.isEmpty() ? 0L : Long.parseLong(intPart);
            long frac = fracPart.isEmpty() ? 0L : Long.parseLong(fracPart);
            if (fracPart.length() == 1) frac *= 10L;
            return Math.addExact(Math.multiplyExact(whole, SCALE), frac);
        } catch (NumberFormatException | ArithmeticException e) {
            return -1L;
        }
    }

    /** The text of an amount input box: plain digits with a point, e.g. {@code 150000} -> {@code "1500.00"}. */
    public static String plain(long raw) {
        return format(raw).replace("'", "");
    }

    /** Format raw fixed-point units ({@code 12345}) as decimal text ({@code "123.45"}).
     *  Digits left of the decimal point are grouped in threes with {@code '} (Swiss style),
     *  e.g. {@code 12230400} → {@code "122'304.00"}.
     */
    public static String format(long raw) {
        boolean neg = raw < 0;
        long abs = Math.abs(raw);
        long whole = abs / SCALE;
        long frac = abs % SCALE;
        String fracStr = frac < 10 ? "0" + frac : String.valueOf(frac);
        // Insert Swiss thousands separators into the integer part.
        String wholeStr = String.valueOf(whole);
        int len = wholeStr.length();
        StringBuilder sb = new StringBuilder();
        int rem = len % 3;
        if (rem > 0) sb.append(wholeStr, 0, rem);
        for (int i = rem; i < len; i += 3) {
            if (sb.length() > 0) sb.append('\'');
            sb.append(wholeStr, i, i + 3);
        }
        return (neg ? "-" : "") + sb + "." + fracStr;
    }
}
