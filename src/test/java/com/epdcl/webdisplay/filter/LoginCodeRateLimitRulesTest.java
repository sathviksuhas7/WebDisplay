package com.epdcl.webdisplay.filter;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LoginCodeRateLimitRulesTest {

    @Test
    void codeStepIsCoveredByTheLoginAndOtpSendLimits() {
        assertEquals("login", RateLimitFilter.ruleName("POST", "/login/verify"));
        assertEquals("otp-send", RateLimitFilter.ruleName("POST", "/login/verify/resend"));
        // unchanged rules
        assertEquals("login", RateLimitFilter.ruleName("POST", "/login"));
        assertEquals(null, RateLimitFilter.ruleName("GET", "/login/verify"));
        assertEquals("otp-send", RateLimitFilter.ruleName("POST", "/api/accounts/1/request-otp"));
    }
}
