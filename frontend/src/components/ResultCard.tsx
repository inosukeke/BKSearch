import { motion, useReducedMotion } from "framer-motion";
import { ArrowUpRight } from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { sanitizeSnippet } from "@/lib/utils";
import type { SearchHit } from "@/types";

interface Props {
  hit: SearchHit;
  index: number;
}

export function ResultCard({ hit, index }: Props) {
  const reduce = useReducedMotion();
  const host = safeHost(hit.url);

  return (
    <motion.article
      initial={reduce ? false : { opacity: 0, y: 10 }}
      animate={{ opacity: 1, y: 0 }}
      transition={{ duration: 0.28, delay: reduce ? 0 : Math.min(index * 0.045, 0.36), ease: [0.22, 1, 0.36, 1] }}
      className="result-row group"
    >
      <div className="mb-1.5 flex flex-wrap items-center gap-x-2 gap-y-1 text-[12px] text-muted-foreground">
        <span className="font-medium text-foreground/70">{host}</span>
        {hit.subdomain && hit.subdomain !== host && (
          <>
            <span aria-hidden>·</span>
            <span>{hit.subdomain}</span>
          </>
        )}
      </div>

      <a
        href={hit.url}
        target="_blank"
        rel="noopener noreferrer"
        className="group/title inline-flex max-w-full items-start gap-1.5 font-display text-[1.125rem] font-semibold leading-snug tracking-tight text-primary transition-colors hover:text-primary/85"
      >
        <span className="underline-offset-4 group-hover/title:underline">{hit.title || "(không tiêu đề)"}</span>
        <ArrowUpRight className="mt-1 size-3.5 shrink-0 opacity-0 transition-opacity group-hover/title:opacity-70" aria-hidden />
        <span className="sr-only">(mở tab mới)</span>
      </a>

      <p
        className="snippet mt-2 max-w-[62ch] text-[0.9375rem] leading-relaxed text-foreground/78"
        dangerouslySetInnerHTML={{ __html: sanitizeSnippet(hit.snippet || "") }}
      />

      {hit.introduction && (
        <p className="mt-2 max-w-[62ch] text-[0.875rem] leading-relaxed text-muted-foreground">
          <span className="mr-1.5 font-semibold text-foreground/75">Giới thiệu:</span>
          {hit.introduction}
        </p>
      )}

      <div className="mt-3 flex flex-wrap items-center gap-1.5">
        {hit.category && <Badge variant="default">{hit.category}</Badge>}
        {hit.doc_type && <Badge variant="secondary">{hit.doc_type}</Badge>}
        <Badge variant="outline" title={`thang điểm: ${hit.score_type ?? "?"}`}>
          {hit.score?.toFixed(2)}
          {hit.score_type ? ` · ${hit.score_type}` : ""}
        </Badge>
      </div>
    </motion.article>
  );
}

function safeHost(url: string): string {
  try {
    return new URL(url).host;
  } catch {
    return url;
  }
}
