package com.epdcl.webdisplay.service.security;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.dto.SupportTicketDto;
import com.epdcl.webdisplay.entity.Account;
import com.epdcl.webdisplay.entity.AuditLog;
import com.epdcl.webdisplay.entity.Customer;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.repo.AccountRepository;
import com.epdcl.webdisplay.repo.AuditLogRepository;
import com.epdcl.webdisplay.repo.SupportTicketRepository;
import com.epdcl.webdisplay.repo.TransactionRepository;
import com.epdcl.webdisplay.repo.UserRepository;
import com.epdcl.webdisplay.service.impl.SupportTicketService;
import com.epdcl.webdisplay.util.Money;

import jakarta.servlet.http.HttpServletRequest;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The customer's Security Center:
 *
 *  - where and when they signed in, and every failed / blocked attempt against
 *    their username (including "N failed attempts since your last visit");
 *  - their transfer limits and what is left today;
 *  - a one-tap "This wasn't me" button that freezes outgoing transfers, forces
 *    a password change and opens an urgent Helpdesk ticket with the evidence
 *    already attached, so no time is lost explaining what happened.
 */
@Service
public class SecurityCenterService {

    private static final Logger log = LogManager.getLogger("SECURITY_CENTER");

    static final List<String> SIGN_IN = List.of("LOGIN");
    static final List<String> AGAINST_USERNAME = List.of("FAILED_LOGIN", "LOGIN_BLOCKED_LOCKED", "LOGIN_LOCKED",
            "PASSWORD_CONFIRM_FAILED");
    static final List<String> ACCOUNT_EVENTS = List.of(
            "LOGIN", "SESSION_REPLACED", "PASSWORD_CHANGED", "CUSTOMER_PHONE_UPDATED", "CUSTOMER_EMAIL_UPDATED",
            "TRANSFER_SENT", "TRANSFER_OTP_SENT", "TRANSFER_REFUSED", "TRANSFER_OTP_FAILED",
            "SECURITY_REPORTED_NOT_ME", "TRANSFERS_FROZEN",
            "TRANSFERS_UNFROZEN", "BENEFICIARY_ADDED", "BENEFICIARY_DELETED",
            "SCAM_CHECK_PASSED", "SCAM_CHECK_BLOCKED",
            "TRUSTED_PERSON_INVITED", "TRUSTED_PERSON_INVITATION_RECEIVED", "TRUSTED_PERSON_ACCEPTED",
            "TRUSTED_PERSON_DECLINED", "TRUSTED_PERSON_INVITE_CANCELLED", "TRUSTED_PERSON_THRESHOLD_CHANGE_REQUESTED",
            "TRUSTED_PERSON_REMOVAL_REQUESTED", "TRUSTED_PERSON_CHANGE_CANCELLED", "TRUSTED_PERSON_STEPPED_DOWN",
            "TRUSTED_PERSON_REMOVED", "TRUSTED_APPROVAL_REQUESTED", "TRUSTED_APPROVAL_APPROVED",
            "TRUSTED_APPROVAL_REJECTED", "TRUSTED_APPROVAL_CANCELLED", "TRUSTED_APPROVAL_GIVEN",
            "TRUSTED_APPROVAL_DECLINED");

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a", Locale.ENGLISH);

    private final AuditLogRepository auditLogs;
    private final AccountRepository accounts;
    private final TransactionRepository transactions;
    private final UserRepository users;
    private final SupportTicketService tickets;
    private final SupportTicketRepository ticketRepository;
    private final SecuritySettingsService settings;
    private final AuditService auditService;

    public SecurityCenterService(
            AuditLogRepository auditLogs,
            AccountRepository accounts,
            TransactionRepository transactions,
            UserRepository users,
            SupportTicketService tickets,
            SupportTicketRepository ticketRepository,
            SecuritySettingsService settings,
            AuditService auditService) {
        this.auditLogs = auditLogs;
        this.accounts = accounts;
        this.transactions = transactions;
        this.users = users;
        this.tickets = tickets;
        this.ticketRepository = ticketRepository;
        this.settings = settings;
        this.auditService = auditService;
    }

    // ------------------------------------------------------------ overview


