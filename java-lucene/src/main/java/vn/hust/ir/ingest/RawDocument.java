package vn.hust.ir.ingest;

import vn.hust.ir.store.Document;

import java.security.MessageDigest;
import java.time.Instant;

/**
 * Cấu trúc đầu vào thống nhất cho mọi nguồn dữ liệu.
 * Crawl và JSON chỉ cần chuyển dữ liệu thành title/body; pipeline sau đó xử lý
 * phân loại, tách từ, embedding, đánh chỉ mục và các tín hiệu enrichment.
 */
public record RawDocument(
        String url,
        String title,
        String body,
        String docType,
        String subdomain,
        String publishedAt) {

    public RawDocument {
        title = title == null ? "" : title.trim();
        body = body == null ? "" : body.trim();
        docType = docType == null || docType.isBlank() ? "html" : docType.trim();
        subdomain = subdomain == null ? "" : subdomain.trim();
    }

    public Document toDocument(String crawledAt) {
        return new Document(
                url, title, body, fingerprint(),
                docType, subdomain, publishedAt,
                crawledAt == null ? Instant.now().toString() : crawledAt);
    }

    private String fingerprint() {
        String value = title + "\n" + body + "\n" + docType + "\n"
                + subdomain + "\n" + (publishedAt == null ? "" : publishedAt);
        return sha256(value);
    }

    public static String sha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((text == null ? "" : text).getBytes(
                    java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
