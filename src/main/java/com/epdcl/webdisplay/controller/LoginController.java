
package com.epdcl.webdisplay.controller;

import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.service.impl.UserService;
import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.service.security.login.LoginProtectionService;

import java.util.UUID;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
public class LoginController {

    private static final Logger log = LogManager.getLogger(LoginController.class);

    private final UserService userService;
    private final AuditService auditService;
    private final LoginProtectionService loginProtection;

    public LoginController(UserService userService, AuditService auditService,
                           LoginProtectionService loginProtection) {
        this.userService = userService;
        this.auditService = auditService;
        this.loginProtection = loginProtection;
    }

    static String lockedMessage(long minutes) {
        return "Too many failed sign-in attempts. For your security, sign-in for this username is paused for "
                + minutes + (minutes == 1 ? " minute" : " minutes")
                + ". If this wasn't you, please contact the Helpdesk.";
    }

    @GetMapping("/login")
    public String showLoginPage(HttpSession session, HttpServletResponse response, Model model) {
        noStore(response);

        // Already signed in with a valid session: go straight to the dashboard
        // instead of showing the login form again.
        if (session.getAttribute("loggedInUser") instanceof User user
                && auditService.isCurrentSession(user, session)) {
            return redirectFor(user);
        }

        // Keep one CSRF token for the anonymous login session. Repeated GETs
        // (DevTools, another tab or browser prefetch) must not invalidate forms.
        if (session.getAttribute("csrfToken") == null) {
            session.setAttribute("csrfToken", UUID.randomUUID().toString());
        }

        Object loginError = session.getAttribute("loginError");
        Object loginUsername = session.getAttribute("loginUsername");
        if (loginError != null) {
            model.addAttribute("error", loginError);
            session.removeAttribute("loginError");
        }
        if (loginUsername != null) {
            model.addAttribute("username", loginUsername);
            session.removeAttribute("loginUsername");
        }
        return "login";
    }

    private static void noStore(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store, no-cache, must-revalidate, max-age=0");
        response.setHeader("Pragma", "no-cache");
        response.setDateHeader("Expires", 0);
    }

    private static String redirectFor(User user) {
        if (user.getRole() == Role.CUSTOMER && user.isMustChangePassword()) {
            return "redirect:/change-password";
        }
        return switch (user.getRole()) {
            case ADMIN -> "redirect:/admin/dashboard";
            case EMPLOYEE -> "redirect:/employee/dashboard";
            case CUSTOMER -> "redirect:/customer/dashboard";
            case HELPDESK -> "redirect:/helpdesk/dashboard";
            case BANK_MANAGER -> "redirect:/bank-manager/dashboard";
            default -> "redirect:/login";
        };
    }

