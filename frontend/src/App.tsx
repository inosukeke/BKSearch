import { useCallback, useEffect, useRef, useState } from "react";
import { AnimatePresence, motion } from "framer-motion";
import { Moon, Sun, Loader2, Lightbulb, Wrench } from "lucide-react";
import { Button } from "@/components/ui/button";
import { SearchBar } from "@/components/SearchBar";
import { ResultCard } from "@/components/ResultCard";
import { Facets } from "@/components/Facets";
import { EmptyState, ErrorState, LoadingState } from "@/components/StateViews";
import { useTheme } from "@/hooks/useTheme";
import { search, ApiError } from "@/lib/api";
import type { Filters, Ranker, SearchHit, SearchResponse } from "@/types";
import { ServicesDrawer } from "@/components/ServicesDrawer";

const PAGE_SIZE = 10;
const EXAMPLES = ["tuyển sinh", "học bổng", "lịch thi", "chương trình đào tạo", "nghiên cứu khoa học"];
const USE_MOCK = import.meta.env.VITE_USE_MOCK === "1";

type Status = "idle" | "loading" | "loadingmore" | "ready" | "error";

function readUrlState(): { q: string; ranker: Ranker; rerank: boolean } {
  const sp = new URLSearchParams(window.location.search);
  const q = (sp.get("q") ?? "").trim();
  const r = (sp.get("ranker") ?? "vsm").toLowerCase();
  const ranker = (["vsm", "bm25", "lm", "vector", "hybrid"].includes(r) ? r : "vsm") as Ranker;
  const rerank = sp.get("rerank") === "1";
  return { q, ranker, rerank };
}

function writeUrlState(q: string, ranker: Ranker, rerank: boolean) {
  const sp = new URLSearchParams();
  if (q) sp.set("q", q);
  if (ranker !== "vsm") sp.set("ranker", ranker);
  if (rerank) sp.set("rerank", "1");
  const next = sp.toString();
  const url = next ? `?${next}` : window.location.pathname;
  window.history.replaceState(null, "", url);
}

