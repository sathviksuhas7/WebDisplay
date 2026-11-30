package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.controller.LoginControllerAccess;
import com.epdcl.webdisplay.entity.AppSetting;
import com.epdcl.webdisplay.entity.AuditLog;
import com.epdcl.webdisplay.entity.LoginThrottle;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.entity.UserActiveSession;
import com.epdcl.webdisplay.filter.SessionAuthenticationFilter;
import com.epdcl.webdisplay.repo.AppSettingRepository;
import com.epdcl.webdisplay.repo.AuditLogRepository;
import com.epdcl.webdisplay.repo.LoginThrottleRepository;
import com.epdcl.webdisplay.repo.UserActiveSessionRepository;
import com.epdcl.webdisplay.repo.UserRepository;
import com.epdcl.webdisplay.service.impl.UserService;
import com.epdcl.webdisplay.service.security.SecuritySettingsService;
import com.epdcl.webdisplay.service.security.login.LoginProtectionService;
import com.epdcl.webdisplay.testsupport.Fakes;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * With Chrome DevTools open, Chrome itself requests
 * /.well-known/appspecific/com.chrome.devtools.json. That request used to end the
 * anonymous session holding the login form's CSRF token, so every login then
 * failed with "Your login page has expired. Please refresh and try again."
 */
class DevToolsLoginTest {

    private final Fakes.Table<User> users = new Fakes.Table<>();
    private final Fakes.Table<AuditLog> audit = new Fakes.Table<>();
    private final Fakes.Table<UserActiveSession> sessions = new Fakes.Table<>();

    private AuditService auditService() {
        sessions.on("findByUserId", a -> sessions.all().stream().filter(s -> s.getUserId().equals(a[0])).findFirst());
        return new AuditService(Fakes.repository(AuditLogRepository.class, audit),
                Fakes.repository(UserActiveSessionRepository.class, sessions));
    }

    private SessionAuthenticationFilter filter() {
        Environment env = Fakes.stub(Environment.class, Map.of("acceptsProfiles", a -> false));
        return new SessionAuthenticationFilter(Fakes.repository(UserRepository.class, users), auditService(), env);
    }

    @Test
    void devToolsRequestNoLongerBreaksTheLoginForm() throws Exception {
        HttpSession session = Fakes.session();
        session.setAttribute("csrfToken", "token-on-the-login-form");
        AtomicInteger passedOn = new AtomicInteger();
        FilterChain chain = (req, res) -> passedOn.incrementAndGet();

        // Chrome DevTools' own request while the login page is open.
        Fakes.Response devtools = new Fakes.Response();
        filter().doFilter(Fakes.request("GET", "/.well-known/appspecific/com.chrome.devtools.json", "127.0.0.1",
                session, Map.of(), Map.of()), devtools.proxy, chain);
        assertEquals(1, passedOn.get(), "answered as a normal public 'not found', no login redirect");
        assertNull(devtools.redirect);
        assertEquals("token-on-the-login-form", session.getAttribute("csrfToken"), "login form token kept");

        // Any other protected address requested without login: redirect, but keep the anonymous session.
        Fakes.Response other = new Fakes.Response();
        filter().doFilter(Fakes.request("GET", "/customer/dashboard", "127.0.0.1", session, Map.of(), Map.of()),
                other.proxy, chain);
        assertEquals("/login?expired=true", other.redirect);
        assertEquals("token-on-the-login-form", session.getAttribute("csrfToken"), "still kept");

        // Now the person presses Login: the token still matches, so the login really runs.
        User ravi = new User();
        ravi.setId(7L);
        ravi.setUsername("ravi");
        ravi.setRole(Role.CUSTOMER);
        UserService userService = Fakes.stub(UserService.class, Map.of("authenticateUser", a -> "right".equals(a[1]) ? ravi : null));
        Fakes.Table<LoginThrottle> throttles = new Fakes.Table<>();
        throttles.on("ensureExists", a -> { throttles.rows.putIfAbsent(a[0], new LoginThrottle((String) a[0])); return 1; })
                .on("findForUpdate", a -> Optional.ofNullable(throttles.rows.get(a[0])));
        users.on("findByUsername", a -> Optional.empty());
        LoginProtectionService protection = new LoginProtectionService(
                Fakes.repository(LoginThrottleRepository.class, throttles),
                new SecuritySettingsService(Fakes.repository(AppSettingRepository.class, new Fakes.Table<AppSetting>())),
                auditService(), Fakes.repository(UserRepository.class, users));
        var login = LoginControllerAccess.create(userService, auditService(), protection);

        assertEquals("redirect:/login?failed=true", login.login("ravi", "wrong", "token-on-the-login-form", session),
                "wrong password gives the normal message, not 'login page has expired'");
        assertEquals("Invalid username or password.", session.getAttribute("loginError"));
        assertEquals("redirect:/customer/dashboard", login.login("ravi", "right", "token-on-the-login-form", session),
                "right password signs in");
    }

    @Test
    void aSignedInSessionThatIsNoLongerValidIsStillEnded() throws Exception {
        HttpSession session = Fakes.session();
        User u = new User();
        u.setId(9L);
        u.setUsername("old");
        u.setRole(Role.CUSTOMER);
        session.setAttribute("loggedInUser", u);
        session.setAttribute("role", "CUSTOMER");
        Fakes.Response r = new Fakes.Response();
        filter().doFilter(Fakes.request("GET", "/customer/dashboard", "127.0.0.1", session, Map.of(), Map.of()),
                r.proxy, (req, res) -> { });
        assertEquals("/login?expired=true", r.redirect);
        assertNull(session.getAttribute("loggedInUser"), "replaced / stale signed-in session is ended as before");
        assertTrue(true);
    }

    @Test
    void otherWellKnownPathsStayProtectedButDoNotBreakTheLoginForm() throws Exception {
        HttpSession session = Fakes.session();
        session.setAttribute("csrfToken", "token-on-the-login-form");
        Fakes.Response r = new Fakes.Response();
        boolean[] reachedApp = {false};
        filter().doFilter(Fakes.request("GET", "/.well-known/security.txt", "127.0.0.1", session, Map.of(), Map.of()),
                r.proxy, (req, res) -> reachedApp[0] = true);
        assertFalse(reachedApp[0], "only the exact DevTools path is public");
        assertEquals("/login?expired=true", r.redirect);
        assertEquals("token-on-the-login-form", session.getAttribute("csrfToken"),
                "an anonymous login session is still not destroyed");
    }
}
