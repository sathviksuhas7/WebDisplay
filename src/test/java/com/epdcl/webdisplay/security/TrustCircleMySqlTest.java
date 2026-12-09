package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.controller.AccountController;
import com.epdcl.webdisplay.controller.ScamShieldController;
import com.epdcl.webdisplay.controller.TrustCircleController;
import com.epdcl.webdisplay.entity.Account;
import com.epdcl.webdisplay.entity.Customer;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.exception.TransferException;
import com.epdcl.webdisplay.repo.AccountRepository;
import com.epdcl.webdisplay.repo.CustomerRepository;
import com.epdcl.webdisplay.repo.UserRepository;
import com.epdcl.webdisplay.service.impl.OtpDeliveryService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * TrustCircle against the real MySQL database, through the real controllers,
 * services and transactions. Only code delivery is replaced (codes are captured
 * so the test can type them). Every test uses its own new customers.
 * Time-based steps (24-hour activation, deadlines) are moved with SQL.
 */
@SpringBootTest(properties = {
        "app.document.upload-dir=${java.io.tmpdir}/webdisplay-test/id-documents",
        "app.document.quarantine.dir=${java.io.tmpdir}/webdisplay-test/quarantine",
        "app.document.encryption.key-file=${java.io.tmpdir}/webdisplay-test/keys/document.key",
        "app.backup.monitor=false",
        "app.alerts.enabled=false",
        "app.scheduler.enabled=false"
})
class TrustCircleMySqlTest {

    static final Map<String, String> CODES = new ConcurrentHashMap<>();

    @TestConfiguration
    static class CaptureCodes {
        @Bean
        @Primary
        OtpDeliveryService capturingOtpDelivery() {
            return (destination, otp, purpose) -> CODES.put(destination, otp);
        }
    }

    @Autowired AccountController accountController;
    @Autowired TrustCircleController tc;
    @Autowired ScamShieldController scamController;
    @Autowired UserRepository users;
    @Autowired CustomerRepository customers;
    @Autowired AccountRepository accounts;
    @Autowired JdbcTemplate jdbc;

    /** Every test runs with the DEFAULT transfer limits, whatever an admin saved in this test database. */
    @org.junit.jupiter.api.BeforeEach
    void pinDefaultTransferLimits() {
        jdbc.update("DELETE FROM app_settings WHERE setting_key LIKE 'transfer.%'");
    }

    private static final AtomicLong SEQ = new AtomicLong(System.currentTimeMillis() % 1_000_000_000L + 400_000_000L);
    private static final BigDecimal LIMIT = new BigDecimal("1000.00");

    // ================================================================ fixture

    record Party(User user, Customer customer, Account account, MockHttpSession session, String phone) { }

    private Party person(String balance, LocalDate dob, boolean approvedId) {
        long n = SEQ.incrementAndGet();
        User u = new User();
        u.setUsername("tc" + n);
        u.setEmail("tc" + n + "@example.test");
        u.setPassword("x-not-used");
        u.setRole(Role.CUSTOMER);
        u = users.save(u);
        Customer c = new Customer();
        c.setUser(u);
        c.setCustomerName("Trust" + n + " Person");
        String phone = "8" + String.format("%09d", n % 1_000_000_000L);
        c.setPhone(phone);
        c.setDateOfBirth(dob);
        c = customers.save(c);
        Account a = new Account();
        a.setAccountNumber("TC" + String.format("%010d", SEQ.incrementAndGet() % 10_000_000_000L));
        a.setAccountHolderName(c.getCustomerName());
        a.setAccountType("SAVINGS");
        a.setBalance(new BigDecimal(balance));
        a.setActive(true);
        a.setCustomer(c);
        a = accounts.save(a);
        if (approvedId) {
            jdbc.update("INSERT INTO customer_id_documents (customer_id, account_id, original_file_name, stored_file_name,"
                            + " content_type, file_path, verification_status, uploaded_at) VALUES (?,?,?,?,?,?,'APPROVED',?)",
                    c.getCustomerId(), a.getId(), "id.pdf", "id-" + n + ".pdf.enc", "application/pdf", "/tmp/none",
                    LocalDateTime.now());
        }
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("loggedInUser", u);
        return new Party(u, c, a, s, phone);
    }

    private Party person(String balance) {
        return person(balance, LocalDate.of(1980, 1, 1), true);
    }

    /** Owner + trusted person, invited, accepted and moved past the 24-hour activation. */
    private Party[] activeCircle(String ownerBalance, BigDecimal threshold) {
        Party owner = person(ownerBalance);
        Party trusted = person("0.00");
        invite(owner, trusted, threshold);
        Long rel = relId(owner);
        tc.accept(rel, trusted.session(), http());
        jdbc.update("UPDATE trusted_persons SET activates_at = ? WHERE id = ?", LocalDateTime.now().minusSeconds(1), rel);
        return new Party[]{owner, trusted};
    }

    private void invite(Party owner, Party trusted, BigDecimal threshold) {
        tc.invite(Map.of("accountNumber", trusted.account().getAccountNumber(), "threshold", threshold.toPlainString()),
                owner.session(), http());
    }

    private Long relId(Party owner) {
        return jdbc.queryForObject("SELECT MAX(id) FROM trusted_persons WHERE customer_id = ?", Long.class,
                owner.customer().getCustomerId());
    }

