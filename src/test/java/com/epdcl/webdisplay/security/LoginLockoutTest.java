package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.controller.LoginControllerAccess;
import com.epdcl.webdisplay.entity.AppSetting;
import com.epdcl.webdisplay.entity.AuditLog;
import com.epdcl.webdisplay.entity.LoginThrottle;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.entity.UserActiveSession;
import com.epdcl.webdisplay.repo.AppSettingRepository;
import com.epdcl.webdisplay.repo.AuditLogRepository;
import com.epdcl.webdisplay.repo.LoginThrottleRepository;
import com.epdcl.webdisplay.repo.UserActiveSessionRepository;
import com.epdcl.webdisplay.repo.UserRepository;
import com.epdcl.webdisplay.service.impl.UserService;
import com.epdcl.webdisplay.service.security.SecuritySettingsService;
import com.epdcl.webdisplay.service.security.login.LoginLockoutPolicy;
import com.epdcl.webdisplay.service.security.login.LoginProtectionService;
import com.epdcl.webdisplay.testsupport.Fakes;

import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoginLockoutTest {

    private final LoginLockoutPolicy policy = new LoginLockoutPolicy(
            5, Duration.ofMinutes(15), Duration.ofMinutes(15), Duration.ofHours(24));
    private final LocalDateTime t0 = LocalDateTime.of(2026, 11, 26, 10, 0);

    // ------------------------------------------------------------------ policy

    @Test
    void fifthFailureLocksForFifteenMinutes() {
        LoginThrottle t = new LoginThrottle("ravi");
        for (int i = 1; i <= 4; i++) {
            assertFalse(policy.onFailure(t, t0.plusSeconds(i)), "failure " + i + " must not lock");
        }
        assertEquals(1, policy.attemptsLeft(t, t0.plusSeconds(5)));
        assertTrue(policy.onFailure(t, t0.plusSeconds(5)), "5th failure locks");
        assertTrue(policy.isLocked(t, t0.plusMinutes(14)));
        assertFalse(policy.isLocked(t, t0.plusMinutes(16)), "lock expires");
    }

    @Test
    void failuresSpreadOverMoreThanTheWindowDoNotLock() {
        LoginThrottle t = new LoginThrottle("ravi");
        for (int i = 0; i < 10; i++) {
            assertFalse(policy.onFailure(t, t0.plusMinutes(i * 16L)), "one typo every 16 minutes is normal use");
        }
    }

    @Test
    void repeatedLocksDoubleUpToOneDay() {
        assertEquals(Duration.ofMinutes(15), policy.lockDuration(1));
        assertEquals(Duration.ofMinutes(30), policy.lockDuration(2));
        assertEquals(Duration.ofMinutes(60), policy.lockDuration(3));
        assertEquals(Duration.ofHours(24), policy.lockDuration(20));

        LoginThrottle t = new LoginThrottle("ravi");
        for (int i = 0; i < 5; i++) policy.onFailure(t, t0);
        LocalDateTime afterFirst = t.getLockedUntil().plusSeconds(1);
        for (int i = 0; i < 5; i++) policy.onFailure(t, afterFirst);
        assertEquals(2, t.getLockCount());
        assertEquals(Duration.ofMinutes(30), Duration.between(afterFirst, t.getLockedUntil()),
                "second lock in a row lasts twice as long");
    }

    @Test
    void successResetsEverythingAndQuietDayForgetsEscalation() {
        LoginThrottle t = new LoginThrottle("ravi");
        for (int i = 0; i < 5; i++) policy.onFailure(t, t0);
        assertEquals(1, t.getLockCount());
        policy.onSuccess(t);
        assertEquals(0, t.getLockCount());
        assertFalse(policy.isLocked(t, t0));

        for (int i = 0; i < 5; i++) policy.onFailure(t, t0);
        LocalDateTime nextDay = t.getLockedUntil().plusHours(25);
        policy.onFailure(t, nextDay);
        assertEquals(0, t.getLockCount(), "escalation forgotten after a quiet day");
    }

    @Test
    void failuresDuringALockDoNotExtendOrCount() {
        LoginThrottle t = new LoginThrottle("ravi");
        for (int i = 0; i < 5; i++) policy.onFailure(t, t0);
        LocalDateTime until = t.getLockedUntil();
        assertFalse(policy.onFailure(t, t0.plusMinutes(1)));
        assertEquals(until, t.getLockedUntil());
        assertEquals(1, t.getLockCount());
    }

    // ------------------------------------------------------------------ service + controller

    private final Fakes.Table<LoginThrottle> throttles = new Fakes.Table<>();
    private final Fakes.Table<AuditLog> audit = new Fakes.Table<>();
    private final Fakes.Table<AppSetting> settingsRows = new Fakes.Table<>();
    private final Fakes.Table<User> users = new Fakes.Table<>();

    private LoginProtectionService service() {
        throttles.on("ensureExists", a -> {
            String key = (String) a[0];
            if (!throttles.rows.containsKey(key)) throttles.rows.put(key, new LoginThrottle(key));
            return 1;
        }).on("findForUpdate", a -> Optional.ofNullable(throttles.rows.get(a[0])))
          .on("findByLockedUntilAfterOrderByLockedUntilDesc", a -> throttles.all().stream()
                .filter(t -> t.getLockedUntil() != null && t.getLockedUntil().isAfter((LocalDateTime) a[0])).toList());
        users.on("findByUsername", a -> users.all().stream()
                .filter(u -> u.getUsername().equalsIgnoreCase((String) a[0])).findFirst());
        return new LoginProtectionService(
                Fakes.repository(LoginThrottleRepository.class, throttles),
                new SecuritySettingsService(Fakes.repository(AppSettingRepository.class, settingsRows)),
                auditService(),
                Fakes.repository(UserRepository.class, users));
    }

    private AuditService auditService() {
        Fakes.Table<UserActiveSession> sessions = new Fakes.Table<>();
        sessions.on("findByUserId", a -> sessions.all().stream()
                .filter(s -> s.getUserId().equals(a[0])).findFirst());
        return new AuditService(Fakes.repository(AuditLogRepository.class, audit),
                Fakes.repository(UserActiveSessionRepository.class, sessions));
    }

    @Test
    void serviceLocksKnownAndUnknownUsernamesAlikeAndAudits() {
        User ravi = new User();
        ravi.setUsername("Ravi");
        ravi.setRole(Role.CUSTOMER);
        users.save(ravi);
        LoginProtectionService svc = service();
        var req = Fakes.request("POST", "/login", "203.0.113.7", Fakes.session(), Map.of(), Map.of());

        for (String name : new String[]{"RAVI ", "ghost-user"}) {
            LoginProtectionService.Status s = null;
            for (int i = 0; i < 5; i++) s = svc.recordFailure(name, req);
            assertTrue(s.locked(), name + " locked");
            assertEquals(15, s.minutesRemaining());
            assertTrue(svc.check(name.trim().toLowerCase()).locked(), "lookup is case-insensitive");
        }
        long lockAudits = audit.all().stream().filter(a -> a.getAction().equals("LOGIN_LOCKED")).count();
        assertEquals(2, lockAudits);
        AuditLog known = audit.all().stream().filter(a -> a.getAction().equals("LOGIN_LOCKED")).findFirst().orElseThrow();
        assertEquals(ravi.getId(), known.getUserId(), "the real customer's Security Center will show it");
        assertEquals(2, svc.currentlyLocked().size(), "both appear in the admin list");
        assertTrue(svc.unlock("ghost-user"));
        assertFalse(svc.check("ghost-user").locked());
    }

    @Test
    void adminCanChangeTheNumberOfAttempts() {
        LoginProtectionService svc = service();
        new SecuritySettingsService(Fakes.repository(AppSettingRepository.class, settingsRows))
                .update(Map.of("loginMaxAttempts", "3"));
        var req = Fakes.request("POST", "/login", "1.1.1.1", Fakes.session(), Map.of(), Map.of());
        svc.recordFailure("x", req);
        svc.recordFailure("x", req);
        assertTrue(svc.recordFailure("x", req).locked(), "locked after 3 with the new setting");
    }

    @Test
    void whileLockedThePasswordIsNotEvenChecked() throws Exception {
        LoginProtectionService svc = service();
        AtomicInteger passwordChecks = new AtomicInteger();
        User real = new User();
        real.setId(42L);
        real.setUsername("ravi");
        real.setRole(Role.CUSTOMER);
        UserService userService = Fakes.stub(UserService.class, Map.of("authenticateUser", a -> {
            passwordChecks.incrementAndGet();
            return "right-password".equals(a[1]) ? real : null;
        }));
        var controller = LoginControllerAccess.create(userService, auditService(), svc);

        HttpSession session = Fakes.session();
        session.setAttribute("csrfToken", "t");
        for (int i = 0; i < 5; i++) {
            String target = controller.login("ravi", "guess" + i, "t", session);
            assertTrue(target.startsWith("redirect:/login"), target);
        }
        assertTrue(((String) session.getAttribute("loginError")).startsWith("Too many failed sign-in attempts"));
        assertEquals(5, passwordChecks.get());

        String target = controller.login("ravi", "right-password", "t", session);
        assertEquals("redirect:/login?locked=true", target, "even the right password is refused during the lock");
        assertEquals(5, passwordChecks.get(), "the password was not checked while locked");
        assertTrue(audit.all().stream().anyMatch(a -> a.getAction().equals("LOGIN_BLOCKED_LOCKED")
                && a.getUsername().equals("ravi")));
    }

    @Test
    void warningShowsWhenTwoOrFewerAttemptsRemain() throws Exception {
        LoginProtectionService svc = service();
        UserService userService = Fakes.stub(UserService.class, Map.of("authenticateUser", a -> null));
        var controller = LoginControllerAccess.create(userService, auditService(), svc);
        HttpSession session = Fakes.session();
        session.setAttribute("csrfToken", "t");
        controller.login("sita", "a", "t", session);
        assertEquals("Invalid username or password.", session.getAttribute("loginError"));
        controller.login("sita", "b", "t", session);
        controller.login("sita", "c", "t", session);
        assertEquals("Invalid username or password. 2 attempts left before sign-in is paused for this username.",
                session.getAttribute("loginError"));
    }

    @Test
    void successfulSignInResetsTheCounter() throws Exception {
        LoginProtectionService svc = service();
        User real = new User();
        real.setId(7L);
        real.setUsername("ravi");
        real.setRole(Role.CUSTOMER);
        UserService userService = Fakes.stub(UserService.class,
                Map.of("authenticateUser", a -> "ok".equals(a[1]) ? real : null));
        var controller = LoginControllerAccess.create(userService, auditService(), svc);
        HttpSession session = Fakes.session();
        session.setAttribute("csrfToken", "t");
        for (int i = 0; i < 4; i++) controller.login("ravi", "bad", "t", session);
        session.setAttribute("csrfToken", "t");
        assertEquals("redirect:/customer/dashboard", controller.login("ravi", "ok", "t", session));
        assertEquals(0, throttles.rows.get("ravi").getFailedCount());
        assertEquals(5, svc.check("ravi").attemptsLeft());
    }

    @Test
    void wrongCurrentPasswordOnChangePasswordCountsAndSignsOutAfterFive() {
        User ravi = new User();
        ravi.setUsername("ravi");
        ravi.setRole(Role.CUSTOMER);
        ravi.setPassword("{fake}secret");
        ravi.setMustChangePassword(true);
        users.save(ravi);
        LoginProtectionService svc = service();
        org.springframework.security.crypto.password.PasswordEncoder enc =
                new org.springframework.security.crypto.password.PasswordEncoder() {
                    public String encode(CharSequence raw) { return "{fake}" + raw; }
                    public boolean matches(CharSequence raw, String encoded) { return encoded.equals("{fake}" + raw); }
                };
        var controller = new com.epdcl.webdisplay.controller.ChangePasswordController(
                Fakes.repository(UserRepository.class, users), enc, auditService(), svc);
        java.util.Map<String, Object> model = new java.util.HashMap<>();
        org.springframework.ui.Model m = Fakes.stub(org.springframework.ui.Model.class,
                Map.of("addAttribute", a -> { model.put((String) a[0], a[1]); return null; }));

        HttpSession session = Fakes.session();
        session.setAttribute("loggedInUser", ravi);
        HttpSession[] fresh = {Fakes.session()};
        Map<String, java.util.function.Function<Object[], Object>> reqMethods = new java.util.HashMap<>();
        reqMethods.put("getRemoteAddr", a -> "203.0.113.5");
        reqMethods.put("getSession", a -> fresh[0]);
        var req = Fakes.stub(jakarta.servlet.http.HttpServletRequest.class, reqMethods);

        for (int i = 1; i <= 4; i++) {
            assertEquals("change-password", controller.changePassword("guess" + i, "NewPass123", "NewPass123", session, req, m));
        }
        assertEquals("Your current password is incorrect. 1 attempt left before you are signed out.", model.get("error"));
        String target = controller.changePassword("guess5", "NewPass123", "NewPass123", session, req, m);
        assertEquals("redirect:/login?locked=true", target, "5th wrong password signs the person out");
        assertTrue(((String) fresh[0].getAttribute("loginError")).startsWith("Too many failed sign-in attempts"));
        assertTrue(svc.check("ravi").locked(), "and the username is paused like after failed sign-ins");
        assertEquals(5, audit.all().stream().filter(a -> a.getAction().equals("PASSWORD_CONFIRM_FAILED")).count());
        assertEquals("{fake}secret", ravi.getPassword(), "password unchanged");
    }

    @Test
    void firstLoginPasswordChangeStillWorksAndResetsTheCounter() {
        User ravi = new User();
        ravi.setUsername("ravi");
        ravi.setRole(Role.CUSTOMER);
        ravi.setPassword("{fake}secret");
        ravi.setMustChangePassword(true);
        users.save(ravi);
        LoginProtectionService svc = service();
        org.springframework.security.crypto.password.PasswordEncoder enc =
                new org.springframework.security.crypto.password.PasswordEncoder() {
                    public String encode(CharSequence raw) { return "{fake}" + raw; }
                    public boolean matches(CharSequence raw, String encoded) { return encoded.equals("{fake}" + raw); }
                };
        var controller = new com.epdcl.webdisplay.controller.ChangePasswordController(
                Fakes.repository(UserRepository.class, users), enc, auditService(), svc);
        org.springframework.ui.Model m = Fakes.stub(org.springframework.ui.Model.class, Map.of());
        HttpSession session = Fakes.session();
        session.setAttribute("loggedInUser", ravi);
        var req = Fakes.request("POST", "/change-password", "10.0.0.1", session, Map.of(), Map.of());
        controller.changePassword("typo", "NewPass123", "NewPass123", session, req, m);
        assertEquals("redirect:/customer/dashboard",
                controller.changePassword("secret", "NewPass123", "NewPass123", session, req, m));
        assertEquals(5, svc.check("ravi").attemptsLeft(), "counter reset after the successful change");
        assertTrue(audit.all().stream().anyMatch(a -> a.getAction().equals("PASSWORD_CHANGED")));
    }
}
