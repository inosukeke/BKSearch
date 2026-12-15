package vn.hust.ir.dataio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import vn.hust.ir.ingest.RawDocument;
import vn.hust.ir.store.Db;
import vn.hust.ir.store.Document;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

public class DataCatalogService {
    private final ObjectMapper mapper = new ObjectMapper();

    public record ImportSummary(int seen, int inserted, int updated, int unchanged, int links) {}
    public record CatalogStats(boolean websites, boolean pages, boolean raw, boolean processed,
                               long totalBytes, int documentCount) {}

    public void exportAll(Db db, Path dataDir) throws Exception {
        exportRawAndCatalog(db, dataDir);
        exportProcessed(db, dataDir);
    }

    public void exportRawAndCatalog(Db db, Path dataDir) throws Exception {
        dataDir = DataPaths.resolve(dataDir);
        Files.createDirectories(dataDir);
        List<String[]> links = db.allLinks();
        List<Document> allDocs = db.allDocuments();

        // Gom out-links theo src_url MỘT LẦN để tránh vòng lặp O(docs × links)
        // (trước đây mỗi document duyệt lại toàn bộ danh sách link).
        Map<String, List<String[]>> outBySrc = new LinkedHashMap<>();
        for (String[] edge : links) {
            outBySrc.computeIfAbsent(edge[0], k -> new ArrayList<>()).add(edge);
        }

        ArrayNode raw = mapper.createArrayNode();
        for (Document d : allDocs) {
            ObjectNode item = raw.addObject();
            item.put("url", d.url);
            item.put("format", d.docType == null ? "html" : d.docType);
            item.put("title", d.title == null ? "" : d.title);
            item.put("content", d.content == null ? "" : d.content);
            item.put("subdomain", d.subdomain == null ? "" : d.subdomain);
            item.put("published_at", d.publishedAt);
            item.put("crawled_at", d.crawledAt);
            ArrayNode out = item.putArray("out_links");
            for (String[] edge : outBySrc.getOrDefault(d.url, List.of())) {
                ObjectNode link = out.addObject();
                link.put("dest", edge[1]);
                link.put("anchor", edge[2]);
            }
        }
        writeJson(dataDir.resolve("raw-documents.json"), raw);

        Map<String, List<Document>> bySubdomain = new LinkedHashMap<>();
        for (Document d : allDocs) {
            bySubdomain.computeIfAbsent(d.subdomain == null || d.subdomain.isBlank() ? "unknown" : d.subdomain,
                    k -> new ArrayList<>()).add(d);
        }
        ArrayNode websites = mapper.createArrayNode();
        for (var entry : bySubdomain.entrySet()) {
            ObjectNode w = websites.addObject();
            w.put("domain", entry.getKey());
            w.put("document_count", entry.getValue().size());
            w.put("page_count", entry.getValue().size());
            w.put("last_crawled_at", entry.getValue().stream()
                    .map(d -> d.crawledAt)
                    .filter(Objects::nonNull)
                    .max(Comparator.naturalOrder()).orElse(""));
        }
        writeJson(dataDir.resolve("websites.json"), websites);

        ArrayNode pages = mapper.createArrayNode();
        for (Db.DocumentStatus ds : db.allDocumentsWithStatus()) {
            Document d = ds.document();
            ObjectNode p = pages.addObject();
            p.put("url", d.url);
            p.put("format", d.docType == null ? "html" : d.docType);
            p.put("subdomain", d.subdomain == null ? "" : d.subdomain);
            p.put("title", d.title == null ? "" : d.title);
            p.put("status", ds.status() == null ? "" : ds.status());
            p.put("crawled_at", d.crawledAt);
            p.put("updated_at", ds.updatedAt());
        }
        writeJson(dataDir.resolve("pages.json"), pages);
    }

