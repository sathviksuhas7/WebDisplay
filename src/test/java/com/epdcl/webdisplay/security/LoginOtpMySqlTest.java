package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.entity.Customer;
import com.epdcl.webdisplay.entity.Employee;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.repo.CustomerRepository;
import com.epdcl.webdisplay.repo.EmployeeRepository;
import com.epdcl.webdisplay.repo.UserRepository;
import com.epdcl.webdisplay.service.impl.OtpDeliveryService;
import com.epdcl.webdisplay.service.impl.OtpPurpose;
import com.epdcl.webdisplay.service.security.login.LoginOtpService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Sign-in code, remembered devices, "signed in elsewhere" message and security headers. MySQL (_test) only. */
@SpringBootTest(properties = {
        "app.document.upload-dir=${java.io.tmpdir}/webdisplay-test/id-documents",
        "app.document.quarantine.dir=${java.io.tmpdir}/webdisplay-test/quarantine",
        "app.document.encryption.key-file=${java.io.tmpdir}/webdisplay-test/keys/document.key",
        "app.backup.monitor=false",
        "app.alerts.enabled=false",
        "app.scheduler.enabled=false",
        "app.ratelimit.enabled=false"
})
@AutoConfigureMockMvc
class LoginOtpMySqlTest {

    static final Map<String, String> CODES = new ConcurrentHashMap<>();
    static final AtomicLong SEQ = new AtomicLong(System.currentTimeMillis() % 1_000_000);
    static final String PW = "Test@12345";

