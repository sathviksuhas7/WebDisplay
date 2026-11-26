package com.epdcl.webdisplay.service.security.upload;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.entity.User;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Issue 3: storage failures while recording an incident are reported, never hidden. */
class UploadIncidentRecorderTest {

    /** AuditService that either records in memory or fails like a database outage. */
    static final class FakeAudit extends AuditService {
        final boolean fail;
        final List<String> actions = new ArrayList<>();

        FakeAudit(boolean fail) {
            super(null, null);
            this.fail = fail;
        }

        @Override
        public void recordSecurityEvent(User user, String action, String details, HttpServletRequest request) {
            if (fail) throw new IllegalStateException("simulated database outage");
            actions.add(action);
        }
    }

    private static UploadInspectionReport maliciousReport() {
        return new UploadInspector().inspect("#!/bin/sh\necho test\n".getBytes(), "Aadhaar.pdf", "application/pdf");
    }

    @Test
    void bothStoresFailingReturnsFalse(@TempDir Path tmp) throws Exception {
        Path notADirectory = Files.writeString(tmp.resolve("blocked"), "a file where the folder should be");
        FakeAudit audit = new FakeAudit(true);
        UploadIncidentRecorder recorder = new UploadIncidentRecorder(audit, notADirectory.toString(), "", 1024, 3, 60, 30);
        UploadInspectionReport report = maliciousReport();
        assertEquals(ThreatLevel.MALICIOUS, report.verdict());

        assertFalse(recorder.recordRejection("UPL-20261125-101530-AAAAAA", report, "x".getBytes(), "test"),
                "must report that nothing durable was stored");
    }

    @Test
    void onlyAuditWorkingStillCountsAsRecorded(@TempDir Path tmp) throws Exception {
        Path notADirectory = Files.writeString(tmp.resolve("blocked"), "x");
        FakeAudit audit = new FakeAudit(false);
        UploadIncidentRecorder recorder = new UploadIncidentRecorder(audit, notADirectory.toString(), "", 1024, 3, 60, 30);
        assertTrue(recorder.recordRejection("UPL-20261125-101530-BBBBBB", maliciousReport(), "x".getBytes(), "test"));
        assertEquals(List.of("UPLOAD_BLOCKED_MALICIOUS"), audit.actions);
    }

    @Test
    void onlyReportWorkingStillCountsAsRecorded(@TempDir Path tmp) throws Exception {
        UploadIncidentRecorder recorder = new UploadIncidentRecorder(new FakeAudit(true), tmp.resolve("q").toString(),
                "", 1024, 3, 60, 30);
        assertTrue(recorder.recordRejection("UPL-20261125-101530-CCCCCC", maliciousReport(), "x".getBytes(), "test"));
        assertTrue(Files.exists(tmp.resolve("q").resolve("UPL-20261125-101530-CCCCCC.json")));
        assertTrue(Files.exists(tmp.resolve("q").resolve("UPL-20261125-101530-CCCCCC.sample.enc")));
    }
}
