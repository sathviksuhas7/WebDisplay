-- =====================================================================
-- V7: Scam Shield.
--
--  scam_checks
--      Three safety questions asked before a risky transfer. Each check is
--      issued by the server (PENDING) for one exact transfer (user + sender
--      account + recipient + amount), answered once (PASSED or BLOCKED) and,
--      if PASSED, used up by exactly one transfer.
--  scam_alerts
--      Created when a customer answers "yes" to any question. While an OPEN
--      alert's cooling_until is in the future, the customer cannot pay new
--      recipients or the recipient from that alert. Bank managers clear or
--      escalate each alert from Risk Review.
-- =====================================================================

CREATE TABLE scam_checks (
    id BIGINT NOT NULL AUTO_INCREMENT,
    check_id VARCHAR(36) NOT NULL,
    user_id BIGINT NOT NULL,
    customer_id BIGINT NOT NULL,
    sender_account_id BIGINT NOT NULL,
    recipient_account_number VARCHAR(30) NOT NULL,
    amount DECIMAL(19,2) NOT NULL,
    binding_hash VARCHAR(64) NOT NULL,
    status VARCHAR(10) NOT NULL,
    answers VARCHAR(100) NULL,
    expires_at DATETIME(6) NOT NULL,
    answered_at DATETIME(6) NULL,
    used_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT uk_scam_checks_check_id UNIQUE (check_id),
    KEY idx_scam_checks_user_binding_status (user_id, binding_hash, status),
    KEY idx_scam_checks_expires (expires_at)
) ENGINE=InnoDB;

CREATE TABLE scam_alerts (
    id BIGINT NOT NULL AUTO_INCREMENT,
    check_id VARCHAR(36) NOT NULL,
    customer_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    sender_account_id BIGINT NOT NULL,
    sender_account_number VARCHAR(30) NOT NULL,
    sender_name VARCHAR(150) NULL,
    recipient_account_number VARCHAR(30) NOT NULL,
    recipient_name VARCHAR(150) NULL,
    amount DECIMAL(19,2) NOT NULL,
    answered_yes VARCHAR(100) NOT NULL,
    status VARCHAR(12) NOT NULL DEFAULT 'OPEN',
    cooling_until DATETIME(6) NOT NULL,
    reviewed_by VARCHAR(100) NULL,
    review_note VARCHAR(500) NULL,
    reviewed_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT uk_scam_alerts_check_id UNIQUE (check_id),
    CONSTRAINT fk_scam_alerts_check
        FOREIGN KEY (check_id) REFERENCES scam_checks (check_id),
    KEY idx_scam_alerts_status_created (status, created_at),
    KEY idx_scam_alerts_customer_status_cooling (customer_id, status, cooling_until)
) ENGINE=InnoDB;
