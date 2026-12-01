# Luồng dữ liệu và kiến trúc BKSearch

Tài liệu này mô tả luồng đang được triển khai trong repo: ingest dữ liệu vào SQLite, lập chỉ mục OpenSearch và phục vụ truy vấn qua Query Service. Nhánh Lucene nhúng được giữ riêng như phiên bản legacy.

## 1. Kiến trúc thành phần

```mermaid
flowchart LR
    subgraph Sources["Nguồn dữ liệu"]
        WEB["*.hust.edu.vn"]
        CORPUS["Corpus JSON/ZIP<br/>import-news"]
    end

    subgraph Offline["Offline: thu thập và lập chỉ mục"]
        CRAWLER["Java crawler<br/>crawl / crawl-mt"]
        IMPORT["NewsCorpusImporter"]
        SQLITE[("SQLite<br/>documents · files · links")]
        TIKA["FileIngester + Apache Tika"]
        MIGRATE["Migrator<br/>tách từ · bulk upsert"]
        SIGNALS["PageRank · dedupe · classify"]
    end

    subgraph SearchStore["Search và metadata"]
        OS[("OpenSearch<br/>documents · documents_vsm · documents_lm<br/>BM25 · VSM · LM · vector")]
        PG[("PostgreSQL<br/>metadata (tùy chọn)")]
    end

    subgraph ML["Embedding Service (tùy chọn)"]
        EMBED["FastAPI :8000<br/>bi-encoder · cross-encoder<br/>/embed · /rerank"]
    end

    subgraph Online["Online: truy vấn"]
        UI["React UI<br/>Vite"]
        API["Query Service<br/>Java / Javalin :7070"]
    end

    subgraph Observability["Giám sát tùy chọn"]
        PROM["Prometheus"]
        GRAF["Grafana"]
        DASH["OpenSearch Dashboards"]
    end

    WEB --> CRAWLER --> SQLITE
    CORPUS --> IMPORT --> SQLITE
    SQLITE --> TIKA --> SQLITE
    SQLITE --> MIGRATE --> OS
    MIGRATE -. "--embed" .-> EMBED
    MIGRATE -. "ghi metadata best-effort" .-> PG
    SQLITE --> SIGNALS
    SIGNALS -->|"cập nhật pagerank, dup_group, category"| OS

    UI -->|"HTTP /api/search, /api/suggest"| API
    API --> OS
    API -. "vector / hybrid / rerank khi cấu hình EMBED_URL" .-> EMBED
    API -->|"/metrics"| PROM --> GRAF
    DASH --> OS
```

### Ghi chú triển khai

- OpenSearch, PostgreSQL, Embedding Service và OpenSearch Dashboards được khai báo trong [docker-compose.yml](../deploy/docker-compose.yml).
- Query Service Java thường chạy ngoài Docker Compose ở cổng `7070`; React UI chạy riêng ở cổng `5173` trong chế độ phát triển.
- **Redis hiện là hạ tầng tùy chọn, chưa được nối vào luồng backend.** Nó chỉ khởi chạy với Compose profile `cache`; không phải cache hay hàng đợi đang hoạt động của hệ thống.
- Prometheus/Grafana chỉ chạy với profile `monitoring`.
- PostgreSQL nhận metadata khi migrate nếu được bật; lỗi PostgreSQL hiện không chặn quá trình lập chỉ mục OpenSearch.
- Embedding/rerank là tùy chọn ở phía Query Service: chỉ hoạt động khi cấu hình `EMBED_URL` và dịch vụ sẵn sàng.

## 2. Luồng dữ liệu tạo chỉ mục

```mermaid
flowchart TD
    START["Bắt đầu ingest"] --> SOURCE{"Nguồn dữ liệu"}
    SOURCE -->|"crawl / crawl-mt"| CRAWL["Tải trang trong phạm vi hust.edu.vn<br/>tuân thủ robots.txt"]
    SOURCE -->|"import-news"| NEWS["Đọc JSON hoặc JSON trong ZIP"]
    CRAWL --> RAW["Chuẩn hóa RawDocument<br/>{ title, body } + metadata"]
    NEWS --> RAW
    RAW --> STORE[("SQLite<br/>status: new / updated / indexed")]
    CRAWL --> FILES["Lưu URL PDF/DOC đã phát hiện"]
    FILES --> EXTRACT["ingest-files<br/>tải file + trích xuất Tika"]
    EXTRACT --> STORE

    STORE -->|"chỉ tài liệu pending"| PIPE["UnifiedDocumentPipeline<br/>AUTO_PROCESS / process-data"]
    PIPE --> MAP["Tạo document source<br/>title_seg · content_seg<br/>doc_type · subdomain · dup_group"]
    MAP --> OPTIONAL{"Có bật embedding ingest?"}
    OPTIONAL -->|"Có: --embed + EMBED_URL"| EMB["Sinh vector theo batch"]
    OPTIONAL -->|"Không"| BULK
    EMB --> BULK["Bulk upsert OpenSearch<br/>_id = SHA-256(url)"]
    BULK --> PRIMARY[("documents<br/>BM25 + vector nếu có")]
    PRIMARY --> REINDEX["Tạo/reindex index ranker"]
    REINDEX --> VSM[("documents_vsm")]
    REINDEX --> LM[("documents_lm")]
    BULK -. "best-effort" .-> META[("PostgreSQL")]

    PIPE --> ENRICH["Chạy tác vụ bổ sung"]
    ENRICH --> PR["pagerank<br/>pagerank + anchor_text"]
    ENRICH --> DD["dedupe<br/>dup_group"]
    ENRICH --> CL["classify<br/>category"]
    PR --> UPDATE["Bulk partial update"]
    DD --> UPDATE
    CL --> UPDATE
    UPDATE --> PRIMARY
    UPDATE --> VSM
    UPDATE --> LM
```

