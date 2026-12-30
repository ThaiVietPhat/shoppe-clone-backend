# Kiểm tra API và hồi quy giao diện ngày 30/12/2026

Backend và frontend chạy từ hai working tree local trên nền S4.5. Backend dùng PostgreSQL, Redis, Elasticsearch và kho ảnh của môi trường QA riêng. Các đơn hàng, phiên đăng nhập, thay đổi trạng thái shop và số dư thử đều thuộc QA.

## Kết quả HTTP

Đã đối chiếu phương thức và mẫu URL với OpenAPI của backend đang chạy. [Ma trận HTTP](http-matrix.csv) có 111 dòng ứng với 111 thao tác. Trong 328 lượt HTTP sau sửa, 326 lượt khớp mẫu OpenAPI. Hai lượt còn lại thử URL thiếu tài nguyên và đường dẫn có ID sai định dạng. Có 251 phản hồi 200, 1 chuyển hướng 302, 76 phản hồi 4xx dự kiến và 0 phản hồi 5xx. Mỗi thao tác đã có ít nhất một lượt gọi. Độ phủ theo mẫu URL chỉ cho biết phần API đã chạm tới.

| Nhóm | Tình huống đã kiểm tra | Kết quả sau sửa |
|---|---|---|
| Giỏ hàng | Sửa số lượng khi sản phẩm đã bị xóa, chọn hoặc bỏ chọn với ID rỗng, đặt số lượng cao hơn tồn kho | PATCH trả 400 và giỏ giữ nguyên phiên bản. Danh sách lỗi trả 400. Cờ cho phép checkout tắt khi vượt tồn kho và bật lại sau khi giảm đủ. |
| Checkout | Shop bị tạm đình chỉ khi hàng vẫn đang bán, gửi lại đơn cùng khóa sau khi mở lại | Trang sản phẩm và giỏ báo ngừng bán. Preview báo mặt hàng không hợp lệ. Đặt đơn trả 409. Mở lại shop cho phép mua. Kiểm tra cả giao dịch khi khóa bằng integration test. |
| Đơn hàng | Preview và COD hai shop cùng voucher 10.000 đồng, retry khóa giống nhau, đổi mã voucher, khóa dài 256 ký tự | Tổng tiền khớp 870.000 đồng, tách hai đơn. Gọi lại nhận cùng mã phiên. Đổi mã từ bỏ trống sang chuỗi `"null"` trả 409. Khóa quá dài trả 400. |
| Giao hàng và trả hàng | Giao hai đơn, đánh giá và sửa, gửi yêu cầu trả hàng bằng ảnh thiếu, ảnh người khác, ảnh đại diện và ảnh bằng chứng lặp | Ảnh thiếu trả 404, sai chủ hoặc mục đích trả 400. Ảnh hợp lệ được lưu một lần. Một yêu cầu duyệt hoàn 523.902,44 đồng và một yêu cầu từ chối. |
| Gợi ý và tư vấn | Hai sản phẩm, phân trang cá nhân kích thước 1 và 2. Lọc giá tối đa 1 đồng và khoảng đảo chiều | Hai trang đầu có ID khác nhau, trang kế tiếp rỗng. Cả hai ID khớp trang kích thước 2. Trần giá 1 đồng trả 0 sản phẩm, khoảng đảo chiều trả 400. |
| Search | Keyword, Semantic, Hybrid, sort, khoảng giá và phân trang sâu | Ba chế độ trả kết quả với `degraded=false`. Sort sai, giá âm và cửa sổ keyword vượt 10.000 trả 400. |
| Phân trang | Trang lớn vượt miền offset của JPA ở catalog, lịch sử đơn, kho, giỏ yêu thích, thông báo, ví và quản trị | Trả 400 cho tham số vượt miền. Trang trống hợp lệ trả 200. |
| Dữ liệu đầu vào | Địa chỉ dài quá cột, ký tự `|` trong số điện thoại, ID rỗng, thiếu file, loại nội dung sai và đường dẫn không tồn tại | Phân biệt HTTP 400, 404 và 415. Đổi địa chỉ mặc định thành công, mỗi tài khoản có đúng một địa chỉ mặc định khi còn địa chỉ. |
| Tài khoản và phiên | Đăng ký, xác minh, đăng nhập, refresh, tạo shop, quên và đặt lại mật khẩu, đăng xuất mọi thiết bị | Luồng dùng hộp thư thử SMTP trên loopback. Refresh sau đăng xuất trả 401. Đổi mã OAuth2 thiếu dữ liệu trả 400. |
| Quản lý shop và catalog | Tạo, sửa, đăng bán, ẩn, xóa sản phẩm, ảnh và biến thể, nhập kho và xem lịch sử | Các thao tác đúng chủ shop thành công. Sản phẩm đã ẩn trả 404. Đã mở lại shop QA sau thử nghiệm. |
| Thanh toán và ví | COD, khởi tạo VNPay sandbox, xem trạng thái, hủy đơn chưa thanh toán, rút tiền mô phỏng | COD xác nhận đơn. VNPay chuyển sang chờ, hủy thành công. Callback thiếu dữ liệu trả mã nghiệp vụ 97, URL trả về chuyển hướng 302. |
| Các nhóm còn lại | Chat, wishlist, đánh giá, thông báo, voucher, báo cáo, tài khoản và quản trị | Kiểm tra trạng thái trước và sau thao tác, kiểm tra lại khi dùng sai vai trò hoặc gửi trùng. |

