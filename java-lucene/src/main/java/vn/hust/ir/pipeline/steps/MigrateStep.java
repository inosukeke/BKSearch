package vn.hust.ir.pipeline.steps;

import vn.hust.ir.migrate.Migrator;
import vn.hust.ir.pipeline.PipelineContext;
import vn.hust.ir.pipeline.PipelineStep;
import vn.hust.ir.pipeline.StepResult;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class MigrateStep implements PipelineStep {
    public String id() { return "migrate"; }
    public String name() { return "Di trú dữ liệu"; }
    public String description() { return "Đưa dữ liệu lên OpenSearch và PostgreSQL"; }
    public boolean requiresOpenSearch() { return true; }
    public StepResult execute(PipelineContext ctx) throws Exception {
        if (ctx.openSearch() == null) throw new IllegalStateException("OpenSearch chưa sẵn sàng");
        if (!ctx.openSearch().indexExists("documents")) {
            Path p = Path.of("deploy", "opensearch", "documents.mapping.json");
            if (!Files.isRegularFile(p)) p = Path.of("..", "deploy", "opensearch", "documents.mapping.json");
            if (!Files.isRegularFile(p)) p = Path.of("/app", "deploy", "opensearch", "documents.mapping.json");
            if (!Files.isRegularFile(p)) throw new IllegalStateException("Không thấy mapping documents");
            ctx.openSearch().createIndexFromJson("documents",
                    Files.readString(p, StandardCharsets.UTF_8));
        }
        var result = new Migrator("", ctx.openSearch().baseUrl(), "documents",
                ctx.batchSize(), ctx.writePg(), ctx.embed(), ctx.embedUrl(), ctx.embedBatch())
                .runDocuments(ctx.targetDocs());
        if (result.failed() > 0) return StepResult.failed("Migrate có lỗi");
        return StepResult.ok("Đã migrate dữ liệu", result.ok());
    }
}
