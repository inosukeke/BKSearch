package vn.hust.ir.pipeline.steps;

import vn.hust.ir.classify.ClassifyRunner;
import vn.hust.ir.pipeline.PipelineContext;
import vn.hust.ir.pipeline.PipelineStep;
import vn.hust.ir.pipeline.StepResult;

public class ClassifyStep implements PipelineStep {
    public String id() { return "classify"; }
    public String name() { return "Phan lop tai lieu"; }
    public String description() { return "Gan category bang Naive Bayes"; }
    public boolean requiresOpenSearch() { return true; }
    public StepResult execute(PipelineContext ctx) throws Exception {
        var result = new ClassifyRunner().run(ctx.db(), ctx.openSearch(), ctx.analyzer(),
                ctx.indices(), ctx.batchSize());
        for (var r : result.perIndex().values()) if (r.failed() > 0) return StepResult.failed("Classify co loi");
        return StepResult.ok("Da phan lop", result.docs());
    }
}