### Giới hạn

109 thao tác có phản hồi 2xx. VNPay webhook trả HTTP 200 cho cả trường hợp bị từ chối. Cột `scope` ghi riêng nhánh này, chuyển hướng VNPay và validation OAuth2. Thanh toán thành công, lặp callback, sai số tiền, thất bại và callback muộn có kiểm thử trong `PaymentFlowIT`. Xác nhận qua cổng VNPay và tài khoản OAuth bên ngoài còn mở. Email xác minh và đặt lại mật khẩu đã được đọc qua SMTP thử.

## Hồi quy tự động

- `mvn -B verify -Djacoco.append=false -Dfailsafe.exitTimeout=120` thành công. 582 unit test, 259 integration test, tổng 841. Không lỗi, không bỏ qua. Checkstyle 0 vi phạm. JaCoCo instruction 83,59% sau gộp.
- Frontend qua `npm run lint`, `tsc --noEmit --incremental false` và `npm run build` với 35/35 trang tĩnh. ESLint ghi 10 cảnh báo, 0 lỗi.
- Chrome headless xác nhận 8 bước buyer, 6 bước riêng cho thiếu tồn kho, shop đình chỉ và mở lại. Hai phiên chat nhận tin hai chiều sau khi vào thẳng liên kết phòng. Các lượt kết thúc có 0 lỗi JavaScript. Trình duyệt ẩn danh gọi refresh trước đăng nhập nhận 401 như dự kiến.
- Sáu test metric qua. Replay ngoại tuyến trên bản sao [pilot S4](../../pilot/s4-2026-12-24T08-43-08-313Z/README.md) khớp toàn bộ CSV và report.json. Đối chiếu này dùng các danh sách xếp hạng đã lưu. Lượt HTTP mới dùng catalog QA hai sản phẩm.

Log cục bộ nằm trong `target/search-s45/`. Lần verify cuối ghi ở `api-final.log`, luồng xác thực ghi ở `qa-email2.log`, Chrome ghi ở `qa-browser2.log`, `qa-web-final.log`, `qa-chat-1.log`. Ma trận chỉ chứa phương thức, đường dẫn chuẩn hóa, số lượt, trạng thái HTTP và phạm vi. Các file tạm trong target có thể mất khi chạy Maven clean.
