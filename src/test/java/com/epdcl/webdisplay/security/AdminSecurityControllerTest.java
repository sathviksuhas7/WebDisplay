package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.controller.AdminSecurityController;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.testsupport.Fakes;

import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The admin's Save button: every save says what changed, and the change is audited. */
class AdminSecurityControllerTest {

    @Test
    @SuppressWarnings("unchecked")
    void everySaveReportsWhatChanged() {
        TransferWorld w = new TransferWorld();
        AdminSecurityController controller = new AdminSecurityController(w.settings, null, w.auditService);
        HttpSession session = Fakes.session();
        User admin = new User();
        admin.setId(1L);
        admin.setUsername("admin");
        admin.setRole(Role.ADMIN);
        session.setAttribute("loggedInUser", admin);
        var req = Fakes.request("PUT", "/api/admin/security/settings", "10.0.0.1", session, Map.of(), Map.of());

        Map<String, Object> first = controller.update(Map.of("dailyLimit", "1000", "perTransferLimit", "500"), session, req).getBody();
        assertEquals("Security settings saved.", first.get("message"));
        assertEquals(2, ((List<String>) first.get("changes")).size());

        Map<String, Object> second = controller.update(Map.of("dailyLimit", "900"), session, req).getBody();
        assertEquals(List.of("transfer.daily_limit: 1000.00 -> 900.00"), second.get("changes"), "second save also reports");

        Map<String, Object> same = controller.update(Map.of("dailyLimit", "900.00"), session, req).getBody();
        assertTrue(((List<String>) same.get("changes")).isEmpty());
        assertEquals(2, w.audit.all().stream().filter(a -> a.getAction().equals("SECURITY_SETTINGS_UPDATED")).count());
    }
}
