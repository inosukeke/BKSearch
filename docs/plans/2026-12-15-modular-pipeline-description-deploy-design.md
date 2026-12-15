# Thiết kế: Pipeline mô-đun, Sinh văn bản mô tả (`introduction`), Quản lý `data/` và Tự động Deploy

**Ngày:** 2026-12-15
**Phạm vi:** `java-lucene/`, `frontend/`, `deploy/`, `data/`, `.gitignore`

---

## 1. Bối cảnh & Yêu cầu đã chốt

Hệ thống BKSearch hiện có lõi Java (`java-lucene`) xử lý crawl, bóc tách Tika, tách từ tiếng Việt, migrate sang OpenSearch/PostgreSQL, chạy PageRank, Near-Duplicate, Phân lớp và phục vụ tìm kiếm qua Javalin (`QueryService`), cùng giao diện React (`frontend/`) và cấu hình hạ tầng (`deploy/`).

Các yêu cầu mới cần đáp ứng:
1. **Triển khai tự động lần đầu (Backend Docker Compose) & tách lệnh Deploy:**
   - Lần `docker compose up` đầu tiên (lệnh deploy backend): Docker tự khởi động hạ tầng (`opensearch`, `postgres`, `dashboards`), tự tạo DB raw, nạp dữ liệu raw ban đầu từ `BKSearch/data/` vào DB và chạy pipeline xử lý.
   - Các lần `docker compose up` tiếp theo: nếu nhận thấy các bước khởi tạo đã hoàn thành thì bỏ qua, khởi động thẳng dịch vụ tìm kiếm.
   - Tách lệnh deploy riêng:
     - **Deploy Backend** (`deploy/deploy-backend.ps1`, `deploy/deploy-backend.sh`): chạy Docker Compose dựng hạ tầng + backend container (đáp ứng bootstrap idempotent).
     - **Deploy Frontend** (`deploy/deploy-frontend.ps1`, `deploy/deploy-frontend.sh`): chỉ build và chạy frontend độc lập trên máy host (không đụng tới Docker/backend).
2. **Thư mục `BKSearch/data/` chuẩn hoá và theo dõi trên Git:**
   - Bỏ rule ignore `BKSearch/data/` trong `.gitignore` (vẫn ignore `*.db` và `java-lucene/data/` runtime).
   - Mọi dịch vụ (crawl, process, export) ngoài việc lưu DB đều xuất JSON vào `BKSearch/data/` gồm 4 tập tin:
     - `websites.json` (các website đã lấy dữ liệu)
     - `pages.json` (các trang đã lấy dữ liệu)
     - `raw-documents.json` (dữ liệu thô thu thập được — nguồn nạp ban đầu)
     - `processed-documents.json` (dữ liệu đã qua xử lý theo schema chuẩn gồm `url`, `format`, `title`, `content`, `introduction`, `out-links`, `back-links`).
3. **Thuật toán sinh `introduction` từ outlink `a -> b` (Hướng 1):**
   - Duyệt từng liên kết `a -> b`:
     1. Nếu chưa có `b` trong tập dữ liệu: tạo bản ghi `b` mới (`back-links: [a]`, `introduction` từ anchor text nếu có nghĩa, `content: ""`) và **lưu luôn vào DB**.
     2. Nếu đã có `b`: bổ sung `a` vào `back-links` của `b` và bổ sung anchor text có nghĩa của liên kết `a -> b` vào `introduction` của `b` (lọc anchor vô nghĩa, loại trùng lặp).
4. **Giao diện Dịch vụ trên Frontend:**
   - Bên cạnh trang tìm kiếm, thêm nút **Dịch vụ** (cạnh nút đổi theme ở Header & Hero) để mở bảng điều khiển các dịch vụ:
     - Chạy lại crawl dữ liệu và lưu ra `BKSearch/data/`.
     - Nạp dữ liệu từ `BKSearch/data/` vào DB.
     - Chạy xử lý dữ liệu với tùy chọn **toàn bộ pipeline hoặc các bước được chọn**, trên phạm vi **toàn bộ DB hoặc chỉ dữ liệu mới nạp**.
     - Xuất dữ liệu từ DB ra `BKSearch/data/`.
5. **Tính mô-đun (Modularity):**
   - Tái cấu trúc `UnifiedDocumentPipeline` từ chuỗi hard-coded sang mô hình **Pipeline Step Registry / Strategy**, giúp thêm bước xử lý mới trong tương lai chỉ cần thêm 1 implementation của `PipelineStep` mà không ảnh hưởng các dịch vụ khác.

---

## 2. Kiến trúc tổng thể

