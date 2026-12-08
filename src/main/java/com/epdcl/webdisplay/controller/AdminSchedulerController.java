package com.epdcl.webdisplay.controller;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.ScheduledJob;
import com.epdcl.webdisplay.entity.ScheduledJobRun;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.service.scheduler.DynamicSchedulerService;
import com.epdcl.webdisplay.service.scheduler.JobType;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Admin "Job Scheduler" tab: create, edit, pause, resume, delete and run jobs,
 * and see their history. Admins only; every change is written to the audit log.
 */
@RestController
@RequestMapping("/api/admin/scheduler")
public class AdminSchedulerController {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm:ss a", Locale.ENGLISH);

    private final DynamicSchedulerService scheduler;
    private final AuditService audit;

    public AdminSchedulerController(DynamicSchedulerService scheduler, AuditService audit) {
        this.scheduler = scheduler;
        this.audit = audit;
    }

    @GetMapping("/job-types")
    public List<Map<String, Object>> jobTypes(HttpSession session) {
        admin(session);
        List<Map<String, Object>> out = new ArrayList<>();
        for (JobType t : scheduler.jobTypes()) {
            List<Map<String, Object>> params = new ArrayList<>();
            for (JobType.Param p : t.params()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", p.name());
                m.put("label", p.label());
                m.put("type", p.type());
                m.put("required", p.required());
                m.put("maxLength", p.maxLength());
                m.put("hint", p.hint());
                params.add(m);
            }
            out.add(Map.of("key", t.key(), "label", t.label(), "description", t.description(), "params", params));
        }
        return out;
    }

    @GetMapping("/jobs")
    public Map<String, Object> jobs(HttpSession session) {
        admin(session);
        Map<String, String> labels = new HashMap<>();
        scheduler.jobTypes().forEach(t -> labels.put(t.key(), t.label()));
        List<Map<String, Object>> list = new ArrayList<>();
        for (ScheduledJob j : scheduler.list()) list.add(row(j, labels));
        return Map.of("server", scheduler.serverName(), "jobs", list);
    }

    @PostMapping("/jobs")
    public Map<String, Object> create(@RequestBody Map<String, Object> body, HttpSession session, HttpServletRequest request) {
        User admin = admin(session);
        ScheduledJob j = scheduler.save(null, body, admin.getUsername());
        audit.recordActivity(admin, "SCHEDULED_JOB_CREATED", "Job #" + j.getId() + " '" + j.getName() + "' ("
                + j.getJobType() + "), " + DynamicSchedulerService.describe(j), request);
        return Map.of("message", "Job created. Next run: " + when(j.getNextRunAt()) + ".", "id", j.getId());
    }

    @PutMapping("/jobs/{id}")
    public Map<String, Object> update(@PathVariable Long id, @RequestBody Map<String, Object> body,
                                      HttpSession session, HttpServletRequest request) {
        User admin = admin(session);
        ScheduledJob j = scheduler.save(id, body, admin.getUsername());
        audit.recordActivity(admin, "SCHEDULED_JOB_UPDATED", "Job #" + j.getId() + " '" + j.getName() + "' ("
                + j.getJobType() + "), " + DynamicSchedulerService.describe(j), request);
        return Map.of("message", "Job saved. Next run: " + when(j.getNextRunAt()) + ".");
    }

    @PostMapping("/jobs/{id}/pause")
    public Map<String, Object> pause(@PathVariable Long id, HttpSession session, HttpServletRequest request) {
        User admin = admin(session);
        ScheduledJob j = scheduler.pause(id, admin.getUsername());
        audit.recordActivity(admin, "SCHEDULED_JOB_PAUSED", "Job #" + j.getId() + " '" + j.getName() + "'", request);
        return Map.of("message", "Job paused.");
    }