    private String relStatus(Long id) {
        return jdbc.queryForObject("SELECT status FROM trusted_persons WHERE id = ?", String.class, id);
    }

    private String payee() {
        return person("0.00").account().getAccountNumber();
    }

    /** A payee the owner has already paid (so small amounts need no one-time code). */
    private String knownPayee(Party owner) {
        String to = payee();
        jdbc.update("INSERT INTO bank_transactions (from_account_id, to_account_id, transaction_type, amount, status,"
                        + " transaction_date, reference_number, description) SELECT ?, id, 'TRANSFER', 1.00, 'SUCCESS', ?, ?,"
                        + " 'test history' FROM accounts WHERE account_number = ?",
                owner.account().getId(), LocalDateTime.now().minusDays(10), "TCREF" + SEQ.incrementAndGet(), to);
        return to;
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private static MockHttpServletRequest http() {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr("127.0.0.1");
        return r;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(ResponseEntity<?> r) {
        return (Map<String, Object>) r.getBody();
    }

    private ResponseEntity<?> send(Party p, String to, String amount, String key, Map<String, Object> extra) {
        Map<String, Object> req = new HashMap<>();
        req.put("recipientAccountNumber", to);
        req.put("amount", amount);
        if (extra != null) req.putAll(extra);
        return accountController.transfer(p.account().getId(), req, key, p.session(), http());
    }

    private static String code(Runnable r) {
        try {
            r.run();
        } catch (TransferException e) {
            return e.getCode();
        }
        return "NOT_REFUSED";
    }

    private String askApproval(Party p, String to, String amount, String key) {
        ResponseEntity<?> r = send(p, to, amount, key, null);
        assertEquals(428, r.getStatusCode().value(), String.valueOf(r.getBody()));
        assertEquals("TRUSTED_APPROVAL_REQUIRED", body(r).get("code"));
        return (String) body(r).get("approvalId");
    }

    /** The trusted person opens the dashboard (notification), asks for a code and approves. */
    private void approveAs(Party trusted, String approvalId) {
        tc.requests(trusted.session());
        Map<String, Object> sent = tc.sendCode(approvalId, trusted.session()).getBody();
        tc.approve(approvalId, Map.of("challengeId", sent.get("challengeId"), "otp", CODES.get(trusted.phone())),
                trusted.session(), http());
    }

    /** Completes a transfer like the page: questions "No", approval by the trusted person, code. */
    private Map<String, Object> pay(Party p, Party trusted, String to, String amount) {
        String k = key();
        Map<String, Object> extra = new HashMap<>();
        for (int i = 0; i < 5; i++) {
            ResponseEntity<?> r = send(p, to, amount, k, extra);
            Map<String, Object> b = body(r);
            if (r.getStatusCode().value() == 200) return b;
            assertEquals(428, r.getStatusCode().value());
            switch ((String) b.get("code")) {
                case "SCAM_CHECK_REQUIRED" -> {
                    Map<String, Object> req = new HashMap<>();
                    req.put("checkId", b.get("checkId"));
                    req.put("answers", Map.of("ON_CALL", false, "AUTHORITY", false, "RETURNS", false));
                    extra.put("scamCheckId", scamController.answer(req, p.session(), http()).getBody().get("scamCheckId"));
                }
                case "TRUSTED_APPROVAL_REQUIRED" -> {
                    approveAs(trusted, (String) b.get("approvalId"));
                    extra.put("trustedApprovalId", b.get("approvalId"));
                }
                default -> {
                    extra.put("otpChallengeId", b.get("challengeId"));
                    extra.put("otp", CODES.get(p.phone()));
                }
            }
        }
        fail("transfer did not complete");
        return null;
    }

    private String status(String approvalId) {
        return jdbc.queryForObject("SELECT status FROM trusted_approvals WHERE approval_id = ?", String.class, approvalId);
    }

    private int moves(Party p) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM bank_transactions WHERE from_account_id = ? AND transaction_type = 'TRANSFER'"
                + " AND description <> 'test history'", Integer.class, p.account().getId());
    }