```
BKSearch/
├── data/                         ← Tracked in Git; mount vào container /app/data
│   ├── websites.json
│   ├── pages.json
│   ├── raw-documents.json        ← Nguồn nạp ban đầu cho lần deploy đầu tiên
│   └── processed-documents.json
├── deploy/
│   ├── docker-compose.yml        ← opensearch, dashboards, postgres, backend (+ profiles tùy chọn)
│   ├── deploy-backend.ps1 / .sh  ← Lệnh deploy backend (Docker Compose + health wait)
│   └── deploy-frontend.ps1 / .sh ← Lệnh deploy frontend (npm install + build + preview trên host)
├── java-lucene/
│   ├── Dockerfile                ← Build & chạy backend container (bootstrap-and-serve)
│   └── src/main/java/vn/hust/ir/
│       ├── description/          ← Thuật toán sinh introduction từ outlink a -> b
│       ├── dataio/               ← Đọc/ghi 4 file JSON trong BKSearch/data/
│       ├── pipeline/             ← PipelineStep, PipelineContext, PipelineRegistry, Orchestrator
│       └── service/              ← JobManager, ServiceController (/api/services/*), BootstrapRunner
└── frontend/
    └── src/components/
        └── ServicesDrawer.tsx    ← Giao diện điều khiển dịch vụ + theo dõi job
```

### Lựa chọn thực thi tác vụ từ Frontend (Hướng A)
- Tác vụ crawl/import/process/export có thể chạy từ vài giây đến vài phút. Thay vì giữ kết nối HTTP đồng bộ (dễ timeout), `QueryService` tích hợp `JobManager` chạy nền bằng `SingleThreadExecutor` (đảm bảo không xung đột ghi SQLite giữa 2 job đồng thời) và trả về `jobId` ngay lập tức.
- Frontend polling `GET /api/services/jobs/{id}` mỗi 1 giây để cập nhật trạng thái (`QUEUED` → `RUNNING` → `SUCCEEDED` / `FAILED`), bước đang chạy và dòng log mới nhất.

---

## 3. Thiết kế chi tiết từng phân hệ

### 3.1. Lưu trữ DB & OpenSearch Mapping
- **SQLite (`Db.java` & `Document.java`):**
  - Bảng `documents` bổ sung cột `introduction TEXT` (tự động `ALTER TABLE documents ADD COLUMN introduction TEXT` nếu DB cũ chưa có cột này).
  - Thêm bảng `system_state (key TEXT PRIMARY KEY, value TEXT, updated_at TEXT)` để lưu trạng thái bootstrap (`bootstrap_done = '1'`).
  - Các method bổ sung: `updateIntroduction(String url, String intro)`, `upsertDiscoveredDocument(Document doc)` (chỉ chèn nếu chưa tồn tại URL để không ghi đè bản ghi đã crawl đầy đủ), `allLinksWithOrder()`, `outLinksOf(String url)`, `backLinksOf(String url)`.
- **OpenSearch (`deploy/opensearch/documents*.mapping.json`):**
  - Thêm field `introduction` (`analyzer: vi_fold`) và `introduction_seg` (`analyzer: vi_seg`, khớp `similarity` của từng index `vsm`/`lm`).
  - `Migrator.toSource(...)` ghi thêm `introduction` và `introduction_seg`.
  - `QueryParser` tìm kiếm có thể khớp thêm trên `introduction_seg` (trọng số phụ, ví dụ `1.2`).
  - `SearchEngine` & `SearchHit`: đọc `introduction` từ `_source`, trả về trong JSON kết quả `SearchHit.introduction`, đồng thời dùng làm fallback khi highlight/snippet rỗng.

### 3.2. Thuật toán sinh `introduction` (`vn.hust.ir.description`)
- **`AnchorFilter`:** chuẩn hoá khoảng trắng, loại bỏ anchor vô nghĩa (`xem thêm`, `chi tiết`, `tại đây`, `click here`, `read more`, `link`, `nguồn`, URL trần bắt đầu bằng `http://` hoặc `https://`, chuỗi < 2 ký tự hoặc chỉ gồm ký tự đặc biệt/số).
- **`IntroductionBuilder`:**
  1. Đọc danh sách `documents` (dạng `Map<String, DocRecord>`) và toàn bộ cạnh `links (src_url, dst_url, anchor)` thuộc phạm vi `*.hust.edu.vn`.
  2. Khởi tạo cấu trúc cho mỗi tài liệu gồm `outLinks` (`LinkedHashSet<String>`), `backLinks` (`LinkedHashSet<String>`), và tập đoạn mô tả (`LinkedHashSet<String>` giữ thứ tự & chống trùng lặp không phân biệt hoa thường).
  3. Duyệt từng cạnh `a -> b`:
     - Thêm `b` vào `outLinks` của `a` (nếu `a` có trong tập).
     - **Nếu chưa có `b`:** tạo bản ghi mới `b` với `url = b`, `format = inferFormat(b)` (`pdf`/`docx`/`html`...), `title = ""`, `content = ""`, `subdomain = hostOf(b)`, `status = "new"`, thêm vào tập `D` và đánh dấu `newlyDiscovered`.
     - **Bổ sung `a` vào `backLinks` của `b`**.
     - Lọc `anchor` của `a -> b`; nếu hợp lệ, bổ sung vào tập mô tả của `b`.
  4. Tổng hợp `introduction` của mỗi tài liệu bằng cách nối các đoạn mô tả hợp lệ bằng `"; "` (giới hạn tối đa `800` ký tự, cắt tại ranh giới từ).