    @PostMapping("/login")
    public String loginUser(
            @RequestParam String username,
            @RequestParam String password,
            @RequestParam String csrfToken,
            HttpServletRequest request,
            HttpSession session,
            HttpServletResponse response) {

        noStore(response);

        String sessionToken = (String) session.getAttribute("csrfToken");

        if (sessionToken == null) {
            // A session can be recreated after an expired browser session. Issue
            // a fresh token and use PRG so the browser never keeps a stale form.
            session.setAttribute("csrfToken", UUID.randomUUID().toString());
            session.setAttribute("loginError",
                    "Your login page has expired. Please try again.");
            session.setAttribute("loginUsername", username);
            return "redirect:/login?csrfExpired=true";
        }

        if (!sessionToken.equals(csrfToken)) {
            // Do not rotate a valid session token just because one old tab
            // submitted a stale token; doing so would invalidate other open tabs.
            session.setAttribute("loginError",
                    "Your login page has expired. Please refresh and try again.");
            session.setAttribute("loginUsername", username);
            return "redirect:/login?csrfExpired=true";
        }

        // A new sign-in attempt always discards any earlier, unfinished code step.
        if (loginOtp != null) {
            loginOtp.cancel(session);
        }

        // A locked username is refused WITHOUT checking the password, so guesses
        // made during the lock can never succeed.
        LoginProtectionService.Status lockStatus = safeCheck(username);
        if (lockStatus.locked()) {
            auditService.recordLoginEvent(null, username, "LOGIN_BLOCKED_LOCKED",
                    "Sign-in refused: username '" + abbreviate(username) + "' is temporarily locked.", request);
            session.setAttribute("loginError", lockedMessage(lockStatus.minutesRemaining()));
            session.setAttribute("loginUsername", username);
            return "redirect:/login?locked=true";
        }

        // An account blocked by an admin during an incident is refused before the
        // password is checked, so guesses can never succeed. Outwardly it looks
        // exactly like a wrong password (same message, same attempt counting), so
        // the response never reveals that the username exists or is blocked; the
        // real reason is recorded in the audit history.
        User adminBlocked = safeBlockedAccount(username);
        User user;
        if (adminBlocked != null) {
            auditService.recordLoginEvent(null, username, "LOGIN_BLOCKED_BY_ADMIN",
                    "Sign-in refused: account '" + abbreviate(username) + "' is blocked by an admin.", request);
            user = null;
        } else {
            user = userService.authenticateUser(username, password);
        }

        if (user != null) {
            safeRecordSuccess(username);

            // Second step: a one-time code (staff always, customers on a new device).
            // Until it is verified the session holds NO signed-in user.
            if (loginOtp != null && loginOtp.required(user, request)) {
                return startCodeStep(user, username, request, session);
            }

            return completeLogin(user, request, session);
        }

        if (adminBlocked == null) {
            auditService.recordFailedLogin(username, request);
        }
        LoginProtectionService.Status after = safeRecordFailure(username, request);
        // Post/Redirect/Get prevents browser Back from replaying old failed-login
        // POST pages. Keep the username, but never retain the password.
        String message;
        if (after.locked()) {
            message = lockedMessage(after.minutesRemaining());
        } else if (after.attemptsLeft() > 0 && after.attemptsLeft() <= 2) {
            message = "Invalid username or password. " + after.attemptsLeft()
                    + (after.attemptsLeft() == 1 ? " attempt" : " attempts")
                    + " left before sign-in is paused for this username.";
        } else {
            message = "Invalid username or password.";
        }
        session.setAttribute("loginError", message);
        session.setAttribute("loginUsername", username);
        return after.locked() ? "redirect:/login?locked=true" : "redirect:/login?failed=true";
    }

    /** The existing sign-in, unchanged: called after the password (and, when needed, the code). */
    private String completeLogin(User user, HttpServletRequest request, HttpSession session) {
        if (loginOtp != null) {
            loginOtp.cancel(session); // never leave a code step behind a completed sign-in
        }
        User previousUser = (User) session.getAttribute("loggedInUser");

        if (previousUser != null) {
            auditService.recordLogout(previousUser, session, request);
        }

        request.changeSessionId();

        session.setAttribute("csrfToken", UUID.randomUUID().toString());
        session.setAttribute("loggedInUser", user);
        session.setAttribute("role", user.getRole().name());

        auditService.registerLogin(user, session, request);

        return redirectFor(user);
    }

    // ------------------------------------------------------------------ sign-in code step

    // Optional so existing constructors and tests stay the same (no code step without it).
    private com.epdcl.webdisplay.service.security.login.LoginOtpService loginOtp;
    private com.epdcl.webdisplay.repo.UserRepository userRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setLoginOtp(com.epdcl.webdisplay.service.security.login.LoginOtpService loginOtp,
                     com.epdcl.webdisplay.repo.UserRepository userRepository) {
        this.loginOtp = loginOtp;
        this.userRepository = userRepository;
    }