    public void exportProcessed(Db db, Path dataDir) throws Exception {
        dataDir = DataPaths.resolve(dataDir);
        Files.createDirectories(dataDir);

        // Dựng out/back-links từ MỘT truy vấn allLinks() thay vì 2×N truy vấn
        // outLinksOf()/backLinksOf() trong vòng lặp (N+1 query).
        Map<String, LinkedHashSet<String>> outBySrc = new LinkedHashMap<>();
        Map<String, LinkedHashSet<String>> backByDst = new LinkedHashMap<>();
        for (String[] edge : db.allLinks()) {
            outBySrc.computeIfAbsent(edge[0], k -> new LinkedHashSet<>()).add(edge[1]);
            backByDst.computeIfAbsent(edge[1], k -> new LinkedHashSet<>()).add(edge[0]);
        }

        ArrayNode processed = mapper.createArrayNode();
        for (Document d : db.allDocuments()) {
            ObjectNode item = processed.addObject();
            item.put("url", d.url);
            item.put("format", d.docType == null ? "html" : d.docType);
            item.put("title", d.title == null ? "" : d.title);
            item.put("content", d.content == null ? "" : d.content);
            item.put("introduction", d.introduction == null ? "" : d.introduction);
            ArrayNode out = item.putArray("out-links");
            for (String u : outBySrc.getOrDefault(d.url, new LinkedHashSet<>())) out.add(u);
            ArrayNode backs = item.putArray("back-links");
            for (String u : backByDst.getOrDefault(d.url, new LinkedHashSet<>())) backs.add(u);
        }
        writeJson(dataDir.resolve("processed-documents.json"), processed);
    }

    public ImportSummary importRaw(Db db, Path dataDir) throws Exception {
        dataDir = DataPaths.resolve(dataDir);
        Path file = dataDir.resolve("raw-documents.json");
        if (!Files.isRegularFile(file)) throw new IllegalArgumentException("Không thấy " + file);
        JsonNode root = mapper.readTree(file.toFile());
        if (!root.isArray()) throw new IllegalArgumentException("raw-documents.json phải là một JSON array");

        int seen = 0, inserted = 0, updated = 0, unchanged = 0, links = 0;
        db.beginBatch();
        try {
            for (JsonNode n : root) {
                seen++;
                RawDocument raw = new RawDocument(
                        n.path("url").asText(""),
                        n.path("title").asText(""),
                        n.path("content").asText(n.path("body").asText("")),
                        n.path("format").asText(n.path("docType").asText("html")),
                        n.path("subdomain").asText(""),
                        n.path("published_at").isMissingNode() ? null : n.path("published_at").asText(null));
                String status = db.upsertRawDocument(raw);
                if ("new".equals(status)) inserted++;
                else if ("updated".equals(status)) updated++;
                else unchanged++;

                JsonNode outLinks = n.path("out_links");
                if (outLinks.isArray()) {
                    for (JsonNode edge : outLinks) {
                        if (db.insertLink(raw.url(), edge.path("dest").asText(""),
                                edge.path("anchor").asText(""))) links++;
                    }
                }
            }
            db.commitBatch();
        } catch (Exception e) {
            db.rollbackBatch();
            throw e;
        }
        return new ImportSummary(seen, inserted, updated, unchanged, links);
    }

    public CatalogStats stats(Path dataDir) throws Exception {
        dataDir = DataPaths.resolve(dataDir);
        Path websites = dataDir.resolve("websites.json");
        Path pages = dataDir.resolve("pages.json");
        Path raw = dataDir.resolve("raw-documents.json");
        Path processed = dataDir.resolve("processed-documents.json");
        long bytes = sumBytes(websites, pages, raw, processed);
        int count = 0;
        if (Files.isRegularFile(raw)) {
            JsonNode root = mapper.readTree(raw.toFile());
            if (root.isArray()) count = root.size();
        }
        return new CatalogStats(Files.isRegularFile(websites), Files.isRegularFile(pages),
                Files.isRegularFile(raw), Files.isRegularFile(processed), bytes, count);
    }

    private long sumBytes(Path... files) throws Exception {
        long sum = 0;
        for (Path p : files) if (Files.isRegularFile(p)) sum += Files.size(p);
        return sum;
    }

    private void writeJson(Path file, JsonNode value) throws Exception {
        Files.writeString(file, mapper.writerWithDefaultPrettyPrinter()
                .writeValueAsString(value), StandardCharsets.UTF_8);
    }
}
