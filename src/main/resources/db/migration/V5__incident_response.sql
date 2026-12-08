-- =====================================================================
-- V5: incident response.
--
-- security_alerts : attack spikes found by the alert monitor (open until an
--                   admin acknowledges them).
-- blocked_ips     : IP addresses an admin has blocked for a set time.
-- users           : optional admin block on an account (until a time).
--
-- Only new tables and two new nullable columns: existing data is untouched.
-- Emergency Security Mode switches live in the existing app_settings table.
-- =====================================================================

CREATE TABLE security_alerts (
    id BIGINT NOT NULL AUTO_INCREMENT,
    alert_type VARCHAR(40) NOT NULL,
    severity VARCHAR(10) NOT NULL,
    status VARCHAR(15) NOT NULL,
    title VARCHAR(200) NOT NULL,
    details VARCHAR(2000) NULL,
    event_count INT NOT NULL,
    first_seen_at DATETIME(6) NOT NULL,
    last_seen_at DATETIME(6) NOT NULL,
    acknowledged_by VARCHAR(100) NULL,
    acknowledged_at DATETIME(6) NULL,
    PRIMARY KEY (id),
    KEY idx_security_alerts_status (status, alert_type),
    KEY idx_security_alerts_last_seen (last_seen_at)
) ENGINE=InnoDB;

CREATE TABLE blocked_ips (
    ip_address VARCHAR(45) NOT NULL,
    reason VARCHAR(255) NOT NULL,
    blocked_by VARCHAR(100) NOT NULL,
    blocked_at DATETIME(6) NOT NULL,
    blocked_until DATETIME(6) NOT NULL,
    PRIMARY KEY (ip_address),
    KEY idx_blocked_ips_until (blocked_until)
) ENGINE=InnoDB;

ALTER TABLE users
    ADD COLUMN blocked_until DATETIME(6) NULL,
    ADD COLUMN blocked_reason VARCHAR(255) NULL;

-- Speeds up the alert monitor's "events of these kinds in the last 5 minutes".
CREATE INDEX idx_audit_logs_action_created ON audit_logs (action, created_at);
