package com.epdcl.webdisplay.filter;

import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.service.security.ratelimit.ClientRateLimiter;
import com.epdcl.webdisplay.service.security.ratelimit.ClientRateLimiter.Decision;
import com.epdcl.webdisplay.service.security.ratelimit.ClientRateLimiter.Rule;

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
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Rate limiting for the whole application, using Resilience4j RateLimiter
 * (see ClientRateLimiter). Runs before the login/session filter, so floods are
 * turned away before any database work is done.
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

    // Defaults; each can be changed in application.properties, e.g.
    //   app.ratelimit.login=10/1m   (10 requests per minute)
    // Password guessing (per IP address).
    static final Rule LOGIN = new Rule("login", 10, Duration.ofMinutes(1));
    // OTP requests: each one sends an SMS/e-mail, so keep it tight.
    static final Rule OTP_SEND = new Rule("otp-send", 3, Duration.ofMinutes(1));
    // Money transfers (also covers OTP issue for transfers).
    static final Rule TRANSFER = new Rule("transfer", 6, Duration.ofMinutes(1));
    // Recipient lookups reveal account holder names: stop enumeration.
    static final Rule RECIPIENT_LOOKUP = new Rule("recipient-lookup", 10, Duration.ofMinutes(1));
    // Scam Shield answers: one per transfer attempt; stop scripted probing.
    static final Rule SCAM_CHECK = new Rule("scam-check", 10, Duration.ofMinutes(1));
    // TrustCircle: invitations (stop spamming other customers) and every other TrustCircle action.
    static final Rule TRUST_INVITE = new Rule("trust-invite", 5, Duration.ofHours(1));
    static final Rule TRUST_DECISION = new Rule("trust-decision", 20, Duration.ofMinutes(1));
    // "This wasn't me" reports raise a ticket each time.
    static final Rule SECURITY_REPORT = new Rule("security-report", 3, Duration.ofMinutes(10));
    // Everything else under /api.
    static final Rule API = new Rule("api", 240, Duration.ofMinutes(1));

    private final ClientRateLimiter limiter;
    private final Rule login, otpSend, transfer, recipientLookup, securityReport, scamCheck, trustInvite, trustDecision, api;
    private final boolean enabled;
    private final boolean trustForwardedFor;
    // Log the first rejection per client and rule each minute, not every one.
    private final Map<String, Long> lastLogged = new ConcurrentHashMap<>();

    @Autowired
    public RateLimitFilter(
            @Value("${app.ratelimit.enabled:true}") boolean enabled,
            @Value("${app.ratelimit.trust-forwarded-for:false}") boolean trustForwardedFor,
            Environment env) {
        this(new ClientRateLimiter(), enabled, trustForwardedFor, env);
    }

    RateLimitFilter(ClientRateLimiter limiter, boolean enabled, boolean trustForwardedFor) {
        this(limiter, enabled, trustForwardedFor, null);
    }

    RateLimitFilter(ClientRateLimiter limiter, boolean enabled, boolean trustForwardedFor, Environment env) {
        this.limiter = limiter;
        this.enabled = enabled;
        this.trustForwardedFor = trustForwardedFor;
        this.login = configured(env, LOGIN);
        this.otpSend = configured(env, OTP_SEND);
        this.transfer = configured(env, TRANSFER);
        this.recipientLookup = configured(env, RECIPIENT_LOOKUP);
        this.securityReport = configured(env, SECURITY_REPORT);
        this.scamCheck = configured(env, SCAM_CHECK);
        this.trustInvite = configured(env, TRUST_INVITE);
        this.trustDecision = configured(env, TRUST_DECISION);
        this.api = configured(env, API);
        log.info("Rate limits: login {}, otp-send {}, transfer {}, recipient-lookup {}, security-report {}, scam-check {}, "
                        + "trust-invite {}, trust-decision {}, api {}",
                login.describe(), otpSend.describe(), transfer.describe(), recipientLookup.describe(),
                securityReport.describe(), scamCheck.describe(), trustInvite.describe(), trustDecision.describe(),
                api.describe());
    }

    /** Reads "app.ratelimit.<name>=<limit>/<period>" (period like 30s, 1m, 10m, 1h); default if absent. */
    static Rule configured(Environment env, Rule fallback) {
        String text = env == null ? null : env.getProperty("app.ratelimit." + fallback.name());
        return text == null || text.isBlank() ? fallback : parse(fallback.name(), text);
    }

    static Rule parse(String name, String text) {
        String t = text.trim().toLowerCase();
        int slash = t.indexOf('/');
        if (slash <= 0 || slash == t.length() - 1) {
            throw new IllegalArgumentException("app.ratelimit." + name + " must look like 10/1m, got: " + text);
        }
        int limit = Integer.parseInt(t.substring(0, slash).trim());
        String p = t.substring(slash + 1).trim();
        char unit = p.charAt(p.length() - 1);
        long amount = Long.parseLong(p.substring(0, p.length() - 1));
        Duration period = switch (unit) {
            case 's' -> Duration.ofSeconds(amount);
            case 'm' -> Duration.ofMinutes(amount);
            case 'h' -> Duration.ofHours(amount);
            default -> throw new IllegalArgumentException("app.ratelimit." + name + ": use s, m or h, got: " + text);
        };
        return new Rule(name, limit, period);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !enabled || request.getDispatcherType() != DispatcherType.REQUEST;
    }

    /** Which kind of request this is ("login", "api", ...), or null for none (static files, pages). */
    static String ruleName(String method, String path) {
        boolean post = "POST".equalsIgnoreCase(method);
        if (post && (path.equals("/login") || path.equals("/change-password") || path.equals("/login/verify"))) {
            return LOGIN.name();
        }
        if (post && path.equals("/login/verify/resend")) {
            return OTP_SEND.name();
        }
        if (!path.startsWith("/api/")) {
            return null;
        }
        if (post && (path.endsWith("/request-otp") || path.endsWith("/otp/send"))) {
            return OTP_SEND.name();
        }
        if (path.matches("/api/accounts/[^/]+/transfer")) {
            return TRANSFER.name();
        }
        if (path.startsWith("/api/accounts/recipient/")) {
            return RECIPIENT_LOOKUP.name();
        }
        if (post && path.equals("/api/customer/scam-check")) {
            return SCAM_CHECK.name();
        }
        if (post && path.equals("/api/customer/trust-circle/invite")) {
            return TRUST_INVITE.name();
        }
        if (post && path.startsWith("/api/customer/trust-circle/")) {
            // approve / decline / code, accept / decline / step down, cancel, threshold, remove ...
            return TRUST_DECISION.name();
        }
        if (post && path.equals("/api/customer/security/not-me")) {
            return SECURITY_REPORT.name();
        }
        if (path.equals("/api/session/heartbeat")) {
            return null; // every open tab polls this; it is already cheap
        }
        return API.name();
    }

    Rule ruleFor(String method, String path) {
        String name = ruleName(method, path);
        if (name == null) return null;
        return switch (name) {
            case "login" -> login;
            case "otp-send" -> otpSend;
            case "transfer" -> transfer;
            case "recipient-lookup" -> recipientLookup;
            case "security-report" -> securityReport;
            case "scam-check" -> scamCheck;
            case "trust-invite" -> trustInvite;
            case "trust-decision" -> trustDecision;
            default -> api;
        };
    }

    // Incident response (optional so existing constructors and tests stay the same).
    private com.epdcl.webdisplay.service.security.incident.SecurityEventCounter eventCounter;
    private com.epdcl.webdisplay.service.security.incident.EmergencyModeService emergency;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setIncidentResponse(com.epdcl.webdisplay.service.security.incident.SecurityEventCounter eventCounter,
                             com.epdcl.webdisplay.service.security.incident.EmergencyModeService emergency) {
        this.eventCounter = eventCounter;
        this.emergency = emergency;
    }

    /** Emergency Mode "Strict sign-in": half the normal sign-in allowance per IP (own counters). */
    Rule strictLogin() {
        return new Rule("login-strict", Math.max(1, login.limit() / 2), login.period());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        String path = request.getServletPath();
        Rule rule = ruleFor(request.getMethod(), path);
        if (rule == login && emergency != null && emergency.get().strictLogin()) {
            rule = strictLogin();
        }
        if (rule == null) {
            chain.doFilter(request, response);
            return;
        }

        String client = clientKey(request, rule);
        Decision decision = limiter.tryAcquire(rule, client);
        response.setHeader("RateLimit-Remaining", String.valueOf(decision.remaining()));
        if (decision.allowed()) {
            chain.doFilter(request, response);
            return;
        }

        logOnce(rule, client, path, decision);
        if (eventCounter != null) {
            eventCounter.record("RATE_LIMITED", client);
        }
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
        if (rule != login) {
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
    List<Rule> rules() {
        return List.of(login, otpSend, transfer, recipientLookup, securityReport, scamCheck, trustInvite, trustDecision, api);
    }
}
