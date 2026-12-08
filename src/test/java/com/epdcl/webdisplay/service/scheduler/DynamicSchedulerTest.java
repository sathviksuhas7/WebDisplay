package com.epdcl.webdisplay.service.scheduler;

import com.epdcl.webdisplay.controller.AdminSchedulerController;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.ScheduledJob;
import com.epdcl.webdisplay.entity.ScheduledJobRun;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.repo.ScheduledJobRepository;
import com.epdcl.webdisplay.repo.ScheduledJobRunRepository;
import com.epdcl.webdisplay.repo.UserRepository;
import com.epdcl.webdisplay.service.scheduler.jobs.SendMessageJob;
import com.epdcl.webdisplay.testsupport.Fakes;

import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.server.ResponseStatusException;

import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** Dynamic job scheduler: timing, validation, run-once claiming, failures, missed runs, restarts. */
class DynamicSchedulerTest {

    /** A clock the test moves forward by hand. */
    static final class TestClock extends Clock {
        Instant now;
        TestClock(LocalDateTime start) { now = start.atZone(ZoneId.systemDefault()).toInstant(); }
        void set(LocalDateTime t) { now = t.atZone(ZoneId.systemDefault()).toInstant(); }
        @Override public ZoneId getZone() { return ZoneId.systemDefault(); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    /** A job type that counts its runs and can be told to fail. */
    static final class CountingJob implements JobType {
        final AtomicInteger runs = new AtomicInteger();
        boolean fail;
        @Override public String key() { return "COUNT"; }
        @Override public String label() { return "Counting job"; }
        @Override public String description() { return "test"; }
        @Override public List<Param> params() { return List.of(new Param("note", "Note", "text", true, 10, "")); }
        Consumer<JobContext> during = ctx -> { };
        @Override public String run(Map<String, String> params, JobContext ctx) {
            runs.incrementAndGet();
            during.accept(ctx);
            ctx.ensureOwner();
            if (fail) throw new IllegalStateException("gateway down");
            return "ran with " + params.get("note");
        }
    }

    static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 1, 0, 50);

    final Fakes.Table<ScheduledJob> jobRows = new Fakes.Table<>();
    final Fakes.Table<ScheduledJobRun> runRows = new Fakes.Table<>();
    final TestClock clock = new TestClock(T0);
    final CountingJob counting = new CountingJob();
    final ScheduledJobRepository jobs;
    final ScheduledJobRunRepository runs;

