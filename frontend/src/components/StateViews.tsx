import { SearchX, TriangleAlert, RotateCw } from "lucide-react";
import { Skeleton } from "@/components/ui/skeleton";
import { Button } from "@/components/ui/button";

export function LoadingState() {
  return (
    <div className="divide-y divide-border/70" aria-busy="true" aria-label="Đang tải kết quả">
      {Array.from({ length: 5 }).map((_, i) => (
        <div key={i} className="space-y-2.5 py-5">
          <Skeleton className="h-3 w-36" />
          <Skeleton className="h-5 w-3/4" />
          <Skeleton className="h-4 w-full max-w-[56ch]" />
          <Skeleton className="h-4 w-5/6 max-w-[48ch]" />
          <div className="flex gap-1.5 pt-1">
            <Skeleton className="h-5 w-16 rounded-md" />
            <Skeleton className="h-5 w-12 rounded-md" />
          </div>
        </div>
      ))}
    </div>
  );
}

export function EmptyState({
  query,
  suggestion,
  onPick,
  hasFilters,
  onClearFilters,
}: {
  query: string;
  suggestion?: string | null;
  onPick?: (s: string) => void;
  hasFilters?: boolean;
  onClearFilters?: () => void;
}) {
  return (
    <div className="flex flex-col items-center justify-center border border-dashed border-border/80 py-16 text-center">
      <div className="mb-3 flex size-12 items-center justify-center rounded-lg bg-muted">
        <SearchX className="size-6 text-muted-foreground" />
      </div>
      <p className="font-display text-base font-semibold">Không tìm thấy kết quả cho “{query}”</p>
      <p className="mt-1 max-w-sm text-sm text-muted-foreground">
        {hasFilters
          ? "Có thể bộ lọc đang quá hẹp. Thử xóa bộ lọc hoặc đổi từ khóa."
          : "Thử từ khóa khác, hoặc kiểm tra chính tả."}
      </p>
      {hasFilters && onClearFilters && (
        <Button variant="outline" className="mt-4 rounded-lg" onClick={onClearFilters}>
          Xóa bộ lọc
        </Button>
      )}
      {suggestion && onPick && (
        <p className="mt-3 text-sm">
          Có phải bạn muốn tìm{" "}
          <button type="button" onClick={() => onPick(suggestion)} className="font-semibold text-primary hover:underline">
            {suggestion}
          </button>
          ?
        </p>
      )}
    </div>
  );
}

export function ErrorState({ message, onRetry }: { message: string; onRetry: () => void }) {
  return (
    <div className="flex flex-col items-center justify-center border border-destructive/25 bg-destructive/5 py-16 text-center">
      <div className="mb-3 flex size-12 items-center justify-center rounded-lg bg-destructive/10">
        <TriangleAlert className="size-6 text-destructive" />
      </div>
      <p className="font-display text-base font-semibold text-destructive">Đã xảy ra lỗi</p>
      <p className="mt-1 max-w-md text-sm text-muted-foreground">{message}</p>
      <Button variant="outline" className="mt-4 rounded-lg" onClick={onRetry}>
        <RotateCw /> Thử lại
      </Button>
    </div>
  );
}
