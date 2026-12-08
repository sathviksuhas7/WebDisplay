package com.epdcl.webdisplay.service.scheduler;

import com.epdcl.webdisplay.entity.ScheduledJob;
import com.epdcl.webdisplay.entity.ScheduledJobRun;
import com.epdcl.webdisplay.repo.ScheduledJobRepository;
import com.epdcl.webdisplay.repo.ScheduledJobRunRepository;
import com.epdcl.webdisplay.testsupport.CrashingClaimHook;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Against the real MySQL database: a crash between claiming a job and writing its
 * history row must undo the claim (one transaction), so the run is neither lost
 * nor left locked, and it then runs normally exactly once.
 */
@SpringBootTest(properties = {
        "app.document.upload-dir=${java.io.tmpdir}/webdisplay-test/id-documents",
        "app.document.quarantine.dir=${java.io.tmpdir}/webdisplay-test/quarantine",
        "app.document.encryption.key-file=${java.io.tmpdir}/webdisplay-test/keys/document.key",
        "app.backup.monitor=false",
        "app.alerts.enabled=false",
        "app.scheduler.test-hook=true",
        "app.scheduler.tick-ms=3600000",
        "app.scheduler.server-id=tx-test"
})
class ClaimTransactionMySqlTest {

    @Autowired DynamicSchedulerService scheduler;
    @Autowired ScheduledJobRepository jobs;
    @Autowired ScheduledJobRunRepository runs;
    @Autowired DbClock db;

    @AfterEach
    void clean() {
        CrashingClaimHook.failNext = false;
        runs.deleteAll();
        jobs.deleteAll();
    }

    private ScheduledJob dueOneTimeJob(LocalDateTime due) {
        Map<String, Object> body = new HashMap<>(Map.of("name", "Tx test", "jobType", "TRANSACTION_SUMMARY",
                "scheduleType", "ONCE", "runAt", db.now().plusMinutes(10).withSecond(0).withNano(0).toString(),
                "params", Map.of("hours", "24")));
        ScheduledJob j = scheduler.save(null, body, "admin1");
        j.setRunAt(due);          // make it due now
        j.setNextRunAt(due);
        return jobs.save(j);
    }

    private List<ScheduledJobRun> runsOf(Long jobId) {
        return runs.findAll().stream().filter(r -> r.getJobId().equals(jobId)).toList();
    }

    private ScheduledJobRun waitFinished(Long jobId) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            List<ScheduledJobRun> rs = runsOf(jobId);
            if (rs.size() == 1 && !"RUNNING".equals(rs.get(0).getStatus())) return rs.get(0);
            Thread.sleep(100);
        }
        fail("run did not finish: " + runsOf(jobId).size() + " rows");
        return null;
    }

    @Test
    void aCrashBetweenClaimAndHistoryUndoesTheClaimAndTheOneTimeJobStillRunsOnce() throws Exception {
        LocalDateTime due = db.now().minusSeconds(5).withNano(0);
        ScheduledJob j = dueOneTimeJob(due);

        CrashingClaimHook.failNext = true;
        scheduler.tick();                                   // claims, then "crashes" before the history row

        ScheduledJob after = jobs.findById(j.getId()).orElseThrow();
        assertEquals(due, after.getNextRunAt(), "claim undone: the one-time job is still due, not lost");
        assertNull(after.getRunningToken(), "not left locked");
        assertTrue(runsOf(j.getId()).isEmpty(), "no half-written history");

        scheduler.tick();                                   // next check: runs normally
        ScheduledJobRun r = waitFinished(j.getId());
        assertEquals("SUCCESS", r.getStatus());
        assertEquals(due, r.getScheduledFor());
        ScheduledJob done = jobs.findById(j.getId()).orElseThrow();
        assertNull(done.getNextRunAt(), "now completed");
        assertNull(done.getRunningToken());
        scheduler.tick();
        Thread.sleep(500);
        assertEquals(1, runsOf(j.getId()).size(), "ran exactly once");
    }

    @Test
    void aCrashWhileRecordingAMissedRunUndoesItAndItIsRecordedOnce() {
        LocalDateTime due = db.now().minusMinutes(30).withNano(0); // far past the 5-minute grace
        ScheduledJob j = dueOneTimeJob(due);

        CrashingClaimHook.failNext = true;
        scheduler.tick();
        assertEquals(due, jobs.findById(j.getId()).orElseThrow().getNextRunAt(), "not moved on without a record");
        assertTrue(runsOf(j.getId()).isEmpty());

        scheduler.tick();
        List<ScheduledJobRun> rs = runsOf(j.getId());
        assertEquals(1, rs.size());
        assertEquals("MISSED", rs.get(0).getStatus());
        assertNull(jobs.findById(j.getId()).orElseThrow().getNextRunAt());
    }

    @Test
    void aCrashDuringRunNowLeavesTheJobUnlocked() throws Exception {
        ScheduledJob j = dueOneTimeJob(db.now().plusMinutes(10).withSecond(0).withNano(0));
        CrashingClaimHook.failNext = true;
        assertThrows(IllegalStateException.class, () -> scheduler.runNow(j.getId(), "admin1"));
        assertNull(jobs.findById(j.getId()).orElseThrow().getRunningToken(), "not left locked");
        assertTrue(runsOf(j.getId()).isEmpty());

        assertTrue(scheduler.runNow(j.getId(), "admin1"));
        assertEquals("SUCCESS", waitFinished(j.getId()).getStatus());
    }
}
