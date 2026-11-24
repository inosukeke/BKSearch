import { clsx, type ClassValue } from "clsx";
import { twMerge } from "tailwind-merge";

export function cn(...inputs: ClassValue[]) {
  return twMerge(clsx(inputs));
}

/** Chỉ giữ thẻ <em> từ snippet backend; escape phần còn lại. */
export function sanitizeSnippet(html: string): string {
  if (!html) return "";
  return html
    .split(/(<\/?em>)/gi)
    .map((part) => {
      if (/^<em>$/i.test(part)) return "<em>";
      if (/^<\/em>$/i.test(part)) return "</em>";
      return part
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;");
    })
    .join("");
}
