package com.epdcl.webdisplay.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * Failed sign-in tracking per username (also for usernames that do not exist,
 * so lock messages never reveal which usernames are real).
 */
@Entity
@Table(name = "login_throttles")
public class LoginThrottle {

    /** Lower-cased username (or a SHA-256 of it when very long). */
    @Id
    @Column(name = "username_key", length = 150, nullable = false)
    private String usernameKey;

    @Column(name = "failed_count", nullable = false)
    private int failedCount;

    @Column(name = "window_started_at")
    private LocalDateTime windowStartedAt;

    @Column(name = "locked_until")
    private LocalDateTime lockedUntil;

    @Column(name = "lock_count", nullable = false)
    private int lockCount;

    @Column(name = "last_failed_at")
    private LocalDateTime lastFailedAt;

    @Column(name = "last_failed_ip", length = 45)
    private String lastFailedIp;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    public LoginThrottle() { }

    public LoginThrottle(String usernameKey) {
        this.usernameKey = usernameKey;
    }

    @PrePersist
    @PreUpdate
    void touch() {
        updatedAt = LocalDateTime.now();
    }

    public String getUsernameKey() { return usernameKey; }
    public void setUsernameKey(String usernameKey) { this.usernameKey = usernameKey; }
    public int getFailedCount() { return failedCount; }
    public void setFailedCount(int failedCount) { this.failedCount = failedCount; }
    public LocalDateTime getWindowStartedAt() { return windowStartedAt; }
    public void setWindowStartedAt(LocalDateTime windowStartedAt) { this.windowStartedAt = windowStartedAt; }
    public LocalDateTime getLockedUntil() { return lockedUntil; }
    public void setLockedUntil(LocalDateTime lockedUntil) { this.lockedUntil = lockedUntil; }
    public int getLockCount() { return lockCount; }
    public void setLockCount(int lockCount) { this.lockCount = lockCount; }
    public LocalDateTime getLastFailedAt() { return lastFailedAt; }
    public void setLastFailedAt(LocalDateTime lastFailedAt) { this.lastFailedAt = lastFailedAt; }
    public String getLastFailedIp() { return lastFailedIp; }
    public void setLastFailedIp(String lastFailedIp) { this.lastFailedIp = lastFailedIp; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
}
