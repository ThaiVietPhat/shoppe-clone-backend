# S4 pilot · 24/12/2026

**Nhãn thử có hỗ trợ AI, 0 cặp được người chấm xác nhận.** Snapshot S3 có 96 sản phẩm, 2.304 nhãn và 24 truy vấn tự xây. Tập test có 18 truy vấn thuộc 15 intent, mỗi nhóm 3 truy vấn. Sáu truy vấn dev được tổng hợp riêng. Cần GVHD duyệt phạm vi, mở rộng dữ liệu và khóa qrels trước khi dùng số liệu cho kết luận khóa luận.

## Kết quả test

| Phương pháp | NDCG@10 | P@5 | Recall@10 | MRR@10 | Judged@10 | p50 ms | p95 ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| BM25 | 0,8975 | 0,4000 | 0,9444 | **0,9630** | 0,8667 | **51,6** | **114,6** |
| Dense exact | 0,9122 | 0,4333 | **0,9861** | 0,8704 | 1,0000 | 422,5 | 495,0 |
| Hybrid RRF | **0,9190** | **0,4444** | 0,9722 | 0,9074 | 1,0000 | 479,0 | 580,3 |

Hybrid tăng NDCG@10 trung bình 0,0215 so với BM25 (10 thắng, 5 hòa, 3 thua) và 0,0068 so với dense (4 thắng, 7 hòa, 7 thua). Mức tăng trung bình so với dense tập trung ở một số query. BM25 cho trung bình 8,67 sản phẩm trong 10 vị trí đầu. Cả 96 sản phẩm đều có nhãn thử cho từng query nên Judged@10 thấp hơn 1 ở BM25 là do trả thiếu kết quả.

| Nhóm test | BM25 | Dense exact | Hybrid RRF |
|---|---:|---:|---:|
| Tên/model | 1,000 | 1,000 | 1,000 |
| Thuộc tính | 0,907 | 0,842 | 0,854 |
| Nhu cầu | 0,886 | 0,985 | 0,966 |
| Không dấu | 0,912 | 0,737 | 0,854 |
| Đồng nghĩa | 0,741 | 0,918 | 0,844 |
| Việt–Anh | 0,939 | 0,991 | 0,997 |

Bảng nhóm dùng NDCG@10. Một số cặp có dấu và không dấu cùng intent, nên các quan sát có liên hệ. Mỗi nhóm có ba truy vấn, đủ để kiểm tra cách phân nhóm và xem từng ví dụ. [Chi tiết và delta ghép cặp](summary.csv)

- Q018 “trò chơi để cả nhà chơi cùng nhau không cần điện thoại” có Recall@10 từ 0,75 của BM25 lên 1,00 ở Dense và Hybrid. Dense đạt NDCG@10 0,9541, Hybrid 0,8971 và BM25 0,7073.
- Q024 “bơm hơi lốp ô tô dùng điện 12V” có một sản phẩm grade 2. BM25 xếp nó thứ nhất, Dense thứ ba và Hybrid thứ hai cả ba lượt. Listing grade 1 đứng đầu ở Hybrid, khiến MRR@10 giảm từ 1 xuống 0,5 dù Recall@10 đều bằng 1.
- Q017 “bộ ghép hình bằng các miếng rời” có bốn sản phẩm grade 2. BM25 lấy được một, Dense lấy ba và Hybrid lấy hai trong top 10. Hybrid giảm NDCG@10 0,1556 so với Dense. [Điểm từng truy vấn](metrics_by_query.csv)

## Cách đọc và kiểm tra

- [Cấu hình](experiment.yml) và [manifest](dataset-manifest.json) giữ trạng thái pilot. [Run](run.json) ghi giờ UTC, phiên bản, SHA-256 và commit backend theo protocol. [Audit đầu](before.json) và [cuối](after.json) trùng nhau, 96 ACTIVE, 96 ES, 96 vector hợp lệ và 0 publication pending. Tất cả ID nằm trong snapshot, truy vấn không có bộ lọc. Dense dùng cosine exact, Gemini 768 chiều. HNSW nằm ngoài run này.
- [396 lượt HTTP](requests.jsonl) gồm 18 warm-up, 162 latency và 216 quality. Tất cả healthy, 0 lỗi, 0 degraded, 0 query bị loại. Mỗi dòng chứa ID theo thứ tự API, rank tính từ 1. Mỗi lượt chất lượng lấy tối đa 30 ID mỗi nguồn, gọi hàm Java RRF production với c=60 rồi kiểm tra lại trên tập ID ACTIVE. [72 danh sách RRF ghép cặp](paired-rrf.json) là đầu vào chấm Hybrid.
- Ba lần lặp mỗi truy vấn. Tính trung bình theo truy vấn trước khi tính trung bình đều cho từng split và nhóm. NDCG dùng gain lũy thừa, IDCG lấy từ toàn bộ qrels đủ điều kiện. P/R/MRR dùng grade 2. Cả 18 query test có IDCG dương và ít nhất một grade 2. [Điểm từng lượt](metrics_by_replicate.csv) · [Điểm từng query](metrics_by_query.csv) · [Báo cáo](report.json)
- So với RRF ghép cặp, API Hybrid riêng trùng thứ tự top 10 ở 54/54 lượt test. Trong run này, cả ba API giữ cùng thứ tự top 30 qua ba lần gọi từng query. S3 từng quan sát dao động ở các lượt gọi khác. [So sánh endpoint](sensitivity.csv) · [Độ ổn định](variability.csv)
- [Latency](latency.csv) đo HTTP local tới khi đọc xong JSON, size 10, tuần tự, nghỉ 750 ms giữa request. Warm-up 6 query dev mỗi phương pháp rồi đo 18 query test × 3 lượt theo seed, không retry latency. Phân vị lấy mẫu thứ ceil(p × n) khi sắp tăng. Backend và index đã ấm, giữ cache mặc định, không thêm cache kết quả. Hybrid chạy endpoint thật. Chưa có đồng hồ tách query embedding, DB, Elasticsearch hay fusion trên từng request. Maven verify bắt đầu sau pha latency, trong lúc thu thập thứ hạng.
- [Đối chiếu lỗi](failures.csv) và [query bị loại](excluded.csv) chỉ có header khi số lỗi bằng 0. Dùng lệnh replay trong [README](../../../README.md) để tính lại từ raw mà không gọi provider.
