package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.filter.RateLimitFilterAccess;
import com.epdcl.webdisplay.service.security.ratelimit.ClientRateLimiter;
import com.epdcl.webdisplay.service.security.ratelimit.ClientRateLimiter.Decision;
import com.epdcl.webdisplay.service.security.ratelimit.ClientRateLimiter.Rule;
import com.epdcl.webdisplay.testsupport.Fakes;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RateLimitingTest {

    @Test
    void limitIsEnforcedThenRefillsAfterThePeriod() throws Exception {
        ClientRateLimiter limiter = new ClientRateLimiter(1000);
        Rule rule = new Rule("t", 3, Duration.ofMillis(600));

        for (int i = 0; i < 3; i++) {
            assertTrue(limiter.tryAcquire(rule, "a").allowed(), "request " + (i + 1));
        }
        Decision refused = limiter.tryAcquire(rule, "a");
        assertFalse(refused.allowed());
        assertEquals(1, refused.retryAfterSeconds(), "short wait is rounded up to 1 second");

        Thread.sleep(1300); // past the next refresh, whatever the cycle phase
        assertTrue(limiter.tryAcquire(rule, "a").allowed(), "allowed again after the period");
    }

    @Test
    void retryAfterReflectsTheRemainingPeriod() {
        ClientRateLimiter limiter = new ClientRateLimiter(1000);
        Rule rule = new Rule("t", 1, Duration.ofMinutes(1));
        assertTrue(limiter.tryAcquire(rule, "a").allowed());
        Decision refused = limiter.tryAcquire(rule, "a");
        assertFalse(refused.allowed());
        assertTrue(refused.retryAfterSeconds() >= 1 && refused.retryAfterSeconds() <= 60, "" + refused.retryAfterSeconds());
    }

    @Test
    void clientsAndRulesHaveSeparateLimits() {
        ClientRateLimiter limiter = new ClientRateLimiter(1000);
        Rule login = new Rule("login", 1, Duration.ofMinutes(1));
        Rule api = new Rule("api", 1, Duration.ofMinutes(1));
        assertTrue(limiter.tryAcquire(login, "ip:1").allowed());
        assertFalse(limiter.tryAcquire(login, "ip:1").allowed());
        assertTrue(limiter.tryAcquire(login, "ip:2").allowed(), "another client is not affected");
        assertTrue(limiter.tryAcquire(api, "ip:1").allowed(), "another rule is not affected");
    }

    @Test
    void memoryStaysBoundedWhenAttackerRotatesAddresses() {
        ClientRateLimiter limiter = new ClientRateLimiter(100);
        Rule rule = new Rule("t", 5, Duration.ofMinutes(1));
        for (int i = 0; i < 10_000; i++) {
            limiter.tryAcquire(rule, "ip:" + i);
        }
        assertTrue(limiter.size() <= 100, "limiters kept: " + limiter.size());
    }

    @Test
    void concurrentRequestsNeverGetMoreThanTheLimit() throws Exception {
        ClientRateLimiter limiter = new ClientRateLimiter(1000);
        Rule rule = new Rule("t", 50, Duration.ofMinutes(5));
        AtomicInteger allowed = new AtomicInteger();
        Thread[] threads = new Thread[8];
        for (int t = 0; t < threads.length; t++) {
            threads[t] = new Thread(() -> {
                for (int i = 0; i < 100; i++) {
                    if (limiter.tryAcquire(rule, "same").allowed()) allowed.incrementAndGet();
                }
            });
            threads[t].start();
        }
        for (Thread t : threads) t.join();
        assertEquals(50, allowed.get());
    }

    @Test
    void limitsCanBeConfiguredInProperties() {
        Rule r = RateLimitFilterAccess.parse("login", "5/30s");
        assertEquals(5, r.limit());
        assertEquals(Duration.ofSeconds(30), r.period());
        assertEquals(Duration.ofHours(1), RateLimitFilterAccess.parse("api", " 100 / 1h ").period());
        assertThrows(IllegalArgumentException.class, () -> RateLimitFilterAccess.parse("login", "ten"));
        assertThrows(IllegalArgumentException.class, () -> RateLimitFilterAccess.parse("login", "10/5d"));
        assertThrows(IllegalArgumentException.class, () -> RateLimitFilterAccess.parse("login", "0/1m"));
    }

    @Test
    void rulesMatchTheRightEndpoints() {
        assertEquals("login", RateLimitFilterAccess.ruleName("POST", "/login"));
        assertEquals("login", RateLimitFilterAccess.ruleName("POST", "/change-password"));
        assertNull(RateLimitFilterAccess.ruleName("GET", "/login"), "showing the login page is not limited");
        assertNull(RateLimitFilterAccess.ruleName("GET", "/css/site.css"));
        assertEquals("otp-send", RateLimitFilterAccess.ruleName("POST", "/api/customer/profile/phone/request-otp"));
        assertEquals("transfer", RateLimitFilterAccess.ruleName("PUT", "/api/accounts/7/transfer"));
        assertEquals("recipient-lookup", RateLimitFilterAccess.ruleName("GET", "/api/accounts/recipient/DC123"));
        assertEquals("security-report", RateLimitFilterAccess.ruleName("POST", "/api/customer/security/not-me"));
        assertNull(RateLimitFilterAccess.ruleName("GET", "/api/session/heartbeat"));
        assertEquals("api", RateLimitFilterAccess.ruleName("GET", "/api/customer/profile"));
    }

    @Test
    void loginFloodFromOneAddressIsRedirectedWithAMessage() throws Exception {
        var filter = RateLimitFilterAccess.filter(false);
        HttpSession session = Fakes.session();
        AtomicInteger passed = new AtomicInteger();
        FilterChain chain = (req, res) -> passed.incrementAndGet();

        Fakes.Response last = null;
        for (int i = 0; i < 11; i++) {
            last = new Fakes.Response();
            filter.doFilter(Fakes.request("POST", "/login", "203.0.113.9", session,
                    Map.of("username", "ravi"), Map.of()), last.proxy, chain);
        }
        assertEquals(10, passed.get(), "the first 10 attempts reach the login code");
        assertEquals("/login?rateLimited=true", last.redirect);
        assertTrue(((String) session.getAttribute("loginError")).startsWith("Too many requests"));
        assertTrue(last.headers.containsKey("Retry-After"));

        Fakes.Response other = new Fakes.Response();
        filter.doFilter(Fakes.request("POST", "/login", "198.51.100.1", Fakes.session(),
                Map.of(), Map.of()), other.proxy, chain);
        assertNull(other.redirect, "a different address is not affected");
    }

    @Test
    void apiFloodGets429JsonAndIsCountedPerUserNotPerIp() throws Exception {
        var filter = RateLimitFilterAccess.filter(false);
        HttpSession alice = Fakes.session();
        User a = new User();
        a.setId(1L);
        a.setRole(Role.CUSTOMER);
        alice.setAttribute("loggedInUser", a);
        HttpSession bob = Fakes.session();
        User b = new User();
        b.setId(2L);
        b.setRole(Role.CUSTOMER);
        bob.setAttribute("loggedInUser", b);
        FilterChain chain = (req, res) -> { };

        Fakes.Response r = null;
        for (int i = 0; i < 7; i++) {
            r = new Fakes.Response();
            filter.doFilter(Fakes.request("PUT", "/api/accounts/1/transfer", "10.0.0.1", alice, Map.of(), Map.of()),
                    r.proxy, chain);
        }
        assertEquals(429, r.status);
        assertTrue(r.body.toString().contains("\"errorCode\":\"RATE_LIMITED\""), r.body.toString());

        Fakes.Response sameOffice = new Fakes.Response();
        filter.doFilter(Fakes.request("PUT", "/api/accounts/2/transfer", "10.0.0.1", bob, Map.of(), Map.of()),
                sameOffice.proxy, chain);
        assertEquals(200, sameOffice.status, "another customer behind the same office IP is not blocked");
    }

    @Test
    void forwardedForIsIgnoredUnlessExplicitlyTrusted() {
        HttpSession s = Fakes.session();
        var req = Fakes.request("POST", "/login", "10.0.0.5", s, Map.of(), Map.of("X-Forwarded-For", "1.2.3.4, 10.0.0.1"));
        assertEquals("10.0.0.5", RateLimitFilterAccess.filter(false).clientIp(req), "a client could fake this header");
        assertEquals("1.2.3.4", RateLimitFilterAccess.filter(true).clientIp(req));
    }
}
