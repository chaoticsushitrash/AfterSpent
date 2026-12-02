@echo off
title AfterSpent PostgreSQL 17 Console (afterspent_db)
set "PGBIN=%LOCALAPPDATA%\Programs\PostgreSQL\17\pgsql\bin"
set "PGPASSWORD=postgres"
echo ============================================================
echo   Connected to PostgreSQL 17 - Database: afterspent_db
echo   Quick commands:
echo     \dt                                (list all 7 tables)
echo     SELECT * FROM wallets;             (view wallets)
echo     SELECT * FROM expense_vouchers;    (view vouchers)
echo     SELECT * FROM audit_logs;          (view audit trail)
echo     \q                                 (exit)
echo ============================================================
echo.
"%PGBIN%\psql.exe" -h 127.0.0.1 -p 5432 -U postgres -d afterspent_db
pause
