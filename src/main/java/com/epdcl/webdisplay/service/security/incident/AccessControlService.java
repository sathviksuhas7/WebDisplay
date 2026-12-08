package com.epdcl.webdisplay.service.security.incident;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.entity.BlockedIp;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.repo.BlockedIpRepository;
import com.epdcl.webdisplay.repo.UserActiveSessionRepository;
import com.epdcl.webdisplay.repo.UserRepository;

import jakarta.servlet.http.HttpServletRequest;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * "Kick out and block": end sessions, block an account or an IP for a set time,
 * and lift those blocks again. Every action is written to the audit history.
 *
 * <p>Sessions are ended through the existing user_active_sessions table, which
 * SessionAuthenticationFilter checks on every request, so the attacker's next
 * request is refused on every server.
 */
@Service
public class AccessControlService {

    private static final Logger log = LogManager.getLogger("INCIDENT");

    public static final int MAX_BLOCK_MINUTES = 7 * 24 * 60;

    private static final Pattern IPV4 = Pattern.compile(
            "^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$");
    private static final Pattern IPV6 = Pattern.compile("^[0-9a-fA-F:]{2,39}$");

    private final UserRepository users;
    private final UserActiveSessionRepository sessions;
    private final BlockedIpRepository blockedIps;
    private final AuditService audit;
    private final Clock clock;

    /** ip -> blocked until. Refreshed from the database every 30 s and on every change. */
    private final Map<String, LocalDateTime> ipCache = new ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    public AccessControlService(UserRepository users, UserActiveSessionRepository sessions,
                                BlockedIpRepository blockedIps, AuditService audit) {
        this(users, sessions, blockedIps, audit, Clock.systemDefaultZone());
    }

