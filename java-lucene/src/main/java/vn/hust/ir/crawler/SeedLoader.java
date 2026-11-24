package vn.hust.ir.crawler;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Đọc danh sách seed URL cho crawler (file text, một URL/dòng).
 * Env {@code CRAWL_SEEDS} ghi đè đường dẫn; mặc định {@code data/seeds.txt}.
 */
public final class SeedLoader {

    public static final String DEFAULT_PATH = "data/seeds.txt";
    public static final String FALLBACK = "https://hust.edu.vn/";
    private static final String DOMAIN = "hust.edu.vn";

    private SeedLoader() {}

    /** Đường dẫn file seed: env CRAWL_SEEDS hoặc {@link #DEFAULT_PATH}. */
    public static Path seedsPath() {
        String env = System.getenv("CRAWL_SEEDS");
        if (env != null && !env.isBlank()) return Path.of(env.trim());
        return Path.of(DEFAULT_PATH);
    }

    /**
     * Đọc seeds trong phạm vi {@code *.hust.edu.vn}. Nếu file thiếu/rỗng →
     * một seed fallback portal.
     */
    public static List<String> load() {
        return load(seedsPath());
    }

    public static List<String> load(Path path) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (path != null && Files.isRegularFile(path)) {
            try {
                for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                    String s = line.trim();
                    if (s.isEmpty() || s.startsWith("#")) continue;
                    if (inScope(s)) out.add(s.split("#")[0].trim());
                }
            } catch (IOException e) {
                System.err.println("[seeds] Không đọc được " + path + ": " + e.getMessage());
            }
        }
        if (out.isEmpty()) {
            System.err.println("[seeds] Không có seed hợp lệ — dùng " + FALLBACK);
            out.add(FALLBACK);
        } else {
            System.out.println("[seeds] " + out.size() + " URL từ " + path.toAbsolutePath());
        }
        return new ArrayList<>(out);
    }

    static boolean inScope(String url) {
        try {
            if (url == null || !url.startsWith("http")) return false;
            String host = URI.create(url).getHost();
            return host != null && (host.equals(DOMAIN) || host.endsWith("." + DOMAIN));
        } catch (Exception e) {
            return false;
        }
    }
}