- **`IntroductionRunner`:** gọi `IntroductionBuilder`, lưu các bản ghi `b` mới phát hiện vào DB (`upsertDiscoveredDocument`), cập nhật `introduction` vào DB cho các bản ghi thay đổi, và nếu OpenSearch khả dụng thì bulk-update `introduction` + `introduction_seg` lên các index.

### 3.3. Data Catalog JSON (`vn.hust.ir.dataio.DataCatalogService`)
Quản lý đọc/ghi tập trung 4 file trong thư mục `DATA_DIR` (mặc định `../data` khi chạy từ `java-lucene/` hoặc `/app/data` trong container, cấu hình qua env `BKSEARCH_DATA_DIR`):
1. `websites.json`: tổng hợp theo `subdomain` (`domain`, `document_count`, `page_count`, `last_crawled_at`).
2. `pages.json`: mỗi trang gồm `url`, `format`, `subdomain`, `title`, `status`, `crawled_at`, `updated_at`.
3. `raw-documents.json`: danh sách `RawCorpusItem` gồm `url`, `format`, `title`, `content`, `subdomain`, `published_at`, `crawled_at`, `out_links` (`[{dest, anchor}]`).
4. `processed-documents.json`: xuất đúng cấu trúc JSON yêu cầu:
   ```json
   {
     "url": "...",
     "format": "html",
     "title": "...",
     "content": "...",
     "introduction": "...",
     "out-links": ["..."],
     "back-links": ["..."]
   }
   ```
- Khi **Crawl** hoàn tất: ngoài ghi SQLite, gọi `DataCatalogService.exportRawAndIndexes(db)` để cập nhật `websites.json`, `pages.json`, `raw-documents.json`.
- Khi **Import từ `data/`**: đọc `raw-documents.json` và upsert cả `documents` lẫn `links` vào SQLite (`status = 'new'`/`'updated'`).
- Khi **Export**: xuất cả 4 file từ SQLite ra `BKSearch/data/`.

### 3.4. Pipeline Mô-đun (`vn.hust.ir.pipeline`)
- **`PipelineStep` (interface):**
  - `String id()`
  - `String name()`
  - `String description()`
  - `boolean requiresOpenSearch()`
  - `StepResult execute(PipelineContext ctx) throws Exception`
- **`PipelineContext`:** chứa `Db`, `OpenSearchClient`, `VietnameseAnalyzer`, `List<Document> targetDocs` (toàn bộ `allDocuments()` hoặc chỉ `pendingDocuments()`), `boolean allMode`, `Path dataDir`, `int batchSize`, `boolean writePg`, `boolean embed`, `String embedUrl`, `int embedBatch`, `List<String> indices`, và `Consumer<String> logger`.
- **`PipelineRegistry`:** đăng ký theo thứ tự chuẩn:
  1. `introduction` — Tạo văn bản mô tả & back-links từ đồ thị outlink `a -> b`
  2. `migrate` — Đưa dữ liệu lên OpenSearch (`documents`), PostgreSQL & Embedding (nếu bật)
  3. `ranker-indices` — Tạo/đồng bộ index `documents_vsm` và `documents_lm`
  4. `pagerank` — Tính PageRank & anchor text
  5. `dedupe` — Phát hiện và gán nhóm near-duplicate (`dup_group`)
  6. `classify` — Phân lớp danh mục Naïve Bayes (`category`)
  7. `export` — Xuất dữ liệu đã xử lý ra `BKSearch/data/` (4 file JSON)
- **`PipelineOrchestrator`:** nhận `scope` (`pending` | `all`) và `List<String> selectedStepIds` (nếu rỗng/null thì chạy tất cả bước đã đăng ký theo thứ tự chuẩn). Chỉ đánh dấu `markDocumentsIndexed` khi bước `migrate` nằm trong chuỗi thực thi và thành công.
- `UnifiedDocumentPipeline` được giữ lại làm facade tương thích ngược, ủy quyền toàn bộ cho `PipelineOrchestrator`.

