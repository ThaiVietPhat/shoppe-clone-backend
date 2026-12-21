# Thực nghiệm tìm kiếm sản phẩm tiếng Việt

Tiến trình hiện tại là pilot S3 trên hệ thống Shoppe qua ba phương pháp BM25, dense exact và Hybrid RRF. Phạm vi chính thức cần thống nhất với GVHD. Kết quả pilot hỗ trợ kiểm tra nguồn dữ liệu, đồng bộ index và giao thức chấm nhãn. Bộ judgment hiện tại là nhãn thử có hỗ trợ AI, chưa qua người chấm độc lập.

Xem [ghi nhận S3](notes/dataset.md) về nguồn, quy mô, kiểm chứng thực tế và quyết định cho S4.

## Tái tạo pilot

Chạy từ root backend, dùng Node.js 24, Java 21, Maven và Docker Desktop.

```powershell
# Lấy nguồn công khai đúng revision, kiểm tra SHA-256 và dựng 96 sản phẩm.
node research/scripts/prepare-pilot-catalog.mjs --fetch

# Tạo 24 query, split, qrels thử, evidence và phiếu chấm mù.
node research/scripts/prepare-pilot-labels.mjs

# Kiểm tra toàn vẹn offline.
node research/scripts/validate-pilot.mjs
```

Nguồn JSONL tải vào `target/research-s3/source/`. Script dùng seed và danh sách danh mục đã ghi trong [pilot-source.json](config/pilot-source.json) nên tái tạo được cùng ID và checksum. Git giữ line ending LF cho artifact văn bản nghiên cứu để checksum ổn định giữa các lần checkout. `research/data/pilot/products.jsonl` và các phiếu chấm chứa nội dung listing, được giữ local cùng tệp thông tin xác thực runtime. Manifest, truy vấn, split, qrels thử và evidence có thể kiểm tra riêng.

## Chạy trên hệ thống thực tế

Dùng JAR đã verify của commit backend tương ứng với protocol. Nếu cần dựng lại, chạy `mvn verify -Djacoco.append=false` sau khi chuẩn bị hạ tầng test.

```powershell
& research/scripts/start-pilot.ps1
node --env-file=research/data/pilot/.env.runtime research/scripts/seed-pilot.mjs
node --env-file=research/data/pilot/.env.runtime research/scripts/index-pilot.mjs
```

Docker Compose project `shoppe-s3-pilot` chạy PostgreSQL 15433, Redis 16379, Elasticsearch 19200 và backend 18080 trên loopback. Các volume và database demo của hệ thống tại 5433/6379/9200/8080 nằm ngoài project này. Seed script chỉ cho phép database `shopee_research_s3`, kiểm tra snapshot marker trước khi ghi và không xóa dữ liệu. Listing snapshot được nạp ACTIVE trong một shop thí nghiệm với một variant giá snapshot và tồn kho 0. Không có ảnh hoặc tài khoản bán hàng thực.

Mỗi sản phẩm thiếu index được cập nhật qua API seller của backend pilot với chính dữ liệu snapshot để kích hoạt các listener S2. Script chờ embedding và ES document hợp lệ trước khi tiếp tục. Khi cần retry, giữ nguyên snapshot và dùng lại script. Bộ kết quả luôn được audit trước khi pool.

`research/data/pilot/.env.runtime` do launcher sinh cho hai tài khoản cục bộ của pilot và được Git ignore. Giữ file này cùng các volume pilot qua các lần chạy. `mvn clean` có thể xóa JAR, cache nguồn và log trong `target/`; có thể dựng lại catalog theo revision nguồn.

## Tạo pool, lặp kiểm tra và đánh giá protocol

```powershell
node --env-file=research/data/pilot/.env.runtime research/scripts/pool-pilot.mjs
node --env-file=research/data/pilot/.env.runtime research/scripts/pilot-rank-repeat.mjs Q001 Q009 Q021 Q002
node --env-file=research/data/pilot/.env.runtime research/scripts/record-pilot-environment.mjs
node research/scripts/validate-pilot.mjs --pool
```

Pool lấy page 0, size 30 của cả ba endpoint, gộp ID duy nhất và thêm tối đa 5 ID ngoài pool bằng seed cố định. File `pool-membership.csv` lưu nguồn và rank phục vụ kiểm tra. Hai file `pool-blind-review.csv` và `pool-overlap-review.csv` xáo thứ tự, ẩn rank, phương pháp và nhãn đã có. Rank-repeat là kiểm tra dao động giữa các request thật, không dùng để chọn cấu hình hoặc tạo điểm benchmark chính thức. Mỗi lần pool lưu bản cấu hình và các attempt theo run ID.

[experiment.yml](config/experiment.yml) dùng cú pháp JSON hợp lệ trong YAML 1.2 để có thể đọc bằng Node mà không thêm dependency. Protocol là bản nháp cho pilot và cần khóa lại với snapshot, query chính thức và qrels đã được kiểm tra trước khi chạy S4.

## Gán nhãn mù

Mở file review CSV bằng chế độ nhập UTF-8 của spreadsheet hoặc trình soạn thảo CSV. Chấm theo cặp query–product, đọc intent và tiêu chí của từng query. Chỉ nhập `grade` (0/1/2), `judge_id` và `reason`; giữ nguyên query_id, product_id. Ô grade trống là unjudged. Người chấm thứ hai có thể chấm file overlap riêng và đối chiếu sau khi hoàn tất. Xử lý bất đồng trước khi khóa qrels chính thức. Tách nhãn pilot do AI hỗ trợ khỏi nhãn được người chấm xác nhận.

## Thư mục

| Đường dẫn | Nội dung |
|---|---|
| `research/config/` | Nguồn khóa revision/seed, Compose riêng và draft experiment |
| `research/data/pilot/` | Catalog snapshot, manifest, topics, queries, split, qrels, evidence, phiếu chấm |
| `research/results/pilot/` | Audit, metadata môi trường, ranked runs, pool, kiểm tra lặp |
| `research/scripts/` | Tạo snapshot/nhãn, khởi động/seed/index, lấy pool, kiểm tra |
| `research/notes/` | Báo cáo bàn giao local |

## Nguồn

Pilot lấy trường sản phẩm tiếng Việt từ lớp raw Tiki của dataset `ntquang0410/zh-vie_ecom`, revision `1f950116f4351e43699102fd3fe55d545366515e`. Dataset card khai báo Apache-2.0. Nguồn listing gốc là Tiki; phạm vi sử dụng hiện tại là thử nghiệm nội bộ phục vụ khóa luận. Ghi công và đối chiếu điều khoản nguồn trước khi công bố lại dữ liệu bên thứ ba. [Dataset card](https://huggingface.co/datasets/ntquang0410/zh-vie_ecom)
