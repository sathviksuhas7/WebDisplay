package com.epdcl.webdisplay.service.security.login;

import com.epdcl.webdisplay.entity.Customer;
import com.epdcl.webdisplay.entity.Employee;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.TrustedDevice;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.repo.CustomerRepository;
import com.epdcl.webdisplay.repo.EmployeeRepository;
import com.epdcl.webdisplay.repo.TrustedDeviceRepository;
import com.epdcl.webdisplay.service.impl.OtpDeliveryService;
import com.epdcl.webdisplay.service.impl.OtpPurpose;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Second sign-in step: a one-time code after the correct password.
 *
 * Staff (admin, manager, employee, helpdesk) get a code on every sign-in.
 * Customers get one on a device they have not chosen to remember.
 *
 * While the code is pending, the session holds ONLY a {@link Pending} record:
 * no loggedInUser and no active-session entry, so nothing in the app is
 * reachable until the code is verified.
 */
@Service
public class LoginOtpService {

    private static final Logger log = LoggerFactory.getLogger("LOGIN_SECURITY");

    public static final String PENDING_KEY = "pendingLoginOtp";
    public static final String DEVICE_COOKIE = "WD_DEVICE";

    static final int CODE_MINUTES = 5;
    static final int MAX_ATTEMPTS = 5;
    static final int RESEND_GAP_SECONDS = 60;
    static final int MAX_SENDS = 5;
    static final int PENDING_MAX_MINUTES = 15;
    /** At most this many sign-in codes per user per minute, first code and resends together. */
    static final int SENDS_PER_MINUTE = 3;

    /** Thrown when a user asked for too many sign-in codes in the last minute. */
    public static final class TooManyCodes extends RuntimeException {
        public TooManyCodes() { super("Too many sign-in codes requested."); }
    }

    private final java.util.concurrent.ConcurrentHashMap<Long, java.util.ArrayDeque<Instant>> recentSends =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static final SecureRandom RANDOM = new SecureRandom();

    private final CustomerRepository customers;
    private final EmployeeRepository employees;
    private final TrustedDeviceRepository devices;
    private final OtpDeliveryService delivery;
    private final PasswordEncoder passwordEncoder;
    private final boolean enabled;
    private final int rememberDays;

    public LoginOtpService(CustomerRepository customers,
                           EmployeeRepository employees,
                           TrustedDeviceRepository devices,
                           OtpDeliveryService delivery,
                           PasswordEncoder passwordEncoder,
                           @Value("${app.login-otp.enabled:true}") boolean enabled,
                           @Value("${app.login-otp.remember-days:90}") int rememberDays) {
        this.customers = customers;
        this.employees = employees;
        this.devices = devices;
        this.delivery = delivery;
        this.passwordEncoder = passwordEncoder;
        this.enabled = enabled;
        this.rememberDays = Math.max(1, rememberDays);
    }

    /** What the session remembers between the password step and the code step. */
    public static final class Pending implements Serializable {
        private static final long serialVersionUID = 1L;
        final Long userId;
        final String username;
        final boolean customer;
        final Instant startedAt;
        final String sentTo;
        String codeHash;
        Instant codeExpiresAt;
        Instant lastSentAt;
        int sends;
        int attempts;

        Pending(Long userId, String username, boolean customer, String sentTo) {
            this.userId = userId;
            this.username = username;
            this.customer = customer;
            this.startedAt = Instant.now();
            this.sentTo = sentTo;
        }

        public Long userId() { return userId; }
        public String username() { return username; }
        public boolean isCustomer() { return customer; }
        public String sentTo() { return sentTo; }
        public int attemptsLeft() { return Math.max(0, MAX_ATTEMPTS - attempts); }
    }

    public enum Verify { OK, WRONG, EXPIRED, TOO_MANY_ATTEMPTS, NO_PENDING }

    public enum Resend { SENT, TOO_SOON, LIMIT_REACHED, NO_PENDING }

    public boolean isEnabled() {
        return enabled;
    }

    /** Does this sign-in need a one-time code? */
    @Transactional
    public boolean required(User user, HttpServletRequest request) {
        if (!enabled || user == null) {
            return false;
        }
        if (user.getRole() != Role.CUSTOMER) {
            return true; // staff: every sign-in
        }
        return !isRememberedDevice(user, request);
    }

