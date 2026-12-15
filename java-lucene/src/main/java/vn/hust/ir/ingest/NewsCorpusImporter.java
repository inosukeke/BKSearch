package vn.hust.ir.ingest;

import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.hust.ir.store.Db;
import vn.hust.ir.store.Document;
import vn.hust.ir.ingest.RawDocument;

/**
 * Nhập bộ tin tức đã bóc sẵn (hust-news-v1) vào SQLite.
 *
 * File là một mảng JSON {@code [{url, title, content, olinks:[{atext, dest, etext}]}]},
 * hoặc một zip chứa đúng file JSON đó. Không crawl lại trang.
 */
public class NewsCorpusImporter {

    private static final Pattern PUBLISHED = Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:[+-]\\d{2}:\\d{2}|Z)?");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** seen = số object đọc được; skipped = thiếu url. */
    public record Summary(int seen, int inserted, int updated, int unchanged, int skipped, int links) {}

    public Summary importCorpus(Path path, Db db) throws Exception {
        if (!Files.isRegularFile(path)) {
            throw new IllegalArgumentException("Không thấy file: " + path.toAbsolutePath());
        }
        db.beginBatch();
        try {
            Summary sum;
            if (path.getFileName().toString().toLowerCase().endsWith(".zip")) {
                try (ZipFile zip = new ZipFile(path.toFile())) {
                    ZipEntry entry = jsonEntry(zip);
                    try (InputStream in = zip.getInputStream(entry)) {
                        sum = readArray(in, db);
                    }
                }
            } else {
                try (InputStream in = Files.newInputStream(path)) {
                    sum = readArray(in, db);
                }
            }
            db.commitBatch();
            return sum;
        } catch (Exception e) {
            try { db.rollbackBatch(); } catch (Exception ignore) {}
            throw e;
        }
    }

    private static ZipEntry jsonEntry(ZipFile zip) {
        ZipEntry chosen = null;
        var entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry e = entries.nextElement();
            if (e.isDirectory()) continue;
            String name = e.getName().toLowerCase();
            if (!name.endsWith(".json")) continue;
            if (name.endsWith("all_extracted_results.json")) return e;
            if (chosen == null || e.getSize() > chosen.getSize()) chosen = e;
        }
        if (chosen == null) {
            throw new IllegalArgumentException("Zip không chứa file JSON bài viết.");
        }
        return chosen;
    }

    private Summary readArray(InputStream in, Db db) throws Exception {
        int seen = 0, inserted = 0, updated = 0, unchanged = 0, skipped = 0, links = 0;
        String now = Instant.now().toString();
        try (JsonParser parser = MAPPER.getFactory().createParser(in)) {
            if (parser.nextToken() != JsonToken.START_ARRAY) {
                throw new IllegalArgumentException("File JSON phải là một mảng bài viết.");
            }
            while (parser.nextToken() == JsonToken.START_OBJECT) {
                JsonNode node = MAPPER.readTree(parser);
                seen++;
                String url = text(node, "url");
                if (url.isBlank()) { skipped++; continue; }
                String title = text(node, "title");
                String content = text(node, "content");
                RawDocument raw = new RawDocument(
                        url, title, content, "html", hostOf(url), publishedAt(content));
                switch (db.upsertRawDocument(raw)) {
                    case "new" -> inserted++;
                    case "updated" -> updated++;
                    default -> unchanged++;
                }
                JsonNode olinks = node.get("olinks");
                if (olinks != null && olinks.isArray()) {
                    for (JsonNode link : olinks) {
                        String dest = text(link, "dest");
                        if (!inHust(dest)) continue;
                        String anchor = text(link, "atext");
                        if (anchor.isBlank()) anchor = text(link, "etext");
                        if (anchor.length() > 300) anchor = anchor.substring(0, 300);
                        if (db.insertLink(url, dest, anchor)) links++;
                    }
                }
            }
        }
        return new Summary(seen, inserted, updated, unchanged, skipped, links);
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? "" : v.asText("").trim();
    }

    static String hostOf(String url) {
        try {
            String host = URI.create(url).getHost();
            return host == null ? "" : host.toLowerCase();
        } catch (Exception e) {
            return "";
        }
    }

    /** Chỉ giữ liên kết trong miền hust.edu.vn (cùng phạm vi crawler). */
    static boolean inHust(String url) {
        String host = hostOf(url);
        return host.equals("hust.edu.vn") || host.endsWith(".hust.edu.vn");
    }

    private static String publishedAt(String content) {
        if (content == null || content.isBlank()) return null;
        String head = content.length() > 400 ? content.substring(0, 400) : content;
        Matcher m = PUBLISHED.matcher(head);
        return m.find() ? m.group() : null;
    }

    private static String sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(md.digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return "";
        }
    }
}
