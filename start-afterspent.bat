@echo off
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0run.ps1"
if errorlevel 1 (
    echo.
    echo If PostgreSQL refused to start because this window is Administrator,
    echo close this window and double-click start-afterspent.bat normally (non-Admin).
    pause
)
