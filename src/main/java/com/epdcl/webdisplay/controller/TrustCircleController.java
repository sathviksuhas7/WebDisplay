package com.epdcl.webdisplay.controller;

import com.epdcl.webdisplay.entity.Customer;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.repo.CustomerRepository;
import com.epdcl.webdisplay.service.security.trust.TrustCircleService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/**
 * TrustCircle endpoints (customers only: SessionAuthenticationFilter restricts
 * /api/customer/** to CUSTOMER, and every method checks again here).
 *
 *   GET  /api/customer/trust-circle                          panel data (also delivers requests for me)
 *   POST /api/customer/trust-circle/invite                   {accountNumber, threshold}
 *   POST /api/customer/trust-circle/invite/cancel
 *   POST /api/customer/trust-circle/threshold                {threshold}        (takes effect after 24 h)
 *   POST /api/customer/trust-circle/remove                                       (takes effect after 24 h)
 *   POST /api/customer/trust-circle/pending-change/cancel
 *   POST /api/customer/trust-circle/relationships/{id}/accept | decline | step-down
 *   GET  /api/customer/trust-circle/requests                 pending requests for me (starts their 1-hour clock)
 *   POST /api/customer/trust-circle/requests/{id}/send-code
 *   POST /api/customer/trust-circle/requests/{id}/approve    {challengeId, otp}
 *   POST /api/customer/trust-circle/requests/{id}/reject
 *   GET  /api/customer/trust-circle/approvals/{id}           sender: status of my request
 *   POST /api/customer/trust-circle/approvals/{id}/cancel    sender: cancel my request
 */
@RestController
@RequestMapping("/api/customer/trust-circle")
public class TrustCircleController {

    private final TrustCircleService service;
    private final CustomerRepository customers;

    public TrustCircleController(TrustCircleService service, CustomerRepository customers) {
        this.service = service;
        this.customers = customers;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> overview(HttpSession session) {
        User u = user(session);
        return ResponseEntity.ok(service.overview(u, customer(u)));
    }

    @PostMapping("/invite")
    public ResponseEntity<Map<String, Object>> invite(@RequestBody(required = false) Map<String, Object> body,
                                                      HttpSession session, HttpServletRequest request) {
        User u = user(session);
        return ResponseEntity.ok(service.invite(u, customer(u), text(body, "accountNumber"), value(body, "threshold"), request));
    }

    @PostMapping("/invite/cancel")
    public ResponseEntity<Map<String, Object>> cancelInvite(HttpSession session, HttpServletRequest request) {
        User u = user(session);
        return ResponseEntity.ok(service.cancelInvite(u, customer(u), request));
    }

    @PostMapping("/threshold")
    public ResponseEntity<Map<String, Object>> threshold(@RequestBody(required = false) Map<String, Object> body,
                                                         HttpSession session, HttpServletRequest request) {
        User u = user(session);
        return ResponseEntity.ok(service.changeThreshold(u, customer(u), value(body, "threshold"), request));
    }

    @PostMapping("/remove")
    public ResponseEntity<Map<String, Object>> remove(HttpSession session, HttpServletRequest request) {
        User u = user(session);
        return ResponseEntity.ok(service.requestRemoval(u, customer(u), request));
    }

    @PostMapping("/pending-change/cancel")
    public ResponseEntity<Map<String, Object>> cancelChange(HttpSession session, HttpServletRequest request) {
        User u = user(session);
        return ResponseEntity.ok(service.cancelPendingChange(u, customer(u), request));
    }

    @PostMapping("/relationships/{id}/accept")
    public ResponseEntity<Map<String, Object>> accept(@PathVariable Long id, HttpSession session, HttpServletRequest request) {
        User u = user(session);
        return ResponseEntity.ok(service.accept(u, customer(u), id, request));
    }

    @PostMapping("/relationships/{id}/decline")
    public ResponseEntity<Map<String, Object>> decline(@PathVariable Long id, HttpSession session, HttpServletRequest request) {
        User u = user(session);
        return ResponseEntity.ok(service.decline(u, customer(u), id, request));
    }

    @PostMapping("/relationships/{id}/step-down")
    public ResponseEntity<Map<String, Object>> stepDown(@PathVariable Long id, HttpSession session, HttpServletRequest request) {
        User u = user(session);
        return ResponseEntity.ok(service.stepDown(u, customer(u), id, request));
    }

    @GetMapping("/requests")
    public ResponseEntity<List<Map<String, Object>>> requests(HttpSession session) {
        return ResponseEntity.ok(service.requestsForMe(user(session)));
    }

    @PostMapping("/requests/{id}/send-code")
    public ResponseEntity<Map<String, Object>> sendCode(@PathVariable String id, HttpSession session) {
        return ResponseEntity.ok(service.sendApprovalCode(user(session), id));
    }

    @PostMapping("/requests/{id}/approve")
    public ResponseEntity<Map<String, Object>> approve(@PathVariable String id,
                                                       @RequestBody(required = false) Map<String, Object> body,
                                                       HttpSession session, HttpServletRequest request) {
        return ResponseEntity.ok(service.approve(user(session), id, text(body, "challengeId"), text(body, "otp"), request));
    }

    @PostMapping("/requests/{id}/reject")
    public ResponseEntity<Map<String, Object>> reject(@PathVariable String id, HttpSession session, HttpServletRequest request) {
        return ResponseEntity.ok(service.reject(user(session), id, request));
    }

    @GetMapping("/approvals/{id}")
    public ResponseEntity<Map<String, Object>> status(@PathVariable String id, HttpSession session) {
        return ResponseEntity.ok(service.status(user(session), id));
    }

    @PostMapping("/approvals/{id}/cancel")
    public ResponseEntity<Map<String, Object>> cancel(@PathVariable String id, HttpSession session, HttpServletRequest request) {
        return ResponseEntity.ok(service.cancel(user(session), id, request));
    }

    private static User user(HttpSession session) {
        if (!(session.getAttribute("loggedInUser") instanceof User u) || u.getRole() != Role.CUSTOMER) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Customers only.");
        }
        return u;
    }

    private Customer customer(User u) {
        return customers.findByUserId(u.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "Customer profile not found."));
    }

    private static String text(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
        return v == null ? null : v.toString();
    }

    private static Object value(Map<String, Object> body, String key) {
        return body == null ? null : body.get(key);
    }
}
