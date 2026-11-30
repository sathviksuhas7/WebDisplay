package com.epdcl.webdisplay.security;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Issues 5 and 6, browser side. These only check that the page code is in place;
 * the behaviour itself (typing, pasting, focus) needs a real browser.
 */
class LoginPageAndOtpInputsTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of(path));
    }

    @Test
    void failedLoginFocusesThePasswordAndKeepsTheUsername() throws Exception {
        String jsp = read("src/main/webapp/WEB-INF/jsp/login.jsp");
        assertTrue(jsp.contains("id=\"loginUsername\""));
        assertTrue(jsp.contains("request.getAttribute(\"username\")"), "username still filled in after a failed login");
        assertTrue(jsp.contains("pass.value = \"\""), "password cleared");
        assertTrue(jsp.contains("pass.focus()"), "password focused");
        assertTrue(jsp.contains("name=\"csrfToken\""), "CSRF token field untouched");
    }

    @Test
    void otpBoxesAcceptDigitsOnly() throws Exception {
        String js = read("src/main/resources/static/js/numeric-inputs.js");
        assertTrue(js.contains("one-time-code") && js.contains("wd-otp-input"));
        assertTrue(js.contains("\"beforeinput\"") && js.contains("\"paste\"") && js.contains("\"input\""));
        assertTrue(js.contains("replace(/[^0-9]/g"));
        String dash = read("src/main/webapp/WEB-INF/jsp/customer-dashboard.jsp");
        assertTrue(dash.contains("numeric-inputs.js"));
        for (String id : new String[]{"oldPhoneOtp", "newPhoneOtp", "oldEmailOtp", "newEmailOtp", "emailPhoneOtp", "addressOtp"}) {
            int at = dash.indexOf("id=\"" + id + "\"");
            assertTrue(at > 0 && dash.substring(at, at + 200).contains("one-time-code"), id + " is an OTP box");
        }
        assertTrue(dash.contains("id=\"transferOtpInput\" class=\"wd-otp-input\""));
    }
}
