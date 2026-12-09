package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.controller.AccountController;
import com.epdcl.webdisplay.controller.ScamShieldController;
import com.epdcl.webdisplay.entity.Account;
import com.epdcl.webdisplay.entity.Customer;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.ScamAlert;
import com.epdcl.webdisplay.entity.ScamCheck;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.exception.TransferException;
import com.epdcl.webdisplay.repo.AccountRepository;
import com.epdcl.webdisplay.repo.CustomerRepository;
import com.epdcl.webdisplay.repo.ScamAlertRepository;
import com.epdcl.webdisplay.repo.ScamCheckRepository;
import com.epdcl.webdisplay.repo.UserRepository;
import com.epdcl.webdisplay.service.impl.OtpDeliveryService;
import com.epdcl.webdisplay.service.security.incident.EmergencyModeService;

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
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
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
 * Scam Shield against the real MySQL database, through the real controllers,
 * services and transactions (no mocks except where the one-time code is sent:
 * it is captured so the test can type it in).
 *
 * Numbered as in the agreed plan (tests 1-19; 14 also covers the rate limit in
 * ScamShieldRulesTest). Each test uses its own new customers, so tests do not
 * affect each other.
 */
@SpringBootTest(properties = {
        "app.document.upload-dir=${java.io.tmpdir}/webdisplay-test/id-documents",
        "app.document.quarantine.dir=${java.io.tmpdir}/webdisplay-test/quarantine",
        "app.document.encryption.key-file=${java.io.tmpdir}/webdisplay-test/keys/document.key",
        "app.backup.monitor=false",
        "app.alerts.enabled=false",
        "app.scheduler.enabled=false",
        "app.scam-shield.cooling-off-minutes=30",
        "app.scam-shield.check-valid-minutes=10"
})
class ScamShieldMySqlTest {

    /** One-time codes, by destination phone, instead of printing them. */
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
    @Autowired ScamShieldController scamController;
    @Autowired UserRepository users;
    @Autowired CustomerRepository customers;
    @Autowired AccountRepository accounts;
    @Autowired ScamCheckRepository checks;
    @Autowired ScamAlertRepository alerts;
    @Autowired EmergencyModeService emergency;
    @Autowired com.epdcl.webdisplay.service.security.scam.ScamShieldService scamShield;
    @Autowired JdbcTemplate jdbc;

    /** Every test runs with the DEFAULT transfer limits, whatever an admin saved in this test database. */
    @org.junit.jupiter.api.BeforeEach
    void pinDefaultTransferLimits() {
        jdbc.update("DELETE FROM app_settings WHERE setting_key LIKE 'transfer.%'");
    }
    @Autowired org.springframework.transaction.PlatformTransactionManager txManager;

    private static final AtomicLong SEQ = new AtomicLong(System.currentTimeMillis() % 1_000_000_000L);

    // ================================================================ fixture

    record Party(User user, Customer customer, Account account, MockHttpSession session, String phone) { }

    private Party newCustomer(String balance) {
        long n = SEQ.incrementAndGet();
        User u = new User();
        u.setUsername("scam" + n);
        u.setEmail("scam" + n + "@example.test");
        u.setPassword("x-not-used");
        u.setRole(Role.CUSTOMER);
        u = users.save(u);
        Customer c = new Customer();
        c.setUser(u);
        c.setCustomerName("Scam Test " + n);
        String phone = "9" + String.format("%09d", n % 1_000_000_000L);
        c.setPhone(phone);
        c = customers.save(c);
        Account a = newAccount(c, "Scam Test " + n, balance);
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("loggedInUser", u);
        return new Party(u, c, a, s, phone);
    }

    private Account newAccount(Customer c, String holder, String balance) {
        Account a = new Account();
        a.setAccountNumber("ST" + String.format("%010d", SEQ.incrementAndGet() % 10_000_000_000L));
        a.setAccountHolderName(holder);
        a.setAccountType("SAVINGS");
        a.setBalance(new BigDecimal(balance));
        a.setActive(true);
        a.setCustomer(c);
        return accounts.save(a);
    }

