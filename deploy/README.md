# deploy — hạ tầng local (Docker Compose)

Dựng nền cho BKSearch: **OpenSearch** (tìm kiếm + k-NN), **OpenSearch Dashboards**,
**PostgreSQL** (metadata), **Redis** (cache + hàng đợi).

## Chỉ khởi động để tìm kiếm

Dùng khi index OpenSearch đã có dữ liệu. Hướng dẫn này không crawl, migrate, chạy
PageRank/dedup/classification hoặc sinh lại embedding.

> Nếu ba index chưa tồn tại hoặc đang rỗng, chạy pipeline dữ liệu trước:
> `cd java-lucene && java -jar target/hust-search.jar process-data --all http://localhost:9200 500`.

```bash
cd deploy
docker compose up -d opensearch postgres dashboards

# Terminal khác
cd ../java-lucene
.\mvnw.cmd -q -DskipTests package
& "D:\Java\jdk26\bin\java.exe" -jar target/hust-search.jar serve-api 7070

# Terminal khác
cd ../frontend
npm install
npm run dev
```

Mở `http://localhost:5173`. Embedding/vector/rerank là tùy chọn:

```bash
cd deploy
docker compose up -d embedding

cd ../java-lucene
$env:JAVA_HOME="D:\Java\jdk26"
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$env:EMBED_URL="http://localhost:8000"
java -jar target/hust-search.jar serve-api 7070
```

## Chạy
```bash
cd deploy
cp .env.example .env          # lần đầu
docker compose up -d
docker compose ps             # kiểm tra tất cả healthy
```

## Kiểm tra nhanh
```bash
curl http://localhost:9200/_cluster/health   # OpenSearch
# Dashboards: mở http://localhost:5601
```

## Khởi tạo lưu trữ (S0.3)
```bash
# Index OpenSearch `documents` (BM25 + *_seg tách từ + embedding knn_vector 768, idempotent)
bash opensearch/apply-mapping.sh

# Nếu mapping đổi (thêm field keyword như category/dup_group) mà index CŨ đã tồn tại:
# script idempotent sẽ BỎ QUA → field bị dynamic-map sai. Cần XÓA rồi tạo lại:
#   curl -X DELETE http://localhost:9200/documents
#   bash opensearch/apply-mapping.sh
#   bash opensearch/create-ranker-indices.sh
# hoặc truyền --recreate nếu script hỗ trợ (xem apply-mapping.sh).

# Schema PostgreSQL (documents/files/crawl_log). Tự chạy khi volume còn trống;
# volume đã có dữ liệu thì áp thủ công:
docker exec -i bksearch-postgres psql -U bksearch -d bksearch < postgres/schema.sql
```
> Dims vector = **768** (khớp model bi-encoder `vietnamese-bi-encoder` dự kiến ở S2.1).
> Field `embedding` khai báo trước; vector sẽ được ghi khi ingest ở Phase 2.

## Di trú dữ liệu cũ (S0.5)
Đưa corpus SQLite (`java-lucene/data/hust.db`) vào OpenSearch + PostgreSQL (idempotent,
upsert theo `url`, tách từ tiếng Việt khi ingest):
```bash
cd ../java-lucene
.\mvnw.cmd -q -DskipTests package
java -jar target/hust-search.jar process-data http://localhost:9200 500
# Chạy lại toàn bộ dữ liệu gốc:
java -jar target/hust-search.jar process-data --all http://localhost:9200 500
# Đặt EMBED_URL để sinh vector trong pipeline.
```
> Chạy lại không nhân đôi (`_id = SHA-256(url)`). Kiểm chứng: `curl localhost:9200/documents/_count`
> cho số không đổi giữa các lần chạy.

## Monitoring (S4.2) — tuỳ chọn
```bash
docker compose --profile monitoring up -d   # thêm Prometheus + Grafana
```
- **Prometheus** `:9090` scrape `/metrics` của Query Service (chạy trên host `:7070`).
- **Grafana** `:3000` (admin/admin) — tự nạp dashboard *"BKSearch — Query Service"* (QPS, p95, in-flight).
- Đo tải: xem `deploy/loadtest/` (k6, mục tiêu G7 p95 < 200ms từ khóa / < 800ms hybrid+rerank).

## Demo nhanh (S4.4)
```bash
docker compose up -d                 # hạ tầng
bash demo-up.sh                      # build jar → migrate → 3 index → pagerank/dedupe/classify
cd ../java-lucene && java -jar target/hust-search.jar serve-api 7070
```

| Dịch vụ | Cổng |
|---|---|
| OpenSearch | 9200 |
| Dashboards | 5601 |
| PostgreSQL | 5433 |
| Redis | 6379 |
| Query Service | 7070 |
| Prometheus (profile monitoring) | 9090 |
| Grafana (profile monitoring) | 3000 |

## Dừng
```bash
docker compose down           # giữ dữ liệu (volume)
docker compose down -v        # xóa cả dữ liệu
```

## Ghi chú
- Đã **tắt security OpenSearch** cho môi trường DEV (http, không auth). KHÔNG dùng cấu hình này ra production.
- Máy yếu RAM: giảm `OPENSEARCH_JAVA_OPTS=-Xms512m -Xmx512m` trong `.env`.
- Nếu OpenSearch không khởi động (lỗi `max_map_count`), trên Linux chạy:
  `sudo sysctl -w vm.max_map_count=262144`. Docker Desktop (Windows/macOS) thường đã đủ.
