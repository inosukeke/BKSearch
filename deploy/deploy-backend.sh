#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
[ -f .env ] || cp .env.example .env
docker compose up -d --build opensearch dashboards postgres backend
for _ in $(seq 1 200); do
  if curl -fsS http://127.0.0.1:7070/healthz >/dev/null; then
    echo "BKSearch backend da san sang tai http://127.0.0.1:7070"
    exit 0
  fi
  sleep 3
done
echo "Backend khong san sang trong 10 phut." >&2
exit 1
