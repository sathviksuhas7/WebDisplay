-- =====================================================================
-- V3: transfer protection.
--
--  accounts.transfers_frozen / frozen_reason / frozen_at
--      "This wasn't me" and bank-manager escalation freeze outgoing money.
--  accounts.version
--      optimistic locking: two operations saving the same account can no
--      longer silently overwrite each other's balance.
--  bank_transactions.idempotency_key
--      a retried / double-clicked transfer can never move money twice.
--  transfer_otp_challenges
--      one-time codes, each bound to one exact transfer.
--  transfer_reviews
--      transfers flagged by the risk rules, for bank manager review.
--  indexes for the new daily-limit, velocity and history queries.
-- =====================================================================

ALTER TABLE accounts
    ADD COLUMN transfers_frozen BIT NOT NULL DEFAULT b'0',
    ADD COLUMN frozen_reason VARCHAR(255) NULL,
    ADD COLUMN frozen_at DATETIME(6) NULL,
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

ALTER TABLE bank_transactions
    ADD COLUMN idempotency_key VARCHAR(64) NULL,
    ADD CONSTRAINT uk_bank_transactions_idempotency UNIQUE (initiated_by, idempotency_key);

CREATE INDEX idx_transactions_account_type_date
    ON transactions (account_id, transaction_type, transaction_date);

CREATE INDEX idx_bank_transactions_pair
    ON bank_transactions (from_account_id, to_account_id, transaction_type, status);

CREATE INDEX idx_audit_logs_user_action_time
    ON audit_logs (user_id, action, created_at);

CREATE INDEX idx_audit_logs_username_action_time
    ON audit_logs (username, action, created_at);

CREATE TABLE transfer_otp_challenges (
    id BIGINT NOT NULL AUTO_INCREMENT,
    challenge_id VARCHAR(36) NOT NULL,
    user_id BIGINT NOT NULL,
    binding_hash VARCHAR(64) NOT NULL,
    sent_to VARCHAR(80) NOT NULL,
    otp_hash VARCHAR(255) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    expires_at DATETIME(6) NOT NULL,
    verified_at DATETIME(6) NULL,
    used_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT uk_transfer_otp_challenge_id UNIQUE (challenge_id),
    KEY idx_transfer_otp_user (user_id),
    KEY idx_transfer_otp_expires (expires_at)
) ENGINE=InnoDB;

CREATE TABLE transfer_reviews (
    id BIGINT NOT NULL AUTO_INCREMENT,
    bank_transaction_id BIGINT NOT NULL,
    reference_number VARCHAR(40) NOT NULL,
    sender_account_id BIGINT NOT NULL,
    sender_account_number VARCHAR(30) NOT NULL,
    sender_name VARCHAR(150) NULL,
    customer_id BIGINT NULL,
    recipient_account_number VARCHAR(30) NOT NULL,
    recipient_name VARCHAR(150) NULL,
    amount DECIMAL(19,2) NOT NULL,
    risk_score INT NOT NULL,
    reasons VARCHAR(1000) NOT NULL,
    otp_verified BIT NOT NULL DEFAULT b'0',
    status VARCHAR(20) NOT NULL DEFAULT 'OPEN',
    reviewed_by VARCHAR(100) NULL,
    review_note VARCHAR(500) NULL,
    reviewed_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    KEY idx_transfer_reviews_status_created (status, created_at),
    CONSTRAINT fk_transfer_reviews_bank_transaction
        FOREIGN KEY (bank_transaction_id) REFERENCES bank_transactions (id)
) ENGINE=InnoDB;