### 3.5. Bootstrap Idempotent & Service API (`vn.hust.ir.service`)
- **`BootstrapRunner`:**
  - Chạy khi backend container khởi động (`java -jar hust-search.jar bootstrap-and-serve ...`).
  - Kiểm tra: `db.getState("bootstrap_done") == "1"` **AND** `os.indexExists("documents")` **AND** `os.count("documents") > 0`.
  - Nếu đã thoả mãn → log `"Bootstrap đã hoàn tất trước đó, bỏ qua."` và mở ngay `QueryService`.
  - Nếu chưa → thực hiện tuần tự:
    1. Tạo schema SQLite (`Db`) + tạo 3 index mapping OpenSearch nếu chưa tồn tại.
    2. Nạp `raw-documents.json` từ `BKSEARCH_DATA_DIR` vào SQLite (nếu SQLite chưa có bản ghi).
    3. Chạy `PipelineOrchestrator` với toàn bộ bước ở chế độ `all`.
    4. Lưu `db.setState("bootstrap_done", "1")`.
    5. Mở `QueryService` trên cổng `7070`.
- **`ServiceController` + `JobManager`:**
  - `GET  /api/services/status` → trả thống kê DB (`documents`, `pending`, `links`, `files`), thống kê file trong `data/`, danh sách `steps` từ `PipelineRegistry`, và danh sách `jobs` gần nhất.
  - `POST /api/services/crawl` → body `{"maxPages": 100, "maxDepth": 2}` → chạy `MercatorCrawler` + xuất `websites.json`, `pages.json`, `raw-documents.json`.
  - `POST /api/services/import` → nạp `raw-documents.json` vào SQLite.
  - `POST /api/services/process` → body `{"scope": "pending" | "all", "steps": ["introduction", ...]}` (rỗng = toàn bộ pipeline).
  - `POST /api/services/export` → xuất 4 file JSON ra `BKSearch/data/`.
  - `GET  /api/services/jobs/{id}` → trả trạng thái, kết quả, log từng dòng của job.

### 3.6. Frontend (`frontend/`)
- **`App.tsx`:** thêm nút **Dịch vụ** (icon `SlidersHorizontal` / `Wrench` + nhãn "Dịch vụ") cạnh nút theme trên cả màn hình Hero và Header kết quả.
- **`ServicesDrawer.tsx`:** ngăn kéo (slide-over panel) gồm:
  - Thẻ tóm tắt trạng thái (`DB documents`, `Pending`, `Websites`, `Files trong data/`).
  - 4 khối thao tác: Crawl lại + lưu `data/`, Nạp từ `data/` vào DB, Chạy Pipeline (chọn `pending`/`all` + radio `Toàn bộ pipeline` / `Chọn bước` với checkbox render từ `/api/services/status`), Xuất dữ liệu ra `data/`.
  - Bảng tiến trình & log job đang chạy (tự polling mỗi 1 giây, tự refresh trạng thái sau khi hoàn thành).
- **`ResultCard.tsx`:** hiển thị `hit.introduction` (nếu có) với nhãn nhẹ `"Giới thiệu"` bên dưới hoặc kết hợp gọn cùng `snippet`.

---

## 4. Chiến lược kiểm thử & Xác minh
- **Backend Unit Tests (JUnit 5):**
  - `IntroductionBuilderTest`: kiểm chứng 2 nhánh giải thuật `a -> b` (chưa có `b` → tạo `b` mới + lưu DB; đã có `b` → thêm `back-links` + nối `introduction`, lọc anchor vô nghĩa, chống trùng).
  - `DataCatalogServiceTest`: kiểm chứng đọc/ghi đủ 4 file JSON đúng định dạng key (`format`, `introduction`, `out-links`, `back-links`).
  - `PipelineOrchestratorTest`: kiểm chứng chạy toàn bộ hoặc chọn từng bước, chế độ `all` vs `pending`, thêm step mock mới không đụng step khác.
  - `BootstrapRunnerTest`: kiểm chứng lần đầu chạy bootstrap, lần thứ 2 bỏ qua (idempotent).
  - `ServiceControllerTest`: test HTTP các endpoint `/api/services/*`.
- **Frontend Build:** `npm run build` (`tsc -b && vite build`) không lỗi TypeScript.
- **Deploy End-to-End:** chạy `deploy/deploy-backend.ps1` lần 1 (xác minh tự bootstrap), chạy lại lần 2 (xác minh bỏ qua bootstrap), chạy `deploy/deploy-frontend.ps1` mở UI trên `:5173`.