    private String startCodeStep(User user, String typedUsername, HttpServletRequest request, HttpSession session) {
        // Starting a new sign-in in this browser ends any earlier one first.
        User previousUser = (User) session.getAttribute("loggedInUser");
        if (previousUser != null) {
            auditService.recordLogout(previousUser, session, request);
            session.removeAttribute("loggedInUser");
            session.removeAttribute("role");
        }
        request.changeSessionId();
        session.setAttribute("csrfToken", UUID.randomUUID().toString());

        com.epdcl.webdisplay.service.security.login.LoginOtpService.Pending started;
        try {
            started = loginOtp.start(user, session);
        } catch (com.epdcl.webdisplay.service.security.login.LoginOtpService.TooManyCodes ex) {
            auditService.recordLoginEvent(user, typedUsername, "LOGIN_OTP_LIMITED",
                    "Sign-in code not sent: too many codes requested in the last minute.", request);
            session.setAttribute("loginError",
                    "Too many sign-in codes were requested. Please wait a minute and try again.");
            session.setAttribute("loginUsername", typedUsername);
            return "redirect:/login?failed=true";
        }
        if (started == null) {
            auditService.recordLoginEvent(user, typedUsername, "LOGIN_OTP_NO_DESTINATION",
                    "Sign-in stopped: no mobile number or e-mail on file to send the sign-in code to.", request);
            session.setAttribute("loginError",
                    "We need a mobile number or e-mail address on your profile to send your sign-in code. "
                            + "Please contact the bank.");
            session.setAttribute("loginUsername", typedUsername);
            return "redirect:/login?failed=true";
        }
        auditService.recordLoginEvent(user, typedUsername, "LOGIN_OTP_SENT",
                "Password correct; sign-in code sent.", request);
        return "redirect:/login/verify";
    }

    @GetMapping("/login/verify")
    public String showCodePage(HttpSession session, HttpServletResponse response, Model model) {
        noStore(response);
        var pending = loginOtp == null ? null : loginOtp.pending(session);
        if (pending == null) {
            session.setAttribute("loginError", "Your sign-in step has expired. Please sign in again.");
            return "redirect:/login?failed=true";
        }
        moveFlash(session, model, "otpError");
        moveFlash(session, model, "otpInfo");
        model.addAttribute("sentTo", pending.sentTo());
        model.addAttribute("isCustomer", pending.isCustomer());
        model.addAttribute("attemptsLeft", pending.attemptsLeft());
        model.addAttribute("resendIn", loginOtp.secondsUntilResend(pending));
        return "login-otp";
    }

    @PostMapping("/login/verify")
    public String verifyCode(
            @RequestParam(required = false) String code,
            @RequestParam String csrfToken,
            @RequestParam(required = false) String rememberDevice,
            HttpServletRequest request,
            HttpSession session,
            HttpServletResponse response) {
        noStore(response);
        var pending = loginOtp == null ? null : loginOtp.pending(session);
        if (pending == null) {
            session.setAttribute("loginError", "Your sign-in step has expired. Please sign in again.");
            return "redirect:/login?failed=true";
        }
        if (!csrfToken.equals(session.getAttribute("csrfToken"))) {
            session.setAttribute("otpError", "This page has expired. Please enter the code again.");
            return "redirect:/login/verify";
        }
        User user = userRepository.findById(pending.userId()).orElse(null);
        if (user == null || safeBlockedAccount(pending.username()) != null) {
            loginOtp.cancel(session);
            session.setAttribute("loginError", "Invalid username or password.");
            return "redirect:/login?failed=true";
        }

        var result = loginOtp.verify(session, code);
        switch (result) {
            case OK -> {
                auditService.recordLoginEvent(user, pending.username(), "LOGIN_OTP_VERIFIED",
                        "Sign-in code verified.", request);
                if (pending.isCustomer() && rememberDevice != null) {
                    loginOtp.rememberDevice(user, request, response);
                }
                return completeLogin(user, request, session);
            }
            case WRONG -> {
                auditService.recordLoginEvent(user, pending.username(), "LOGIN_OTP_WRONG",
                        "Incorrect sign-in code entered.", request);
                int left = pending.attemptsLeft();
                session.setAttribute("otpError", "Incorrect code. " + left + (left == 1 ? " attempt" : " attempts") + " left.");
                return "redirect:/login/verify";
            }
            case EXPIRED -> {
                session.setAttribute("otpError", "This code has expired. Please tap \"Send a new code\".");
                return "redirect:/login/verify";
            }
            case TOO_MANY_ATTEMPTS -> {
                auditService.recordLoginEvent(user, pending.username(), "LOGIN_OTP_FAILED",
                        "Too many incorrect sign-in codes; sign-in cancelled.", request);
                safeRecordFailure(pending.username(), request);
                session.setAttribute("loginError", "Too many incorrect codes. Please sign in again.");
                session.setAttribute("loginUsername", pending.username());
                return "redirect:/login?failed=true";
            }
            default -> {
                session.setAttribute("loginError", "Your sign-in step has expired. Please sign in again.");
                return "redirect:/login?failed=true";
            }
        }
    }

