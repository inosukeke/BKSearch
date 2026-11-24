package vn.hust.ir.ingest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import vn.hust.ir.store.Db;
import vn.hust.ir.store.Document;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class NewsCorpusImporterTest {

    private static final String JSON = """
            [
              {
                "url": "https://hust.edu.vn/vi/news/a.html",
                "title": "Thông báo tuyển sinh",
                "content": "Tuyển sinh đại học 2024-10-03T10:04:05+07:00 nội dung bài",
                "olinks": [
                  {"atext": "Đào tạo", "dest": "https://hust.edu.vn/vi/dao-tao/", "etext": ""},
                  {"atext": "ngoài", "dest": "https://example.com/x", "etext": ""},
                  {"atext": "", "dest": "https://hust.edu.vn/vi/news/a.html", "etext": "tự"}
                ]
              },
              {"url": "", "title": "bỏ", "content": "không có url"},
              {"url": "https://ctt.hust.edu.vn/b", "title": "Bài hai", "content": "nội dung hai"}
            ]
            """;

    @TempDir
    Path tmp;

    @Test
    void importsJsonAndKeepsOnlyHustLinks() throws Exception {
        Path json = tmp.resolve("news.json");
        Files.writeString(json, JSON, StandardCharsets.UTF_8);
        try (Db db = new Db(tmp.resolve("t.db").toString())) {
            var sum = new NewsCorpusImporter().importCorpus(json, db);
            assertEquals(3, sum.seen());
            assertEquals(2, sum.inserted());
            assertEquals(1, sum.skipped());
            assertEquals(1, sum.links(), "bỏ link ngoài miền và self-loop");
            assertEquals(2, db.countDocuments());
            assertEquals(1, db.countLinks());

            Document a = db.allDocuments().stream()
                    .filter(d -> d.url.endsWith("/a.html")).findFirst().orElseThrow();
            assertEquals("Thông báo tuyển sinh", a.title);
            assertEquals("html", a.docType);
            assertEquals("hust.edu.vn", a.subdomain);
            assertEquals("2024-10-03T10:04:05+07:00", a.publishedAt);
            assertEquals("ctt.hust.edu.vn", db.allDocuments().stream()
                    .filter(d -> d.url.contains("/b")).findFirst().orElseThrow().subdomain);
        }
    }

    @Test
    void importsTheJsonInsideAZip() throws Exception {
        Path zip = tmp.resolve("hust-news-v1.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("all_extracted_results.json"));
            out.write(JSON.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        try (Db db = new Db(":memory:")) {
            var sum = new NewsCorpusImporter().importCorpus(zip, db);
            assertEquals(2, sum.inserted());
            assertEquals(2, db.countDocuments());
        }
    }

    @Test
    void secondImportIsUnchanged() throws Exception {
        Path json = tmp.resolve("news.json");
        Files.writeString(json, JSON, StandardCharsets.UTF_8);
        try (Db db = new Db(":memory:")) {
            new NewsCorpusImporter().importCorpus(json, db);
            var again = new NewsCorpusImporter().importCorpus(json, db);
            assertEquals(0, again.inserted());
            assertEquals(2, again.unchanged());
            assertEquals(2, db.countDocuments());
        }
    }
}
