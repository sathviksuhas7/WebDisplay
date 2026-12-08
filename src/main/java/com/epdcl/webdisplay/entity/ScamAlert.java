package com.epdcl.webdisplay.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * A customer answered "Yes" to a Scam Shield question. No money moved.
 *
 * While OPEN and cooling_until is in the future the customer cannot pay new
 * recipients, or the recipient named here. A bank manager CLEARS the alert
 * (after calling the customer; ends this alert's cooling-off) or ESCALATES it
 * (freezes outgoing transfers on the sender's account). Each alert is handled
 * on its own: closing one never lifts another.
 */
@Entity
@Table(name = "scam_alerts")
public class ScamAlert {

    public static final String OPEN = "OPEN";
    public static final String CLEARED = "CLEARED";
    public static final String ESCALATED = "ESCALATED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "check_id", nullable = false, length = 36, updatable = false)
    private String checkId;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "sender_account_id", nullable = false)
    private Long senderAccountId;

    @Column(name = "sender_account_number", nullable = false, length = 30)
    private String senderAccountNumber;

    @Column(name = "sender_name", length = 150)
    private String senderName;

    @Column(name = "recipient_account_number", nullable = false, length = 30)
    private String recipientAccountNumber;

    @Column(name = "recipient_name", length = 150)
    private String recipientName;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(name = "answered_yes", nullable = false, length = 100)
    private String answeredYes;

    @Column(nullable = false, length = 12)
    private String status = OPEN;

    @Column(name = "cooling_until", nullable = false)
    private LocalDateTime coolingUntil;

    @Column(name = "reviewed_by", length = 100)
    private String reviewedBy;

    @Column(name = "review_note", length = 500)
    private String reviewNote;

    @Column(name = "reviewed_at")
    private LocalDateTime reviewedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }

    public Long getId() { return id; }
    public String getCheckId() { return checkId; }
    public void setCheckId(String checkId) { this.checkId = checkId; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getSenderAccountId() { return senderAccountId; }
    public void setSenderAccountId(Long senderAccountId) { this.senderAccountId = senderAccountId; }
    public String getSenderAccountNumber() { return senderAccountNumber; }
    public void setSenderAccountNumber(String senderAccountNumber) { this.senderAccountNumber = senderAccountNumber; }
    public String getSenderName() { return senderName; }
    public void setSenderName(String senderName) { this.senderName = senderName; }
    public String getRecipientAccountNumber() { return recipientAccountNumber; }
    public void setRecipientAccountNumber(String recipientAccountNumber) { this.recipientAccountNumber = recipientAccountNumber; }
    public String getRecipientName() { return recipientName; }
    public void setRecipientName(String recipientName) { this.recipientName = recipientName; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public String getAnsweredYes() { return answeredYes; }
    public void setAnsweredYes(String answeredYes) { this.answeredYes = answeredYes; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getCoolingUntil() { return coolingUntil; }
    public void setCoolingUntil(LocalDateTime coolingUntil) { this.coolingUntil = coolingUntil; }
    public String getReviewedBy() { return reviewedBy; }
    public void setReviewedBy(String reviewedBy) { this.reviewedBy = reviewedBy; }
    public String getReviewNote() { return reviewNote; }
    public void setReviewNote(String reviewNote) { this.reviewNote = reviewNote; }
    public LocalDateTime getReviewedAt() { return reviewedAt; }
    public void setReviewedAt(LocalDateTime reviewedAt) { this.reviewedAt = reviewedAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
}
