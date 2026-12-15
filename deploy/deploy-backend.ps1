$ErrorActionPreference = "Stop"
$deployDir = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $deployDir
if (-not (Test-Path ".env")) { Copy-Item ".env.example" ".env" }
docker compose up -d --build opensearch dashboards postgres backend
$deadline = (Get-Date).AddMinutes(10)
do {
    try {
        $response = Invoke-WebRequest -Uri "http://127.0.0.1:7070/healthz" -UseBasicParsing -TimeoutSec 5
        if ($response.StatusCode -eq 200) {
            Write-Host "BKSearch backend da san sang tai http://127.0.0.1:7070"
            exit 0
        }
    } catch {}
    Start-Sleep -Seconds 3
} while ((Get-Date) -lt $deadline)
throw "Backend khong san sang trong 10 phut."
