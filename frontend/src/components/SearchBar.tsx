import { useEffect, useRef, useState } from "react";
import { motion } from "framer-motion";
import { Search, X, Lightbulb } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { suggest } from "@/lib/api";
import { RANKERS, type Ranker } from "@/types";
import { cn } from "@/lib/utils";

interface Props {
  value: string;
  onChange: (v: string) => void;
  onSubmit: () => void;
  ranker: Ranker;
  onRankerChange: (r: Ranker) => void;
  rerank: boolean;
  onRerankChange: (b: boolean) => void;
  size?: "hero" | "compact";
  autoFocus?: boolean;
  onPickSuggestion?: (s: string) => void;
}

export function SearchBar({
  value,
  onChange,
  onSubmit,
  ranker,
  onRankerChange,
  rerank,
  onRerankChange,
  size = "compact",
  autoFocus,
  onPickSuggestion,
}: Props) {
  const [focused, setFocused] = useState(false);
  const [hint, setHint] = useState<string | null>(null);
  const ref = useRef<HTMLInputElement>(null);
  const hero = size === "hero";

  useEffect(() => {
    if (autoFocus) ref.current?.focus();
  }, [autoFocus]);

  useEffect(() => {
    const q = value.trim();
    if (q.length < 3) {
      setHint(null);
      return;
    }
    const ac = new AbortController();
    const t = window.setTimeout(async () => {
      const s = await suggest(q, ac.signal);
      if (!ac.signal.aborted && s && s.toLowerCase() !== q.toLowerCase()) setHint(s);
      else if (!ac.signal.aborted) setHint(null);
    }, 280);
    return () => {
      ac.abort();
      window.clearTimeout(t);
    };
  }, [value]);

  return (
    <div className="w-full">
      <form
        onSubmit={(e) => {
          e.preventDefault();
          onSubmit();
        }}
      >
        <motion.div
          animate={{
            boxShadow: focused
              ? "0 0 0 3px hsl(var(--ring) / 0.18), 0 18px 40px -28px hsl(354 72% 30% / 0.35)"
              : "0 10px 30px -24px hsl(210 28% 12% / 0.28)",
          }}
          transition={{ duration: 0.2 }}
          className={cn(
            "search-shell rounded-xl pl-3.5 pr-1.5",
            focused ? "border-primary/50" : "border-border",
            hero ? "h-[3.75rem]" : "h-12"
          )}
        >
          <Search className={cn("shrink-0 text-primary/70", hero ? "size-5" : "size-4")} aria-hidden />
          <Input
            ref={ref}
            type="search"
            value={value}
            onChange={(e) => onChange(e.target.value)}
            onFocus={() => setFocused(true)}
            onBlur={() => setFocused(false)}
            aria-label="Ô tìm kiếm tài liệu HUST"
            placeholder='Tìm trên hust.edu.vn…  ("cụm từ", AND / OR / NOT)'
            className={cn(
              "border-0 bg-transparent px-0 shadow-none focus-visible:ring-0 focus-visible:ring-offset-0",
              hero ? "h-[3.75rem] text-[1.05rem]" : "h-12 text-[0.95rem]"
            )}
          />
          {value && (
            <Button
              type="button"
              variant="ghost"
              size="icon"
              aria-label="Xóa"
              className="shrink-0 text-muted-foreground"
              onClick={() => onChange("")}
            >
              <X />
            </Button>
          )}
          <Button type="submit" size={hero ? "lg" : "default"} className="shrink-0 rounded-lg">
            <Search className="sm:hidden" />
            <span className="hidden sm:inline">Tìm kiếm</span>
          </Button>
        </motion.div>
      </form>

      {hint && onPickSuggestion && (
        <button
          type="button"
          onClick={() => onPickSuggestion(hint)}
          className="mt-2 inline-flex items-center gap-1.5 text-xs text-muted-foreground transition-colors hover:text-primary"
        >
          <Lightbulb className="size-3.5 text-primary" />
          Gợi ý: <span className="font-semibold text-primary">{hint}</span>
        </button>
      )}

      <div className={cn("mt-3.5 flex flex-wrap items-center gap-3", hero ? "justify-center" : "")}>
        <div className="ranker-seg" role="group" aria-label="Thuật toán xếp hạng">
          {RANKERS.map((r) => (
            <button
              key={r.value}
              type="button"
              aria-pressed={ranker === r.value}
              onClick={() => onRankerChange(r.value)}
              className={cn(
                ranker === r.value
                  ? "bg-primary text-primary-foreground"
                  : "text-muted-foreground hover:bg-muted hover:text-foreground"
              )}
            >
              {r.label}
            </button>
          ))}
        </div>
        <label className="flex cursor-pointer select-none items-center gap-2 text-xs text-muted-foreground">
          <input
            type="checkbox"
            checked={rerank}
            onChange={(e) => onRerankChange(e.target.checked)}
            className="size-3.5 accent-[hsl(var(--primary))]"
          />
          Cross-encoder rerank
        </label>
      </div>
    </div>
  );
}
