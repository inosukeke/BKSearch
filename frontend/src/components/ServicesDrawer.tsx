import { useEffect, useState } from "react";
import { Download, RefreshCw, Upload, X, Wrench } from "lucide-react";
import { Button } from "@/components/ui/button";
import {
  getJob,
  getServiceStatus,
  triggerCrawl,
  triggerExport,
  triggerImport,
  triggerProcess,
  type JobInfo,
  type ServiceStatusResponse,
} from "@/lib/api";

interface Props {
  open: boolean;
  onClose: () => void;
}

export function ServicesDrawer({ open, onClose }: Props) {
  const [status, setStatus] = useState<ServiceStatusResponse | null>(null);
  const [job, setJob] = useState<JobInfo | null>(null);
  const [maxPages, setMaxPages] = useState(100);
  const [maxDepth, setMaxDepth] = useState(2);
  const [scope, setScope] = useState<"pending" | "all">("pending");
  const [allSteps, setAllSteps] = useState(true);
  const [selected, setSelected] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);

  const refresh = async () => {
    try { setStatus(await getServiceStatus()); } catch { /* preserve last known status */ }
  };

  useEffect(() => {
    if (!open) return;
    void refresh();
  }, [open]);

  useEffect(() => {
    if (!job || (job.status !== "QUEUED" && job.status !== "RUNNING")) return;
    const timer = window.setInterval(async () => {
      try {
        const next = await getJob(job.id);
        setJob(next);
        if (next.status !== "QUEUED" && next.status !== "RUNNING") void refresh();
      } catch { /* keep polling */ }
    }, 1000);
    return () => window.clearInterval(timer);
  }, [job]);

  const start = async (action: () => Promise<{ jobId: string }>) => {
    setBusy(true);
    try {
      const accepted = await action();
      setJob(await getJob(accepted.jobId));
    } finally {
      setBusy(false);
      void refresh();
    }
  };

  if (!open) return null;

  return (
    <div className="fixed inset-0 z-50" role="dialog" aria-modal="true" aria-label="Bang dieu khien dich vu">
      <button className="absolute inset-0 bg-black/35" onClick={onClose} aria-label="Dong" />
      <aside className="absolute right-0 top-0 h-full w-full max-w-[420px] overflow-y-auto border-l border-border bg-card p-5 shadow-2xl">
        <div className="mb-5 flex items-center justify-between">
          <div className="flex items-center gap-2 font-display text-lg font-bold">
            <Wrench className="size-5 text-primary" /> Dịch vụ
          </div>
          <Button variant="ghost" size="icon" onClick={onClose} aria-label="Dong dich vu"><X /></Button>
        </div>

        <div className="grid grid-cols-2 gap-2">
          {[
            ["DB documents", status?.documents ?? "-"],
            ["Pending", status?.pending ?? "-"],
            ["Links", status?.links ?? "-"],
            ["Files trong data/", status?.files ?? "-"],
          ].map(([label, value]) => (
            <div key={String(label)} className="rounded-lg border border-border p-3">
              <div className="text-xs text-muted-foreground">{label}</div>
              <div className="mt-1 font-display text-xl font-bold">{value}</div>
            </div>
          ))}
        </div>

        <section className="mt-5 space-y-3 border-t border-border pt-5">
          <h3 className="font-display font-semibold">Crawl dữ liệu</h3>
          <div className="grid grid-cols-2 gap-2">
            <label className="text-sm">Max pages
              <input type="number" value={maxPages} onChange={e => setMaxPages(Number(e.target.value))}
                className="mt-1 w-full rounded-md border border-border bg-background px-3 py-2" />
            </label>
            <label className="text-sm">Max depth
              <input type="number" value={maxDepth} onChange={e => setMaxDepth(Number(e.target.value))}
                className="mt-1 w-full rounded-md border border-border bg-background px-3 py-2" />
            </label>
          </div>
          <Button disabled={busy} className="w-full" onClick={() => {
            const pages = Number.isFinite(maxPages) && maxPages > 0 ? maxPages : 100;
            const depth = Number.isFinite(maxDepth) && maxDepth > 0 ? maxDepth : 2;
            if (window.confirm(`Chạy crawl (tối đa ${pages} trang, độ sâu ${depth}) và ghi đè data/? Thao tác có thể mất nhiều thời gian.`))
              void start(() => triggerCrawl(pages, depth));
          }}>
            <RefreshCw /> Chạy Crawl & lưu data/
          </Button>
        </section>

        <section className="mt-5 space-y-3 border-t border-border pt-5">
          <h3 className="font-display font-semibold">Nạp dữ liệu</h3>
          <Button disabled={busy} variant="outline" className="w-full" onClick={() => void start(triggerImport)}>
            <Upload /> Nạp raw-documents.json vào DB
          </Button>
        </section>

        <section className="mt-5 space-y-3 border-t border-border pt-5">
          <h3 className="font-display font-semibold">Chạy Pipeline</h3>
          <select value={scope} onChange={e => setScope(e.target.value as "pending" | "all")}
            className="w-full rounded-md border border-border bg-background px-3 py-2">
            <option value="pending">Chỉ dữ liệu mới nạp</option>
            <option value="all">Toàn bộ dữ liệu DB</option>
          </select>
          <label className="flex items-center gap-2 text-sm">
            <input type="radio" checked={allSteps} onChange={() => setAllSteps(true)} /> Toàn bộ pipeline
          </label>
          <label className="flex items-center gap-2 text-sm">
            <input type="radio" checked={!allSteps} onChange={() => setAllSteps(false)} /> Chọn từng bước
          </label>
          {!allSteps && (
            <div className="space-y-1">
              {status?.steps.map(step => (
                <label key={step.id} className="flex items-start gap-2 text-sm">
                  <input type="checkbox" checked={selected.includes(step.id)}
                    onChange={e => setSelected(prev => e.target.checked
                      ? [...prev, step.id]
                      : prev.filter(id => id !== step.id))} />
                  <span><b>{step.name}</b><br /><span className="text-muted-foreground">{step.description}</span></span>
                </label>
              ))}
            </div>
          )}
          <Button disabled={busy} className="w-full" onClick={() => {
            if (scope === "all" && !window.confirm("Chạy pipeline trên TOÀN BỘ dữ liệu trong DB? Thao tác có thể mất nhiều thời gian."))
              return;
            void start(() => triggerProcess(scope, allSteps ? [] : selected));
          }}>
            Chạy xử lý
          </Button>
        </section>

        <section className="mt-5 space-y-3 border-t border-border pt-5">
          <h3 className="font-display font-semibold">Xuất dữ liệu</h3>
          <Button disabled={busy} variant="outline" className="w-full" onClick={() => void start(triggerExport)}>
            <Download /> Xuất 4 file JSON
          </Button>
        </section>

        {job && (
          <section className="mt-5 border-t border-border pt-5">
            <h3 className="font-display font-semibold">Tiến trình job</h3>
            <div className="mt-2 rounded-lg border border-border p-3 text-sm">
              <div><b>{job.id}</b> · {job.status}</div>
              {job.result && <div className="mt-1">{job.result}</div>}
              {job.error && <div className="mt-1 text-destructive">{job.error}</div>}
              {job.logs.map((line, i) => <div key={i} className="mt-1 text-muted-foreground">{line}</div>)}
            </div>
          </section>
        )}
      </aside>
    </div>
  );
}
