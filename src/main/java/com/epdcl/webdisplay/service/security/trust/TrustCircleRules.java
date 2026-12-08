package com.epdcl.webdisplay.service.security.trust;

import com.epdcl.webdisplay.entity.TrustedPerson;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HexFormat;

/**
 * Pure TrustCircle rules (no database), so every decision is unit-tested.
 *
 * Effective state of a relationship, from its stored status and times:
 *   INVITED       invitation sent, not answered yet (no protection)
 *   ACTIVATING    accepted, inside the 24-hour cooling period (no protection yet)
 *   ACTIVE        transfers above the threshold need approval
 *   STEPPED_DOWN  the trusted person withdrew: transfers above the threshold are
 *                 BLOCKED (protection is not silently dropped) until the
 *                 customer sets up someone new or the 24-hour opt-out finishes
 *   ENDED / DECLINED / CANCELLED   no effect
 */
public final class TrustCircleRules {

    public static final String ACTIVATING = "ACTIVATING";

    private TrustCircleRules() { }

    public static String effectiveState(TrustedPerson r, LocalDateTime now) {
        String s = r.getStatus();
        if (TrustedPerson.ACTIVE.equals(s) || TrustedPerson.STEPPED_DOWN.equals(s)) {
            if (r.getRemovalAt() != null && !now.isBefore(r.getRemovalAt())) {
                return TrustedPerson.ENDED;
            }
            if (TrustedPerson.STEPPED_DOWN.equals(s)) {
                return TrustedPerson.STEPPED_DOWN;
            }
            if (r.getActivatesAt() == null || now.isBefore(r.getActivatesAt())) {
                return ACTIVATING;
            }
            return TrustedPerson.ACTIVE;
        }
        return s;
    }

    /** The threshold in force now (a pending change applies once its 24 hours have passed). */
    public static BigDecimal effectiveThreshold(TrustedPerson r, LocalDateTime now) {
        if (r.getPendingThreshold() != null && r.getPendingThresholdAt() != null
                && !now.isBefore(r.getPendingThresholdAt())) {
            return r.getPendingThreshold();
        }
        return r.getThreshold();
    }

    /** RBI draft: transactions BEYOND the customer's threshold. Equal to the threshold needs no approval. */
    public static boolean needsApproval(BigDecimal amount, BigDecimal threshold) {
        return amount.compareTo(threshold) > 0;
    }

    /** RBI draft: a trusted person is a natural person aged 18 years or above. No date of birth = not eligible. */
    public static boolean isAdult(LocalDate dateOfBirth, LocalDate today) {
        return dateOfBirth != null && !dateOfBirth.plusYears(18).isAfter(today);
    }

    /**
     * An Indian mobile number in a normalised form (10 digits, starting 6-9), or
     * null if missing / not a usable mobile number. Only digits, spaces, hyphens,
     * parentheses and one leading "+" are allowed (letters or other characters
     * make it invalid); then a +91, 91 or 0 prefix is accepted.
     */
    public static String normalMobile(String phone) {
        if (phone == null) return null;
        String t = phone.trim();
        if (!t.matches("\\+?[0-9 ()\\-]+")) return null;
        String d = t.replaceAll("\\D", "");
        if (d.length() == 12 && d.startsWith("91")) d = d.substring(2);
        else if (d.length() == 11 && d.startsWith("0")) d = d.substring(1);
        return d.matches("[6-9]\\d{9}") ? d : null;
    }

    /** Both numbers valid mobiles AND equal. Callers must first require both to be valid. */
    public static boolean samePhone(String a, String b) {
        String x = normalMobile(a);
        String y = normalMobile(b);
        return x != null && x.equals(y);
    }

    /** After approval the transfer must be finished within min(decision + validity, the one-hour deadline). */
    public static LocalDateTime approvedUntil(LocalDateTime decidedAt, LocalDateTime deadline, int validMinutes) {
        LocalDateTime plus = decidedAt.plusMinutes(validMinutes);
        return plus.isBefore(deadline) ? plus : deadline;
    }

    /** Binds an approval to one exact transfer, including its request ID (Idempotency-Key). */
    public static String binding(Long senderAccountId, Long recipientAccountId, BigDecimal amount, String idempotencyKey) {
        String material = "trustcircle|" + senderAccountId + "|" + recipientAccountId + "|"
                + amount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString() + "|" + idempotencyKey;
        return sha256(material);
    }

    /**
     * Binding for the trusted person's own one-time code: "TC" + hash, 64 chars.
     * The upper-case "TC" prefix can never collide with a transfer code binding
     * (lower-case hex), which keeps the two kinds of codes separate.
     */
    public static String otpBinding(String approvalId) {
        return "TC" + sha256("trustcircle-approval|" + approvalId).substring(0, 62);
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