    @TestConfiguration
    static class CaptureCodes {
        @Bean
        @Primary
        OtpDeliveryService capturingOtpDelivery() {
            return (destination, otp, purpose) -> {
                if (purpose == OtpPurpose.LOGIN) CODES.put(destination, otp);
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired CustomerRepository customers;
    @Autowired EmployeeRepository employees;
    @Autowired PasswordEncoder encoder;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.epdcl.webdisplay.controller.ChangePasswordController changePassword;
    @Autowired LoginOtpService loginOtp;

    record Person(User user, String phone) { }

    /** As on the real server (DispatcherServlet mapped to "/"): servletPath = request path. */
    static final org.springframework.test.web.servlet.request.RequestPostProcessor SP = r -> {
        r.setServletPath(r.getRequestURI());
        return r;
    };

    private Person customer() {
        long n = SEQ.incrementAndGet();
        User u = new User();
        u.setUsername("lo" + n);
        u.setEmail("lo" + n + "@example.test");
        u.setPassword(encoder.encode(PW));
        u.setRole(Role.CUSTOMER);
        u = users.save(u);
        Customer c = new Customer();
        c.setUser(u);
        c.setCustomerName("Login" + n + " Person");
        String phone = "7" + String.format("%09d", n % 1_000_000_000L);
        c.setPhone(phone);
        customers.save(c);
        return new Person(u, phone);
    }

    private Person staff(Role role, String phone) {
        long n = SEQ.incrementAndGet();
        User u = new User();
        u.setUsername("lo" + n);
        u.setEmail("lo" + n + "@example.test");
        u.setPassword(encoder.encode(PW));
        u.setRole(role);
        u = users.save(u);
        Employee e = new Employee();
        e.setUser(u);
        e.setEmployeeName("Staff" + n);
        e.setPhone(phone);
        employees.save(e);
        return new Person(u, phone);
    }

    private static MockHttpSession fresh() {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("csrfToken", "t-" + SEQ.incrementAndGet());
        return s;
    }

    private MvcResult password(MockHttpSession s, User u, Cookie... cookies) throws Exception {
        var req = post("/login").with(SP).session(s)
                .param("username", u.getUsername()).param("password", PW)
                .param("csrfToken", (String) s.getAttribute("csrfToken"));
        if (cookies.length > 0) req = req.cookie(cookies);
        return mvc.perform(req).andReturn();
    }

    private MvcResult code(MockHttpSession s, String code, boolean remember) throws Exception {
        var req = post("/login/verify").with(SP).session(s).param("code", code)
                .param("csrfToken", (String) s.getAttribute("csrfToken"));
        if (remember) req = req.param("rememberDevice", "1");
        return mvc.perform(req).andReturn();
    }

    private static String wrong(String right) {
        return right.equals("000000") ? "111111" : "000000";
    }

    // ---------------------------------------------------------------- staff

    @Test
    void t01_staff_passwordAlone_doesNotSignIn_codeDoes_andSessionIdChanges() throws Exception {
        Person p = staff(Role.EMPLOYEE, "9" + String.format("%09d", SEQ.incrementAndGet()));
        MockHttpSession s = fresh();

        MvcResult r = password(s, p.user());
        assertEquals("/login/verify", r.getResponse().getRedirectedUrl());
        assertNull(s.getAttribute("loggedInUser"), "no signed-in user before the code");
        assertNotNull(s.getAttribute(LoginOtpService.PENDING_KEY));
        assertEquals("/login?expired=true",
                mvc.perform(get("/employee/dashboard").with(SP).session(s)).andReturn().getResponse().getRedirectedUrl(),
                "dashboard not reachable before the code");
        assertEquals(401, mvc.perform(get("/api/session/heartbeat").with(SP).session(s)).andReturn().getResponse().getStatus());

        String idBefore = s.getId();
        MvcResult ok = code(s, CODES.get(p.phone()), false);
        assertEquals("/employee/dashboard", ok.getResponse().getRedirectedUrl());
        assertNotEquals(idBefore, s.getId(), "session id rotated after the code");
        assertEquals(p.user().getId(), ((User) s.getAttribute("loggedInUser")).getId());
        assertNull(s.getAttribute(LoginOtpService.PENDING_KEY));
        assertEquals(200, mvc.perform(get("/api/session/heartbeat").with(SP).session(s)).andReturn().getResponse().getStatus());
    }

    @Test
    void t02_staff_fiveWrongCodes_cancelSignIn_andRightCodeAfterwardsIsUseless() throws Exception {
        Person p = staff(Role.HELPDESK, "9" + String.format("%09d", SEQ.incrementAndGet()));
        MockHttpSession s = fresh();
        password(s, p.user());
        String right = CODES.get(p.phone());
        for (int i = 1; i <= 4; i++) {
            MvcResult r = code(s, wrong(right), false);
            assertEquals("/login/verify", r.getResponse().getRedirectedUrl());
            assertTrue(String.valueOf(s.getAttribute("otpError")).contains((5 - i) + " attempt"), "attempts left shown");
            s.removeAttribute("otpError");
        }
        MvcResult fifth = code(s, wrong(right), false);
        assertEquals("/login?failed=true", fifth.getResponse().getRedirectedUrl());
        assertNull(s.getAttribute(LoginOtpService.PENDING_KEY));
        MvcResult late = code(s, right, false);
        assertEquals("/login?failed=true", late.getResponse().getRedirectedUrl());
        assertNull(s.getAttribute("loggedInUser"));
    }

    @Test
    void t03_staff_withARememberedDeviceCookie_stillGetsACode() throws Exception {
        Person c = customer();
        MockHttpSession s1 = fresh();
        password(s1, c.user());
        Cookie device = mvc.perform(post("/login/verify").with(SP).session(s1).param("code", CODES.get(c.phone()))
                .param("csrfToken", (String) s1.getAttribute("csrfToken")).param("rememberDevice", "1"))
                .andReturn().getResponse().getCookie(LoginOtpService.DEVICE_COOKIE);
        assertNotNull(device);

        Person admin = staff(Role.ADMIN, "9" + String.format("%09d", SEQ.incrementAndGet()));
        MockHttpSession s2 = fresh();
        assertEquals("/login/verify", password(s2, admin.user(), device).getResponse().getRedirectedUrl());
    }

    @Test
    void t04_wrongCsrfOnTheCodeStep_doesNotSignIn() throws Exception {
        Person p = staff(Role.EMPLOYEE, "9" + String.format("%09d", SEQ.incrementAndGet()));
        MockHttpSession s = fresh();
        password(s, p.user());
        MvcResult r = mvc.perform(post("/login/verify").with(SP).session(s).param("code", CODES.get(p.phone()))
                .param("csrfToken", "forged")).andReturn();
        assertEquals("/login/verify", r.getResponse().getRedirectedUrl());
        assertNull(s.getAttribute("loggedInUser"));
    }

    @Test
    void t05_resendTooSoon_isRefused_andTheFirstCodeStillWorks() throws Exception {
        Person p = staff(Role.BANK_MANAGER, "9" + String.format("%09d", SEQ.incrementAndGet()));
        MockHttpSession s = fresh();
        password(s, p.user());
        String first = CODES.get(p.phone());
        mvc.perform(post("/login/verify/resend").with(SP).session(s).param("csrfToken", (String) s.getAttribute("csrfToken")));
        assertTrue(String.valueOf(s.getAttribute("otpError")).contains("wait"));
        assertEquals(first, CODES.get(p.phone()), "no new code was sent");
        assertEquals("/bank-manager/dashboard", code(s, first, false).getResponse().getRedirectedUrl());
    }

    @Test
    void t06_noPhoneButEmail_codeGoesToEmail_noPhoneNoEmail_signInStopsWithAClearMessage() throws Exception {
        Person p = staff(Role.EMPLOYEE, "12345");          // invalid mobile -> e-mail
        MockHttpSession s = fresh();
        assertEquals("/login/verify", password(s, p.user()).getResponse().getRedirectedUrl());
        assertNotNull(CODES.get(p.user().getEmail()));

        Person q = staff(Role.EMPLOYEE, null);
        jdbc.update("UPDATE users SET email = NULL WHERE id = ?", q.user().getId());
        MockHttpSession s2 = fresh();
        assertEquals("/login?failed=true", password(s2, q.user()).getResponse().getRedirectedUrl());
        assertTrue(String.valueOf(s2.getAttribute("loginError")).contains("mobile number or e-mail"));
        assertNull(s2.getAttribute("loggedInUser"));
    }

    // ---------------------------------------------------------------- customers and devices

    @Test
    void t07_customer_newDevice_code_remember_thenNoCode_forgetAll_thenCodeAgain() throws Exception {
        Person c = customer();
        MockHttpSession s1 = fresh();
        assertEquals("/login/verify", password(s1, c.user()).getResponse().getRedirectedUrl());
        MvcResult ok = code(s1, CODES.get(c.phone()), true);
        assertEquals("/customer/dashboard", ok.getResponse().getRedirectedUrl());
        Cookie device = ok.getResponse().getCookie(LoginOtpService.DEVICE_COOKIE);
        assertNotNull(device, "device cookie set");
        assertTrue(device.isHttpOnly());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM trusted_devices WHERE user_id = ?",
                Integer.class, c.user().getId()));
        String stored = jdbc.queryForObject("SELECT token_hash FROM trusted_devices WHERE user_id = ?",
                String.class, c.user().getId());
        assertNotEquals(device.getValue(), stored, "only a hash is stored");

        MockHttpSession s2 = fresh();
        assertEquals("/customer/dashboard", password(s2, c.user(), device).getResponse().getRedirectedUrl(),
                "remembered device: straight in");

        MvcResult forget = mvc.perform(post("/api/customer/devices/forget-all").with(SP).session(s2)
                .header("X-CSRF-TOKEN", (String) s2.getAttribute("csrfToken"))).andReturn();
        assertEquals(200, forget.getResponse().getStatus());
        MockHttpSession s3 = fresh();
        assertEquals("/login/verify", password(s3, c.user(), device).getResponse().getRedirectedUrl(),
                "after Forget all, a code is needed again");
    }

