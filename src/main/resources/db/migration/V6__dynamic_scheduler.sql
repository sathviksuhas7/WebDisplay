-- =====================================================================
-- V6: dynamic job scheduler.
--
-- scheduled_jobs     : jobs an admin creates in the "Job Scheduler" tab.
--                      What a job DOES is fixed in code (job_type); when it
--                      runs and with which details is set here.
-- scheduled_job_runs : history of every run (when, where, result).
--
-- Reliability: each run has a lease token and a heartbeat (written with the
-- database's clock). A run whose heartbeat stops is marked FAILED by whichever
-- server notices first (one conditional UPDATE, so only one can), and every
-- write for a run checks the token, so a server that lost a run cannot change it.
--
-- New tables only: existing data is untouched.
-- =====================================================================

CREATE TABLE scheduled_jobs (
    id BIGINT NOT NULL AUTO_INCREMENT,
    name VARCHAR(100) NOT NULL,
    job_type VARCHAR(50) NOT NULL,
    params_json VARCHAR(2000) NOT NULL,
    schedule_type VARCHAR(20) NOT NULL,
    run_at DATETIME(6) NULL,
    time_of_day VARCHAR(5) NULL,
    interval_minutes INT NULL,
    enabled BIT NOT NULL,
    next_run_at DATETIME(6) NULL,
    running_token VARCHAR(36) NULL,
    running_since DATETIME(6) NULL,
    running_on VARCHAR(100) NULL,
    last_run_at DATETIME(6) NULL,
    last_status VARCHAR(10) NULL,
    last_message VARCHAR(1000) NULL,
    created_by VARCHAR(100) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_by VARCHAR(100) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_scheduled_jobs_due (enabled, next_run_at)
) ENGINE=InnoDB;

CREATE TABLE scheduled_job_runs (
    id BIGINT NOT NULL AUTO_INCREMENT,
    job_id BIGINT NOT NULL,
    job_name VARCHAR(100) NOT NULL,
    job_type VARCHAR(50) NOT NULL,
    scheduled_for DATETIME(6) NULL,
    started_at DATETIME(6) NOT NULL,
    finished_at DATETIME(6) NULL,
    status VARCHAR(10) NOT NULL,
    message VARCHAR(1000) NULL,
    server VARCHAR(100) NOT NULL,
    triggered_by VARCHAR(100) NOT NULL,
    lease_token VARCHAR(36) NOT NULL,
    heartbeat_at DATETIME(6) NULL,
    PRIMARY KEY (id),
    KEY idx_scheduled_job_runs_live (status, heartbeat_at),
    KEY idx_scheduled_job_runs_job (job_id, started_at),
    KEY idx_scheduled_job_runs_started (started_at)
) ENGINE=InnoDB;
