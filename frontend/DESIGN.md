# BKSearch UI — Design System

Phong cách: **campus search** — brand HUST đỏ mận nổi bật, nền stone + lưới nhẹ, SERP gọn
không card-heavy. Light mode mặc định.

## Màu (HSL tokens trong `index.css`)
- **Primary:** `--primary: 354 72% 38%` (HUST crimson)
- **Nền:** warm stone `--background` + soft surface; radial crimson wash + grid mask
- **Highlight snippet:** vàng nhạt `--highlight`

## Typography
- Display / brand: **Sora**
- Body / UI: **IBM Plex Sans**
- Scale: brand ~48px hero, title kết quả ~18px, body ~15px, meta 12px

## Layout
1. **Hero:** full-bleed atmosphere; mark `BK` + tên **BKSearch** lớn; 1 dòng phụ; ô search; gợi ý truy vấn
2. **Kết quả:** header sticky; facet sidebar; hàng kết quả dạng SERP (divider, không card shadow)

## Motion
- Hero brand rise + search scale-in
- Gợi ý truy vấn stagger
- Kết quả fade/slide stagger (~45ms)