    @PostMapping("/jobs/{id}/resume")
    public Map<String, Object> resume(@PathVariable Long id, HttpSession session, HttpServletRequest request) {
        User admin = admin(session);
        ScheduledJob j = scheduler.resume(id, admin.getUsername());
        audit.recordActivity(admin, "SCHEDULED_JOB_RESUMED", "Job #" + j.getId() + " '" + j.getName() + "'", request);
        return Map.of("message", "Job resumed. Next run: " + when(j.getNextRunAt()) + ".");
    }

    @PostMapping("/jobs/{id}/run-now")
    public Map<String, Object> runNow(@PathVariable Long id, HttpSession session, HttpServletRequest request) {
        User admin = admin(session);
        ScheduledJob j = scheduler.require(id);
        if (!scheduler.runNow(id, admin.getUsername())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This job is already running. Try again when it finishes.");
        }
        audit.recordActivity(admin, "SCHEDULED_JOB_RUN_NOW", "Job #" + j.getId() + " '" + j.getName() + "'", request);
        return Map.of("message", "Started. The result appears in the history in a few seconds.");
    }

    @DeleteMapping("/jobs/{id}")
    public Map<String, Object> delete(@PathVariable Long id, HttpSession session, HttpServletRequest request) {
        User admin = admin(session);
        ScheduledJob j = scheduler.delete(id);
        audit.recordActivity(admin, "SCHEDULED_JOB_DELETED", "Job #" + j.getId() + " '" + j.getName() + "' ("
                + j.getJobType() + ")", request);
        return Map.of("message", "Job deleted. Its run history is kept.");
    }

    @GetMapping("/runs")
    public List<Map<String, Object>> runs(@RequestParam(required = false) Long jobId, HttpSession session) {
        admin(session);
        List<Map<String, Object>> out = new ArrayList<>();
        for (ScheduledJobRun r : scheduler.history(jobId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("jobId", r.getJobId());
            m.put("jobName", r.getJobName());
            m.put("scheduledFor", r.getScheduledFor() == null ? "Run now" : when(r.getScheduledFor()));
            m.put("startedAt", when(r.getStartedAt()));
            m.put("finishedAt", when(r.getFinishedAt()));
            m.put("status", r.getStatus());
            m.put("message", r.getMessage() == null ? "" : r.getMessage());
            m.put("server", r.getServer());
            m.put("triggeredBy", r.getTriggeredBy());
            out.add(m);
        }
        return out;
    }

    private Map<String, Object> row(ScheduledJob j, Map<String, String> labels) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", j.getId());
        m.put("name", j.getName());
        m.put("jobType", j.getJobType());
        m.put("jobTypeLabel", labels.getOrDefault(j.getJobType(), j.getJobType() + " (no longer available)"));
        m.put("params", scheduler.params(j));
        m.put("scheduleType", j.getScheduleType());
        m.put("runAt", j.getRunAt() == null ? "" : j.getRunAt().toString());
        m.put("timeOfDay", j.getTimeOfDay() == null ? "" : j.getTimeOfDay());
        m.put("intervalMinutes", j.getIntervalMinutes() == null ? "" : j.getIntervalMinutes());
        m.put("schedule", DynamicSchedulerService.describe(j));
        m.put("enabled", j.isEnabled());
        String state = !j.isEnabled() ? "Paused" : j.getRunningSince() != null ? "Running on " + j.getRunningOn()
                : j.getNextRunAt() == null ? "Completed" : "Scheduled";
        m.put("state", state);
        m.put("nextRunAt", j.isEnabled() && j.getNextRunAt() != null ? when(j.getNextRunAt()) : "");
        m.put("lastRunAt", when(j.getLastRunAt()));
        m.put("lastStatus", j.getLastStatus() == null ? "" : j.getLastStatus());
        m.put("lastMessage", j.getLastMessage() == null ? "" : j.getLastMessage());
        m.put("updatedBy", j.getUpdatedBy());
        return m;
    }

    private static String when(LocalDateTime t) {
        return t == null ? "" : t.format(WHEN);
    }

    private static User admin(HttpSession session) {
        if (!(session.getAttribute("loggedInUser") instanceof User user) || user.getRole() != Role.ADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admins only.");
        }
        return user;
    }
}
