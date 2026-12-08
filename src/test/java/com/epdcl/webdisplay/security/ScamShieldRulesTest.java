package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.filter.RateLimitFilterAccess;
import com.epdcl.webdisplay.service.security.transfer.TransferRules;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Scam Shield: when the questions are asked (pure rules) and the rate limit on answers. */
class ScamShieldRulesTest {

    private static final BigDecimal OTP = new BigDecimal("10000.00");
    private static final BigDecimal REVIEW = new BigDecimal("50000.00");

    private static List<String> reasons(boolean newRecipient, String amount, String balance, boolean securityChange) {
        return TransferRules.scamCheckReasons(newRecipient, new BigDecimal(amount), new BigDecimal(balance),
                securityChange, OTP, REVIEW);
    }

    @Test
    void newRecipientAtOrAboveTheCodeThresholdAsks() {
        assertEquals(1, reasons(true, "10000.00", "500000.00", false).size());
        assertTrue(reasons(true, "9999.99", "500000.00", false).isEmpty(), "just below the threshold: no questions");
    }

    @Test
    void largeAmountAsksEvenForAKnownPayee() {
        assertFalse(reasons(false, "50000.00", "500000.00", false).isEmpty());
        assertTrue(reasons(false, "49999.99", "500000.00", false).isEmpty());
    }

    @Test
    void emptyingTheAccountAsks() {
        assertFalse(reasons(false, "7500.00", "8000.00", false).isEmpty(), "94% of the balance, above half the OTP threshold");
        assertTrue(reasons(false, "4000.00", "4200.00", false).isEmpty(), "tiny account: below half the OTP threshold");
        assertTrue(reasons(false, "7000.00", "8000.00", false).isEmpty(), "87.5% of the balance");
    }

    @Test
    void recentSecurityChangeAsksAboveHalfTheCodeThreshold() {
        assertFalse(reasons(false, "5000.00", "500000.00", true).isEmpty());
        assertTrue(reasons(false, "4999.99", "500000.00", true).isEmpty());
    }

    @Test
    void smallPaymentToAKnownPayeeNeverAsks() {
        assertTrue(reasons(false, "2500.00", "500000.00", false).isEmpty());
        assertTrue(reasons(false, "2500.00", "500000.00", true).isEmpty(), "even right after a security change");
    }

    @Test
    void scamAnswersHaveTheirOwnRateLimitOfTenPerMinutePerUser() throws Exception {
        assertEquals("scam-check", RateLimitFilterAccess.ruleName("POST", "/api/customer/scam-check"));
        var filter = RateLimitFilterAccess.filter(false);
        User user = new User();
        user.setId(4242L);
        user.setRole(Role.CUSTOMER);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("loggedInUser", user);
        int allowed = 0;
        int lastStatus = 0;
        for (int i = 0; i < 11; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/customer/scam-check");
            req.setServletPath("/api/customer/scam-check");
            req.setSession(session);
            MockHttpServletResponse res = new MockHttpServletResponse();
            boolean[] passed = {false};
            filter.doFilter(req, res, (rq, rs) -> passed[0] = true);
            if (passed[0]) allowed++;
            lastStatus = res.getStatus();
        }
        assertEquals(10, allowed);
        assertEquals(429, lastStatus, "the 11th answer within a minute is refused");
    }
}
