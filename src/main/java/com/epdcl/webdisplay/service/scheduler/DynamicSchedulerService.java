package com.epdcl.webdisplay.service.scheduler;

import com.epdcl.webdisplay.entity.ScheduledJob;
import com.epdcl.webdisplay.entity.ScheduledJobRun;
import com.epdcl.webdisplay.repo.ScheduledJobRepository;
import com.epdcl.webdisplay.repo.ScheduledJobRunRepository;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Dynamic scheduler: admins create jobs in the dashboard; every 10 seconds this
 * service runs whatever is due. Schedules live in the database, so changes take
 * effect without a restart and survive restarts. "Now" is always the DATABASE's
 * clock, so all servers agree on it.
 *
 * Safe with several servers sharing the database:
 * - A due run is claimed with one conditional UPDATE: exactly one server gets it.
 *   The claim and the run's history row are written in ONE transaction, and the
 *   job starts only after it commits: if the server dies in between, the claim
 *   is undone and the run happens normally (nothing is lost without a record).
 * - Each run has a lease token and a heartbeat, written by a separate thread
 *   every 30 s. A run with no heartbeat for 2 minutes is dead: whichever server
 *   notices first marks it FAILED (again one conditional UPDATE, so only one
 *   server can) and unlocks the job. It is NOT re-run automatically (it may have
 *   half-finished); the next scheduled run happens normally.
 * - Every write for a run presents its token. A server that lost its run (e.g.
 *   it was frozen and another server took over) cannot write a result, its
 *   heartbeat stops the job, and the job's ensureOwner() checks refuse any
 *   further protected action.
 * - Missed runs (the app was down at the time): more than the grace period late
 *   is recorded as MISSED and the job moves to its next time.
 */
@Service
public class DynamicSchedulerService {

    private static final Logger log = LoggerFactory.getLogger("JOB_SCHEDULER");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<LinkedHashMap<String, String>> MAP = new TypeReference<>() { };

    public static final Set<String> SCHEDULE_TYPES = Set.of("ONCE", "DAILY", "EVERY_MINUTES");

    private final ScheduledJobRepository jobs;
    private final ScheduledJobRunRepository runs;
    private final Map<String, JobType> types = new LinkedHashMap<>();
    private final DbClock db;
    private final boolean enabled;
    private final Duration grace;
    private final Duration heartbeatEvery;
    private final Duration deadAfter;
    private final String server;
    private final ExecutorService workers;
    private final ScheduledExecutorService heartbeats;
    private final Map<Long, Active> active = new ConcurrentHashMap<>();
    private final TransactionOperations tx;
    private final SchedulerTestHook hook;

    /** A run executing on this server. */
    static final class Active {
        final Long runId;
        final Long jobId;
        final String token;
        final LocalDateTime startedAt;
        final JobContext ctx;
        volatile Future<?> future;

        Active(Long runId, Long jobId, String token, LocalDateTime startedAt, JobContext ctx) {
            this.runId = runId;
            this.jobId = jobId;
            this.token = token;
            this.startedAt = startedAt;
            this.ctx = ctx;
        }
    }

    @org.springframework.beans.factory.annotation.Autowired
    public DynamicSchedulerService(ScheduledJobRepository jobs, ScheduledJobRunRepository runs, List<JobType> jobTypes,
                                   DbClock db, PlatformTransactionManager txManager, ObjectProvider<SchedulerTestHook> testHook,
                                   @Value("${app.scheduler.enabled:true}") boolean enabled,
                                   @Value("${app.scheduler.missed-grace-minutes:5}") int graceMinutes,
                                   @Value("${app.scheduler.heartbeat-seconds:30}") int heartbeatSeconds,
                                   @Value("${app.scheduler.dead-after-seconds:120}") int deadAfterSeconds,
                                   @Value("${app.scheduler.server-id:}") String serverId,
                                   @Value("${server.port:8080}") int port) {
        this(jobs, runs, jobTypes, db, new TransactionTemplate(txManager), testHook.getIfAvailable(() -> id -> { }),
                enabled, graceMinutes, heartbeatSeconds, deadAfterSeconds,
                serverId == null || serverId.isBlank() ? hostName() + ":" + port : serverId.trim(), true);
    }

