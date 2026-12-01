package vn.hust.ir.ingest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import vn.hust.ir.store.Db;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class UnifiedDocumentPipelineTest {

    @TempDir
    Path tmp;

    @Test
    void everyRawSourceUsesPendingThenIndexedState() throws Exception {
        try (Db db = new Db(tmp.resolve("pipeline.db").toString())) {
            RawDocument html = new RawDocument(
                    "https://hust.edu.vn/a", "Trang A", "Nội dung HTML",
                    "html", "hust.edu.vn", null);
            RawDocument pdf = new RawDocument(
                    "https://hust.edu.vn/file.pdf", "file.pdf", "Nội dung PDF",
                    "pdf", "hust.edu.vn", null);

            assertEquals("new", db.upsertRawDocument(html));
            assertEquals("new", db.upsertRawDocument(pdf));
            assertEquals(2, db.pendingDocuments().size());

            db.markDocumentsIndexed(db.pendingDocuments());
            assertEquals(0, db.pendingDocuments().size());
            assertEquals(2, db.countDocuments());
        }
    }

    @Test
    void updatedRawDocumentReturnsToPending() throws Exception {
        try (Db db = new Db(tmp.resolve("updated.db").toString())) {
            RawDocument first = new RawDocument(
                    "https://ctt.hust.edu.vn/a", "A", "Phiên bản một",
                    "html", "ctt.hust.edu.vn", null);
            assertEquals("new", db.upsertRawDocument(first));

            db.markDocumentsIndexed(db.pendingDocuments());
            RawDocument changed = new RawDocument(
                    "https://ctt.hust.edu.vn/a", "A đã sửa", "Phiên bản hai",
                    "html", "ctt.hust.edu.vn", null);
            assertEquals("updated", db.upsertRawDocument(changed));
            assertEquals(1, db.pendingDocuments().size());
        }
    }

    @Test
    void rawDocumentNormalizesEmptyMetadata() {
        RawDocument raw = new RawDocument(
                "https://hust.edu.vn/a", "  Tiêu đề  ", "  Nội dung  ",
                null, null, null);

        assertEquals("Tiêu đề", raw.title());
        assertEquals("Nội dung", raw.body());
        assertEquals("html", raw.docType());
        assertEquals("", raw.subdomain());
    }

    @Test
    void allModeIncludesIndexedDocuments() throws Exception {
        try (Db db = new Db(tmp.resolve("all.db").toString())) {
            db.upsertRawDocument(new RawDocument(
                    "https://hust.edu.vn/a", "A", "Nội dung",
                    "html", "hust.edu.vn", null));
            db.markDocumentsIndexed(db.pendingDocuments());
            assertEquals(0, db.pendingDocuments().size());
            assertEquals(1, db.allDocuments().size());
        }
    }
}
