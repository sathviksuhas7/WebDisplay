package com.epdcl.webdisplay.service.security.scam;

import java.math.BigDecimal;
import java.util.List;

/**
 * Thrown inside the transfer transaction (before any money moves and before a
 * one-time code is sent) when the transfer needs the Scam Shield questions and
 * no valid answered check was supplied. The transaction rolls back; the
 * controller then issues a PENDING check in its own transaction and asks the
 * customer the questions (HTTP 428, code SCAM_CHECK_REQUIRED).
 *
 * Carries the sender / recipient / amount exactly as the transfer validated
 * them, so the check is bound to what the server checked, not to what the
 * browser sent.
 */
public class ScamCheckRequiredException extends RuntimeException {

    private final List<String> reasons;
    private final Long senderAccountId;
    private final String recipientAccountNumber;
    private final BigDecimal amount;

    public ScamCheckRequiredException(List<String> reasons, Long senderAccountId,
                                      String recipientAccountNumber, BigDecimal amount) {
        super("Please answer the safety questions before this transfer.");
        this.reasons = List.copyOf(reasons);
        this.senderAccountId = senderAccountId;
        this.recipientAccountNumber = recipientAccountNumber;
        this.amount = amount;
    }

    public List<String> getReasons() { return reasons; }
    public Long getSenderAccountId() { return senderAccountId; }
    public String getRecipientAccountNumber() { return recipientAccountNumber; }
    public BigDecimal getAmount() { return amount; }
}
