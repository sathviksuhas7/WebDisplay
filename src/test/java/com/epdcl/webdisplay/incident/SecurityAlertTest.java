package com.epdcl.webdisplay.incident;

import com.epdcl.webdisplay.entity.AuditLog;
import com.epdcl.webdisplay.entity.SecurityAlert;
import com.epdcl.webdisplay.repo.AuditLogRepository;
import com.epdcl.webdisplay.repo.SecurityAlertRepository;
import com.epdcl.webdisplay.service.security.incident.BackupStatusService;
import com.epdcl.webdisplay.service.security.incident.SecurityAlertService;
import com.epdcl.webdisplay.service.security.incident.SecurityEventCounter;
import com.epdcl.webdisplay.testsupport.Fakes;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.env.Environment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Feature 1: attack alerts (and the backup check that feeds them, feature 4). */
class SecurityAlertTest {

    static final class MovingClock extends Clock {
        Instant now = Instant.parse("2026-11-30T06:00:00Z");
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return now; }
        void plus(Duration d) { now = now.plus(d); }
    }

    @TempDir Path backupDir;
    private final MovingClock clock = new MovingClock();
    private final Fakes.Table<AuditLog> audit = new Fakes.Table<>();
    private final Fakes.Table<SecurityAlert> alerts = new Fakes.Table<>();
    private final SecurityEventCounter counter = new SecurityEventCounter(clock);
    private final Map<String, Integer> props = new HashMap<>();

    private SecurityAlertService service(boolean backupMonitored) {
        audit.on("countByActionInAndCreatedAtAfter", a -> audit.all().stream()
                        .filter(l -> ((Collection<?>) a[0]).contains(l.getAction()) && l.getCreatedAt().isAfter((LocalDateTime) a[1])).count())
             .on("findTop100ByActionInAndCreatedAtAfterOrderByCreatedAtDesc", a -> audit.all().stream()
                        .filter(l -> ((Collection<?>) a[0]).contains(l.getAction()) && l.getCreatedAt().isAfter((LocalDateTime) a[1])).toList());
        alerts.on("findFirstByAlertTypeAndStatusOrderByIdDesc", a -> alerts.all().stream()
                        .filter(x -> x.getAlertType().equals(a[0]) && x.getStatus().equals(a[1]))
                        .max(Comparator.comparing(SecurityAlert::getId)))
              .on("findByStatusOrderByLastSeenAtDesc", a -> alerts.all().stream().filter(x -> x.getStatus().equals(a[0])).toList())
              .on("findTop50ByOrderByLastSeenAtDesc", a -> alerts.all());
        Environment env = Fakes.stub(Environment.class, Map.of("getProperty", a -> {
            String key = (String) a[0];
            return props.entrySet().stream().filter(e -> ("app.alerts.threshold." + e.getKey()).equals(key))
                    .map(Map.Entry::getValue).findFirst().orElse(null);
        }));
        BackupStatusService backups = new BackupStatusService(backupDir, backupMonitored, 26, clock);
        return new SecurityAlertService(Fakes.repository(AuditLogRepository.class, audit),
                Fakes.repository(SecurityAlertRepository.class, alerts), counter, backups, env, true, clock);
    }

    private void events(String action, int n, String ip, String username) {
        for (int i = 0; i < n; i++) {
            AuditLog l = new AuditLog();
            l.setAction(action);
            l.setUsername(username == null ? "user" + i : username);
            l.setIpAddress(ip);
            l.setCreatedAt(LocalDateTime.now(clock).minusSeconds(30));
            audit.save(l);
        }
    }

    @Test
    void quietBelowTheThreshold() {
        events("FAILED_LOGIN", 19, "203.0.113.7", null);
        assertTrue(service(false).check().isEmpty());
        assertTrue(alerts.rows.isEmpty());
    }

    @Test
    void spikeOpensOneAlertWithSourcesAndAdvice() {
        events("FAILED_LOGIN", 30, "203.0.113.7", null);
        events("FAILED_LOGIN", 5, "198.51.100.2", null);
        List<SecurityAlert> touched = service(false).check();
        assertEquals(1, touched.size());
        SecurityAlert a = touched.get(0);
        assertEquals("FAILED_LOGINS", a.getAlertType());
        assertEquals("MEDIUM", a.getSeverity());
        assertEquals(35, a.getEventCount());
        assertTrue(a.getDetails().contains("203.0.113.7 (30)"), a.getDetails());
        assertTrue(a.getDetails().contains("Usernames involved: 30"), a.getDetails());
        assertTrue(a.getDetails().contains("Suggested action"), a.getDetails());
    }

    @Test
    void severityGrowsAndTheSameAlertIsUpdatedNotDuplicated() {
        SecurityAlertService s = service(false);
        events("TRANSFER_OTP_FAILED", 10, "1.1.1.1", "ravi");
        s.check();
        events("TRANSFER_OTP_FAILED", 45, "1.1.1.1", "ravi");
        s.check();
        assertEquals(1, alerts.rows.size(), "one open alert, updated");
        SecurityAlert a = alerts.all().get(0);
        assertEquals("CRITICAL", a.getSeverity(), "55 >= 5 x 10");
        assertEquals(55, a.getEventCount());
    }

    @Test
    void acknowledgedAlertStaysQuietUnlessTheSpikeDoubles() {
        SecurityAlertService s = service(false);
        events("SECURITY_REPORTED_NOT_ME", 3, "1.1.1.1", null);
        SecurityAlert first = s.check().get(0);
        s.acknowledge(first.getId(), "admin1", "Paused new recipients");
        assertThrows(IllegalArgumentException.class, () -> s.acknowledge(first.getId(), "admin2", ""), "only once");
        assertTrue(s.check().isEmpty(), "same level: stays quiet");
        events("SECURITY_REPORTED_NOT_ME", 3, "1.1.1.1", null);
        assertEquals(1, s.check().size(), "doubled: new alert");
        assertEquals(2, alerts.rows.size());
        clock.plus(Duration.ofMinutes(6));
        assertTrue(s.summary().get("openAlerts").equals(1));
    }

    @Test
    void oldEventsOutsideTheFiveMinuteWindowDoNotCount() {
        events("UPLOAD_BLOCKED_MALICIOUS", 10, "1.1.1.1", null);
        clock.plus(Duration.ofMinutes(6));
        assertTrue(service(false).check().isEmpty());
    }

    @Test
    void thresholdsCanBeChangedInProperties() {
        props.put("failed-logins", 100);
        events("FAILED_LOGIN", 50, "1.1.1.1", null);
        assertTrue(service(false).check().isEmpty());
    }

    @Test
    void rateLimiterRefusalsAreCountedInMemory() {
        for (int i = 0; i < 60; i++) counter.record("RATE_LIMITED", "ip:203.0.113.9");
        SecurityAlert a = service(false).check().get(0);
        assertEquals("RATE_LIMITED", a.getAlertType());
        assertTrue(a.getDetails().contains("ip:203.0.113.9 (60)"));
    }

    @Test
    void missingOrOldBackupRaisesAnAlertAndAFreshOneDoesNot() throws Exception {
        SecurityAlertService s = service(true);
        assertEquals("BACKUP_STALE", s.check().get(0).getAlertType(), "no backup at all");

        Files.writeString(backupDir.resolve("LAST_BACKUP"), "created_at_epoch=" + clock.now.getEpochSecond()
                + "\nfile=webdisplay-x.sql.gz.enc\nsize_bytes=1234\nverified=yes\n");
        assertTrue(s.check().isEmpty(), "fresh verified backup");
        SecurityAlert closed = alerts.all().get(0);
        assertEquals(SecurityAlert.ACKNOWLEDGED, closed.getStatus(), "backup alert closes by itself");
        assertEquals("system", closed.getAcknowledgedBy());
        assertFalse(new BackupStatusService(backupDir, true, 26, clock).status().stale());

        clock.plus(Duration.ofHours(27));
        assertEquals("BACKUP_STALE", s.check().get(0).getAlertType(), "27 hours old");

        Files.writeString(backupDir.resolve("LAST_BACKUP"), "created_at_epoch=" + clock.now.getEpochSecond()
                + "\nfile=x\nsize_bytes=1\nverified=no\n");
        assertTrue(new BackupStatusService(backupDir, true, 26, clock).status().stale(), "unverified counts as stale");
        assertFalse(new BackupStatusService(backupDir, false, 26, clock).status().stale(), "monitoring off");

        Files.writeString(backupDir.resolve("LAST_BACKUP"), "created_at_epoch=" + clock.now.getEpochSecond()
                + "\nfile=x\nsize_bytes=1\nverified=yes\ndocuments_missing=2\n");
        BackupStatusService.Status incomplete = new BackupStatusService(backupDir, true, 26, clock).status();
        assertTrue(incomplete.stale(), "documents missing from the backup count as a problem");
        assertTrue(incomplete.message().contains("2 customer document(s)"), incomplete.message());
    }
}
