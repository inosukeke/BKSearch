# Modular Pipeline, Document Description (`introduction`), `data/` Catalog & Auto-Deploy Implementation Plan

> **For Antigravity:** REQUIRED WORKFLOW: Use `.agent/workflows/execute-plan.md` to execute this plan in single-flow mode.

**Goal:** Refactor the BKSearch data pipeline into modular pluggable steps, implement outlink-based `introduction` generation and standardized JSON export/import in `BKSearch/data/`, add a Frontend Services Drawer to trigger all data services, and automate idempotent first-run backend Docker deployment alongside standalone frontend deployment scripts.

**Architecture:** The Java core (`java-lucene`) is organized around three decoupled modules: `vn.hust.ir.description` (computes `introduction` + `back-links` from `a -> b` outlinks and persists newly discovered `b` records to SQLite), `vn.hust.ir.dataio` (reads/writes `websites.json`, `pages.json`, `raw-documents.json`, `processed-documents.json` in `BKSearch/data/`), and `vn.hust.ir.pipeline` (`PipelineStep` registry & `PipelineOrchestrator` supporting full or step-selective execution on `pending` or `all` records). `QueryService` exposes async service endpoints via `JobManager` and `BootstrapRunner` handles idempotent first-run initialization inside Docker Compose, while `frontend` adds a Services Drawer and renders `introduction` on search results.

**Tech Stack:** Java 21, Maven, SQLite JDBC, Jackson, Javalin 6, OpenSearch 2.17, PostgreSQL 16, Docker Compose, React 18, TypeScript, Tailwind CSS, JUnit 5.

---

### Task 1: Extend SQLite Schema & Document Model for `introduction` and `system_state`

**Files:**
- Modify: `java-lucene/src/main/java/vn/hust/ir/store/Document.java`
- Modify: `java-lucene/src/main/java/vn/hust/ir/store/Db.java`
- Modify: `java-lucene/src/main/java/vn/hust/ir/ingest/RawDocument.java`
- Test: `java-lucene/src/test/java/vn/hust/ir/store/DbDescriptionAndStateTest.java`

**Step 1: Write the failing test**

Create `java-lucene/src/test/java/vn/hust/ir/store/DbDescriptionAndStateTest.java`:

```java
package vn.hust.ir.store;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import vn.hust.ir.ingest.RawDocument;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class DbDescriptionAndStateTest {

    @TempDir
    Path tmp;

    @Test
    void persistsIntroductionAndSystemState() throws Exception {
        try (Db db = new Db(tmp.resolve("test.db").toString())) {
            assertNull(db.getState("bootstrap_done"));
            db.setState("bootstrap_done", "1");
            assertEquals("1", db.getState("bootstrap_done"));

            db.upsertRawDocument(new RawDocument(
                    "https://hust.edu.vn/a", "Trang A", "Nội dung A",
                    "html", "hust.edu.vn", null));
            db.updateIntroduction("https://hust.edu.vn/a", "Giới thiệu từ back-link");

            Document loaded = db.findDocumentByUrl("https://hust.edu.vn/a");
            assertNotNull(loaded);
            assertEquals("Giới thiệu từ back-link", loaded.introduction);
        }
    }

    @Test
    void upsertDiscoveredDocumentDoesNotOverwriteExisting() throws Exception {
        try (Db db = new Db(tmp.resolve("discover.db").toString())) {
            db.upsertRawDocument(new RawDocument(
                    "https://hust.edu.vn/b", "Tiêu đề gốc", "Nội dung gốc",
                    "html", "hust.edu.vn", null));

            Document stub = new Document("https://hust.edu.vn/b", "", "", "", "html",
                    "hust.edu.vn", null, null);
            stub.introduction = "Anchor mới";
            assertFalse(db.insertDiscoveredIfMissing(stub));

            Document kept = db.findDocumentByUrl("https://hust.edu.vn/b");
            assertEquals("Tiêu đề gốc", kept.title);
            assertEquals("Nội dung gốc", kept.content);

            Document brandNew = new Document("https://hust.edu.vn/c", "", "", "", "html",
                    "hust.edu.vn", null, null);
            brandNew.introduction = "Trang mới phát hiện";
            assertTrue(db.insertDiscoveredIfMissing(brandNew));
            assertNotNull(db.findDocumentByUrl("https://hust.edu.vn/c"));
        }
    }
}
```

