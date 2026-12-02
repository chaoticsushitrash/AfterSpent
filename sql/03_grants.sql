-- ============================================================================
-- AfterSpent - Step 3: Least-Privilege Grants for Application DB Account
-- Run as postgres against afterspent_db:
--   psql -U postgres -d afterspent_db -f sql/03_grants.sql
-- ============================================================================

REVOKE ALL ON DATABASE afterspent_db FROM PUBLIC;
REVOKE ALL ON SCHEMA public FROM PUBLIC;

GRANT CONNECT ON DATABASE afterspent_db TO afterspent_app;
GRANT USAGE ON SCHEMA public TO afterspent_app;

-- Operational tables: least-privilege DML only (no TRUNCATE, TRIGGER, REFERENCES, or DDL)
GRANT SELECT, INSERT, UPDATE ON TABLE users TO afterspent_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE accounts TO afterspent_app;
GRANT SELECT, INSERT, UPDATE ON TABLE wallets TO afterspent_app;
GRANT SELECT, INSERT, UPDATE ON TABLE wallet_requests TO afterspent_app;
GRANT SELECT, INSERT, UPDATE ON TABLE categories TO afterspent_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE expense_vouchers TO afterspent_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE voucher_items TO afterspent_app;
GRANT SELECT, INSERT ON TABLE wallet_topups TO afterspent_app;

-- Audit log is strictly append-only (SELECT + INSERT only; cannot UPDATE or DELETE history)
GRANT SELECT, INSERT ON TABLE audit_logs TO afterspent_app;

-- Reporting SQL views (read-only)
GRANT SELECT ON TABLE v_category_budget_status TO afterspent_app;
GRANT SELECT ON TABLE v_low_balance_wallets TO afterspent_app;
GRANT SELECT ON TABLE v_posted_expense_details TO afterspent_app;

-- Sequence permissions for SERIAL primary keys
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO afterspent_app;
