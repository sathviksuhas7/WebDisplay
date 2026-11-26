package com.epdcl.webdisplay.service.security.upload;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.entity.User;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Records every refused upload so you know exactly what was attempted:
 *
 *  1. Audit log row (written in its own transaction, so it is kept even though
 *     the upload itself fails and its transaction rolls back).
 *  2. One structured line in the application log (picked up by ELK) -
 *     MALICIOUS at ERROR level so it can trigger alerts.
 *  3. A full JSON incident report in the quarantine folder.
 *  4. For SUSPICIOUS/MALICIOUS files, the original file, encrypted.
 *
 * It also locks uploads for a user (or IP if not signed in) who sends several
 * malicious/suspicious files in a short time.
 */
@Component
public class UploadIncidentRecorder implements UploadIncidentSink {

    private static final Logger log = LoggerFactory.getLogger("UPLOAD_SECURITY");

    private final AuditService auditService;
    private final UploadQuarantine quarantine;
    private final int lockoutThreshold;
    private final Duration lockoutWindow;
    private final Duration lockoutDuration;
    private final Map<String, Deque<Instant>> incidents = new ConcurrentHashMap<>();
    private final Map<String, Instant> lockedUntil = new ConcurrentHashMap<>();

    public UploadIncidentRecorder(
            AuditService auditService,
            @Value("${app.document.quarantine.dir:${user.home}/webdisplay-secure-storage/quarantine}") String dir,
            @Value("${app.document.quarantine.key:}") String key,
            @Value("${app.document.quarantine.max-total-mb:1024}") long maxTotalMb,
            @Value("${app.document.lockout.threshold:3}") int lockoutThreshold,
            @Value("${app.document.lockout.window-minutes:60}") long windowMinutes,
            @Value("${app.document.lockout.duration-minutes:30}") long durationMinutes) {
        this.auditService = auditService;
        this.quarantine = new UploadQuarantine(Path.of(dir), key, maxTotalMb * 1024 * 1024);
        this.lockoutThreshold = Math.max(1, lockoutThreshold);
        this.lockoutWindow = Duration.ofMinutes(windowMinutes);
        this.lockoutDuration = Duration.ofMinutes(durationMinutes);
    }

    public UploadQuarantine quarantine() {
        return quarantine;
    }

    /** The staff test endpoint (disabled in production) is not counted towards lockouts. */
    private static boolean isSecurityTest(String purpose) {
        return com.epdcl.webdisplay.service.security.DocumentSecurityService.PURPOSE_SECURITY_TEST.equals(purpose);
    }

    @Override
    public void checkAllowed(String purpose) {
        if (isSecurityTest(purpose)) return;
        Who who = who();
        Instant until = lockedUntil.get(who.key);
        if (until != null && Instant.now().isBefore(until)) {
            long minutes = Math.max(1, Duration.between(Instant.now(), until).toMinutes());
            log.warn("UPLOAD_LOCKOUT_ENFORCED user={} ip={} purpose={} until={}", who.username, who.ip, purpose, until);
            auditService.recordSecurityEvent(who.user, "UPLOAD_LOCKOUT_ENFORCED",
                    "Upload refused: uploader is locked after repeated malicious uploads (until " + until + ").",
                    who.request);
            throw new UploadRejectedException("Uploads are temporarily blocked on your account because several "
                    + "unsafe files were received. Please try again in " + minutes + " minutes or contact the bank.",
                    null, null);
        }
        if (until != null) lockedUntil.remove(who.key);
    }

    @Override
    public boolean recordRejection(String reference, UploadInspectionReport report, byte[] original, String purpose) {
        Who who = who();
        ThreatLevel verdict = report.verdict();
        String summary = summary(reference, report, purpose);
        String action = switch (verdict) {
            case MALICIOUS -> "UPLOAD_BLOCKED_MALICIOUS";
            case SUSPICIOUS -> "UPLOAD_BLOCKED_SUSPICIOUS";
            case INVALID -> "UPLOAD_REJECTED_INVALID";
        };
        String findings = report.blockingFindings().stream().map(f -> f.code() + "[" + f.level() + "]")
                .collect(Collectors.joining(","));

        // 1. Encrypted copy of the file (security incidents only).
        String sampleStatus;
        boolean sampleStored = false;
        if (verdict.isSecurityIncident()) {
            sampleStatus = quarantine.storeSample(reference, original);
            sampleStored = sampleStatus.startsWith("STORED");
        } else {
            sampleStatus = "not kept (not a security incident)";
        }

        // 2. Full incident report.
        Map<String, Object> whoFields = new LinkedHashMap<>();
        whoFields.put("userId", who.user == null ? null : who.user.getId());
        whoFields.put("username", who.username);
        whoFields.put("role", who.user == null || who.user.getRole() == null ? null : who.user.getRole().name());
        whoFields.put("ipAddress", who.ip);
        whoFields.put("forwardedFor", who.forwardedFor);
        whoFields.put("userAgent", who.userAgent);
        whoFields.put("requestPath", who.path);
        boolean reportStored = false;
        String reportError = null;
        try {
            quarantine.storeReport(reference, IncidentJson.build(reference, report, purpose, whoFields, sampleStatus));
            reportStored = true;
        } catch (IOException | RuntimeException ex) {
            reportError = ex.toString();
        }

        // 3. Audit row (own transaction).
        boolean auditStored = false;
        String auditError = null;
        try {
            auditService.recordSecurityEvent(who.user, action, summary, who.request);
            auditStored = true;
        } catch (RuntimeException ex) {
            auditError = ex.toString();
        }

        // 4. Application log line (ELK) - always written, and it states what was stored.
        String line = "UPLOAD_SECURITY_EVENT ref=" + reference + " verdict=" + verdict + " action=" + action
                + " user=" + who.username + " ip=" + who.ip + " purpose=\"" + purpose + "\" file=\""
                + UploadInspector.excerpt(report.originalFilename()) + "\" size=" + report.size()
                + " sha256=" + report.sha256() + " actualType=\"" + report.actualType() + "\" antivirus=\""
                + report.antivirusResult() + "\" findings=" + findings
                + " stored=[report=" + reportStored + ",audit=" + auditStored + ",sample="
                + (verdict.isSecurityIncident() ? sampleStored : "n/a") + "]";
        switch (verdict) {
            case MALICIOUS -> log.error("SECURITY ALERT {}", line);
            case SUSPICIOUS -> log.warn(line);
            case INVALID -> log.info(line);
        }

        // 5. Make every storage failure loud.
        if (!reportStored && !auditStored) {
            // Nothing durable: the log is the only trace, so it carries the full details.
            log.error("SECURITY ALERT UPLOAD_INCIDENT_NOT_RECORDED ref={} - incident report and audit row BOTH failed "
                            + "(report: {}; audit: {}). Full details follow so the incident is not lost: {}",
                    reference, reportError, auditError, summary);
        } else if (!reportStored || !auditStored) {
            log.error("SECURITY ALERT UPLOAD_INCIDENT_PARTIALLY_RECORDED ref={} report={} audit={} (report error: {}; "
                    + "audit error: {})", reference, reportStored, auditStored, reportError, auditError);
        }
        if (verdict.isSecurityIncident() && !sampleStored) {
            log.error("SECURITY ALERT UPLOAD_SAMPLE_NOT_QUARANTINED ref={} - {}", reference, sampleStatus);
        }

        if (verdict.isSecurityIncident() && !isSecurityTest(purpose)) {
            registerIncident(who, reference);
        }
        return reportStored || auditStored;
    }

