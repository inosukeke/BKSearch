package vn.hust.ir.store;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Lưu trữ metadata bằng SQLite (cùng schema với bản Python để dễ so sánh).
 * Hai bảng: documents (bài viết) và files (URL tài liệu PDF/DOC...).
 */
public class Db implements AutoCloseable {

    private final Connection conn;

    public Db(String dbPath) throws SQLException {
        this.conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
        applyPragmas();
        initSchema();
    }

    /**
     * Bật WAL + busy_timeout: cần thiết từ khi Query Service mở nhiều kết nối SQLite
     * (mỗi request /api/services/* mở một Db riêng) song song với các job ghi.
     * WAL cho phép đọc trong khi đang ghi; busy_timeout tránh ném SQLITE_BUSY tức thì.
     */
    private void applyPragmas() throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA busy_timeout=5000");
            st.execute("PRAGMA synchronous=NORMAL");
        }
    }

    private void initSchema() throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("""
                CREATE TABLE IF NOT EXISTS documents (
                    id           INTEGER PRIMARY KEY AUTOINCREMENT,
                    url          TEXT UNIQUE,
                    title        TEXT,
                    content      TEXT,
                    content_hash TEXT,
                    doc_type     TEXT,
                    subdomain    TEXT,
                    published_at TEXT,
                    crawled_at   TEXT,
                    updated_at   TEXT,
                    status       TEXT,
                    introduction TEXT
                )""");
            addColumnIfMissing("documents", "introduction", "TEXT");
            st.execute("""
                CREATE TABLE IF NOT EXISTS system_state (
                    key        TEXT PRIMARY KEY,
                    value      TEXT,
                    updated_at TEXT
                )""");
            st.execute("""
                CREATE TABLE IF NOT EXISTS files (
                    id            INTEGER PRIMARY KEY AUTOINCREMENT,
                    file_url      TEXT UNIQUE,
                    file_type     TEXT,
                    page_url      TEXT,
                    subdomain     TEXT,
                    discovered_at TEXT
                )""");
            // Đồ thị liên kết trang→trang (S3.1 PageRank + anchor text). Một hàng/cạnh;
            // (src_url,dst_url,anchor) UNIQUE để crawl lại không nhân đôi cạnh cùng anchor.
            st.execute("""
                CREATE TABLE IF NOT EXISTS links (
                    id       INTEGER PRIMARY KEY AUTOINCREMENT,
                    src_url  TEXT NOT NULL,
                    dst_url  TEXT NOT NULL,
                    anchor   TEXT,
                    UNIQUE(src_url, dst_url, anchor)
                )""");
            st.execute("CREATE INDEX IF NOT EXISTS idx_links_src ON links(src_url)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_links_dst ON links(dst_url)");
        }
    }

    private void addColumnIfMissing(String table, String column, String type) throws SQLException {
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("PRAGMA table_info(" + table + ")")) {
                while (rs.next()) if (column.equalsIgnoreCase(rs.getString("name"))) return;
            }
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
            }
    }

    /**
     * Chèn hoặc cập nhật một bài viết, trả về trạng thái: "new" | "updated" | "unchanged".
     * Đây là cơ chế phát hiện nội dung mới (so sánh content_hash).
     */
    public String upsertDocument(Document d) throws SQLException {
        String now = Instant.now().toString();
        String oldHash = null;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT content_hash FROM documents WHERE url = ?")) {
            ps.setString(1, d.url);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) oldHash = rs.getString(1);
            }
        }

        if (oldHash == null) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO documents (url,title,content,content_hash,doc_type,"
                    + "subdomain,published_at,crawled_at,updated_at,status) "
                    + "VALUES (?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, d.url);
                ps.setString(2, d.title);
                ps.setString(3, d.content);
                ps.setString(4, d.contentHash);
                ps.setString(5, d.docType);
                ps.setString(6, d.subdomain);
                ps.setString(7, d.publishedAt);
                ps.setString(8, d.crawledAt != null ? d.crawledAt : now);
                ps.setString(9, now);
                ps.setString(10, "new");
                ps.executeUpdate();
            }
            return "new";
        } else if (!oldHash.equals(d.contentHash)) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE documents SET title=?, content=?, content_hash=?, "
                    + "updated_at=?, status=? WHERE url=?")) {
                ps.setString(1, d.title);
                ps.setString(2, d.content);
                ps.setString(3, d.contentHash);
                ps.setString(4, now);
                ps.setString(5, "updated");
                ps.setString(6, d.url);
                ps.executeUpdate();
            }
            return "updated";
        } else {
            return "unchanged";
        }
    }

    /** Lấy tài liệu mới/cập nhật cần đi qua pipeline xử lý và lập chỉ mục. */
    public java.util.List<Document> pendingDocuments() throws SQLException {
        java.util.List<Document> out = new java.util.ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                 "SELECT url,title,content,content_hash,doc_type,subdomain,"
                 + "published_at,crawled_at,introduction FROM documents "
                 + "WHERE status IN ('new','updated') OR status IS NULL")) {
            while (rs.next()) {
                Document d = new Document(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6),
                        rs.getString(7), rs.getString(8));
                d.introduction = rs.getString(9);
                out.add(d);
            }
        }
        return out;
    }

    /** Nạp một tài liệu đã chuẩn hóa title/body từ bất kỳ nguồn nào. */
    public String upsertRawDocument(vn.hust.ir.ingest.RawDocument raw) throws SQLException {
        if (raw.url() == null || raw.url().isBlank()) {
            throw new IllegalArgumentException("Raw document bắt buộc có url.");
        }
        return upsertDocument(raw.toDocument(Instant.now().toString()));
    }

    /** Đánh dấu pipeline đã xử lý tất cả tài liệu trong batch thành công. */
    public void markDocumentsIndexed(java.util.List<Document> documents) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE documents SET status='indexed', updated_at=? WHERE url=?")) {
            String now = Instant.now().toString();
            for (Document d : documents) {
                ps.setString(1, now);
                ps.setString(2, d.url);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** Lưu URL một tài liệu (không tải file). Bỏ qua nếu URL đã có. */
    public boolean insertFile(String fileUrl, String fileType, String pageUrl, String subdomain)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO files (file_url,file_type,page_url,subdomain,discovered_at) "
                + "VALUES (?,?,?,?,?)")) {
            ps.setString(1, fileUrl);
            ps.setString(2, fileType);
            ps.setString(3, pageUrl);
            ps.setString(4, subdomain);
            ps.setString(5, Instant.now().toString());
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Lưu một cạnh liên kết trang→trang kèm anchor (S3.1). Bỏ qua self-loop và URL rỗng.
     * Trùng (src,dst,anchor) → bỏ qua (INSERT OR IGNORE).
     * @return true nếu chèn mới.
     */
    public boolean insertLink(String srcUrl, String dstUrl, String anchor) throws SQLException {
        if (srcUrl == null || dstUrl == null || srcUrl.isBlank() || dstUrl.isBlank()) return false;
        if (srcUrl.equals(dstUrl)) return false;   // self-loop không đóng góp PageRank
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO links (src_url,dst_url,anchor) VALUES (?,?,?)")) {
            ps.setString(1, srcUrl);
            ps.setString(2, dstUrl);
            ps.setString(3, anchor == null ? "" : anchor.trim());
            return ps.executeUpdate() > 0;
        }
    }

    /** Lấy toàn bộ cạnh liên kết {@code [src_url, dst_url, anchor]} để dựng đồ thị PageRank. */
    public java.util.List<String[]> allLinks() throws SQLException {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT src_url,dst_url,anchor FROM links")) {
            while (rs.next()) {
                out.add(new String[]{rs.getString(1), rs.getString(2), rs.getString(3)});
            }
        }
        return out;
    }

    public int countLinks() throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM links")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    /** Lấy toàn bộ bài viết để đánh chỉ mục. */
    public java.util.List<Document> allDocuments() throws SQLException {
        java.util.List<Document> out = new java.util.ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                 "SELECT url,title,content,content_hash,doc_type,subdomain,"
                 + "published_at,crawled_at,introduction FROM documents")) {
            while (rs.next()) {
                Document d = new Document(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6),
                        rs.getString(7), rs.getString(8));
                d.introduction = rs.getString(9);
                out.add(d);
            }
        }
        return out;
    }

    /** Lấy tối đa `limit` URL tài liệu để Tika bóc tách (0 = không giới hạn). */
    public java.util.List<String[]> someFiles(int limit) throws SQLException {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        String sql = "SELECT file_url,file_type,page_url,subdomain FROM files"
                + (limit > 0 ? " LIMIT " + limit : "");
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                out.add(new String[]{rs.getString(1), rs.getString(2),
                        rs.getString(3), rs.getString(4)});
            }
        }
        return out;
    }

    public int countDocuments() throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM documents")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    public int countPending() throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(*) FROM documents WHERE status IN ('new','updated') OR status IS NULL")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    public int countFiles() throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM files")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    public String getState(String key) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT value FROM system_state WHERE key=?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    public void setState(String key, String value) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO system_state (key,value,updated_at) VALUES (?,?,?) "
                + "ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at")) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.setString(3, Instant.now().toString());
            ps.executeUpdate();
        }
    }

    public Document findDocumentByUrl(String url) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT url,title,content,content_hash,doc_type,subdomain,"
                + "published_at,crawled_at,introduction FROM documents WHERE url=?")) {
            ps.setString(1, url);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                Document d = new Document(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6),
                        rs.getString(7), rs.getString(8));
                d.introduction = rs.getString(9);
                return d;
            }
        }
    }

    public void updateIntroduction(String url, String introduction) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE documents SET introduction=? WHERE url=?")) {
            ps.setString(1, introduction == null ? "" : introduction);
            ps.setString(2, url);
            ps.executeUpdate();
        }
    }

    public boolean insertDiscoveredIfMissing(Document d) throws SQLException {
        if (d == null || d.url == null || d.url.isBlank()) return false;
        if (findDocumentByUrl(d.url) != null) return false;
        String now = Instant.now().toString();
        String hash = d.contentHash;
        if (hash == null || hash.isBlank()) {
            hash = vn.hust.ir.ingest.RawDocument.sha256(
                    d.url + "\n" + (d.introduction == null ? "" : d.introduction));
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO documents (url,title,content,content_hash,doc_type,subdomain,"
                + "published_at,crawled_at,updated_at,status,introduction) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, d.url);
            ps.setString(2, d.title == null ? "" : d.title);
            ps.setString(3, d.content == null ? "" : d.content);
            ps.setString(4, hash);
            ps.setString(5, d.docType == null ? "html" : d.docType);
            ps.setString(6, d.subdomain);
            ps.setString(7, d.publishedAt);
            ps.setString(8, d.crawledAt != null ? d.crawledAt : now);
            ps.setString(9, now);
            ps.setString(10, "new");
            ps.setString(11, d.introduction == null ? "" : d.introduction);
            return ps.executeUpdate() > 0;
        }
    }

    public record DocumentStatus(Document document, String status, String updatedAt) {}

    public java.util.List<DocumentStatus> allDocumentsWithStatus() throws SQLException {
        java.util.List<DocumentStatus> out = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                 "SELECT url,title,content,content_hash,doc_type,subdomain,"
                 + "published_at,crawled_at,introduction,status,updated_at FROM documents")) {
            while (rs.next()) {
                Document d = new Document(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6),
                        rs.getString(7), rs.getString(8));
                d.introduction = rs.getString(9);
                out.add(new DocumentStatus(d, rs.getString(10), rs.getString(11)));
            }
        }
        return out;
    }

    /** Như {@link #allLinks()} nhưng giữ thứ tự chèn (ORDER BY id) để introduction sinh ra ổn định. */
    public java.util.List<String[]> allLinksWithOrder() throws SQLException {
        java.util.List<String[]> out = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT src_url,dst_url,anchor FROM links ORDER BY id")) {
            while (rs.next()) {
                out.add(new String[]{rs.getString(1), rs.getString(2), rs.getString(3)});
            }
        }
        return out;
    }

    public java.util.List<String> outLinksOf(String url) throws SQLException {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT DISTINCT dst_url FROM links WHERE src_url=? ORDER BY id")) {
            ps.setString(1, url);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(rs.getString(1));
            }
        }
        return new ArrayList<>(out);
    }

    public java.util.List<String> backLinksOf(String url) throws SQLException {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT DISTINCT src_url FROM links WHERE dst_url=? ORDER BY id")) {
            ps.setString(1, url);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(rs.getString(1));
            }
        }
        return new ArrayList<>(out);
    }

    /** In thống kê subdomain (top N) — phục vụ lab đếm miền con / kiểm tra crawl. */
    public void printSubdomainStats(int topN) throws SQLException {
        int distinct = 0;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(DISTINCT subdomain) FROM documents WHERE subdomain IS NOT NULL AND subdomain <> ''")) {
            if (rs.next()) distinct = rs.getInt(1);
        }
        System.out.println("Subdomain distinct = " + distinct);
        String sql = "SELECT subdomain, COUNT(*) AS c FROM documents "
                + "WHERE subdomain IS NOT NULL AND subdomain <> '' "
                + "GROUP BY subdomain ORDER BY c DESC LIMIT " + Math.max(1, topN);
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                System.out.printf("  %6d  %s%n", rs.getInt(2), rs.getString(1));
            }
        }
    }

    /** Gom nhiều lần ghi (nhập corpus) vào một transaction. */
    public void beginBatch() throws SQLException {
        conn.setAutoCommit(false);
    }

    public void commitBatch() throws SQLException {
        conn.commit();
        conn.setAutoCommit(true);
    }

    public void rollbackBatch() throws SQLException {
        conn.rollback();
        conn.setAutoCommit(true);
    }

    @Override
    public void close() throws SQLException {
        conn.close();
    }
}