**Step 2: Run test to verify it fails**

Run (from `java-lucene/`): `.\mvnw.cmd -Dtest=DbDescriptionAndStateTest test`
Expected: FAIL compilation (`getState`, `setState`, `updateIntroduction`, `findDocumentByUrl`, `insertDiscoveredIfMissing`, `Document.introduction` do not exist).

**Step 3: Write minimal implementation**

1. In `Document.java`, add `public String introduction;` and keep existing constructors backward-compatible (plus overloaded constructor if convenient).
2. In `Db.java`:
   - In `initSchema()`: add `introduction TEXT` to `CREATE TABLE IF NOT EXISTS documents`, run `ALTER TABLE documents ADD COLUMN introduction TEXT` safely (ignore if column already exists) for existing `.db` files, and create:
     ```sql
     CREATE TABLE IF NOT EXISTS system_state (
         key        TEXT PRIMARY KEY,
         value      TEXT,
         updated_at TEXT
     )
     ```
   - Update `allDocuments()` and `pendingDocuments()` SELECT queries to include `introduction`.
   - Implement `getState(String key)`, `setState(String key, String value)`, `findDocumentByUrl(String url)`, `updateIntroduction(String url, String introduction)`, `insertDiscoveredIfMissing(Document d)` (sets `status='new'`, `content_hash` computed from URL/intro if empty), and `allDocumentsWithStatus()` (returns doc + status + updated_at for `pages.json`).
   - Preserve existing `introduction` when `upsertDocument` updates content unless explicitly overwritten.

**Step 4: Run test to verify it passes**

Run (from `java-lucene/`): `.\mvnw.cmd -Dtest=DbDescriptionAndStateTest test`
Expected: PASS (2 tests passed).

**Step 5: Commit**

```bash
git add java-lucene/src/main/java/vn/hust/ir/store/ java-lucene/src/test/java/vn/hust/ir/store/DbDescriptionAndStateTest.java
git commit -m "feat(store): add introduction column and system_state table in SQLite"
```

---

### Task 2: Implement Outlink-Based Document Description Module (`vn.hust.ir.description`)

**Files:**
- Create: `java-lucene/src/main/java/vn/hust/ir/description/AnchorFilter.java`
- Create: `java-lucene/src/main/java/vn/hust/ir/description/IntroductionBuilder.java`
- Create: `java-lucene/src/main/java/vn/hust/ir/description/IntroductionRunner.java`
- Test: `java-lucene/src/test/java/vn/hust/ir/description/IntroductionBuilderTest.java`

**Step 1: Write the failing test**

Create `java-lucene/src/test/java/vn/hust/ir/description/IntroductionBuilderTest.java`:

