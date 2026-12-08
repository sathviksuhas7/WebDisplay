package com.epdcl.webdisplay.service.security.trust;

import java.math.BigDecimal;

/**
 * Thrown inside the transfer transaction (before any money moves and before a
 * one-time code is sent) when the transfer is above the customer's TrustCircle
 * threshold and no valid approval was supplied. The transaction rolls back;
 * the controller then creates (or reuses) the approval request in its own
 * transaction and answers HTTP 428 with code TRUSTED_APPROVAL_REQUIRED.
 *
 * Carries the transfer exactly as the service validated it.
 */
public class TrustedApprovalRequiredException extends RuntimeException {

    private final Long relationshipId;
    private final Long senderAccountId;
    private final Long recipientAccountId;
    private final String recipientAccountNumber;
    private final String recipientName;
    private final BigDecimal amount;
    private final String idempotencyKey;
    private final BigDecimal threshold;

    public TrustedApprovalRequiredException(Long relationshipId, Long senderAccountId, Long recipientAccountId,
                                            String recipientAccountNumber, String recipientName, BigDecimal amount,
                                            String idempotencyKey, BigDecimal threshold) {
        super("This payment needs your trusted person's approval.");
        this.relationshipId = relationshipId;
        this.senderAccountId = senderAccountId;
        this.recipientAccountId = recipientAccountId;
        this.recipientAccountNumber = recipientAccountNumber;
        this.recipientName = recipientName;
        this.amount = amount;
        this.idempotencyKey = idempotencyKey;
        this.threshold = threshold;
    }

    public Long getRelationshipId() { return relationshipId; }
    public Long getSenderAccountId() { return senderAccountId; }
    public Long getRecipientAccountId() { return recipientAccountId; }
    public String getRecipientAccountNumber() { return recipientAccountNumber; }
    public String getRecipientName() { return recipientName; }
    public BigDecimal getAmount() { return amount; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public BigDecimal getThreshold() { return threshold; }
}
