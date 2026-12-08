package com.epdcl.webdisplay.service.security.incident;

import com.epdcl.webdisplay.entity.AuditLog;
import com.epdcl.webdisplay.entity.SecurityAlert;
import com.epdcl.webdisplay.repo.AuditLogRepository;
import com.epdcl.webdisplay.repo.SecurityAlertRepository;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Attack alerts. Every minute, counts security events of the last 5 minutes and
 * opens an alert when a kind of event spikes. An admin acknowledges it on the
 * dashboard. Each alert is also logged at WARN with the marker SECURITY_ALERT,
 * so an external log monitor (or e-mail/SMS hook) can pick it up.
 *
 * <p>Thresholds can be changed in application.properties:
 * {@code app.alerts.threshold.<type>=N} (events per 5 minutes).
 */
@Service
public class SecurityAlertService {

    private static final Logger log = LogManager.getLogger("SECURITY_ALERT");

    public static final long WINDOW_MINUTES = 5;
    /** After an acknowledgement, the same alert stays quiet for this long unless the spike doubles. */
    public static final long QUIET_AFTER_ACK_MINUTES = 15;

    /** One kind of spike: audit actions counted together, with a default threshold. */
    public record Rule(String type, String title, List<String> actions, int defaultThreshold, String advice) { }

    public static final List<Rule> RULES = List.of(
            new Rule("FAILED_LOGINS", "Spike in failed sign-ins (possible password guessing)",
                    List.of("FAILED_LOGIN", "LOGIN_BLOCKED_LOCKED"), 20,
                    "Consider Strict sign-in, and block the busiest IPs."),
            new Rule("ACCOUNTS_LOCKED", "Many usernames locked by failed sign-ins",
                    List.of("LOGIN_LOCKED"), 5,
                    "Someone is guessing passwords on several accounts. Consider Strict sign-in."),
            new Rule("TRANSFER_OTP_FAILURES", "Many wrong transfer codes",
                    List.of("TRANSFER_OTP_FAILED"), 10,
                    "Possible stolen sessions trying to guess codes. Consider pausing new-recipient transfers."),
            new Rule("TRANSFERS_REFUSED", "Many refused transfers",
                    List.of("TRANSFER_REFUSED"), 15,
                    "Check the Risk Review page; consider pausing transfers."),
            new Rule("UPLOAD_ATTACKS", "Dangerous or invalid uploads blocked",
                    List.of("UPLOAD_BLOCKED_MALICIOUS", "UPLOAD_BLOCKED_SUSPICIOUS", "UPLOAD_REJECTED_INVALID",
                            "UPLOAD_ABUSE_LOCKOUT"), 5,
                    "See Upload Security for the files and accounts involved."),
            new Rule("NOT_ME_REPORTS", "Several customers reported activity that wasn't them",
                    List.of("SECURITY_REPORTED_NOT_ME"), 3,
                    "Possible wider account takeover. Consider Emergency Security Mode."),
            new Rule("RATE_LIMITED", "Many requests refused by the rate limiter (possible scripted attack)",
                    List.of(), 50,
                    "Block the busiest IPs if they keep going."));

    public static final String BACKUP_STALE = "BACKUP_STALE";

    private final AuditLogRepository auditLogs;
    private final SecurityAlertRepository alerts;
    private final SecurityEventCounter counter;
    private final BackupStatusService backups;
    private final Environment env;
    private final boolean enabled;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public SecurityAlertService(AuditLogRepository auditLogs, SecurityAlertRepository alerts,
                                SecurityEventCounter counter, BackupStatusService backups, Environment env,
                                @Value("${app.alerts.enabled:true}") boolean enabled) {
        this(auditLogs, alerts, counter, backups, env, enabled, Clock.systemDefaultZone());
    }