    // Incident response (optional so existing constructors and tests stay the same).
    private com.epdcl.webdisplay.service.security.incident.EmergencyModeService emergency;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setEmergencyMode(com.epdcl.webdisplay.service.security.incident.EmergencyModeService emergency) {
        this.emergency = emergency;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> overview(User user, Customer customer) {
        Map<String, Object> out = new LinkedHashMap<>();

        List<AuditLog> signIns = auditLogs.findTop30ByUserIdAndActionInOrderByCreatedAtDesc(user.getId(), SIGN_IN);
        // signIns[0] is this visit; signIns[1] the previous one.
        LocalDateTime previousVisit = signIns.size() > 1 ? signIns.get(1).getCreatedAt() : null;
        LocalDateTime since = previousVisit != null ? previousVisit : LocalDateTime.now().minusDays(30);
        long failedSince = auditLogs.countByUsernameIgnoreCaseAndActionInAndCreatedAtAfter(
                user.getUsername(), AGAINST_USERNAME, since);

        out.put("previousVisit", previousVisit == null ? null : event(signIns.get(1)));
        out.put("failedAttemptsSincePreviousVisit", failedSince);
        out.put("recentSignIns", signIns.stream().limit(10).map(SecurityCenterService::event).toList());

        List<AuditLog> timeline = new ArrayList<>();
        timeline.addAll(auditLogs.findTop30ByUserIdAndActionInOrderByCreatedAtDesc(user.getId(), ACCOUNT_EVENTS));
        timeline.addAll(auditLogs.findTop30ByUsernameIgnoreCaseAndActionInOrderByCreatedAtDesc(
                user.getUsername(), AGAINST_USERNAME));
        timeline.sort(Comparator.comparing(AuditLog::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())));
        List<Map<String, Object>> events = new ArrayList<>();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (AuditLog a : timeline) {
            if (a.getId() != null && !seen.add(a.getId())) continue; // LOGIN_LOCKED may appear in both lists
            events.add(event(a));
            if (events.size() >= 25) break;
        }
        out.put("timeline", events);

        SecuritySettingsService.Settings s = settings.get();
        List<Map<String, Object>> accountRows = new ArrayList<>();
        for (Account a : accounts.findByCustomerCustomerId(customer.getCustomerId())) {
            BigDecimal usedToday = Money.of(transactions.sumAmountSince(
                    a.getId(), "TRANSFER_DEBIT", LocalDate.now().atStartOfDay()));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("accountId", a.getId());
            row.put("accountNumber", a.getAccountNumber());
            row.put("active", a.isActive());
            row.put("transfersFrozen", a.isTransfersFrozen());
            row.put("frozenReason", a.getFrozenReason());
            row.put("frozenAt", a.getFrozenAt() == null ? null : a.getFrozenAt().format(WHEN));
            row.put("sentToday", usedToday);
            row.put("remainingToday", s.dailyLimit().subtract(usedToday).max(BigDecimal.ZERO));
            accountRows.add(row);
        }
        out.put("accounts", accountRows);

        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("perTransferLimit", s.perTransferLimit());
        limits.put("dailyLimit", s.dailyLimit());
        limits.put("otpThreshold", s.otpThreshold());
        out.put("limits", limits);
        // Emergency Security Mode notice for the customer banner ("" when everything is normal).
        out.put("securityNotice", emergency == null ? "" : emergency.get().noticeForCustomers());
        return out;
    }

    static Map<String, Object> event(AuditLog a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", a.getAction());
        m.put("title", title(a.getAction()));
        m.put("severity", severity(a.getAction()));
        m.put("when", a.getCreatedAt() == null ? "-" : a.getCreatedAt().format(WHEN));
        m.put("ip", a.getIpAddress() == null ? "-" : a.getIpAddress());
        m.put("device", device(a.getUserAgent()));
        m.put("details", a.getDetails());
        return m;
    }

