package vn.hust.ir.query;

import io.javalin.Javalin;
import io.javalin.http.Context;
import vn.hust.ir.embed.EmbeddingClient;
import vn.hust.ir.metrics.Metrics;
import vn.hust.ir.migrate.OpenSearchClient;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Query Service (Javalin) — hợp đồng REST của Phase 1 (S1.1).
 *
 * <pre>
 *   GET /healthz                               → {"status":"ok"}
 *   GET /api/search?q=&amp;page=&amp;ranker=   → SearchResponse (JSON)
 *   GET /api/suggest?q=                        → {"query":..., "suggestion":...}
 *   GET /                                      → Web UI (S1.6)
 * </pre>
 *
 * Cú pháp truy vấn sai → 400 (không 500). OpenSearch chết → 502.
 */
public class QueryService {

    public static final int DEFAULT_PAGE_SIZE = 10;

    private final String osUrl;
    private final String baseIndex;
    private final SearchEngine engine;
    private final Metrics metrics = new Metrics();   // S4.2: đo QPS + độ trễ cho Prometheus
    private final vn.hust.ir.service.JobManager jobs = new vn.hust.ir.service.JobManager();

    public QueryService(String osUrl, String baseIndex) {
        this.osUrl = osUrl;
        this.baseIndex = baseIndex;
        // Embedding: opt-in qua EMBED_URL. Không đặt / để trống → tắt vector/hybrid/rerank (tránh 502 khi :8000 chết).
        String embedUrl = System.getenv("EMBED_URL");
        EmbeddingClient embed = (embedUrl == null || embedUrl.isBlank()) ? null : new EmbeddingClient(embedUrl.trim());
        int rrfK = envInt("RRF_K", RrfFusion.DEFAULT_K);
        int pool = envInt("CANDIDATE_POOL", 100);
        int rerankTopK = envInt("RERANK_TOP_K", SearchEngine.DEFAULT_RERANK_TOP_K);
        double pagerankWeight = envDouble("PAGERANK_WEIGHT", 0.0);   // 0 = TẮT trộn PageRank (S3.1)
        boolean dedupCollapse = envBool("DEDUP_COLLAPSE", false);    // gộp near-duplicate (S3.2)
        ExpansionOptions expansion = new ExpansionOptions(          // mở rộng truy vấn (S3.3)
                envBool("QUERY_EXPAND_SYN", false), envInt("QUERY_EXPAND_SYN_MAX", 4),
                envBool("QUERY_EXPAND_PRF", false), envInt("PRF_DOCS", 5), envInt("PRF_TERMS", 8));
        this.engine = new SearchEngine(osUrl, baseIndex, new SpellChecker(loadDefaultVocab()),
                embed, rrfK, pool, rerankTopK, pagerankWeight, dedupCollapse, expansion);
    }

    private static int envInt(String name, int def) {
        try { String v = System.getenv(name); return v == null ? def : Integer.parseInt(v.trim()); }
        catch (Exception e) { return def; }
    }

    private static double envDouble(String name, double def) {
        try { String v = System.getenv(name); return v == null ? def : Double.parseDouble(v.trim()); }
        catch (Exception e) { return def; }
    }

    private static boolean envBool(String name, boolean def) {
        String v = System.getenv(name);
        if (v == null) return def;
        return switch (v.trim().toLowerCase()) { case "1", "true", "yes", "on" -> true; default -> false; };
    }

    public Javalin build() {
        Javalin app = Javalin.create(cfg -> cfg.showJavalinBanner = false);
        String dbPath = System.getenv().getOrDefault("DB_PATH", "data/hust.db");
        String dataDir = System.getenv().getOrDefault("BKSEARCH_DATA_DIR",
                vn.hust.ir.dataio.DataPaths.resolve().toString());
        new vn.hust.ir.service.ServiceController(dbPath, osUrl,
                java.nio.file.Path.of(dataDir), jobs).mount(app);
        // S4.2: đo mọi request (bỏ qua chính /metrics để không tự đếm scrape).
        app.before(ctx -> {
            ctx.attribute("t0", System.nanoTime());
            if (!"/metrics".equals(ctx.path())) metrics.incInFlight();
        });
        app.after(ctx -> {
            if ("/metrics".equals(ctx.path())) return;
            Long t0 = ctx.attribute("t0");
            double sec = t0 == null ? 0.0 : (System.nanoTime() - t0) / 1_000_000_000.0;
            metrics.record(ctx.path(), ctx.statusCode(), sec);
            metrics.decInFlight();
        });
        app.get("/healthz", this::healthz);
        app.get("/metrics", this::handleMetrics);
        app.get("/api/search", this::handleSearch);
        app.get("/api/suggest", this::handleSuggest);
        app.get("/", ctx -> ctx.html(UI_PAGE));
        return app;
    }

