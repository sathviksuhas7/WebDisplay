package com.epdcl.webdisplay.incident;

import com.epdcl.webdisplay.entity.AppSetting;
import com.epdcl.webdisplay.repo.AppSettingRepository;
import com.epdcl.webdisplay.service.security.incident.EmergencyModeService;
import com.epdcl.webdisplay.testsupport.Fakes;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Feature 2: Emergency Security Mode switches. */
class EmergencyModeTest {

    private final Fakes.Table<AppSetting> rows = new Fakes.Table<>();
    private final EmergencyModeService em = new EmergencyModeService(Fakes.repository(AppSettingRepository.class, rows));

    @Test
    void normalByDefaultWithNoNotice() {
        EmergencyModeService.State s = em.get();
        assertFalse(s.active());
        assertEquals("", s.noticeForCustomers());
    }

    @Test
    void eachSwitchIsSeparateAndChangesAreListed() {
        List<String> changes = em.update(Map.of("pauseNewRecipients", true), "admin1");
        assertEquals(List.of("Pause transfers to new recipients: ON"), changes);
        EmergencyModeService.State s = em.get();
        assertTrue(s.active());
        assertTrue(s.pauseNewRecipients());
        assertFalse(s.pauseAllTransfers());
        assertFalse(s.otpAllTransfers());
        assertFalse(s.strictLogin());
        assertEquals("admin1", s.changedBy());
        assertEquals(EmergencyModeService.DEFAULT_NOTICE, s.noticeForCustomers());

        assertEquals(List.of(), em.update(Map.of("pauseNewRecipients", "true"), "admin1"), "same value: nothing changed");
        assertEquals(List.of("One-time code for every transfer: ON", "Strict sign-in: ON"),
                em.update(Map.of("otpAllTransfers", true, "strictLogin", true), "admin1"));
        assertTrue(em.get().pauseNewRecipients(), "untouched switches keep their value");
    }

    @Test
    void customNoticeAndBackToNormal() {
        em.update(Map.of("pauseAllTransfers", true, "customerNotice", "Maintenance after an attack."), "admin1");
        assertEquals("Maintenance after an attack.", em.get().noticeForCustomers());
        List<String> off = em.allOff("admin1");
        assertTrue(off.contains("Pause all transfers: off"));
        assertFalse(em.get().active());
        assertEquals("", em.get().noticeForCustomers(), "no notice once everything is off");
    }

    @Test
    void badInputIsRefusedAndChangesNothing() {
        Map<String, Object> bad = new HashMap<>();
        bad.put("pauseAllTransfers", "yes please");
        assertThrows(IllegalArgumentException.class, () -> em.update(bad, "a"));
        assertThrows(IllegalArgumentException.class, () -> em.update(Map.of("customerNotice", "x".repeat(251)), "a"));
        assertFalse(em.get().active());
    }

    @Test
    void neverReadSettingsFailSafeWithTransfersPaused() {
        EmergencyModeService broken = new EmergencyModeService(Fakes.stub(AppSettingRepository.class,
                Map.of("findById", a -> { throw new IllegalStateException("db down"); })));
        EmergencyModeService.State s = broken.get();
        assertTrue(s.pauseAllTransfers(), "never quietly 'normal'");
        assertTrue(s.pauseNewRecipients());
        assertFalse(s.strictLogin(), "sign-in is not made harder");
        assertFalse(s.noticeForCustomers().isBlank());
    }

    @Test
    void readFailureKeepsTheLastKnownSettingsForAsLongAsNeeded() {
        boolean[] down = {false};
        Fakes.Table<AppSetting> table = new Fakes.Table<>();
        var real = Fakes.repository(AppSettingRepository.class, table);
        AppSettingRepository flaky = Fakes.stub(AppSettingRepository.class, Map.of(
                "findById", a -> { if (down[0]) throw new IllegalStateException("db down"); return real.findById((String) a[0]); },
                "existsById", a -> real.existsById((String) a[0]),
                "save", a -> real.save((AppSetting) a[0])));
        java.time.Instant[] now = {java.time.Instant.parse("2026-11-30T06:00:00Z")};
        java.time.Clock clock = new java.time.Clock() {
            public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            public java.time.Clock withZone(java.time.ZoneId z) { return this; }
            public java.time.Instant instant() { return now[0]; }
        };
        EmergencyModeService svc = new EmergencyModeService(flaky, clock);
        svc.update(Map.of("pauseNewRecipients", true), "admin1");
        assertTrue(svc.get().pauseNewRecipients());
        down[0] = true;
        now[0] = now[0].plusSeconds(3600);
        EmergencyModeService.State s = svc.get();
        assertTrue(s.pauseNewRecipients(), "last known switches kept an hour later");
        assertFalse(s.pauseAllTransfers(), "and not replaced by anything else");
    }
}
