package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.dto.SupportTicketDto;
import com.epdcl.webdisplay.entity.AuditLog;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.SupportTicket;
import com.epdcl.webdisplay.entity.TransferReview;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.exception.TransferException;
import com.epdcl.webdisplay.repo.AccountRepository;
import com.epdcl.webdisplay.repo.AuditLogRepository;
import com.epdcl.webdisplay.repo.SupportTicketRepository;
import com.epdcl.webdisplay.repo.TransactionRepository;
import com.epdcl.webdisplay.repo.TransferReviewRepository;
import com.epdcl.webdisplay.repo.UserRepository;
import com.epdcl.webdisplay.service.impl.SupportTicketService;
import com.epdcl.webdisplay.service.security.SecurityCenterService;
import com.epdcl.webdisplay.service.security.transfer.TransferReviewService;
import com.epdcl.webdisplay.testsupport.Fakes;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecurityCenterAndReviewTest {

    private final TransferWorld w = new TransferWorld();
    private final Fakes.Table<User> users = new Fakes.Table<>();
    private final Fakes.Table<SupportTicket> tickets = new Fakes.Table<>();
    private final List<SupportTicketDto> createdTickets = new ArrayList<>();
    private final Fakes.Table<TransferReview> reviews = w.reviews;

    private SecurityCenterService center() {
        users.save(w.raviUser);
        SupportTicketService ticketService = Fakes.stub(SupportTicketService.class, Map.of("createTicket", a -> {
            SupportTicketDto dto = (SupportTicketDto) a[1];
            SupportTicket t = new SupportTicket();
            tickets.save(t);
            dto.setTicketId(t.getTicketId());
            createdTickets.add(dto);
            return dto;
        }));
        return new SecurityCenterService(
                Fakes.repository(AuditLogRepository.class, w.audit),
                Fakes.repository(AccountRepository.class, w.accounts),
                Fakes.repository(TransactionRepository.class, w.ledger),
                Fakes.repository(UserRepository.class, users),
                ticketService,
                Fakes.repository(SupportTicketRepository.class, tickets),
                w.settings,
                w.auditService);
    }

    private void log(User user, String typedName, String action, LocalDateTime at, String ip, String agent) {
        AuditLog l = new AuditLog();
        l.setUserId(user == null ? null : user.getId());
        l.setUsername(typedName);
        l.setAction(action);
        l.setIpAddress(ip);
        l.setUserAgent(agent);
        TransferWorld.set(l, "createdAt", at);
        w.audit.save(l);
    }

    @Test
    void overviewCountsFailedAttemptsSinceThePreviousVisit() {
        LocalDateTime now = LocalDateTime.now();
        String chromeWin = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0 Safari/537.36";
        log(w.raviUser, "ravi", "LOGIN", now.minusDays(2), "10.0.0.1", chromeWin);
        log(null, "RAVI", "FAILED_LOGIN", now.minusDays(3), "198.51.100.9", "curl/8.5.0");   // before previous visit
        log(null, "ravi", "FAILED_LOGIN", now.minusHours(5), "198.51.100.9", "curl/8.5.0");
        log(null, "Ravi", "FAILED_LOGIN", now.minusHours(4), "198.51.100.9", "curl/8.5.0");
        log(null, "ravi", "LOGIN_BLOCKED_LOCKED", now.minusHours(3), "198.51.100.9", "curl/8.5.0");
        log(null, "sita", "FAILED_LOGIN", now.minusHours(3), "198.51.100.9", "curl/8.5.0"); // someone else
        log(w.raviUser, "ravi", "LOGIN", now.minusMinutes(1), "10.0.0.1", chromeWin);

        Map<String, Object> o = center().overview(w.raviUser, w.ravi);
        assertEquals(3L, o.get("failedAttemptsSincePreviousVisit"));
        @SuppressWarnings("unchecked")
        Map<String, Object> previous = (Map<String, Object>) o.get("previousVisit");
        assertEquals("Chrome on Windows", previous.get("device"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> timeline = (List<Map<String, Object>>) o.get("timeline");
        assertEquals("Signed in", timeline.get(0).get("title"), "newest first");
        assertTrue(timeline.stream().anyMatch(e -> "curl (command line)".equals(e.get("device"))));
        assertFalse(timeline.stream().anyMatch(e -> "sita".equals(e.get("details"))));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> accounts = (List<Map<String, Object>>) o.get("accounts");
        assertEquals(1, accounts.size());
        assertEquals(0, ((BigDecimal) accounts.get(0).get("remainingToday")).compareTo(new BigDecimal("200000.00")));
    }

    @Test
    void thisWasntMeFreezesTransfersForcesNewPasswordAndOpensUrgentTicket() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        log(w.raviUser, "ravi", "LOGIN", LocalDateTime.now().minusMinutes(3), "203.0.113.66", "python-requests/2.31");
        var req = Fakes.request("POST", "/api/customer/security/not-me", "10.0.0.1", Fakes.session(), Map.of(), Map.of());

        SecurityCenterService.ReportResult r = center().reportNotMe(w.raviUser, w.ravi, "I did not log in at 3am", req);

        assertEquals(1, r.frozenAccounts());
        assertTrue(w.raviAcc.isTransfersFrozen());
        assertEquals("Customer reported: \"I did not log in at 3am\" (ticket #" + r.ticketId() + ")",
                w.raviAcc.getFrozenReason(), "the bank manager sees the customer's own words and the ticket");
        assertTrue(users.rows.get(w.raviUser.getId()).isMustChangePassword(), "password change forced");
        SupportTicketDto ticket = createdTickets.get(0);
        assertEquals("URGENT", ticket.getPriority());
        assertTrue(ticket.getDescription().contains("I did not log in at 3am"));
        assertTrue(ticket.getDescription().contains("203.0.113.66"), "evidence (the suspicious sign-in) attached");
        assertEquals("SECURITY_CENTER", tickets.all().get(0).getCreatedVia());
        assertTrue(w.audit.all().stream().anyMatch(a -> a.getAction().equals("SECURITY_REPORTED_NOT_ME")));

        TransferException blocked = assertThrows(TransferException.class,
                () -> w.service.transfer(w.cmd("1.00", "k-after-report", null)));
        assertEquals("TRANSFERS_FROZEN", blocked.getCode(), "an attacker can no longer move money");

        assertEquals(0, center().reportNotMe(w.raviUser, w.ravi, null, req).frozenAccounts(), "already frozen");
    }

    // ------------------------------------------------------------------ manager review

    private TransferReviewService reviewService() {
        reviews.on("findForUpdate", a -> Optional.ofNullable(reviews.rows.get(a[0])))
                .on("findTop100ByStatusOrderByCreatedAtDesc", a -> reviews.all().stream()
                        .filter(r -> r.getStatus().equals(a[0])).toList())
                .on("findTop100ByStatusNotOrderByReviewedAtDesc", a -> reviews.all().stream()
                        .filter(r -> !r.getStatus().equals(a[0])).toList())
                .on("countByStatus", a -> reviews.all().stream().filter(r -> r.getStatus().equals(a[0])).count());
        return new TransferReviewService(Fakes.repository(TransferReviewRepository.class, reviews),
                Fakes.repository(AccountRepository.class, w.accounts), w.auditService,
                Fakes.repository(AuditLogRepository.class, w.audit));
    }

    private TransferReview flagged() {
        TransferReview r = new TransferReview();
        r.setBankTransactionId(1L);
        r.setReferenceNumber("BT123");
        r.setSenderAccountId(w.raviAcc.getId());
        r.setSenderAccountNumber(w.raviAcc.getAccountNumber());
        r.setRecipientAccountNumber(w.sitaAcc.getAccountNumber());
        r.setAmount(new BigDecimal("75000.00"));
        r.setRiskScore(85);
        r.setReasons("LARGE_AMOUNT (+60): x | NEW_RECIPIENT_HIGH_VALUE (+25): y");
        reviews.save(r);
        return r;
    }

    private static User manager() {
        User m = new User();
        m.setId(99L);
        m.setUsername("manager1");
        m.setRole(Role.BANK_MANAGER);
        return m;
    }

    @Test
    void managerClearsOrEscalatesWithANoteAndEscalationFreezesTheSender() {
        TransferReviewService svc = reviewService();
        TransferReview a = flagged();
        TransferReview b = flagged();
        var req = Fakes.request("POST", "/api/risk", "10.0.0.2", Fakes.session(), Map.of(), Map.of());

        assertEquals(2L, svc.queue(true).get("openCount"));
        assertThrows(IllegalArgumentException.class, () -> svc.decide(a.getId(), false, "ok", manager(), req),
                "a reason is required");

        svc.decide(a.getId(), false, "Customer called and confirmed", manager(), req);
        assertEquals("CLEARED", a.getStatus());
        assertFalse(w.raviAcc.isTransfersFrozen());
        IllegalArgumentException again = assertThrows(IllegalArgumentException.class,
                () -> svc.decide(a.getId(), true, "changed my mind", manager(), req));
        assertTrue(again.getMessage().contains("already closed by manager1"));

        svc.decide(b.getId(), true, "Recipient account linked to fraud report", manager(), req);
        assertEquals("ESCALATED", b.getStatus());
        assertTrue(w.raviAcc.isTransfersFrozen());
        assertEquals(1, svc.frozenAccounts().size());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) svc.queue(true).get("reviews");
        assertTrue(rows.isEmpty());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> closed = (List<Map<String, Object>>) svc.queue(false).get("reviews");
        assertEquals(2, closed.size());
        assertEquals(List.of("LARGE_AMOUNT (+60): x", "NEW_RECIPIENT_HIGH_VALUE (+25): y"), closed.get(0).get("reasons"));

        String number = w.raviAcc.getAccountNumber();
        assertThrows(IllegalArgumentException.class, () -> svc.unfreeze(number, "", manager(), req));
        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
                () -> svc.unfreeze("DC0000000000", "Verified at branch", manager(), req));
        assertEquals("No account with number DC0000000000 was found.", unknown.getMessage());
        svc.unfreeze(number, "Verified customer at branch with ID", manager(), req);
        assertFalse(w.raviAcc.isTransfersFrozen());
        assertTrue(w.audit.all().stream().anyMatch(l -> l.getAction().equals("TRANSFERS_UNFROZEN")));
        assertThrows(IllegalArgumentException.class,
                () -> svc.unfreeze(number, "second time", manager(), req), "not frozen any more");
    }

    @Test
    void frozenReasonWithoutANoteAndWithAVeryLongNoteStillFits() {
        assertEquals("Customer reported activity they did not recognise (ticket #5)",
                SecurityCenterService.frozenReason(null, 5L));
        String longNote = "x".repeat(600);
        String reason = SecurityCenterService.frozenReason(longNote, 123456L);
        assertTrue(reason.length() <= 255, "fits the column: " + reason.length());
        assertTrue(reason.endsWith("...\" (ticket #123456)"));
    }

    @Test
    void refusedTransfersAreListedForTheManager() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        w.auditService.recordActivity(w.raviUser, "TRANSFER_REFUSED",
                "DAILY_LIMIT: This transfer would go over your daily transfer limit", null);
        w.auditService.recordActivity(w.raviUser, "TRANSFER_OTP_FAILED", "Incorrect code. 4 attempts left.", null);
        w.auditService.recordActivity(w.raviUser, "TRANSFER_SENT", "fine", null);
        List<Map<String, Object>> rows = reviewService().refusedAttempts();
        assertEquals(2, rows.size());
        assertTrue(rows.stream().anyMatch(m -> "Transfer refused".equals(m.get("kind"))
                && ((String) m.get("details")).startsWith("DAILY_LIMIT")));
        assertTrue(rows.stream().anyMatch(m -> "Wrong one-time code".equals(m.get("kind"))));
    }
}