    static String title(String action) {
        return switch (action == null ? "" : action) {
            case "LOGIN" -> "Signed in";
            case "SESSION_REPLACED" -> "Signed in from another place (older session ended)";
            case "FAILED_LOGIN" -> "Failed sign-in attempt";
            case "LOGIN_LOCKED" -> "Sign-in paused after repeated failures";
            case "LOGIN_BLOCKED_LOCKED" -> "Sign-in attempt while paused";
            case "PASSWORD_CHANGED" -> "Password changed";
            case "CUSTOMER_PHONE_UPDATED" -> "Phone number changed";
            case "CUSTOMER_EMAIL_UPDATED" -> "E-mail address changed";
            case "TRANSFER_SENT" -> "Money sent";
            case "TRANSFER_OTP_SENT" -> "One-time code sent for a transfer";
            case "TRANSFER_REFUSED" -> "Transfer refused (no money moved)";
            case "TRANSFER_OTP_FAILED" -> "Wrong one-time code entered for a transfer";
            case "PASSWORD_CONFIRM_FAILED" -> "Wrong current password when changing password";
            case "SECURITY_REPORTED_NOT_ME" -> "You reported unrecognised activity";
            case "TRANSFERS_FROZEN" -> "Outgoing transfers frozen";
            case "TRANSFERS_UNFROZEN" -> "Outgoing transfers restored";
            case "SCAM_CHECK_PASSED" -> "Safety questions answered before a transfer";
            case "SCAM_CHECK_BLOCKED" -> "Payment stopped by the scam safety questions";
            case "TRUSTED_PERSON_INVITED" -> "TrustCircle: trusted person invited";
            case "TRUSTED_PERSON_INVITATION_RECEIVED" -> "TrustCircle: someone asked you to be their trusted person";
            case "TRUSTED_PERSON_ACCEPTED" -> "TrustCircle: trusted person accepted";
            case "TRUSTED_PERSON_DECLINED" -> "TrustCircle: invitation declined";
            case "TRUSTED_PERSON_INVITE_CANCELLED" -> "TrustCircle: invitation cancelled";
            case "TRUSTED_PERSON_THRESHOLD_CHANGE_REQUESTED" -> "TrustCircle: approval amount change requested";
            case "TRUSTED_PERSON_REMOVAL_REQUESTED" -> "TrustCircle: removal requested";
            case "TRUSTED_PERSON_CHANGE_CANCELLED" -> "TrustCircle: pending change cancelled";
            case "TRUSTED_PERSON_STEPPED_DOWN" -> "TrustCircle: trusted person stepped down";
            case "TRUSTED_PERSON_REMOVED" -> "TrustCircle ended";
            case "TRUSTED_APPROVAL_REQUESTED" -> "TrustCircle: approval requested for a payment";
            case "TRUSTED_APPROVAL_APPROVED" -> "TrustCircle: your payment was approved";
            case "TRUSTED_APPROVAL_REJECTED" -> "TrustCircle: your payment was declined";
            case "TRUSTED_APPROVAL_CANCELLED" -> "TrustCircle: approval request cancelled";
            case "TRUSTED_APPROVAL_GIVEN" -> "TrustCircle: you approved a payment";
            case "TRUSTED_APPROVAL_DECLINED" -> "TrustCircle: you declined a payment";
            case "BENEFICIARY_ADDED" -> "Beneficiary added";
            case "BENEFICIARY_DELETED" -> "Beneficiary removed";
            default -> action;
        };
    }

    static String severity(String action) {
        return switch (action == null ? "" : action) {
            case "FAILED_LOGIN", "LOGIN_BLOCKED_LOCKED", "SESSION_REPLACED", "TRANSFER_REFUSED",
                 "TRANSFER_OTP_FAILED", "PASSWORD_CONFIRM_FAILED" -> "warning";
            case "LOGIN_LOCKED", "SECURITY_REPORTED_NOT_ME", "TRANSFERS_FROZEN", "SCAM_CHECK_BLOCKED",
                 "TRUSTED_PERSON_STEPPED_DOWN", "TRUSTED_APPROVAL_REJECTED" -> "danger";
            default -> "info";
        };
    }

    /** "Chrome on Windows" from a User-Agent header (good enough for people, not for analytics). */
    static String device(String ua) {
        if (ua == null || ua.isBlank()) return "Unknown device";
        String u = ua.toLowerCase(Locale.ROOT);
        String browser = u.contains("edg/") ? "Edge"
                : u.contains("opr/") || u.contains("opera") ? "Opera"
                : u.contains("firefox/") ? "Firefox"
                : u.contains("chrome/") || u.contains("crios/") ? "Chrome"
                : u.contains("safari/") ? "Safari"
                : u.startsWith("curl/") ? "curl (command line)"
                : u.contains("postman") ? "Postman"
                : u.contains("python") ? "Python script"
                : "Unknown browser";
        String os = u.contains("windows") ? "Windows"
                : u.contains("iphone") || u.contains("ipad") ? "iOS"
                : u.contains("android") ? "Android"
                : u.contains("mac os") || u.contains("macintosh") ? "macOS"
                : u.contains("linux") ? "Linux"
                : null;
        return os == null ? browser : browser + " on " + os;
    }

    // ------------------------------------------------------------ "This wasn't me"

