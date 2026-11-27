package com.epdcl.webdisplay.controller;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.entity.LoginThrottle;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.service.security.SecuritySettingsService;
import com.epdcl.webdisplay.service.security.login.LoginProtectionService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Admin: transfer limits, sign-in lock policy and currently locked usernames. */
@RestController
@RequestMapping("/api/admin/security")
public class AdminSecurityController {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a", Locale.ENGLISH);

    private final SecuritySettingsService settings;
    private final LoginProtectionService loginProtection;
    private final AuditService audit;

    public AdminSecurityController(SecuritySettingsService settings, LoginProtectionService loginProtection,
                                   AuditService audit) {
        this.settings = settings;
        this.loginProtection = loginProtection;
        this.audit = audit;
    }

    @GetMapping("/settings")
    public ResponseEntity<Map<String, Object>> get(HttpSession session) {
        admin(session);
        return ResponseEntity.ok(settings.get().toMap());
    }

    @PutMapping("/settings")
    public ResponseEntity<Map<String, Object>> update(@RequestBody Map<String, Object> body,
                                                      HttpSession session, HttpServletRequest request) {
        User admin = admin(session);
        List<String> changes = settings.update(body);
        if (!changes.isEmpty()) {
            audit.recordActivity(admin, "SECURITY_SETTINGS_UPDATED", String.join("; ", changes), request);
        }
        Map<String, Object> out = new LinkedHashMap<>(settings.get().toMap());
        out.put("changes", changes);
        out.put("message", changes.isEmpty() ? "No changes." : "Security settings saved.");
        return ResponseEntity.ok(out);
    }

    @GetMapping("/locked-logins")
    public ResponseEntity<List<Map<String, Object>>> locked(HttpSession session) {
        admin(session);
        return ResponseEntity.ok(loginProtection.currentlyLocked().stream().map(AdminSecurityController::row).toList());
    }

    @PostMapping("/locked-logins/unlock")
    public ResponseEntity<Map<String, Object>> unlock(@RequestBody Map<String, Object> body,
                                                      HttpSession session, HttpServletRequest request) {
        User admin = admin(session);
        Object key = body == null ? null : body.get("username");
        if (key == null || !loginProtection.unlock(key.toString())) {
            throw new IllegalArgumentException("That username is not currently locked.");
        }
        audit.recordActivity(admin, "LOGIN_UNLOCKED_BY_ADMIN", "Sign-in lock lifted for username '" + key + "'.", request);
        return ResponseEntity.ok(Map.of("message", "Sign-in lock lifted."));
    }

    private static Map<String, Object> row(LoginThrottle t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("username", t.getUsernameKey());
        m.put("lockedUntil", t.getLockedUntil() == null ? "-" : t.getLockedUntil().format(WHEN));
        m.put("lockNumber", t.getLockCount());
        m.put("lastFailedIp", t.getLastFailedIp() == null ? "-" : t.getLastFailedIp());
        m.put("lastFailedAt", t.getLastFailedAt() == null ? "-" : t.getLastFailedAt().format(WHEN));
        return m;
    }

    private static User admin(HttpSession session) {
        if (!(session.getAttribute("loggedInUser") instanceof User user) || user.getRole() != Role.ADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admins only.");
        }
        return user;
    }
}
