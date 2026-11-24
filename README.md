# BKSearch

Hệ thống **thu thập — lập chỉ mục — tìm kiếm** tài liệu từ `hust.edu.vn` và miền con
(`*.hust.edu.vn`). Bài tập lớn môn Tìm kiếm thông tin (HUST).

> Thành viên mới: [`docs/TONG_QUAN_HE_THONG.md`](docs/TONG_QUAN_HE_THONG.md) ·
> Báo cáo: [`docs/BAO_CAO.md`](docs/BAO_CAO.md) ·
> Cải tiến từ peer lab: [`docs/CAI_TIEN_PEER.md`](docs/CAI_TIEN_PEER.md)

## Demo nhanh (BTL)

Yêu cầu: **JDK 21**, **Maven 3.9+**, Docker (cho OpenSearch path).

### A. Crawl đa miền + Tika (đúng đề)

Seed mặc định: [`java-lucene/data/seeds.txt`](java-lucene/data/seeds.txt) (`*.hust.edu.vn`).
Env: `CRAWL_SEEDS`, `CRAWL_MAX_PER_HOST` (mặc định 180), `CRAWL_THREADS`, `CRAWL_DELAY_MS`.

```bash
cd java-lucene
mvn -q -DskipTests package
java -jar target/hust-search.jar crawl-mt 2500 3          # HTML + phát hiện PDF/DOC
java -jar target/hust-search.jar ingest-files 200         # Tika → documents
# Cập nhật định kỳ: crawl(seeds) → ingest-files → migrate OpenSearch
#   OPENSEARCH_URL=http://localhost:9200 java -jar target/hust-search.jar schedule 60 200
```

Lucene nhúng (lab cổng 8080): `index [maxFiles]` rồi `serve 8080`.

### B. Query Service + OpenSearch (đầy đủ)

```bash
cd deploy && cp -n .env.example .env && docker compose up -d opensearch postgres && cd ..
# Windows:  powershell -ExecutionPolicy Bypass -File deploy/demo-up.ps1
# Linux/macOS / Git Bash:  bash deploy/demo-up.sh
cd java-lucene
java -jar target/hust-search.jar migrate http://localhost:9200 500 --no-pg
# Demo khuyến nghị:
#   DEDUP_COLLAPSE=1 QUERY_EXPAND_SYN=1 java -jar target/hust-search.jar serve-api 7070
java -jar target/hust-search.jar serve-api 7070
# UI BTL (React): cd frontend && npm run dev  → http://127.0.0.1:5173
# UI tối giản nhúng Javalin (lab): http://localhost:7070
```

Ranker mặc định UI: **VSM** (có thể chọn BM25 / LM / vector / hybrid).
Title boost mặc định **4×** (`TITLE_BOOST`); adjacent-phrase / bigram should bật sẵn
(`QUERY_ADJ_PHRASE`, `QUERY_BIGRAM_SHOULD`). Hybrid fuse **VSM∪vector** (không BM25).
`EMBED_URL` là **opt-in** — không đặt thì vector/hybrid/rerank tắt sạch.

## Cấu trúc (git root = thư mục này)

```
BKSearch/                 ← repo git BTL (nằm trong GitHub/BKSearch/BKSearch)
├── java-lucene/          # lõi Java: crawl, NLP, index, query, eval
├── deploy/               # Docker Compose, OpenSearch, monitoring
├── frontend/             # UI React (tuỳ chọn)
├── embedding-service/    # bi-encoder + rerank (Phase 2)
├── eval/                 # queries, qrels, scripts đánh giá
└── docs/                 # thiết kế, báo cáo, đề T4-BTL xlsx
```

Folder ngoài `GitHub/BKSearch/` (không phải git) dành chỗ lab tuần sau nếu cần.

## Công nghệ

Java 21 · Lucene · Tika · OpenSearch · Javalin · Docker · (tuỳ chọn) embedding FastAPI
