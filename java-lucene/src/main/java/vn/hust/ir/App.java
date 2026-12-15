package vn.hust.ir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import vn.hust.ir.crawler.HustCrawler;
import vn.hust.ir.crawler.MercatorCrawler;
import vn.hust.ir.index.LuceneIndexer;
import vn.hust.ir.schedule.PeriodicRunner;
import vn.hust.ir.search.LuceneSearcher;
import vn.hust.ir.search.SearchResult;
import vn.hust.ir.search.WebServer;
import vn.hust.ir.store.Db;

/**
 * CLI điều phối toàn hệ thống thu thập & tìm kiếm tài liệu HUST.
 *
 *   initdb                         tạo SQLite + bảng
 *   crawl  [maxPages] [maxDepth]   thu thập dữ liệu (Jsoup)
 *   index  [maxFiles]              đánh chỉ mục Lucene (+Tika cho tài liệu)
 *   search <từ khóa...>            tìm kiếm ở dòng lệnh
 *   serve  [port]                  mở web UI tìm kiếm
 *   schedule [phút] [maxPages]     chạy định kỳ (crawl + index)
 */
public class App {

    static String DB_PATH = "data/hust.db";
    static final Path INDEX_DIR = Path.of("data", "index");

    public static void main(String[] args) throws Exception {
        DB_PATH = System.getenv().getOrDefault("DB_PATH", "data/hust.db");
        Path dataDir = vn.hust.ir.dataio.DataPaths.resolve();
        Files.createDirectories(dataDir);
        if (args.length == 0) { usage(); return; }
        Files.createDirectories(Path.of("data"));
        switch (args[0]) {
            case "initdb"   -> initDb();
            case "crawl"    -> crawl(args);
            case "crawl-mt" -> crawlMt(args);
            case "index"    -> index(args);
            case "search"   -> search(args);
            case "serve"    -> serve(args);
            case "serve-api"-> serveApi(args);
            case "schedule" -> schedule(args);
            case "import-news" -> importNews(args);
            case "ingest-files" -> ingestFiles(args);
            case "process-data" -> processData(args);
            case "migrate"  -> migrate(args);
            case "pagerank" -> pagerank(args);
            case "dedupe"   -> dedupe(args);
            case "classify" -> classify(args);
            case "eval-run" -> evalRun(args);
            case "import-data" -> importData(args);
            case "export-data" -> exportData(args);
            case "generate-intro" -> generateIntro(args);
            case "bootstrap-and-serve" -> bootstrapAndServe(args);
            default         -> usage();
        }
    }

    private static void initDb() throws Exception {
        try (Db db = new Db(DB_PATH)) {
            System.out.println("Đã tạo/đọc SQLite tại " + DB_PATH);
            System.out.println("  documents = " + db.countDocuments());
            System.out.println("  files     = " + db.countFiles());
        }
    }

    private static void crawl(String[] a) throws Exception {
        int maxPages = arg(a, 1, 200);
        int maxDepth = arg(a, 2, 2);
        List<String> seeds = vn.hust.ir.crawler.SeedLoader.load();
        System.out.printf("Bắt đầu crawl (maxPages=%d, maxDepth=%d, seeds=%d)...%n",
                maxPages, maxDepth, seeds.size());
        try (Db db = new Db(DB_PATH)) {
            new HustCrawler(db).crawl(seeds, maxPages, maxDepth);
            System.out.println("Tổng trong DB: " + db.countDocuments()
                    + " bài, " + db.countFiles() + " URL tài liệu.");
            db.printSubdomainStats(20);
        }
        processPendingIfEnabled();
    }

