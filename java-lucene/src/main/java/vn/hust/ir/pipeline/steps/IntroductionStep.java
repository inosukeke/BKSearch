package vn.hust.ir.pipeline.steps;

import vn.hust.ir.description.IntroductionRunner;
import vn.hust.ir.pipeline.PipelineContext;
import vn.hust.ir.pipeline.PipelineStep;
import vn.hust.ir.pipeline.StepResult;

public class IntroductionStep implements PipelineStep {
    public String id() { return "introduction"; }
    public String name() { return "Sinh introduction"; }
    public String description() { return "Tạo mô tả và back-links từ outlink a → b"; }
    public boolean requiresOpenSearch() { return false; }
    public StepResult execute(PipelineContext ctx) throws Exception {
        var result = new IntroductionRunner().run(ctx.db());
        return StepResult.ok("Đã xử lý introduction", result.discoveredCount());
    }
}
