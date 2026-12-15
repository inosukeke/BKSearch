package vn.hust.ir.service;

import vn.hust.ir.dataio.DataCatalogService;
import vn.hust.ir.dataio.DataPaths;
import vn.hust.ir.migrate.OpenSearchClient;
import vn.hust.ir.nlp.VietnameseAnalyzer;
import vn.hust.ir.pipeline.PipelineContext;
import vn.hust.ir.pipeline.PipelineOrchestrator;
import vn.hust.ir.pipeline.PipelineRegistry;
import vn.hust.ir.store.Db;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class BootstrapRunner {
    public record Result(boolean bootstrapped, String message) {}

    public Result ensureInitialized(Db db, String osUrl, Path dataDir) throws Exception {
        OpenSearchClient os = new OpenSearchClient(osUrl);
        boolean stateDone = "1".equals(db.getState("bootstrap_done"));
        boolean indexReady = os.indexExists("documents") && os.count("documents") > 0;
        if (stateDone && indexReady) {
            return new Result(false, "Bootstrap da hoan tat truoc do, bo qua.");
        }

        ensurePrimaryIndex(os);
        DataCatalogService catalog = new DataCatalogService();
        if (Files.isRegularFile(dataDir.resolve("raw-documents.json")) && db.countDocuments() == 0) {
            catalog.importRaw(db, dataDir);
            System.out.println("[Bootstrap] Da nap raw-documents.json.");
        }

        List<String> indices = List.of("documents", "documents_vsm", "documents_lm");
        // targetDocs rỗng: orchestrator tự truy vấn theo scope (tránh quét corpus thừa một lần).
        PipelineContext ctx = new PipelineContext(db, os, VietnameseAnalyzer.get(),
                List.of(), true, dataDir, 500, true,
                false, null, 32, indices, System.out::println);
        var summary = new PipelineOrchestrator(PipelineRegistry.defaultRegistry())
                .run(db, ctx, PipelineOrchestrator.Scope.all, null);
        db.setState("bootstrap_done", "1");
        return new Result(true, "Bootstrap hoan tat: " + summary.indexed() + " tai lieu.");
    }

    private void ensurePrimaryIndex(OpenSearchClient os) throws Exception {
        if (os.indexExists("documents")) return;
        Path p = Path.of("deploy", "opensearch", "documents.mapping.json");
        if (!Files.isRegularFile(p)) p = Path.of("..", "deploy", "opensearch", "documents.mapping.json");
        if (!Files.isRegularFile(p)) p = Path.of("/app", "deploy", "opensearch", "documents.mapping.json");
        if (!Files.isRegularFile(p)) throw new IllegalStateException("Khong thay mapping documents");
        os.createIndexFromJson("documents", Files.readString(p, StandardCharsets.UTF_8));
    }
}
