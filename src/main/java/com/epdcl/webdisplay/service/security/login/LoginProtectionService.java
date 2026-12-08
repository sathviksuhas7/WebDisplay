package com.epdcl.webdisplay.service.security.login;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.entity.LoginThrottle;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.repo.LoginThrottleRepository;
import com.epdcl.webdisplay.repo.UserRepository;
import com.epdcl.webdisplay.service.security.SecuritySettingsService;

import jakarta.servlet.http.HttpServletRequest;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Locks a username for a while after repeated failed sign-ins.
 *
 * While a username is locked the password is NOT checked at all, so guesses
 * made during the lock cannot succeed or leak information. The same message is
 * shown for real and non-existent usernames.
 */
@Service
public class LoginProtectionService {

    private static final Logger log = LogManager.getLogger("LOGIN_SECURITY");

    private final LoginThrottleRepository repository;
    private final SecuritySettingsService settings;
    private final AuditService auditService;
    private final UserRepository userRepository;

    public LoginProtectionService(
            LoginThrottleRepository repository,
            SecuritySettingsService settings,
            AuditService auditService,
            UserRepository userRepository) {
        this.repository = repository;
        this.settings = settings;
        this.auditService = auditService;
        this.userRepository = userRepository;
    }

    /** Result of checking or recording a sign-in. */
    public record Status(boolean locked, long minutesRemaining, int attemptsLeft) {
        public static Status open(int attemptsLeft) {
            return new Status(false, 0, attemptsLeft);
        }
    }

    // Incident response (optional so existing constructors and tests stay the same).
    private com.epdcl.webdisplay.service.security.incident.EmergencyModeService emergency;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setEmergencyMode(com.epdcl.webdisplay.service.security.incident.EmergencyModeService emergency) {
        this.emergency = emergency;
    }

    private LoginLockoutPolicy policy() {
        SecuritySettingsService.Settings s = settings.get();
        int maxAttempts = s.loginMaxAttempts();
        int lockMinutes = s.loginLockMinutes();
        // Emergency Mode "Strict sign-in": at most 3 wrong passwords, first lock at least 15 minutes.
        if (emergency != null && emergency.get().strictLogin()) {
            maxAttempts = Math.min(maxAttempts,
                    com.epdcl.webdisplay.service.security.incident.EmergencyModeService.STRICT_MAX_ATTEMPTS);
            lockMinutes = Math.max(lockMinutes,
                    com.epdcl.webdisplay.service.security.incident.EmergencyModeService.STRICT_LOCK_MINUTES);
        }
        return new LoginLockoutPolicy(
                maxAttempts,
                Duration.ofMinutes(15),
                Duration.ofMinutes(lockMinutes),
                Duration.ofHours(24));
    }

    @Transactional(readOnly = true)
    public Status check(String username) {
        String key = key(username);
        if (key == null) {
            return Status.open(0);
        }
        LocalDateTime now = LocalDateTime.now();
        LoginLockoutPolicy policy = policy();
        Optional<LoginThrottle> throttle = repository.findById(key);
        if (throttle.isPresent() && policy.isLocked(throttle.get(), now)) {
            return new Status(true, minutesRoundedUp(policy.remainingLock(throttle.get(), now)), 0);
        }
        return Status.open(policy.attemptsLeft(throttle.orElse(null), now));
    }

    @Transactional
    public Status recordFailure(String username, HttpServletRequest request) {
        String key = key(username);
        if (key == null) {
            return Status.open(0);
        }
        repository.ensureExists(key);
        LoginThrottle t = repository.findForUpdate(key).orElseThrow();
        LocalDateTime now = LocalDateTime.now();
        LoginLockoutPolicy policy = policy();
        boolean lockedNow = policy.onFailure(t, now);
        if (request != null) {
            t.setLastFailedIp(request.getRemoteAddr());
        }
        repository.save(t);

        if (lockedNow) {
            long minutes = minutesRoundedUp(policy.remainingLock(t, now));
            User user = userRepository.findByUsername(username.trim()).orElse(null);
            String details = "Sign-in locked for " + minutes + " minute(s) after repeated failed attempts"
                    + " (lock #" + t.getLockCount() + ").";
            log.warn("LOGIN_LOCKED username={} knownUser={} ip={} minutes={} lockNumber={}",
                    safe(username), user != null, request == null ? "-" : request.getRemoteAddr(),
                    minutes, t.getLockCount());
            try {
                auditService.recordLoginEvent(user, username, "LOGIN_LOCKED", details, request);
            } catch (RuntimeException ex) {
                log.error("Could not audit login lock: {}", ex.toString());
            }
            return new Status(true, minutes, 0);
        }
        return Status.open(policy.attemptsLeft(t, now));
    }

    @Transactional
    public void recordSuccess(String username) {
        String key = key(username);
        if (key == null) {
            return;
        }
        repository.findById(key).ifPresent(t -> {
            policy().onSuccess(t);
            repository.save(t);
        });
    }

    @Transactional(readOnly = true)
    public List<LoginThrottle> currentlyLocked() {
        return repository.findByLockedUntilAfterOrderByLockedUntilDesc(LocalDateTime.now());
    }

    /** Admin action: lift a lock early. Returns false if the username was not locked. */
    @Transactional
    public boolean unlock(String usernameKey) {
        if (usernameKey == null || usernameKey.isBlank()) {
            return false;
        }
        Optional<LoginThrottle> t = repository.findById(usernameKey.trim());
        if (t.isEmpty() || !policy().isLocked(t.get(), LocalDateTime.now())) {
            return false;
        }
        policy().onSuccess(t.get());
        repository.save(t.get());
        return true;
    }

    /** Housekeeping: rows for usernames that have been quiet for a week. */
    @Scheduled(cron = "0 17 3 * * *")
    @Transactional
    public void purgeStale() {
        LocalDateTime now = LocalDateTime.now();
        int removed = repository.deleteStale(now.minusDays(7), now);
        if (removed > 0) {
            log.info("Removed {} stale login throttle rows", removed);
        }
    }

    /** Normalised key: lower-case; very long input is hashed to fit the column. */
    public static String key(String username) {
        if (username == null) return null;
        String k = username.trim().toLowerCase(Locale.ROOT);
        if (k.isEmpty()) return null;
        if (k.length() <= 150) return k;
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(k.getBytes(StandardCharsets.UTF_8));
            return "sha256:" + HexFormat.of().formatHex(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static long minutesRoundedUp(Duration d) {
        long seconds = Math.max(0, d.getSeconds());
        return Math.max(1, (seconds + 59) / 60);
    }

    private static String safe(String s) {
        if (s == null) return "-";
        String t = s.replaceAll("[^A-Za-z0-9@._-]", "_");
        return t.length() > 60 ? t.substring(0, 60) : t;
    }
}
