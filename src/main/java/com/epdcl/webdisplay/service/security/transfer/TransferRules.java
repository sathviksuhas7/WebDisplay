package com.epdcl.webdisplay.service.security.transfer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The transfer decisions, kept free of Spring and the database so they are easy
 * to read and to test:
 *
 *  1. when a one-time code (OTP) is required, and why (shown to the customer);
 *  2. a transparent risk score that decides whether staff should review the
 *     transfer afterwards. Every point comes with a plain-language reason, so
 *     a reviewer sees exactly why a transfer was flagged.
 */
public final class TransferRules {

    private TransferRules() { }

    // ------------------------------------------------------------ OTP

    /** Customer-facing reasons why this transfer needs a one-time code (empty = none needed). */
    public static List<String> otpReasons(boolean newRecipient, BigDecimal amount, BigDecimal otpThreshold) {
        List<String> reasons = new ArrayList<>();
        if (newRecipient) {
            reasons.add("This is your first transfer to this account.");
        }
        if (amount.compareTo(otpThreshold) >= 0) {
            reasons.add("Transfers of " + rupees(otpThreshold) + " or more need a one-time code.");
        }
        return reasons;
    }

    // ------------------------------------------------------------ Scam Shield

    /**
     * Why this transfer needs the Scam Shield safety questions (empty = none).
     * Uses only facts known BEFORE the money moves. Small payments to people the
     * customer has paid before never get the questions.
     */
    public static List<String> scamCheckReasons(boolean newRecipient, BigDecimal amount, BigDecimal balanceBefore,
                                                boolean recentSecurityChange,
                                                BigDecimal otpThreshold, BigDecimal reviewThreshold) {
        List<String> reasons = new ArrayList<>();
        BigDecimal half = otpThreshold.divide(BigDecimal.valueOf(2), 2, RoundingMode.HALF_UP);
        if (newRecipient && amount.compareTo(otpThreshold) >= 0) {
            reasons.add("First payment of " + rupees(amount) + " to this account.");
        }
        if (amount.compareTo(reviewThreshold) >= 0) {
            reasons.add(rupees(amount) + " is a large amount.");
        }
        if (balanceBefore != null && balanceBefore.signum() > 0 && amount.compareTo(half) >= 0
                && amount.multiply(BigDecimal.TEN).compareTo(balanceBefore.multiply(BigDecimal.valueOf(9))) >= 0) {
            reasons.add("This moves almost all of your balance.");
        }
        // Same amount condition as the AFTER_SECURITY_CHANGE risk rule, so small
        // everyday payments are never interrupted.
        if (recentSecurityChange && amount.compareTo(half) >= 0) {
            reasons.add("Your phone, e-mail or password changed, or sign-in was locked, in the last 24 hours.");
        }
        return reasons;
    }

    // ------------------------------------------------------------ risk

    /** Facts about one transfer, gathered while the accounts are locked. */
    public record Signals(
            BigDecimal amount,
            BigDecimal balanceBefore,
            boolean newRecipient,
            int earlierTransfersLast10Minutes,
            long accountAgeDays,
            boolean recentSecurityChange,
            BigDecimal otpThreshold,
            BigDecimal reviewThreshold) { }

    public record Reason(String code, int points, String text) { }

    public record Assessment(int score, List<Reason> reasons, boolean flagged) {
        public String reasonsText() {
            StringBuilder sb = new StringBuilder();
            for (Reason r : reasons) {
                if (sb.length() > 0) sb.append(" | ");
                sb.append(r.code()).append(" (+").append(r.points()).append("): ").append(r.text());
            }
            return sb.toString();
        }
    }

    /** Score at or above which a transfer goes to the staff review queue. */
    public static final int FLAG_SCORE = 50;

    /** The 3rd transfer from one account within 10 minutes is flagged. */
    public static final int RAPID_TRANSFER_COUNT = 3;

    public static Assessment assess(Signals s) {
        List<Reason> reasons = new ArrayList<>();
        BigDecimal half = s.otpThreshold().divide(BigDecimal.valueOf(2), 2, RoundingMode.HALF_UP);
        boolean large = s.amount().compareTo(s.reviewThreshold()) >= 0;

        if (large) {
            reasons.add(new Reason("LARGE_AMOUNT", 60,
                    rupees(s.amount()) + " is at or above the review threshold of " + rupees(s.reviewThreshold()) + "."));
        }
        if (s.newRecipient() && s.amount().compareTo(s.otpThreshold()) >= 0) {
            reasons.add(new Reason("NEW_RECIPIENT_HIGH_VALUE", 25,
                    "First transfer to this recipient, for " + rupees(s.amount()) + "."));
        }
        // Several transfers in a few minutes is a classic sign of an account being
        // emptied in pieces to stay under the limits: flags on its own.
        if (s.earlierTransfersLast10Minutes() >= RAPID_TRANSFER_COUNT - 1) {
            reasons.add(new Reason("RAPID_TRANSFERS", 50,
                    "Transfer number " + (s.earlierTransfersLast10Minutes() + 1) + " from this account within 10 minutes."));
        }
        if (s.balanceBefore().signum() > 0 && s.amount().compareTo(half) >= 0
                && s.amount().multiply(BigDecimal.TEN).compareTo(s.balanceBefore().multiply(BigDecimal.valueOf(9))) >= 0) {
            reasons.add(new Reason("EMPTIES_ACCOUNT", 20,
                    "Moves 90% or more of the available balance (" + rupees(s.balanceBefore()) + ")."));
        }
        if (s.accountAgeDays() < 7 && s.amount().compareTo(s.otpThreshold()) >= 0) {
            reasons.add(new Reason("NEW_ACCOUNT", 15,
                    "Account opened " + s.accountAgeDays() + " day(s) ago."));
        }
        if (s.recentSecurityChange() && s.amount().compareTo(half) >= 0) {
            reasons.add(new Reason("AFTER_SECURITY_CHANGE", 30,
                    "Phone, e-mail or password changed, or sign-in was locked, in the last 24 hours."));
        }

        int score = reasons.stream().mapToInt(Reason::points).sum();
        return new Assessment(Math.min(score, 100), List.copyOf(reasons), large || score >= FLAG_SCORE);
    }

    public static String rupees(BigDecimal amount) {
        NumberFormat f = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("en-IN"));
        return f.format(amount);
    }
}