export default function App() {
  const { theme, toggle } = useTheme();
  const initial = readUrlState();
  const [input, setInput] = useState(initial.q);
  const [ranker, setRanker] = useState<Ranker>(initial.ranker);
  const [rerank, setRerank] = useState(initial.rerank);
  const [filters, setFilters] = useState<Filters>({});
  const [query, setQuery] = useState("");
  const [status, setStatus] = useState<Status>("idle");
  const [resp, setResp] = useState<SearchResponse | null>(null);
  const [hits, setHits] = useState<SearchHit[]>([]);
  const [page, setPage] = useState(1);
  const [error, setError] = useState("");
  const abortRef = useRef<AbortController | null>(null);
  const bootRef = useRef(false);
  const [servicesOpen, setServicesOpen] = useState(false);

  const run = useCallback(
    async (q: string, p: number, f: Filters, r: Ranker, rr: boolean, append: boolean) => {
      abortRef.current?.abort();
      const ac = new AbortController();
      abortRef.current = ac;
      setStatus(append ? "loadingmore" : "loading");
      setError("");
      writeUrlState(q, r, rr);
      try {
        const res = await search({
          q,
          page: p,
          size: PAGE_SIZE,
          ranker: r,
          rerank: rr,
          filters: f,
          signal: ac.signal,
        });
        if (ac.signal.aborted) return;
        setResp(res);
        setPage(res.page ?? p);
        setHits((prev) => (append ? [...prev, ...(res.results ?? [])] : res.results ?? []));
        setStatus("ready");
      } catch (e) {
        if (ac.signal.aborted || (e instanceof DOMException && e.name === "AbortError")) return;
        const msg =
          e instanceof ApiError
            ? e.status === 400
              ? "Cú pháp truy vấn không hợp lệ. Kiểm tra lại dấu ngoặc/AND/OR/NOT."
              : e.message
            : "Không kết nối được máy chủ tìm kiếm.";
        setError(msg);
        setStatus("error");
      }
    },
    []
  );

  const submit = useCallback(
    (text?: string) => {
      const q = (text ?? input).trim();
      if (!q) return;
      setInput(q);
      setQuery(q);
      setFilters({});
      run(q, 1, {}, ranker, rerank, false);
    },
    [input, ranker, rerank, run]
  );

  useEffect(() => {
    if (bootRef.current) return;
    bootRef.current = true;
    if (initial.q) {
      setQuery(initial.q);
      run(initial.q, 1, {}, initial.ranker, initial.rerank, false);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const onRanker = (r: Ranker) => {
    setRanker(r);
    if (query) run(query, 1, filters, r, rerank, false);
  };
  const onRerank = (b: boolean) => {
    setRerank(b);
    if (query) run(query, 1, filters, ranker, b, false);
  };
  const toggleFilter = (field: keyof Filters, value: string) => {
    const next: Filters = { ...filters };
    if (next[field] === value) delete next[field];
    else next[field] = value;
    setFilters(next);
    if (query) run(query, 1, next, ranker, rerank, false);
  };
  const clearFilters = () => {
    setFilters({});
    if (query) run(query, 1, {}, ranker, rerank, false);
  };
  const loadMore = () => query && run(query, page + 1, filters, ranker, rerank, true);
  const retry = () => query && run(query, 1, filters, ranker, rerank, false);
  const goHome = () => {
    abortRef.current?.abort();
    setStatus("idle");
    setQuery("");
    setHits([]);
    setResp(null);
    setFilters({});
    writeUrlState("", ranker, rerank);
  };

  const hero = status === "idle";
  const canLoadMore = resp && resp.page < (resp.total_pages ?? 1);
  const hasFacets = Object.keys(resp?.facets ?? {}).some((f) => resp!.facets![f]?.length);
  const hasActiveFilters = Object.values(filters).some(Boolean);
  const showFacets =
    (status === "ready" || status === "loadingmore") &&
    (hits.length > 0 || hasActiveFilters) &&
    (hasFacets || hasActiveFilters);

  const themeBtn = (
    <Button variant="ghost" size="icon" aria-label="Đổi giao diện sáng/tối" onClick={toggle} className="rounded-lg">
      {theme === "dark" ? <Sun /> : <Moon />}
    </Button>
  );
  const serviceBtn = (
    <Button variant="ghost" size="sm" onClick={() => setServicesOpen(true)} className="gap-2 rounded-lg">
      <Wrench className="size-4" /> Dịch vụ
    </Button>
  );

  if (hero) {
    return (
      <div className="campus-shell">
        <div className="absolute right-4 top-4 z-10 flex items-center gap-1 sm:right-6 sm:top-6">
          {serviceBtn}{themeBtn}
        </div>
        <ServicesDrawer open={servicesOpen} onClose={() => setServicesOpen(false)} />
        {USE_MOCK && (
          <div className="absolute left-4 top-4 z-10 rounded-md bg-highlight/90 px-2.5 py-1 text-xs font-medium text-highlight-foreground sm:left-6 sm:top-6">
            Mock data
          </div>
        )}

        <main className="relative mx-auto flex min-h-dvh w-full max-w-[720px] flex-col justify-center px-5 pb-20 pt-16">
          <motion.div
            initial={{ opacity: 0, y: 16 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.45, ease: [0.22, 1, 0.36, 1] }}
            className="mb-9"
          >
            <div className="mb-5 flex items-end gap-3">
              <span className="brand-mark size-12 text-lg sm:size-14 sm:text-xl">BK</span>
              <div>
                <h1 className="font-display text-[2.35rem] font-extrabold leading-none tracking-[-0.04em] text-foreground sm:text-[3rem]">
                  BKSearch
                </h1>
                <p className="mt-2 max-w-[34ch] text-[0.95rem] leading-relaxed text-muted-foreground">
                  Tìm tài liệu trên hệ thống miền <span className="font-medium text-foreground/80">hust.edu.vn</span>
                </p>
              </div>
            </div>
            <div className="h-1 w-16 rounded-full bg-primary" />
          </motion.div>

          <motion.div
            initial={{ opacity: 0, y: 18, scale: 0.985 }}
            animate={{ opacity: 1, y: 0, scale: 1 }}
            transition={{ duration: 0.42, delay: 0.08, ease: [0.22, 1, 0.36, 1] }}
          >
            <SearchBar
              value={input}
              onChange={setInput}
              onSubmit={() => submit()}
              onPickSuggestion={(s) => submit(s)}
              ranker={ranker}
              onRankerChange={setRanker}
              rerank={rerank}
              onRerankChange={setRerank}
              size="hero"
              autoFocus
            />

            <div className="mt-7">
              <p className="mb-2.5 text-[11px] font-semibold uppercase tracking-[0.1em] text-muted-foreground">
                Gợi ý truy vấn
              </p>
              <div className="flex flex-wrap gap-2">
                {EXAMPLES.map((ex, i) => (
                  <motion.button
                    key={ex}
                    type="button"
                    initial={{ opacity: 0, y: 8 }}
                    animate={{ opacity: 1, y: 0 }}
                    transition={{ delay: 0.18 + i * 0.04, duration: 0.3 }}
                    onClick={() => submit(ex)}
                    className="rounded-md border border-border bg-card px-3 py-1.5 text-sm text-foreground/90 shadow-sm transition-colors hover:border-primary/45 hover:text-primary focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring"
                  >
                    {ex}
                  </motion.button>
                ))}
              </div>
            </div>
          </motion.div>

          <motion.p
            initial={{ opacity: 0 }}
            animate={{ opacity: 1 }}
            transition={{ delay: 0.45, duration: 0.4 }}
            className="mt-14 text-xs text-muted-foreground/80"
          >
            Bài tập lớn · Information Retrieval · HUST · UI React :5173
          </motion.p>
        </main>
      </div>
    );
  }

  return (
    <div className="campus-shell">
      {USE_MOCK && (
        <div className="bg-highlight px-3 py-1.5 text-center text-xs font-medium text-highlight-foreground">
          Đang dùng dữ liệu mock (VITE_USE_MOCK=1) — không phải OpenSearch live
        </div>
      )}
      <header className="sticky top-0 z-20 border-b border-border/70 bg-background/80 backdrop-blur-md">
        <div className="mx-auto flex max-w-[1080px] items-center gap-3 px-4 py-3 sm:px-6">
          <button onClick={goHome} className="flex shrink-0 items-center gap-2" aria-label="Về trang chủ">
            <span className="brand-mark size-8 text-[11px]">BK</span>
            <span className="hidden font-display text-lg font-bold tracking-tight sm:inline">BKSearch</span>
          </button>
          <div className="min-w-0 flex-1">
            <SearchBar
              value={input}
              onChange={setInput}
              onSubmit={() => submit()}
              onPickSuggestion={(s) => submit(s)}
              ranker={ranker}
              onRankerChange={onRanker}
              rerank={rerank}
              onRerankChange={onRerank}
            />
          </div>
          {serviceBtn}
          {themeBtn}
        </div>
      </header>
      <ServicesDrawer open={servicesOpen} onClose={() => setServicesOpen(false)} />

      <main className="mx-auto max-w-[1080px] px-4 py-6 sm:px-6">
        <div className="flex flex-col gap-8 md:flex-row md:items-start">
          {showFacets && (
            <>
              <details className="rounded-lg border border-border/80 bg-card/70 px-4 py-3 backdrop-blur-sm md:hidden">
                <summary className="cursor-pointer select-none font-display text-sm font-semibold">Bộ lọc</summary>
                <div className="pt-3">
                  <Facets facets={resp?.facets} filters={filters} onToggle={toggleFilter} onClear={clearFilters} />
                </div>
              </details>
              <aside className="hidden md:sticky md:top-4 md:block md:w-52 md:shrink-0 md:self-start">
                <Facets facets={resp?.facets} filters={filters} onToggle={toggleFilter} onClear={clearFilters} />
              </aside>
            </>
          )}

          <div className="min-w-0 flex-1">
            {status === "loading" ? (
              <LoadingState />
            ) : status === "error" ? (
              <ErrorState message={error} onRetry={retry} />
            ) : hits.length === 0 ? (
              <EmptyState
                query={query}
                suggestion={resp?.suggestion}
                onPick={(s) => submit(s)}
                hasFilters={hasActiveFilters}
                onClearFilters={clearFilters}
              />
            ) : (
              <>
                <div
                  className="mb-1 flex flex-wrap items-baseline gap-x-2 gap-y-1 border-b border-border/70 pb-4 text-sm text-muted-foreground"
                  aria-live="polite"
                >
                  <span>
                    <strong className="font-display text-base font-semibold text-foreground">
                      {resp?.total?.toLocaleString("vi-VN")}
                    </strong>{" "}
                    kết quả
                  </span>
                  <span aria-hidden>·</span>
                  <span className="tabular-nums">{resp?.took_ms} ms</span>
                  <span aria-hidden>·</span>
                  <span className="font-medium uppercase tracking-wide text-foreground/70">{resp?.ranker}</span>
                  {resp?.segmented_query && (
                    <>
                      <span aria-hidden>·</span>
                      <span title="Truy vấn đã tách từ" className="font-mono text-xs text-foreground/60">
                        {resp.segmented_query}
                      </span>
                    </>
                  )}
                </div>

                {resp?.suggestion && (
                  <div className="mb-2 flex items-start gap-2 border-b border-border/60 py-3.5 text-sm">
                    <Lightbulb className="mt-0.5 size-4 shrink-0 text-primary" />
                    <span>
                      Có phải bạn muốn tìm{" "}
                      <button
                        type="button"
                        onClick={() => submit(resp.suggestion!)}
                        className="font-semibold text-primary hover:underline"
                      >
                        {resp.suggestion}
                      </button>
                      ?
                    </span>
                  </div>
                )}

                <div>
                  <AnimatePresence mode="popLayout">
                    {hits.map((hit, i) => (
                      <ResultCard key={`${hit.url}-${i}`} hit={hit} index={i} />
                    ))}
                  </AnimatePresence>
                </div>

                {canLoadMore && (
                  <div className="mt-8 flex justify-center">
                    <Button variant="outline" onClick={loadMore} disabled={status === "loadingmore"} className="rounded-lg">
                      {status === "loadingmore" && <Loader2 className="animate-spin" />}
                      Tải thêm kết quả
                    </Button>
                  </div>
                )}
              </>
            )}
          </div>
        </div>
      </main>
    </div>
  );
}
