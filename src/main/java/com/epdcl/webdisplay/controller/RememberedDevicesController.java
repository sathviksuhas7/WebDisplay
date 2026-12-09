package com.epdcl.webdisplay.controller;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.service.security.login.LoginOtpService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** A customer's devices that skip the sign-in code (Security Center). */
@RestController
@RequestMapping("/api/customer/devices")
public class RememberedDevicesController {

    private final LoginOtpService loginOtp;
    private final AuditService auditService;

    public RememberedDevicesController(LoginOtpService loginOtp, AuditService auditService) {
        this.loginOtp = loginOtp;
        this.auditService = auditService;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> overview(HttpSession session) {
        User u = customer(session);
        return ResponseEntity.ok(Map.of(
                "enabled", loginOtp.isEnabled(),
                "remembered", loginOtp.rememberedDeviceCount(u.getId())));
    }

    @PostMapping("/forget-all")
    public ResponseEntity<Map<String, Object>> forgetAll(HttpSession session, HttpServletRequest request) {
        User u = customer(session);
        int n = loginOtp.forgetAllDevices(u.getId());
        auditService.recordActivity(u, "DEVICES_FORGOTTEN",
                "Customer removed all remembered devices (" + n + ").", request);
        return ResponseEntity.ok(Map.of("forgotten", n));
    }

    private static User customer(HttpSession session) {
        if (!(session.getAttribute("loggedInUser") instanceof User u) || u.getRole() != Role.CUSTOMER) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Customers only.");
        }
        return u;
    }
}
