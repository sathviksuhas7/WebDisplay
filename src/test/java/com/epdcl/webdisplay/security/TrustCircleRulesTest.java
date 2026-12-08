package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.entity.TrustedPerson;
import com.epdcl.webdisplay.filter.RateLimitFilterAccess;
import com.epdcl.webdisplay.service.security.trust.TrustCircleRules;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/** TrustCircle pure rules: states over time, the threshold boundary, eligibility, bindings, rate limits. */
class TrustCircleRulesTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 4, 10, 0);

    private static TrustedPerson rel(String status) {
        TrustedPerson r = new TrustedPerson();
        r.setStatus(status);
        r.setThreshold(new BigDecimal("20000.00"));
        return r;
    }

    @Test
    void activatesOnlyAfterTheCoolingPeriod() {
        TrustedPerson r = rel(TrustedPerson.ACTIVE);
        r.setActivatesAt(T0.plusHours(24));
        assertEquals(TrustCircleRules.ACTIVATING, TrustCircleRules.effectiveState(r, T0));
        assertEquals(TrustCircleRules.ACTIVATING, TrustCircleRules.effectiveState(r, T0.plusHours(24).minusSeconds(1)));
        assertEquals(TrustedPerson.ACTIVE, TrustCircleRules.effectiveState(r, T0.plusHours(24)));
        assertEquals(TrustedPerson.INVITED, TrustCircleRules.effectiveState(rel(TrustedPerson.INVITED), T0));
    }

    @Test
    void removalAndStepDownStates() {
        TrustedPerson r = rel(TrustedPerson.ACTIVE);
        r.setActivatesAt(T0.minusDays(3));
        r.setRemovalAt(T0.plusHours(24));
        assertEquals(TrustedPerson.ACTIVE, TrustCircleRules.effectiveState(r, T0), "still protecting during the 24 hours");
        assertEquals(TrustedPerson.ENDED, TrustCircleRules.effectiveState(r, T0.plusHours(24)));

        TrustedPerson s = rel(TrustedPerson.STEPPED_DOWN);
        assertEquals(TrustedPerson.STEPPED_DOWN, TrustCircleRules.effectiveState(s, T0), "blocks until reconfigured");
        s.setRemovalAt(T0.plusHours(24));
        assertEquals(TrustedPerson.STEPPED_DOWN, TrustCircleRules.effectiveState(s, T0.plusHours(23)));
        assertEquals(TrustedPerson.ENDED, TrustCircleRules.effectiveState(s, T0.plusHours(24)));
    }

    @Test
    void anyThresholdChangeWaitsForTheCoolingPeriod_upOrDown() {
        TrustedPerson r = rel(TrustedPerson.ACTIVE);
        r.setPendingThreshold(new BigDecimal("5000.00"));          // a DECREASE also waits (RBI draft 33FZC)
        r.setPendingThresholdAt(T0.plusHours(24));
        assertEquals(new BigDecimal("20000.00"), TrustCircleRules.effectiveThreshold(r, T0.plusHours(23)));
        assertEquals(new BigDecimal("5000.00"), TrustCircleRules.effectiveThreshold(r, T0.plusHours(24)));
    }

    @Test
    void onlyAmountsBeyondTheThresholdNeedApproval() {
        BigDecimal t = new BigDecimal("20000.00");
        assertFalse(TrustCircleRules.needsApproval(new BigDecimal("20000.00"), t), "equal: no approval (draft: 'beyond')");
        assertTrue(TrustCircleRules.needsApproval(new BigDecimal("20000.01"), t));
        assertFalse(TrustCircleRules.needsApproval(new BigDecimal("19999.99"), t));
    }

    @Test
    void trustedPersonMustBeAnAdult() {
        LocalDate today = LocalDate.of(2026, 12, 4);
        assertTrue(TrustCircleRules.isAdult(LocalDate.of(2008, 12, 4), today), "18th birthday today");
        assertFalse(TrustCircleRules.isAdult(LocalDate.of(2008, 12, 5), today), "one day short");
        assertFalse(TrustCircleRules.isAdult(null, today), "no date of birth = not eligible");
    }

    @Test
    void phonesMustBeValidMobilesBeforeTheyAreCompared() {
        assertEquals("9876543210", TrustCircleRules.normalMobile("+91 98765-43210"));
        assertEquals("9876543210", TrustCircleRules.normalMobile("09876543210"));
        assertEquals("9876543210", TrustCircleRules.normalMobile("919876543210"));
        assertNull(TrustCircleRules.normalMobile(null));
        assertNull(TrustCircleRules.normalMobile(""));
        assertNull(TrustCircleRules.normalMobile("12345"), "too short");
        assertNull(TrustCircleRules.normalMobile("5876543210"), "Indian mobiles start 6-9");
        assertNull(TrustCircleRules.normalMobile("98765432101234"), "too long");
        assertEquals("9876543210", TrustCircleRules.normalMobile("(987) 654-3210"), "parentheses, spaces and hyphens are fine");
        for (String bad : new String[]{"abc9876543210", "9876543210x", "98765O43210", "phone: 9876543210",
                "9876543210 ext 1", "98765.43210", "++919876543210", "9876543210+", "9876_543210"}) {
            assertNull(TrustCircleRules.normalMobile(bad), "malformed: " + bad);
        }
        assertTrue(TrustCircleRules.samePhone("+91 98765-43210", "09876543210"));
        assertFalse(TrustCircleRules.samePhone("9876543210", "9876543211"));
        assertFalse(TrustCircleRules.samePhone(null, "9876543210"));
        assertFalse(TrustCircleRules.samePhone("12345", "12345"), "invalid numbers never count as a valid comparison");
    }

    @Test
    void approvalValidityNeverPassesTheOneHourDeadline() {
        LocalDateTime deadline = T0.plusMinutes(60);
        assertEquals(T0.plusMinutes(15), TrustCircleRules.approvedUntil(T0, deadline, 15));
        assertEquals(deadline, TrustCircleRules.approvedUntil(T0.plusMinutes(59), deadline, 15),
                "approved at 10:59 -> valid only until 11:00");
    }

    @Test
    void bindingCoversSenderRecipientAmountAndRequestId() {
        String b = TrustCircleRules.binding(1L, 2L, new BigDecimal("5000.00"), "key-1");
        assertEquals(64, b.length());
        assertEquals(b, TrustCircleRules.binding(1L, 2L, new BigDecimal("5000"), "key-1"), "same amount, different scale");
        assertNotEquals(b, TrustCircleRules.binding(1L, 2L, new BigDecimal("5000.01"), "key-1"));
        assertNotEquals(b, TrustCircleRules.binding(1L, 3L, new BigDecimal("5000.00"), "key-1"));
        assertNotEquals(b, TrustCircleRules.binding(4L, 2L, new BigDecimal("5000.00"), "key-1"));
        assertNotEquals(b, TrustCircleRules.binding(1L, 2L, new BigDecimal("5000.00"), "key-2"), "another transfer");
        String o = TrustCircleRules.otpBinding("abc");
        assertEquals(64, o.length());
        assertTrue(o.startsWith("TC"), "upper-case prefix never matches a lower-case hex transfer binding");
    }

    @Test
    void invitationsAndDecisionsHaveTheirOwnRateLimits() {
        assertEquals("trust-invite", RateLimitFilterAccess.ruleName("POST", "/api/customer/trust-circle/invite"));
        assertEquals("trust-decision", RateLimitFilterAccess.ruleName("POST", "/api/customer/trust-circle/requests/x/approve"));
        assertEquals("trust-decision", RateLimitFilterAccess.ruleName("POST", "/api/customer/trust-circle/requests/x/send-code"));
        for (String p : new String[]{"/api/customer/trust-circle/relationships/1/accept", "/api/customer/trust-circle/relationships/1/decline",
                "/api/customer/trust-circle/relationships/1/step-down", "/api/customer/trust-circle/approvals/x/cancel",
                "/api/customer/trust-circle/threshold", "/api/customer/trust-circle/remove",
                "/api/customer/trust-circle/pending-change/cancel", "/api/customer/trust-circle/invite/cancel"}) {
            assertEquals("trust-decision", RateLimitFilterAccess.ruleName("POST", p), p);
        }
    }
}