    private BigDecimal balance(Party p) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, p.account().getId());
    }

    private int otpRows(Party p) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM transfer_otp_challenges WHERE user_id = ?", Integer.class, p.user().getId());
    }

    // ================================================================ 1-3: setup

    @Test
    void t01_inviteAcceptThenActiveOnlyAfter24Hours() {
        Party owner = person("100000.00");
        Party trusted = person("0.00");
        invite(owner, trusted, LIMIT);
        Long rel = relId(owner);
        assertEquals("INVITED", relStatus(rel));
        String to = payee();
        assertEquals("OTP_REQUIRED", body(send(owner, to, "5000.00", key(), null)).get("code"), "invited: no effect yet");

        Map<String, Object> view = tc.accept(rel, trusted.session(), http()).getBody();
        assertEquals("ACTIVE", relStatus(rel));
        assertEquals("OTP_REQUIRED", body(send(owner, to, "5000.00", key(), null)).get("code"),
                "accepted but inside the 24-hour cooling period: no effect yet");
        assertNotNull(view.get("protecting"));

        jdbc.update("UPDATE trusted_persons SET activates_at = ? WHERE id = ?", LocalDateTime.now().minusSeconds(1), rel);
        assertNotNull(askApproval(owner, to, "5000.00", key()), "active after 24 hours");
    }

    @Test
    void t02_eligibilityRules() {
        Party owner = person("100000.00");
        Party minor = person("0.00", LocalDate.now().minusYears(18).plusDays(1), true);
        Party noDob = person("0.00", null, true);
        Party noId = person("0.00", LocalDate.of(1990, 1, 1), false);
        Party ok = person("0.00");

        assertEquals("TRUSTED_PERSON_NOT_ADULT", code(() -> invite(owner, minor, LIMIT)));
        assertEquals("TRUSTED_PERSON_NOT_ADULT", code(() -> invite(owner, noDob, LIMIT)));
        assertEquals("TRUSTED_PERSON_NO_ID", code(() -> invite(owner, noId, LIMIT)));
        assertEquals("TRUSTED_PERSON_SELF", code(() -> invite(owner, owner, LIMIT)));
        assertEquals("TRUSTED_PERSON_NOT_FOUND", code(() -> tc.invite(Map.of("accountNumber", "NOPE000", "threshold", "5000"),
                owner.session(), http())));
        assertEquals("TRUST_CIRCLE_THRESHOLD", code(() -> invite(owner, ok, new BigDecimal("999.99"))));

        jdbc.update("UPDATE customers SET phone = ? WHERE customer_id = ?", "+91 " + owner.phone(), ok.customer().getCustomerId());
        assertEquals("TRUSTED_PERSON_SAME_PHONE", code(() -> invite(owner, ok, LIMIT)));
        jdbc.update("UPDATE customers SET phone = ? WHERE customer_id = ?", "12345", ok.customer().getCustomerId());
        assertEquals("TRUSTED_PERSON_NO_PHONE", code(() -> invite(owner, ok, LIMIT)), "invalid trusted-person mobile");
        jdbc.update("UPDATE customers SET phone = ? WHERE customer_id = ?", ok.phone(), ok.customer().getCustomerId());
        // the owner's own number must be present and valid too (otherwise "different" cannot be checked)
        jdbc.update("UPDATE customers SET phone = NULL WHERE customer_id = ?", owner.customer().getCustomerId());
        Customer ownerNoPhone = customers.findById(owner.customer().getCustomerId()).orElseThrow();
        Party noPhoneOwner = new Party(owner.user(), ownerNoPhone, owner.account(), owner.session(), null);
        assertEquals("OWNER_NO_VALID_PHONE", code(() -> invite(noPhoneOwner, ok, LIMIT)));
        jdbc.update("UPDATE customers SET phone = ? WHERE customer_id = ?", "5555", owner.customer().getCustomerId());
        assertEquals("OWNER_NO_VALID_PHONE", code(() -> invite(noPhoneOwner, ok, LIMIT)));
        jdbc.update("UPDATE customers SET phone = ? WHERE customer_id = ?", owner.phone(), owner.customer().getCustomerId());

        invite(owner, ok, LIMIT);
        assertEquals("TRUST_CIRCLE_EXISTS", code(() -> invite(owner, person("0.00"), LIMIT)), "one at a time");
        // eligibility is checked again on accept
        jdbc.update("UPDATE customer_id_documents SET verification_status = 'REJECTED' WHERE customer_id = ?",
                ok.customer().getCustomerId());
        assertEquals("TRUSTED_PERSON_NO_ID", code(() -> tc.accept(relId(owner), ok.session(), http())));
    }

    @Test
    void t03_changesWait24Hours_upAndDown_stepDownBlocksAndNotifies() {
        Party[] c = activeCircle("200000.00", new BigDecimal("5000.00"));
        Party owner = c[0], trusted = c[1];
        Long rel = relId(owner);
        String to = payee();

        tc.threshold(Map.of("threshold", "2000"), owner.session(), http());       // a DECREASE also waits
        assertEquals("OTP_REQUIRED", body(send(owner, to, "3000.00", key(), null)).get("code"), "old 5000 still applies");
        jdbc.update("UPDATE trusted_persons SET pending_threshold_at = ? WHERE id = ?", LocalDateTime.now().minusSeconds(1), rel);
        assertNotNull(askApproval(owner, to, "3000.00", key()), "2000 applies after 24 hours");

        tc.threshold(Map.of("threshold", "9000"), owner.session(), http());
        tc.cancelChange(owner.session(), http());
        assertNull(jdbc.queryForObject("SELECT pending_threshold FROM trusted_persons WHERE id = ?", BigDecimal.class, rel));

        tc.remove(owner.session(), http());
        assertNotNull(askApproval(owner, to, "3001.00", key()), "still protecting during the 24-hour removal");
        tc.cancelChange(owner.session(), http());

        // step down: immediate, protection not silently dropped
        String open = askApproval(owner, to, "3500.00", key());
        tc.stepDown(rel, trusted.session(), http());
        assertEquals("STEPPED_DOWN", relStatus(rel));
        assertEquals("CANCELLED", status(open), "open requests are cancelled");
        assertEquals("TRUSTED_PERSON_UNAVAILABLE", code(() -> send(owner, to, "3000.00", key(), null)), "large payment blocked");
        assertEquals("OTP_REQUIRED", body(send(owner, to, "2000.00", key(), null)).get("code"), "at/below the amount still works");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE user_id = ? AND action = 'TRUSTED_PERSON_STEPPED_DOWN'",
                Integer.class, owner.user().getId()), "the customer is told");

        // replace: new person -> while activating still blocked -> active -> old one ended
        Party next = person("0.00");
        invite(owner, next, new BigDecimal("2000.00"));
        Long rel2 = relId(owner);
        tc.accept(rel2, next.session(), http());
        assertEquals("TRUSTED_PERSON_UNAVAILABLE", code(() -> send(owner, to, "3000.00", key(), null)));
        jdbc.update("UPDATE trusted_persons SET activates_at = ? WHERE id = ?", LocalDateTime.now().minusSeconds(1), rel2);
        assertNotNull(askApproval(owner, to, "3000.00", key()));
        assertEquals("ENDED", relStatus(rel), "the stepped-down relationship is closed once replaced");

        // opt out entirely: 24 hours later nothing applies
        tc.remove(owner.session(), http());
        jdbc.update("UPDATE trusted_persons SET removal_at = ? WHERE id = ?", LocalDateTime.now().minusSeconds(1), rel2);
        assertEquals("OTP_REQUIRED", body(send(owner, to, "3000.00", key(), null)).get("code"));
        assertTrue(((List<?>) tc.overview(owner.session()).getBody().get("myCircle")).isEmpty(), "TrustCircle has ended");
    }

    // ================================================================ 4-15: payments

    @Test
    void t04_atOrBelowTheThresholdNeedsNoApproval() {
        Party owner = activeCircle("100000.00", new BigDecimal("5000.00"))[0];
        String known = knownPayee(owner);
        ResponseEntity<?> r = send(owner, known, "5000.00", key(), null);
        assertEquals(200, r.getStatusCode().value(), "exactly the threshold: allowed (draft says 'beyond')");
        assertEquals(1, moves(owner));
    }

    @Test
    void t05_aboveTheThreshold_pendingRequest_noMoney_noCode() {
        Party owner = activeCircle("100000.00", LIMIT)[0];
        String id = askApproval(owner, payee(), "5000.00", key());
        assertEquals("PENDING", status(id));
        assertEquals(0, otpRows(owner), "no one-time code before approval");
        assertEquals(0, moves(owner));
        assertEquals(new BigDecimal("100000.00"), balance(owner));
    }

    @Test
    void t06_approveThenCodeThenMoneyOnce() {
        Party[] c = activeCircle("100000.00", LIMIT);
        Party owner = c[0], trusted = c[1];
        String to = payee();
        String k = key();
        String id = askApproval(owner, to, "5000.00", k);
        approveAs(trusted, id);
        assertEquals("APPROVED", status(id));
        ResponseEntity<?> otp = send(owner, to, "5000.00", k, Map.of("trustedApprovalId", id));
        assertEquals("OTP_REQUIRED", body(otp).get("code"));
        assertEquals("APPROVED", status(id), "not used up while a code is still needed");
        ResponseEntity<?> done = send(owner, to, "5000.00", k, Map.of("trustedApprovalId", id,
                "otpChallengeId", body(otp).get("challengeId"), "otp", CODES.get(owner.phone())));
        assertEquals(200, done.getStatusCode().value());
        assertEquals("USED", status(id));
        assertEquals(1, moves(owner));
        assertEquals(new BigDecimal("95000.00"), balance(owner));
    }

    @Test
    void t07_rejectedExpiredCancelled_noMoney() {
        Party[] c = activeCircle("100000.00", LIMIT);
        Party owner = c[0], trusted = c[1];
        String to = payee();

        String k1 = key();
        String r1 = askApproval(owner, to, "5000.00", k1);
        tc.requests(trusted.session());
        tc.reject(r1, trusted.session(), http());
        assertEquals("REJECTED", status(r1));
        assertEquals("TRUSTED_APPROVAL_REJECTED", code(() -> send(owner, to, "5000.00", k1, Map.of("trustedApprovalId", r1))));
        assertEquals("TRUSTED_APPROVAL_REJECTED", code(() -> send(owner, to, "5000.00", k1, null)), "same transfer stays rejected");

        String r2 = askApproval(owner, to, "5001.00", key());
        tc.requests(trusted.session());
        jdbc.update("UPDATE trusted_approvals SET deadline_at = ? WHERE approval_id = ?", LocalDateTime.now().minusSeconds(1), r2);
        assertEquals("EXPIRED", tc.status(r2, owner.session()).getBody().get("status"));
        assertEquals("TRUSTED_APPROVAL_CLOSED", code(() -> tc.reject(r2, trusted.session(), http())), "too late to decide");

        String r3 = askApproval(owner, to, "5002.00", key());
        tc.cancel(r3, owner.session(), http());
        assertEquals("CANCELLED", status(r3));
        assertEquals("TRUSTED_APPROVAL_CLOSED", code(() -> approveAs(trusted, r3)));
        assertEquals(0, moves(owner));
    }

    @Test
    void t08_anApprovalFitsOnlyItsOwnTransfer_andOnlyOnce() {
        Party[] c = activeCircle("100000.00", LIMIT);
        Party owner = c[0], trusted = c[1];
        String known = knownPayee(owner);
        String k = key();
        String id = askApproval(owner, known, "5000.00", k);
        approveAs(trusted, id);

        assertEquals("TRUSTED_APPROVAL_REQUIRED", body(send(owner, known, "6000.00", k, Map.of("trustedApprovalId", id))).get("code"), "amount");
        assertEquals("TRUSTED_APPROVAL_REQUIRED", body(send(owner, payee(), "5000.00", k, Map.of("trustedApprovalId", id))).get("code"), "recipient");
        assertEquals("TRUSTED_APPROVAL_REQUIRED", body(send(owner, known, "5000.00", key(), Map.of("trustedApprovalId", id))).get("code"),
                "an identical but SEPARATE transfer (new request ID) cannot share it");
        assertEquals("APPROVED", status(id));

        assertEquals(200, send(owner, known, "5000.00", k, Map.of("trustedApprovalId", id)).getStatusCode().value());
        assertEquals("USED", status(id));
        ResponseEntity<?> again = send(owner, known, "5000.00", key(), Map.of("trustedApprovalId", id));
        assertEquals("TRUSTED_APPROVAL_REQUIRED", body(again).get("code"), "used approval cannot be reused");
        assertNotEquals(id, body(again).get("approvalId"));
        assertEquals(1, moves(owner));
    }

    @Test
    void t09_aFailureAfterTheApprovalIsUsedRollsItBack() {
        Party[] c = activeCircle("100000.00", LIMIT);
        Party owner = c[0], trusted = c[1];
        String to = payee();
        String k = key();
        String id = askApproval(owner, to, "5000.00", k);
        approveAs(trusted, id);
        for (int i = 0; i < 3; i++) {
            assertEquals("OTP_REQUIRED", body(send(owner, to, "5000.00", k, Map.of("trustedApprovalId", id))).get("code"));
            assertEquals("APPROVED", status(id), "attempt " + (i + 1));
        }
        ResponseEntity<?> otp = send(owner, to, "5000.00", k, Map.of("trustedApprovalId", id));
        String wrong = "000000".equals(CODES.get(owner.phone())) ? "111111" : "000000";
        assertNotEquals("NOT_REFUSED", code(() -> send(owner, to, "5000.00", k, Map.of("trustedApprovalId", id,
                "otpChallengeId", body(otp).get("challengeId"), "otp", wrong))));
        assertEquals("APPROVED", status(id));
        assertEquals(0, moves(owner));
    }

    @Test
    void t10_repeatedRequestsReuseTheSameApproval() {
        Party owner = activeCircle("100000.00", LIMIT)[0];
        String to = payee();
        String k = key();
        String a = askApproval(owner, to, "5000.00", k);
        assertEquals(a, askApproval(owner, to, "5000.00", k));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM trusted_approvals WHERE user_id = ?", Integer.class, owner.user().getId()));
    }

    @Test
    void t11_privacyAndOwnership() {
        Party[] c = activeCircle("123456.78", LIMIT);
        Party owner = c[0], trusted = c[1];
        Party stranger = person("0.00");
        String id = askApproval(owner, payee(), "5000.00", key());

        List<Map<String, Object>> reqs = tc.requests(trusted.session()).getBody();
        assertEquals(1, reqs.size());
        String shown = reqs.get(0).toString();
        assertFalse(shown.contains("123456") || shown.contains("118456"), "never the sender's balance: " + shown);
        assertFalse(reqs.get(0).containsKey("balance"));

        assertTrue(tc.requests(stranger.session()).getBody().isEmpty());
        assertEquals("TRUSTED_APPROVAL_NOT_FOUND", code(() -> tc.sendCode(id, stranger.session())));
        assertEquals("TRUSTED_APPROVAL_NOT_FOUND", code(() -> tc.reject(id, stranger.session(), http())));
        assertEquals("TRUSTED_APPROVAL_NOT_FOUND", code(() -> tc.reject(id, owner.session(), http())), "cannot approve your own");
        assertEquals("TRUSTED_APPROVAL_NOT_FOUND", code(() -> tc.status(id, stranger.session())));
        assertEquals("TRUSTED_APPROVAL_NOT_FOUND", code(() -> tc.cancel(id, trusted.session(), http())));
        assertEquals("PENDING", status(id));
    }

    @Test
    void t12_orderWithScamShield_thenReplay() {
        Party[] c = activeCircle("200000.00", LIMIT);
        Party owner = c[0], trusted = c[1];
        String to = payee();
        String k = key();
        ResponseEntity<?> first = send(owner, to, "20000.00", k, null);
        assertEquals("SCAM_CHECK_REQUIRED", body(first).get("code"), "questions first");
        Map<String, Object> req = new HashMap<>();
        req.put("checkId", body(first).get("checkId"));
        req.put("answers", Map.of("ON_CALL", false, "AUTHORITY", false, "RETURNS", false));
        Object scamId = scamController.answer(req, owner.session(), http()).getBody().get("scamCheckId");
        ResponseEntity<?> second = send(owner, to, "20000.00", k, Map.of("scamCheckId", scamId));
        assertEquals("TRUSTED_APPROVAL_REQUIRED", body(second).get("code"), "then the trusted person");
        assertEquals(0, otpRows(owner));
        String id = (String) body(second).get("approvalId");
        approveAs(trusted, id);
        ResponseEntity<?> third = send(owner, to, "20000.00", k, Map.of("scamCheckId", scamId, "trustedApprovalId", id));
        assertEquals("OTP_REQUIRED", body(third).get("code"), "then the code");
        Map<String, Object> fin = Map.of("scamCheckId", scamId, "trustedApprovalId", id,
                "otpChallengeId", body(third).get("challengeId"), "otp", CODES.get(owner.phone()));
        ResponseEntity<?> done = send(owner, to, "20000.00", k, fin);
        assertEquals(200, done.getStatusCode().value());
        ResponseEntity<?> replay = send(owner, to, "20000.00", k, fin);
        assertEquals(Boolean.TRUE, body(replay).get("replayed"));
        assertEquals(1, moves(owner));
    }

    @Test
    void t13_oneHourStartsWhenShown_andPollingNeverResetsIt() {
        Party[] c = activeCircle("100000.00", LIMIT);
        Party owner = c[0], trusted = c[1];
        String id = askApproval(owner, payee(), "5000.00", key());
        LocalDateTime created = jdbc.queryForObject("SELECT created_at FROM trusted_approvals WHERE approval_id = ?", LocalDateTime.class, id);
        LocalDateTime unseen = jdbc.queryForObject("SELECT deadline_at FROM trusted_approvals WHERE approval_id = ?", LocalDateTime.class, id);
        assertNull(jdbc.queryForObject("SELECT notified_at FROM trusted_approvals WHERE approval_id = ?", LocalDateTime.class, id));
        assertTrue(unseen.isAfter(created.plusHours(23)), "not shown yet: the hour has not started");
        assertEquals(Boolean.FALSE, tc.status(id, owner.session()).getBody().get("seen"));

        tc.overview(trusted.session());                                     // the panel shows it -> notified
        LocalDateTime notified = jdbc.queryForObject("SELECT notified_at FROM trusted_approvals WHERE approval_id = ?", LocalDateTime.class, id);
        LocalDateTime deadline = jdbc.queryForObject("SELECT deadline_at FROM trusted_approvals WHERE approval_id = ?", LocalDateTime.class, id);
        assertNotNull(notified);
        assertEquals(notified.plusMinutes(60), deadline);
        assertEquals(Boolean.TRUE, tc.status(id, owner.session()).getBody().get("seen"));

        for (int i = 0; i < 3; i++) {
            tc.requests(trusted.session());
            tc.overview(trusted.session());
        }
        assertEquals(notified, jdbc.queryForObject("SELECT notified_at FROM trusted_approvals WHERE approval_id = ?", LocalDateTime.class, id));
        assertEquals(deadline, jdbc.queryForObject("SELECT deadline_at FROM trusted_approvals WHERE approval_id = ?", LocalDateTime.class, id));
        tc.overview(owner.session());
        assertEquals(notified, jdbc.queryForObject("SELECT notified_at FROM trusted_approvals WHERE approval_id = ?", LocalDateTime.class, id),
                "only the trusted person's own view counts as notification");
    }

    @Test
    void t14_approvingNearTheEndOfTheHourIsCappedAtTheDeadline() {
        Party[] c = activeCircle("100000.00", LIMIT);
        Party owner = c[0], trusted = c[1];
        String id = askApproval(owner, payee(), "5000.00", key());
        tc.requests(trusted.session());
        LocalDateTime deadline = LocalDateTime.now().plusMinutes(2).withNano(0);
        jdbc.update("UPDATE trusted_approvals SET deadline_at = ? WHERE approval_id = ?", deadline, id);
        approveAs(trusted, id);
        LocalDateTime until = jdbc.queryForObject("SELECT approved_until FROM trusted_approvals WHERE approval_id = ?", LocalDateTime.class, id);
        assertEquals(deadline, until, "approval valid only until the original deadline, not 15 more minutes");
    }

    @Test
    void t15_approvalCodesAndTransferCodesDoNotCancelEachOther() {
        Party[] c = activeCircle("100000.00", LIMIT);
        Party owner = c[0], trusted = c[1];
        jdbc.update("UPDATE accounts SET balance = 50000 WHERE id = ?", trusted.account().getId());
        String trustedPayee = payee();
        // the trusted person is in the middle of their OWN transfer (code sent)
        String tk = key();
        ResponseEntity<?> own = send(trusted, trustedPayee, "2000.00", tk, null);
        assertEquals("OTP_REQUIRED", body(own).get("code"));
        String ownCode = CODES.get(trusted.phone());

        String id = askApproval(owner, payee(), "5000.00", key());
        tc.requests(trusted.session());
        Map<String, Object> sent = tc.sendCode(id, trusted.session()).getBody();     // approval code
        String approvalCode = CODES.get(trusted.phone());

        // their own transfer code still works
        assertEquals(200, send(trusted, trustedPayee, "2000.00", tk, Map.of("otpChallengeId", body(own).get("challengeId"),
                "otp", ownCode)).getStatusCode().value());

        // and a new own transfer code does not cancel the approval code
        ResponseEntity<?> own2 = send(trusted, payee(), "1500.00", key(), null);
        assertEquals("OTP_REQUIRED", body(own2).get("code"));
        tc.approve(id, Map.of("challengeId", sent.get("challengeId"), "otp", approvalCode), trusted.session(), http());
        assertEquals("APPROVED", status(id));
        assertEquals("OTP_USED", code(() -> tc.approve(id, Map.of("challengeId", sent.get("challengeId"), "otp", "999999"),
                trusted.session(), http())), "an approval code works once");
    }

    @Test
    void t15b_aTransferWithoutARequestIdIsRefusedBeforeTrustCircle() {
        Party owner = activeCircle("100000.00", LIMIT)[0];
        String to = payee();
        Map<String, Object> req = new HashMap<>(Map.of("recipientAccountNumber", to, "amount", "5000.00"));
        assertEquals("MISSING_IDEMPOTENCY_KEY",
                code(() -> accountController.transfer(owner.account().getId(), req, null, owner.session(), http())));
        req.put("idempotencyKey", "   ");
        assertEquals("MISSING_IDEMPOTENCY_KEY",
                code(() -> accountController.transfer(owner.account().getId(), req, null, owner.session(), http())));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM trusted_approvals WHERE user_id = ?", Integer.class,
                owner.user().getId()), "no approval request is ever created without a request ID");
        assertEquals(0, moves(owner));
    }

    // ================================================================ 16-22: concurrency (real threads, real MySQL)

    @Test
    void t16_approveRacingRejectOrCancel_exactlyOneOutcome() throws Exception {
        for (int i = 0; i < 20; i++) {
            Party[] c = activeCircle("100000.00", LIMIT);
            Party owner = c[0], trusted = c[1];
            String id = askApproval(owner, payee(), "5000.00", key());
            tc.requests(trusted.session());
            Map<String, Object> sent = tc.sendCode(id, trusted.session()).getBody();
            String otp = CODES.get(trusted.phone());
            boolean vsCancel = i % 2 == 0;
            List<Object> out = race(
                    () -> tc.approve(id, Map.of("challengeId", sent.get("challengeId"), "otp", otp), trusted.session(), http()),
                    vsCancel ? () -> tc.cancel(id, owner.session(), http()) : () -> tc.reject(id, trusted.session(), http()));
            assertNoLockErrors(out);
            String st = status(id);
            if (vsCancel) {
                // The sender may cancel before OR after approval (until it is used): cancel always wins.
                assertTrue(out.get(1) instanceof ResponseEntity, "round " + i + ": cancel " + out.get(1));
                assertEquals("CANCELLED", st, "round " + i);
            } else {
                int ok = 0;
                for (Object o : out) if (o instanceof ResponseEntity) ok++;
                assertEquals(1, ok, "round " + i + ": exactly one of approve / reject: " + out);
                assertTrue(st.equals("APPROVED") || st.equals("REJECTED"), "round " + i + ": " + st);
            }
        }
    }

    @Test
    void t17_twoIdenticalFirstRequestsCreateOneApproval() throws Exception {
        Party owner = activeCircle("500000.00", LIMIT)[0];
        String to = payee();
        for (int i = 0; i < 20; i++) {
            String amount = (5000 + i) + ".00";
            String k = key();
            List<Object> out = race(0, () -> send(owner, to, amount, k, null), () -> send(owner, to, amount, k, null));
            assertNoLockErrors(out);
            Object a = body((ResponseEntity<?>) out.get(0)).get("approvalId");
            Object b = body((ResponseEntity<?>) out.get(1)).get("approvalId");
            assertEquals(a, b, "round " + i);
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM trusted_approvals WHERE user_id = ? AND amount = ?",
                    Integer.class, owner.user().getId(), new BigDecimal(amount)), "round " + i);
        }
    }

    @Test
    void t18_twoSimultaneousTransfersWithOneApproval_moneyMovesOnce() throws Exception {
        for (int i = 0; i < 15; i++) {
            Party[] c = activeCircle("100000.00", LIMIT);
            Party owner = c[0], trusted = c[1];
            String known = knownPayee(owner);                 // known payee, 5000: no one-time code needed
            String k = key();
            String id = askApproval(owner, known, "5000.00", k);
            approveAs(trusted, id);
            List<Object> out = race(0,
                    () -> send(owner, known, "5000.00", k, Map.of("trustedApprovalId", id)),
                    () -> send(owner, known, "5000.00", k, Map.of("trustedApprovalId", id)));
            assertNoLockErrors(out);
            assertEquals(1, moves(owner), "round " + i);
            assertEquals(new BigDecimal("95000.00"), balance(owner), "round " + i);
            assertEquals("USED", status(id));
        }
    }

    @Test
    void t19_useRacingCancel_neverBoth() throws Exception {
        int moved = 0, cancelled = 0;
        for (int i = 0; i < 20; i++) {
            Party[] c = activeCircle("100000.00", LIMIT);
            Party owner = c[0], trusted = c[1];
            String known = knownPayee(owner);
            String k = key();
            String id = askApproval(owner, known, "5000.00", k);
            approveAs(trusted, id);
            List<Object> out = race(
                    () -> send(owner, known, "5000.00", k, Map.of("trustedApprovalId", id)),
                    () -> tc.cancel(id, owner.session(), http()));
            assertNoLockErrors(out);
            String st = status(id);
            if (moves(owner) == 1) {
                moved++;
                assertEquals("USED", st, "round " + i);
                assertTrue(out.get(1) instanceof TransferException, "round " + i + ": cancel must fail after use");
            } else {
                cancelled++;
                assertEquals("CANCELLED", st, "round " + i);
            }
        }
        System.out.println("t19: used first " + moved + ", cancelled first " + cancelled);
        assertTrue(moved > 0 && cancelled > 0, "both orders must have been exercised");
    }

    @Test
    void t20_stepDownRacingUse_neverMoneyAfterTheStepDown() throws Exception {
        int moved = 0, blocked = 0;
        for (int i = 0; i < 20; i++) {
            Party[] c = activeCircle("100000.00", LIMIT);
            Party owner = c[0], trusted = c[1];
            String known = knownPayee(owner);
            String k = key();
            String id = askApproval(owner, known, "5000.00", k);
            approveAs(trusted, id);
            Long rel = relId(owner);
            List<Object> out = race(
                    () -> send(owner, known, "5000.00", k, Map.of("trustedApprovalId", id)),
                    () -> tc.stepDown(rel, trusted.session(), http()));
            assertNoLockErrors(out);
            assertTrue(out.get(1) instanceof ResponseEntity, "round " + i + ": step-down always succeeds");
            if (moves(owner) == 1) {
                moved++;
                assertEquals("USED", status(id));
            } else {
                blocked++;
                assertEquals("CANCELLED", status(id), "round " + i);
                assertTrue(out.get(0) instanceof TransferException e && "TRUSTED_PERSON_UNAVAILABLE".equals(e.getCode()),
                        "round " + i + ": " + out.get(0));
            }
        }
        System.out.println("t20: used first " + moved + ", stepped down first " + blocked);
        assertTrue(moved > 0 && blocked > 0, "both orders must have been exercised");
    }

    @Test
    void t21_removalOrThresholdChangeRacingUse_waitsItsTurn() throws Exception {
        for (int i = 0; i < 10; i++) {
            Party[] c = activeCircle("100000.00", LIMIT);
            Party owner = c[0], trusted = c[1];
            String known = knownPayee(owner);
            String k = key();
            String id = askApproval(owner, known, "5000.00", k);
            approveAs(trusted, id);
            List<Object> out = race(
                    () -> send(owner, known, "5000.00", k, Map.of("trustedApprovalId", id)),
                    i % 2 == 0 ? () -> tc.remove(owner.session(), http())
                               : () -> tc.threshold(Map.of("threshold", "50000"), owner.session(), http()));
            assertNoLockErrors(out);
            assertTrue(out.get(0) instanceof ResponseEntity<?> r && r.getStatusCode().value() == 200,
                    "round " + i + ": a change only takes effect after 24 hours, so the approved payment goes through: " + out.get(0));
            assertTrue(out.get(1) instanceof ResponseEntity, "round " + i);
            assertEquals(1, moves(owner));
        }
    }

    @Test
    void t22_mixedRounds_noDeadlocks() throws Exception {
        int rounds = Integer.getInteger("tc.rounds", 50);      // -Dtc.rounds=200 for a longer soak
        for (int i = 0; i < rounds; i++) {
            Party[] c = activeCircle("100000.00", LIMIT);
            Party owner = c[0], trusted = c[1];
            String known = knownPayee(owner);
            String k = key();
            String id = askApproval(owner, known, "5000.00", k);
            tc.requests(trusted.session());
            Map<String, Object> sent = tc.sendCode(id, trusted.session()).getBody();
            String otp = CODES.get(trusted.phone());
            Long rel = relId(owner);
            List<Callable<Object>> tasks = new ArrayList<>(List.of(
                    () -> tc.approve(id, Map.of("challengeId", sent.get("challengeId"), "otp", otp), trusted.session(), http()),
                    () -> send(owner, known, "5000.00", k, Map.of("trustedApprovalId", id)),
                    () -> tc.overview(trusted.session()),
                    () -> tc.overview(owner.session())));
            switch (i % 3) {
                case 0 -> tasks.add(() -> tc.stepDown(rel, trusted.session(), http()));
                case 1 -> tasks.add(() -> tc.cancel(id, owner.session(), http()));
                default -> tasks.add(() -> send(owner, payee(), "3000.00", key(), null));
            }
            @SuppressWarnings("unchecked")
            List<Object> out = race(tasks.toArray(new Callable[0]));
            assertNoLockErrors(out);
            assertTrue(moves(owner) <= 2, "round " + i);
            String st = status(id);
            if (st.equals("USED")) {
                assertTrue(moves(owner) >= 1, "round " + i + ": approval used means its payment moved");
            }
        }
    }

    // ================================================================ helpers

    @SafeVarargs
    private static List<Object> race(Callable<Object>... tasks) throws Exception {
        return race(150, tasks);
    }

    @SafeVarargs
    private static List<Object> race(int maxStaggerMs, Callable<Object>... tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.length);
        try {
            CyclicBarrier start = new CyclicBarrier(tasks.length);
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> t : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    if (maxStaggerMs > 0) Thread.sleep(ThreadLocalRandom.current().nextInt(0, maxStaggerMs));
                    try {
                        return t.call();
                    } catch (Exception | Error e) {
                        return e;
                    }
                }));
            }
            List<Object> out = new ArrayList<>();
            for (Future<Object> f : futures) out.add(f.get(60, TimeUnit.SECONDS));
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    private static void assertNoLockErrors(List<Object> outcomes) {
        for (Object o : outcomes) {
            if (o instanceof Throwable t) {
                Throwable c = t;
                while (c != null) {
                    String text = c.getClass().getName() + ": " + c.getMessage();
                    if (text.contains("Deadlock") || text.contains("deadlock") || text.contains("CannotAcquireLock")
                            || text.contains("LockAcquisition") || text.contains("Lock wait timeout")
                            || text.contains("PessimisticLock") || text.contains("OptimisticLock")) {
                        fail("lock error: " + text);
                    }
                    c = c.getCause();
                }
                if (!(t instanceof TransferException)) {
                    fail("unexpected exception", t);
                }
            }
        }
    }
}
