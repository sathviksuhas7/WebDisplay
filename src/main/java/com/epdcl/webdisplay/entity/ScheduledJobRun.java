package com.epdcl.webdisplay.entity;

import jakarta.persistence.*;

import java.time.LocalDateTime;

/** One run of a scheduled job: when, on which server, and the result. */
@Entity
@Table(name = "scheduled_job_runs")
public class ScheduledJobRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "job_id", nullable = false)
    private Long jobId;

    @Column(name = "job_name", nullable = false, length = 100)
    private String jobName;

    @Column(name = "job_type", nullable = false, length = 50)
    private String jobType;

    /** The planned time (null for "Run now"). */
    @Column(name = "scheduled_for")
    private LocalDateTime scheduledFor;

    @Column(name = "started_at", nullable = false)
    private LocalDateTime startedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;

    /** RUNNING, SUCCESS, FAILED or MISSED. */
    @Column(nullable = false, length = 10)
    private String status;

    @Column(length = 1000)
    private String message;

    @Column(nullable = false, length = 100)
    private String server;

    /** "schedule" or the admin who pressed "Run now". */
    @Column(name = "triggered_by", nullable = false, length = 100)
    private String triggeredBy;

    /** Owner token: every write for this run must present it. */
    @Column(name = "lease_token", nullable = false, length = 36)
    private String leaseToken;

    /** Last heartbeat, written with the database's clock. */
    @Column(name = "heartbeat_at")
    private LocalDateTime heartbeatAt;

    public Long getId() { return id; }
    public String getLeaseToken() { return leaseToken; }
    public void setLeaseToken(String leaseToken) { this.leaseToken = leaseToken; }
    public LocalDateTime getHeartbeatAt() { return heartbeatAt; }
    public void setHeartbeatAt(LocalDateTime heartbeatAt) { this.heartbeatAt = heartbeatAt; }
    public Long getJobId() { return jobId; }
    public void setJobId(Long jobId) { this.jobId = jobId; }
    public String getJobName() { return jobName; }
    public void setJobName(String jobName) { this.jobName = jobName; }
    public String getJobType() { return jobType; }
    public void setJobType(String jobType) { this.jobType = jobType; }
    public LocalDateTime getScheduledFor() { return scheduledFor; }
    public void setScheduledFor(LocalDateTime scheduledFor) { this.scheduledFor = scheduledFor; }
    public LocalDateTime getStartedAt() { return startedAt; }
    public void setStartedAt(LocalDateTime startedAt) { this.startedAt = startedAt; }
    public LocalDateTime getFinishedAt() { return finishedAt; }
    public void setFinishedAt(LocalDateTime finishedAt) { this.finishedAt = finishedAt; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
    public String getServer() { return server; }
    public void setServer(String server) { this.server = server; }
    public String getTriggeredBy() { return triggeredBy; }
    public void setTriggeredBy(String triggeredBy) { this.triggeredBy = triggeredBy; }
}
