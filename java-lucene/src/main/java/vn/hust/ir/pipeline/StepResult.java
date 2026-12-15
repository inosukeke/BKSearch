package vn.hust.ir.pipeline;

public record StepResult(boolean success, String message, int processed) {
    public static StepResult ok(String message, int processed) {
        return new StepResult(true, message, processed);
    }
    public static StepResult failed(String message) {
        return new StepResult(false, message, 0);
    }
}
