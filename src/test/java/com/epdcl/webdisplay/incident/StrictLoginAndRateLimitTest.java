package com.epdcl.webdisplay.incident;

import com.epdcl.webdisplay.entity.AppSetting;
import com.epdcl.webdisplay.filter.RateLimitFilterAccess;
import com.epdcl.webdisplay.repo.AppSettingRepository;
import com.epdcl.webdisplay.service.security.incident.EmergencyModeService;
import com.epdcl.webdisplay.service.security.incident.SecurityEventCounter;
import com.epdcl.webdisplay.testsupport.Fakes;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Feature 2 "Strict sign-in" halves the sign-in allowance; feature 1 counts the refusals. */
class StrictLoginAndRateLimitTest {

    private int allowedLogins(RateLimitFilterAccess.Handle f, String ip) throws Exception {
        int ok = 0;
        for (int i = 0; i < 15; i++) {
            Fakes.Response r = new Fakes.Response();
            f.doFilter(Fakes.request("POST", "/login", ip, Fakes.session(), Map.of("username", "x"), Map.of()), r.proxy, (q, p) -> { });
            if (r.status == 200) ok++;
        }
        return ok;
    }

    @Test
    void strictSignInHalvesTheLimitAndRefusalsAreCounted() throws Exception {
        Fakes.Table<AppSetting> rows = new Fakes.Table<>();
        EmergencyModeService em = new EmergencyModeService(Fakes.repository(AppSettingRepository.class, rows));
        SecurityEventCounter counter = new SecurityEventCounter();

        RateLimitFilterAccess.Handle normal = RateLimitFilterAccess.filter(false).withIncidentResponse(counter, em);
        assertEquals(10, allowedLogins(normal, "203.0.113.1"), "normal: 10 per minute");
        assertEquals(5, counter.count("RATE_LIMITED", 60_000), "each refusal is counted for the alert monitor");

        em.update(Map.of("strictLogin", true), "admin");
        RateLimitFilterAccess.Handle strict = RateLimitFilterAccess.filter(false).withIncidentResponse(counter, em);
        assertEquals(5, allowedLogins(strict, "203.0.113.2"), "strict: half");
    }
}
