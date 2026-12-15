package vn.hust.ir.description;

import java.util.Locale;
import java.util.Set;

public final class AnchorFilter {
    private static final Set<String> STOP_ANCHORS = Set.of(
            "xem thêm", "chi tiết", "tại đây", "đọc tiếp", "click here",
            "read more", "more", "link", "nguồn", "download", "tải về");

    private AnchorFilter() {}

    public static String clean(String anchor) {
        if (anchor == null) return "";
        String s = anchor.trim().replaceAll("\\s+", " ")
                .replaceAll("^[-–—•|:.,;]+|[-–—•|:.,;]+$", "").trim();
        if (s.isEmpty() || s.length() < 2) return "";
        String lower = s.toLowerCase(Locale.ROOT);
        if (STOP_ANCHORS.contains(lower)) return "";
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("www.")) return "";
        if (s.matches("^[\\p{P}\\p{S}\\d]+$")) return "";
        return s;
    }
}
