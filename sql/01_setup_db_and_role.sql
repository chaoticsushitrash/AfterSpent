-- ============================================================================
-- AfterSpent - Step 1: Database and Least-Privilege Role Setup
-- Run as PostgreSQL superuser (postgres):
--   psql -U postgres -f sql/01_setup_db_and_role.sql
-- ============================================================================

-- Create least-privilege application role (cannot DROP tables, create DBs, or manage roles)
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'afterspent_app') THEN
        CREATE ROLE afterspent_app LOGIN PASSWORD 'ChangeMe_AfterSpent_2026!';
    END IF;
END
$$;

-- Create the application database if it does not already exist
SELECT 'CREATE DATABASE afterspent_db OWNER postgres'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'afterspent_db')\gexec
