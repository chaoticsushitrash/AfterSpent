param(
    [switch]$TestOnly,
    [switch]$ForceCompile
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root

# Auto-start local PostgreSQL 17 cleanly (never pipe pg_ctl to Out-Null or PowerShell waits on child stdout!)
$pgBin = "$env:LOCALAPPDATA\Programs\PostgreSQL\17\pgsql\bin"
$pgData = "$env:LOCALAPPDATA\Programs\PostgreSQL\17\data"
$pgLog = "$env:LOCALAPPDATA\Programs\PostgreSQL\17\pg.log"
if ((Test-Path "$pgBin\pg_ctl.exe") -and (Test-Path "$pgData\PG_VERSION")) {
    & "$pgBin\pg_isready.exe" -h 127.0.0.1 -p 5432 *>$null
    if ($LASTEXITCODE -ne 0) {
        Write-Host "Starting local PostgreSQL 17..." -ForegroundColor Yellow
        Start-Process -FilePath "$pgBin\pg_ctl.exe" -ArgumentList "-D", "`"$pgData`"", "-l", "`"$pgLog`"", "-o", "`"-p 5432`"", "start" -WindowStyle Hidden
        $ready = $false
        for ($i = 0; $i -lt 40; $i++) {
            Start-Sleep -Milliseconds 300
            & "$pgBin\pg_isready.exe" -h 127.0.0.1 -p 5432 *>$null
            if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        }
        if (-not $ready) {
            Write-Host "ERROR: PostgreSQL did not respond on port 5432. Check $pgLog (and ensure you are NOT running as Administrator)." -ForegroundColor Red
            exit 1
        }
    }
}

if (-not (Test-Path "$root\.env")) {
    Write-Host "ERROR: .env file not found. Copy .env.example to .env and set your DB_PASSWORD." -ForegroundColor Red
    exit 1
}

New-Item -ItemType Directory -Force -Path "$root\out" | Out-Null

# Compile only if needed (makes repeat startups nearly instant!)
$needsCompile = $ForceCompile -or (-not (Test-Path "$root\out\com\afterspent\ApiServer.class"))
if (-not $needsCompile) {
    $newestJava = (Get-ChildItem "$root\src\main\java\com\afterspent\*.java" | Sort-Object LastWriteTime -Descending | Select-Object -First 1).LastWriteTime
    $classTime  = (Get-Item "$root\out\com\afterspent\ApiServer.class").LastWriteTime
    if ($newestJava -gt $classTime) { $needsCompile = $true }
}

if ($needsCompile) {
    Write-Host "Compiling AfterSpent Java sources..." -ForegroundColor Cyan
    $javaFiles = Get-ChildItem "$root\src\main\java\com\afterspent\*.java" | ForEach-Object { $_.FullName }
    javac -cp "$root\lib\postgresql-42.7.5.jar" -d "$root\out" $javaFiles
}

if ($TestOnly) {
    Write-Host "Running AfterSpent Automated Test Suite..." -ForegroundColor Cyan
    java -cp "$root\out;$root\lib\postgresql-42.7.5.jar" com.afterspent.TestSuite
} else {
    Write-Host "Starting AfterSpent at http://localhost:8080 ..." -ForegroundColor Green
    java -cp "$root\out;$root\lib\postgresql-42.7.5.jar" com.afterspent.ApiServer
}