    DynamicSchedulerService(ScheduledJobRepository jobs, ScheduledJobRunRepository runs, List<JobType> jobTypes,
                            DbClock db, TransactionOperations tx, SchedulerTestHook hook,
                            boolean enabled, int graceMinutes, int heartbeatSeconds, int deadAfterSeconds,
                            String serverId, boolean async) {
        this.jobs = jobs;
        this.tx = tx;
        this.hook = hook;
        this.runs = runs;
        jobTypes.stream().sorted(Comparator.comparing(JobType::label)).forEach(t -> types.put(t.key(), t));
        this.db = db;
        this.enabled = enabled;
        this.grace = Duration.ofMinutes(Math.max(1, graceMinutes));
        this.heartbeatEvery = Duration.ofSeconds(Math.max(1, heartbeatSeconds));
        Duration dead = Duration.ofSeconds(deadAfterSeconds);
        if (dead.compareTo(heartbeatEvery.multipliedBy(3)) < 0) {
            log.warn("app.scheduler.dead-after-seconds ({}) must be at least 3 heartbeats; using {} s",
                    deadAfterSeconds, heartbeatEvery.multipliedBy(3).toSeconds());
            dead = heartbeatEvery.multipliedBy(3);
        }
        this.deadAfter = dead;
        this.server = serverId.length() > 100 ? serverId.substring(0, 100) : serverId;
        if (async) {
            AtomicInteger n = new AtomicInteger();
            this.workers = Executors.newFixedThreadPool(2, r -> daemon(r, "job-scheduler-" + n.incrementAndGet()));
            this.heartbeats = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "job-scheduler-heartbeat"));
            long ms = heartbeatEvery.toMillis();
            heartbeats.scheduleWithFixedDelay(this::heartbeat, ms, ms, TimeUnit.MILLISECONDS);
        } else {
            this.workers = null;
            this.heartbeats = null;
        }
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    private static String hostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception ex) {
            return "localhost";
        }
    }

    @PreDestroy
    void shutdown() {
        if (heartbeats != null) heartbeats.shutdownNow();
        if (workers != null) workers.shutdown();
    }

    public String serverName() { return server; }
    public Collection<JobType> jobTypes() { return types.values(); }

    // ================================================================ running

    /** After a restart, this server's runs from before the restart are over: record them as FAILED. */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverAfterRestart() {
        if (!enabled) return;
        LocalDateTime now = db.now();
        for (ScheduledJobRun r : runs.findByStatusAndServer("RUNNING", server)) {
            if (active.containsKey(r.getId())) continue;
            String msg = "Interrupted: server " + server + " restarted during this run. Not retried automatically; "
                    + "the next scheduled run happens normally.";
            if (runs.failAfterRestart(r.getId(), r.getLeaseToken(), server, now, msg) == 1) {
                jobs.finish(r.getJobId(), r.getLeaseToken(), r.getStartedAt(), "FAILED", msg);
                log.warn("RECOVERED run #{} of job #{}: {}", r.getId(), r.getJobId(), msg);
            }
        }
        log.info("Job scheduler started on {} (heartbeat {} s, dead after {} s) with job types {}",
                server, heartbeatEvery.toSeconds(), deadAfter.toSeconds(), types.keySet());
    }

    /** Every 10 seconds: recover dead runs, then start whatever is due. */
    @Scheduled(fixedDelayString = "${app.scheduler.tick-ms:10000}", initialDelayString = "${app.scheduler.tick-ms:10000}")
    public void tick() {
        if (!enabled) return;
        LocalDateTime now;
        try {
            now = db.now();
            recoverExpired(now);
            jobs.releaseOrphans(now.minus(deadAfter));
        } catch (RuntimeException ex) {
            log.error("Scheduler check failed: {}", ex.toString());
            return;
        }
        for (ScheduledJob job : jobs.findByEnabledTrueAndNextRunAtLessThanEqual(now)) {
            try {
                startIfClaimed(job, now);
            } catch (RuntimeException ex) {
                log.error("Could not start job #{} ({}): {}", job.getId(), job.getName(), ex.toString());
            }
        }
    }

    /** Marks runs with no heartbeat for longer than the limit as FAILED (one server wins each). */
    void recoverExpired(LocalDateTime now) {
        LocalDateTime cutoff = now.minus(deadAfter);
        for (ScheduledJobRun r : runs.findByStatusAndHeartbeatAtBefore("RUNNING", cutoff)) {
            String msg = "Interrupted: server " + r.getServer() + " stopped responding (no heartbeat for over "
                    + deadAfter.toSeconds() + " s). Detected by " + server
                    + ". Not retried automatically; the next scheduled run happens normally.";
            if (runs.failExpired(r.getId(), r.getLeaseToken(), cutoff, now, msg) == 1) {
                jobs.finish(r.getJobId(), r.getLeaseToken(), r.getStartedAt(), "FAILED", msg);
                log.warn("RECOVERED run #{} of job #{}: {}", r.getId(), r.getJobId(), msg);
            }
        }
    }

    /** Heartbeat thread: renews this server's runs; a run that cannot be renewed was taken over, so stop it. */
    void heartbeat() {
        if (active.isEmpty()) return;
        LocalDateTime now;
        try {
            now = db.now();
        } catch (RuntimeException ex) {
            log.error("Heartbeat could not read the database clock: {}", ex.toString());
            return;
        }
        for (Active a : active.values()) {
            try {
                if (runs.heartbeat(a.runId, a.token, now) == 0) {
                    a.ctx.markLost();
                    Future<?> f = a.future;
                    if (f != null) f.cancel(true);
                    log.warn("LOST OWNERSHIP of run #{} (job #{}): another server took it over; stopping it here.",
                            a.runId, a.jobId);
                }
            } catch (RuntimeException ex) {
                log.error("Heartbeat for run #{} failed: {}", a.runId, ex.toString());
            }
        }
    }

    private void startIfClaimed(ScheduledJob job, LocalDateTime now) {
        LocalDateTime due = job.getNextRunAt();
        LocalDateTime next = nextRun(job, now);
        if (Duration.between(due, now).compareTo(grace) > 0) {
            String msg = "Not run: the application was not running at " + due.truncatedTo(ChronoUnit.SECONDS)
                    + " (more than " + grace.toMinutes() + " min late)."
                    + (next == null ? "" : " Next run: " + next.truncatedTo(ChronoUnit.SECONDS) + ".");
            // Moving on and recording MISSED happen together (one transaction) or not at all.
            Boolean skipped = tx.execute(st -> {
                if (jobs.skipMissed(job.getId(), due, next, msg) != 1) return false;
                hook.afterClaim(job.getId());
                ScheduledJobRun r = newRun(job, due, "schedule", now, UUID.randomUUID().toString());
                r.setStatus("MISSED");
                r.setFinishedAt(now);
                r.setHeartbeatAt(null);
                r.setMessage(msg);
                runs.save(r);
                return true;
            });
            if (Boolean.TRUE.equals(skipped)) log.warn("Job #{} ({}) MISSED its run at {}", job.getId(), job.getName(), due);
            return;
        }
        String token = UUID.randomUUID().toString();
        Active a = tx.execute(st -> {
            if (jobs.claim(job.getId(), due, next, token, now, server) != 1) {
                return null; // another server took it, or the previous run is still going
            }
            hook.afterClaim(job.getId());
            return record(job, due, "schedule", token, now);
        });
        if (a != null) launch(a); // only after the claim + history row are committed
    }

    /** "Run now" from the dashboard. Returns false if the job is already running. */
    public boolean runNow(Long jobId, String admin) {
        ScheduledJob job = require(jobId);
        LocalDateTime now = db.now();
        String token = UUID.randomUUID().toString();
        Active a = tx.execute(st -> {
            if (jobs.claimManual(jobId, token, now, server) != 1) return null;
            hook.afterClaim(jobId);
            return record(job, null, admin, token, now);
        });
        if (a == null) return false;
        launch(a);
        return true;
    }

    /** Writes the run's history row (inside the claim transaction). */
    private Active record(ScheduledJob job, LocalDateTime scheduledFor, String by, String token, LocalDateTime now) {
        ScheduledJobRun run = runs.save(newRun(job, scheduledFor, by, now, token));
        Long runId = run.getId();
        JobContext ctx = new JobContext(runId, () -> runs.countByIdAndStatusAndLeaseToken(runId, "RUNNING", token) > 0);
        return new Active(runId, job.getId(), token, now, ctx);
    }

    /** Starts a committed run (heartbeats begin with it). */
    private void launch(Active a) {
        active.put(a.runId, a);
        if (workers == null) {
            execute(a);
        } else {
            a.future = workers.submit(() -> execute(a));
        }
    }

    /** Runs the job and records the result, only if this server still owns the run. Never throws. */
    void execute(Active a) {
        String status;
        String message;
        try {
            ScheduledJob job = jobs.findById(a.jobId).orElseThrow(() -> new IllegalStateException("The job was deleted."));
            JobType type = types.get(job.getJobType());
            if (type == null) throw new IllegalStateException("Unknown job type " + job.getJobType() + ".");
            a.ctx.ensureOwner();
            message = type.run(params(job), a.ctx);
            status = "SUCCESS";
        } catch (Exception ex) {
            status = "FAILED";
            message = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        } finally {
            active.remove(a.runId);
        }
        if (a.ctx.isLost()) {
            log.warn("Run #{} (job #{}) was taken over by another server; this server stopped it and its result is discarded.",
                    a.runId, a.jobId);
            return;
        }
        message = cut(message, 1000);
        LocalDateTime end;
        try {
            end = db.now();
            if (runs.complete(a.runId, a.token, status, end, message) == 1) {
                jobs.finish(a.jobId, a.token, a.startedAt, status, message);
                if ("FAILED".equals(status)) log.error("Job #{} run #{} FAILED on {}: {}", a.jobId, a.runId, server, message);
                else log.info("Job #{} run #{} SUCCESS on {}: {}", a.jobId, a.runId, server, message);
            } else {
                log.warn("Run #{} (job #{}) was taken over by another server; its result is discarded.", a.runId, a.jobId);
            }
        } catch (RuntimeException ex) {
            log.error("Could not record the result of run #{}: {}", a.runId, ex.toString());
        }
    }

    private ScheduledJobRun newRun(ScheduledJob job, LocalDateTime scheduledFor, String by, LocalDateTime now, String token) {
        ScheduledJobRun r = new ScheduledJobRun();
        r.setJobId(job.getId());
        r.setJobName(job.getName());
        r.setJobType(job.getJobType());
        r.setScheduledFor(scheduledFor);
        r.setStartedAt(now);
        r.setStatus("RUNNING");
        r.setServer(server);
        r.setTriggeredBy(by);
        r.setLeaseToken(token);
        r.setHeartbeatAt(now);
        return r;
    }

    // ================================================================ managing jobs

    /** Creates or updates a job from the dashboard form (validated). */
    public ScheduledJob save(Long id, Map<String, Object> body, String admin) {
        ScheduledJob job = id == null ? new ScheduledJob() : require(id);
        String name = text(body, "name");
        if (name.isEmpty() || name.length() > 100) throw new IllegalArgumentException("Name is required (up to 100 characters).");
        JobType type = types.get(text(body, "jobType"));
        if (type == null) throw new IllegalArgumentException("Choose a job type.");

        Map<String, String> params = new LinkedHashMap<>();
        Object raw = body.get("params");
        Map<?, ?> given = raw instanceof Map<?, ?> m ? m : Map.of();
        for (JobType.Param p : type.params()) {
            Object v = given.get(p.name());
            String value = v == null ? "" : v.toString().trim();
            if (p.required() && value.isEmpty()) throw new IllegalArgumentException(p.label() + " is required.");
            if (value.length() > p.maxLength()) throw new IllegalArgumentException(p.label() + " is too long (max " + p.maxLength() + ").");
            params.put(p.name(), value);
        }
        type.validate(params);

        String scheduleType = text(body, "scheduleType").toUpperCase(Locale.ROOT);
        if (!SCHEDULE_TYPES.contains(scheduleType)) throw new IllegalArgumentException("Choose when the job runs.");
        LocalDateTime now = now();
        job.setRunAt(null);
        job.setTimeOfDay(null);
        job.setIntervalMinutes(null);
        switch (scheduleType) {
            case "ONCE" -> {
                LocalDateTime at;
                try {
                    at = LocalDateTime.parse(text(body, "runAt")).truncatedTo(ChronoUnit.MINUTES);
                } catch (DateTimeParseException ex) {
                    throw new IllegalArgumentException("Enter the date and time to run.");
                }
                if (!at.isAfter(now)) throw new IllegalArgumentException("The date and time must be in the future.");
                if (at.isAfter(now.plusYears(1))) throw new IllegalArgumentException("The date must be within one year.");
                job.setRunAt(at);
            }
            case "DAILY" -> {
                String t = text(body, "timeOfDay");
                try {
                    job.setTimeOfDay(LocalTime.parse(t).truncatedTo(ChronoUnit.MINUTES).toString());
                } catch (DateTimeParseException ex) {
                    throw new IllegalArgumentException("Enter the time of day (HH:MM).");
                }
            }
            default -> {
                int minutes;
                try {
                    minutes = Integer.parseInt(text(body, "intervalMinutes"));
                } catch (NumberFormatException ex) {
                    minutes = 0;
                }
                if (minutes < 1 || minutes > 1440) throw new IllegalArgumentException("Every ... minutes must be from 1 to 1440.");
                job.setIntervalMinutes(minutes);
            }
        }
        if (id == null && jobs.count() >= 500) throw new IllegalArgumentException("Too many jobs (limit 500).");

        job.setName(name);
        job.setJobType(type.key());
        job.setParamsJson(JSON.writeValueAsString(params));
        job.setScheduleType(scheduleType);
        job.setEnabled(true);
        job.setNextRunAt(nextRun(job, now));
        if (id == null) {
            job.setCreatedBy(admin);
            job.setCreatedAt(now);
        }
        job.setUpdatedBy(admin);
        job.setUpdatedAt(now);
        return jobs.save(job);
    }

    public ScheduledJob pause(Long id, String admin) {
        ScheduledJob job = require(id);
        job.setEnabled(false);
        job.setUpdatedBy(admin);
        job.setUpdatedAt(now());
        return jobs.save(job);
    }

    public ScheduledJob resume(Long id, String admin) {
        ScheduledJob job = require(id);
        LocalDateTime next = nextRun(job, now());
        if (next == null) throw new IllegalArgumentException("This one-time job's time has passed. Edit it and pick a new time.");
        job.setEnabled(true);
        job.setNextRunAt(next);
        job.setUpdatedBy(admin);
        job.setUpdatedAt(now());
        return jobs.save(job);
    }

    public ScheduledJob delete(Long id) {
        ScheduledJob job = require(id);
        jobs.delete(job);
        return job;
    }

    public List<ScheduledJob> list() { return jobs.findAllByOrderByIdAsc(); }

    public List<ScheduledJobRun> history(Long jobId) {
        return jobId == null ? runs.findTop50ByOrderByStartedAtDesc() : runs.findTop50ByJobIdOrderByStartedAtDesc(jobId);
    }

    public ScheduledJob require(Long id) {
        return jobs.findById(id).orElseThrow(() -> new IllegalArgumentException("Job not found."));
    }

    public Map<String, String> params(ScheduledJob job) {
        return JSON.readValue(job.getParamsJson(), MAP);
    }

    /** Human-readable schedule, e.g. "Every day at 01:00". */
    public static String describe(ScheduledJob job) {
        return switch (job.getScheduleType()) {
            case "ONCE" -> "Once on " + job.getRunAt().toLocalDate() + " at " + job.getRunAt().toLocalTime();
            case "DAILY" -> "Every day at " + job.getTimeOfDay();
            default -> job.getIntervalMinutes() == 1 ? "Every minute" : "Every " + job.getIntervalMinutes() + " minutes";
        };
    }

    // ================================================================ timing

    /** The next run strictly after {@code after}, or null when a one-time job has passed. */
    static LocalDateTime nextRun(ScheduledJob job, LocalDateTime after) {
        switch (job.getScheduleType()) {
            case "ONCE":
                return job.getRunAt() != null && job.getRunAt().isAfter(after) ? job.getRunAt() : null;
            case "DAILY": {
                LocalDateTime today = LocalDate.from(after).atTime(LocalTime.parse(job.getTimeOfDay()));
                return today.isAfter(after) ? today : today.plusDays(1);
            }
            default: {
                // Every N minutes, counted from midnight: N=15 runs at :00, :15, :30, :45.
                int n = job.getIntervalMinutes();
                LocalDateTime midnight = after.toLocalDate().atStartOfDay();
                long minutesIn = Duration.between(midnight, after).toMinutes();
                LocalDateTime next = midnight.plusMinutes((minutesIn / n + 1) * n);
                if (!next.isAfter(after)) next = next.plusMinutes(n);
                LocalDateTime tomorrow = midnight.plusDays(1);
                return next.isAfter(tomorrow) ? tomorrow : next;
            }
        }
    }

    private LocalDateTime now() {
        return db.now();
    }

    private static String text(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
        return v == null ? "" : v.toString().trim();
    }

    static String cut(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}