```java
package vn.hust.ir.description;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import vn.hust.ir.ingest.RawDocument;
import vn.hust.ir.store.Db;
import vn.hust.ir.store.Document;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class IntroductionBuilderTest {

    @TempDir
    Path tmp;

    @Test
    void handlesNewAndExistingOutlinkTargets() throws Exception {
        try (Db db = new Db(tmp.resolve("intro.db").toString())) {
            db.upsertRawDocument(new RawDocument(
                    "https://hust.edu.vn/a", "Trang A", "Nội dung A",
                    "html", "hust.edu.vn", null));
            db.upsertRawDocument(new RawDocument(
                    "https://hust.edu.vn/b", "Trang B", "Nội dung B",
                    "html", "hust.edu.vn", null));
            db.upsertRawDocument(new RawDocument(
                    "https://hust.edu.vn/c", "Trang C", "Nội dung C",
                    "html", "hust.edu.vn", null));

            // a -> b (đã có b), c -> b (đã có b, kèm anchor trùng và anchor vô nghĩa), a -> d (chưa có d)
            db.insertLink("https://hust.edu.vn/a", "https://hust.edu.vn/b", "Thông báo học bổng 2026");
            db.insertLink("https://hust.edu.vn/c", "https://hust.edu.vn/b", "xem thêm");
            db.insertLink("https://hust.edu.vn/c", "https://hust.edu.vn/b", "Thông báo học bổng 2026");
            db.insertLink("https://hust.edu.vn/c", "https://hust.edu.vn/b", "Quỹ hỗ trợ sinh viên");
            db.insertLink("https://hust.edu.vn/a", "https://hust.edu.vn/d", "Quy chế đào tạo đại học");

            var runner = new IntroductionRunner();
            var result = runner.run(db, null, null, List.of(), 100);

            assertEquals(1, result.discoveredCount());
            Document b = db.findDocumentByUrl("https://hust.edu.vn/b");
            assertEquals("Thông báo học bổng 2026; Quỹ hỗ trợ sinh viên", b.introduction);

            Document d = db.findDocumentByUrl("https://hust.edu.vn/d");
            assertNotNull(d);
            assertEquals("Quy chế đào tạo đại học", d.introduction);
            assertEquals("", d.content);

            var graph = result.graph();
            assertEquals(List.of("https://hust.edu.vn/a", "https://hust.edu.vn/c"),
                    graph.backLinksOf("https://hust.edu.vn/b"));
            assertEquals(List.of("https://hust.edu.vn/b", "https://hust.edu.vn/d"),
                    graph.outLinksOf("https://hust.edu.vn/a"));
            assertEquals(List.of("https://hust.edu.vn/a"),
                    graph.backLinksOf("https://hust.edu.vn/d"));
        }
    }
}
```

**Step 2: Run test to verify it fails**

Run (from `java-lucene/`): `.\mvnw.cmd -Dtest=IntroductionBuilderTest test`
Expected: FAIL compilation (classes in `vn.hust.ir.description` do not exist).

**Step 3: Write minimal implementation**

1. `AnchorFilter.java`: static `clean(String anchor)` normalizing whitespace, stripping surrounding punctuation, returning `""` for null/blank, URLs (`http://`, `https://`, `www.`), strings shorter than 2 chars, pure numbers, or stop-anchors (`"xem thêm"`, `"chi tiết"`, `"tại đây"`, `"đọc tiếp"`, `"click here"`, `"read more"`, `"more"`, `"link"`, `"nguồn"`, `"download"`, `"tải về"`).
2. `IntroductionBuilder.java`:
   - Pure, testable algorithm taking existing `List<Document>` and `List<String[]> links` (`[src, dst, anchor]`).
   - Maintains `Map<String, Document> docsByUrl`, `Map<String, LinkedHashSet<String>> outLinks`, `Map<String, LinkedHashSet<String>> backLinks`, `Map<String, LinkedHashSet<String>> introSnippets` (dedup case-insensitively), and `List<Document> discoveredDocs`.
   - Implements exact 2-branch outlink `a -> b` logic:
     - Only processes `b` in `hust.edu.vn` scope (valid HTTP/HTTPS URL).
     - Adds `b` to `outLinks(a)` if `a` exists.
     - Branch 1: if `!docsByUrl.containsKey(b)`, create `Document b` (`url=b`, `format=inferFormat(b)`, `title=""`, `content=""`, `subdomain=hostOf(b)`, `crawledAt=now`), insert into `docsByUrl` and `discoveredDocs`.
     - Branch 2 (and also applied to newly created `b` for its first incoming link `a -> b`): add `a` to `backLinks(b)`, clean `anchor`, and if non-empty & not duplicate, add to `introSnippets(b)`.
   - Joins `introSnippets` with `"; "` capped at 800 characters.
3. `IntroductionRunner.java`:
   - Calls `IntroductionBuilder.build(db.allDocuments(), db.allLinks())`.
   - Saves `discoveredDocs` via `db.insertDiscoveredIfMissing(d)` inside a batch transaction, and updates `introduction` for changed docs via `db.updateIntroduction(url, intro)`.
   - If `os != null` and `!indices.isEmpty()`, bulk-updates `introduction` and `introduction_seg` (segmented via `VietnameseAnalyzer`) on OpenSearch indices (skipping docs not yet indexed or doing `upsert` on `documents` if needed).

**Step 4: Run test to verify it passes**

Run (from `java-lucene/`): `.\mvnw.cmd -Dtest=IntroductionBuilderTest test`
Expected: PASS.

