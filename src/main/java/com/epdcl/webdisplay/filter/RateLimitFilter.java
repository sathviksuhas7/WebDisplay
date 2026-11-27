package com.epdcl.webdisplay.filter;

import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.service.security.ratelimit.TokenBucketRateLimiter;
import com.epdcl.webdisplay.service.security.ratelimit.TokenBucketRateLimiter.Decision;
import com.epdcl.webdisplay.service.security.ratelimit.TokenBucketRateLimiter.Rule;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Rate limiting for the whole application. Runs before the login/session
 * filter, so floods are turned away before any database work is done.
 *
 * Each request is matched against the FIRST rule that applies. Signed-in users
 * are limited per user (so one office IP shared by many customers is not
 * punished); everyone else per IP address.
 *
 * Over-limit answers: HTTP 429 with a Retry-After header (JSON for /api), or a
 * redirect back to the login page with a readable message for the login form.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 50)
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LogManager.getLogger("RATE_LIMIT");

    // Password guessing: about one attempt every 6 seconds per IP, bursts of 10.
    static final Rule LOGIN = new Rule("login", 10, 10);
    // OTP requests: each one sends an SMS/e-mail, so keep it tight.
    static final Rule OTP_SEND = new Rule("otp-send", 5, 3);
    // Money transfers (also covers OTP issue for transfers).
    static final Rule TRANSFER = new Rule("transfer", 8, 6);
    // Recipient lookups reveal account holder names: stop enumeration.
    static final Rule RECIPIENT_LOOKUP = new Rule("recipient-lookup", 15, 10);
    // "This wasn't me" reports raise a ticket each time.
    static final Rule SECURITY_REPORT = new Rule("security-report", 3, 1);
    // Everything else under /api.
    static final Rule API = new Rule("api", 120, 240);

    private final TokenBucketRateLimiter limiter;
    private final boolean enabled;
    private final boolean trustForwardedFor;
    // Log the first rejection per client and rule each minute, not every one.
    private final Map<String, Long> lastLogged = new ConcurrentHashMap<>();

    @Autowired
    public RateLimitFilter(
            @Value("${app.ratelimit.enabled:true}") boolean enabled,
            @Value("${app.ratelimit.trust-forwarded-for:false}") boolean trustForwardedFor) {
        this(new TokenBucketRateLimiter(), enabled, trustForwardedFor);
    }

    RateLimitFilter(TokenBucketRateLimiter limiter, boolean enabled, boolean trustForwardedFor) {
        this.limiter = limiter;
        this.enabled = enabled;
        this.trustForwardedFor = trustForwardedFor;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !enabled || request.getDispatcherType() != DispatcherType.REQUEST;
    }

    /** Which rule applies to this request, or null for none (static files, pages). */
    static Rule ruleFor(String method, String path) {
        boolean post = "POST".equalsIgnoreCase(method);
        if (post && (path.equals("/login") || path.equals("/change-password"))) {
            return LOGIN;
        }
        if (!path.startsWith("/api/")) {
            return null;
        }
        if (post && (path.endsWith("/request-otp") || path.endsWith("/otp/send"))) {
            return OTP_SEND;
        }
        if (path.matches("/api/accounts/[^/]+/transfer")) {
            return TRANSFER;
        }
        if (path.startsWith("/api/accounts/recipient/")) {
            return RECIPIENT_LOOKUP;
        }
        if (post && path.equals("/api/customer/security/not-me")) {
            return SECURITY_REPORT;
        }
        if (path.equals("/api/session/heartbeat")) {
            return null; // every open tab polls this; it is already cheap
        }
        return API;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        String path = request.getServletPath();
        Rule rule = ruleFor(request.getMethod(), path);
        if (rule == null) {
            chain.doFilter(request, response);
            return;
        }

        String client = clientKey(request, rule);
        Decision decision = limiter.tryConsume(rule, client);
        response.setHeader("RateLimit-Remaining", String.valueOf(decision.remaining()));
        if (decision.allowed()) {
            chain.doFilter(request, response);
            return;
        }

        logOnce(rule, client, path, decision);
        long wait = decision.retryAfterSeconds();
        response.setHeader("Retry-After", String.valueOf(wait));
        String message = "Too many requests. Please wait " + humanWait(wait) + " and try again.";

        if (path.startsWith("/api/")) {
            response.setStatus(429);
            response.setContentType("application/json");
            response.setCharacterEncoding("UTF-8");
            response.getWriter().write("{\"message\":\"" + message + "\",\"errorCode\":\"RATE_LIMITED\","
                    + "\"retryAfterSeconds\":" + wait + "}");
            return;
        }

        // Login / change-password form: show the message on the form (Post/Redirect/Get).
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.setAttribute("loginError", message);
            Object username = request.getParameter("username");
            if (username != null) {
                session.setAttribute("loginUsername", username.toString());
            }
        }
        String target = path.equals("/change-password") ? "/change-password" : "/login?rateLimited=true";
        response.sendRedirect(request.getContextPath() + target);
    }

    private String clientKey(HttpServletRequest request, Rule rule) {
        // Login attempts are always counted per IP: there is no user yet, and a
        // signed-in session must not give a script a fresh allowance.
        if (rule != LOGIN) {
            HttpSession session = request.getSession(false);
            if (session != null && session.getAttribute("loggedInUser") instanceof User user && user.getId() != null) {
                return "user:" + user.getId();
            }
        }
        return "ip:" + clientIp(request);
    }

    String clientIp(HttpServletRequest request) {
        if (trustForwardedFor) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                String first = forwarded.split(",")[0].trim();
                if (!first.isEmpty() && first.length() <= 45) {
                    return first;
                }
            }
        }
        return request.getRemoteAddr();
    }

    private void logOnce(Rule rule, String client, String path, Decision decision) {
        long now = System.currentTimeMillis();
        String key = rule.name() + "|" + client;
        Long previous = lastLogged.get(key);
        if (previous == null || now - previous > 60_000) {
            lastLogged.put(key, now);
            if (lastLogged.size() > 50_000) {
                lastLogged.clear();
            }
            log.warn("RATE_LIMITED rule={} client={} path={} retryAfter={}s",
                    rule.name(), client, path, decision.retryAfterSeconds());
        }
    }

    static String humanWait(long seconds) {
        if (seconds < 60) {
            return seconds + (seconds == 1 ? " second" : " seconds");
        }
        long minutes = (seconds + 59) / 60;
        return minutes + (minutes == 1 ? " minute" : " minutes");
    }

    /** Rules in matching order (used by tests and documentation). */
    static List<Rule> rules() {
        return List.of(LOGIN, OTP_SEND, TRANSFER, RECIPIENT_LOOKUP, SECURITY_REPORT, API);
    }
}
