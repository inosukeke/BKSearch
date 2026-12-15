package vn.hust.ir.pipeline.steps;

import vn.hust.ir.dataio.DataCatalogService;
import vn.hust.ir.pipeline.PipelineContext;
import vn.hust.ir.pipeline.PipelineStep;
import vn.hust.ir.pipeline.StepResult;

public class ExportDataStep implements PipelineStep {
    public String id() { return "export"; }
    public String name() { return "Xuất data catalog"; }
    public String description() { return "Xuất 4 file JSON ra thư mục data"; }
    public boolean requiresOpenSearch() { return false; }
    public StepResult execute(PipelineContext ctx) throws Exception {
        new DataCatalogService().exportAll(ctx.db(), ctx.dataDir());
        return StepResult.ok("Đã xuất 4 file JSON", ctx.db().countDocuments());
    }
}
