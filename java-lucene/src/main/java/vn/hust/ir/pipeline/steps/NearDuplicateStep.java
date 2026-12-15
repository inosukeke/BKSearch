package vn.hust.ir.pipeline.steps;

import vn.hust.ir.dedup.NearDuplicateRunner;
import vn.hust.ir.pipeline.PipelineContext;
import vn.hust.ir.pipeline.PipelineStep;
import vn.hust.ir.pipeline.StepResult;

public class NearDuplicateStep implements PipelineStep {
    public String id() { return "dedupe"; }
    public String name() { return "Kiem tra near-duplicate"; }
    public String description() { return "Phat hien va gan dup_group"; }
    public boolean requiresOpenSearch() { return true; }
    public StepResult execute(PipelineContext ctx) throws Exception {
        var result = new NearDuplicateRunner().run(ctx.db(), ctx.openSearch(), ctx.indices(),
                3, 128, 0x9E3779B97F4A7C15L, 16, 0.70, ctx.batchSize());
        for (var r : result.perIndex().values()) if (r.failed() > 0) return StepResult.failed("Dedupe co loi");
        return StepResult.ok("Da kiem tra duplicate", result.docs());
    }
}