    DynamicSchedulerTest() {
        jobRows.on("findByEnabledTrueAndNextRunAtLessThanEqual", a -> jobRows.all().stream()
                        .filter(j -> j.isEnabled() && j.getNextRunAt() != null && !j.getNextRunAt().isAfter((LocalDateTime) a[0])).toList())
                .on("findAllByOrderByIdAsc", a -> jobRows.all())
                .on("claim", a -> {
                    ScheduledJob j = jobRows.rows.get(a[0]);
                    if (j == null || !j.isEnabled() || !Objects.equals(j.getNextRunAt(), a[1]) || j.getRunningToken() != null) return 0;
                    j.setNextRunAt((LocalDateTime) a[2]);
                    j.setRunningToken((String) a[3]);
                    j.setRunningSince((LocalDateTime) a[4]);
                    j.setRunningOn((String) a[5]);
                    return 1;
                })
                .on("skipMissed", a -> {
                    ScheduledJob j = jobRows.rows.get(a[0]);
                    if (j == null || !j.isEnabled() || !Objects.equals(j.getNextRunAt(), a[1]) || j.getRunningToken() != null) return 0;
                    j.setNextRunAt((LocalDateTime) a[2]);
                    j.setLastStatus("MISSED");
                    j.setLastMessage((String) a[3]);
                    return 1;
                })
                .on("claimManual", a -> {
                    ScheduledJob j = jobRows.rows.get(a[0]);
                    if (j.getRunningToken() != null) return 0;
                    j.setRunningToken((String) a[1]);
                    j.setRunningSince((LocalDateTime) a[2]);
                    j.setRunningOn((String) a[3]);
                    return 1;
                })
                .on("finish", a -> {
                    ScheduledJob j = jobRows.rows.get(a[0]);
                    if (j == null || !Objects.equals(j.getRunningToken(), a[1])) return 0;
                    j.setRunningToken(null);
                    j.setRunningSince(null);
                    j.setRunningOn(null);
                    j.setLastRunAt((LocalDateTime) a[2]);
                    j.setLastStatus((String) a[3]);
                    j.setLastMessage((String) a[4]);
                    return 1;
                })
                .on("releaseOrphans", a -> {
                    int n = 0;
                    for (ScheduledJob j : jobRows.all()) {
                        if (j.getRunningToken() != null && j.getRunningSince().isBefore((LocalDateTime) a[0])
                                && runRows.all().stream().noneMatch(r -> j.getRunningToken().equals(r.getLeaseToken()) && "RUNNING".equals(r.getStatus()))) {
                            j.setRunningToken(null);
                            j.setRunningSince(null);
                            j.setRunningOn(null);
                            n++;
                        }
                    }
                    return n;
                });
        runRows.on("findTop50ByJobIdOrderByStartedAtDesc", a -> runRows.all().stream().filter(r -> r.getJobId().equals(a[0])).toList())
                .on("findTop50ByOrderByStartedAtDesc", a -> runRows.all())
                .on("findByStatusAndServer", a -> runRows.all().stream()
                        .filter(r -> r.getStatus().equals(a[0]) && r.getServer().equals(a[1])).toList())
                .on("findByStatusAndHeartbeatAtBefore", a -> runRows.all().stream()
                        .filter(r -> r.getStatus().equals(a[0]) && r.getHeartbeatAt() != null && r.getHeartbeatAt().isBefore((LocalDateTime) a[1])).toList())
                .on("countByIdAndStatusAndLeaseToken", a -> {
                    ScheduledJobRun r = runRows.rows.get(a[0]);
                    return r != null && r.getStatus().equals(a[1]) && r.getLeaseToken().equals(a[2]) ? 1L : 0L;
                })
                .on("heartbeat", a -> {
                    ScheduledJobRun r = runRows.rows.get(a[0]);
                    if (r == null || !"RUNNING".equals(r.getStatus()) || !r.getLeaseToken().equals(a[1])) return 0;
                    r.setHeartbeatAt((LocalDateTime) a[2]);
                    return 1;
                })
                .on("complete", a -> {
                    ScheduledJobRun r = runRows.rows.get(a[0]);
                    if (r == null || !"RUNNING".equals(r.getStatus()) || !r.getLeaseToken().equals(a[1])) return 0;
                    r.setStatus((String) a[2]);
                    r.setFinishedAt((LocalDateTime) a[3]);
                    r.setMessage((String) a[4]);
                    return 1;
                })
                .on("failExpired", a -> {
                    ScheduledJobRun r = runRows.rows.get(a[0]);
                    if (r == null || !"RUNNING".equals(r.getStatus()) || !r.getLeaseToken().equals(a[1])
                            || !r.getHeartbeatAt().isBefore((LocalDateTime) a[2])) return 0;
                    r.setStatus("FAILED");
                    r.setFinishedAt((LocalDateTime) a[3]);
                    r.setMessage((String) a[4]);
                    return 1;
                })
                .on("failAfterRestart", a -> {
                    ScheduledJobRun r = runRows.rows.get(a[0]);
                    if (r == null || !"RUNNING".equals(r.getStatus()) || !r.getLeaseToken().equals(a[1]) || !r.getServer().equals(a[2])) return 0;
                    r.setStatus("FAILED");
                    r.setFinishedAt((LocalDateTime) a[3]);
                    r.setMessage((String) a[4]);
                    return 1;
                });
        jobs = Fakes.repository(ScheduledJobRepository.class, jobRows);
        runs = Fakes.repository(ScheduledJobRunRepository.class, runRows);
    }

    LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.now, ZoneId.systemDefault());
    }

    /** heartbeat every 30 s, dead after 120 s; the database clock is the test clock. */
    DynamicSchedulerService service(String server, JobType... types) {
        return new DynamicSchedulerService(jobs, runs, List.of(types), this::now, TransactionOperations.withoutTransaction(), id -> { }, true, 5, 30, 120, server, false);
    }

    /** A run left RUNNING by a server that died (no live process behind it). */
    ScheduledJobRun deadRun(ScheduledJob job, String server, LocalDateTime lastHeartbeat) {
        String token = UUID.randomUUID().toString();
        ScheduledJob row = jobRows.rows.get(job.getId());
        row.setRunningToken(token);
        row.setRunningSince(lastHeartbeat);
        row.setRunningOn(server);
        ScheduledJobRun r = new ScheduledJobRun();
        r.setJobId(job.getId());
        r.setJobName(job.getName());
        r.setJobType(job.getJobType());
        r.setStartedAt(lastHeartbeat);
        r.setHeartbeatAt(lastHeartbeat);
        r.setStatus("RUNNING");
        r.setServer(server);
        r.setTriggeredBy("schedule");
        r.setLeaseToken(token);
        return runRows.save(r);
    }

    static Map<String, Object> body(String scheduleType, String value) {
        Map<String, Object> b = new HashMap<>();
        b.put("name", "Test job");
        b.put("jobType", "COUNT");
        b.put("params", Map.of("note", "hi"));
        b.put("scheduleType", scheduleType);
        b.put(switch (scheduleType) { case "ONCE" -> "runAt"; case "DAILY" -> "timeOfDay"; default -> "intervalMinutes"; }, value);
        return b;
    }

    List<ScheduledJobRun> runsOf(String status) {
        return runRows.all().stream().filter(r -> r.getStatus().equals(status)).toList();
    }

    // ------------------------------------------------------------------ timing

    @Test
    void nextRunTimes() {
        ScheduledJob daily = new ScheduledJob();
        daily.setScheduleType("DAILY");
        daily.setTimeOfDay("01:00");
        assertEquals(LocalDateTime.of(2026, 12, 1, 1, 0), DynamicSchedulerService.nextRun(daily, T0));
        assertEquals(LocalDateTime.of(2026, 12, 2, 1, 0), DynamicSchedulerService.nextRun(daily, LocalDateTime.of(2026, 12, 1, 1, 0)));

        ScheduledJob every = new ScheduledJob();
        every.setScheduleType("EVERY_MINUTES");
        every.setIntervalMinutes(15);
        assertEquals(LocalDateTime.of(2026, 12, 1, 1, 0), DynamicSchedulerService.nextRun(every, T0));
        assertEquals(LocalDateTime.of(2026, 12, 1, 1, 15), DynamicSchedulerService.nextRun(every, LocalDateTime.of(2026, 12, 1, 1, 0)));
        assertEquals(LocalDateTime.of(2026, 12, 2, 0, 0), DynamicSchedulerService.nextRun(every, LocalDateTime.of(2026, 12, 1, 23, 50)));
        every.setIntervalMinutes(7); // does not divide the day: restarts from midnight each day
        assertEquals(LocalDateTime.of(2026, 12, 2, 0, 0), DynamicSchedulerService.nextRun(every, LocalDateTime.of(2026, 12, 1, 23, 58)));

        ScheduledJob once = new ScheduledJob();
        once.setScheduleType("ONCE");
        once.setRunAt(LocalDateTime.of(2026, 12, 1, 1, 0));
        assertEquals(once.getRunAt(), DynamicSchedulerService.nextRun(once, T0));
        assertNull(DynamicSchedulerService.nextRun(once, once.getRunAt()));
    }

    // ------------------------------------------------------------------ validation

    @Test
    void badInputIsRefusedWithAClearMessage() {
        DynamicSchedulerService s = service("srv1", counting);
        Map<String, Object> noName = body("DAILY", "01:00");
        noName.put("name", " ");
        assertEquals("Name is required (up to 100 characters).",
                assertThrows(IllegalArgumentException.class, () -> s.save(null, noName, "admin1")).getMessage());
        Map<String, Object> badType = body("DAILY", "01:00");
        badType.put("jobType", "RM_RF");
        assertThrows(IllegalArgumentException.class, () -> s.save(null, badType, "admin1"));
        Map<String, Object> noParam = body("DAILY", "01:00");
        noParam.put("params", Map.of());
        assertEquals("Note is required.", assertThrows(IllegalArgumentException.class, () -> s.save(null, noParam, "admin1")).getMessage());
        Map<String, Object> longParam = body("DAILY", "01:00");
        longParam.put("params", Map.of("note", "x".repeat(11)));
        assertThrows(IllegalArgumentException.class, () -> s.save(null, longParam, "admin1"));
        assertThrows(IllegalArgumentException.class, () -> s.save(null, body("ONCE", "2026-12-01T00:10"), "admin1"), "past");
        assertThrows(IllegalArgumentException.class, () -> s.save(null, body("ONCE", "2028-12-01T00:10"), "admin1"), "over a year");
        assertThrows(IllegalArgumentException.class, () -> s.save(null, body("ONCE", "tomorrow"), "admin1"));
        assertThrows(IllegalArgumentException.class, () -> s.save(null, body("DAILY", "25:99"), "admin1"));
        assertThrows(IllegalArgumentException.class, () -> s.save(null, body("EVERY_MINUTES", "0"), "admin1"));
        assertThrows(IllegalArgumentException.class, () -> s.save(null, body("EVERY_MINUTES", "1441"), "admin1"));
        Map<String, Object> noWhen = body("DAILY", "01:00");
        noWhen.put("scheduleType", "HOURLY");
        assertThrows(IllegalArgumentException.class, () -> s.save(null, noWhen, "admin1"));
        assertTrue(jobRows.rows.isEmpty(), "nothing saved");
    }

    @Test
    void sendMessageJobChecksTheUserExists() {
        Fakes.Table<User> userRows = new Fakes.Table<>();
        User u = new User();
        u.setUsername("custa");
        userRows.save(u);
        userRows.on("findByUsername", a -> userRows.all().stream().filter(x -> x.getUsername().equals(a[0])).findFirst());
        SendMessageJob send = new SendMessageJob(Fakes.repository(UserRepository.class, userRows));
        DynamicSchedulerService s = service("srv1", send);
        Map<String, Object> b = new HashMap<>(Map.of("name", "Greeting", "jobType", "SEND_MESSAGE", "scheduleType", "DAILY",
                "timeOfDay", "01:00", "params", Map.of("username", "nobody", "message", "Hello")));
        assertEquals("No user named 'nobody'.", assertThrows(IllegalArgumentException.class, () -> s.save(null, b, "admin1")).getMessage());
        b.put("params", Map.of("username", "custa", "message", "Hello"));
        ScheduledJob j = s.save(null, b, "admin1");
        assertEquals("Message sent to custa.", assertDoesNotThrow(() -> send.run(s.params(j), new JobContext(1, () -> true))));
        assertThrows(JobContext.LostOwnershipException.class, () -> send.run(s.params(j), new JobContext(2, () -> false)),
                "no message once the run is no longer ours");
    }

    // ------------------------------------------------------------------ running

    @Test
    void aDailyJobRunsOnceAtItsTimeAndMovesToTomorrow() {
        DynamicSchedulerService s = service("srv1", counting);
        ScheduledJob j = s.save(null, body("DAILY", "01:00"), "admin1");
        assertEquals(LocalDateTime.of(2026, 12, 1, 1, 0), j.getNextRunAt());

        clock.set(LocalDateTime.of(2026, 12, 1, 0, 59, 50));
        s.tick();
        assertEquals(0, counting.runs.get(), "not before its time");

        clock.set(LocalDateTime.of(2026, 12, 1, 1, 0, 5));
        s.tick();
        s.tick(); // a second tick in the same minute must not run it again
        assertEquals(1, counting.runs.get());
        ScheduledJob after = jobRows.rows.get(j.getId());
        assertEquals(LocalDateTime.of(2026, 12, 2, 1, 0), after.getNextRunAt());
        assertEquals("SUCCESS", after.getLastStatus());
        assertEquals("ran with hi", after.getLastMessage());
        assertNull(after.getRunningSince());
        ScheduledJobRun run = runsOf("SUCCESS").get(0);
        assertEquals("srv1", run.getServer());
        assertEquals("schedule", run.getTriggeredBy());
        assertEquals(LocalDateTime.of(2026, 12, 1, 1, 0), run.getScheduledFor());
    }

    @Test
    void twoServersAtTheSameMomentRunTheJobOnlyOnce() {
        DynamicSchedulerService a = service("srv1", counting);
        DynamicSchedulerService b = service("srv2", counting);
        a.save(null, body("EVERY_MINUTES", "5"), "admin1");
        for (int minute = 0; minute <= 30; minute++) {
            clock.set(T0.plusMinutes(minute).plusSeconds(3));
            a.tick();
            b.tick();
        }
        // 00:55, 01:00, ... 01:20 = 6 runs, never doubled
        assertEquals(6, counting.runs.get());
        assertEquals(6, runsOf("SUCCESS").size());
    }

    @Test
    void aFailingJobIsRecordedAndStillRunsNextTime() {
        DynamicSchedulerService s = service("srv1", counting);
        counting.fail = true;
        ScheduledJob j = s.save(null, body("DAILY", "01:00"), "admin1");
        clock.set(LocalDateTime.of(2026, 12, 1, 1, 0, 1));
        s.tick();
        ScheduledJob after = jobRows.rows.get(j.getId());
        assertEquals("FAILED", after.getLastStatus());
        assertEquals("gateway down", after.getLastMessage());
        assertEquals(LocalDateTime.of(2026, 12, 2, 1, 0), after.getNextRunAt(), "next day still scheduled");
        assertEquals("gateway down", runsOf("FAILED").get(0).getMessage());
        assertNull(after.getRunningSince(), "not left 'running'");
    }

    @Test
    void aRunMissedWhileTheAppWasDownIsRecordedNotRunLate() {
        DynamicSchedulerService s = service("srv1", counting);
        ScheduledJob j = s.save(null, body("DAILY", "01:00"), "admin1");
        clock.set(LocalDateTime.of(2026, 12, 1, 3, 0)); // app was down from 00:55 to 03:00
        s.tick();
        assertEquals(0, counting.runs.get());
        assertEquals(1, runsOf("MISSED").size());
        assertEquals(LocalDateTime.of(2026, 12, 2, 1, 0), jobRows.rows.get(j.getId()).getNextRunAt());
        assertEquals("MISSED", jobRows.rows.get(j.getId()).getLastStatus());

        clock.set(LocalDateTime.of(2026, 12, 2, 1, 4)); // 4 min late: within the 5 min grace, so it runs
        s.tick();
        assertEquals(1, counting.runs.get());
    }

    @Test
    void aOneTimeJobRunsOnceThenShowsCompleted() {
        DynamicSchedulerService s = service("srv1", counting);
        ScheduledJob j = s.save(null, body("ONCE", "2026-12-01T01:30"), "admin1");
        clock.set(LocalDateTime.of(2026, 12, 1, 1, 30, 2));
        s.tick();
        clock.set(LocalDateTime.of(2026, 12, 9, 1, 30, 2));
        s.tick();
        assertEquals(1, counting.runs.get());
        assertNull(jobRows.rows.get(j.getId()).getNextRunAt());
        assertEquals("This one-time job's time has passed. Edit it and pick a new time.",
                assertThrows(IllegalArgumentException.class, () -> s.resume(j.getId(), "admin1")).getMessage());
    }

    @Test
    void pausedJobsDoNotRunAndResumeFromNow() {
        DynamicSchedulerService s = service("srv1", counting);
        ScheduledJob j = s.save(null, body("DAILY", "01:00"), "admin1");
        s.pause(j.getId(), "admin1");
        clock.set(LocalDateTime.of(2026, 12, 1, 1, 0, 1));
        s.tick();
        assertEquals(0, counting.runs.get());
        clock.set(LocalDateTime.of(2026, 12, 1, 9, 0));
        s.resume(j.getId(), "admin1");
        assertEquals(LocalDateTime.of(2026, 12, 2, 1, 0), jobRows.rows.get(j.getId()).getNextRunAt(), "no catch-up after resume");
    }

    @Test
    void editingAJobChangesTheScheduleImmediately() {
        DynamicSchedulerService s = service("srv1", counting);
        ScheduledJob j = s.save(null, body("DAILY", "01:00"), "admin1");
        s.save(j.getId(), body("DAILY", "00:45"), "admin2");
        assertEquals(LocalDateTime.of(2026, 12, 2, 0, 45), jobRows.rows.get(j.getId()).getNextRunAt(), "00:45 already passed today");
        assertEquals("admin2", jobRows.rows.get(j.getId()).getUpdatedBy());
        assertEquals(1, jobRows.rows.size());
    }

    @Test
    void runNowIsRefusedWhileRunningAndThisServersOldRunsAreFailedOnRestart() {
        DynamicSchedulerService s = service("srv1", counting);
        ScheduledJob j = s.save(null, body("DAILY", "01:00"), "admin1");
        ScheduledJobRun stuck = deadRun(j, "srv1", now()); // heartbeat is fresh: still "running"
        assertFalse(s.runNow(j.getId(), "admin1"), "already running");
        assertEquals(0, counting.runs.get());

        s.recoverAfterRestart(); // same stable server id after a restart
        assertEquals("FAILED", stuck.getStatus());
        assertTrue(stuck.getMessage().startsWith("Interrupted: server srv1 restarted during this run."), stuck.getMessage());
        assertEquals("FAILED", jobRows.rows.get(j.getId()).getLastStatus());
        assertNull(jobRows.rows.get(j.getId()).getRunningToken());
        assertEquals(0, counting.runs.get(), "the interrupted run is not repeated");

        assertTrue(s.runNow(j.getId(), "admin1"));
        assertEquals(1, counting.runs.get());
        assertEquals("admin1", runsOf("SUCCESS").get(0).getTriggeredBy());
        assertNull(runsOf("SUCCESS").get(0).getScheduledFor(), "run now has no planned time");
        assertEquals(now(), runsOf("SUCCESS").get(0).getStartedAt(), "times come from the database clock");
    }

    @Test
    void anotherServersRunsAreNotTouchedOnRestart() {
        DynamicSchedulerService s = service("srv1", counting);
        ScheduledJob j = s.save(null, body("DAILY", "01:00"), "admin1");
        ScheduledJobRun other = deadRun(j, "srv2", now());
        s.recoverAfterRestart();
        assertEquals("RUNNING", other.getStatus());
    }

    @Test
    void aDeadRunIsRecoveredByExactlyOneServerAndNotRepeated() {
        DynamicSchedulerService a = service("srv1", counting);
        DynamicSchedulerService b = service("srv2", counting);
        ScheduledJob j = a.save(null, body("DAILY", "01:00"), "admin1");
        ScheduledJobRun dead = deadRun(j, "srv3", now());

        clock.set(T0.plusSeconds(119)); // not yet expired
        a.tick();
        b.tick();
        assertEquals("RUNNING", dead.getStatus(), "a run is only dead after the full timeout");

        clock.set(T0.plusSeconds(121));
        a.tick();
        b.tick();
        a.tick();
        assertEquals("FAILED", dead.getStatus());
        assertEquals(1, runRows.all().size(), "nothing re-run, no second record");
        assertTrue(dead.getMessage().contains("server srv3 stopped responding (no heartbeat for over 120 s). Detected by srv1."),
                dead.getMessage());
        assertTrue(dead.getMessage().contains("Not retried automatically"));
        ScheduledJob row = jobRows.rows.get(j.getId());
        assertNull(row.getRunningToken(), "job unlocked");
        assertEquals("FAILED", row.getLastStatus());
        assertEquals(LocalDateTime.of(2026, 12, 1, 1, 0), row.getNextRunAt(), "next scheduled run unchanged");

        clock.set(LocalDateTime.of(2026, 12, 1, 1, 0, 2));
        b.tick();
        assertEquals(1, counting.runs.get(), "the next scheduled run happens normally");
        assertEquals("srv2", runsOf("SUCCESS").get(0).getServer());
    }

    @Test
    void aRunTakenOverWhileThisServerWasFrozenCannotDoAnythingMore() {
        DynamicSchedulerService a = service("srv1", counting);
        DynamicSchedulerService b = service("srv2", counting);
        ScheduledJob j = a.save(null, body("DAILY", "01:00"), "admin1");
        AtomicInteger protectedOps = new AtomicInteger();
        counting.during = ctx -> {
            ctx.ensureOwner();
            protectedOps.incrementAndGet();                   // step 1 done while we own the run
            a.heartbeat();                                    // heartbeat works
            assertFalse(ctx.isLost());
            clock.set(LocalDateTime.of(2026, 12, 1, 1, 3));   // srv1 "frozen" for 3 minutes, no heartbeats
            b.tick();                                         // srv2 recovers the run
            // srv1 resumes: the very next ownership check refuses
            assertThrows(JobContext.LostOwnershipException.class, ctx::ensureOwner);
            a.heartbeat();                                    // and the heartbeat sees the loss too
            assertTrue(ctx.isLost());
        };
        clock.set(LocalDateTime.of(2026, 12, 1, 1, 0, 1));
        a.tick();
        assertEquals(1, protectedOps.get(), "no protected action after losing ownership");
        assertEquals(1, runRows.all().size());
        ScheduledJobRun r = runRows.all().get(0);
        assertEquals("FAILED", r.getStatus(), "srv1's late result did not overwrite the recovery");
        assertTrue(r.getMessage().contains("Detected by srv2"), r.getMessage());
        assertEquals("FAILED", jobRows.rows.get(j.getId()).getLastStatus());
        assertNull(jobRows.rows.get(j.getId()).getRunningToken());
    }

    @Test
    void aJobLockWithoutARunRecordIsReleasedAfterTheTimeout() {
        DynamicSchedulerService s = service("srv1", counting);
        ScheduledJob j = s.save(null, body("DAILY", "01:00"), "admin1");
        ScheduledJob row = jobRows.rows.get(j.getId());
        row.setRunningToken(UUID.randomUUID().toString()); // claimed, then the server died before writing the run
        row.setRunningSince(now());
        row.setRunningOn("srv9");
        clock.set(T0.plusSeconds(60));
        s.tick();
        assertNotNull(row.getRunningToken(), "not before the timeout");
        clock.set(T0.plusSeconds(121));
        s.tick();
        assertNull(row.getRunningToken());
    }

    @Test
    void tooShortADeadRunLimitIsRaisedToThreeHeartbeats() {
        DynamicSchedulerService s = new DynamicSchedulerService(jobs, runs, List.of(counting), this::now, TransactionOperations.withoutTransaction(), id -> { }, true, 5, 30, 40, "srv1", false);
        ScheduledJob j = s.save(null, body("DAILY", "01:00"), "admin1");
        ScheduledJobRun r = deadRun(j, "srv3", now());
        clock.set(T0.plusSeconds(60));
        s.tick();
        assertEquals("RUNNING", r.getStatus(), "40 s would kill healthy runs; 90 s is used instead");
        clock.set(T0.plusSeconds(91));
        s.tick();
        assertEquals("FAILED", r.getStatus());
    }

    @Test
    void onlyAdminsCanUseTheSchedulerApi() {
        AdminSchedulerController c = new AdminSchedulerController(service("srv1", counting), null);
        HttpSession session = Fakes.session();
        User staff = new User();
        staff.setUsername("emp1");
        staff.setRole(Role.EMPLOYEE);
        session.setAttribute("loggedInUser", staff);
        assertEquals(403, assertThrows(ResponseStatusException.class, () -> c.jobs(session)).getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> c.create(body("DAILY", "01:00"), session, null)).getStatusCode().value());
        HttpSession none = Fakes.session();
        assertThrows(ResponseStatusException.class, () -> c.jobTypes(none));
        assertTrue(jobRows.rows.isEmpty());
    }
}
