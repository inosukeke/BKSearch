package vn.hust.ir.description;

import vn.hust.ir.store.Document;

import java.net.URI;
import java.time.Instant;
import java.util.*;

public final class IntroductionBuilder {
    public record Result(Map<String, Document> documents,
                         Map<String, LinkedHashSet<String>> outLinks,
                         Map<String, LinkedHashSet<String>> backLinks,
                         List<Document> discoveredDocs) {
        public int discoveredCount() { return discoveredDocs.size(); }
        public List<String> outLinksOf(String url) {
            return new ArrayList<>(outLinks.getOrDefault(url, new LinkedHashSet<>()));
        }
        public List<String> backLinksOf(String url) {
            return new ArrayList<>(backLinks.getOrDefault(url, new LinkedHashSet<>()));
        }
    }

    public Result build(List<Document> existingDocs, List<String[]> links) {
        Map<String, Document> docs = new LinkedHashMap<>();
        Map<String, LinkedHashSet<String>> outs = new LinkedHashMap<>();
        Map<String, LinkedHashSet<String>> backs = new LinkedHashMap<>();
        Map<String, LinkedHashSet<String>> intros = new LinkedHashMap<>();
        List<Document> discovered = new ArrayList<>();

        for (Document d : existingDocs) {
            if (d.url != null) {
                docs.put(d.url, d);
                outs.putIfAbsent(d.url, new LinkedHashSet<>());
                backs.putIfAbsent(d.url, new LinkedHashSet<>());
                intros.putIfAbsent(d.url, new LinkedHashSet<>());
                if (d.introduction != null && !d.introduction.isBlank()) {
                    for (String part : d.introduction.split("; ")) {
                        if (!part.isBlank()) intros.get(d.url).add(part);
                    }
                }
            }
        }

        for (String[] edge : links) {
            if (edge == null || edge.length < 3) continue;
            String a = edge[0], b = edge[1], anchor = edge[2];
            if (!inScope(a) || !inScope(b)) continue;
            outs.putIfAbsent(a, new LinkedHashSet<>());
            backs.putIfAbsent(b, new LinkedHashSet<>());
            outs.get(a).add(b);

            Document target = docs.get(b);
            if (target == null) {
                target = new Document(b, "", "", null, inferFormat(b), hostOf(b),
                        null, Instant.now().toString());
                target.introduction = "";
                docs.put(b, target);
                discovered.add(target);
                outs.putIfAbsent(b, new LinkedHashSet<>());
                backs.putIfAbsent(b, new LinkedHashSet<>());
                intros.putIfAbsent(b, new LinkedHashSet<>());
            }

            backs.get(b).add(a);
            String clean = AnchorFilter.clean(anchor);
            if (!clean.isEmpty()) {
                LinkedHashSet<String> snippets = intros.get(b);
                boolean duplicate = snippets.stream()
                        .anyMatch(s -> s.equalsIgnoreCase(clean));
                if (!duplicate) snippets.add(clean);
            }
        }

        for (Map.Entry<String, LinkedHashSet<String>> entry : intros.entrySet()) {
            Document d = docs.get(entry.getKey());
            if (d != null) d.introduction = join(entry.getValue());
        }
        return new Result(docs, outs, backs, discovered);
    }

    private static String join(Set<String> snippets) {
        String text = String.join("; ", snippets);
        if (text.length() <= 800) return text;
        String cut = text.substring(0, 800);
        int space = cut.lastIndexOf(' ');
        // Cắt tại khoảng trắng gần cuối để không cắt giữa từ; chỉ giữ nguyên khi
        // cả đoạn không có khoảng trắng nào.
        if (space > 0) cut = cut.substring(0, space);
        return cut.endsWith(";") ? cut.substring(0, cut.length() - 1).trim() : cut.trim();
    }

    public static boolean inScope(String url) {
        try {
            String host = URI.create(url).getHost();
            return host != null && (host.equalsIgnoreCase("hust.edu.vn")
                    || host.toLowerCase(Locale.ROOT).endsWith(".hust.edu.vn"));
        } catch (Exception e) {
            return false;
        }
    }

    private static String inferFormat(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".pdf")) return "pdf";
        if (lower.endsWith(".docx")) return "docx";
        if (lower.endsWith(".doc")) return "doc";
        if (lower.endsWith(".xls")) return "xls";
        if (lower.endsWith(".xlsx")) return "xlsx";
        return "html";
    }

    private static String hostOf(String url) {
        try { return URI.create(url).getHost(); } catch (Exception e) { return ""; }
    }
}
