$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$pgBin = "$env:LOCALAPPDATA\Programs\PostgreSQL\17\pgsql\bin"
$pgData = "$env:LOCALAPPDATA\Programs\PostgreSQL\17\data"
$pgLog = "$env:LOCALAPPDATA\Programs\PostgreSQL\17\pg.log"

$psql = if (Test-Path "$pgBin\psql.exe") { "$pgBin\psql.exe" } else { "psql" }
if ((Test-Path "$pgBin\pg_ctl.exe") -and (Test-Path "$pgData\PG_VERSION")) {
    & "$pgBin\pg_isready.exe" -h 127.0.0.1 -p 5432 *>$null
    if ($LASTEXITCODE -ne 0) {
        Start-Process -FilePath "$pgBin\pg_ctl.exe" -ArgumentList "-D", "`"$pgData`"", "-l", "`"$pgLog`"", "-o", "`"-p 5432`"", "start" -WindowStyle Hidden
        for ($i = 0; $i -lt 40; $i++) {
            Start-Sleep -Milliseconds 300
            & "$pgBin\pg_isready.exe" -h 127.0.0.1 -p 5432 *>$null
            if ($LASTEXITCODE -eq 0) { break }
        }
    }
}

if (-not $env:PGPASSWORD) { $env:PGPASSWORD = 'postgres' }

Write-Host "Resetting afterspent_db to clean synthetic seed baseline..." -ForegroundColor Cyan
& $psql -h 127.0.0.1 -p 5432 -U postgres -v ON_ERROR_STOP=1 -f "$root\sql\01_setup_db_and_role.sql"
& $psql -h 127.0.0.1 -p 5432 -U postgres -d afterspent_db -v ON_ERROR_STOP=1 -f "$root\sql\02_schema.sql"
& $psql -h 127.0.0.1 -p 5432 -U postgres -d afterspent_db -v ON_ERROR_STOP=1 -f "$root\sql\03_grants.sql"
& $psql -h 127.0.0.1 -p 5432 -U postgres -d afterspent_db -v ON_ERROR_STOP=1 -f "$root\sql\04_seed_data.sql"
Write-Host "Database reset complete!" -ForegroundColor Green
