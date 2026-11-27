package com.epdcl.webdisplay.service.security.login;

import com.epdcl.webdisplay.entity.LoginThrottle;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * Decides when a username is temporarily locked after failed sign-ins.
 *
 *  - {@code maxAttempts} failures within {@code window} lock the username.
 *  - The first lock lasts {@code baseLock}; each further lock in a row doubles
 *    it (15 min, 30 min, 1 h, ...) up to {@code maxLock}, so a script that keeps
 *    guessing makes very slow progress.
 *  - A successful sign-in, or 24 hours without failures, resets the escalation.
 *
 * Unknown usernames are tracked the same way, so the answer never reveals
 * whether a username exists.
 */
public final class LoginLockoutPolicy {

    private static final Duration ESCALATION_MEMORY = Duration.ofHours(24);

    private final int maxAttempts;
    private final Duration window;
    private final Duration baseLock;
    private final Duration maxLock;

    public LoginLockoutPolicy(int maxAttempts, Duration window, Duration baseLock, Duration maxLock) {
        if (maxAttempts < 1) throw new IllegalArgumentException("maxAttempts must be at least 1");
        this.maxAttempts = maxAttempts;
        this.window = window;
        this.baseLock = baseLock;
        this.maxLock = maxLock;
    }

    public boolean isLocked(LoginThrottle t, LocalDateTime now) {
        return t != null && t.getLockedUntil() != null && t.getLockedUntil().isAfter(now);
    }

    public Duration remainingLock(LoginThrottle t, LocalDateTime now) {
        if (!isLocked(t, now)) return Duration.ZERO;
        return Duration.between(now, t.getLockedUntil());
    }

    /** Attempts left before the next lock (for an optional warning). */
    public int attemptsLeft(LoginThrottle t, LocalDateTime now) {
        if (t == null || t.getWindowStartedAt() == null
                || t.getWindowStartedAt().plus(window).isBefore(now)) {
            return maxAttempts;
        }
        return Math.max(0, maxAttempts - t.getFailedCount());
    }

    /**
     * Applies one failed sign-in. Returns true if this failure locked the username.
     */
    public boolean onFailure(LoginThrottle t, LocalDateTime now) {
        if (isLocked(t, now)) {
            t.setLastFailedAt(now);
            return false;
        }
        // Forget the escalation after a quiet day.
        if (t.getLockCount() > 0 && t.getLockedUntil() != null
                && t.getLockedUntil().plus(ESCALATION_MEMORY).isBefore(now)) {
            t.setLockCount(0);
        }
        if (t.getWindowStartedAt() == null || t.getWindowStartedAt().plus(window).isBefore(now)) {
            t.setWindowStartedAt(now);
            t.setFailedCount(0);
        }
        t.setFailedCount(t.getFailedCount() + 1);
        t.setLastFailedAt(now);

        if (t.getFailedCount() < maxAttempts) {
            return false;
        }
        t.setLockCount(t.getLockCount() + 1);
        t.setLockedUntil(now.plus(lockDuration(t.getLockCount())));
        t.setFailedCount(0);
        t.setWindowStartedAt(null);
        return true;
    }

    public void onSuccess(LoginThrottle t) {
        t.setFailedCount(0);
        t.setWindowStartedAt(null);
        t.setLockCount(0);
        t.setLockedUntil(null);
    }

    /** Length of the n-th lock in a row (1 = first). */
    public Duration lockDuration(int lockNumber) {
        Duration d = baseLock;
        for (int i = 1; i < lockNumber && d.compareTo(maxLock) < 0; i++) {
            d = d.multipliedBy(2);
        }
        return d.compareTo(maxLock) > 0 ? maxLock : d;
    }
}