**Step 5: Commit**

```bash
git add java-lucene/src/main/java/vn/hust/ir/description/ java-lucene/src/test/java/vn/hust/ir/description/
git commit -m "feat(description): implement outlink a->b introduction generator and runner"
```

---

### Task 3: Implement `DataCatalogService` (`BKSearch/data/`) & Git Tracking

**Files:**
- Create: `java-lucene/src/main/java/vn/hust/ir/dataio/DataCatalogService.java`
- Create: `java-lucene/src/main/java/vn/hust/ir/dataio/DataPaths.java`
- Modify: `.gitignore`
- Test: `java-lucene/src/test/java/vn/hust/ir/dataio/DataCatalogServiceTest.java`

**Step 1: Write the failing test**

Create `java-lucene/src/test/java/vn/hust/ir/dataio/DataCatalogServiceTest.java` verifying:
- `exportAll(db, dataDir)` creates `websites.json`, `pages.json`, `raw-documents.json`, `processed-documents.json`.
- `processed-documents.json` entries contain exact JSON keys: `"url"`, `"format"`, `"title"`, `"content"`, `"introduction"`, `"out-links"`, `"back-links"`.
- `importRaw(db, dataDir)` reads `raw-documents.json` into an empty `Db` and restores both `documents` and `links` (`out_links`).

**Step 2: Run test to verify it fails**

Run (from `java-lucene/`): `.\mvnw.cmd -Dtest=DataCatalogServiceTest test`
Expected: FAIL compilation.

**Step 3: Write minimal implementation**

1. `DataPaths.java`: resolves `BKSearch/data/` via env `BKSEARCH_DATA_DIR`, falling back to `Path.of("data")` if `raw-documents.json` / root structure exists or `Path.of("..", "data")` when working directory is `java-lucene/`.
2. `DataCatalogService.java`:
   - `exportRawAndCatalog(Db db, Path dataDir)` → writes `websites.json`, `pages.json`, `raw-documents.json`.
   - `exportProcessed(Db db, LinkGraphStats/IntroductionBuilder.Result, Path dataDir)` → writes `processed-documents.json` using Jackson `@JsonProperty("out-links")` / `@JsonProperty("back-links")` and `"format"` = `doc.docType`. Also updates `websites.json` and `pages.json`.
   - `exportAll(Db db, Path dataDir)` → computes link graph (`out-links`, `back-links`) directly from `db.allLinks()` + `db.allDocuments()` and writes all 4 JSON files.
   - `importRaw(Db db, Path dataDir)` → streams `raw-documents.json`, upserts `RawDocument` + `links` in batch transaction, returns `ImportSummary(seen, inserted, updated, unchanged, links)`.
   - `stats(Path dataDir)` → returns file presence, sizes, and counts for `/api/services/status`.
3. Update `.gitignore`: replace `**/data/` with `java-lucene/data/` and `data/*.db` so `BKSearch/data/*.json` is tracked in git.

**Step 4: Run test to verify it passes**

Run (from `java-lucene/`): `.\mvnw.cmd -Dtest=DataCatalogServiceTest test`
Expected: PASS.

**Step 5: Export initial `BKSearch/data/*.json` from existing local `java-lucene/data/hust.db` (if present) or verify non-empty seed data**

Check `java-lucene/data/hust.db` and run export CLI/helper so `BKSearch/data/raw-documents.json` (and `websites.json`, `pages.json`, `processed-documents.json`) are committed to git as initial data for first-time deploy.

**Step 6: Commit**

```bash
git add .gitignore java-lucene/src/main/java/vn/hust/ir/dataio/ java-lucene/src/test/java/vn/hust/ir/dataio/ data/
git commit -m "feat(dataio): add DataCatalogService for BKSearch/data JSON files and track data folder"
```

---

### Task 4: Refactor Processing Pipeline to Modular `PipelineStep` Registry