    /**
     * S4.1: crawl đa luồng kiểu Mercator (frontier 2 lớp + lịch sự theo host).
     * Cú pháp: {@code crawl-mt [maxPages] [maxDepth]}. Env: {@code CRAWL_THREADS}
     * (mặc định 4), {@code CRAWL_DELAY_MS} (mặc định 1000 — giãn cách/host),
     * {@code CRAWL_MAX_PER_HOST} (trần mềm mỗi host, mặc định 180), {@code CRAWL_SEEDS}.
     */
    private static void crawlMt(String[] a) throws Exception {
        int maxPages = arg(a, 1, 1000);
        int maxDepth = arg(a, 2, 3);
        int threads = parseEnvInt("CRAWL_THREADS", 4);
        long delay = parseEnvInt("CRAWL_DELAY_MS", 1000);
        int maxPerHost = parseEnvInt("CRAWL_MAX_PER_HOST", 180);
        String fetcherMode = vn.hust.ir.crawler.Fetchers.modeFromEnv();
        List<String> seeds = vn.hust.ir.crawler.SeedLoader.load();
        System.out.printf("Crawl Mercator (maxPages=%d, maxDepth=%d, threads=%d, delay=%dms, maxPerHost=%d, fetcher=%s, seeds=%d)...%n",
                maxPages, maxDepth, threads, delay, maxPerHost, fetcherMode, seeds.size());
        vn.hust.ir.crawler.PageFetcher fetcher = vn.hust.ir.crawler.Fetchers.fromEnv();
        try (Db db = new Db(DB_PATH)) {
            MercatorCrawler.withFetcher(db, fetcher, delay, threads)
                    .crawl(seeds, maxPages, maxDepth, maxPerHost);
            System.out.println("Tổng trong DB: " + db.countDocuments()
                    + " bài, " + db.countFiles() + " URL tài liệu, " + db.countLinks() + " cạnh link.");
            db.printSubdomainStats(30);
        } finally {
            if (fetcher instanceof AutoCloseable c) { try { c.close(); } catch (Exception ignore) {} }
        }
        processPendingIfEnabled();
    }

    /**
     * Nhập bộ hust-news-v1 (zip hoặc JSON) vào SQLite. Không crawl.
     * Cú pháp: {@code import-news [đường-dẫn]} — mặc định {@code data/hust-news/hust-news-v1.zip}.
     */
    private static void importNews(String[] a) throws Exception {
        String path = a.length > 1 ? a[1] : "data/hust-news/hust-news-v1.zip";
        Path file = Path.of(path);
        System.out.println("Nhập corpus: " + file.toAbsolutePath());
        try (Db db = new Db(DB_PATH)) {
            var sum = new vn.hust.ir.ingest.NewsCorpusImporter().importCorpus(file, db);
            System.out.printf(
                    "Đọc %d bài | mới=%d cập_nhật=%d không_đổi=%d bỏ_qua=%d | cạnh hust.edu.vn mới=%d%n",
                    sum.seen(), sum.inserted(), sum.updated(), sum.unchanged(), sum.skipped(), sum.links());
            System.out.println("Tổng trong DB: " + db.countDocuments()
                    + " bài, " + db.countLinks() + " cạnh link.");
            System.out.println("Tiếp theo: index 0    rồi    serve 8080");
        }
        processPendingIfEnabled();
    }

    private static void index(String[] a) throws Exception {
        int maxFiles = arg(a, 1, 0);   // 0 = chỉ index HTML (nhanh); >0 = kèm Tika bóc file
        try (Db db = new Db(DB_PATH)) {
            new LuceneIndexer(db, INDEX_DIR).index(maxFiles);
        }
        System.out.println("Chỉ mục lưu tại " + INDEX_DIR);
    }

    private static void search(String[] a) throws Exception {
        if (a.length < 2) { System.out.println("Cú pháp: search <từ khóa>"); return; }
        String q = String.join(" ", java.util.Arrays.copyOfRange(a, 1, a.length));
        try (LuceneSearcher s = new LuceneSearcher(INDEX_DIR)) {
            List<SearchResult> rs = s.search(q, 10);
            System.out.printf("Tìm \"%s\" -> %d kết quả (chỉ mục %d tài liệu):%n%n",
                    q, rs.size(), s.numDocs());
            int i = 1;
            for (SearchResult r : rs) {
                System.out.printf("%d. [%.2f] %s%n   %s%n   %s%n%n",
                        i++, r.score, r.title, r.url, r.snippet);
            }
        }
    }

