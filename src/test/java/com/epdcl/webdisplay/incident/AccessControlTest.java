package com.epdcl.webdisplay.incident;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.controller.LoginControllerAccess;
import com.epdcl.webdisplay.entity.*;
import com.epdcl.webdisplay.filter.IpBlockFilter;
import com.epdcl.webdisplay.filter.SessionAuthenticationFilter;
import com.epdcl.webdisplay.repo.*;
import com.epdcl.webdisplay.service.impl.UserService;
import com.epdcl.webdisplay.service.security.SecuritySettingsService;
import com.epdcl.webdisplay.service.security.incident.AccessControlService;
import com.epdcl.webdisplay.service.security.login.LoginProtectionService;
import com.epdcl.webdisplay.testsupport.Fakes;

import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;

import java.time.*;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** Feature 3: sign out, block accounts, block IPs. */
class AccessControlTest {

    static final class MovingClock extends Clock {
        Instant now = Instant.parse("2026-11-30T06:00:00Z");
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return now; }
    }

    private final MovingClock clock = new MovingClock();
    private final Fakes.Table<User> users = new Fakes.Table<>();
    private final Fakes.Table<UserActiveSession> sessions = new Fakes.Table<>();
    private final Fakes.Table<BlockedIp> ips = new Fakes.Table<>();
    private final Fakes.Table<AuditLog> audit = new Fakes.Table<>();
    private final AuditService auditService;
    private final AccessControlService access;
    private final User admin, ravi, sita;

    AccessControlTest() {
        users.on("findByUsername", a -> users.all().stream().filter(u -> u.getUsername().equals(a[0])).findFirst())
             .on("findByBlockedUntilAfterOrderByBlockedUntilDesc", a -> users.all().stream()
                     .filter(u -> u.getBlockedUntil() != null && u.getBlockedUntil().isAfter((LocalDateTime) a[0])).toList());
        sessions.on("findByUserId", a -> sessions.all().stream().filter(s -> s.getUserId().equals(a[0])).findFirst())
                .on("deactivateForUser", a -> deactivate(s -> s.getUserId().equals(a[0])))
                .on("deactivateAllExcept", a -> deactivate(s -> !s.getUserId().equals(a[0])));
        ips.on("findByBlockedUntilAfterOrderByBlockedAtDesc", a -> ips.all().stream()
                .filter(b -> b.getBlockedUntil().isAfter((LocalDateTime) a[0])).toList());
        auditService = new AuditService(Fakes.repository(AuditLogRepository.class, audit),
                Fakes.repository(UserActiveSessionRepository.class, sessions));
        access = new AccessControlService(Fakes.repository(UserRepository.class, users),
                Fakes.repository(UserActiveSessionRepository.class, sessions),
                Fakes.repository(BlockedIpRepository.class, ips), auditService, clock);
        admin = user(1L, "admin1", Role.ADMIN);
        ravi = user(2L, "ravi", Role.CUSTOMER);
        sita = user(3L, "sita", Role.CUSTOMER);
    }

    private int deactivate(java.util.function.Predicate<UserActiveSession> which) {
        int n = 0;
        for (UserActiveSession s : sessions.all()) if (s.isActive() && which.test(s)) { s.setActive(false); n++; }
        return n;
    }

    private User user(Long id, String name, Role role) {
        User u = new User();
        u.setId(id);
        u.setUsername(name);
        u.setRole(role);
        u.setPassword("x");
        users.save(u);
        return u;
    }

    private HttpSession signedIn(User u) {
        HttpSession s = Fakes.session();
        s.setAttribute("loggedInUser", u);
        s.setAttribute("role", u.getRole().name());
        auditService.registerLogin(u, s, Fakes.request("POST", "/login", "198.51.100.1", s, Map.of(), Map.of()));
        return s;
    }

    private Fakes.Response hit(HttpSession s) throws Exception {
        Environment env = Fakes.stub(Environment.class, Map.of("acceptsProfiles", a -> false));
        SessionAuthenticationFilter f = new SessionAuthenticationFilter(Fakes.repository(UserRepository.class, users), auditService, env);
        Fakes.Response r = new Fakes.Response();
        User u = (User) s.getAttribute("loggedInUser");
        String page = u != null && u.getRole() == Role.ADMIN ? "/admin/dashboard" : "/customer/dashboard";
        f.doFilter(Fakes.request("GET", page, "198.51.100.1", s, Map.of(), Map.of()), r.proxy, (q, p) -> { });
        return r;
    }

    private static jakarta.servlet.http.HttpServletRequest req() {
        return Fakes.request("POST", "/api/admin/incident", "10.0.0.5", null, Map.of(), Map.of());
    }

    @Test
    void signOutUserEndsOnlyThatUsersSessionOnItsNextRequest() throws Exception {
        HttpSession r = signedIn(ravi), s = signedIn(sita);
        assertNull(hit(r).redirect, "signed in before");
        assertEquals(1, access.signOutUser("ravi", admin, req()));
        assertEquals("/login?expired=true", hit(r).redirect, "ravi is out");
        assertNull(hit(s).redirect, "sita is not affected");
        assertTrue(audit.all().stream().anyMatch(l -> "SESSIONS_REVOKED".equals(l.getAction())));
    }

    @Test
    void signOutEveryoneKeepsTheAdminSignedIn() throws Exception {
        HttpSession a = signedIn(admin), r = signedIn(ravi), s = signedIn(sita);
        assertEquals(2, access.signOutEveryone(admin, req()));
        assertEquals("/login?expired=true", hit(r).redirect);
        assertEquals("/login?expired=true", hit(s).redirect);
        assertNull(hit(a).redirect, "admin stays in");
    }

    @Test
    void blockedAccountIsSignedOutAndCannotSignInUntilTheBlockEnds() throws Exception {
        HttpSession r = signedIn(ravi);
        access.blockUser("ravi", 30, "Account takeover suspected", admin, req());
        assertEquals("/login?expired=true", hit(r).redirect, "kicked out at once");
        assertTrue(ravi.isBlockedAt(LocalDateTime.now(clock)));

        // Sign-in is refused BEFORE the password is checked.
        UserService userService = Fakes.stub(UserService.class, Map.of("authenticateUser", a -> {
            throw new AssertionError("password must not be checked for a blocked account");
        }));
        Fakes.Table<LoginThrottle> throttles = new Fakes.Table<>();
        LoginProtectionService protection = new LoginProtectionService(
                Fakes.repository(LoginThrottleRepository.class, throttles),
                new SecuritySettingsService(Fakes.repository(AppSettingRepository.class, new Fakes.Table<AppSetting>())),
                auditService, Fakes.repository(UserRepository.class, users));
        throttles.on("findById", a -> Optional.empty());
        HttpSession login = Fakes.session();
        login.setAttribute("csrfToken", "t");
        throttles.on("ensureExists", a -> { throttles.rows.putIfAbsent(a[0], new LoginThrottle((String) a[0])); return 1; })
                 .on("findForUpdate", a -> Optional.ofNullable(throttles.rows.get(a[0])));
        var controller = LoginControllerAccess.create(userService, auditService, protection).withAccessControl(access);
        assertEquals("redirect:/login?failed=true", controller.login("ravi", "right", "t", login));
        String blockedMessage = (String) login.getAttribute("loginError");

        // Exactly what someone typing a username that does not exist sees.
        HttpSession unknown = Fakes.session();
        unknown.setAttribute("csrfToken", "t");
        UserService noUser = Fakes.stub(UserService.class, Map.of("authenticateUser", a -> null));
        assertEquals("redirect:/login?failed=true",
                LoginControllerAccess.create(noUser, auditService, protection).withAccessControl(access)
                        .login("nobody-here", "x", "t", unknown));
        assertEquals("Invalid username or password.", blockedMessage);
        assertEquals(unknown.getAttribute("loginError"), blockedMessage, "a blocked account is indistinguishable");
        assertTrue(audit.all().stream().anyMatch(l -> "LOGIN_BLOCKED_BY_ADMIN".equals(l.getAction())),
                "the real reason is recorded internally");

        // Unblock lifts it.
        access.unblockUser("ravi", admin, req());
        assertNull(access.blockedAccount("ravi"));
        // A block also ends by itself.
        access.blockUser("ravi", 1, "Short block test", admin, req());
        clock.now = clock.now.plusSeconds(61);
        assertNull(access.blockedAccount("ravi"));
    }

    @Test
    void theSessionCheckItselfRefusesABlockedAccount() throws Exception {
        HttpSession r = signedIn(ravi);
        ravi.setBlockedUntil(LocalDateTime.now().plusMinutes(5)); // block set elsewhere, session row still active
        assertEquals("/login?expired=true", hit(r).redirect);
    }

    @Test
    void blockingRulesAreChecked() {
        assertThrows(IllegalArgumentException.class, () -> access.blockUser("admin1", 30, "Testing self", admin, req()), "not yourself");
        User other = user(9L, "admin2", Role.ADMIN);
        assertThrows(IllegalArgumentException.class, () -> access.blockUser("admin2", 30, "Testing admin", admin, req()), "not admins");
        assertThrows(IllegalArgumentException.class, () -> access.blockUser("ravi", 0, "Too short", admin, req()));
        assertThrows(IllegalArgumentException.class, () -> access.blockUser("ravi", 10081, "Too long", admin, req()));
        assertThrows(IllegalArgumentException.class, () -> access.blockUser("ravi", "ten", "Not a number", admin, req()));
        assertThrows(IllegalArgumentException.class, () -> access.blockUser("ravi", 30, "no", admin, req()), "reason needed");
        assertThrows(IllegalArgumentException.class, () -> access.blockUser("nobody", 30, "Unknown user", admin, req()));
        assertThrows(IllegalArgumentException.class, () -> access.unblockUser("sita", admin, req()), "not blocked");
        assertNotNull(other);
    }

    @Test
    void ipBlockRefusesEveryRequestFromThatIpUntilItEnds() throws Exception {
        access.blockIp("203.0.113.7", 60, "Password spraying", admin, req(), "10.0.0.5");
        IpBlockFilter filter = new IpBlockFilter(access, false);

        Fakes.Response blocked = new Fakes.Response();
        boolean[] passed = {false};
        filter.doFilter(Fakes.request("POST", "/api/accounts/1/transfer", "203.0.113.7", null, Map.of(), Map.of()),
                blocked.proxy, (q, p) -> passed[0] = true);
        assertFalse(passed[0]);
        assertEquals(403, blocked.status);
        assertTrue(blocked.body.toString().contains("\"errorCode\":\"IP_BLOCKED\""));

        Fakes.Response page = new Fakes.Response();
        filter.doFilter(Fakes.request("GET", "/login", "203.0.113.7", null, Map.of(), Map.of()), page.proxy, (q, p) -> { });
        assertEquals(403, page.status, "the login page is blocked too");

        Fakes.Response other = new Fakes.Response();
        filter.doFilter(Fakes.request("GET", "/login", "203.0.113.8", null, Map.of(), Map.of()), other.proxy, (q, p) -> passed[0] = true);
        assertTrue(passed[0], "other IPs are not affected");

        clock.now = clock.now.plus(Duration.ofMinutes(61));
        assertFalse(access.isIpBlocked("203.0.113.7"), "block ends by itself");
    }

    @Test
    void ipRulesAndCacheRefresh() {
        assertThrows(IllegalArgumentException.class, () -> access.blockIp("10.0.0.5", 60, "Own address", admin, req(), "10.0.0.5"),
                "cannot block your own IP");
        assertThrows(IllegalArgumentException.class, () -> access.blockIp("999.1.1.1", 60, "Bad address", admin, req(), "10.0.0.5"));
        assertThrows(IllegalArgumentException.class, () -> access.blockIp("not-an-ip", 60, "Bad address", admin, req(), "10.0.0.5"));
        access.blockIp("2001:DB8::1", 60, "IPv6 attacker", admin, req(), "10.0.0.5");
        assertTrue(access.isIpBlocked("2001:db8::1"));

        // A block made on another server reaches this one at the next refresh.
        BlockedIp elsewhere = new BlockedIp();
        elsewhere.setIpAddress("198.51.100.99");
        elsewhere.setReason("Made on server 2");
        elsewhere.setBlockedBy("admin1");
        elsewhere.setBlockedAt(LocalDateTime.now(clock));
        elsewhere.setBlockedUntil(LocalDateTime.now(clock).plusMinutes(5));
        ips.save(elsewhere);
        assertFalse(access.isIpBlocked("198.51.100.99"));
        access.refreshIpCache();
        assertTrue(access.isIpBlocked("198.51.100.99"));

        access.unblockIp("2001:db8::1", admin, req());
        assertFalse(access.isIpBlocked("2001:db8::1"));
        assertTrue(audit.all().stream().map(AuditLog::getAction).filter(Objects::nonNull)
                .anyMatch("IP_UNBLOCKED"::equals));
    }
}