**Files:**
- Create: `java-lucene/src/main/java/vn/hust/ir/pipeline/PipelineStep.java`
- Create: `java-lucene/src/main/java/vn/hust/ir/pipeline/PipelineContext.java`
- Create: `java-lucene/src/main/java/vn/hust/ir/pipeline/PipelineRegistry.java`
- Create: `java-lucene/src/main/java/vn/hust/ir/pipeline/PipelineOrchestrator.java`
- Create: `java-lucene/src/main/java/vn/hust/ir/pipeline/steps/IntroductionStep.java`
- Create: `java-lucene/src/main/java/vn/hust/ir/pipeline/steps/MigrateStep.java`
- Create: `java-lucene/src/main/java/vn/hust/ir/pipeline/steps/RankerIndicesStep.java`
- Create: `java-lucene/src/main/java/vn/hust/ir/pipeline/steps/PageRankStep.java`
- Create: `java-lucene/src/main/java/vn/hust/ir/pipeline/steps/NearDuplicateStep.java`
- Create: `java-lucene/src/main/java/vn/hust/ir/pipeline/steps/ClassifyStep.java`
- Create: `java-lucene/src/main/java/vn/hust/ir/pipeline/steps/ExportDataStep.java`
- Modify: `java-lucene/src/main/java/vn/hust/ir/ingest/UnifiedDocumentPipeline.java`
- Test: `java-lucene/src/test/java/vn/hust/ir/pipeline/PipelineOrchestratorTest.java`

**Step 1: Write the failing test**

Create `java-lucene/src/test/java/vn/hust/ir/pipeline/PipelineOrchestratorTest.java` testing:
- Selective step execution (`List.of("introduction", "export")`) runs only selected steps in canonical order.
- Full pipeline execution (`List.of()`) runs all registered steps.
- `Scope.PENDING` passes only `pendingDocuments()` while `Scope.ALL` passes `allDocuments()`.
- Adding a custom `PipelineStep` into a `PipelineRegistry` requires zero changes to `PipelineOrchestrator` or existing steps.

**Step 2: Run test to verify it fails**

Run (from `java-lucene/`): `.\mvnw.cmd -Dtest=PipelineOrchestratorTest test`
Expected: FAIL compilation.

**Step 3: Write minimal implementation**

- Implement `PipelineStep`, `PipelineContext`, `PipelineRegistry`, `PipelineOrchestrator`.
- Implement the 7 step adapters in `vn.hust.ir.pipeline.steps.*` delegating cleanly to `IntroductionRunner`, `Migrator`, `OpenSearchClient.reindex`, `PageRankRunner`, `NearDuplicateRunner`, `ClassifyRunner`, and `DataCatalogService`.
- Refactor `UnifiedDocumentPipeline` to delegate to `PipelineOrchestrator(PipelineRegistry.defaultRegistry())`.

**Step 4: Run test to verify it passes**

Run (from `java-lucene/`): `.\mvnw.cmd -Dtest=PipelineOrchestratorTest,UnifiedDocumentPipelineTest test`
Expected: PASS.

**Step 5: Commit**

```bash
git add java-lucene/src/main/java/vn/hust/ir/pipeline/ java-lucene/src/main/java/vn/hust/ir/ingest/UnifiedDocumentPipeline.java java-lucene/src/test/java/vn/hust/ir/pipeline/
git commit -m "refactor(pipeline): extract modular PipelineStep registry and orchestrator"
```

---

### Task 5: Propagate `introduction` Through OpenSearch Mappings, `Migrator`, `QueryParser`, and `SearchEngine`

**Files:**
- Modify: `deploy/opensearch/documents.mapping.json`
- Modify: `deploy/opensearch/documents_vsm.mapping.json`
- Modify: `deploy/opensearch/documents_lm.mapping.json`
- Modify: `java-lucene/src/main/java/vn/hust/ir/migrate/Migrator.java`
- Modify: `java-lucene/src/main/java/vn/hust/ir/query/QueryParser.java`
- Modify: `java-lucene/src/main/java/vn/hust/ir/query/SearchHit.java`
- Modify: `java-lucene/src/main/java/vn/hust/ir/query/SearchEngine.java`
- Test: `java-lucene/src/test/java/vn/hust/ir/query/SearchEngineIntroductionTest.java`

**Step 1: Write the failing test**