    private static void serve(String[] a) throws Exception {
        int port = arg(a, 1, 8080);
        new WebServer(INDEX_DIR).start(port);
        Thread.currentThread().join();
    }

    /** serve-api [port] [osUrl] [index] — Query Service Javalin (S1.1). */
    private static void serveApi(String[] a) {
        int port = arg(a, 1, 7070);
        String osUrl = (a.length > 2) ? a[2] : System.getenv().getOrDefault("OPENSEARCH_URL", "http://localhost:9200");
        String index = (a.length > 3) ? a[3] : "documents";
        new vn.hust.ir.query.QueryService(osUrl, index).start(port);
        try { Thread.currentThread().join(); } catch (InterruptedException ignored) {}
    }

    /**
     * eval-run [osUrl] [index] [k] [--embed] — bộ đánh giá ranker (S1.7 + S2.6).
     * Khi có {@code --embed} hoặc env {@code EMBED_URL} → thêm vector/hybrid/hybrid+rerank.
     */
    private static void evalRun(String[] a) throws Exception {
        String osUrl = (a.length > 1 && !a[1].startsWith("--")) ? a[1]
                : System.getenv().getOrDefault("OPENSEARCH_URL", "http://localhost:9200");
        String index = (a.length > 2 && !a[2].startsWith("--")) ? a[2] : "documents";
        int k = arg(a, 3, 10);
        boolean embed = false;
        for (String s : a) if (s.equals("--embed")) embed = true;
        String embedUrl = embed ? System.getenv().getOrDefault("EMBED_URL", "http://localhost:8000")
                                : System.getenv("EMBED_URL");  // env đặt sẵn cũng bật
        int rrfK = parseEnvInt("RRF_K", vn.hust.ir.query.RrfFusion.DEFAULT_K);
        int pool = parseEnvInt("CANDIDATE_POOL", 100);
        int rerankTopK = parseEnvInt("RERANK_TOP_K", vn.hust.ir.query.SearchEngine.DEFAULT_RERANK_TOP_K);
        double pagerankWeight = parseEnvDouble("PAGERANK_WEIGHT", 0.0);
        var expansion = new vn.hust.ir.query.ExpansionOptions(
                parseEnvBool("QUERY_EXPAND_SYN", false), parseEnvInt("QUERY_EXPAND_SYN_MAX", 4),
                parseEnvBool("QUERY_EXPAND_PRF", false), parseEnvInt("PRF_DOCS", 5), parseEnvInt("PRF_TERMS", 8));
        new vn.hust.ir.eval.EvalRunner(osUrl, index, k, embedUrl, rrfK, pool, rerankTopK, pagerankWeight, expansion).run(
                Path.of("..", "eval", "queries", "queries.tsv"),
                Path.of("..", "eval", "qrels", "qrels.txt"));
    }

    private static void schedule(String[] a) {
        int minutes = arg(a, 1, 60);
        int maxPages = arg(a, 2, 100);
        int fileLimit = parseEnvInt("SCHEDULE_FILE_LIMIT", 50);
        String osUrl = System.getenv().getOrDefault("OPENSEARCH_URL", "http://localhost:9200");
        new PeriodicRunner(DB_PATH, maxPages, 2, fileLimit, osUrl).start(minutes);
    }

    /**
     * Bóc Tika từ bảng files → upsert documents (rồi migrate sang OpenSearch).
     * Cú pháp: {@code ingest-files [limit]} — mặc định 200; 0 = tất cả.
     */
    private static void ingestFiles(String[] a) throws Exception {
        int limit = arg(a, 1, 200);
        try (Db db = new Db(DB_PATH)) {
            System.out.println("files trong DB = " + db.countFiles());
            new vn.hust.ir.ingest.FileIngester().ingest(db, limit);
            System.out.println("documents sau Tika = " + db.countDocuments());
        }
        processPendingIfEnabled();
    }

