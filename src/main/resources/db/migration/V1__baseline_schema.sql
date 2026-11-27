-- =====================================================================
-- V1: the WebDisplay schema as it was before Flyway was introduced.
--
-- Only runs on a NEW, EMPTY database. An existing database is "baselined"
-- at version 1 instead (spring.flyway.baseline-on-migrate=true), so this
-- file is skipped there and only V2 and later are applied.
--
-- Generated from the JPA entities of the previous version with Hibernate's
-- MySQL type rules, then checked by applying it to MySQL 8.
-- =====================================================================

CREATE TABLE accounts (
    id bigint NOT NULL AUTO_INCREMENT,
    branch_name varchar(255),
    district varchar(255),
    created_at datetime(6) NOT NULL,
    account_number varchar(255),
    account_holder_name varchar(255),
    account_type varchar(20) NOT NULL,
    balance float(53) NOT NULL,
    active bit NOT NULL,
    customer_id bigint,
    PRIMARY KEY (id),
    CONSTRAINT uk_accounts_account_number UNIQUE (account_number)
) ENGINE=InnoDB;

CREATE TABLE app_settings (
    setting_key varchar(100) NOT NULL,
    setting_value varchar(255) NOT NULL,
    updated_at datetime(6) NOT NULL,
    PRIMARY KEY (setting_key)
) ENGINE=InnoDB;

CREATE TABLE audit_logs (
    id bigint NOT NULL AUTO_INCREMENT,
    user_id bigint,
    username varchar(100) NOT NULL,
    role varchar(20),
    action varchar(60) NOT NULL,
    details varchar(1000),
    ip_address varchar(45),
    user_agent varchar(500),
    created_at datetime(6) NOT NULL,
    PRIMARY KEY (id)
) ENGINE=InnoDB;

