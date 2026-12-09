
package com.epdcl.webdisplay.controller;

import com.epdcl.webdisplay.service.security.login.LoginProtectionService;
import com.epdcl.webdisplay.audit.AuditService;
import jakarta.servlet.http.HttpServletRequest;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.repo.UserRepository;

import jakarta.servlet.http.HttpSession;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
public class ChangePasswordController {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;
    private final LoginProtectionService loginProtection;

    public ChangePasswordController(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            AuditService auditService,
            LoginProtectionService loginProtection) {

        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
        this.loginProtection = loginProtection;
    }

    @GetMapping("/change-password")
    public String showChangePasswordPage(HttpSession session) {

        User user = (User) session.getAttribute("loggedInUser");

        if (user == null) {
            return "redirect:/login";
        }

        if (!user.isMustChangePassword()) {
            return "redirect:/customer/dashboard";
        }

        return "change-password";
    }

    @PostMapping("/change-password")
    public String changePassword(
            @RequestParam String currentPassword,
            @RequestParam String newPassword,
            @RequestParam String confirmPassword,
            HttpSession session,
            HttpServletRequest request,
            Model model) {

        User sessionUser = (User) session.getAttribute("loggedInUser");

        if (sessionUser == null) {
            return "redirect:/login";
        }

        User user = userRepository.findById(sessionUser.getId())
                .orElse(null);

        if (user == null) {
            session.invalidate();
            return "redirect:/login";
        }

        if (!user.isMustChangePassword()) {
            return "redirect:/customer/dashboard";
        }

        if (currentPassword == null
                || currentPassword.isBlank()
                || !passwordEncoder.matches(
                currentPassword, user.getPassword())) {

            // Wrong current password counts towards the same lockout as the sign-in
            // page: someone holding a session (stolen cookie, unattended computer)
            // must not be able to keep guessing the password here.
            auditService.recordLoginEvent(user, user.getUsername(), "PASSWORD_CONFIRM_FAILED",
                    "Wrong current password entered on the change-password page.", request);
            LoginProtectionService.Status status;
            try {
                status = loginProtection.recordFailure(user.getUsername(), request);
            } catch (RuntimeException ex) {
                status = LoginProtectionService.Status.open(0);
            }
            if (status.locked()) {
                session.invalidate();
                HttpSession fresh = request.getSession(true);
                fresh.setAttribute("loginError", LoginController.lockedMessage(status.minutesRemaining()));
                fresh.setAttribute("loginUsername", user.getUsername());
                return "redirect:/login?locked=true";
            }
            String left = status.attemptsLeft() > 0 && status.attemptsLeft() <= 2
                    ? " " + status.attemptsLeft() + (status.attemptsLeft() == 1 ? " attempt" : " attempts")
                      + " left before you are signed out."
                    : "";
            model.addAttribute("error", "Your current password is incorrect." + left);

            return "change-password";
        }

        if (newPassword == null || newPassword.length() < 8) {
            model.addAttribute("error",
                    "New password must contain at least 8 characters.");

            return "change-password";
        }

        if (!newPassword.equals(confirmPassword)) {
            model.addAttribute("error",
                    "New password and confirm password do not match.");

            return "change-password";
        }

        if (passwordEncoder.matches(newPassword, user.getPassword())) {
            model.addAttribute("error",
                    "Your new password must be different from your current password.");

            return "change-password";
        }

        try {
            loginProtection.recordSuccess(user.getUsername());
        } catch (RuntimeException ignored) {
            // the counter is only a protection; never block a successful change
        }

        // A new password also ends every "remembered device". Done FIRST: if it
        // fails, the password is not changed either, so no old device stays valid.
        if (loginOtp != null) {
            try {
                loginOtp.forgetAllDevices(user.getId());
            } catch (RuntimeException ex) {
                model.addAttribute("error",
                        "We could not change your password right now. Please try again.");
                return "change-password";
            }
        }

        user.setPassword(passwordEncoder.encode(newPassword));
        user.setMustChangePassword(false);

        User updatedUser = userRepository.save(user);

        // Refresh the authenticated user in the session
        session.setAttribute("loggedInUser", updatedUser);
        auditService.recordActivity(updatedUser, "PASSWORD_CHANGED",
                "Password changed by the customer.", request);

        model.addAttribute("success",
                "Password changed successfully.");

        return "redirect:/customer/dashboard";
    }

    private com.epdcl.webdisplay.service.security.login.LoginOtpService loginOtp;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setLoginOtp(com.epdcl.webdisplay.service.security.login.LoginOtpService loginOtp) {
        this.loginOtp = loginOtp;
    }
}