Create `java-lucene/src/test/java/vn/hust/ir/query/SearchEngineIntroductionTest.java`:
- Verify `Migrator` JSON payload includes `"introduction"` and `"introduction_seg"`.
- Verify `SearchEngine.mapCands` populates `SearchHit.introduction` from `_source.introduction`, and falls back to `introduction` in `extractSnippet` when highlights and `content` are empty.
- Verify `QueryParser.buildQuery` includes `introduction_seg` in simple multi-match fields.

**Step 2: Run test to verify it fails**

Run (from `java-lucene/`): `.\mvnw.cmd -Dtest=SearchEngineIntroductionTest test`
Expected: FAIL.

**Step 3: Write minimal implementation**

- Add `introduction` (`vi_fold`) and `introduction_seg` (`vi_seg`) properties to all 3 `deploy/opensearch/documents*.mapping.json` files (matching each index's `similarity`).
- In `Migrator.toSource`: add `s.put("introduction", nz(d.introduction))` and `s.put("introduction_seg", analyzer.segment(nz(d.introduction)))`.
- In `QueryParser`: add `INTRO_FIELD = "introduction_seg"` (`^1.2`) to multi-match fields.
- In `SearchHit`: add `public String introduction;`.
- In `SearchEngine`: add `"introduction"` to `SOURCE_FIELDS`, populate `hit.introduction`, highlight `introduction_seg` as fallback/snippet source, and include `introduction` in `rerankText` when `content` is empty.

**Step 4: Run test to verify it passes**

Run (from `java-lucene/`): `.\mvnw.cmd -Dtest=SearchEngineIntroductionTest,QueryParserTest,SearchEngineTest,MigratorTest test`
Expected: PASS.

**Step 5: Commit**

```bash
git add deploy/opensearch/ java-lucene/src/main/java/vn/hust/ir/migrate/Migrator.java java-lucene/src/main/java/vn/hust/ir/query/ java-lucene/src/test/java/vn/hust/ir/query/SearchEngineIntroductionTest.java
git commit -m "feat(search): index and return document introduction field in OpenSearch and SearchHit"
```

---

### Task 6: Implement `BootstrapRunner`, `JobManager`, `ServiceController` & CLI Commands

**Files:**
- Create: `java-lucene/src/main/java/vn/hust/ir/service/BootstrapRunner.java`
- Create: `java-lucene/src/main/java/vn/hust/ir/service/JobManager.java`
- Create: `java-lucene/src/main/java/vn/hust/ir/service/ServiceController.java`
- Modify: `java-lucene/src/main/java/vn/hust/ir/query/QueryService.java`
- Modify: `java-lucene/src/main/java/vn/hust/ir/App.java`
- Modify: `java-lucene/src/main/java/vn/hust/ir/crawler/MercatorCrawler.java` (update `raw-documents.json`, `pages.json`, `websites.json` via `DataCatalogService` when crawl runs)
- Test: `java-lucene/src/test/java/vn/hust/ir/service/BootstrapAndServiceControllerTest.java`

**Step 1: Write the failing test**

Create `java-lucene/src/test/java/vn/hust/ir/service/BootstrapAndServiceControllerTest.java`:
- Verify `BootstrapRunner.ensureInitialized(...)` imports `raw-documents.json`, runs pipeline, and sets `bootstrap_done = "1"` on first run; skips on second run when `bootstrap_done == "1"` and OpenSearch index has docs > 0.
- Verify `QueryService` routes: `GET /api/services/status` returns DB counts + pipeline steps; `POST /api/services/import`, `POST /api/services/export`, `POST /api/services/process` enqueue jobs and `GET /api/services/jobs/{id}` completes with `SUCCEEDED`.

**Step 2: Run test to verify it fails**

Run (from `java-lucene/`): `.\mvnw.cmd -Dtest=BootstrapAndServiceControllerTest test`
Expected: FAIL compilation.

**Step 3: Write minimal implementation**

- `BootstrapRunner`: configurable `dbPath`, `osUrl`, `dataDir`, `PipelineRegistry`; idempotency check via `Db.getState("bootstrap_done")` + `OpenSearchClient.indexExists("documents")` + `count > 0`.
- `JobManager`: single-writer `ExecutorService`, stores bounded job history (`Map<String, JobInfo>`), exposes `submit(type, task)` returning `jobId`, captures step logs into `List<String> logs`.
- `ServiceController`: mounts `/api/services/status`, `/api/services/crawl`, `/api/services/import`, `/api/services/process`, `/api/services/export`, `/api/services/jobs/{id}` on Javalin app in `QueryService.build()`.
- `App.java`: support env `DB_PATH` (default `data/hust.db`) and `BKSEARCH_DATA_DIR`, add CLI commands `import-data`, `export-data`, `generate-intro`, `bootstrap-and-serve`.

**Step 4: Run test to verify it passes**

Run (from `java-lucene/`): `.\mvnw.cmd test`
Expected: ALL Java unit tests PASS.

**Step 5: Commit**

```bash
git add java-lucene/src/main/java/vn/hust/ir/ java-lucene/src/test/java/vn/hust/ir/service/
git commit -m "feat(service): add idempotent BootstrapRunner, JobManager, and /api/services endpoints"
```

---

### Task 7: Dockerize Backend & Create Separate Backend / Frontend Deploy Scripts

**Files:**
- Create: `java-lucene/Dockerfile`
- Create: `java-lucene/.dockerignore`
- Modify: `deploy/docker-compose.yml`
- Modify: `deploy/.env.example`
- Create: `deploy/deploy-backend.ps1`
- Create: `deploy/deploy-backend.sh`
- Create: `deploy/deploy-frontend.ps1`
- Create: `deploy/deploy-frontend.sh`
- Modify: `README.md` and `deploy/README.md`

**Step 1: Create `java-lucene/Dockerfile`**

Multi-stage build (`maven:3.9-eclipse-temurin-21` → `eclipse-temurin:21-jre`):
- Build `target/hust-search.jar` (`mvn -q -DskipTests package`).
- Copy `deploy/opensearch/*.mapping.json` to `/app/deploy/opensearch/` inside image so `BootstrapRunner` / `RankerIndicesStep` can always locate mapping JSONs.
- Default `ENTRYPOINT ["java", "-jar", "/app/hust-search.jar", "bootstrap-and-serve", "7070"]`.

**Step 2: Update `deploy/docker-compose.yml`**

Add `backend` service:
- `build: context: ..`, `dockerfile: java-lucene/Dockerfile`
- `ports: ["127.0.0.1:7070:7070"]`
- `environment`: `OPENSEARCH_URL=http://opensearch:9200`, `PG_URL=jdbc:postgresql://postgres:5432/${POSTGRES_DB:-bksearch}`, `PG_USER`, `PG_PASSWORD`, `DB_PATH=/app/db/hust.db`, `BKSEARCH_DATA_DIR=/app/data`, `DEDUP_COLLAPSE=${DEDUP_COLLAPSE:-1}`, `QUERY_EXPAND_SYN=${QUERY_EXPAND_SYN:-1}`
- `volumes`: `../data:/app/data`, `backend-db:/app/db`
- `depends_on`: `opensearch` (`service_healthy`), `postgres` (`service_healthy`)
- `healthcheck`: curl/wget `http://localhost:7070/healthz`

**Step 3: Create Deploy Scripts**

- `deploy/deploy-backend.ps1` & `deploy/deploy-backend.sh`:
  - Ensure `deploy/.env` exists (copy `.env.example` if missing).
  - Run `docker compose up -d --build opensearch dashboards postgres backend`.
  - Wait for `http://localhost:7070/healthz` to return 200 (first run automatically initializes DB, imports `BKSearch/data/raw-documents.json`, runs full pipeline; subsequent runs skip bootstrap).
- `deploy/deploy-frontend.ps1` & `deploy/deploy-frontend.sh`:
  - `cd frontend` → `npm install` → `npm run build` → start `npm run preview -- --host 127.0.0.1 --port 5173`. (Only deploys frontend!)

**Step 4: Validate Compose syntax**

Run: `docker compose -f deploy/docker-compose.yml config -q`
Expected: exit code 0 (valid compose file).

**Step 5: Commit**

```bash
git add java-lucene/Dockerfile java-lucene/.dockerignore deploy/ README.md
git commit -m "feat(deploy): containerize backend with idempotent bootstrap and split backend/frontend deploy scripts"
```

---

### Task 8: Frontend — Services Button, `ServicesDrawer`, and `introduction` Display

**Files:**
- Modify: `frontend/src/types.ts`
- Modify: `frontend/src/lib/api.ts`
- Modify: `frontend/src/components/ResultCard.tsx`
- Create: `frontend/src/components/ServicesDrawer.tsx`
- Modify: `frontend/src/App.tsx`

**Step 1: Update `types.ts` and `api.ts`**

- Add `introduction?: string;` to `SearchHit`.
- Add types `PipelineStepInfo`, `ServiceStatusResponse`, `JobInfo`, `JobStatus`.
- Add API helpers in `api.ts`: `getServiceStatus()`, `triggerCrawl(maxPages, maxDepth)`, `triggerImport()`, `triggerProcess(scope, steps)`, `triggerExport()`, `getJob(jobId)`.

**Step 2: Update `ResultCard.tsx`**

- Render `hit.introduction` (when non-empty) cleanly below the title/snippet with a subtle `"Giới thiệu"` label.

**Step 3: Create `ServicesDrawer.tsx` & wire into `App.tsx`**

- Add **"Dịch vụ"** button next to `themeBtn` on both Hero and Search Results views in `App.tsx`.
- Build `ServicesDrawer.tsx` with:
  1. Live stats banner (`DB documents`, `Pending`, `Links`, files in `BKSearch/data/`).
  2. **Crawl dữ liệu**: `maxPages`, `maxDepth` inputs + "Chạy Crawl & Lưu data/" button.
  3. **Nạp dữ liệu từ `data/` vào DB**: "Nạp raw-documents.json vào DB" button.
  4. **Xử lý dữ liệu (Pipeline)**: scope selector (`Chỉ dữ liệu mới nạp` / `Toàn bộ dữ liệu DB`), mode toggle (`Toàn bộ pipeline` / `Chọn từng bước` with dynamic checkboxes from `/api/services/status`), "Chạy xử lý" button.
  5. **Xuất dữ liệu ra `data/`**: "Xuất 4 file JSON" button.
  6. Active/recent job status + live log viewer polling `getJob(jobId)` every 1000ms while `RUNNING`.

**Step 4: Verify TypeScript & Vite build**

Run (from `frontend/`): `npm run build`
Expected: `tsc -b` and `vite build` succeed with 0 errors.

**Step 5: Commit**

```bash
git add frontend/src/
git commit -m "feat(ui): add ServicesDrawer for crawl/import/process/export and display document introduction"
```

---

### Task 9: End-to-End Verification

**Files:**
- Verify all tests, builds, Docker Compose first-run bootstrap, repeat-run skip, and UI interactions.

**Step 1: Run full Java test suite & package JAR**

Run (from `java-lucene/`): `.\mvnw.cmd test package`
Expected: All tests PASS and `target/hust-search.jar` builds cleanly.

**Step 2: Run Frontend build**

Run (from `frontend/`): `npm run build`
Expected: 0 TypeScript / Vite errors.

**Step 3: Test Backend Deploy (1st run vs 2nd run)**

1. Run `powershell -ExecutionPolicy Bypass -File deploy/deploy-backend.ps1`
2. Check `docker logs bksearch-backend` → confirms first-run bootstrap ran DB init, imported `BKSearch/data/raw-documents.json`, ran full pipeline, marked `bootstrap_done=1`, and started `:7070`.
3. Run `powershell -ExecutionPolicy Bypass -File deploy/deploy-backend.ps1` (or `docker compose -f deploy/docker-compose.yml restart backend`) → confirms bootstrap skipped immediately and `:7070` came up fast.

**Step 4: Test Frontend Deploy & Services UI**

1. Run `powershell -ExecutionPolicy Bypass -File deploy/deploy-frontend.ps1`
2. Open `http://127.0.0.1:5173`, search a query (verify `introduction` shows on results), click **Dịch vụ**, test Export, Process (selected steps & all), Import, and verify `BKSearch/data/*.json` files match the exact schema.

---

**Plan complete and saved to `docs/plans/2026-12-15-modular-pipeline-description-deploy.md`.**
**Next step: run `.agent/workflows/execute-plan.md` to execute this plan task-by-task in single-flow mode.**
