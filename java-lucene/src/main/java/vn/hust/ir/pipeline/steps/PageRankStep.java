package vn.hust.ir.pipeline.steps;

import vn.hust.ir.linkgraph.PageRankRunner;
import vn.hust.ir.pipeline.PipelineContext;
import vn.hust.ir.pipeline.PipelineStep;
import vn.hust.ir.pipeline.StepResult;

public class PageRankStep implements PipelineStep {
    public String id() { return "pagerank"; }
    public String name() { return "Tinh PageRank"; }
    public String description() { return "Tinh PageRank va anchor text"; }
    public boolean requiresOpenSearch() { return true; }
    public StepResult execute(PipelineContext ctx) throws Exception {
        var result = new PageRankRunner().run(ctx.db(), ctx.openSearch(), ctx.analyzer(),
                ctx.indices(), 0.85, 100, 1e-6, ctx.batchSize());
        for (var r : result.perIndex().values()) if (r.failed() > 0) return StepResult.failed("PageRank co loi");
        return StepResult.ok("Da tinh PageRank", result.nodes());
    }
}
