package vn.hust.ir.service;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public class JobManager {
    public enum Status { QUEUED, RUNNING, SUCCEEDED, FAILED }
    public record JobInfo(String id, String type, Status status, String result,
                          String error, List<String> logs, long createdAt, long updatedAt) {}

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Map<String, Job> jobs = new LinkedHashMap<>();
    private final AtomicInteger sequence = new AtomicInteger(1);
    private final int maxHistory = 50;

    private static final class Job {
        volatile Status status = Status.QUEUED;
        volatile String result;
        volatile String error;
        final List<String> logs = Collections.synchronizedList(new ArrayList<>());
        final long createdAt = System.currentTimeMillis();
        volatile long updatedAt = createdAt;
    }

    public synchronized String submit(String type, JobTask task) {
        String id = "job-" + sequence.getAndIncrement();
        Job job = new Job();
        jobs.put(id, job);
        while (jobs.size() > maxHistory) jobs.remove(jobs.keySet().iterator().next());
        executor.submit(() -> {
            job.status = Status.RUNNING;
            job.updatedAt = System.currentTimeMillis();
            try {
                job.result = task.run(message -> {
                    job.logs.add(message);
                    job.updatedAt = System.currentTimeMillis();
                });
                job.status = Status.SUCCEEDED;
            } catch (Throwable e) {
                job.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                job.status = Status.FAILED;
            } finally {
                job.updatedAt = System.currentTimeMillis();
            }
        });
        return id;
    }

    public synchronized JobInfo get(String id) {
        Job job = jobs.get(id);
        if (job == null) return null;
        return new JobInfo(id, "job", job.status, job.result, job.error,
                new ArrayList<>(job.logs), job.createdAt, job.updatedAt);
    }

    public synchronized List<JobInfo> recent() {
        List<JobInfo> out = new ArrayList<>();
        for (String id : jobs.keySet()) {
            JobInfo info = get(id);
            if (info != null) out.add(info);
        }
        Collections.reverse(out);
        return out;
    }

    @FunctionalInterface
    public interface JobTask {
        String run(java.util.function.Consumer<String> logger) throws Exception;
    }
}
