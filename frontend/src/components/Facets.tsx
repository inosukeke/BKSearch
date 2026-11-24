import { X } from "lucide-react";
import { FACET_LABELS, type FacetBucket, type Filters } from "@/types";
import { cn } from "@/lib/utils";

interface Props {
  facets?: Record<string, FacetBucket[]>;
  filters: Filters;
  onToggle: (field: keyof Filters, value: string) => void;
  onClear?: () => void;
}

export function Facets({ facets, filters, onToggle, onClear }: Props) {
  const hasActive = Object.values(filters).some(Boolean);
  const fields = Object.keys(FACET_LABELS).filter((f) => facets?.[f]?.length);

  if (!fields.length && !hasActive) {
    return <p className="text-sm text-muted-foreground">Chưa có bộ lọc.</p>;
  }

  return (
    <div className="space-y-6">
      {hasActive && (
        <div>
          <div className="mb-2 flex items-center justify-between gap-2">
            <h3 className="font-display text-[11px] font-semibold uppercase tracking-[0.08em] text-muted-foreground">
              Đang lọc
            </h3>
            {onClear && (
              <button type="button" onClick={onClear} className="text-xs font-medium text-primary hover:underline">
                Xóa hết
              </button>
            )}
          </div>
          <div className="flex flex-wrap gap-1.5">
            {Object.entries(filters).map(([k, v]) =>
              v ? (
                <button
                  key={k}
                  type="button"
                  onClick={() => onToggle(k as keyof Filters, v)}
                  className="inline-flex items-center gap-1 rounded-md bg-primary px-2.5 py-1 text-xs font-medium text-primary-foreground"
                >
                  <X className="size-3" />
                  {v}
                </button>
              ) : null
            )}
          </div>
        </div>
      )}

      {fields.map((field) => (
        <div key={field}>
          <h3 className="mb-2 font-display text-[11px] font-semibold uppercase tracking-[0.08em] text-muted-foreground">
            {FACET_LABELS[field]}
          </h3>
          <ul className="space-y-0.5">
            {facets![field].map((b) => {
              const active = filters[field as keyof Filters] === b.key;
              return (
                <li key={b.key}>
                  <button
                    type="button"
                    aria-pressed={active}
                    onClick={() => onToggle(field as keyof Filters, b.key)}
                    className={cn(
                      "flex w-full items-center justify-between gap-2 rounded-md px-2.5 py-1.5 text-sm transition-colors",
                      active
                        ? "bg-primary/10 font-medium text-primary"
                        : "text-foreground/80 hover:bg-muted"
                    )}
                  >
                    <span className="truncate text-left">{b.key}</span>
                    <span className={cn("tabular-nums text-xs", active ? "text-primary/70" : "text-muted-foreground")}>
                      {b.count}
                    </span>
                  </button>
                </li>
              );
            })}
          </ul>
        </div>
      ))}
    </div>
  );
}