    public SecurityAlertService(AuditLogRepository auditLogs, SecurityAlertRepository alerts,
                                SecurityEventCounter counter, BackupStatusService backups, Environment env,
                                boolean enabled, Clock clock) {
        this.auditLogs = auditLogs;
        this.alerts = alerts;
        this.counter = counter;
        this.backups = backups;
        this.env = env;
        this.enabled = enabled;
        this.clock = clock;
    }

    public int threshold(Rule rule) {
        if (env == null) return rule.defaultThreshold();
        Integer v = env.getProperty("app.alerts.threshold." + rule.type().toLowerCase().replace('_', '-'), Integer.class);
        return v == null || v < 1 ? rule.defaultThreshold() : v;
    }

    @Scheduled(fixedDelayString = "${app.alerts.check-interval-ms:60000}", initialDelayString = "${app.alerts.initial-delay-ms:30000}")
    public void scheduledCheck() {
        if (!enabled) return;
        try {
            check();
        } catch (RuntimeException ex) {
            log.error("Alert check failed: {}", ex.toString());
        }
    }

    /** One pass over all rules. Returns the alerts opened or updated. */
    @Transactional
    public List<SecurityAlert> check() {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime since = now.minusMinutes(WINDOW_MINUTES);
        List<SecurityAlert> touched = new ArrayList<>();

        for (Rule rule : RULES) {
            int count;
            String details;
            if (rule.actions().isEmpty()) {
                long windowMs = WINDOW_MINUTES * 60_000;
                count = counter.count("RATE_LIMITED", windowMs);
                details = "Busiest sources: " + format(counter.top("RATE_LIMITED", windowMs, 5));
            } else {
                count = (int) auditLogs.countByActionInAndCreatedAtAfter(rule.actions(), since);
                details = count >= threshold(rule) ? describe(rule.actions(), since) : "";
            }
            int limit = threshold(rule);
            if (count < limit) continue;
            String severity = count >= limit * 5 ? "CRITICAL" : count >= limit * 2 ? "HIGH" : "MEDIUM";
            String text = count + " in the last " + WINDOW_MINUTES + " minutes (alert at " + limit + "). "
                    + details + (details.isEmpty() ? "" : " ") + "Suggested action: " + rule.advice();
            raise(rule.type(), rule.title(), severity, count, text, now).ifPresent(touched::add);
        }

        BackupStatusService.Status b = backups.status();
        if (b.monitored() && b.stale()) {
            raise(BACKUP_STALE, "No recent complete backup", "HIGH", 1,
                    b.message() + " Without a recent backup, data lost in an attack cannot be restored.", now)
                    .ifPresent(touched::add);
        } else if (b.monitored()) {
            // A verified backup exists again: close the backup alert by itself.
            alerts.findFirstByAlertTypeAndStatusOrderByIdDesc(BACKUP_STALE, SecurityAlert.OPEN).ifPresent(a -> {
                a.setStatus(SecurityAlert.ACKNOWLEDGED);
                a.setAcknowledgedBy("system");
                a.setAcknowledgedAt(now);
                a.setDetails(cut(a.getDetails() + " | Closed automatically: " + b.message()));
                alerts.save(a);
            });
        }
        return touched;
    }

    private Optional<SecurityAlert> raise(String type, String title, String severity, int count, String details,
                                          LocalDateTime now) {
        Optional<SecurityAlert> open = alerts.findFirstByAlertTypeAndStatusOrderByIdDesc(type, SecurityAlert.OPEN);
        if (open.isPresent()) {
            SecurityAlert a = open.get();
            a.setLastSeenAt(now);
            a.setEventCount(Math.max(a.getEventCount(), count));
            if (rank(severity) > rank(a.getSeverity())) a.setSeverity(severity);
            a.setDetails(cut(details));
            return Optional.of(alerts.save(a));
        }
        Optional<SecurityAlert> acked = alerts.findFirstByAlertTypeAndStatusOrderByIdDesc(type, SecurityAlert.ACKNOWLEDGED);
        if (acked.isPresent() && acked.get().getAcknowledgedAt() != null
                && acked.get().getAcknowledgedAt().isAfter(now.minusMinutes(QUIET_AFTER_ACK_MINUTES))
                && count < Math.max(2, acked.get().getEventCount() * 2)) {
            return Optional.empty(); // already handled; stay quiet unless it gets much worse
        }
        SecurityAlert a = new SecurityAlert();
        a.setAlertType(type);
        a.setTitle(title);
        a.setSeverity(severity);
        a.setStatus(SecurityAlert.OPEN);
        a.setEventCount(count);
        a.setFirstSeenAt(now);
        a.setLastSeenAt(now);
        a.setDetails(cut(details));
        SecurityAlert saved = alerts.save(a);
        log.warn("SECURITY_ALERT type={} severity={} count={} title=\"{}\" details=\"{}\"",
                type, severity, count, title, cut(details));
        return Optional.of(saved);
    }