    /** Reason shown in the frozen-accounts list: the customer's own words when given (fits 255 chars). */
    public static String frozenReason(String customerNote, Long ticketId) {
        String ticket = ticketId == null ? "" : " (ticket #" + ticketId + ")";
        if (customerNote == null || customerNote.isBlank()) {
            return "Customer reported activity they did not recognise" + ticket;
        }
        String prefix = "Customer reported: \"";
        int room = 255 - prefix.length() - 1 - ticket.length();
        String note = customerNote.replaceAll("\\s+", " ").trim();
        if (note.length() > room) {
            note = note.substring(0, Math.max(0, room - 3)) + "...";
        }
        return prefix + note + "\"" + ticket;
    }

    public record ReportResult(Long ticketId, int frozenAccounts) { }

    @Transactional
    public ReportResult reportNotMe(User user, Customer customer, String note, HttpServletRequest request) {
        LocalDateTime now = LocalDateTime.now();
        String customerNote = note == null ? "" : note.trim();
        if (customerNote.length() > 500) {
            customerNote = customerNote.substring(0, 500);
        }

        // 1) Freeze outgoing money on every account of this customer. A targeted
        //    UPDATE (not load-and-save) so a concurrent transfer's balance can
        //    never be overwritten.
        int frozen = 0;
        List<Long> accountIds = accounts.findByCustomerCustomerId(customer.getCustomerId())
                .stream().map(Account::getId).toList();
        String reason = frozenReason(customerNote, null);
        List<Long> frozenNow = new java.util.ArrayList<>();
        for (Long accountId : accountIds) {
            if (accounts.freeze(accountId, reason, now) > 0) {
                frozen++;
                frozenNow.add(accountId);
            }
        }

        // 2) Force a new password before anything else can be done.
        User fresh = users.findById(user.getId()).orElse(user);
        fresh.setMustChangePassword(true);
        users.save(fresh);

        // 3) Urgent Helpdesk ticket with the evidence already attached.
        Map<String, Object> facts = overview(fresh, customer);
        StringBuilder evidence = new StringBuilder();
        evidence.append("The customer pressed \"This wasn't me\" in the Security Center at ")
                .append(now.format(WHEN)).append(" from IP ")
                .append(request == null ? "-" : request.getRemoteAddr()).append(".\n");
        if (!customerNote.isEmpty()) {
            evidence.append("Customer's note: ").append(customerNote).append("\n");
        }
        evidence.append("\nAutomatic actions taken: outgoing transfers frozen on ").append(frozen)
                .append(" account(s); password change required at next step.\n")
                .append("\nRecent activity (newest first):\n");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> timeline = (List<Map<String, Object>>) facts.get("timeline");
        int n = 0;
        for (Map<String, Object> e : timeline) {
            evidence.append(" - ").append(e.get("when")).append(" | ").append(e.get("title"))
                    .append(" | IP ").append(e.get("ip")).append(" | ").append(e.get("device")).append("\n");
            if (++n >= 15) break;
        }
        evidence.append("\nTo restore transfers after verifying the customer, a Bank Manager can use "
                + "Risk Review > Frozen accounts.");

        SupportTicketDto dto = new SupportTicketDto();
        dto.setCategory("ACCOUNT");
        dto.setSubject("SECURITY ALERT: customer reported unrecognised activity");
        dto.setDescription(evidence.toString());
        dto.setPriority("URGENT");
        SupportTicketDto created = tickets.createTicket(customer.getCustomerId(), dto);
        ticketRepository.findById(created.getTicketId()).ifPresent(t -> {
            t.setCreatedVia("SECURITY_CENTER");
            ticketRepository.save(t);
        });
        // Now that the ticket exists, show its number (and the customer's words)
        // to the bank manager in the frozen-accounts list.
        String withTicket = frozenReason(customerNote, created.getTicketId());
        for (Long accountId : frozenNow) {
            accounts.updateFrozenReason(accountId, withTicket);
        }

        auditService.recordActivity(fresh, "SECURITY_REPORTED_NOT_ME",
                "Customer reported unrecognised activity. Transfers frozen on " + frozen
                        + " account(s), password change required, ticket #" + created.getTicketId() + " opened."
                        + (customerNote.isEmpty() ? "" : " Note: " + customerNote), request);
        log.warn("SECURITY_REPORTED_NOT_ME user={} customerId={} frozen={} ticket={}",
                fresh.getUsername(), customer.getCustomerId(), frozen, created.getTicketId());
        return new ReportResult(created.getTicketId(), frozen);
    }
}