### Các bước chính

1. Crawler hoặc `import-news` chuẩn hóa dữ liệu thành `RawDocument(title, body)` rồi ghi/ cập nhật SQLite.
2. Crawler/ingest thêm tài liệu phát hiện qua Tika cũng đi qua cùng cấu trúc raw này.
3. Khi có `new/updated`, `UnifiedDocumentPipeline` tự chạy migrate/embedding, tách từ tiếng Việt và bulk upsert OpenSearch.
4. Pipeline đảm bảo hai index VSM/LM, tạo lại từ mapping nếu chưa tồn tại, rồi reindex từ `documents`.
5. Pipeline chạy PageRank, near-duplicate và classification; chỉ đánh dấu tài liệu `indexed` sau khi các bước thành công.
6. Khi cần retry hoặc xử lý offline, dùng `process-data [osUrl] [batchSize]`.
   Chạy lại toàn bộ dữ liệu gốc bằng `process-data --all [osUrl] [batchSize]`.

> **Phân biệt hai lệnh index:** `migrate` là luồng đưa dữ liệu vào OpenSearch để Query Service sử dụng. Lệnh `index` tạo chỉ mục Lucene nhúng cũ tại `java-lucene/data/index`; nó không thay thế `migrate`.

## 3. Luồng tìm kiếm online

```mermaid
sequenceDiagram
    actor User as Người dùng
    participant UI as React UI
    participant API as Query Service
    participant NLP as VietnameseAnalyzer / QueryParser
    participant OS as OpenSearch
    participant EMB as Embedding Service

    User->>UI: Nhập query, ranker, filter
    UI->>API: GET /api/search
    API->>NLP: Chuẩn hóa, tách từ, parse cú pháp
    NLP-->>API: Query DSL / segmented query
    alt BM25, VSM hoặc LM
        API->>OS: Search + filter + facet + phân trang
        OS-->>API: Hits, total, aggregations
    else Vector
        API->>EMB: Embed query
        EMB-->>API: Query vector
        API->>OS: k-NN search
        OS-->>API: Candidate pool
    else Hybrid
        par Tìm từ khóa
            API->>OS: Search trên index ranker từ khóa
            OS-->>API: Keyword candidates
        and Tìm vector
            API->>EMB: Embed query
            EMB-->>API: Query vector
            API->>OS: k-NN search
            OS-->>API: Vector candidates
        end
        API->>API: Hợp nhất thứ hạng bằng RRF
    end
    opt rerank=1
        API->>EMB: Chấm điểm query và top-K documents
        EMB-->>API: Cross-encoder scores
        API->>API: Sắp xếp lại top-K
    end
    API->>API: Tạo snippet/highlight và gợi ý chính tả
    API-->>UI: SearchResponse JSON
    UI-->>User: Hiển thị kết quả, facet và phân trang
```

### Lưu ý về kết quả

- Ranker mặc định hiện là **VSM**; cần có `documents_vsm`. BM25 và LM lần lượt dùng index tương ứng.
- Vector/hybrid cần vector trong OpenSearch và Embedding Service khả dụng. Rerank cũng cần dịch vụ này.
- Nhánh vector/hybrid và rerank phân trang trong candidate pool hữu hạn, không phải toàn bộ số tài liệu khớp trên corpus. Response có `total_candidates` và `total_matched` để phân biệt.
- Tham số filter hiện được áp dụng ở nhánh từ khóa; cần lưu ý điều này khi chọn vector/hybrid/rerank.

## 4. Nhánh Lucene nhúng legacy

```mermaid
flowchart LR
    SQLITE[("SQLite")] --> INDEXER["lệnh index<br/>LuceneIndexer + Tika tùy chọn"]
    INDEXER --> FS[("java-lucene/data/index")]
    QUERY["CLI search / WebServer"] --> SEARCHER["LuceneSearcher<br/>BM25"]
    FS --> SEARCHER
    SEARCHER --> RESULT["Search results"]
```

Nhánh này độc lập với OpenSearch và phục vụ bản tìm kiếm Lucene ban đầu. Web UI React hiện gọi Query Service; Javalin cũng còn trang UI nhúng tại `/`.
