# Orchestrate nạp dữ liệu + chỉ mục cho demo BTL trên Windows.
# Tiền đề: Docker đã chạy OpenSearch (cd deploy; docker compose up -d opensearch postgres redis)
# Dùng:  powershell -ExecutionPolicy Bypass -File deploy/demo-up.ps1
#        $env:EMBED=1; .\deploy\demo-up.ps1   # kèm vector nếu embedding :8000 sẵn sàng
param(
  [string]$OsUrl = $(if ($env:OS_URL) { $env:OS_URL } else { "http://localhost:9200" }),
  [switch]$Recreate
)

$ErrorActionPreference = "Stop"
if ($env:EMBED -eq "1" -and -not $env:EMBED_URL) {
  $env:EMBED_URL = "http://localhost:8000"
}
$Root = Split-Path -Parent $PSScriptRoot
if (-not $Root) { $Root = (Resolve-Path "$PSScriptRoot\..").Path }
$Jar = Join-Path $Root "java-lucene\target\hust-search.jar"
$MavenWrapper = Join-Path $Root "java-lucene\mvnw.cmd"
$Mvn = @(
  "${env:ProgramFiles}\JetBrains\IntelliJ IDEA 2025.3.3\plugins\maven\lib\maven3\bin\mvn.cmd",
  "${env:ProgramFiles}\JetBrains\IntelliJ IDEA*\plugins\maven\lib\maven3\bin\mvn.cmd"
) | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $Mvn) { $Mvn = "mvn" }

function Step($msg) { Write-Host ""; Write-Host "==== $msg ====" -ForegroundColor Cyan }

Step "1/6 Build fat-jar"
Push-Location (Join-Path $Root "java-lucene")
if (Test-Path $MavenWrapper) {
  & $MavenWrapper -q -DskipTests package
} else {
  & $Mvn -q -DskipTests package
}
if ($LASTEXITCODE -ne 0) { throw "Maven build failed" }
Pop-Location

Step "2/6 Apply mapping primary index"
$mapping = Get-Content -Raw (Join-Path $Root "deploy\opensearch\documents.mapping.json")
if ($Recreate -or $env:FORCE_RECREATE -eq "1") {
  try { Invoke-RestMethod -Method DELETE -Uri "$OsUrl/documents" | Out-Null } catch {}
}
$code = try {
  (Invoke-WebRequest -Method HEAD -Uri "$OsUrl/documents" -UseBasicParsing).StatusCode
} catch {
  if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { 0 }
}
if ($code -ne 200) {
  Invoke-WebRequest -Method PUT -Uri "$OsUrl/documents" -ContentType "application/json" -Body $mapping -UseBasicParsing | Out-Null
  Write-Host "Created index documents"
} else {
  Write-Host "Index documents already exists — skip (use -Recreate to wipe)"
}

Step "3/6 Run unified pipeline for pending data"
Push-Location (Join-Path $Root "java-lucene")
& java -jar $Jar process-data $OsUrl 500
if ($LASTEXITCODE -ne 0) { Pop-Location; throw "unified pipeline failed" }
Pop-Location

Write-Host ""
Write-Host "Xong. Chạy Query Service (khuyến nghị demo):" -ForegroundColor Green
Write-Host '  cd java-lucene'
Write-Host '  $env:DEDUP_COLLAPSE="1"; $env:QUERY_EXPAND_SYN="1"'
Write-Host '  # optional Phase 2: $env:EMBED_URL="http://localhost:8000"'
Write-Host '  java -jar target/hust-search.jar serve-api 7070'
Write-Host "UI React: cd frontend; npm run dev  → http://127.0.0.1:5173"
