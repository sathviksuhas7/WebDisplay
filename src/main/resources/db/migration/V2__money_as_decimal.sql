-- =====================================================================
-- V2: store money as exact DECIMAL(19,2) instead of binary floating point.
--
-- DOUBLE cannot hold most paise values exactly (0.10 + 0.20 != 0.30), so
-- balances could drift by fractions of a paisa over many transactions.
-- Existing values are rounded to the nearest paisa, which also removes any
-- drift that has already built up.
--
-- bank_transactions.amount was already DECIMAL(15,2) and is unchanged.
-- =====================================================================

UPDATE accounts SET balance = 0 WHERE balance IS NULL;

ALTER TABLE accounts
    MODIFY balance DECIMAL(19,2) NOT NULL DEFAULT 0.00;

ALTER TABLE transactions
    MODIFY amount DECIMAL(19,2) NOT NULL,
    MODIFY balance_after_transaction DECIMAL(19,2) NULL;