    /** Where the code goes: a valid mobile number, else the e-mail on file (same rule as transfer codes). */
    public String destinationFor(User user) {
        String phone = null;
        if (user.getRole() == Role.CUSTOMER) {
            phone = customers.findByUserId(user.getId()).map(Customer::getPhone).orElse(null);
        } else {
            phone = employees.findByUserId(user.getId()).map(Employee::getPhone).orElse(null);
        }
        String mobile = normalMobile(phone);
        if (mobile != null) {
            return mobile;
        }
        String email = user.getEmail();
        return email == null || email.isBlank() ? null : email.trim();
    }

    /** Starts the code step and sends the first code. Returns null if there is nowhere to send it. */
    public Pending start(User user, HttpSession session) {
        String destination = destinationFor(user);
        if (destination == null) {
            return null;
        }
        if (!takeSendSlot(user.getId())) {
            throw new TooManyCodes();
        }
        Pending p = new Pending(user.getId(), user.getUsername(), user.getRole() == Role.CUSTOMER, mask(destination));
        sendNewCode(p, destination);
        session.setAttribute(PENDING_KEY, p);
        log.info("LOGIN_OTP_SENT userId={} sentTo={}", user.getId(), p.sentTo);
        return p;
    }

    public Pending pending(HttpSession session) {
        if (session == null) {
            return null;
        }
        Object o = session.getAttribute(PENDING_KEY);
        if (!(o instanceof Pending p)) {
            return null;
        }
        if (Instant.now().isAfter(p.startedAt.plus(Duration.ofMinutes(PENDING_MAX_MINUTES)))) {
            session.removeAttribute(PENDING_KEY);
            return null;
        }
        return p;
    }

    public void cancel(HttpSession session) {
        if (session != null) {
            session.removeAttribute(PENDING_KEY);
        }
    }

    public Resend resend(HttpSession session, User user) {
        Pending p = pending(session);
        if (p == null || user == null || !p.userId.equals(user.getId())) {
            return Resend.NO_PENDING;
        }
        if (p.sends >= MAX_SENDS) {
            return Resend.LIMIT_REACHED;
        }
        if (p.lastSentAt != null && Instant.now().isBefore(p.lastSentAt.plusSeconds(RESEND_GAP_SECONDS))) {
            return Resend.TOO_SOON;
        }
        String destination = destinationFor(user);
        if (destination == null) {
            return Resend.NO_PENDING;
        }
        if (!takeSendSlot(user.getId())) {
            return Resend.TOO_SOON;
        }
        sendNewCode(p, destination);
        p.attempts = 0;
        session.setAttribute(PENDING_KEY, p); // re-store so the change is kept
        log.info("LOGIN_OTP_RESENT userId={} sends={}", p.userId, p.sends);
        return Resend.SENT;
    }

    public long secondsUntilResend(Pending p) {
        if (p == null || p.lastSentAt == null) {
            return 0;
        }
        long s = Duration.between(Instant.now(), p.lastSentAt.plusSeconds(RESEND_GAP_SECONDS)).getSeconds();
        return Math.max(0, s);
    }

    /** Checks the code. On OK or TOO_MANY_ATTEMPTS the pending step is removed. */
    public Verify verify(HttpSession session, String code) {
        Pending p = pending(session);
        if (p == null || p.codeHash == null) {
            return Verify.NO_PENDING;
        }
        if (p.attempts >= MAX_ATTEMPTS) {
            cancel(session);
            return Verify.TOO_MANY_ATTEMPTS;
        }
        if (Instant.now().isAfter(p.codeExpiresAt)) {
            return Verify.EXPIRED;
        }
        String clean = code == null ? "" : code.replaceAll("\\s", "");
        if (clean.matches("\\d{6}") && passwordEncoder.matches(clean, p.codeHash)) {
            p.codeHash = null; // one use only
            cancel(session);
            return Verify.OK;
        }
        p.attempts++;
        if (p.attempts >= MAX_ATTEMPTS) {
            cancel(session);
            return Verify.TOO_MANY_ATTEMPTS;
        }
        session.setAttribute(PENDING_KEY, p);
        return Verify.WRONG;
    }

    // ------------------------------------------------------------------ remembered devices

    @Transactional
    public boolean isRememberedDevice(User user, HttpServletRequest request) {
        String token = cookieValue(request);
        if (token == null) {
            return false;
        }
        TrustedDevice d = devices.findByTokenHash(sha256(token)).orElse(null);
        if (d == null || !d.getUserId().equals(user.getId()) || d.getExpiresAt().isBefore(LocalDateTime.now())) {
            return false;
        }
        d.setLastUsedAt(LocalDateTime.now());
        devices.save(d);
        return true;
    }