    @PostMapping("/login/verify/resend")
    public String resendCode(@RequestParam String csrfToken, HttpSession session, HttpServletResponse response) {
        noStore(response);
        var pending = loginOtp == null ? null : loginOtp.pending(session);
        if (pending == null) {
            session.setAttribute("loginError", "Your sign-in step has expired. Please sign in again.");
            return "redirect:/login?failed=true";
        }
        if (!csrfToken.equals(session.getAttribute("csrfToken"))) {
            session.setAttribute("otpError", "This page has expired. Please try again.");
            return "redirect:/login/verify";
        }
        User user = userRepository.findById(pending.userId()).orElse(null);
        switch (loginOtp.resend(session, user)) {
            case SENT -> session.setAttribute("otpInfo", "A new code has been sent to " + pending.sentTo() + ".");
            case TOO_SOON -> session.setAttribute("otpError", "Please wait a minute before asking for a new code.");
            case LIMIT_REACHED -> session.setAttribute("otpError",
                    "You have asked for too many codes. Please sign in again.");
            default -> {
                session.setAttribute("loginError", "Your sign-in step has expired. Please sign in again.");
                return "redirect:/login?failed=true";
            }
        }
        return "redirect:/login/verify";
    }

    private static void moveFlash(HttpSession session, Model model, String key) {
        Object v = session.getAttribute(key);
        if (v != null) {
            model.addAttribute(key, v);
            session.removeAttribute(key);
        }
    }

    // Incident response (optional so existing constructors and tests stay the same).
    private com.epdcl.webdisplay.service.security.incident.AccessControlService accessControl;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAccessControl(com.epdcl.webdisplay.service.security.incident.AccessControlService accessControl) {
        this.accessControl = accessControl;
    }

    private User safeBlockedAccount(String username) {
        if (accessControl == null) return null;
        try {
            return accessControl.blockedAccount(username);
        } catch (RuntimeException ex) {
            log.error("Admin block check failed: {}", ex.toString());
            return null;
        }
    }

    // The lockout must never make sign-in itself unavailable: if its table has a
    // problem, log it and continue (the rate limiter still slows guessing down).
    private LoginProtectionService.Status safeCheck(String username) {
        try {
            return loginProtection.check(username);
        } catch (RuntimeException ex) {
            log.error("Login lockout check failed: {}", ex.toString());
            return LoginProtectionService.Status.open(0);
        }
    }

    private LoginProtectionService.Status safeRecordFailure(String username, HttpServletRequest request) {
        try {
            return loginProtection.recordFailure(username, request);
        } catch (RuntimeException ex) {
            log.error("Could not record failed sign-in: {}", ex.toString());
            return LoginProtectionService.Status.open(0);
        }
    }

    private void safeRecordSuccess(String username) {
        try {
            loginProtection.recordSuccess(username);
        } catch (RuntimeException ex) {
            log.error("Could not reset failed sign-in counter: {}", ex.toString());
        }
    }

    private static String abbreviate(String s) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() > 60 ? t.substring(0, 60) : t;
    }

    @PostMapping("/logout")
    public String logout(HttpServletRequest request, HttpSession session, HttpServletResponse response) {

        noStore(response);
        User user = (User) session.getAttribute("loggedInUser");

        // Logout must complete even if audit persistence has a temporary problem.
        // The server-side session is always invalidated and the browser cookie is expired.
        try {
            if (user != null) {
                auditService.recordLogout(user, session, request);
            }
        } finally {
            try {
                session.invalidate();
            } finally {
                Cookie sessionCookie = new Cookie("JSESSIONID", "");
                String contextPath = request.getContextPath();
                sessionCookie.setPath(contextPath == null || contextPath.isEmpty() ? "/" : contextPath);
                sessionCookie.setMaxAge(0);
                sessionCookie.setHttpOnly(true);
                sessionCookie.setSecure(request.isSecure());
                response.addCookie(sessionCookie);
            }
        }

        return "redirect:/login?logout=true";
    }
}