    /** A recipient account belonging to some other customer. */
    private String payee() {
        return newCustomer("0.00").account().getAccountNumber();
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

    /** Sends one transfer request. Refusals come back as TransferException (as the real handler maps them). */
    private ResponseEntity<?> send(Party p, String to, String amount, String key, Map<String, Object> extra) {
        Map<String, Object> req = new HashMap<>();
        req.put("recipientAccountNumber", to);
        req.put("amount", amount);
        if (extra != null) req.putAll(extra);
        return accountController.transfer(p.account().getId(), req, key, p.session(), http());
    }

    private Map<String, Object> answer(Party p, String checkId, boolean onCall, boolean authority, boolean returns) {
        Map<String, Object> req = new HashMap<>();
        req.put("checkId", checkId);
        req.put("answers", Map.of("ON_CALL", onCall, "AUTHORITY", authority, "RETURNS", returns));
        return scamController.answer(req, p.session(), http()).getBody();
    }

    private Map<String, Object> answerNo(Party p, String checkId) {
        return answer(p, checkId, false, false, false);
    }

    private static String refusalCode(Runnable r) {
        try {
            r.run();
        } catch (TransferException e) {
            return e.getCode();
        }
        return "NOT_REFUSED";
    }

    /**
     * Completes a transfer the way the page does: answers the questions "No"
     * when asked, types the one-time code when asked, same request ID throughout.
     */
    private Map<String, Object> pay(Party p, String to, String amount) {
        String k = key();
        Map<String, Object> extra = new HashMap<>();
        for (int i = 0; i < 4; i++) {
            ResponseEntity<?> r = send(p, to, amount, k, extra);
            Map<String, Object> b = body(r);
            if (r.getStatusCode().value() == 200) return b;
            assertEquals(428, r.getStatusCode().value());
            if ("SCAM_CHECK_REQUIRED".equals(b.get("code"))) {
                Map<String, Object> a = answerNo(p, (String) b.get("checkId"));
                extra.put("scamCheckId", a.get("scamCheckId"));
            } else {
                assertEquals("OTP_REQUIRED", b.get("code"));
                extra.put("otpChallengeId", b.get("challengeId"));
                extra.put("otp", CODES.get(p.phone()));
            }
        }
        fail("transfer did not complete");
        return null;
    }

    private BigDecimal balance(Party p) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, p.account().getId());
    }

    private int moneyMoves(Party p) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM bank_transactions WHERE from_account_id = ? AND transaction_type = 'TRANSFER'",
                Integer.class, p.account().getId());
    }

    private int otpRows(Party p) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM transfer_otp_challenges WHERE user_id = ?", Integer.class, p.user().getId());
    }

    private int checkRows(Party p, String status) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM scam_checks WHERE user_id = ? AND status = ?", Integer.class,
                p.user().getId(), status);
    }

    private ScamCheck check(String checkId) {
        return checks.findByCheckId(checkId).orElseThrow();
    }

    /** First request of a risky transfer: must be the safety questions. Returns the check id. */
    private String askedQuestions(Party p, String to, String amount, String key) {
        ResponseEntity<?> r = send(p, to, amount, key, null);
        assertEquals(428, r.getStatusCode().value());
        assertEquals("SCAM_CHECK_REQUIRED", body(r).get("code"));
        assertEquals(Boolean.TRUE, body(r).get("scamCheckRequired"));
        return (String) body(r).get("checkId");
    }

    // ================================================================ 1-15: behaviour

    @Test
    void t01_riskyTransferAsksTheQuestionsFirst_pendingCheckSurvivesTheRollback_noCodeSent() {
        Party p = newCustomer("100000.00");
        String id = askedQuestions(p, payee(), "20000.00", key());

        ScamCheck c = check(id);
        assertEquals(ScamCheck.PENDING, c.getStatus(), "kept although the transfer transaction rolled back");
        assertEquals(p.account().getId(), c.getSenderAccountId());
        assertEquals(0, otpRows(p), "no one-time code before the questions are passed");
        assertEquals(0, moneyMoves(p));
        assertEquals(new BigDecimal("100000.00"), balance(p));
    }

    @Test
    void t02_allNo_thenCode_thenMoneyMovesOnce_andTheCheckIsUsedUp() {
        Party p = newCustomer("100000.00");
        String to = payee();
        String k = key();
        String id = askedQuestions(p, to, "20000.00", k);
        Map<String, Object> a = answerNo(p, id);
        assertEquals("PASSED", a.get("result"));
        assertEquals(id, a.get("scamCheckId"));

        ResponseEntity<?> r2 = send(p, to, "20000.00", k, Map.of("scamCheckId", id));
        assertEquals(428, r2.getStatusCode().value());
        assertEquals("OTP_REQUIRED", body(r2).get("code"));
        assertEquals(Boolean.TRUE, body(r2).get("otpRequired"), "old field kept for compatibility");
        assertNull(check(id).getUsedAt(), "not used up while the code is still needed");

        ResponseEntity<?> r3 = send(p, to, "20000.00", k, Map.of("scamCheckId", id,
                "otpChallengeId", body(r2).get("challengeId"), "otp", CODES.get(p.phone())));
        assertEquals(200, r3.getStatusCode().value());
        assertNotNull(check(id).getUsedAt(), "used up with the transfer");
        assertEquals(1, moneyMoves(p));
        assertEquals(new BigDecimal("80000.00"), balance(p));
    }

    @Test
    void t03_directApiCannotSkipTheQuestions() {
        Party p = newCustomer("100000.00");
        Party other = newCustomer("100000.00");
        String to = payee();

        // no id / invented id
        assertEquals("SCAM_CHECK_REQUIRED", body(send(p, to, "20000.00", key(), null)).get("code"));
        assertEquals("SCAM_CHECK_REQUIRED", body(send(p, to, "20000.00", key(),
                Map.of("scamCheckId", UUID.randomUUID().toString()))).get("code"));
        assertEquals("SCAM_CHECK_REQUIRED", body(send(p, to, "20000.00", key(),
                Map.of("scamCheckId", "x".repeat(200)))).get("code"));

        // another customer's PASSED check
        String theirs = askedQuestions(other, to, "20000.00", key());
        answerNo(other, theirs);
        assertEquals("SCAM_CHECK_REQUIRED", body(send(p, to, "20000.00", key(), Map.of("scamCheckId", theirs))).get("code"));
        assertNull(check(theirs).getUsedAt(), "not used up by someone else");

        // an unanswered (PENDING) check of their own
        String own = askedQuestions(p, to, "20000.00", key());
        assertEquals("SCAM_CHECK_REQUIRED", body(send(p, to, "20000.00", key(), Map.of("scamCheckId", own))).get("code"));

        assertEquals(0, moneyMoves(p));
        assertEquals(0, otpRows(p), "no code was sent for any of these");
    }

    @Test
    void t04_answeringAMissingExpiredOrAlreadyAnsweredCheckIsRefused() {
        Party p = newCustomer("100000.00");
        Party other = newCustomer("100000.00");
        String to = payee();

        assertEquals("SCAM_CHECK_NOT_FOUND", refusalCode(() -> answerNo(p, UUID.randomUUID().toString())));
        String theirs = askedQuestions(other, to, "20000.00", key());
        assertEquals("SCAM_CHECK_NOT_FOUND", refusalCode(() -> answerNo(p, theirs)), "cannot answer another customer's check");
        assertEquals(ScamCheck.PENDING, check(theirs).getStatus());

        String expired = askedQuestions(p, to, "20000.00", key());
        jdbc.update("UPDATE scam_checks SET expires_at = ? WHERE check_id = ?", LocalDateTime.now().minusSeconds(1), expired);
        assertEquals("SCAM_CHECK_EXPIRED", refusalCode(() -> answerNo(p, expired)));

        String answered = askedQuestions(p, to, "21000.00", key());
        answerNo(p, answered);
        assertEquals("SCAM_CHECK_ALREADY_ANSWERED", refusalCode(() -> answer(p, answered, true, false, false)),
                "an answer cannot be changed afterwards");
        assertEquals(ScamCheck.PASSED, check(answered).getStatus());
    }

    @Test
    void t05_aCheckPassedForOneTransferCannotBeUsedForAnother() {
        Party p = newCustomer("200000.00");
        String to = payee();
        String other = payee();
        String id = askedQuestions(p, to, "10000.00", key());
        answerNo(p, id);

        assertEquals("SCAM_CHECK_REQUIRED", body(send(p, to, "50000.00", key(), Map.of("scamCheckId", id))).get("code"),
                "larger amount");
        assertEquals("SCAM_CHECK_REQUIRED", body(send(p, other, "10000.00", key(), Map.of("scamCheckId", id))).get("code"),
                "other recipient");
        assertNull(check(id).getUsedAt());
        assertEquals(0, moneyMoves(p));
    }

    @Test
    void t06_aUsedCheckCannotBeReused_andAnExpiredPassedCheckIsRefused() {
        Party p = newCustomer("300000.00");
        String to = payee();
        pay(p, to, "500.00");                                   // known payee from now on
        // 60000 to a known payee: questions (large amount) and a code
        String k = key();
        String id = askedQuestions(p, to, "60000.00", k);
        answerNo(p, id);
        ResponseEntity<?> otp = send(p, to, "60000.00", k, Map.of("scamCheckId", id));
        assertEquals(200, send(p, to, "60000.00", k, Map.of("scamCheckId", id,
                "otpChallengeId", body(otp).get("challengeId"), "otp", CODES.get(p.phone()))).getStatusCode().value());
        assertNotNull(check(id).getUsedAt());

        // exactly the same transfer again (new request ID) with the used check: asked again
        ResponseEntity<?> reuse = send(p, to, "60000.00", key(), Map.of("scamCheckId", id));
        assertEquals("SCAM_CHECK_REQUIRED", body(reuse).get("code"), "a used check cannot be reused");
        assertNotEquals(id, body(reuse).get("checkId"));

        // a PASSED check that expired before it was used
        String k2 = key();
        String old = askedQuestions(p, to, "61000.00", k2);
        answerNo(p, old);
        jdbc.update("UPDATE scam_checks SET expires_at = ? WHERE check_id = ?", LocalDateTime.now().minusSeconds(1), old);
        assertEquals("SCAM_CHECK_REQUIRED", body(send(p, to, "61000.00", k2, Map.of("scamCheckId", old))).get("code"),
                "expired");
        assertNull(check(old).getUsedAt());
        assertEquals(2, moneyMoves(p), "only the 500 set-up payment and the first 60000 moved money");
    }

    @Test
    void t07_repeatedRequestsWithoutAnsweringReuseTheSamePendingCheck() {
        Party p = newCustomer("100000.00");
        String to = payee();
        String k = key();
        String first = askedQuestions(p, to, "20000.00", k);
        String second = askedQuestions(p, to, "20000.00", k);
        String third = askedQuestions(p, to, "20000.00", key());
        assertEquals(first, second);
        assertEquals(first, third, "same exact transfer, even with a new request ID");
        assertEquals(1, checkRows(p, ScamCheck.PENDING));
    }

    @Test
    void t08_sameRequestIdThroughBothStepsMovesMoneyOnce_andReplayReturnsTheFirstResult() {
        Party p = newCustomer("100000.00");
        String to = payee();
        String k = key();
        String id = askedQuestions(p, to, "20000.00", k);
        answerNo(p, id);
        ResponseEntity<?> otp = send(p, to, "20000.00", k, Map.of("scamCheckId", id));
        assertEquals("OTP_REQUIRED", body(otp).get("code"));
        Map<String, Object> fin = Map.of("scamCheckId", id, "otpChallengeId", body(otp).get("challengeId"),
                "otp", CODES.get(p.phone()));
        ResponseEntity<?> done = send(p, to, "20000.00", k, fin);
        assertEquals(200, done.getStatusCode().value());
        assertEquals(Boolean.FALSE, body(done).get("replayed"));

        ResponseEntity<?> again = send(p, to, "20000.00", k, fin);
        assertEquals(200, again.getStatusCode().value());
        assertEquals(Boolean.TRUE, body(again).get("replayed"));
        assertEquals(body(done).get("referenceNumber"), body(again).get("referenceNumber"));
        ResponseEntity<?> bare = send(p, to, "20000.00", k, null);
        assertEquals(Boolean.TRUE, body(bare).get("replayed"), "a plain retry with the same ID also just returns the result");

        assertEquals(1, moneyMoves(p));
        assertEquals(new BigDecimal("80000.00"), balance(p));
    }

    @Test
    void t09_anyYesStopsThePayment_alertAndCoolingOff_noMoneyNoCode() {
        Party p = newCustomer("100000.00");
        String to = payee();
        String id = askedQuestions(p, to, "20000.00", key());
        Map<String, Object> a = answer(p, id, false, true, false);
        assertEquals("BLOCKED", a.get("result"));
        assertEquals("1930", a.get("helpline"));
        assertEquals(30, a.get("coolingOffMinutes"));
        assertEquals(1, ((List<?>) a.get("explanations")).size());

        assertEquals(ScamCheck.BLOCKED, check(id).getStatus());
        ScamAlert alert = alerts.findByCheckId(id).orElseThrow();
        assertEquals(ScamAlert.OPEN, alert.getStatus());
        assertEquals("AUTHORITY", alert.getAnsweredYes());
        assertEquals(to, alert.getRecipientAccountNumber());
        assertTrue(alert.getCoolingUntil().isAfter(LocalDateTime.now().plusMinutes(29)));
        assertEquals(0, moneyMoves(p));
        assertEquals(0, otpRows(p));
        assertEquals(new BigDecimal("100000.00"), balance(p));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE user_id = ? AND action = 'SCAM_CHECK_BLOCKED'",
                Integer.class, p.user().getId()));
    }

    @Test
    void t10_afterAYes_newAndSamePayeesStayBlockedDuringCoolingOff_knownPayeesStillWork() {
        Party p = newCustomer("200000.00");
        String known = payee();
        pay(p, known, "500.00");                       // makes it a known payee
        String scam = payee();
        String id = askedQuestions(p, scam, "20000.00", key());
        answer(p, id, true, false, false);

        assertEquals("SCAM_COOLING_OFF", refusalCode(() -> send(p, scam, "20000.00", key(), null)), "same payee");
        assertEquals("SCAM_COOLING_OFF", refusalCode(() -> send(p, payee(), "1000.00", key(), null)), "any new payee");
        assertEquals(0, checkRows(p, ScamCheck.PENDING), "refused before any new check could be answered No");

        Map<String, Object> ok = pay(p, known, "2000.00");
        assertEquals(Boolean.FALSE, ok.get("replayed"), "known payee still works");
        // a risky amount to the known payee: the questions, answered No, still allowed
        Map<String, Object> big = pay(p, known, "60000.00");
        assertNotNull(big.get("referenceNumber"));
        assertEquals(3, moneyMoves(p));
    }

    @Test
    void t11_twoSimultaneousAnswersGiveExactlyOneResultAndOneAlert() throws Exception {
        for (int i = 0; i < 20; i++) {
            Party p = newCustomer("100000.00");
            String id = askedQuestions(p, payee(), "20000.00", key());
            List<Object> out = race(
                    () -> answer(p, id, true, false, false),
                    () -> answer(p, id, true, false, false));
            int ok = 0, conflict = 0;
            for (Object o : out) {
                if (o instanceof Map) ok++;
                else if (o instanceof TransferException t && "SCAM_CHECK_ALREADY_ANSWERED".equals(t.getCode())) conflict++;
                else fail("unexpected outcome: " + o);
            }
            assertEquals(1, ok, "round " + i);
            assertEquals(1, conflict, "round " + i);
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM scam_alerts WHERE check_id = ?", Integer.class, id));
        }
    }

    @Test
    void t12_multipleAlerts_eachClosedOnItsOwn_expiryEndsRestriction_escalateFreezes() {
        Party p = newCustomer("200000.00");
        User manager = managerUser();
        MockHttpSession ms = new MockHttpSession();
        ms.setAttribute("loggedInUser", manager);

        String id1 = askedQuestions(p, payee(), "20000.00", key());
        answer(p, id1, true, false, false);
        // second alert: the first one's cooling-off is moved aside for a moment so a second check can be issued
        jdbc.update("UPDATE scam_alerts SET cooling_until = ? WHERE check_id = ?", LocalDateTime.now().minusSeconds(1), id1);
        String id2 = askedQuestions(p, payee(), "21000.00", key());
        answer(p, id2, false, false, true);
        jdbc.update("UPDATE scam_alerts SET cooling_until = ? WHERE check_id = ?", LocalDateTime.now().plusMinutes(30), id1);

        Long a1 = alerts.findByCheckId(id1).orElseThrow().getId();
        Long a2 = alerts.findByCheckId(id2).orElseThrow().getId();
        scamController.clear(a1, Map.of("note", "Called customer, all fine"), ms, http());
        assertEquals("SCAM_COOLING_OFF", refusalCode(() -> send(p, payee(), "1000.00", key(), null)),
                "clearing one alert does not lift the other");
        assertEquals("This alert was already closed by " + manager.getUsername() + ".",
                assertThrows(IllegalArgumentException.class,
                        () -> scamController.clear(a1, Map.of("note", "second time"), ms, http())).getMessage());

        jdbc.update("UPDATE scam_alerts SET cooling_until = ? WHERE id = ?", LocalDateTime.now().minusSeconds(1), a2);
        ResponseEntity<?> afterExpiry = send(p, payee(), "1000.00", key(), null);
        assertEquals("OTP_REQUIRED", body(afterExpiry).get("code"), "expired cooling-off: no longer restricting");

        Map<String, Object> esc = scamController.escalate(a2, Map.of("note", "Customer still on call with 'CBI'"), ms, http()).getBody();
        assertEquals("ESCALATED", esc.get("status"));
        assertTrue(accounts.findById(p.account().getId()).orElseThrow().isTransfersFrozen(), "sender frozen");
        assertEquals("TRANSFERS_FROZEN", refusalCode(() -> send(p, payee(), "1000.00", key(), null)));
        assertEquals("Please write a short note (at least 5 characters) explaining your decision.",
                assertThrows(IllegalArgumentException.class,
                        () -> scamController.clear(a2, Map.of("note", "x"), ms, http())).getMessage());
    }

    @Test
    void t13_aFailureAfterTheCheckIsUsedRollsTheCheckBack() {
        Party p = newCustomer("100000.00");
        String to = payee();
        String k = key();
        String id = askedQuestions(p, to, "20000.00", k);
        answerNo(p, id);
        // The check is used up inside the transfer, then the transfer fails (code still needed): rolled back.
        for (int i = 0; i < 3; i++) {
            assertEquals("OTP_REQUIRED", body(send(p, to, "20000.00", k, Map.of("scamCheckId", id))).get("code"));
            assertNull(check(id).getUsedAt(), "attempt " + (i + 1) + ": check not used up");
        }
        // Fails later with a wrong code: also rolled back, check still usable.
        ResponseEntity<?> otp = send(p, to, "20000.00", k, Map.of("scamCheckId", id));
        String wrong = "000000".equals(CODES.get(p.phone())) ? "111111" : "000000";
        assertNotEquals("NOT_REFUSED", refusalCode(() -> send(p, to, "20000.00", k, Map.of("scamCheckId", id,
                "otpChallengeId", body(otp).get("challengeId"), "otp", wrong))));
        assertNull(check(id).getUsedAt());
        assertEquals(0, moneyMoves(p));
        // and it still completes afterwards
        ResponseEntity<?> otp2 = send(p, to, "20000.00", k, Map.of("scamCheckId", id));
        assertEquals(200, send(p, to, "20000.00", k, Map.of("scamCheckId", id,
                "otpChallengeId", body(otp2).get("challengeId"), "otp", CODES.get(p.phone()))).getStatusCode().value());
        assertEquals(1, moneyMoves(p));
    }

    @Test
    void t14_customersCannotUseManagerEndpoints_managersCannotAnswerForCustomers() {
        Party p = newCustomer("100000.00");
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> scamController.alerts("OPEN", p.session())).getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> scamController.clear(1L, Map.of("note", "trying it"), p.session(), http())).getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> scamController.escalate(1L, Map.of("note", "trying it"), p.session(), http())).getStatusCode().value());
        MockHttpSession ms = new MockHttpSession();
        ms.setAttribute("loggedInUser", managerUser());
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> scamController.answer(Map.of("checkId", "x"), ms, http())).getStatusCode().value());
        // invalid answer shapes (400)
        String id = askedQuestions(p, payee(), "20000.00", key());
        for (Object bad : List.of(Map.of("ON_CALL", false, "AUTHORITY", false),
                Map.of("ON_CALL", false, "AUTHORITY", false, "RETURNS", "no"),
                Map.of("ON_CALL", false, "AUTHORITY", false, "RETURNS", false, "EXTRA", false),
                "not-a-map")) {
            Map<String, Object> req = new HashMap<>();
            req.put("checkId", id);
            req.put("answers", bad);
            assertEquals("SCAM_ANSWERS_INVALID", refusalCode(() -> scamController.answer(req, p.session(), http())));
        }
        assertEquals(ScamCheck.PENDING, check(id).getStatus(), "bad answers change nothing");
    }

    @Test
    void t15_emergencyModeOtpOnlyAndRiskReviewStillWork() {
        Party p = newCustomer("200000.00");
        String known = payee();
        pay(p, known, "500.00");

        // OTP-only path: known payee, 20000 (needs a code, not risky enough for the questions)
        ResponseEntity<?> r = send(p, known, "20000.00", key(), null);
        assertEquals("OTP_REQUIRED", body(r).get("code"));

        // Risk review: large transfer passes the questions, moves, and is flagged with the answers noted
        Map<String, Object> big = pay(p, known, "60000.00");
        String reasons = jdbc.queryForObject("SELECT reasons FROM transfer_reviews WHERE reference_number = ?",
                String.class, big.get("referenceNumber"));
        assertTrue(reasons.startsWith("SCAM_CHECK (+0): Customer answered No"), reasons);
        assertTrue(reasons.contains("LARGE_AMOUNT"), reasons);

        // Emergency Mode "pause all transfers" still refuses first
        try {
            emergency.update(Map.of("pauseAllTransfers", true), "scam-test");
            assertEquals("TRANSFERS_PAUSED", refusalCode(() -> send(p, payee(), "20000.00", key(), null)));
            assertEquals(0, checkRows(p, ScamCheck.PENDING), "no questions while transfers are paused");
        } finally {
            emergency.allOff("scam-test");
        }
        // Emergency Mode "code for every transfer": questions first, then the code
        try {
            emergency.update(Map.of("otpAllTransfers", true), "scam-test");
            assertEquals("OTP_REQUIRED", body(send(p, known, "100.00", key(), null)).get("code"));
        } finally {
            emergency.allOff("scam-test");
        }
    }

    // ================================================================ 16-19: concurrency (real threads, real MySQL)

    @Test
    void t16_twoIdenticalFirstRequestsAtTheSameMomentCreateOnePendingCheck() throws Exception {
        Party p = newCustomer("500000.00");
        String to = payee();
        for (int i = 0; i < 25; i++) {
            String amount = (20000 + i) + ".00";
            String k = key();
            List<Object> out = race(() -> send(p, to, amount, k, null), () -> send(p, to, amount, k, null));
            assertNoLockErrors(out);
            String id0 = (String) body((ResponseEntity<?>) out.get(0)).get("checkId");
            String id1 = (String) body((ResponseEntity<?>) out.get(1)).get("checkId");
            assertNotNull(id0);
            assertEquals(id0, id1, "round " + i + ": both answers carry the same check");
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM scam_checks WHERE user_id = ? AND amount = ?",
                    Integer.class, p.user().getId(), new BigDecimal(amount)), "round " + i);
        }
        assertEquals(0, otpRows(p));

        // The same race one level down: the two "issue the questions" steps themselves at the
        // same moment (this is the step the sender-account lock in issue() protects).
        for (int i = 0; i < 25; i++) {
            BigDecimal amount = new BigDecimal((30000 + i) + ".00");
            List<Object> out = race(0,
                    () -> scamShield.issue(p.user().getId(), p.customer().getCustomerId(), p.account().getId(), to, amount),
                    () -> scamShield.issue(p.user().getId(), p.customer().getCustomerId(), p.account().getId(), to, amount));
            assertNoLockErrors(out);
            var a = (com.epdcl.webdisplay.service.security.scam.ScamShieldService.Issued) out.get(0);
            var b = (com.epdcl.webdisplay.service.security.scam.ScamShieldService.Issued) out.get(1);
            assertEquals(a.checkId(), b.checkId(), "round " + i);
            assertTrue(a.reused() != b.reused(), "round " + i + ": exactly one created, one reused");
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM scam_checks WHERE user_id = ? AND amount = ?",
                    Integer.class, p.user().getId(), amount), "round " + i + ": one pending check");
        }
    }

    @Test
    void t17_yesAnswerRacingATransferWithThatCheck_noDeadlock_noMoney_oneAlert() throws Exception {
        Party p = newCustomer("500000.00");
        int askedCount = 0, cooledCount = 0;
        for (int i = 0; i < 50; i++) {
            String to = payee();
            String k = key();
            String id = askedQuestions(p, to, "20000.00", k);
            List<Object> out = race(
                    () -> answer(p, id, true, false, false),
                    () -> send(p, to, "20000.00", k, Map.of("scamCheckId", id)));
            assertNoLockErrors(out);
            assertTrue(out.get(0) instanceof Map, "round " + i + ": answer " + out.get(0));
            Object t = out.get(1);
            boolean asked = t instanceof ResponseEntity<?> r && r.getStatusCode().value() == 428
                    && "SCAM_CHECK_REQUIRED".equals(body(r).get("code"));
            boolean cooled = t instanceof TransferException e && "SCAM_COOLING_OFF".equals(e.getCode());
            assertTrue(asked || cooled, "round " + i + ": transfer outcome " + t);
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM scam_alerts WHERE check_id = ?", Integer.class, id));
            if (asked) askedCount++; else cooledCount++;
            jdbc.update("UPDATE scam_alerts SET status = 'CLEARED' WHERE check_id = ?", id);   // next round
        }
        System.out.println("t17: transfer saw the unanswered check " + askedCount + ", saw the block " + cooledCount);
        assertEquals(0, moneyMoves(p));
        assertEquals(0, otpRows(p));
        assertEquals(new BigDecimal("500000.00"), balance(p));
    }

    @Test
    void t18_noAnswerRacingTheResentTransfers_moneyMovesAtMostOnce_noDeadlock() throws Exception {
        // Known payee, 7500 of an 8000 balance: the questions are asked (empties the account),
        // no one-time code is needed (known payee, below 10000) - so the resend can move money.
        int moved = 0;
        for (int i = 0; i < 15; i++) {
            Party p = newCustomer("8000.00");
            String known = payee();
            jdbc.update("UPDATE accounts SET balance = balance + 500 WHERE id = ?", p.account().getId());
            pay(p, known, "500.00");                                        // balance back to 8000, payee known
            String k = key();
            String id = askedQuestions(p, known, "7500.00", k);
            List<Object> out = race(
                    () -> answerNo(p, id),
                    () -> send(p, known, "7500.00", k, Map.of("scamCheckId", id)),
                    () -> send(p, known, "7500.00", k, Map.of("scamCheckId", id)),
                    () -> send(p, known, "7500.00", key(), Map.of("scamCheckId", id)));
            assertNoLockErrors(out);
            assertTrue(out.get(0) instanceof Map, "round " + i + ": answer " + out.get(0));
            for (Object o : out.subList(1, 4)) {
                boolean done = o instanceof ResponseEntity<?> r && r.getStatusCode().value() == 200;
                boolean asked = o instanceof ResponseEntity<?> r && r.getStatusCode().value() == 428
                        && "SCAM_CHECK_REQUIRED".equals(body(r).get("code"));
                boolean noFunds = o instanceof TransferException e && "INSUFFICIENT_FUNDS".equals(e.getCode());
                assertTrue(done || asked || noFunds, "round " + i + ": " + o);
            }
            int m = moneyMoves(p) - 1;                                      // minus the 500 setup payment
            assertTrue(m <= 1, "round " + i + ": money moved " + m + " times");
            assertEquals(m == 1 ? new BigDecimal("500.00") : new BigDecimal("8000.00"), balance(p), "round " + i);
            moved += m;
            if (m == 0) {   // the resends all ran before the answer: it still completes afterwards, once
                assertEquals(200, send(p, known, "7500.00", k, Map.of("scamCheckId", id)).getStatusCode().value());
                assertEquals(2, moneyMoves(p));
            }
        }
        System.out.println("t18: money moved during the race in " + moved + " of 15 rounds (rest completed afterwards)");
        assertTrue(moved > 0, "the race never let a resend through after the answer");
    }

    @Test
    void t19_yesRacingATransferToANewPayee_eitherFinishesBeforeTheBlockOrIsRefused() throws Exception {
        int before = 0, refused = 0;
        for (int i = 0; i < 25; i++) {
            Party p = newCustomer("100000.00");
            String scamPayee = payee();
            String newPayee = payee();
            String id = askedQuestions(p, scamPayee, "20000.00", key());
            // prepare the other transfer up to its one-time code (1000 to a new payee: code, no questions)
            String k = key();
            ResponseEntity<?> otp = send(p, newPayee, "1000.00", k, null);
            assertEquals("OTP_REQUIRED", body(otp).get("code"));
            Map<String, Object> fin = Map.of("otpChallengeId", body(otp).get("challengeId"), "otp", CODES.get(p.phone()));

            // the transfer side first checks the one-time code (~100 ms of hashing), so the
            // answer gets extra random delay: both orders must occur across the rounds
            List<Object> out = race(
                    () -> { Thread.sleep(ThreadLocalRandom.current().nextInt(0, 200)); return answer(p, id, true, false, false); },
                    () -> send(p, newPayee, "1000.00", k, fin));
            assertNoLockErrors(out);
            assertTrue(out.get(0) instanceof Map && "BLOCKED".equals(((Map<?, ?>) out.get(0)).get("result")), "round " + i);
            Object t = out.get(1);
            if (t instanceof ResponseEntity<?> r && r.getStatusCode().value() == 200) {
                before++;
                LocalDateTime paid = jdbc.queryForObject(
                        "SELECT transaction_date FROM bank_transactions WHERE from_account_id = ? AND transaction_type = 'TRANSFER'",
                        LocalDateTime.class, p.account().getId());
                LocalDateTime blocked = alerts.findByCheckId(id).orElseThrow().getCreatedAt();
                assertFalse(paid.isAfter(blocked), "round " + i + ": a transfer completed AFTER the block");
            } else if (t instanceof TransferException e && "SCAM_COOLING_OFF".equals(e.getCode())) {
                refused++;
                assertEquals(0, moneyMoves(p));
            } else {
                fail("round " + i + ": unexpected " + t);
            }
        }
        System.out.println("t19: finished before the block " + before + ", refused by cooling-off " + refused);
        assertEquals(25, before + refused);
        assertTrue(before > 0 && refused > 0, "both orders must have been exercised");
    }

    @Test
    void t20_customerWithTwoAccounts_aYesInProgressOnOneAccountHoldsBackATransferFromTheOther() throws Exception {
        // The app allows one account per customer, but the database does not enforce it;
        // the cooling-off is per customer, so the lock is the customer row.
        for (int round = 0; round < 5; round++) {
            Party p = newCustomer("100000.00");
            Account second = newAccount(p.customer(), p.customer().getCustomerName(), "100000.00");
            String id = askedQuestions(p, payee(), "20000.00", key());        // questions on account 1

            // prepare a transfer from ACCOUNT 2 to a new payee up to its one-time code
            String newPayee = payee();
            String k = key();
            Map<String, Object> req = new HashMap<>(Map.of("recipientAccountNumber", newPayee, "amount", "1000.00"));
            ResponseEntity<?> otp = accountController.transfer(second.getId(), req, k, p.session(), http());
            assertEquals("OTP_REQUIRED", body(otp).get("code"));
            Map<String, Object> fin = new HashMap<>(req);
            fin.put("otpChallengeId", body(otp).get("challengeId"));
            fin.put("otp", CODES.get(p.phone()));

            // A: the "Yes" answer runs and its transaction is held open 1.5 s before committing
            var tt = new org.springframework.transaction.support.TransactionTemplate(txManager);
            java.util.concurrent.CountDownLatch answered = new java.util.concurrent.CountDownLatch(1);
            long[] committedAt = new long[1];
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<Object> a = pool.submit(() -> {
                    tt.executeWithoutResult(s -> {
                        scamShield.answer(p.user(), id, Map.of("ON_CALL", true, "AUTHORITY", false, "RETURNS", false), http());
                        answered.countDown();
                        try { Thread.sleep(1500); } catch (InterruptedException e) { throw new IllegalStateException(e); }
                    });
                    committedAt[0] = System.nanoTime();
                    return "committed";
                });
                // B: once the Yes is recorded (not yet committed), transfer from account 2
                assertTrue(answered.await(20, TimeUnit.SECONDS));
                Future<Object> b = pool.submit(() -> {
                    try {
                        return accountController.transfer(second.getId(), fin, k, p.session(), http());
                    } catch (Exception e) {
                        return e;
                    }
                });
                Object outB = b.get(30, TimeUnit.SECONDS);
                long finishedB = System.nanoTime();
                assertEquals("committed", a.get(30, TimeUnit.SECONDS));
                assertTrue(outB instanceof TransferException e && "SCAM_COOLING_OFF".equals(e.getCode()),
                        "round " + round + ": the transfer from the other account must wait for the Yes and be refused, got " + outB);
                assertTrue(finishedB >= committedAt[0], "round " + round + ": it waited for the Yes to commit");
                assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM bank_transactions WHERE from_account_id = ? AND transaction_type = 'TRANSFER'",
                        Integer.class, second.getId()), "round " + round + ": no money left account 2");
            } finally {
                pool.shutdownNow();
            }
        }
    }

    // ================================================================ helpers

    private User managerUser() {
        long n = SEQ.incrementAndGet();
        User m = new User();
        m.setUsername("mgr" + n);
        m.setEmail("mgr" + n + "@example.test");
        m.setPassword("x-not-used");
        m.setRole(Role.BANK_MANAGER);
        return users.save(m);
    }

    /** Runs the tasks at the same moment; each result is the return value or the exception thrown. */
    @SafeVarargs
    private static List<Object> race(Callable<Object>... tasks) throws Exception {
        return race(150, tasks);
    }

    /** As race(), with a random stagger of 0..maxStaggerMs (0 = start together). */
    @SafeVarargs
    private static List<Object> race(int maxStaggerMs, Callable<Object>... tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.length);
        try {
            CyclicBarrier start = new CyclicBarrier(tasks.length);
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> t : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    // random stagger (0-150 ms) so every order of the racing steps occurs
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