    @Transactional
    public void rememberDevice(User user, HttpServletRequest request, HttpServletResponse response) {
        devices.deleteExpired(LocalDateTime.now());
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        TrustedDevice d = new TrustedDevice();
        d.setUserId(user.getId());
        d.setTokenHash(sha256(token));
        d.setLabel(deviceLabel(request.getHeader("User-Agent")));
        LocalDateTime now = LocalDateTime.now();
        d.setCreatedAt(now);
        d.setLastUsedAt(now);
        d.setExpiresAt(now.plusDays(rememberDays));
        devices.save(d);

        ResponseCookie cookie = ResponseCookie.from(DEVICE_COOKIE, token)
                .httpOnly(true)
                .secure(request.isSecure())
                .sameSite("Lax")
                .path(contextPathOrRoot(request))
                .maxAge(Duration.ofDays(rememberDays))
                .build();
        response.addHeader("Set-Cookie", cookie.toString());
        log.info("LOGIN_DEVICE_REMEMBERED userId={} days={}", user.getId(), rememberDays);
    }

    @Transactional(readOnly = true)
    public long rememberedDeviceCount(Long userId) {
        return devices.countActive(userId, LocalDateTime.now());
    }

    @Transactional
    public int forgetAllDevices(Long userId) {
        int n = devices.deleteAllForUser(userId);
        log.info("LOGIN_DEVICES_FORGOTTEN userId={} count={}", userId, n);
        return n;
    }

    // ------------------------------------------------------------------ helpers

    /** Sliding one-minute window per user; true if another code may be sent now. */
    boolean takeSendSlot(Long userId) {
        Instant now = Instant.now();
        Instant cutoff = now.minusSeconds(60);
        boolean[] allowed = {false};
        recentSends.compute(userId, (id, q) -> {
            java.util.ArrayDeque<Instant> d = q == null ? new java.util.ArrayDeque<>() : q;
            while (!d.isEmpty() && d.peekFirst().isBefore(cutoff)) d.pollFirst();
            if (d.size() < SENDS_PER_MINUTE) {
                d.addLast(now);
                allowed[0] = true;
            }
            return d;
        });
        return allowed[0];
    }

    private void sendNewCode(Pending p, String destination) {
        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        p.codeHash = passwordEncoder.encode(code);
        p.codeExpiresAt = Instant.now().plus(Duration.ofMinutes(CODE_MINUTES));
        p.lastSentAt = Instant.now();
        p.sends++;
        delivery.deliverOtp(destination, code, OtpPurpose.LOGIN);
    }

    private static String cookieValue(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie c : cookies) {
            if (DEVICE_COOKIE.equals(c.getName()) && c.getValue() != null && !c.getValue().isBlank()) {
                return c.getValue();
            }
        }
        return null;
    }

    private static String contextPathOrRoot(HttpServletRequest request) {
        String cp = request.getContextPath();
        return cp == null || cp.isEmpty() ? "/" : cp;
    }

    /** 10-digit Indian mobile starting 6-9, allowing +91 / 0 / spaces / hyphens. */
    static String normalMobile(String phone) {
        if (phone == null) {
            return null;
        }
        String digits = phone.replaceAll("[\\s\\-()]", "");
        if (digits.startsWith("+91")) {
            digits = digits.substring(3);
        } else if (digits.length() == 11 && digits.startsWith("0")) {
            digits = digits.substring(1);
        }
        return digits.matches("[6-9]\\d{9}") ? digits : null;
    }

    static String mask(String destination) {
        if (destination.contains("@")) {
            int at = destination.indexOf('@');
            String name = destination.substring(0, at);
            return (name.length() <= 2 ? name : name.substring(0, 2)) + "***" + destination.substring(at);
        }
        return destination.length() <= 4 ? "******"
                : destination.substring(0, 2) + "******" + destination.substring(destination.length() - 2);
    }

    static String deviceLabel(String ua) {
        if (ua == null) {
            return "Unknown browser";
        }
        String browser = ua.contains("Edg/") ? "Edge" : ua.contains("Chrome/") ? "Chrome"
                : ua.contains("Firefox/") ? "Firefox" : ua.contains("Safari/") ? "Safari" : "Browser";
        String os = ua.contains("Mac OS X") ? "Mac" : ua.contains("Windows") ? "Windows"
                : ua.contains("Android") ? "Android" : ua.contains("iPhone") || ua.contains("iPad") ? "iOS"
                : ua.contains("Linux") ? "Linux" : "";
        return os.isEmpty() ? browser : browser + " on " + os;
    }

    static String sha256(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
