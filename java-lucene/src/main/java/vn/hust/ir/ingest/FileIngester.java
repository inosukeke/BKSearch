package vn.hust.ir.ingest;

import vn.hust.ir.extract.TikaExtractor;
import vn.hust.ir.store.Db;
import vn.hust.ir.store.Document;

import java.net.URI;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

/**
 * Bóc text từ bảng {@code files} bằng Tika rồi upsert vào {@code documents}
 * (để {@code migrate} đưa vào OpenSearch — đúng yêu cầu đề Tika).
 */
public class FileIngester {

    public record Summary(int seen, int inserted, int updated, int unchanged, int skipped) {}

    private final TikaExtractor tika = new TikaExtractor();

    /**
     * @param limit số file tối đa (≤0 = tất cả trong bảng files)
     */
    public Summary ingest(Db db, int limit) throws Exception {
        List<String[]> files = db.someFiles(limit <= 0 ? 0 : limit);
        int inserted = 0, updated = 0, unchanged = 0, skipped = 0;
        System.out.println("Tika ingest-files: " + files.size() + " URL từ bảng files...");
        for (String[] f : files) {
            String fileUrl = f[0];
            String fileType = f[1] != null ? f[1] : "bin";
            String subdomain = f[3];
            if (subdomain == null || subdomain.isBlank()) subdomain = hostOf(fileUrl);

            String text = tika.extractFromUrl(fileUrl);
            if (text == null || text.isBlank()) {
                skipped++;
                continue;
            }
            String title = fileName(fileUrl);
            Document d = new Document(
                    fileUrl, title, text, sha256(text),
                    fileType, subdomain, null, Instant.now().toString());
            switch (db.upsertDocument(d)) {
                case "new" -> inserted++;
                case "updated" -> updated++;
                default -> unchanged++;
            }
        }
        System.out.printf(
                "Tika xong: seen=%d | mới=%d cập_nhật=%d không_đổi=%d bỏ_qua=%d%n",
                files.size(), inserted, updated, unchanged, skipped);
        return new Summary(files.size(), inserted, updated, unchanged, skipped);
    }

    private static String fileName(String url) {
        try {
            String path = URI.create(url).getPath();
            if (path == null || path.isBlank()) return url;
            int i = path.lastIndexOf('/');
            return i >= 0 && i < path.length() - 1 ? path.substring(i + 1) : path;
        } catch (Exception e) {
            return url;
        }
    }

    private static String hostOf(String url) {
        try {
            String h = URI.create(url).getHost();
            return h != null ? h : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static String sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return "";
        }
    }
}
