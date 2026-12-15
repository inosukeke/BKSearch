package vn.hust.ir.pipeline;

import vn.hust.ir.store.Db;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class PipelineOrchestrator {
    public enum Scope { pending, all }
    public record Summary(int pending, int indexed, int failed, Map<String, StepResult> steps) {}

    private final PipelineRegistry registry;

    public PipelineOrchestrator(PipelineRegistry registry) {
        this.registry = registry;
    }

    public Summary run(Db db, PipelineContext base, Scope scope, List<String> selectedStepIds)
            throws Exception {
        List<vn.hust.ir.store.Document> targets = scope == Scope.all
                ? db.allDocuments() : db.pendingDocuments();
        PipelineContext ctx = new PipelineContext(
                db, base.openSearch(), base.analyzer(), targets, scope == Scope.all,
                base.dataDir(), base.batchSize(), base.writePg(), base.embed(),
                base.embedUrl(), base.embedBatch(), base.indices(), base.logger());

        List<PipelineStep> toRun = new ArrayList<>();
        if (selectedStepIds == null || selectedStepIds.isEmpty()) {
            toRun.addAll(registry.all());
        } else {
            for (PipelineStep step : registry.all()) {
                if (selectedStepIds.contains(step.id())) toRun.add(step);
            }
        }

        Map<String, StepResult> results = new LinkedHashMap<>();
        boolean migrateSucceeded = false;
        int failed = 0;
        for (PipelineStep step : toRun) {
            ctx.log("Running " + step.name() + "...");
            try {
                StepResult result = step.execute(ctx);
                results.put(step.id(), result);
                if ("migrate".equals(step.id()) && result.success()) migrateSucceeded = true;
                if (!result.success()) {
                    failed++;
                    // Các bước sau phụ thuộc bước trước (migrate -> reindex -> pagerank/classify/dedupe),
                    // nên dừng ngay khi một bước thất bại thay vì chạy tiếp trên dữ liệu không nhất quán.
                    ctx.log("Bước '" + step.name() + "' thất bại: " + result.message()
                            + " — dừng các bước còn lại.");
                    break;
                }
            } catch (Exception e) {
                failed++;
                results.put(step.id(), StepResult.failed(e.getMessage()));
                throw e;
            }
        }
        // Chỉ đánh dấu đã index khi migrate thành công VÀ không có bước nào thất bại;
        // nếu không, tài liệu phải ở lại trạng thái pending để được xử lý lại lần sau.
        boolean indexed = migrateSucceeded && failed == 0;
        if (indexed) db.markDocumentsIndexed(targets);
        return new Summary(targets.size(), indexed ? targets.size() : 0, failed, results);
    }
}
