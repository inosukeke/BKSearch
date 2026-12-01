package vn.hust.ir.schedule;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import vn.hust.ir.crawler.HustCrawler;
import vn.hust.ir.crawler.SeedLoader;
import vn.hust.ir.ingest.FileIngester;
import vn.hust.ir.migrate.Migrator;
import vn.hust.ir.store.Db;
import vn.hust.ir.ingest.UnifiedDocumentPipeline;

/**
 * Chạy định kỳ: crawl lại (seed đa miền) + Tika files + migrate OpenSearch
 * → phát hiện bài mới / nội dung thay đổi (yêu cầu đề "rà soát & cập nhật định kỳ").
 */
public class PeriodicRunner {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final String dbPath;
    private final int maxPages;
    private final int maxDepth;
    private final int fileLimit;
    private final String osUrl;

    public PeriodicRunner(String dbPath, Path indexDirIgnored, int maxPages, int maxDepth) {
        this(dbPath, maxPages, maxDepth, 50,
                System.getenv().getOrDefault("OPENSEARCH_URL", "http://localhost:9200"));
    }

    public PeriodicRunner(String dbPath, int maxPages, int maxDepth, int fileLimit, String osUrl) {
        this.dbPath = dbPath;
        this.maxPages = maxPages;
        this.maxDepth = maxDepth;
        this.fileLimit = fileLimit;
        this.osUrl = osUrl;
    }

    public void start(long intervalMinutes) {
        ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor();
        System.out.println("[scheduler] Mỗi " + intervalMinutes
                + " phút: crawl(seeds) → ingest-files → migrate OpenSearch. Ctrl+C để dừng.");
        exec.scheduleAtFixedRate(this::runOnce, 0, intervalMinutes, TimeUnit.MINUTES);
        try {
            Thread.currentThread().join();
        } catch (InterruptedException ignored) {
        }
    }

    private void runOnce() {
        String now = LocalDateTime.now().format(TS);
        System.out.println("\n[" + now + "] === Bắt đầu một lượt cập nhật ===");
        List<String> seeds = SeedLoader.load();
        try (Db db = new Db(dbPath)) {
            new HustCrawler(db).crawl(seeds, maxPages, maxDepth);
            new FileIngester().ingest(db, fileLimit);
            db.printSubdomainStats(15);
        } catch (Exception e) {
            System.err.println("[scheduler] Lỗi crawl/Tika: " + e.getMessage());
            return;
        }
        try {
            int batch = 500;
            String embedUrl = System.getenv("EMBED_URL");
            boolean embed = embedUrl != null && !embedUrl.isBlank();
            var pipeline = new UnifiedDocumentPipeline(
                    osUrl, false, embed, embedUrl, batch, 32);
            try (Db db = new Db(dbPath)) {
                var sum = pipeline.run(db);
                System.out.println("[" + LocalDateTime.now().format(TS)
                        + "] Pipeline xong: pending=" + sum.pending()
                        + " indexed=" + sum.indexed() + " failed=" + sum.failed()
                        + " (OS=" + osUrl + ").");
            }
        } catch (Exception e) {
            System.err.println("[scheduler] Lỗi migrate: " + e.getMessage());
        }
    }
}
