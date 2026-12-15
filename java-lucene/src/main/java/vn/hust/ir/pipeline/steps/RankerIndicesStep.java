package vn.hust.ir.pipeline.steps;

import vn.hust.ir.migrate.OpenSearchClient;
import vn.hust.ir.pipeline.PipelineContext;
import vn.hust.ir.pipeline.PipelineStep;
import vn.hust.ir.pipeline.StepResult;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class RankerIndicesStep implements PipelineStep {
    public String id() { return "ranker-indices"; }
    public String name() { return "Đồng bộ ranker indices"; }
    public String description() { return "Tạo documents_vsm và documents_lm"; }
    public boolean requiresOpenSearch() { return true; }
    public StepResult execute(PipelineContext ctx) throws Exception {
        ensure(ctx.openSearch(), "documents_vsm", "documents_vsm.mapping.json");
        ensure(ctx.openSearch(), "documents_lm", "documents_lm.mapping.json");
        ctx.openSearch().reindex("documents", "documents_vsm");
        ctx.openSearch().reindex("documents", "documents_lm");
        ctx.openSearch().refresh("documents");
        ctx.openSearch().refresh("documents_vsm");
        ctx.openSearch().refresh("documents_lm");
        return StepResult.ok("Đã đồng bộ ranker indices", ctx.targetDocs().size());
    }

    private void ensure(OpenSearchClient os, String index, String mapping) throws Exception {
        if (os.indexExists(index)) return;
        Path p = Path.of("deploy", "opensearch", mapping);
        if (!Files.isRegularFile(p)) p = Path.of("..", "deploy", "opensearch", mapping);
        if (!Files.isRegularFile(p)) p = Path.of("/app", "deploy", "opensearch", mapping);
        if (!Files.isRegularFile(p)) throw new IllegalStateException("Không thấy mapping " + mapping);
        os.createIndexFromJson(index, Files.readString(p, StandardCharsets.UTF_8));
    }
}
