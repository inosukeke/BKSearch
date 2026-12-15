package vn.hust.ir.pipeline;

import vn.hust.ir.pipeline.steps.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class PipelineRegistry {
    private final Map<String, PipelineStep> steps = new LinkedHashMap<>();

    public PipelineRegistry register(PipelineStep step) {
        steps.put(step.id(), step);
        return this;
    }

    public PipelineStep get(String id) { return steps.get(id); }
    public List<PipelineStep> all() { return new ArrayList<>(steps.values()); }

    public static PipelineRegistry defaultRegistry() {
        return new PipelineRegistry()
                .register(new IntroductionStep())
                .register(new MigrateStep())
                .register(new RankerIndicesStep())
                .register(new PageRankStep())
                .register(new NearDuplicateStep())
                .register(new ClassifyStep())
                .register(new ExportDataStep());
    }
}
