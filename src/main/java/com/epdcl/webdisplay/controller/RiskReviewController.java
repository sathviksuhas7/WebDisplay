package com.epdcl.webdisplay.controller;

import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.service.security.transfer.TransferReviewService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/** Bank manager risk review (BANK_MANAGER only; also enforced by SessionAuthenticationFilter). */
@RestController
@RequestMapping("/api/risk")
public class RiskReviewController {

    private final TransferReviewService service;

    public RiskReviewController(TransferReviewService service) {
        this.service = service;
    }

    @GetMapping("/reviews")
    public ResponseEntity<Map<String, Object>> reviews(
            @RequestParam(value = "status", defaultValue = "OPEN") String status, HttpSession session) {
        manager(session);
        return ResponseEntity.ok(service.queue(!"CLOSED".equalsIgnoreCase(status)));
    }

    @PostMapping("/reviews/{id}/clear")
    public ResponseEntity<Map<String, Object>> clear(@PathVariable Long id,
                                                     @RequestBody(required = false) Map<String, Object> body,
                                                     HttpSession session, HttpServletRequest request) {
        return ResponseEntity.ok(service.decide(id, false, note(body), manager(session), request));
    }

    @PostMapping("/reviews/{id}/escalate")
    public ResponseEntity<Map<String, Object>> escalate(@PathVariable Long id,
                                                        @RequestBody(required = false) Map<String, Object> body,
                                                        HttpSession session, HttpServletRequest request) {
        return ResponseEntity.ok(service.decide(id, true, note(body), manager(session), request));
    }

    @GetMapping("/refused-attempts")
    public ResponseEntity<List<Map<String, Object>>> refused(HttpSession session) {
        manager(session);
        return ResponseEntity.ok(service.refusedAttempts());
    }

    @GetMapping("/frozen-accounts")
    public ResponseEntity<List<Map<String, Object>>> frozen(HttpSession session) {
        manager(session);
        return ResponseEntity.ok(service.frozenAccounts());
    }

    /** Body: {"accountNumber": "...", "note": "how the customer was verified"} */
    @PostMapping("/frozen-accounts/unfreeze")
    public ResponseEntity<Map<String, Object>> unfreeze(@RequestBody(required = false) Map<String, Object> body,
                                                        HttpSession session, HttpServletRequest request) {
        User manager = manager(session);
        Object number = body == null ? null : body.get("accountNumber");
        service.unfreeze(number == null ? null : number.toString(), note(body), manager, request);
        return ResponseEntity.ok(Map.of("message", "Outgoing transfers restored on account " + number + "."));
    }

    private static String note(Map<String, Object> body) {
        Object n = body == null ? null : body.get("note");
        return n == null ? null : n.toString();
    }

    private static User manager(HttpSession session) {
        if (!(session.getAttribute("loggedInUser") instanceof User user) || user.getRole() != Role.BANK_MANAGER) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bank managers only.");
        }
        return user;
    }
}
