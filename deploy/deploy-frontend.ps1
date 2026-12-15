$ErrorActionPreference = "Stop"
$root = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
Set-Location (Join-Path $root "frontend")
npm install
npm run build
npm run preview -- --host 127.0.0.1 --port 5173