CREATE TABLE bank_transactions (
    id bigint NOT NULL AUTO_INCREMENT,
    reference_number varchar(40) NOT NULL,
    from_account_id bigint,
    from_account_number varchar(30),
    from_account_name varchar(150),
    to_account_id bigint,
    to_account_number varchar(30),
    to_account_name varchar(150),
    transaction_type varchar(30) NOT NULL,
    amount decimal(15,2) NOT NULL,
    status varchar(20) NOT NULL,
    description varchar(255),
    initiated_by bigint,
    transaction_date datetime(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_bank_transactions_reference_number UNIQUE (reference_number)
) ENGINE=InnoDB;

CREATE TABLE beneficiaries (
    id bigint NOT NULL AUTO_INCREMENT,
    customer_id bigint NOT NULL,
    account_id bigint NOT NULL,
    nickname varchar(60) NOT NULL,
    created_at datetime(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_beneficiaries_1 UNIQUE (customer_id, account_id)
) ENGINE=InnoDB;

CREATE TABLE customers (
    customer_id bigint NOT NULL AUTO_INCREMENT,
    user_id bigint,
    customer_name varchar(255) NOT NULL,
    phone varchar(255),
    address varchar(255),
    date_of_birth date,
    PRIMARY KEY (customer_id),
    CONSTRAINT uk_customers_user_id UNIQUE (user_id)
) ENGINE=InnoDB;

CREATE TABLE customer_address_change_requests (
    id bigint NOT NULL AUTO_INCREMENT,
    customer_id bigint NOT NULL,
    requested_address varchar(1000) NOT NULL,
    proof_file_name varchar(255) NOT NULL,
    proof_storage_path varchar(1000) NOT NULL,
    status varchar(20) NOT NULL,
    review_reason varchar(1000),
    reviewed_by bigint,
    created_at datetime(6) DEFAULT CURRENT_TIMESTAMP(6),
    reviewed_at datetime(6),
    PRIMARY KEY (id)
) ENGINE=InnoDB;

CREATE TABLE customer_id_documents (
    id bigint NOT NULL AUTO_INCREMENT,
    customer_id bigint NOT NULL,
    account_id bigint NOT NULL,
    original_file_name varchar(255) NOT NULL,
    stored_file_name varchar(255) NOT NULL,
    content_type varchar(255) NOT NULL,
    file_path varchar(1000) NOT NULL,
    verification_status varchar(255) NOT NULL,
    rejection_reason varchar(255),
    uploaded_at datetime(6) NOT NULL,
    reviewed_at datetime(6),
    uploaded_by_user_id bigint,
    PRIMARY KEY (id)
) ENGINE=InnoDB;

CREATE TABLE employees (
    employee_id bigint NOT NULL AUTO_INCREMENT,
    employee_type varchar(20) NOT NULL,
    user_id bigint NOT NULL,
    employee_name varchar(255) NOT NULL,
    department varchar(255),
    designation varchar(255),
    phone varchar(255),
    PRIMARY KEY (employee_id),
    CONSTRAINT uk_employees_user_id UNIQUE (user_id)
) ENGINE=InnoDB;

CREATE TABLE profile_otp_challenges (
    id bigint NOT NULL AUTO_INCREMENT,
    challenge_id varchar(36) NOT NULL,
    user_id bigint NOT NULL,
    purpose varchar(40) NOT NULL,
    channel varchar(10) NOT NULL,
    destination varchar(255) NOT NULL,
    otp_hash varchar(255) NOT NULL,
    expires_at datetime(6) NOT NULL,
    attempts integer NOT NULL,
    verified_at datetime(6),
    created_at datetime(6) DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT uk_profile_otp_challenges_challenge_id UNIQUE (challenge_id)
) ENGINE=InnoDB;

CREATE TABLE support_tickets (
    ticket_id bigint NOT NULL AUTO_INCREMENT,
    customer_id bigint NOT NULL,
    assigned_employee_id bigint,
    category varchar(100) NOT NULL,
    subject varchar(200) NOT NULL,
    description text NOT NULL,
    priority varchar(20) NOT NULL,
    status varchar(30) NOT NULL,
    created_via varchar(30) NOT NULL,
    resolution_remarks text,
    customer_remarks text,
    employee_updates text,
    created_at datetime(6) NOT NULL,
    updated_at datetime(6) NOT NULL,
    sla_deadline datetime(6) NOT NULL,
    is_escalated bit NOT NULL,
    escalated_at datetime(6),
    conversation_ended bit NOT NULL,
    conversation_ended_at datetime(6),
    conversation_ended_by varchar(120),
    PRIMARY KEY (ticket_id)
) ENGINE=InnoDB;

CREATE TABLE ticket_conversation_messages (
    message_id bigint NOT NULL AUTO_INCREMENT,
    ticket_id bigint NOT NULL,
    sender_type varchar(20) NOT NULL,
    sender_name varchar(120) NOT NULL,
    message text NOT NULL,
    created_at datetime(6) NOT NULL,
    PRIMARY KEY (message_id)
) ENGINE=InnoDB;

CREATE TABLE ticket_remarks (
    remark_id bigint NOT NULL AUTO_INCREMENT,
    ticket_id bigint NOT NULL,
    employee_id bigint NOT NULL,
    remarks text NOT NULL,
    created_at datetime(6) NOT NULL,
    PRIMARY KEY (remark_id)
) ENGINE=InnoDB;

CREATE TABLE transactions (
    id bigint NOT NULL AUTO_INCREMENT,
    account_id bigint NOT NULL,
    bank_transaction_id bigint,
    transaction_type varchar(255) NOT NULL,
    amount float(53) NOT NULL,
    transaction_date datetime(6) NOT NULL,
    balance_after_transaction float(53) NOT NULL,
    PRIMARY KEY (id)
) ENGINE=InnoDB;

CREATE TABLE users (
    id bigint NOT NULL AUTO_INCREMENT,
    username varchar(255) NOT NULL,
    email varchar(255),
    password varchar(255) NOT NULL,
    role enum('ADMIN','EMPLOYEE','BANK_MANAGER','CUSTOMER','HELPDESK') NOT NULL,
    must_change_password bit NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_users_username UNIQUE (username),
    CONSTRAINT uk_users_email UNIQUE (email)
) ENGINE=InnoDB;

CREATE TABLE user_active_sessions (
    id bigint NOT NULL AUTO_INCREMENT,
    user_id bigint NOT NULL,
    session_id_hash varchar(64) NOT NULL,
    active bit NOT NULL,
    created_at datetime(6) NOT NULL,
    last_activity_at datetime(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_user_active_sessions_1 UNIQUE (user_id)
) ENGINE=InnoDB;

ALTER TABLE accounts ADD CONSTRAINT fk_accounts_customer_id FOREIGN KEY (customer_id) REFERENCES customers (customer_id);
ALTER TABLE beneficiaries ADD CONSTRAINT fk_beneficiaries_customer_id FOREIGN KEY (customer_id) REFERENCES customers (customer_id);
ALTER TABLE beneficiaries ADD CONSTRAINT fk_beneficiaries_account_id FOREIGN KEY (account_id) REFERENCES accounts (id);
ALTER TABLE customers ADD CONSTRAINT fk_customers_user_id FOREIGN KEY (user_id) REFERENCES users (id);
ALTER TABLE customer_id_documents ADD CONSTRAINT fk_customer_id_documents_customer_id FOREIGN KEY (customer_id) REFERENCES customers (customer_id);
ALTER TABLE customer_id_documents ADD CONSTRAINT fk_customer_id_documents_account_id FOREIGN KEY (account_id) REFERENCES accounts (id);
ALTER TABLE employees ADD CONSTRAINT fk_employees_user_id FOREIGN KEY (user_id) REFERENCES users (id);
ALTER TABLE support_tickets ADD CONSTRAINT fk_support_tickets_customer_id FOREIGN KEY (customer_id) REFERENCES customers (customer_id);
ALTER TABLE support_tickets ADD CONSTRAINT fk_support_tickets_assigned_employee_id FOREIGN KEY (assigned_employee_id) REFERENCES employees (employee_id);
ALTER TABLE ticket_conversation_messages ADD CONSTRAINT fk_ticket_conversation_messages_ticket_id FOREIGN KEY (ticket_id) REFERENCES support_tickets (ticket_id);
ALTER TABLE ticket_remarks ADD CONSTRAINT fk_ticket_remarks_ticket_id FOREIGN KEY (ticket_id) REFERENCES support_tickets (ticket_id);
ALTER TABLE ticket_remarks ADD CONSTRAINT fk_ticket_remarks_employee_id FOREIGN KEY (employee_id) REFERENCES employees (employee_id);
ALTER TABLE transactions ADD CONSTRAINT fk_transactions_account_id FOREIGN KEY (account_id) REFERENCES accounts (id);
ALTER TABLE transactions ADD CONSTRAINT fk_transactions_bank_transaction_id FOREIGN KEY (bank_transaction_id) REFERENCES bank_transactions (id);

-- Default site theme (same row the old database/remaining-work-migration.sql created).
INSERT INTO app_settings (setting_key, setting_value, updated_at)
VALUES ('site_theme', 'LIGHT', NOW(6));
