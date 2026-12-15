#!/usr/bin/env bash
# S4.4 — Orchestrate nạp dữ liệu + chỉ mục + tín hiệu Phase 3 cho bản DEMO.
#
# Tiền đề: hạ tầng đã chạy (cd deploy && docker compose up -d) và SQLite corpus đã có
# (java-lucene/data/hust.db — crawl hoặc crawl-mt trước đó).
#
# Dùng:
#   bash deploy/demo-up.sh                      # OpenSearch ở localhost:9200
#   OS_URL=http://localhost:9200 EMBED=1 bash deploy/demo-up.sh   # kèm vector (cần Embedding Service)
#
# Idempotent: chạy lại không nhân đôi (upsert theo url; _id = SHA-256(url)).
set -uo pipefail

OS_URL="${OS_URL:-http://localhost:9200}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JAR="$ROOT/java-lucene/target/hust-search.jar"
EMBED_FLAG=""
[ "${EMBED:-0}" = "1" ] && export EMBED_URL="${EMBED_URL:-http://localhost:8000}"

step () { echo; echo "==== $* ===="; }

step "1/6 Build fat-jar"
( cd "$ROOT/java-lucene" && ./mvnw -q -DskipTests package ) || { echo "Build lỗi" >&2; exit 1; }

step "2/6 Apply mapping primary index"
bash "$ROOT/deploy/opensearch/apply-mapping.sh" "$OS_URL"

step "3/6 Chạy pipeline thống nhất cho dữ liệu pending"
java -jar "$JAR" process-data "$OS_URL" 500

echo
echo "Xong. Chạy Query Service:"
echo "  cd java-lucene && java -jar target/hust-search.jar serve-api 7070"
echo "Bật tín hiệu Phase 3 (ví dụ):"
echo "  PAGERANK_WEIGHT=2 DEDUP_COLLAPSE=1 QUERY_EXPAND_SYN=1 java -jar target/hust-search.jar serve-api 7070"
echo "Monitoring: cd deploy && docker compose --profile monitoring up -d  (Grafana :3000, Prometheus :9090)"
