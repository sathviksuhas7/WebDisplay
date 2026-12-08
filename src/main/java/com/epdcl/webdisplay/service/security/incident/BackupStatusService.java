package com.epdcl.webdisplay.service.security.incident;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/**
 * Reads the status file that ops/backup.sh writes after every successful,
 * verified backup ({backup dir}/LAST_BACKUP), so the admin dashboard and the
 * alert monitor know when the last good backup was taken.
 */
@Service
public class BackupStatusService {

    public record Status(boolean monitored, boolean found, Instant lastBackupAt, String file,
                         long sizeBytes, boolean stale, String message) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("monitored", monitored);
            m.put("found", found);
            m.put("lastBackupAt", lastBackupAt == null ? "" : lastBackupAt.toString());
            m.put("file", file == null ? "" : file);
            m.put("sizeBytes", sizeBytes);
            m.put("stale", stale);
            m.put("message", message);
            return m;
        }
    }

    private final Path dir;
    private final boolean monitor;
    private final long maxAgeHours;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public BackupStatusService(@Value("${app.backup.dir:${user.home}/webdisplay-backups}") String dir,
                               @Value("${app.backup.monitor:true}") boolean monitor,
                               @Value("${app.backup.max-age-hours:26}") long maxAgeHours) {
        this(Path.of(dir), monitor, maxAgeHours, Clock.systemUTC());
    }

    public BackupStatusService(Path dir, boolean monitor, long maxAgeHours, Clock clock) {
        this.dir = dir;
        this.monitor = monitor;
        this.maxAgeHours = maxAgeHours;
        this.clock = clock;
    }

    static String ago(Duration age) {
        long m = Math.max(0, age.toMinutes());
        if (m < 1) return "less than a minute ago";
        if (m < 120) return m + (m == 1 ? " minute ago" : " minutes ago");
        long h = age.toHours();
        return h + " hours ago";
    }

    public Status status() {
        if (!monitor) {
            return new Status(false, false, null, null, 0, false, "Backup monitoring is turned off.");
        }
        Path f = dir.resolve("LAST_BACKUP");
        if (!Files.isRegularFile(f)) {
            return new Status(true, false, null, null, 0, true,
                    "No verified backup found in " + dir + ". Run ops/backup.sh (see docs/INCIDENT-RUNBOOK.md).");
        }
        Properties p = new Properties();
        try {
            p.load(new java.io.StringReader(Files.readString(f, StandardCharsets.UTF_8)));
            Instant at = Instant.ofEpochSecond(Long.parseLong(p.getProperty("created_at_epoch", "0").trim()));
            long size = Long.parseLong(p.getProperty("size_bytes", "0").trim());
            boolean verified = "yes".equalsIgnoreCase(p.getProperty("verified", "").trim());
            int missing = Integer.parseInt(p.getProperty("documents_missing", "0").trim());
            Duration age = Duration.between(at, Instant.now(clock));
            boolean stale = !verified || missing > 0 || age.toHours() >= maxAgeHours;
            String msg = !verified ? "The last backup was not verified."
                    : missing > 0 ? "The last backup is incomplete: " + missing + " customer document(s) the database "
                            + "refers to were missing from the documents folder (listed in the backup's manifest)."
                    : stale ? "The last verified backup is " + age.toHours() + " hours old (limit " + maxAgeHours + " h)."
                    : "Last verified backup " + ago(age) + ".";
            return new Status(true, true, at, p.getProperty("file", ""), size, stale, msg);
        } catch (IOException | RuntimeException ex) {
            return new Status(true, false, null, null, 0, true, "The backup status file could not be read: " + ex.getMessage());
        }
    }
}
