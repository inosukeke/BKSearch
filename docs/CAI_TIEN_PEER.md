# Cải tiến từ lab lớp + peer ranking (BTL)

Nguồn: sheet đánh giá trong `docs/T4-BTL-it4863-20261.xlsx` (AP@10 truy vấn “học bổng”,
Sheet15) và mã tham khảo các nhóm trong workbook.

## Kết quả lab (tham chiếu)

| Nhóm | AP@10 (học bổng) | Ý nổi bật |
|------|------------------|-----------|
| Tađa | ~0.92 | Boost title/content rõ |
| Ôreka | ~0.87 | Title ~4× + PhraseQuery cặp từ liền kề |
| Kính Lúp | ~0.80 | UI hiện đại |
| Hoa tiêu | ~0.71 | Bigram trọng số ~1.35 |
| BKSearch (lab cũ) | ~0.70 | title^2, chưa auto-phrase |

BKSearch thắng một số truy vấn dài (vd Olympic tin học) trên sheet index hust-news,
nhưng thua AP@10 trên truy vấn ngắn vì thiếu tín hiệu cụm từ / title.

## Đã tích hợp vào lõi

1. **`TITLE_BOOST` mặc định 4.0** (env ghi đè) trên `title_seg` — OpenSearch + Lucene embedded.
2. **Adjacent `match_phrase` should** trên token đã tách (`QUERY_ADJ_PHRASE`, mặc định bật).
3. **Bigram underscore should** nhẹ (`QUERY_BIGRAM_SHOULD`, mặc định bật) khi hai token chưa phải compound.
4. **Snippet** gom highlight title + content (nhiều fragment).
5. **Ranker mặc định demo = VSM** (eval HUST: VSM ≥ BM25); UI chọn được BM25/LM/vector/hybrid.
6. **Stopword F9:** bỏ `người/việc/số/phần/làm` khỏi `vi-stopwords.txt` (quá mạnh).
7. **Synonym tay:** thêm vài collocation (phúc tra, học bổng, CFA…) — ý lab 1811, không giữ script Python.

## Không làm (tunnel vision / ROI thấp)

- Hybrid + cross-encoder rerank làm mặc định (chậm, nDCG kém trên corpus HUST).
- PageRank mặc định (đã đo làm giảm nDCG).
- Copy nguyên source sheet nhóm khác vào repo.
