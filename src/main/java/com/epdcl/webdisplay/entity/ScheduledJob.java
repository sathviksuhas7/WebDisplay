package com.epdcl.webdisplay.entity;

import jakarta.persistence.*;

import java.time.LocalDateTime;

/**
 * A job an admin scheduled from the dashboard. The job type (what it does) is
 * fixed in code; the schedule and the details (params_json) are set here.
 */
@Entity
@Table(name = "scheduled_jobs")
public class ScheduledJob {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "job_type", nullable = false, length = 50)
    private String jobType;

    @Column(name = "params_json", nullable = false, length = 2000)
    private String paramsJson;

    /** ONCE, DAILY or EVERY_MINUTES. */
    @Column(name = "schedule_type", nullable = false, length = 20)
    private String scheduleType;

    @Column(name = "run_at")
    private LocalDateTime runAt;

    /** HH:mm for DAILY. */
    @Column(name = "time_of_day", length = 5)
    private String timeOfDay;

    @Column(name = "interval_minutes")
    private Integer intervalMinutes;

    @Column(nullable = false)
    private boolean enabled;

    @Column(name = "next_run_at")
    private LocalDateTime nextRunAt;

    /** Token of the run that currently holds this job (null when not running). */
    @Column(name = "running_token", length = 36)
    private String runningToken;

    @Column(name = "running_since")
    private LocalDateTime runningSince;

    @Column(name = "running_on", length = 100)
    private String runningOn;

    @Column(name = "last_run_at")
    private LocalDateTime lastRunAt;

    @Column(name = "last_status", length = 10)
    private String lastStatus;

    @Column(name = "last_message", length = 1000)
    private String lastMessage;

    @Column(name = "created_by", nullable = false, length = 100)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_by", nullable = false, length = 100)
    private String updatedBy;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getJobType() { return jobType; }
    public void setJobType(String jobType) { this.jobType = jobType; }
    public String getParamsJson() { return paramsJson; }
    public void setParamsJson(String paramsJson) { this.paramsJson = paramsJson; }
    public String getScheduleType() { return scheduleType; }
    public void setScheduleType(String scheduleType) { this.scheduleType = scheduleType; }
    public LocalDateTime getRunAt() { return runAt; }
    public void setRunAt(LocalDateTime runAt) { this.runAt = runAt; }
    public String getTimeOfDay() { return timeOfDay; }
    public void setTimeOfDay(String timeOfDay) { this.timeOfDay = timeOfDay; }
    public Integer getIntervalMinutes() { return intervalMinutes; }
    public void setIntervalMinutes(Integer intervalMinutes) { this.intervalMinutes = intervalMinutes; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public LocalDateTime getNextRunAt() { return nextRunAt; }
    public void setNextRunAt(LocalDateTime nextRunAt) { this.nextRunAt = nextRunAt; }
    public String getRunningToken() { return runningToken; }
    public void setRunningToken(String runningToken) { this.runningToken = runningToken; }
    public LocalDateTime getRunningSince() { return runningSince; }
    public void setRunningSince(LocalDateTime runningSince) { this.runningSince = runningSince; }
    public String getRunningOn() { return runningOn; }
    public void setRunningOn(String runningOn) { this.runningOn = runningOn; }
    public LocalDateTime getLastRunAt() { return lastRunAt; }
    public void setLastRunAt(LocalDateTime lastRunAt) { this.lastRunAt = lastRunAt; }
    public String getLastStatus() { return lastStatus; }
    public void setLastStatus(String lastStatus) { this.lastStatus = lastStatus; }
    public String getLastMessage() { return lastMessage; }
    public void setLastMessage(String lastMessage) { this.lastMessage = lastMessage; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public String getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(String updatedBy) { this.updatedBy = updatedBy; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