    /** Xử lý tất cả tài liệu còn trạng thái new/updated ngay sau khi nguồn nạp dữ liệu. */
    private static void processPendingIfEnabled() {
        String auto = System.getenv().getOrDefault("AUTO_PROCESS", "1").trim();
        if (auto.equals("0") || auto.equalsIgnoreCase("false") || auto.equalsIgnoreCase("off")) {
            System.out.println("AUTO_PROCESS=0 — bỏ qua, chạy lại bằng process-data.");
            return;
        }
        try {
            var sum = processPendingData();
            System.out.println("Pipeline dữ liệu: pending=" + sum.pending()
                    + " indexed=" + sum.indexed() + " failed=" + sum.failed());
        } catch (Exception e) {
            System.err.println("[Pipeline] Xử lý dữ liệu thất bại, tài liệu vẫn ở trạng thái pending: "
                    + e.getMessage());
        }
    }

    /** process-data [osUrl] [batchSize] hoặc process-data --all [osUrl] [batchSize]. */
    private static void processData(String[] a) throws Exception {
        var sum = processPendingData(a);
        System.out.println("Pipeline dữ liệu: pending=" + sum.pending()
                + " indexed=" + sum.indexed() + " failed=" + sum.failed());
    }

    private static vn.hust.ir.ingest.UnifiedDocumentPipeline.Summary processPendingData()
            throws Exception {
        return processPendingData(new String[0]);
    }

    private static vn.hust.ir.ingest.UnifiedDocumentPipeline.Summary processPendingData(String[] a)
            throws Exception {
        boolean all = hasArg(a, "--all");
            int osArg = 1;
            int batchArg = 2;
        String osUrl = (a.length > osArg && !a[osArg].startsWith("--")) ? a[osArg]
                : System.getenv().getOrDefault("OPENSEARCH_URL", "http://localhost:9200");
        int batch = arg(a, batchArg, 500);
        String embedUrl = System.getenv("EMBED_URL");
        boolean embed = embedUrl != null && !embedUrl.isBlank();
        int embedBatch = parseEnvInt("EMBED_BATCH", 32);
        var pipeline = new vn.hust.ir.ingest.UnifiedDocumentPipeline(
                osUrl, !hasArg(a, "--no-pg"), embed, embedUrl, batch, embedBatch);
        try (Db db = new Db(DB_PATH)) {
            return pipeline.run(db, all);
        }
    }

    private static boolean hasArg(String[] a, String value) {
        for (String s : a) if (value.equals(s)) return true;
        return false;
    }

    /** migrate [osUrl] [batchSize] [--no-pg] [--embed] — di trú SQLite → OpenSearch (+Postgres, +vector). */
    private static void migrate(String[] a) throws Exception {
        String osUrl = (a.length > 1 && !a[1].startsWith("--")) ? a[1] : "http://localhost:9200";
        int batch = arg(a, 2, 500);
        boolean writePg = true;
        boolean embed = false;
        for (String s : a) {
            if (s.equals("--no-pg")) writePg = false;
            if (s.equals("--embed")) embed = true;
        }
        String embedUrl = System.getenv().getOrDefault("EMBED_URL", "http://localhost:8000");
        int embedBatch = parseEnvInt("EMBED_BATCH", 32);
        new vn.hust.ir.migrate.Migrator(DB_PATH, osUrl, "documents", batch, writePg,
                embed, embedUrl, embedBatch).run();
    }

