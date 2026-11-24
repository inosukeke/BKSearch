import type { Filters, Ranker, SearchResponse } from "@/types";
import { mockSearch, mockSuggest } from "./mock";

const API_BASE = import.meta.env.VITE_API_BASE ?? "";
const USE_MOCK = import.meta.env.VITE_USE_MOCK === "1";

export interface SearchParams {
  q: string;
  page?: number;
  size?: number;
  ranker?: Ranker;
  rerank?: boolean;
  filters?: Filters;
  signal?: AbortSignal;
}

export class ApiError extends Error {
  status: number;
  constructor(message: string, status: number) {
    super(message);
    this.status = status;
  }
}

export async function search(p: SearchParams): Promise<SearchResponse> {
  const { q, page = 1, size = 10, ranker = "vsm", rerank = false, filters = {}, signal } = p;
  if (USE_MOCK) return delay(mockSearch(q, page, size));

  const qs = new URLSearchParams({
    q,
    page: String(page),
    size: String(size),
    ranker,
    rerank: rerank ? "1" : "0",
  });
  for (const [k, v] of Object.entries(filters)) if (v) qs.set(k, v);

  let res: Response;
  try {
    res = await fetch(`${API_BASE}/api/search?${qs.toString()}`, { signal });
  } catch (e) {
    if (signal?.aborted || (e instanceof DOMException && e.name === "AbortError")) throw e;
    throw new ApiError("Không kết nối được máy chủ tìm kiếm (Query Service :7070).", 0);
  }

  let data: unknown = null;
  try {
    data = await res.json();
  } catch {
    data = null;
  }

  if (!res.ok) {
    const err = (data as { error?: string } | null)?.error;
    throw new ApiError(
      typeof err === "string" ? err : `Lỗi tìm kiếm (HTTP ${res.status}).`,
      res.status
    );
  }
  return data as SearchResponse;
}

export async function suggest(q: string, signal?: AbortSignal): Promise<string | null> {
  if (USE_MOCK) return mockSuggest(q);
  try {
    const res = await fetch(`${API_BASE}/api/suggest?q=${encodeURIComponent(q)}`, { signal });
    if (!res.ok) return null;
    const data = (await res.json()) as { suggestion?: string | null };
    return data.suggestion ?? null;
  } catch {
    if (signal?.aborted) return null;
    return null;
  }
}

export async function healthz(): Promise<{ status: string; opensearch?: string } | null> {
  if (USE_MOCK) return { status: "mock" };
  try {
    const res = await fetch(`${API_BASE}/healthz`);
    if (!res.ok) return { status: "degraded" };
    return (await res.json()) as { status: string; opensearch?: string };
  } catch {
    return null;
  }
}

function delay<T>(v: T, ms = 450): Promise<T> {
  return new Promise((r) => setTimeout(() => r(v), ms));
}
