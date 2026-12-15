package vn.hust.ir.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.http.Context;
import vn.hust.ir.crawler.MercatorCrawler;
import vn.hust.ir.crawler.Fetchers;
import vn.hust.ir.crawler.SeedLoader;
import vn.hust.ir.dataio.DataCatalogService;
import vn.hust.ir.migrate.OpenSearchClient;
import vn.hust.ir.nlp.VietnameseAnalyzer;
import vn.hust.ir.pipeline.PipelineContext;
import vn.hust.ir.pipeline.PipelineOrchestrator;
import vn.hust.ir.pipeline.PipelineRegistry;
import vn.hust.ir.pipeline.PipelineStep;
import vn.hust.ir.store.Db;

import java.nio.file.Path;
import java.util.*;

public class ServiceController {
    private final String dbPath;
    private final String osUrl;
    private final Path dataDir;
    private final JobManager jobs;
    private final ObjectMapper mapper = new ObjectMapper();

    public ServiceController(String dbPath, String osUrl, Path dataDir, JobManager jobs) {
        this.dbPath = dbPath;
        this.osUrl = osUrl;
        this.dataDir = dataDir;
        this.jobs = jobs;
    }

    public void mount(Javalin app) {
        app.get("/api/services/status", this::status);
        app.post("/api/services/crawl", this::crawl);
        app.post("/api/services/import", this::importData);
        app.post("/api/services/process", this::process);
        app.post("/api/services/export", this::export);
        app.get("/api/services/jobs/{id}", this::job);
    }

    private void status(Context ctx) {
        try (Db db = new Db(dbPath)) {
            var catalog = new DataCatalogService().stats(dataDir);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("documents", db.countDocuments());
            body.put("pending", db.countPending());
            body.put("links", db.countLinks());
            body.put("files", db.countFiles());
            body.put("catalog", catalog);
            List<Map<String, Object>> steps = new ArrayList<>();
            for (PipelineStep step : PipelineRegistry.defaultRegistry().all()) {
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("id", step.id());
                s.put("name", step.name());
                s.put("description", step.description());
                s.put("requiresOpenSearch", step.requiresOpenSearch());
                steps.add(s);
            }
            body.put("steps", steps);
            body.put("jobs", jobs.recent());
            ctx.json(body);
        } catch (Exception e) {
            ctx.status(500).json(Map.of("error", e.getMessage()));
        }
    }

    private void crawl(Context ctx) {
        JsonNode body = parseBody(ctx);
        int maxPages = body.path("maxPages").asInt(100);
        int maxDepth = body.path("maxDepth").asInt(2);
        String id = jobs.submit("crawl", logger -> {
            try (Db db = new Db(dbPath)) {
                var fetcher = Fetchers.fromEnv();
                MercatorCrawler crawler = MercatorCrawler.withFetcher(db, fetcher, 500, 4);
                var stats = crawler.crawl(SeedLoader.load(), maxPages, maxDepth);
                if (fetcher instanceof AutoCloseable c) c.close();
                new DataCatalogService().exportRawAndCatalog(db, dataDir);
                String result = "pages=" + stats.pages.get() + ", edges=" + stats.edges.get();
                logger.accept(result);
                return result;
            }
        });
        ctx.status(202).json(Map.of("jobId", id));
    }

    private void importData(Context ctx) {
        String id = jobs.submit("import", logger -> {
            try (Db db = new Db(dbPath)) {
                var result = new DataCatalogService().importRaw(db, dataDir);
                String msg = "seen=" + result.seen() + ", inserted=" + result.inserted()
                        + ", updated=" + result.updated() + ", links=" + result.links();
                logger.accept(msg);
                return msg;
            }
        });
        ctx.status(202).json(Map.of("jobId", id));
    }

    private void process(Context ctx) {
        JsonNode body = parseBody(ctx);
        String scope = body.path("scope").asText("pending");
        List<String> steps = new ArrayList<>();
        if (body.path("steps").isArray()) {
            for (JsonNode n : body.path("steps")) steps.add(n.asText());
        }
        String id = jobs.submit("process", logger -> {
            try (Db db = new Db(dbPath)) {
                OpenSearchClient os = new OpenSearchClient(osUrl);
                PipelineContext base = new PipelineContext(db, os, VietnameseAnalyzer.get(),
                        scope.equals("all") ? db.allDocuments() : db.pendingDocuments(),
                        scope.equals("all"), dataDir, 500, true,
                        false, null, 32,
                        List.of("documents", "documents_vsm", "documents_lm"), logger);
                var result = new PipelineOrchestrator(PipelineRegistry.defaultRegistry())
                        .run(db, base, scope.equals("all")
                                ? PipelineOrchestrator.Scope.all
                                : PipelineOrchestrator.Scope.pending, steps);
                return "processed=" + result.indexed() + ", failed=" + result.failed();
            }
        });
        ctx.status(202).json(Map.of("jobId", id));
    }

    private void export(Context ctx) {
        String id = jobs.submit("export", logger -> {
            try (Db db = new Db(dbPath)) {
                new DataCatalogService().exportAll(db, dataDir);
                logger.accept("Da xuat 4 file JSON.");
                return "exported";
            }
        });
        ctx.status(202).json(Map.of("jobId", id));
    }

    private void job(Context ctx) {
        JobManager.JobInfo job = jobs.get(ctx.pathParam("id"));
        if (job == null) ctx.status(404).json(Map.of("error", "Job khong ton tai"));
        else ctx.json(job);
    }

    private JsonNode parseBody(Context ctx) {
        try { return mapper.readTree(ctx.body()); }
        catch (Exception e) { return mapper.createObjectNode(); }
    }
}