    /**
     * S3.1: tính PageRank theo lô từ đồ thị liên kết trong SQLite rồi cập nhật field
     * {@code pagerank} + anchor text vào các index OpenSearch (BM25/VSM/LM).
     * Cú pháp: {@code pagerank [osUrl]}. Env: {@code PAGERANK_DAMPING}, {@code PAGERANK_INDICES}
     * (phẩy ngăn cách, mặc định "documents,documents_vsm,documents_lm").
     */
    private static void pagerank(String[] a) throws Exception {
        String osUrl = (a.length > 1 && !a[1].startsWith("--")) ? a[1]
                : System.getenv().getOrDefault("OPENSEARCH_URL", "http://localhost:9200");
        double damping = parseEnvDouble("PAGERANK_DAMPING", vn.hust.ir.linkgraph.PageRank.DEFAULT_DAMPING);
        int batch = parseEnvInt("PAGERANK_BATCH", 500);
        String idxEnv = System.getenv().getOrDefault("PAGERANK_INDICES",
                "documents,documents_vsm,documents_lm");
        List<String> indices = new java.util.ArrayList<>();
        for (String s : idxEnv.split(",")) if (!s.isBlank()) indices.add(s.trim());

        try (Db db = new Db(DB_PATH)) {
            System.out.printf("PageRank: %d tài liệu, %d cạnh liên kết (damping=%.2f)...%n",
                    db.countDocuments(), db.countLinks(), damping);
            var runner = new vn.hust.ir.linkgraph.PageRankRunner();
            var sum = runner.run(db, new vn.hust.ir.migrate.OpenSearchClient(osUrl),
                    vn.hust.ir.nlp.VietnameseAnalyzer.get(), indices, damping,
                    vn.hust.ir.linkgraph.PageRank.DEFAULT_MAX_ITER,
                    vn.hust.ir.linkgraph.PageRank.DEFAULT_TOL, batch);
            System.out.printf("PageRank xong: %d node, %d cạnh | hội tụ=%s sau %d vòng%n",
                    sum.nodes(), sum.edgesKept(), sum.converged(), sum.iterations());
            sum.perIndex().forEach((idx, r) ->
                    System.out.printf("  %-18s ok=%d failed=%d%s%n", idx, r.ok(), r.failed(),
                            r.firstError() != null ? " err=" + r.firstError() : ""));
        }
    }

    /**
     * S3.2: phát hiện near-duplicate (MinHash+LSH) từ corpus trong SQLite rồi ghi {@code dup_group}
     * (url canonical) cho các bản trùng vào các index. Cú pháp: {@code dedupe [osUrl]}.
     * Env: {@code DEDUP_K}, {@code DEDUP_NUM_HASHES}, {@code DEDUP_BANDS}, {@code DEDUP_THRESHOLD}.
     */
    private static void dedupe(String[] a) throws Exception {
        String osUrl = (a.length > 1 && !a[1].startsWith("--")) ? a[1]
                : System.getenv().getOrDefault("OPENSEARCH_URL", "http://localhost:9200");
        int k = parseEnvInt("DEDUP_K", vn.hust.ir.dedup.Shingling.DEFAULT_K);
        int numHashes = parseEnvInt("DEDUP_NUM_HASHES", vn.hust.ir.dedup.NearDuplicateDetector.DEFAULT_NUM_HASHES);
        int bands = parseEnvInt("DEDUP_BANDS", vn.hust.ir.dedup.NearDuplicateDetector.DEFAULT_BANDS);
        double threshold = parseEnvDouble("DEDUP_THRESHOLD", vn.hust.ir.dedup.NearDuplicateDetector.DEFAULT_THRESHOLD);
        int batch = parseEnvInt("DEDUP_BATCH", 500);
        String idxEnv = System.getenv().getOrDefault("PAGERANK_INDICES",
                "documents,documents_vsm,documents_lm");
        List<String> indices = new java.util.ArrayList<>();
        for (String s : idxEnv.split(",")) if (!s.isBlank()) indices.add(s.trim());

        try (Db db = new Db(DB_PATH)) {
            System.out.printf("Near-duplicate: %d tài liệu (k=%d, hashes=%d, bands=%d, ngưỡng=%.2f)...%n",
                    db.countDocuments(), k, numHashes, bands, threshold);
            var sum = new vn.hust.ir.dedup.NearDuplicateRunner().run(db,
                    new vn.hust.ir.migrate.OpenSearchClient(osUrl), indices, k, numHashes,
                    vn.hust.ir.dedup.NearDuplicateDetector.DEFAULT_SEED, bands, threshold, batch);
            System.out.printf("Dedupe xong: %d nhóm trùng, %d bản trùng / %d doc%n",
                    sum.clusters(), sum.duplicates(), sum.docs());
            sum.perIndex().forEach((idx, r) ->
                    System.out.printf("  %-18s ok=%d failed=%d%s%n", idx, r.ok(), r.failed(),
                            r.firstError() != null ? " err=" + r.firstError() : ""));
            System.out.println("→ Bật DEDUP_COLLAPSE=1 khi serve-api để gộp mỗi nhóm còn 1 kết quả.");
        }
    }

