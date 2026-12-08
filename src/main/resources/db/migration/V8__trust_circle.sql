-- =====================================================================
-- V8: TrustCircle - a prototype inspired by RBI's proposed Trusted Person
-- Mechanism (draft directions, 23 Nov 2026). A customer registers another
-- WebDisplay customer as a trusted person; internal account-to-account
-- transfers ABOVE the customer's threshold need that person's approval
-- within one hour of the request being shown to them.
--
--  trusted_persons    one row per relationship (history is kept; at most one
--                     live relationship per customer, enforced by the service
--                     under the customer-row lock)
--  trusted_approvals  one row per approval request, bound to one exact
--                     transfer (sender, recipient, amount, request ID)
-- =====================================================================

CREATE TABLE trusted_persons (
    id BIGINT NOT NULL AUTO_INCREMENT,
    customer_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    trusted_customer_id BIGINT NOT NULL,
    trusted_user_id BIGINT NOT NULL,
    -- INVITED, ACTIVE, DECLINED, CANCELLED, ENDED, STEPPED_DOWN
    status VARCHAR(16) NOT NULL,
    threshold DECIMAL(19,2) NOT NULL,
    activates_at DATETIME(6) NULL,
    pending_threshold DECIMAL(19,2) NULL,
    pending_threshold_at DATETIME(6) NULL,
    removal_at DATETIME(6) NULL,
    accepted_at DATETIME(6) NULL,
    ended_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT fk_trusted_persons_customer FOREIGN KEY (customer_id) REFERENCES customers (customer_id),
    CONSTRAINT fk_trusted_persons_trusted_customer FOREIGN KEY (trusted_customer_id) REFERENCES customers (customer_id),
    CONSTRAINT chk_trusted_persons_threshold CHECK (threshold > 0),
    -- status is deliberately NOT in any secondary index: status changes then touch
    -- only the row itself, never an index range another transaction has locked
    -- (this removed a real deadlock found by the concurrency tests).
    KEY idx_trusted_persons_customer (customer_id),
    KEY idx_trusted_persons_trusted_user (trusted_user_id)
) ENGINE=InnoDB;

CREATE TABLE trusted_approvals (
    id BIGINT NOT NULL AUTO_INCREMENT,
    approval_id VARCHAR(36) NOT NULL,
    relationship_id BIGINT NOT NULL,
    customer_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    trusted_user_id BIGINT NOT NULL,
    sender_account_id BIGINT NOT NULL,
    recipient_account_id BIGINT NOT NULL,
    recipient_account_number VARCHAR(30) NOT NULL,
    recipient_name VARCHAR(150) NULL,
    amount DECIMAL(19,2) NOT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    binding_hash VARCHAR(64) NOT NULL,
    -- PENDING, APPROVED, REJECTED, CANCELLED, EXPIRED, USED
    status VARCHAR(10) NOT NULL,
    -- until notified: created + 24 h; on first display to the trusted person:
    -- notified_at + 60 min (set once, never reset)
    deadline_at DATETIME(6) NOT NULL,
    notified_at DATETIME(6) NULL,
    decided_at DATETIME(6) NULL,
    -- min(decided_at + 15 min, deadline_at)
    approved_until DATETIME(6) NULL,
    used_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT uk_trusted_approvals_approval_id UNIQUE (approval_id),
    CONSTRAINT fk_trusted_approvals_relationship FOREIGN KEY (relationship_id) REFERENCES trusted_persons (id),
    CONSTRAINT fk_trusted_approvals_sender FOREIGN KEY (sender_account_id) REFERENCES accounts (id),
    CONSTRAINT fk_trusted_approvals_recipient FOREIGN KEY (recipient_account_id) REFERENCES accounts (id),
    CONSTRAINT chk_trusted_approvals_amount CHECK (amount > 0),
    -- status, notified_at and deadline_at are deliberately NOT in any secondary
    -- index: changing them then touches only the row itself (see trusted_persons).
    KEY idx_trusted_approvals_trusted_user (trusted_user_id),
    KEY idx_trusted_approvals_user_binding (user_id, binding_hash),
    KEY idx_trusted_approvals_relationship (relationship_id)
) ENGINE=InnoDB;
