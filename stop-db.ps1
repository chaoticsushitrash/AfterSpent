$pgBin = "$env:LOCALAPPDATA\Programs\PostgreSQL\17\pgsql\bin"
$pgData = "$env:LOCALAPPDATA\Programs\PostgreSQL\17\data"
if (Test-Path "$pgBin\pg_ctl.exe") {
    & "$pgBin\pg_ctl.exe" -D $pgData -m fast stop
} else {
    Write-Host "Local portable PostgreSQL 17 not found at $pgBin." -ForegroundColor Yellow
}