    private static double parseEnvDouble(String name, double def) {
        try { String v = System.getenv(name); return v == null ? def : Double.parseDouble(v.trim()); }
        catch (Exception e) { return def; }
    }

    /**
     * S3.4: huấn luyện Naïve Bayes → gán {@code category} cho corpus rồi ghi vào các index.
     * In báo cáo P/R/F1 (leave-one-out trên tập train). Cú pháp: {@code classify [osUrl]}.
     */
    private static void classify(String[] a) throws Exception {
        String osUrl = (a.length > 1 && !a[1].startsWith("--")) ? a[1]
                : System.getenv().getOrDefault("OPENSEARCH_URL", "http://localhost:9200");
        int batch = parseEnvInt("CLASSIFY_BATCH", 500);
        String idxEnv = System.getenv().getOrDefault("PAGERANK_INDICES",
                "documents,documents_vsm,documents_lm");
        List<String> indices = new java.util.ArrayList<>();
        for (String s : idxEnv.split(",")) if (!s.isBlank()) indices.add(s.trim());

        var analyzer = vn.hust.ir.nlp.VietnameseAnalyzer.get();
        var report = vn.hust.ir.classify.ClassifyRunner.crossValidate(analyzer);
        System.out.print("Đánh giá phân lớp (leave-one-out trên tập train):\n" + report.pretty());

        try (Db db = new Db(DB_PATH)) {
            System.out.printf("Phân lớp %d tài liệu...%n", db.countDocuments());
            var sum = new vn.hust.ir.classify.ClassifyRunner().run(db,
                    new vn.hust.ir.migrate.OpenSearchClient(osUrl), analyzer, indices, batch);
            System.out.printf("Phân lớp xong: %d doc. Phân bố danh mục: %s%n", sum.docs(), sum.distribution());
            sum.perIndex().forEach((idx, r) ->
                    System.out.printf("  %-18s ok=%d failed=%d%s%n", idx, r.ok(), r.failed(),
                            r.firstError() != null ? " err=" + r.firstError() : ""));
        }
    }

    private static boolean parseEnvBool(String name, boolean def) {
        String v = System.getenv(name);
        if (v == null) return def;
        return switch (v.trim().toLowerCase()) { case "1", "true", "yes", "on" -> true; default -> false; };
    }

    private static int parseEnvInt(String name, int def) {
        try { String v = System.getenv(name); return v == null ? def : Integer.parseInt(v.trim()); }
        catch (Exception e) { return def; }
    }

    private static int arg(String[] a, int i, int def) {
        try { return i < a.length ? Integer.parseInt(a[i]) : def; }
        catch (NumberFormatException e) { return def; }
    }

    private static void importData(String[] args) throws Exception {
        Path dataDir = vn.hust.ir.dataio.DataPaths.resolve();
        try (Db db = new Db(DB_PATH)) {
            var result = new vn.hust.ir.dataio.DataCatalogService().importRaw(db, dataDir);
            System.out.printf("Imported raw data: seen=%d inserted=%d updated=%d unchanged=%d links=%d%n",
                    result.seen(), result.inserted(), result.updated(), result.unchanged(), result.links());
        }
    }