    /** S4.2: điểm scrape Prometheus (QPS, p95 độ trễ, in-flight, uptime). */
    private void handleMetrics(Context ctx) {
        ctx.contentType("text/plain; version=0.0.4; charset=utf-8")
           .result(metrics.renderPrometheus());
    }

    /** Hiện ra cho kiểm thử/giám sát nội bộ. */
    public Metrics metrics() { return metrics; }

    public void start(int port) {
        build().start(port);
        System.out.println("Query Service (Javalin) chạy tại http://localhost:" + port
                + "  | OpenSearch=" + osUrl + " index=" + baseIndex);
    }

    // ---- Handlers ------------------------------------------------------------

    private void healthz(Context ctx) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("service", "bksearch-query");
        body.put("index", baseIndex);
        body.put("embed_configured", engine.hasEmbedding());
        boolean osOk = false;
        String osStatus = "unreachable";
        try {
            OpenSearchClient probe = new OpenSearchClient(osUrl);
            osOk = probe.indexExists(baseIndex);
            osStatus = osOk ? "ok" : "index_missing";
        } catch (Exception e) {
            osStatus = "error: " + e.getMessage();
        }
        body.put("opensearch", osStatus);
        body.put("status", osOk ? "ok" : "degraded");
        ctx.status(osOk ? 200 : 503).json(body);
    }

    private void handleSearch(Context ctx) {
        String q = ctx.queryParam("q");
        int page = Math.min(1000, Math.max(1, parseInt(ctx.queryParam("page"), 1)));
        int size = Math.min(50, Math.max(1, parseInt(ctx.queryParam("size"), DEFAULT_PAGE_SIZE)));

        final Ranker ranker;
        try {
            ranker = Ranker.fromParam(ctx.queryParam("ranker"));
        } catch (IllegalArgumentException e) {
            ctx.status(400).json(error(e.getMessage()));
            return;
        }

        boolean rerank = parseBool(ctx.queryParam("rerank"));

        // Bộ lọc facet (S3.4): category/doc_type/subdomain.
        Map<String, String> filters = new LinkedHashMap<>();
        for (String f : SearchEngine.FACET_FIELDS) {
            String v = ctx.queryParam(f);
            if (v != null && !v.isBlank()) filters.put(f, v.trim());
        }

        if (q == null || q.isBlank()) {
            ctx.json(emptyResponse(q, ranker));
            return;
        }

        try {
            SearchResponse res = engine.search(q, page, size, ranker, rerank, filters);
            ctx.json(res);
        } catch (QueryParseException e) {
            ctx.status(400).json(error("Cú pháp truy vấn sai: " + e.getMessage()));
        } catch (EmbeddingClient.EmbeddingException e) {
            // Embedding/rerank service chết → 502 (không 500), theo phân tầng lỗi HANDOFF.
            ctx.status(502).json(error("Embedding service không phục vụ được: " + e.getMessage()));
        } catch (OpenSearchClient.OpenSearchException e) {
            // CHỈ lỗi cú pháp DSL → 400. Index thiếu (404)/5xx/… là lỗi hệ thống → 502.
            if (e.isQuerySyntaxError()) {
                ctx.status(400).json(error("Cú pháp truy vấn sai: " + e.getMessage()));
            } else {
                ctx.status(502).json(error("OpenSearch không phục vụ được truy vấn: " + e.getMessage()));
            }
        } catch (Exception e) {
            ctx.status(502).json(error("Không gọi được OpenSearch: " + e.getMessage()));
        }
    }

    private void handleSuggest(Context ctx) {
        String q = ctx.queryParam("q");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("query", q == null ? "" : q);
        Optional<String> s = (q == null || q.isBlank()) ? Optional.empty() : engine.suggest(q);
        out.put("suggestion", s.orElse(null));
        ctx.json(out);
    }

    // ---- Helpers -------------------------------------------------------------

    private SearchResponse emptyResponse(String q, Ranker ranker) {
        SearchResponse r = new SearchResponse();
        r.query = q == null ? "" : q;
        r.ranker = ranker.param();
        r.segmented_query = "";
        r.total = 0;
        r.page = 1;
        r.page_size = DEFAULT_PAGE_SIZE;
        r.total_pages = 0;
        r.took_ms = 0;
        r.suggestion = null;
        r.results = new ArrayList<>();
        return r;
    }

    private Map<String, Object> error(String msg) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", msg);
        return m;
    }

    private static int parseInt(String s, int def) {
        try { return s == null ? def : Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private static boolean parseBool(String s) {
        if (s == null) return false;
        String v = s.trim().toLowerCase();
        return v.equals("1") || v.equals("true") || v.equals("yes") || v.equals("on");
    }

    /** Nạp từ vựng did-you-mean từ từ điển tách từ (/vi-words.txt). */
    static List<String> loadDefaultVocab() {
        List<String> out = new ArrayList<>();
        try (InputStream in = QueryService.class.getResourceAsStream("/vi-words.txt")) {
            if (in == null) return out;
            BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (!line.isEmpty() && !line.startsWith("#")) out.add(line);
            }
        } catch (Exception e) {
            System.err.println("[QueryService] không nạp được từ vựng suggest: " + e.getMessage());
        }
        return out;
    }

    // ---- Web UI (S1.6) — nền sáng, chọn ranker, did-you-mean, highlight, phân trang, facet ----
    static final String UI_PAGE = """
        <!doctype html><html lang="vi"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <title>BKSearch — Tìm kiếm tài liệu HUST</title>
        <style>
          :root{--bg:#f7f8fa;--card:#fff;--line:#e3e6ea;--brand:#9b1b23;--muted:#6b7280;--text:#1f2328}
          *{box-sizing:border-box}
          body{margin:0;background:var(--bg);color:var(--text);
               font:15px/1.55 system-ui,Segoe UI,Roboto,Arial,sans-serif}
          header{background:var(--brand);color:#fff;padding:16px 20px}
          header h1{margin:0;font-size:19px;font-weight:600}
          .wrap{max-width:900px;margin:0 auto;padding:20px 16px}
          form{display:flex;gap:8px;flex-wrap:wrap;margin-bottom:12px}
          input[type=text]{flex:1;min-width:220px;padding:11px 13px;border:1px solid var(--line);
               border-radius:8px;font-size:15px;background:var(--card)}
          input[type=text]:focus{outline:2px solid var(--brand);border-color:var(--brand)}
          select{padding:11px 10px;border:1px solid var(--line);border-radius:8px;background:var(--card);font-size:14px}
          button{padding:11px 18px;border:0;border-radius:8px;background:var(--brand);
               color:#fff;font-size:15px;cursor:pointer}
          button:hover{opacity:.92}
          .layout{display:flex;gap:16px;align-items:flex-start}
          .facets{width:200px;flex:0 0 200px;background:var(--card);border:1px solid var(--line);
               border-radius:10px;padding:12px 14px}
          .facets h3{margin:2px 0 8px;font-size:13px;color:var(--muted);text-transform:uppercase;letter-spacing:.03em}
          .facets .ph{color:var(--muted);font-size:13px}
          .fg{margin-bottom:12px}
          .fh{font-size:11px;text-transform:uppercase;letter-spacing:.03em;color:var(--muted);margin-bottom:4px}
          .fx{display:flex;justify-content:space-between;gap:6px;align-items:center;cursor:pointer;
               font-size:13px;color:var(--text);padding:3px 6px;border-radius:6px;text-decoration:none}
          .fx:hover{background:var(--bg)}
          .fx.on{background:var(--brand);color:#fff}
          .fc{color:var(--muted);font-size:12px}
          .fx.on .fc{color:#f3d6d8}
          .main{flex:1;min-width:0}
          .meta{color:var(--muted);font-size:13px;margin-bottom:10px}
          .dym{background:#fff8e1;border:1px solid #f0e0a0;border-radius:8px;padding:9px 12px;margin-bottom:12px;font-size:14px}
          .dym a{color:var(--brand);font-weight:600;cursor:pointer;text-decoration:none}
          .dym a:hover{text-decoration:underline}
          .item{background:var(--card);border:1px solid var(--line);border-radius:10px;
               padding:14px 16px;margin-bottom:12px}
          .item a.t{color:#0b57d0;text-decoration:none;font-size:16px;font-weight:600}
          .item a.t:hover{text-decoration:underline}
          .url{color:#137333;font-size:12.5px;margin:3px 0;word-break:break-all}
          .snip{color:#3c4043;font-size:14px}
          .snip em{background:#fff1a8;font-style:normal;padding:0 1px;border-radius:2px}
          .tags{margin-top:7px}
          .tag{display:inline-block;background:#eef1f5;color:#3c4043;border-radius:6px;
               padding:2px 8px;font-size:12px;margin-right:6px}
          .empty{color:var(--muted);text-align:center;padding:30px}
          .pager{display:flex;flex-wrap:wrap;gap:6px;justify-content:center;margin:18px 0}
          .pager button{background:var(--card);color:var(--text);border:1px solid var(--line);padding:7px 12px;font-size:14px}
          .pager button.cur{background:var(--brand);color:#fff;border-color:var(--brand)}
          .pager button:disabled{opacity:.45;cursor:default}
          @media(max-width:680px){.layout{flex-direction:column}.facets{width:100%;flex:none}}
        </style></head><body>
        <header><h1>🔎 BKSearch — Tìm kiếm tài liệu HUST</h1></header>
        <div class="wrap">
          <form id="f" autocomplete="off">
            <input type="text" id="q" name="q_search" placeholder='Nhập từ khóa... (hỗ trợ "cụm", AND/OR/NOT)'
                   autocomplete="off" autocapitalize="off" autocorrect="off" spellcheck="false" autofocus>
            <select id="ranker" title="Mô hình xếp hạng">
              <option value="vsm" selected>VSM (tf-idf)</option>
              <option value="bm25">BM25</option>
              <option value="lm">LM (Dirichlet)</option>
              <option value="vector">Vector (k-NN)</option>
              <option value="hybrid">Hybrid (RRF)</option>
            </select>
            <label style="display:flex;align-items:center;gap:5px;font-size:14px;white-space:nowrap">
              <input type="checkbox" id="rerank"> rerank
            </label>
            <button type="submit">Tìm</button>
          </form>
          <div class="layout">
            <aside class="facets">
              <h3>Bộ lọc</h3>
              <div id="facets"><div class="ph">Nhập truy vấn để xem facet.</div></div>
            </aside>
            <div class="main">
              <div class="dym" id="dym" style="display:none"></div>
              <div class="meta" id="meta"></div>
              <div id="results"></div>
              <div class="pager" id="pager"></div>
            </div>
          </div>
        </div>
        <script>
        const f=document.getElementById('f'),q=document.getElementById('q'),
              rk=document.getElementById('ranker'),rr=document.getElementById('rerank'),
              meta=document.getElementById('meta'),
              box=document.getElementById('results'),pager=document.getElementById('pager'),
              dym=document.getElementById('dym'),facetBox=document.getElementById('facets');
        let curTerm='';
        const FACETS={category:'Danh mục',doc_type:'Loại tài liệu',subdomain:'Tên miền'};
        let curFilters={};
        f.addEventListener('submit',e=>{e.preventDefault();const t=q.value.trim();if(t){curTerm=t;curFilters={};go(1);}});
        rk.addEventListener('change',()=>{if(curTerm)go(1);});
        rr.addEventListener('change',()=>{if(curTerm)go(1);});
        function filterQS(){return Object.entries(curFilters).map(([k,v])=>'&'+k+'='+encodeURIComponent(v)).join('');}
        async function go(page){
          meta.textContent='Đang tìm...';box.innerHTML='';pager.innerHTML='';dym.style.display='none';
          let r;
          try{ r=await fetch('/api/search?q='+encodeURIComponent(curTerm)+'&page='+page
                 +'&ranker='+rk.value+'&rerank='+(rr.checked?'1':'0')+filterQS()); }
          catch(err){ meta.textContent='Lỗi mạng: '+err; return; }
          const d=await r.json();
          if(d.error){meta.textContent='Lỗi: '+d.error;return;}
          meta.textContent='Tìm thấy '+d.total+' kết quả cho "'+d.query+'" — ranker '+d.ranker.toUpperCase()+
             ' — '+d.took_ms+' ms — trang '+d.page+'/'+(d.total_pages||1);
          renderFacets(d);
          if(d.suggestion){
            dym.style.display='block';
            dym.innerHTML='Có phải bạn muốn tìm: <a id="dyml">'+esc(d.suggestion)+'</a>?';
            document.getElementById('dyml').onclick=()=>{q.value=d.suggestion;curTerm=d.suggestion;go(1);};
          }
          if(!d.results.length){box.innerHTML='<div class="empty">Không có kết quả phù hợp.</div>';return;}
          box.innerHTML=d.results.map(x=>`
            <div class="item">
              <a class="t" href="${x.url}" target="_blank" rel="noopener">${esc(x.title)||'(không tiêu đề)'}</a>
              <div class="url">${esc(x.url)}</div>
              <div class="snip">${hl(x.snippet)}</div>
              <div class="tags">${x.category?'<span class="tag">'+esc(x.category)+'</span>':''}
                <span class="tag">${esc(x.doc_type||'')}</span>
                <span class="tag">${esc(x.subdomain||'')}</span>
                <span class="tag">score ${(x.score||0).toFixed(3)}</span></div>
            </div>`).join('');
          renderPager(d.page,d.total_pages||1);
          window.scrollTo(0,0);
        }
        function renderFacets(d){
          const facets=d.facets||{};let h='';
          const applied=d.applied_filters||curFilters;
          if(applied&&Object.keys(applied).length){
            h+='<div style="margin-bottom:10px"><b style="font-size:12px">Đang lọc:</b><br>';
            for(const [k,v] of Object.entries(applied)){
              h+='<a class="fx on" data-clr="'+k+'">✕ '+esc((FACETS[k]||k)+': '+v)+'</a>';
            }
            h+='</div>';
          }
          for(const field of Object.keys(FACETS)){
            const b=facets[field];if(!b||!b.length)continue;
            h+='<div class="fg"><div class="fh">'+FACETS[field]+'</div>';
            for(const it of b){
              const sel=(curFilters[field]===it.key);
              h+='<a class="fx'+(sel?' on':'')+'" data-f="'+field+'" data-v="'+esc(it.key)+'">'
                +esc(it.key)+' <span class="fc">'+it.count+'</span></a>';
            }
            h+='</div>';
          }
          facetBox.innerHTML=h||'<div class="ph">Không có facet.</div>';
          facetBox.querySelectorAll('a[data-f]').forEach(a=>a.onclick=()=>{
            const fld=a.dataset.f,val=a.dataset.v;
            if(curFilters[fld]===val)delete curFilters[fld];else curFilters[fld]=val;go(1);
          });
          facetBox.querySelectorAll('a[data-clr]').forEach(a=>a.onclick=()=>{delete curFilters[a.dataset.clr];go(1);});
        }
        function renderPager(page,total){
          if(total<=1){pager.innerHTML='';return;}
          let h='<button '+(page<=1?'disabled':'')+' data-p="'+(page-1)+'">‹ Trước</button>';
          const from=Math.max(1,page-2),to=Math.min(total,page+2);
          if(from>1)h+='<button data-p="1">1</button>'+(from>2?'<span>…</span>':'');
          for(let i=from;i<=to;i++)h+='<button class="'+(i===page?'cur':'')+'" data-p="'+i+'">'+i+'</button>';
          if(to<total)h+=(to<total-1?'<span>…</span>':'')+'<button data-p="'+total+'">'+total+'</button>';
          h+='<button '+(page>=total?'disabled':'')+' data-p="'+(page+1)+'">Sau ›</button>';
          pager.innerHTML=h;
          pager.querySelectorAll('button[data-p]').forEach(b=>b.onclick=()=>go(parseInt(b.dataset.p)));
        }
        function esc(s){return (s||'').replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));}
        // Snippet: escape toàn bộ (chống XSS lưu trữ từ nội dung crawl) rồi KHÔI PHỤC thẻ <em> highlight.
        function hl(s){return esc(s||'').replace(/&lt;em&gt;/g,'<em>').replace(/&lt;\\/em&gt;/g,'</em>');}
        </script></body></html>
        """;
}
