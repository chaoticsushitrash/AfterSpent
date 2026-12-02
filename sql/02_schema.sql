-- ============================================================================
-- AfterSpent - Step 2: Physical Database Schema (PostgreSQL 17, 3NF - 9 Tables)
-- Run as postgres against afterspent_db:
--   psql -U postgres -d afterspent_db -f sql/02_schema.sql
-- ============================================================================

DROP VIEW IF EXISTS v_posted_expense_details CASCADE;
DROP VIEW IF EXISTS v_low_balance_wallets CASCADE;
DROP VIEW IF EXISTS v_category_budget_status CASCADE;

DROP TABLE IF EXISTS wallet_requests CASCADE;
DROP TABLE IF EXISTS audit_logs CASCADE;
DROP TABLE IF EXISTS wallet_topups CASCADE;
DROP TABLE IF EXISTS voucher_items CASCADE;
DROP TABLE IF EXISTS expense_vouchers CASCADE;
DROP TABLE IF EXISTS categories CASCADE;
DROP TABLE IF EXISTS wallets CASCADE;
DROP TABLE IF EXISTS accounts CASCADE;
DROP TABLE IF EXISTS users CASCADE;

-- 1. Application Users (Authentication Credentials & Role-Based Access Control)
CREATE TABLE users (
    user_id        SERIAL PRIMARY KEY,
    username       VARCHAR(50)  NOT NULL UNIQUE,
    full_name      VARCHAR(100) NOT NULL,
    password_hash  VARCHAR(255) NOT NULL,
    role           VARCHAR(20)  NOT NULL CHECK (role IN ('OWNER', 'MEMBER')),
    is_active      BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at     TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 2. User Login Profiles / Accounts (Netflix-Style Character Picker, Saved Profiles & Status)
CREATE TABLE accounts (
    account_id          SERIAL PRIMARY KEY,
    user_id             INTEGER      NOT NULL UNIQUE REFERENCES users(user_id) ON DELETE CASCADE,
    display_name        VARCHAR(100) NOT NULL,
    avatar_key          VARCHAR(30)  NOT NULL DEFAULT 'nerd'
                        CHECK (avatar_key IN ('nerd', 'pizza', 'suncat', 'ghost', 'eepy', 'dum', 'custom')),
    custom_avatar_path  VARCHAR(255) NULL,
    show_on_login       BOOLEAN      NOT NULL DEFAULT TRUE,
    account_status      VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE'
                        CHECK (account_status IN ('ACTIVE', 'DEACTIVATED', 'DELETED')),
    updated_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 3. Wallets / Financial Accounts (Cash, E-Wallet, Bank, Savings - PHP Currency)
CREATE TABLE wallets (
    wallet_id              SERIAL PRIMARY KEY,
    wallet_code            VARCHAR(20)   NOT NULL UNIQUE,
    wallet_name            VARCHAR(100)  NOT NULL,
    wallet_type            VARCHAR(30)   NOT NULL CHECK (wallet_type IN ('CASH', 'E_WALLET', 'BANK', 'SAVINGS')),
    balance                NUMERIC(12,2) NOT NULL DEFAULT 0.00 CHECK (balance >= 0.00),
    low_balance_threshold  NUMERIC(12,2) NOT NULL DEFAULT 500.00 CHECK (low_balance_threshold >= 0.00),
    is_active              BOOLEAN       NOT NULL DEFAULT TRUE,
    created_by             INTEGER       NOT NULL REFERENCES users(user_id) ON DELETE RESTRICT,
    created_at             TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at             TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 4. Spending Categories & Monthly Budget Caps
CREATE TABLE categories (
    category_id     SERIAL PRIMARY KEY,
    category_code   VARCHAR(20)   NOT NULL UNIQUE,
    category_name   VARCHAR(80)   NOT NULL UNIQUE,
    monthly_budget  NUMERIC(12,2) NOT NULL DEFAULT 0.00 CHECK (monthly_budget >= 0.00),
    is_active       BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 5. Expense Vouchers (Transaction Header: supports DRAFT and POSTED lifecycle)
CREATE TABLE expense_vouchers (
    voucher_id     SERIAL PRIMARY KEY,
    voucher_no     VARCHAR(30)   NOT NULL UNIQUE,
    wallet_id      INTEGER       NOT NULL REFERENCES wallets(wallet_id) ON DELETE RESTRICT,
    created_by     INTEGER       NOT NULL REFERENCES users(user_id) ON DELETE RESTRICT,
    merchant_name  VARCHAR(120)  NOT NULL,
    expense_date   DATE          NOT NULL,
    status         VARCHAR(15)   NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'POSTED')),
    total_amount   NUMERIC(12,2) NOT NULL DEFAULT 0.00 CHECK (total_amount >= 0.00),
    notes          TEXT,
    posted_at      TIMESTAMP     NULL,
    created_at     TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 6. Voucher Line Items (Associative Entity resolving M:N between expense_vouchers and categories)
CREATE TABLE voucher_items (
    item_id           SERIAL PRIMARY KEY,
    voucher_id        INTEGER       NOT NULL REFERENCES expense_vouchers(voucher_id) ON DELETE CASCADE,
    category_id       INTEGER       NOT NULL REFERENCES categories(category_id) ON DELETE RESTRICT,
    item_description  VARCHAR(150)  NOT NULL,
    quantity          INTEGER       NOT NULL DEFAULT 1 CHECK (quantity > 0),
    unit_price        NUMERIC(12,2) NOT NULL CHECK (unit_price > 0.00)
);

-- 7. Wallet Top-Ups / Income Deposits (Allowance, Salary, Refunds)
CREATE TABLE wallet_topups (
    topup_id      SERIAL PRIMARY KEY,
    wallet_id     INTEGER       NOT NULL REFERENCES wallets(wallet_id) ON DELETE RESTRICT,
    created_by    INTEGER       NOT NULL REFERENCES users(user_id) ON DELETE RESTRICT,
    source_name   VARCHAR(120)  NOT NULL,
    amount        NUMERIC(12,2) NOT NULL CHECK (amount > 0.00),
    topup_date    DATE          NOT NULL,
    notes         TEXT,
    created_at    TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 8. Security & Activity Audit Log (Append-Only for Application Account)
CREATE TABLE audit_logs (
    audit_id     SERIAL PRIMARY KEY,
    user_id      INTEGER      NOT NULL REFERENCES users(user_id) ON DELETE RESTRICT,
    action_type  VARCHAR(50)  NOT NULL,
    entity_name  VARCHAR(50)  NOT NULL,
    entity_id    INTEGER      NULL,
    details      TEXT         NOT NULL,
    created_at   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 9. Wallet Creation Requests (Member submits -> Owner/Admin approves or rejects)
CREATE TABLE wallet_requests (
    request_id             SERIAL PRIMARY KEY,
    requested_by           INTEGER       NOT NULL REFERENCES users(user_id) ON DELETE RESTRICT,
    wallet_code            VARCHAR(20)   NOT NULL,
    wallet_name            VARCHAR(100)  NOT NULL,
    wallet_type            VARCHAR(30)   NOT NULL CHECK (wallet_type IN ('CASH', 'E_WALLET', 'BANK', 'SAVINGS')),
    initial_balance        NUMERIC(12,2) NOT NULL DEFAULT 0.00 CHECK (initial_balance >= 0.00),
    low_balance_threshold  NUMERIC(12,2) NOT NULL DEFAULT 500.00 CHECK (low_balance_threshold >= 0.00),
    reason                 TEXT          NOT NULL,
    status                 VARCHAR(20)   NOT NULL DEFAULT 'PENDING'
                           CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    reviewed_by            INTEGER       NULL REFERENCES users(user_id) ON DELETE RESTRICT,
    review_notes           TEXT          NULL,
    reviewed_at            TIMESTAMP     NULL,
    created_wallet_id      INTEGER       NULL REFERENCES wallets(wallet_id) ON DELETE SET NULL,
    created_at             TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- ============================================================================
-- Performance & Reporting Indexes
-- ============================================================================
CREATE INDEX idx_accounts_status_login   ON accounts(account_status, show_on_login);
CREATE INDEX idx_vouchers_status_date    ON expense_vouchers(status, expense_date);
CREATE INDEX idx_vouchers_wallet         ON expense_vouchers(wallet_id);
CREATE INDEX idx_vouchers_created_by     ON expense_vouchers(created_by);
CREATE INDEX idx_vouchers_merchant       ON expense_vouchers(LOWER(merchant_name));
CREATE INDEX idx_voucher_items_voucher   ON voucher_items(voucher_id);
CREATE INDEX idx_voucher_items_category  ON voucher_items(category_id);
CREATE INDEX idx_topups_wallet_date      ON wallet_topups(wallet_id, topup_date);
CREATE INDEX idx_audit_logs_created_at   ON audit_logs(created_at DESC);
CREATE INDEX idx_audit_logs_user         ON audit_logs(user_id);
CREATE INDEX idx_wallet_requests_status  ON wallet_requests(status, created_at DESC);
CREATE INDEX idx_wallet_requests_user    ON wallet_requests(requested_by);

-- ============================================================================
-- Database-Level Immutability Triggers (Defense-in-Depth for POSTED Vouchers)
-- Blocks UPDATE or DELETE of finalized POSTED vouchers/items even via direct SQL
-- ============================================================================
CREATE OR REPLACE FUNCTION fn_prevent_posted_voucher_mutation()
RETURNS TRIGGER AS $$
BEGIN
    IF OLD.status = 'POSTED' THEN
        RAISE EXCEPTION 'Cannot modify or delete POSTED expense voucher % (immutable financial record).', OLD.voucher_no
            USING ERRCODE = 'P0001';
    END IF;
    IF TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_prevent_posted_voucher_mutation
    BEFORE UPDATE OR DELETE ON expense_vouchers
    FOR EACH ROW
    EXECUTE FUNCTION fn_prevent_posted_voucher_mutation();

CREATE OR REPLACE FUNCTION fn_prevent_posted_item_mutation()
RETURNS TRIGGER AS $$
DECLARE
    v_status VARCHAR(15);
BEGIN
    SELECT status INTO v_status FROM expense_vouchers WHERE voucher_id = OLD.voucher_id;
    IF v_status = 'POSTED' THEN
        RAISE EXCEPTION 'Cannot modify or delete line items belonging to a POSTED expense voucher (voucher_id=%).', OLD.voucher_id
            USING ERRCODE = 'P0001';
    END IF;
    IF TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_prevent_posted_item_mutation
    BEFORE UPDATE OR DELETE ON voucher_items
    FOR EACH ROW
    EXECUTE FUNCTION fn_prevent_posted_item_mutation();

-- ============================================================================
-- Reporting SQL Views (Live Read-Only Virtual Tables — Preserves 9-Table 3NF)
-- ============================================================================
CREATE OR REPLACE VIEW v_category_budget_status AS
WITH posted_lines AS (
    SELECT vi.category_id,
           COUNT(DISTINCT ev.voucher_id) AS voucher_count,
           COALESCE(SUM(vi.quantity * vi.unit_price), 0.00) AS posted_spent
    FROM voucher_items vi
    JOIN expense_vouchers ev ON ev.voucher_id = vi.voucher_id
    WHERE ev.status = 'POSTED'
    GROUP BY vi.category_id
)
SELECT c.category_id,
       c.category_code,
       c.category_name,
       c.monthly_budget,
       COALESCE(pl.voucher_count, 0) AS voucher_count,
       COALESCE(pl.posted_spent, 0.00) AS posted_spent,
       (c.monthly_budget - COALESCE(pl.posted_spent, 0.00)) AS remaining_budget,
       CASE
           WHEN c.monthly_budget <= 0 THEN 0.0
           ELSE ROUND((COALESCE(pl.posted_spent, 0.00) / c.monthly_budget) * 100.0, 1)
       END AS percent_used,
       CASE
           WHEN c.monthly_budget <= 0 THEN 'UNCAPPED'
           WHEN COALESCE(pl.posted_spent, 0.00) >= c.monthly_budget THEN 'OVER_BUDGET'
           WHEN COALESCE(pl.posted_spent, 0.00) >= c.monthly_budget * 0.75 THEN 'WARNING'
           ELSE 'OK'
       END AS budget_status
FROM categories c
LEFT JOIN posted_lines pl ON pl.category_id = c.category_id
WHERE c.is_active = TRUE
ORDER BY percent_used DESC, c.category_name ASC;

CREATE OR REPLACE VIEW v_low_balance_wallets AS
SELECT w.wallet_id,
       w.wallet_code,
       w.wallet_name,
       w.wallet_type,
       w.balance,
       w.low_balance_threshold,
       (w.low_balance_threshold - w.balance) AS shortfall,
       u.full_name AS created_by_name
FROM wallets w
JOIN users u ON u.user_id = w.created_by
WHERE w.is_active = TRUE
  AND w.balance <= w.low_balance_threshold
ORDER BY w.balance ASC, w.wallet_name ASC;

CREATE OR REPLACE VIEW v_posted_expense_details AS
SELECT ev.voucher_id,
       ev.expense_date,
       ev.voucher_no,
       ev.merchant_name,
       w.wallet_code,
       w.wallet_name,
       c.category_code,
       c.category_name,
       vi.item_description,
       vi.quantity,
       vi.unit_price,
       (vi.quantity * vi.unit_price) AS line_total,
       u.username AS logged_by_username,
       u.full_name AS logged_by_name
FROM expense_vouchers ev
JOIN voucher_items vi ON vi.voucher_id = ev.voucher_id
JOIN wallets w ON w.wallet_id = ev.wallet_id
JOIN categories c ON c.category_id = vi.category_id
JOIN users u ON u.user_id = ev.created_by
WHERE ev.status = 'POSTED'
ORDER BY ev.expense_date DESC, ev.voucher_id DESC, vi.item_id ASC;