    @Test
    void t08_customer_deviceCookieOfAnotherCustomer_doesNotSkipTheCode() throws Exception {
        Person a = customer();
        MockHttpSession s1 = fresh();
        password(s1, a.user());
        Cookie aDevice = code(s1, CODES.get(a.phone()), true).getResponse().getCookie(LoginOtpService.DEVICE_COOKIE);
        Person b = customer();
        MockHttpSession s2 = fresh();
        assertEquals("/login/verify", password(s2, b.user(), aDevice).getResponse().getRedirectedUrl());
    }

    @Test
    void t09_customer_withoutTicking_doesNotRememberTheDevice() throws Exception {
        Person c = customer();
        MockHttpSession s = fresh();
        password(s, c.user());
        MvcResult ok = code(s, CODES.get(c.phone()), false);
        assertNull(ok.getResponse().getCookie(LoginOtpService.DEVICE_COOKIE));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM trusted_devices WHERE user_id = ?",
                Integer.class, c.user().getId()));
    }

    // ---------------------------------------------------------------- signed in elsewhere

    @Test
    void t10_newerSignIn_oldSessionGetsTheSignedInElsewhereMessage_logoutGetsTheNormalOne() throws Exception {
        Person p = staff(Role.EMPLOYEE, "9" + String.format("%09d", SEQ.incrementAndGet()));
        MockHttpSession first = fresh();
        password(first, p.user());
        code(first, CODES.get(p.phone()), false);
        MockHttpSession second = fresh();
        password(second, p.user());
        code(second, CODES.get(p.phone()), false);

        MvcResult api = mvc.perform(get("/api/session/heartbeat").with(SP).session(first)).andReturn();
        assertEquals(401, api.getResponse().getStatus());
        assertTrue(api.getResponse().getContentAsString().contains("SESSION_REPLACED"));

        MockHttpSession third = fresh();
        password(third, p.user());
        code(third, CODES.get(p.phone()), false);
        assertEquals("/login?replaced=true",
                mvc.perform(get("/employee/dashboard").with(SP).session(second)).andReturn().getResponse().getRedirectedUrl());

        // ordinary sign-out, then the old page: normal "session ended" message
        MockHttpSession probe = new MockHttpSession();
        probe.setAttribute("loggedInUser", third.getAttribute("loggedInUser"));
        mvc.perform(post("/logout").with(SP).session(third).param("csrfToken", (String) third.getAttribute("csrfToken")));
        assertEquals("/login?expired=true",
                mvc.perform(get("/employee/dashboard").with(SP).session(probe)).andReturn().getResponse().getRedirectedUrl());
    }

    // ---------------------------------------------------------------- headers

    @Test
    void t11_securityHeaders_onPublicPages_staticFiles_andRefusedApiCalls() throws Exception {
        for (MvcResult r : new MvcResult[]{
                mvc.perform(get("/login").with(SP)).andReturn(),
                mvc.perform(get("/js/session-guard.js").with(SP)).andReturn(),
                mvc.perform(get("/api/session/heartbeat").with(SP)).andReturn()}) {
            assertEquals("DENY", r.getResponse().getHeader("X-Frame-Options"));
            assertEquals("frame-ancestors 'none'", r.getResponse().getHeader("Content-Security-Policy"));
            assertEquals("nosniff", r.getResponse().getHeader("X-Content-Type-Options"));
            assertEquals("same-origin", r.getResponse().getHeader("Referrer-Policy"));
        }
    }

    @Test
    void t12_codePage_withoutAPendingSignIn_goesBackToLogin() throws Exception {
        MockHttpSession s = fresh();
        assertEquals("/login?failed=true",
                mvc.perform(get("/login/verify").with(SP).session(s)).andReturn().getResponse().getRedirectedUrl());
        assertEquals("/login?failed=true", code(s, "123456", false).getResponse().getRedirectedUrl());
        assertNull(s.getAttribute("loggedInUser"));
    }

    // ---------------------------------------------------------------- review fixes

    @Test
    void t13_unfinishedCodeStep_isDiscardedByTheNextSignIn_andCannotBeUsedLater() throws Exception {
        Person staffer = staff(Role.EMPLOYEE, "9" + String.format("%09d", SEQ.incrementAndGet()));
        Person cust = customer();
        // the customer's device is remembered (separate browser)
        MockHttpSession setup = fresh();
        password(setup, cust.user());
        Cookie device = code(setup, CODES.get(cust.phone()), true).getResponse().getCookie(LoginOtpService.DEVICE_COOKIE);

        MockHttpSession s = fresh();
        password(s, staffer.user());                          // code step for the staff member, never finished
        String staffCode = CODES.get(staffer.phone());
        assertNotNull(s.getAttribute(LoginOtpService.PENDING_KEY));
        password(s, cust.user(), device);                     // same browser: customer signs in, no code needed
        assertEquals(cust.user().getId(), ((User) s.getAttribute("loggedInUser")).getId());
        assertNull(s.getAttribute(LoginOtpService.PENDING_KEY), "old code step removed");
        MvcResult late = code(s, staffCode, false);
        assertEquals("/login?failed=true", late.getResponse().getRedirectedUrl());
        assertEquals(cust.user().getId(), ((User) s.getAttribute("loggedInUser")).getId(), "not switched to the staff member");
    }

    @Test
    void t14_atMostThreeCodesPerMinute_firstCodesAndResendsTogether() throws Exception {
        Person p = staff(Role.EMPLOYEE, "9" + String.format("%09d", SEQ.incrementAndGet()));
        for (int i = 1; i <= 3; i++) {
            assertEquals("/login/verify", password(fresh(), p.user()).getResponse().getRedirectedUrl(), "code " + i);
        }
        MockHttpSession fourth = fresh();
        assertEquals("/login?failed=true", password(fourth, p.user()).getResponse().getRedirectedUrl());
        assertTrue(String.valueOf(fourth.getAttribute("loginError")).contains("Too many sign-in codes"));
        assertNull(fourth.getAttribute("loggedInUser"));
        assertNull(fourth.getAttribute(LoginOtpService.PENDING_KEY));
    }

    @Test
    void t15_passwordChange_forgetsDevices_andIfThatFails_thePasswordIsNotChanged() throws Exception {
        Person c = customer();
        MockHttpSession s1 = fresh();
        password(s1, c.user());
        code(s1, CODES.get(c.phone()), true);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM trusted_devices WHERE user_id = ?", Integer.class, c.user().getId()));

        // this page is the forced password change
        jdbc.update("UPDATE users SET must_change_password = 1 WHERE id = ?", c.user().getId());

        // removal fails -> password unchanged, device row still there, error shown
        LoginOtpService failing = org.mockito.Mockito.mock(LoginOtpService.class);
        org.mockito.Mockito.when(failing.forgetAllDevices(org.mockito.ArgumentMatchers.anyLong()))
                .thenThrow(new RuntimeException("database down"));
        org.springframework.test.util.ReflectionTestUtils.setField(changePassword, "loginOtp", failing);
        try {
            var model = new org.springframework.ui.ExtendedModelMap();
            String view = changePassword.changePassword(PW, "NewPass@123", "NewPass@123", s1,
                    new org.springframework.mock.web.MockHttpServletRequest(), model);
            assertEquals("change-password", view);
            assertTrue(String.valueOf(model.get("error")).contains("could not change your password"));
            String hash = jdbc.queryForObject("SELECT password FROM users WHERE id = ?", String.class, c.user().getId());
            assertTrue(encoder.matches(PW, hash), "old password still valid");
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(changePassword, "loginOtp", loginOtp);
        }

        // removal works -> password changed and no remembered devices left
        var model = new org.springframework.ui.ExtendedModelMap();
        String view = changePassword.changePassword(PW, "NewPass@123", "NewPass@123", s1,
                new org.springframework.mock.web.MockHttpServletRequest(), model);
        assertEquals("redirect:/customer/dashboard", view);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM trusted_devices WHERE user_id = ?", Integer.class, c.user().getId()));
        String hash = jdbc.queryForObject("SELECT password FROM users WHERE id = ?", String.class, c.user().getId());
        assertTrue(encoder.matches("NewPass@123", hash));
    }
}
