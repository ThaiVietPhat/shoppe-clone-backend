# S4.5 · Hồi quy bản demo ngày 24/12/2026

**Kết quả** · Đã sửa lỗi mở thẳng phòng chat và xác nhận lại bằng hai phiên Chrome. Các ca hồi quy local đã qua. Việc xác nhận với VNPay bên ngoài và hộp thư thực tế còn mở. Bộ pilot S4 tiếp tục dùng nhãn thử.

[Bảng HTTP theo vai trò](qa-http.csv) · [Chrome, API Search và kiểm tra dữ liệu](evidence.json) · [109 test suite](maven.csv) · [Kết quả build](build.txt)

## Phiên bản và cách đọc bằng chứng

- Backend `5cf3446`, cùng mã ứng dụng với `38da5af` dùng ở S4. Frontend `3b71bff` cộng sửa đổi tại `src/app/(buyer)/chat/page.tsx`. Bản sửa frontend đã được lưu tại [commit 92f2d2f](https://github.com/ThaiVietPhat/shoppe-clone-web/commit/92f2d2f). File `evidence.json` lưu SHA-256 của JAR và trang chat đã build. Đã so khớp 90 file trong thư mục `src` của frontend với bản sao dùng để build.
- Windows, JDK 21.0.9, Node 24.13.0, Next.js 15.5.19, Chrome headless và Puppeteer Core. Backend Java và frontend production trên localhost. Catalog demo dùng 8080/3000. Pilot S4 dùng 18080. Các thao tác thay đổi dữ liệu dùng QA 28080/3300 với PostgreSQL, Redis, Elasticsearch riêng của project Compose `shoppe-qa-s45`. Hình ảnh dùng kho local. Dữ liệu thử gồm buyer, hai seller, admin và hai shop.
- `qa-http.csv` ghi 266 lượt gọi của bộ script nghiệp vụ, gồm cả khởi tạo phiên, retry và kiểm tra quyền. 246 lượt HTTP 200, 20 lượt 4xx. Một kỳ vọng của script đã sửa sau khi xem quy tắc hủy đơn. Chỉ đơn PENDING_PAYMENT được hủy. Dòng RECHECKED ghi nhận COD đã CONFIRMED trả 409, đã thử lại với cả hai shop. Truy vấn AI timeout trước khi nhận HTTP được ghi ở hàng AI riêng. Không cộng các request lặp thành số ca nghiệp vụ độc lập.
- `evidence.json` chứa 44 kiểm tra trạng thái, kết quả 64 ca HTTP Search và 26 bước Chrome Search. Phần browser lưu các bước xác nhận, kể cả đăng nhập và chạy lại. Bước HTTP thành công trước khi một kịch bản dừng vẫn có trong log. Các vai trò dùng context riêng. HTTP 401 khi truy cập trang đăng nhập với cookies trống là lần thử refresh ẩn danh. Lỗi 401 tại POST read của chat được giữ ở lần trước sửa để đối chiếu.
- Chạy `mvn -B verify -Djacoco.append=false`, sau đó xác minh lại với `-Dfailsafe.exitTimeout=120` do JVM integration test tắt chậm ở lượt đầu. Đối chiếu Surefire/Failsafe XML theo thời điểm chạy để loại báo cáo stale. Lượt sau BUILD SUCCESS, 573 unit và 252 IT, 0 fail/error/skip, 0 vi phạm Checkstyle. JaCoCo instruction 83,29%, line 84,16%, branch 67,75%. Frontend `npm run lint`, `npx tsc --noEmit --incremental false` và `npm run build` thành công. ESLint có 10 cảnh báo biến/import chưa dùng từ trước. Next tạo đủ 35 trang tĩnh.

164 trong 266 lượt HTTP nằm ngoài `/auth`. Chrome Search có 17 bước trên bản đầu, 6 bước fallback và 3 bước sau phục hồi. Các ca Chrome theo vai trò và tư vấn có 70 bước trong 9 log, gồm 25 bước trên bản sửa. Script chat độc lập kiểm tra hai chiều riêng. Khi thử AI, bộ kiểm tra ban đầu bắt nhầm phản hồi OPTIONS, đã lọc đúng POST và chạy lại. Khi thử tắt riêng embedding, ES còn khởi động nên lần đầu cả hai engine degraded. Đã chờ cluster sẵn sàng và xác nhận lại đủ 6 API cùng 2 bước UI.

## Ma trận hồi quy

| Nhóm và ca | Kỳ vọng | Quan sát | Kết quả và bằng chứng |
|---|---|---|---|
| Auth, phiên, quyền | Khách bị chặn, refresh hoạt động, logout thu hồi phiên | /users/me trả 401 cho khách. Login, refresh và đọc profile thành công. Refresh sau logout trả 401. Buyer gọi admin nhận 403, truy cập trực tiếp bị chuyển khỏi trang quản trị | PASS · HTTP /auth, /users, /admin và Chrome |
| Đăng ký, xác minh, quên mật khẩu | Chặn tài khoản chưa xác minh và token sai. Token hợp lệ chỉ sử dụng một lần | Đăng ký và yêu cầu reset 200. Login chưa xác minh 403, token reset sai 400. Kiểm tra kích hoạt, token hết hạn/tái sử dụng, đặt lại và thu hồi phiên bằng IT. SMTP QA trỏ vào cổng loopback không có mail server | PASS API/IT · AuthControllerRegistrationIT, AuthControllerIT, NotificationModuleIT. Nhận thư thật BLOCKED |
| Shop, catalog, media, kho | Hai shop chỉ quản lý hàng thuộc sở hữu. Hàng chưa bán bị ẩn | Tạo shop và địa chỉ, upload ảnh, tạo sản phẩm, biến thể, tồn kho, publish, sửa tên, unpublish, publish lại. Stock cập nhật 31. Shop khác nhận 403/404. Sau đổi tên, BM25 nhận tên mới. Cả ba chế độ loại ID khi ngừng bán | PASS · HTTP /shops, /products, /media, /inventories, /search và Chrome seller |
| Catalog demo, Search khỏe | 12 ACTIVE khớp cả hai index, RRF, filter và phân trang đúng | 12/12 khớp, 0 publication pending. 34 HTTP 200, 12 ca input sai trả 400/404, 6 đối chiếu RRF độc lập. Chrome kiểm tra 17 bước gồm URL cũ, mở card, category, giá, sort và reset trang | PASS · search.smoke, catalog |
| Search gián đoạn và phục hồi | Thông báo đúng nguồn lỗi, giữ filter và thứ tự cơ chế dự phòng | Dừng ES QA, tắt embedding bằng override Spring rồi thử cả hai. Hybrid lần lượt dùng dense, BM25, LIKE. Mỗi trạng thái có 6 API và 2 bước UI qua. Sau phục hồi, 3 API và 3 bước Chrome đều có 2 kết quả healthy | PASS · search.degraded-es, degraded-ai, degraded-both, recovered |
| AI, trang chủ | Có thẻ sản phẩm và phản hồi theo truy vấn, có kết quả khi engine gián đoạn | Lần đầu client dừng tại 60 s. Thử lại với giới hạn 120 s, HTTP 200 sau 36,255 s, 2 thẻ và lời giải thích. Chrome hiển thị thẻ. Khi tắt embedding, trang chủ và tư vấn trả 2 thẻ dự phòng. Chrome hiển thị cảnh báo AI | PASS chức năng, còn rủi ro độ trễ · commerce, browser |
| Wishlist, cart, địa chỉ | Lưu trạng thái, cập nhật số lượng, chọn và bỏ chọn được, bảo vệ sở hữu | Chrome giữ wishlist và giỏ sau reload, preview thành công. API kiểm tra thêm, sửa, chọn, bỏ chọn, xóa item, shop khác không truy cập được địa chỉ | PASS · HTTP /wishlist, /cart, /addresses và Chrome |
| Voucher, COD nhiều shop | Giảm đúng tiền, tách theo shop, chống tạo trùng | Voucher giảm 10.000 đồng. Hai sản phẩm thuộc hai shop tạo 2 order. Gửi lại cùng Idempotency-Key nhận cùng checkout session. Chrome đặt COD, mở chi tiết, seller giao và xác nhận giao, ví ghi nhận doanh thu | PASS · HTTP /vouchers, /orders, /seller/orders và Chrome |
| Thanh toán online và hủy | Sinh URL sandbox, người mua có thể hủy khi chờ thanh toán, timeout giải phóng đơn | Đã khởi tạo và truy vấn trạng thái VNPay. Xác nhận host sandbox.vnpayment.vn, PENDING_PAYMENT chuyển CANCELLED. Đẩy mốc hết hạn một session QA trước thời gian hiện tại, scheduler chuyển EXPIRED và đơn CANCELLED. Callback thành công, lặp, thất bại, sai số tiền, race và callback đến trễ dùng IT | PASS local/IT · PaymentFlowIT, CheckoutTimeoutIT. Giao dịch hoàn tất tại cổng VNPay bên ngoài BLOCKED |
| Review và báo cáo | Chỉ đánh giá sau nhận hàng, chống trùng, admin xử lý báo cáo | Review tạo thành công, trùng trả 409, xem công khai được. Buyer báo cáo sản phẩm, admin xử lý và kiểm tra danh sách | PASS · HTTP /reviews, /reports, /admin/reports và Chrome |
| Trả hàng, hoàn tiền | Đúng chủ shop, số dư và tồn kho khớp quyết định | Upload bằng chứng, duyệt trả hàng. Buyer nhận 530.000 đồng, seller bị trừ 500.000 đồng, tồn 29 lên 30. Shop khác không duyệt được yêu cầu, chủ shop từ chối một yêu cầu khác | PASS · 44 kiểm tra trạng thái, Chrome đơn và ví |
| Ví | Phân quyền, kiểm tra số dư, ghi sổ | Buyer bị chặn rút 403, seller rút quá số dư 409. Rút mô phỏng 10.000 đồng qua API và UI, kiểm tra số dư sau đó | PASS · HTTP /wallet và Chrome |
| Chat và thông báo | Hội thoại riêng, đọc tin và nhận tin hai chiều ngay khi mở URL | Seller khác bị chặn 403. Buyer và seller gửi nhận trực tiếp qua WebSocket. Đã đọc tất cả thông báo và mở lại lịch sử. Xem ca hồi quy bên dưới | FIXED · chat, browser, HTTP /chat và /notifications |
| Quản trị | Chặn đúng vai trò, lưu thay đổi tài khoản, shop, voucher và báo cáo | Admin xem 4 trang, khóa/mở tài khoản, xác minh, đình chỉ/khôi phục shop, xử lý báo cáo, tạo và đổi trạng thái voucher. Các thao tác shop và tài khoản cũng qua giao diện | PASS · HTTP /admin và Chrome |
| Bảo toàn S4 | Replay và audit trùng lần chạy trước | Kiểm tra lại 96 sản phẩm, toàn bộ checksum vector, chỉ mục, publication và báo cáo. Offline replay bằng đúng Java RRF khớp report gốc. 6 test evaluator pass. Cấu hình Search và mã truy xuất giữ cùng phiên bản | PASS · pilot và [báo cáo S4](../../pilot/s4-2026-12-24T08-43-08-313Z/README.md) |

## Ca lỗi chat và cách chạy lại

Trước sửa, Chrome mở trực tiếp link phòng ở hai phiên mới. GET lịch sử trả 200 cho cả hai. POST đánh dấu đã đọc trả 401, tin mới ghi thành công nhưng trình duyệt đối diện phải tải lại. Trang mount phòng trước khi khôi phục access token. Bản sửa dùng `ready` từ `useRequireAuth()` để trì hoãn mount đến khi có phiên, bao gồm cả thao tác đọc và đăng ký STOMP.

Sau sửa, hai lần mở mới thành công. Hai GET lịch sử, hai POST read và hai POST gửi tin trả 200. Quan sát 4 frame STOMP MESSAGE ở hai kết nối. Cả hai chiều nhận tin trực tiếp. Bộ kiểm tra nhận tin không reload trang. Kiểm tra lại buyer/seller/admin trên bản mới gồm COD, chuyển trạng thái giao hàng, ví seller và bốn trang admin. Trong lượt lặp, test chuyển hướng buyer ban đầu đọc URL quá sớm. Chờ router về trang chủ sau khôi phục phiên đã xác nhận role guard.

Chạy [test Chrome](../../../scripts/regression-chat.mjs) từ root backend với Node 24, Puppeteer Core trong `scripts/node_modules` và Chrome. Dùng hai tài khoản thử có một phòng chung, frontend production đã đặt API và WS về cùng backend. Đặt các biến môi trường `S45_FRONTEND`, `S45_ROOM`, `S45_BUYER_EMAIL`, `S45_BUYER_PASSWORD`, `S45_SELLER_EMAIL`, `S45_SELLER_PASSWORD`. Script gửi hai tin nhắn đánh dấu S45 trong phòng thử.

```powershell
node research/scripts/regression-chat.mjs
```

## Giới hạn khi đọc kết quả

- VNPay chỉ tạo URL sandbox trên môi trường local. Webhook dùng fixture trong integration test. COD, giao hàng, rút tiền và hoàn tiền là các nghiệp vụ mô phỏng của ứng dụng. Email và OAuth chưa được xác nhận qua nhà cung cấp thật.
- Lần chạy chat AI ghi cảnh báo giữ kết nối DB lâu trong lúc chờ trả lời, sau đó pool nhận lại các kết nối. Cần lưu ý khi chọn ca demo. Mẫu 36 giây là một lần gọi riêng, không phải p95 của AI.
- Bộ đếm Chrome ghi số bước của từng lượt chạy. Một số bước lặp khi chuyển vai trò hoặc chạy lại. Bộ đếm HTTP gồm cả gọi lấy CSRF và đăng nhập. Số liệu chất lượng khóa luận còn phụ thuộc snapshot, qrels và cấu hình chính thức. Khi khóa bản sau S4 chính thức, chạy lại các ca bị ảnh hưởng trên phiên bản đó.
