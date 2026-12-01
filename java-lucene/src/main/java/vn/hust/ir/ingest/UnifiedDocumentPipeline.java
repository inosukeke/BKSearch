package vn.hust.ir.ingest;

import vn.hust.ir.classify.ClassifyRunner;
import vn.hust.ir.dedup.NearDuplicateRunner;
import vn.hust.ir.linkgraph.PageRankRunner;
import vn.hust.ir.migrate.Migrator;
import vn.hust.ir.migrate.OpenSearchClient;
import vn.hust.ir.nlp.VietnameseAnalyzer;
import vn.hust.ir.store.Db;
import vn.hust.ir.store.Document;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Orchestrator thống nhất cho dữ liệu raw đã nạp vào SQLite.
 *
 * Mọi nguồn đều đi qua: migrate/embedding -> tạo ranker indices -> PageRank ->
 * near-duplicate -> classification. Documents được đánh dấu sau khi toàn bộ
 * pipeline xử lý thành công.
 */
public class UnifiedDocumentPipeline {

    public record Summary(int pending, int indexed, int failed) {}

    private final String osUrl;
    private final boolean writePg;
    private final boolean embed;
    private final String embedUrl;
    private final int batchSize;
    private final int embedBatch;

    public UnifiedDocumentPipeline(String osUrl, boolean writePg, boolean embed,
                                   String embedUrl, int batchSize, int embedBatch) {
        this.osUrl = osUrl;
        this.writePg = writePg;
        this.embed = embed;
        this.embedUrl = embedUrl;
        this.batchSize = Math.max(1, batchSize);
        this.embedBatch = Math.max(1, embedBatch);
    }

    public Summary run(String dbPath) throws Exception {
        try (Db db = new Db(dbPath)) {
            return run(db);
        }
    }

    public Summary run(Db db) throws Exception {
        return run(db, false);
    }

    /** Chạy pipeline trên dữ liệu pending hoặc toàn bộ dữ liệu gốc trong SQLite. */
    public Summary run(Db db, boolean allDocuments) throws Exception {
        List<Document> pending = allDocuments
                ? db.allDocuments()
                : db.pendingDocuments();
        if (pending.isEmpty()) return new Summary(0, 0, 0);

        OpenSearchClient os = new OpenSearchClient(osUrl);
        ensurePrimaryIndex(os);

        Migrator.Result migration = new Migrator("", osUrl, "documents", batchSize, writePg,
                embed, embedUrl, embedBatch).runDocuments(pending);
        if (migration.failed() > 0) {
            throw new IllegalStateException("Bulk migrate không hoàn tất.");
        }

        ensureRankerIndex(os, "documents_vsm", "documents_vsm.mapping.json");
        ensureRankerIndex(os, "documents_lm", "documents_lm.mapping.json");
        os.reindex("documents", "documents_vsm");
        os.reindex("documents", "documents_lm");

        List<String> indices = List.of("documents", "documents_vsm", "documents_lm");

        var pageRank = new PageRankRunner().run(db, os, VietnameseAnalyzer.get(), indices,
                0.85, 100, 1e-6, batchSize);
        ensureBulkUpdatesSucceeded(pageRank.perIndex(), "PageRank");
        var dedupe = new NearDuplicateRunner().run(db, os, indices,
                3, 128, 0x9E3779B97F4A7C15L, 16, 0.70, batchSize);
        ensureBulkUpdatesSucceeded(dedupe.perIndex(), "Near-duplicate");
        var classify = new ClassifyRunner().run(db, os, VietnameseAnalyzer.get(), indices, batchSize);
        ensureBulkUpdatesSucceeded(classify.perIndex(), "Classification");

        os.refresh("documents");
        for (String index : indices) os.refresh(index);

        db.markDocumentsIndexed(pending);
        return new Summary(pending.size(), pending.size(), 0);
    }

    private void ensureRankerIndex(OpenSearchClient os, String index, String mappingFile)
            throws Exception {
        if (os.indexExists(index)) return;
        Path candidate = Path.of("deploy", "opensearch", mappingFile);
        if (!Files.isRegularFile(candidate)) candidate = Path.of("..", "deploy", "opensearch", mappingFile);
        if (!Files.isRegularFile(candidate)) {
            throw new IllegalStateException(
                    "Không thấy mapping ranker: " + mappingFile);
        }
        os.createIndexFromJson(index,
                Files.readString(candidate, StandardCharsets.UTF_8));
    }

    private void ensurePrimaryIndex(OpenSearchClient os) throws Exception {
        if (os.indexExists("documents")) return;
        Path candidate = Path.of("deploy", "opensearch", "documents.mapping.json");
        if (!Files.isRegularFile(candidate)) candidate =
                Path.of("..", "deploy", "opensearch", "documents.mapping.json");
        if (!Files.isRegularFile(candidate)) {
            throw new IllegalStateException("Không thấy mapping: documents.mapping.json");
        }
        os.createIndexFromJson("documents",
                Files.readString(candidate, StandardCharsets.UTF_8));
    }

    private void ensureBulkUpdatesSucceeded(
            java.util.Map<String, OpenSearchClient.BulkResult> perIndex, String phase) {
        for (var entry : perIndex.entrySet()) {
            if (entry.getValue().failed() > 0) {
                throw new IllegalStateException(
                        phase + " chưa hoàn tất trên " + entry.getKey()
                        + ": " + entry.getValue().failed() + " item thất bại.");
            }
        }
    }
}
