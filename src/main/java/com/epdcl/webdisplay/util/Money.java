package com.epdcl.webdisplay.util;

import com.epdcl.webdisplay.exception.InvalidAmountException;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Money is always held as BigDecimal with exactly 2 decimal places (rupees and
 * paise). Binary floating point (double) cannot store most paise values
 * exactly, so 0.10 + 0.20 would not equal 0.30 and balances would drift.
 */
public final class Money {

    public static final int SCALE = 2;
    public static final BigDecimal ZERO = BigDecimal.ZERO.setScale(SCALE);

    /** Largest single amount accepted from a request (fits DECIMAL(19,2) with room for sums). */
    public static final BigDecimal MAX_AMOUNT = new BigDecimal("100000000000.00");

    private Money() { }

    /**
     * Parses an amount sent by a browser or API client ("1500", "1500.5",
     * 1500.50 as a JSON number). Rejects blanks, non-numbers, zero, negatives,
     * more than 2 decimal places and absurdly large values.
     */
    public static BigDecimal parsePositive(Object raw, String what) {
        if (raw == null) {
            throw new InvalidAmountException(what + " is required");
        }
        String text = raw.toString().trim();
        if (text.isEmpty()) {
            throw new InvalidAmountException(what + " is required");
        }
        BigDecimal value;
        try {
            value = new BigDecimal(text);
        } catch (NumberFormatException ex) {
            throw new InvalidAmountException("Invalid " + what.toLowerCase());
        }
        if (value.signum() <= 0) {
            throw new InvalidAmountException(what + " must be greater than zero");
        }
        BigDecimal stripped = value.stripTrailingZeros();
        if (stripped.scale() > SCALE) {
            throw new InvalidAmountException(what + " can have at most 2 decimal places");
        }
        if (value.compareTo(MAX_AMOUNT) > 0) {
            throw new InvalidAmountException(what + " is too large");
        }
        return value.setScale(SCALE, RoundingMode.UNNECESSARY);
    }

    /** Normalises a stored value (null becomes 0.00). */
    public static BigDecimal of(BigDecimal value) {
        return value == null ? ZERO : value.setScale(SCALE, RoundingMode.HALF_UP);
    }

    public static boolean isLess(BigDecimal a, BigDecimal b) {
        return of(a).compareTo(of(b)) < 0;
    }
}