    private static void exportData(String[] args) throws Exception {
        Path dataDir = vn.hust.ir.dataio.DataPaths.resolve();
        try (Db db = new Db(DB_PATH)) {
            new vn.hust.ir.dataio.DataCatalogService().exportAll(db, dataDir);
            System.out.println("Da xuat 4 file JSON vao " + dataDir.toAbsolutePath());
        }
    }

    private static void generateIntro(String[] args) throws Exception {
        try (Db db = new Db(DB_PATH)) {
            var result = new vn.hust.ir.description.IntroductionRunner()
                    .run(db, null, vn.hust.ir.nlp.VietnameseAnalyzer.get(), List.of(), 500);
            System.out.println("Introduction xong: " + result.discoveredCount() + " tai lieu moi.");
        }
    }

    private static void bootstrapAndServe(String[] args) throws Exception {
        int port = arg(args, 1, 7070);
        String osUrl = System.getenv().getOrDefault("OPENSEARCH_URL", "http://localhost:9200");
        Path dataDir = vn.hust.ir.dataio.DataPaths.resolve();
        Files.createDirectories(dataDir);
        try (Db db = new Db(DB_PATH)) {
            var result = new vn.hust.ir.service.BootstrapRunner()
                    .ensureInitialized(db, osUrl, dataDir);
            System.out.println("[Bootstrap] " + result.message());
        }
        new vn.hust.ir.query.QueryService(osUrl, "documents").start(port);
        Thread.currentThread().join();
    }

    private static void usage() {
        System.out.println("""
            HUST Search (Java + Lucene + Tika)
            Cách dùng: java -jar hust-search.jar <lệnh>
              initdb                       tạo SQLite + bảng documents/files
              import-news [zip|json]      nhập bộ hust-news-v1 vào SQLite (mặc định data/hust-news/hust-news-v1.zip)
              crawl  [maxPages] [maxDepth] thu thập dữ liệu BFS 1 luồng (mặc định 200, 2)
              crawl-mt [maxPages] [maxDepth] crawl đa luồng Mercator (seeds: data/seeds.txt / CRAWL_SEEDS;
                                           env CRAWL_THREADS, CRAWL_DELAY_MS, CRAWL_MAX_PER_HOST, CRAWL_FETCHER)
              ingest-files [limit]         Tika bóc PDF/DOC từ bảng files → documents (mặc định 200)
              process-data [osUrl] [batch]  chạy pipeline cho dữ liệu pending (retry/manual)
              process-data --all [osUrl] [batch] chạy lại pipeline cho toàn bộ dữ liệu trong DB
              index  [maxFiles]            đánh chỉ mục Lucene (0=chỉ HTML)
              search <từ khóa...>          tìm kiếm ở dòng lệnh
              serve  [port]                mở web UI Lucene cũ (mặc định 8080)
              serve-api [port] [osUrl] [index]  Query Service Javalin (S1.1, mặc định 7070)
              schedule [phút] [maxPages]   định kỳ: crawl(seeds)→ingest-files→migrate OS (OPENSEARCH_URL)
              migrate [osUrl] [batch]      di trú SQLite → OpenSearch (+Postgres); --no-pg bỏ Postgres; --embed sinh vector (EMBED_URL)
              pagerank [osUrl]             tính PageRank + anchor text → cập nhật pagerank/anchor vào index (S3.1)
              dedupe [osUrl]               phát hiện near-duplicate (MinHash/LSH) → ghi dup_group (S3.2)
              classify [osUrl]             phân lớp Naïve Bayes → ghi category + báo cáo P/R/F1 (S3.4)
              eval-run [osUrl] [index] [k] chạy bộ đánh giá 3 ranker BM25/VSM/LM (S1.7)
              import-data                  nhập data/raw-documents.json vào SQLite
              export-data                  xuat 4 file JSON ra thu muc data/
              generate-intro               sinh introduction va back-links tu outlinks
              bootstrap-and-serve [port]   bootstrap idempotent roi mo Query Service
            """);
    }
}