    @Override
    public void recordAccepted(UploadInspectionReport report, String purpose) {
        Who who = who();
        log.info("UPLOAD_ACCEPTED user={} ip={} purpose=\"{}\" type=\"{}\" size={} sha256={} notes={}",
                who.username, who.ip, purpose, report.actualType(), report.size(), report.sha256(),
                report.notes().stream().map(UploadFinding::code).toList());
    }

    public List<String> latestReports(int limit) throws IOException {
        return quarantine.latestReports(limit);
    }

    public Optional<String> report(String reference) throws IOException {
        return quarantine.report(reference);
    }

    // ------------------------------------------------------------- helpers

    private void registerIncident(Who who, String reference) {
        Instant now = Instant.now();
        Deque<Instant> times = incidents.computeIfAbsent(who.key, k -> new ArrayDeque<>());
        int count;
        synchronized (times) {
            times.addLast(now);
            while (!times.isEmpty() && times.peekFirst().isBefore(now.minus(lockoutWindow))) times.removeFirst();
            count = times.size();
        }
        if (count >= lockoutThreshold) {
            Instant until = now.plus(lockoutDuration);
            lockedUntil.put(who.key, until);
            String detail = count + " unsafe uploads within " + lockoutWindow.toMinutes() + " minutes (latest "
                    + reference + "). Uploads locked until " + until + ".";
            log.error("SECURITY ALERT UPLOAD_ABUSE_LOCKOUT user={} ip={} {}", who.username, who.ip, detail);
            try {
                auditService.recordSecurityEvent(who.user, "UPLOAD_ABUSE_LOCKOUT", detail, who.request);
            } catch (RuntimeException ex) {
                log.error("Could not write lockout audit row: {}", ex.toString());
            }
        }
    }

    /** Short version for the audit table (max 1000 characters). */
    static String summary(String reference, UploadInspectionReport r, String purpose) {
        StringBuilder sb = new StringBuilder();
        sb.append("Ref ").append(reference).append(" | ").append(r.verdict()).append(" | ").append(purpose)
                .append(" | file \"").append(UploadInspector.excerpt(r.originalFilename())).append("\" ")
                .append(r.size()).append(" bytes, sha256 ").append(r.sha256(), 0, 16).append("...")
                .append(" | claimed ").append(r.claimedType()).append(", actually ").append(r.actualType())
                .append(" | antivirus: ").append(r.antivirusResult()).append(" | ");
        for (UploadFinding f : r.blockingFindings()) {
            sb.append(f.code()).append(": ").append(f.title());
            if (f.evidence() != null && !f.evidence().isBlank()) {
                sb.append(" [").append(f.evidence(), 0, Math.min(60, f.evidence().length())).append("]");
            }
            sb.append("; ");
        }
        return sb.length() > 1000 ? sb.substring(0, 997) + "..." : sb.toString();
    }

    private record Who(User user, String username, String ip, String forwardedFor, String userAgent, String path,
                       String key, HttpServletRequest request) { }

    private static Who who() {
        HttpServletRequest request = null;
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servlet) request = servlet.getRequest();
        User user = null;
        if (request != null) {
            HttpSession session = request.getSession(false);
            if (session != null && session.getAttribute("loggedInUser") instanceof User u) user = u;
        }
        String ip = request == null ? "unknown" : request.getRemoteAddr();
        String ua = request == null ? null : request.getHeader("User-Agent");
        String fwd = request == null ? null : request.getHeader("X-Forwarded-For");
        String path = request == null ? null : request.getRequestURI();
        String username = user == null ? "anonymous" : user.getUsername();
        String key = user == null ? "ip:" + ip : "user:" + user.getId();
        return new Who(user, username, ip, fwd, ua == null ? null : ua.substring(0, Math.min(300, ua.length())),
                path, key, request);
    }
}
