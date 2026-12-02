@echo off
set "PGADMIN=%LOCALAPPDATA%\Programs\PostgreSQL\17\pgsql\pgAdmin 4\runtime\pgAdmin4.exe"
if exist "%PGADMIN%" (
    start "" "%PGADMIN%"
) else (
    echo pgAdmin 4 executable not found at "%PGADMIN%".
    pause
)
