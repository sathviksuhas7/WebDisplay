package com.epdcl.webdisplay.controller;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.service.impl.UserService;
import com.epdcl.webdisplay.service.security.login.LoginProtectionService;
import com.epdcl.webdisplay.testsupport.Fakes;

import jakarta.servlet.http.HttpSession;

import java.util.Map;

/** Lets tests drive LoginController.loginUser with fake servlet objects. */
public final class LoginControllerAccess {

    private final LoginController controller;

    private LoginControllerAccess(LoginController controller) {
        this.controller = controller;
    }

    public static LoginControllerAccess create(UserService users, AuditService audit, LoginProtectionService protection) {
        return new LoginControllerAccess(new LoginController(users, audit, protection));
    }

    /** Turns on the admin account-block check (incident response). */
    public LoginControllerAccess withAccessControl(com.epdcl.webdisplay.service.security.incident.AccessControlService a) {
        controller.setAccessControl(a);
        return this;
    }

    public String login(String username, String password, String csrf, HttpSession session) {
        var request = Fakes.request("POST", "/login", "203.0.113.50", session,
                Map.of("username", username), Map.of("User-Agent", "JUnit"));
        return controller.loginUser(username, password, csrf, request, session, new Fakes.Response().proxy);
    }
}
