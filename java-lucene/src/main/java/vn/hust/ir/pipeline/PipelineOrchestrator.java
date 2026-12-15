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
                if (!result.success()) failed++;
                if ("migrate".equals(step.id()) && result.success()) migrateSucceeded = true;
            } catch (Exception e) {
                failed++;
                results.put(step.id(), StepResult.failed(e.getMessage()));
                throw e;
            }
        }
        if (migrateSucceeded) db.markDocumentsIndexed(targets);
        return new Summary(targets.size(), migrateSucceeded ? targets.size() : 0, failed, results);
    }
}