    @Transactional
    public SecurityAlert acknowledge(Long id, String admin, String note) {
        SecurityAlert a = alerts.findById(id).orElseThrow(() -> new IllegalArgumentException("Alert not found."));
        if (!SecurityAlert.OPEN.equals(a.getStatus())) {
            throw new IllegalArgumentException("This alert was already acknowledged by " + a.getAcknowledgedBy() + ".");
        }
        a.setStatus(SecurityAlert.ACKNOWLEDGED);
        a.setAcknowledgedBy(admin);
        a.setAcknowledgedAt(LocalDateTime.now(clock));
        if (note != null && !note.isBlank()) {
            a.setDetails(cut(a.getDetails() + " | Acknowledged: " + note.trim()));
        }
        return alerts.save(a);
    }

    @Transactional(readOnly = true)
    public List<SecurityAlert> list(boolean openOnly) {
        return openOnly ? alerts.findByStatusOrderByLastSeenAtDesc(SecurityAlert.OPEN) : alerts.findTop50ByOrderByLastSeenAtDesc();
    }

    @Transactional(readOnly = true)
    public Map<String, Object> summary() {
        List<SecurityAlert> open = alerts.findByStatusOrderByLastSeenAtDesc(SecurityAlert.OPEN);
        String highest = open.stream().map(SecurityAlert::getSeverity).max((x, y) -> rank(x) - rank(y)).orElse("");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("openAlerts", open.size());
        m.put("highestSeverity", highest);
        m.put("latestTitle", open.isEmpty() ? "" : open.get(0).getTitle());
        return m;
    }

    private String describe(List<String> actions, LocalDateTime since) {
        List<AuditLog> recent = auditLogs.findTop100ByActionInAndCreatedAtAfterOrderByCreatedAtDesc(actions, since);
        Map<String, Long> ips = recent.stream().collect(Collectors.groupingBy(
                l -> l.getIpAddress() == null ? "-" : l.getIpAddress(), Collectors.counting()));
        Map<String, Long> names = recent.stream().collect(Collectors.groupingBy(
                l -> l.getUsername() == null ? "-" : l.getUsername(), Collectors.counting()));
        return "Busiest IPs: " + format(top(ips)) + ". Usernames involved: " + names.size()
                + " (top: " + format(top(names)) + ").";
    }

    private static Map<String, Long> top(Map<String, Long> counts) {
        Map<String, Long> out = new LinkedHashMap<>();
        counts.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed()).limit(3)
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    private static String format(Map<String, Long> m) {
        if (m.isEmpty()) return "-";
        return m.entrySet().stream().map(e -> e.getKey() + " (" + e.getValue() + ")").collect(Collectors.joining(", "));
    }

    static int rank(String severity) {
        return switch (severity == null ? "" : severity) {
            case "CRITICAL" -> 3;
            case "HIGH" -> 2;
            case "MEDIUM" -> 1;
            default -> 0;
        };
    }

    private static String cut(String s) {
        return s == null ? null : s.length() > 1990 ? s.substring(0, 1990) + "…" : s;
    }
}
