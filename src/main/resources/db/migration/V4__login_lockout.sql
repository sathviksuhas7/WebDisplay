-- =====================================================================
-- V4: sign-in lockout.
--
-- One row per username that recently failed to sign in (also for usernames
-- that do not exist, so the lock message never reveals which ones are real).
-- Rows are removed automatically after a quiet week.
-- =====================================================================

CREATE TABLE login_throttles (
    username_key VARCHAR(150) NOT NULL,
    failed_count INT NOT NULL DEFAULT 0,
    window_started_at DATETIME(6) NULL,
    locked_until DATETIME(6) NULL,
    lock_count INT NOT NULL DEFAULT 0,
    last_failed_at DATETIME(6) NULL,
    last_failed_ip VARCHAR(45) NULL,
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (username_key),
    KEY idx_login_throttles_locked_until (locked_until),
    KEY idx_login_throttles_updated_at (updated_at)
) ENGINE=InnoDB;
