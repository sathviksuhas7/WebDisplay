package com.epdcl.webdisplay.controller;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.entity.BlockedIp;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.SecurityAlert;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.filter.IpBlockFilter;
import com.epdcl.webdisplay.service.security.incident.AccessControlService;
import com.epdcl.webdisplay.service.security.incident.BackupStatusService;
import com.epdcl.webdisplay.service.security.incident.EmergencyModeService;
import com.epdcl.webdisplay.service.security.incident.SecurityAlertService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Admin incident response: attack alerts, Emergency Security Mode, signing
 * people out, blocking accounts and IPs, and the backup status. Admins only
 * (also enforced by SessionAuthenticationFilter for /api/admin/**).
 */
@RestController
@RequestMapping("/api/admin/incident")
public class AdminIncidentController {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a", Locale.ENGLISH);

    private final SecurityAlertService alerts;
    private final EmergencyModeService emergency;
    private final AccessControlService access;
    private final BackupStatusService backups;
    private final AuditService audit;
    private final boolean trustForwardedFor;

    // Document encryption status for the dashboard (optional).
    private com.epdcl.webdisplay.service.security.upload.DocumentEncryptionMigrator documentMigrator;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDocumentMigrator(com.epdcl.webdisplay.service.security.upload.DocumentEncryptionMigrator m) {
        this.documentMigrator = m;
    }

    public AdminIncidentController(SecurityAlertService alerts, EmergencyModeService emergency,
                                   AccessControlService access, BackupStatusService backups, AuditService audit,
                                   @Value("${app.ratelimit.trust-forwarded-for:false}") boolean trustForwardedFor) {
        this.alerts = alerts;
        this.emergency = emergency;
        this.access = access;
        this.backups = backups;
        this.audit = audit;
        this.trustForwardedFor = trustForwardedFor;
    }

    /** One small call the dashboard polls every 30 seconds for the banner. */
    @GetMapping("/status")
    public Map<String, Object> status(HttpSession session) {
        admin(session);
        Map<String, Object> m = new LinkedHashMap<>(alerts.summary());
        m.put("emergency", emergency.get().toMap());
        m.put("backup", backups.status().toMap());
        var docs = documentMigrator == null ? null : documentMigrator.lastResult();
        m.put("documentEncryption", docs == null ? Map.of("status", "not run yet") : docs.toMap());
        return m;
    }

    // ------------------------------------------------------------ alerts

    @GetMapping("/alerts")
    public List<Map<String, Object>> list(@RequestParam(defaultValue = "OPEN") String status, HttpSession session) {
        admin(session);
        return alerts.list(!"ALL".equalsIgnoreCase(status)).stream().map(AdminIncidentController::row).toList();
    }

    @PostMapping("/alerts/{id}/acknowledge")
    public Map<String, Object> acknowledge(@PathVariable Long id, @RequestBody(required = false) Map<String, Object> body,
                                           HttpSession session, HttpServletRequest request) {
        User admin = admin(session);
        String note = body == null || body.get("note") == null ? "" : body.get("note").toString();
        SecurityAlert a = alerts.acknowledge(id, admin.getUsername(), note);
        audit.recordActivity(admin, "SECURITY_ALERT_ACKNOWLEDGED",
                "Acknowledged alert #" + a.getId() + " (" + a.getAlertType() + ")" + (note.isBlank() ? "" : ": " + note), request);
        return Map.of("message", "Alert acknowledged.");
    }

    /** Runs the alert check now instead of waiting for the next minute. */
    @PostMapping("/alerts/check-now")
    public Map<String, Object> checkNow(HttpSession session) {
        admin(session);
        int n = alerts.check().size();
        return Map.of("message", n == 0 ? "Checked: no spikes right now." : "Checked: " + n + " alert(s) open or updated.");
    }

    // ------------------------------------------------------------ emergency mode

    @GetMapping("/emergency")
    public Map<String, Object> getEmergency(HttpSession session) {
        admin(session);
        return emergency.get().toMap();
    }

    @PutMapping("/emergency")
    public Map<String, Object> setEmergency(@RequestBody Map<String, Object> body, HttpSession session,
                                            HttpServletRequest request) {
        User admin = admin(session);
        List<String> changes = Boolean.TRUE.equals(body == null ? null : body.get("allOff"))
                ? emergency.allOff(admin.getUsername())
                : emergency.update(body, admin.getUsername());
        if (!changes.isEmpty()) {
            audit.recordActivity(admin, "EMERGENCY_MODE_CHANGED", String.join("; ", changes), request);
        }
        Map<String, Object> out = new LinkedHashMap<>(emergency.get().toMap());
        out.put("changes", changes);
        out.put("message", changes.isEmpty() ? "Nothing changed." : "Emergency Security Mode updated.");
        return out;
    }

    // ------------------------------------------------------------ sign out

    @PostMapping("/sessions/sign-out-user")
    public Map<String, Object> signOutUser(@RequestBody Map<String, Object> body, HttpSession session,
                                           HttpServletRequest request) {
        User admin = admin(session);
        int ended = access.signOutUser(text(body, "username"), admin, request);
        return Map.of("message", ended == 0 ? "That user had no active session." : "User signed out.");
    }

    @PostMapping("/sessions/sign-out-everyone")
    public Map<String, Object> signOutEveryone(@RequestBody Map<String, Object> body, HttpSession session,
                                               HttpServletRequest request) {
        User admin = admin(session);
        if (!"SIGN OUT EVERYONE".equals(text(body, "confirm"))) {
            throw new IllegalArgumentException("Type SIGN OUT EVERYONE to confirm.");
        }
        int ended = access.signOutEveryone(admin, request);
        return Map.of("message", "Signed out " + ended + " session" + (ended == 1 ? "" : "s")
                + ". You stay signed in.");
    }

    // ------------------------------------------------------------ blocks

    @GetMapping("/blocks")
    public Map<String, Object> blocks(HttpSession session) {
        admin(session);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("users", access.blockedUsers().stream().map(u -> {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("username", u.getUsername());
            r.put("role", u.getRole().name());
            r.put("blockedUntil", u.getBlockedUntil().format(WHEN));
            r.put("reason", u.getBlockedReason() == null ? "" : u.getBlockedReason());
            return r;
        }).toList());
        m.put("ips", access.blockedIpList().stream().map(AdminIncidentController::ipRow).toList());
        return m;
    }

    @PostMapping("/blocks/users")
    public Map<String, Object> blockUser(@RequestBody Map<String, Object> body, HttpSession session,
                                         HttpServletRequest request) {
        User admin = admin(session);
        LocalDateTime until = access.blockUser(text(body, "username"), body.get("minutes"), text(body, "reason"),
                admin, request);
        return Map.of("message", "Account blocked and signed out until " + until.format(WHEN) + ".");
    }

    @PostMapping("/blocks/users/unblock")
    public Map<String, Object> unblockUser(@RequestBody Map<String, Object> body, HttpSession session,
                                           HttpServletRequest request) {
        User admin = admin(session);
        access.unblockUser(text(body, "username"), admin, request);
        return Map.of("message", "Account unblocked.");
    }

    @PostMapping("/blocks/ips")
    public Map<String, Object> blockIp(@RequestBody Map<String, Object> body, HttpSession session,
                                       HttpServletRequest request) {
        User admin = admin(session);
        LocalDateTime until = access.blockIp(text(body, "ip"), body.get("minutes"), text(body, "reason"), admin,
                request, IpBlockFilter.clientIp(request, trustForwardedFor));
        return Map.of("message", "IP blocked until " + until.format(WHEN) + ".");
    }

    @PostMapping("/blocks/ips/unblock")
    public Map<String, Object> unblockIp(@RequestBody Map<String, Object> body, HttpSession session,
                                         HttpServletRequest request) {
        User admin = admin(session);
        access.unblockIp(text(body, "ip"), admin, request);
        return Map.of("message", "IP unblocked.");
    }

    // ------------------------------------------------------------ helpers

    private static Map<String, Object> row(SecurityAlert a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId());
        m.put("type", a.getAlertType());
        m.put("severity", a.getSeverity());
        m.put("status", a.getStatus());
        m.put("title", a.getTitle());
        m.put("details", a.getDetails() == null ? "" : a.getDetails());
        m.put("eventCount", a.getEventCount());
        m.put("firstSeenAt", a.getFirstSeenAt().format(WHEN));
        m.put("lastSeenAt", a.getLastSeenAt().format(WHEN));
        m.put("acknowledgedBy", a.getAcknowledgedBy() == null ? "" : a.getAcknowledgedBy());
        m.put("acknowledgedAt", a.getAcknowledgedAt() == null ? "" : a.getAcknowledgedAt().format(WHEN));
        return m;
    }

    private static Map<String, Object> ipRow(BlockedIp b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ip", b.getIpAddress());
        m.put("blockedUntil", b.getBlockedUntil().format(WHEN));
        m.put("reason", b.getReason());
        m.put("blockedBy", b.getBlockedBy());
        return m;
    }

    private static String text(Map<String, Object> body, String key) {
        return body == null || body.get(key) == null ? "" : body.get(key).toString();
    }

    private static User admin(HttpSession session) {
        if (!(session.getAttribute("loggedInUser") instanceof User user) || user.getRole() != Role.ADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admins only.");
        }
        return user;
    }
}