    public AccessControlService(UserRepository users, UserActiveSessionRepository sessions,
                                BlockedIpRepository blockedIps, AuditService audit, Clock clock) {
        this.users = users;
        this.sessions = sessions;
        this.blockedIps = blockedIps;
        this.audit = audit;
        this.clock = clock;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    // ------------------------------------------------------------ sessions

    /** Ends every session of one user. Returns how many were active. */
    @Transactional
    public int signOutUser(String username, User admin, HttpServletRequest request) {
        User target = findUser(username);
        int ended = sessions.deactivateForUser(target.getId());
        audit.recordActivity(admin, "SESSIONS_REVOKED",
                "Signed out user '" + target.getUsername() + "' (" + ended + " active session"
                        + (ended == 1 ? "" : "s") + ").", request);
        log.warn("SESSIONS_REVOKED user={} by={} ended={}", target.getUsername(), admin.getUsername(), ended);
        return ended;
    }

    /** Ends every session except the admin's own. Returns how many were ended. */
    @Transactional
    public int signOutEveryone(User admin, HttpServletRequest request) {
        int ended = sessions.deactivateAllExcept(admin.getId());
        audit.recordActivity(admin, "SESSIONS_REVOKED_ALL",
                "Signed out everyone except the admin who did it (" + ended + " sessions ended).", request);
        log.warn("SESSIONS_REVOKED_ALL by={} ended={}", admin.getUsername(), ended);
        return ended;
    }

    // ------------------------------------------------------------ user blocks

    @Transactional
    public LocalDateTime blockUser(String username, Object minutesRaw, String reason, User admin, HttpServletRequest request) {
        User target = findUser(username);
        if (target.getId().equals(admin.getId())) {
            throw new IllegalArgumentException("You cannot block your own account.");
        }
        if (target.getRole() == Role.ADMIN) {
            throw new IllegalArgumentException("Admin accounts cannot be blocked here.");
        }
        int minutes = minutes(minutesRaw);
        String why = reason(reason);
        LocalDateTime until = now().plusMinutes(minutes);
        target.setBlockedUntil(until);
        target.setBlockedReason(why);
        users.save(target);
        int ended = sessions.deactivateForUser(target.getId());
        audit.recordActivity(admin, "USER_BLOCKED",
                "Blocked user '" + target.getUsername() + "' for " + minutes + " min (until " + until
                        + "). Reason: " + why + ". Sessions ended: " + ended + ".", request);
        log.warn("USER_BLOCKED user={} minutes={} by={}", target.getUsername(), minutes, admin.getUsername());
        return until;
    }

    @Transactional
    public void unblockUser(String username, User admin, HttpServletRequest request) {
        User target = findUser(username);
        if (target.getBlockedUntil() == null || !target.isBlockedAt(now())) {
            throw new IllegalArgumentException("User '" + target.getUsername() + "' is not blocked.");
        }
        target.setBlockedUntil(null);
        target.setBlockedReason(null);
        users.save(target);
        audit.recordActivity(admin, "USER_UNBLOCKED", "Unblocked user '" + target.getUsername() + "'.", request);
    }

    /** For the login page: the block, if one is in force for this username. */
    @Transactional(readOnly = true)
    public User blockedAccount(String username) {
        if (username == null || username.isBlank()) return null;
        return users.findByUsername(username.trim()).filter(u -> u.isBlockedAt(now())).orElse(null);
    }

    @Transactional(readOnly = true)
    public List<User> blockedUsers() {
        return users.findByBlockedUntilAfterOrderByBlockedUntilDesc(now());
    }

    // ------------------------------------------------------------ IP blocks

    @Transactional
    public LocalDateTime blockIp(String ipRaw, Object minutesRaw, String reason, User admin, HttpServletRequest request,
                                 String requesterIp) {
        String ip = normaliseIp(ipRaw);
        if (ip.equals(requesterIp)) {
            throw new IllegalArgumentException("You cannot block the IP address you are using right now.");
        }
        int minutes = minutes(minutesRaw);
        String why = reason(reason);
        LocalDateTime until = now().plusMinutes(minutes);
        BlockedIp b = blockedIps.findById(ip).orElseGet(BlockedIp::new);
        b.setIpAddress(ip);
        b.setReason(why);
        b.setBlockedBy(admin.getUsername());
        b.setBlockedAt(now());
        b.setBlockedUntil(until);
        blockedIps.save(b);
        ipCache.put(ip, until);
        audit.recordActivity(admin, "IP_BLOCKED",
                "Blocked IP " + ip + " for " + minutes + " min (until " + until + "). Reason: " + why + ".", request);
        log.warn("IP_BLOCKED ip={} minutes={} by={}", ip, minutes, admin.getUsername());
        return until;
    }

    @Transactional
    public void unblockIp(String ipRaw, User admin, HttpServletRequest request) {
        String ip = normaliseIp(ipRaw);
        if (!blockedIps.existsById(ip)) {
            throw new IllegalArgumentException("IP " + ip + " is not blocked.");
        }
        blockedIps.deleteById(ip);
        ipCache.remove(ip);
        audit.recordActivity(admin, "IP_UNBLOCKED", "Unblocked IP " + ip + ".", request);
    }

    @Transactional(readOnly = true)
    public List<BlockedIp> blockedIpList() {
        return blockedIps.findByBlockedUntilAfterOrderByBlockedAtDesc(now());
    }

    /** Called on every request by IpBlockFilter: memory only, no database work. */
    public boolean isIpBlocked(String ip) {
        if (ip == null) return false;
        LocalDateTime until = ipCache.get(ip);
        if (until == null) return false;
        if (!until.isAfter(now())) {
            ipCache.remove(ip, until);
            return false;
        }
        return true;
    }

    /** Keeps every server's cache in step with the database (blocks made elsewhere, expiries). */
    @Scheduled(fixedDelay = 30_000, initialDelay = 0)
    public void refreshIpCache() {
        try {
            List<BlockedIp> active = blockedIpList();
            Map<String, LocalDateTime> fresh = new ConcurrentHashMap<>();
            active.forEach(b -> fresh.put(b.getIpAddress(), b.getBlockedUntil()));
            ipCache.keySet().retainAll(fresh.keySet());
            ipCache.putAll(fresh);
        } catch (RuntimeException ex) {
            // Keep the last known list: a database hiccup must not lift every block.
            log.error("Could not refresh the blocked-IP list: {}", ex.toString());
        }
    }

    // ------------------------------------------------------------ helpers

    private User findUser(String username) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("Username is required.");
        }
        return users.findByUsername(username.trim())
                .orElseThrow(() -> new IllegalArgumentException("No user named '" + username.trim() + "'."));
    }

    static int minutes(Object raw) {
        int m;
        try {
            m = new java.math.BigDecimal(String.valueOf(raw).trim()).intValueExact();
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("Duration must be a whole number of minutes.");
        }
        if (m < 1 || m > MAX_BLOCK_MINUTES) {
            throw new IllegalArgumentException("Duration must be between 1 minute and 7 days (10080 minutes).");
        }
        return m;
    }

    static String reason(String raw) {
        String r = raw == null ? "" : raw.trim();
        if (r.length() < 5) {
            throw new IllegalArgumentException("Please write a short reason (at least 5 characters).");
        }
        return r.length() > 250 ? r.substring(0, 250) : r;
    }

    static String normaliseIp(String raw) {
        String ip = raw == null ? "" : raw.trim();
        if (!(IPV4.matcher(ip).matches() || (ip.contains(":") && IPV6.matcher(ip).matches()))) {
            throw new IllegalArgumentException("Enter a valid IP address, for example 203.0.113.7.");
        }
        return ip.toLowerCase();
    }

    /** For the admin screen. */
    public static List<Map<String, Object>> describeUsers(List<User> list) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (User u : list) {
            out.add(Map.of("username", u.getUsername(), "role", u.getRole().name(),
                    "blockedUntil", String.valueOf(u.getBlockedUntil()),
                    "reason", u.getBlockedReason() == null ? "" : u.getBlockedReason()));
        }
        return out;
    }
}
