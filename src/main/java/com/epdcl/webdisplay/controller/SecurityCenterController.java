package com.epdcl.webdisplay.controller;

import com.epdcl.webdisplay.entity.Customer;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.repo.CustomerRepository;
import com.epdcl.webdisplay.service.security.SecurityCenterService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

/** Customer Security Center (customers only; also enforced by SessionAuthenticationFilter). */
@RestController
@RequestMapping("/api/customer/security")
public class SecurityCenterController {

    private final SecurityCenterService securityCenter;
    private final CustomerRepository customers;

    public SecurityCenterController(SecurityCenterService securityCenter, CustomerRepository customers) {
        this.securityCenter = securityCenter;
        this.customers = customers;
    }

    @GetMapping("/overview")
    public ResponseEntity<Map<String, Object>> overview(HttpSession session) {
        User user = customerUser(session);
        return ResponseEntity.ok(securityCenter.overview(user, customerOf(user)));
    }

    /** "This wasn't me": freeze transfers, force a new password, open an urgent ticket. */
    @PostMapping("/not-me")
    public ResponseEntity<Map<String, Object>> reportNotMe(
            @RequestBody(required = false) Map<String, Object> body,
            HttpSession session,
            HttpServletRequest request) {
        User user = customerUser(session);
        Object note = body == null ? null : body.get("note");
        SecurityCenterService.ReportResult result = securityCenter.reportNotMe(
                user, customerOf(user), note == null ? null : note.toString(), request);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ticketId", result.ticketId());
        out.put("frozenAccounts", result.frozenAccounts());
        out.put("nextStep", request.getContextPath() + "/change-password");
        out.put("message", "We have frozen outgoing transfers on your account and opened urgent ticket #"
                + result.ticketId() + ". Please set a new password now. Our team will contact you.");
        return ResponseEntity.ok(out);
    }

    private static User customerUser(HttpSession session) {
        if (!(session.getAttribute("loggedInUser") instanceof User user) || user.getRole() != Role.CUSTOMER) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Customers only.");
        }
        return user;
    }

    private Customer customerOf(User user) {
        return customers.findByUserId(user.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer profile not found."));
    }
}
