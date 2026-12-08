package com.epdcl.webdisplay.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import org.hibernate.annotations.DynamicUpdate;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * TrustCircle relationship: customer (user_id) asked trusted_user_id to approve
 * their transfers above a threshold. Time-based changes (activation, threshold
 * change, removal) are stored as "effective at" times and applied when read
 * (see TrustCircleRules), so no background job is needed.
 */
@Entity
@DynamicUpdate      // UPDATE only the changed columns (keeps row updates small and lock-friendly)
@Table(name = "trusted_persons")
public class TrustedPerson {

    public static final String INVITED = "INVITED";
    public static final String ACTIVE = "ACTIVE";
    public static final String DECLINED = "DECLINED";
    public static final String CANCELLED = "CANCELLED";
    public static final String ENDED = "ENDED";
    public static final String STEPPED_DOWN = "STEPPED_DOWN";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "trusted_customer_id", nullable = false)
    private Long trustedCustomerId;

    @Column(name = "trusted_user_id", nullable = false)
    private Long trustedUserId;

    @Column(nullable = false, length = 16)
    private String status;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal threshold;

    @Column(name = "activates_at")
    private LocalDateTime activatesAt;

    @Column(name = "pending_threshold", precision = 19, scale = 2)
    private BigDecimal pendingThreshold;

    @Column(name = "pending_threshold_at")
    private LocalDateTime pendingThresholdAt;

    @Column(name = "removal_at")
    private LocalDateTime removalAt;

    @Column(name = "accepted_at")
    private LocalDateTime acceptedAt;

    @Column(name = "ended_at")
    private LocalDateTime endedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }

    public Long getId() { return id; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getTrustedCustomerId() { return trustedCustomerId; }
    public void setTrustedCustomerId(Long trustedCustomerId) { this.trustedCustomerId = trustedCustomerId; }
    public Long getTrustedUserId() { return trustedUserId; }
    public void setTrustedUserId(Long trustedUserId) { this.trustedUserId = trustedUserId; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public BigDecimal getThreshold() { return threshold; }
    public void setThreshold(BigDecimal threshold) { this.threshold = threshold; }
    public LocalDateTime getActivatesAt() { return activatesAt; }
    public void setActivatesAt(LocalDateTime activatesAt) { this.activatesAt = activatesAt; }
    public BigDecimal getPendingThreshold() { return pendingThreshold; }
    public void setPendingThreshold(BigDecimal pendingThreshold) { this.pendingThreshold = pendingThreshold; }
    public LocalDateTime getPendingThresholdAt() { return pendingThresholdAt; }
    public void setPendingThresholdAt(LocalDateTime pendingThresholdAt) { this.pendingThresholdAt = pendingThresholdAt; }
    public LocalDateTime getRemovalAt() { return removalAt; }
    public void setRemovalAt(LocalDateTime removalAt) { this.removalAt = removalAt; }
    public LocalDateTime getAcceptedAt() { return acceptedAt; }
    public void setAcceptedAt(LocalDateTime acceptedAt) { this.acceptedAt = acceptedAt; }
    public LocalDateTime getEndedAt() { return endedAt; }
    public void setEndedAt(LocalDateTime endedAt) { this.endedAt = endedAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
}
