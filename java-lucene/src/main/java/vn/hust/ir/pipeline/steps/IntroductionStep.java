package vn.hust.ir.pipeline.steps;

import vn.hust.ir.description.IntroductionRunner;
import vn.hust.ir.pipeline.PipelineContext;
import vn.hust.ir.pipeline.PipelineStep;
import vn.hust.ir.pipeline.StepResult;

public class IntroductionStep implements PipelineStep {
    public String id() { return "introduction"; }
    public String name() { return "Sinh introduction"; }
    public String description() { return "Tao mo ta va back-links tu outlink a -> b"; }
    public boolean requiresOpenSearch() { return false; }
    public StepResult execute(PipelineContext ctx) throws Exception {
        var result = new IntroductionRunner().run(ctx.db(), ctx.openSearch(), ctx.analyzer(),
                ctx.indices(), ctx.batchSize());
        return StepResult.ok("Da xu ly introduction", result.discoveredCount());
    }
}
