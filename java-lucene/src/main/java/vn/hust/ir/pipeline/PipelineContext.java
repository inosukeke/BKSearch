package vn.hust.ir.pipeline;

import vn.hust.ir.migrate.OpenSearchClient;
import vn.hust.ir.nlp.VietnameseAnalyzer;
import vn.hust.ir.store.Db;
import vn.hust.ir.store.Document;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

public record PipelineContext(
        Db db,
        OpenSearchClient openSearch,
        VietnameseAnalyzer analyzer,
        List<Document> targetDocs,
        boolean allMode,
        Path dataDir,
        int batchSize,
        boolean writePg,
        boolean embed,
        String embedUrl,
        int embedBatch,
        List<String> indices,
        Consumer<String> logger) {
    public void log(String message) {
        if (logger != null) logger.accept(message);
    }
}
