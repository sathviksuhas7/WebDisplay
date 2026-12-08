package com.epdcl.webdisplay.controller;

import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.service.security.scam.ScamShieldService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * Scam Shield endpoints.
 *
 *   POST /api/customer/scam-check               customer answers the safety questions
 *   GET  /api/risk/scam-alerts?status=OPEN       bank manager queue
 *   POST /api/risk/scam-alerts/{id}/clear        bank manager: customer verified, lift this alert
 *   POST /api/risk/scam-alerts/{id}/escalate     bank manager: freeze the sender's outgoing transfers
 *
 * Roles are enforced twice: SessionAuthenticationFilter (/api/customer/** is
 * CUSTOMER only, /api/risk/** is BANK_MANAGER only) and the checks below.
 */
@RestController
public class ScamShieldController {

    private final ScamShieldService service;

    public ScamShieldController(ScamShieldService service) {
        this.service = service;
    }

    /** Body: {"checkId": "...", "answers": {"ON_CALL": false, "AUTHORITY": false, "RETURNS": false}} */
    @PostMapping("/api/customer/scam-check")
    public ResponseEntity<Map<String, Object>> answer(@RequestBody(required = false) Map<String, Object> body,
                                                      HttpSession session, HttpServletRequest request) {
        User user = customer(session);
        Object checkId = body == null ? null : body.get("checkId");
        return ResponseEntity.ok(service.answer(user, checkId == null ? null : checkId.toString(),
                body == null ? null : body.get("answers"), request));
    }

    @GetMapping("/api/risk/scam-alerts")
    public ResponseEntity<Map<String, Object>> alerts(
            @RequestParam(value = "status", defaultValue = "OPEN") String status, HttpSession session) {
        manager(session);
        return ResponseEntity.ok(service.queue(!"CLOSED".equalsIgnoreCase(status)));
    }

    @PostMapping("/api/risk/scam-alerts/{id}/clear")
    public ResponseEntity<Map<String, Object>> clear(@PathVariable Long id,
                                                     @RequestBody(required = false) Map<String, Object> body,
                                                     HttpSession session, HttpServletRequest request) {
        return ResponseEntity.ok(service.decide(id, false, note(body), manager(session), request));
    }

    @PostMapping("/api/risk/scam-alerts/{id}/escalate")
    public ResponseEntity<Map<String, Object>> escalate(@PathVariable Long id,
                                                        @RequestBody(required = false) Map<String, Object> body,
                                                        HttpSession session, HttpServletRequest request) {
        return ResponseEntity.ok(service.decide(id, true, note(body), manager(session), request));
    }

    private static String note(Map<String, Object> body) {
        Object n = body == null ? null : body.get("note");
        return n == null ? null : n.toString();
    }

    private static User customer(HttpSession session) {
        if (!(session.getAttribute("loggedInUser") instanceof User user) || user.getRole() != Role.CUSTOMER) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Customers only.");
        }
        return user;
    }

    private static User manager(HttpSession session) {
        if (!(session.getAttribute("loggedInUser") instanceof User user) || user.getRole() != Role.BANK_MANAGER) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bank managers only.");
        }
        return user;
    }
}
