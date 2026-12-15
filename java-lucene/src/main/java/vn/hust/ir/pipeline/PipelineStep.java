package vn.hust.ir.pipeline;

public interface PipelineStep {
    String id();
    String name();
    String description();
    boolean requiresOpenSearch();
    StepResult execute(PipelineContext context) throws Exception;
}
