# BRD: Tối ưu devmap

| | |
|---|---|
| Trạng thái | BẢN NHÁP, chờ PMO chốt mục 11 |
| Ngày | 29/12/2026 |
| Căn cứ | `DEVMAP_CONTEXT.md` tại commit `65e16be` và trao đổi với PMO |
| Người duyệt | PMO |
| Người thực hiện | Claude Code |

Viết tắt đường dẫn dùng như `DEVMAP_CONTEXT.md`: `P/` = `src/main/java/com/devmap/`, `R/` = `src/main/resources/`, `S/` = `src/main/resources/static/assets/`.

## 0. Hướng dẫn cho agent thực hiện

1. Đọc `DEVMAP_CONTEXT.md` trước. BRD này được viết từ file đó, **chưa đối chiếu trực tiếp với source**. Vị trí `file:dòng` chỉ là gợi ý; phải kiểm tra lại trước khi sửa.
2. Nếu code thực tế khác giả định trong BRD, ghi lại chỗ khác và báo PMO. Không tự đổi yêu cầu.
3. Làm lần lượt từng giai đoạn ở mục 10. Hết mỗi giai đoạn thì **dừng để PMO duyệt**.
4. Với lỗi: viết test tái hiện trước, sửa sau.
5. Mỗi case ở mục 6 phải có ít nhất một test mang mã case trong tên hoặc mô tả, ví dụ `SYNC-01`.
6. Không chạy trên dữ liệu thật, không dừng devmap đang chạy ở cổng 7070, không push. Test dùng thư mục tạm và agent giả lập.
7. Mục 11 chưa chốt thì làm theo cột "Mặc định" và để sau một cấu hình tắt/bật được.
8. Quyết định thiết kế mới ghi vào `docs/DECISIONS.md`. Cập nhật `DEVMAP_CONTEXT.md` khi xong giai đoạn.

## 1. Bối cảnh và vấn đề

| # | Vấn đề | Bằng chứng |
|---|---|---|
| V1 | Hiển thị sai trạng thái: đã bấm "Kết thúc task" nhưng vẫn hiện câu hỏi chờ PMO | PMO báo ngày 29/12/2026 |
| V2 | Trạng thái nằm rải ở `task.md`, cờ chặn, `events.json`, `dev.json`, hàng đợi trong bộ nhớ | `DEVMAP_CONTEXT.md` mục 6, 10 |
| V3 | Prompt và code đòi hai tiêu đề khác nhau trong `verify.md` | 137 lần bị từ chối trên 44 ticket |
| V4 | Việc không ra code không có cách kết thúc, phải huỷ | 9/20 lần huỷ có lý do mang nghĩa "đã xong" |
| V5 | Gate bị bỏ qua nhiều, ticket bỏ qua hiển thị như ticket đạt. Một nguyên nhân PMO nêu là thiếu môi trường, phải tự cài | 33/82 ticket |
| V6 | Mọi yêu cầu đi cùng một luồng, kể cả câu hỏi và sửa nhỏ | 62/82 ticket ở mức STANDARD, chỉ 5 LIGHT |
| V7 | Tài liệu ticket tách nhiều file, khó duyệt nhanh | PMO phản ánh |
| V8 | Không giao được việc quét dự án, viết tài liệu, đề xuất thay đổi một cách tự nhiên | `DEVMAP_CONTEXT.md` mục 5.2 |

## 2. Mục tiêu và cách đo

| Mục tiêu | Hiện tại | Đích |
|---|---|---|
| Ticket đã đóng còn hiện việc chờ PMO | Có xảy ra | 0 |
| Các kênh hiển thị khác trạng thái trên cùng phiên bản | Chưa đo | 0 |
| `verify.md` bị từ chối do lệch tiêu đề | 137 lần / 44 ticket | 0 |
| Bỏ qua gate mà không có lý do | Chưa phân loại được | 0 |
| Huỷ với lý do nghĩa là "đã xong" | 9/20 lần huỷ | 0 |
| Tỷ lệ mở lại **do bug** | Chưa tách được (28/82 mở lại vì mọi lý do) | Đo được, rồi mới đặt đích |
| Chi phí mỗi ticket, tách theo mức xử lý | Trung vị 8,56 và 13,71 USD quy đổi ở 2 dự án | Đo được, rồi mới đặt đích |

## 3. Phạm vi

**Trong phạm vi:** nguồn trạng thái chung, đồng bộ hiển thị, màn hình ticket, `brief.md`, cài môi trường có duyệt, mức xử lý linh hoạt, quét dự án, viết tài liệu, đề xuất thay đổi.

**Ngoài phạm vi:** việc chạy theo lịch, tìm kiếm web, email/lịch/Drive, vai AI thứ ba, bộ máy cấu hình luồng tổng quát, chuyển sang DB, đồng bộ tức thời giữa nhiều máy, việc không thuộc dự án nào.

## 4. Vai trò

| Ai | Vai trò | Không được |
|---|---|---|
| PMO | Giao việc, trả lời, duyệt, push | – |
| SA, Dev (AI) | Phân tích, viết code, viết tài liệu | Tự duyệt, tự push, tự cài môi trường, tự đóng ticket code |
| devmap (code, không phải AI) | Điều phối, chuẩn bị môi trường, gác cổng, là nguồn trạng thái duy nhất | Tự quyết thay PMO |

## 5. Yêu cầu: nguồn trạng thái chung

### 5.1 TicketView

**BR-01.** Server tính một bản tóm tắt duy nhất cho mỗi ticket. Web, Telegram, khay và CLI chỉ hiển thị bản này, **không tự suy ra trạng thái**.

| Trường | Ý nghĩa |
|---|---|
| `ticket_id`, `revision`, `updated_at` | Định danh; `revision` tăng mỗi khi có thay đổi. Kiểm tra xem trường `version` sẵn có trong `task.md` có dùng được không |
| `status` | Một trong 10 trạng thái hiện có |
| `level` | Mức xử lý (mục 9) |
| `activity` | Ai đang chạy, đang làm gì, từ lúc nào; rỗng nếu không có phiên |
| `waiting_on` | `ai` / `pmo` / `env` / `queue` / `quota` / `none` |
| `pmo_items` | Việc cần PMO, đã xếp ưu tiên |
| `allowed_actions` | Các nút được bấm lúc này |
| `blockers` | Lý do đang đứng và cách gỡ, viết bằng lời thường |
| `gate_result` | `pass` / `fail` / `unchecked` / `not_run` |
| `next_steps` | Các bước còn lại theo mức xử lý |

**BR-02.** Mỗi thay đổi phát một sự kiện SSE kèm `revision`. Client thấy thiếu số, hoặc vừa kết nối lại, thì tải lại TicketView.

**BR-03.** Mọi thao tác đổi trạng thái gửi kèm `revision` đang hiển thị và một mã thao tác. `revision` cũ thì từ chối kèm TicketView mới. Mã thao tác đã xử lý thì trả lại kết quả cũ, không chạy lần hai.

**BR-04.** Mỗi phiên agent có mã phiên. Khi phiên bị dừng hoặc ticket đổi sang trạng thái làm phiên hết hiệu lực, token MCP của phiên bị thu hồi; mọi lệnh ghi đến muộn bị từ chối và ghi vào audit.

**BR-05.** Hàng đợi Dev, lịch thử lại và lịch chờ hạn mức được lưu ra file.

**BR-06.** Khi khởi động, devmap đối chiếu và sửa các trạng thái dở dang theo quy tắc 5.2. Chạy nhiều lần cho cùng kết quả. Mỗi chỗ sửa ghi vào `history.md`.

### 5.2 Quy tắc bất biến

Viết một hàm kiểm tra dùng chung cho test và cho bước khởi động.

| Mã | Quy tắc |
|---|---|
| INV-1 | Ticket `done` / `cancelled`: `pmo_items` rỗng, không câu hỏi mở, không cờ chặn của ticket, không nằm trong hàng đợi, không có lịch chạy lại |
| INV-2 | Phiên chạy trên ticket đã đóng (rà code, hỏi đáp) chỉ được đọc; không đổi trạng thái, không tạo câu hỏi chờ PMO |
| INV-3 | Mỗi ticket có tối đa một phiên được quyền ghi hoặc chuyển trạng thái |
| INV-4 | `wait_approval` và `wait_confirm` luôn có đúng một thẻ quyết định tương ứng; trạng thái khác không có thẻ đó |
| INV-5 | Còn câu hỏi mở thì `waiting_on = pmo`, trừ khi ticket `paused` |
| INV-6 | Ticket đang mở, không `paused`, phải có một trong: phiên đang chạy, chỗ trong hàng đợi, lịch chạy lại, việc chờ PMO. Nếu không có gì thì tạo `pmo_items` "Ticket đang đứng, cần chạy lại" |
| INV-7 | `gate_result = pass` chỉ đúng với code hiện tại trên đĩa; code đổi thì về `not_run` |
| INV-8 | Mọi kênh hiển thị cùng `revision` phải cho cùng trạng thái và cùng danh sách việc chờ PMO |

Cờ `sync_conflict` có thể thuộc về dữ liệu dự án chứ không riêng ticket. Nếu đúng vậy, giữ cờ tới khi xung đột được xử lý và hiện ở cấp dự án, không xoá khi đóng ticket.

### 5.3 Câu hỏi chờ PMO

**BR-07.** Câu hỏi là dữ liệu riêng, lưu trong `questions.json` của ticket: mã `PQ-n`, nội dung, vai hỏi, mã phiên, vòng, trạng thái, câu trả lời, thời điểm. Mã `PQ-n` khác với `Q-n` đang dùng trong `analysis.md`.

Trạng thái: `open` → `answered` hoặc `closed` (kèm lý do).

**BR-08.** Agent hỏi bằng công cụ MCP mới (ví dụ `ask_pmo`). Bỏ việc dò tiêu đề "Câu hỏi chờ PMO" trong `summary.md`.

**BR-09.** Chuyển dữ liệu cũ một lần: câu hỏi trong ticket đang mở nhập thành `open`; ticket đã đóng nhập thành `closed`. Không sửa nội dung tài liệu cũ.

**BR-10.** Có nhiều câu hỏi thì agent chạy tiếp khi đã trả lời hết, hoặc khi PMO bấm "Tiếp tục với phần đã trả lời". Các câu còn lại chuyển `closed`.

### 5.4 Thao tác và phần phải dọn

**BR-11.** Mỗi thao tác xử lý hết các cột dưới đây như một đơn vị. Nếu bị ngắt giữa chừng, BR-06 hoàn tất nốt khi khởi động lại.

| Thao tác | Câu hỏi, đề xuất chờ | Cờ chặn | Phiên đang chạy | Hàng đợi, lịch chạy lại | Code chưa commit |
|---|---|---|---|---|---|
| Kết thúc task | Đóng: "không cần trả lời" | Xoá | Dừng | Xoá | Giữ nguyên, cảnh báo |
| Huỷ | Đóng: "ticket bị huỷ" | Xoá | Dừng | Xoá | Giữ nguyên, cảnh báo |
| Tạm dừng | Giữ, không nhắc | Giữ | Dừng | Xoá | Giữ nguyên |
| Tiếp tục | Hiện lại câu còn mở | Kiểm tra lại | Mở phiên mới nếu cần | Tạo lại nếu cần | Giữ nguyên |
| Đổi trạng thái bằng tay | Hỏi PMO: giữ hay đóng. Đích là done/cancelled thì luôn đóng | Kiểm tra lại | Dừng | Xoá, tạo lại theo trạng thái mới | Giữ nguyên |
| Mở lại, khôi phục | Câu cũ vẫn đóng | Bắt đầu không cờ, rồi kiểm tra lại | Mở phiên mới | Bắt đầu rỗng | Kiểm tra và báo nếu còn |
| Không chốt / Không đồng ý | Đóng câu của vòng trước | Kiểm tra lại | Mở phiên mới | Bắt đầu rỗng | Giữ nguyên |

**BR-12.** Trước khi Kết thúc hoặc Huỷ, hộp xác nhận nêu: số câu hỏi chưa trả lời, số file chưa commit theo repo, gate đã đạt hay chưa. Phải nói rõ code chưa được push.

**BR-13.** devmap không tự xoá code chưa commit khi đóng ticket. Repo còn code của ticket đã đóng thì hiện cảnh báo **ở cấp dự án**, nêu rõ ticket nào để lại.

**BR-14.** Phiên rà code sau "Kết thúc task" ghi kết quả vào mục "Gợi ý sau khi xong", kèm nút tạo ticket mới.

## 6. Case đồng bộ trạng thái

Cột GĐ là giai đoạn bắt buộc phải đạt (mục 10).

### 6.1 Đóng ticket

| Mã | Tình huống | Thao tác | Kết quả phải đạt | GĐ |
|---|---|---|---|---|
| SYNC-01 | Ticket đang có câu hỏi chờ PMO | Kết thúc task | `done`; câu hỏi biến mất khỏi mọi kênh; nội dung cũ trong tài liệu còn nguyên | 1 |
| SYNC-02 | Ticket đang có câu hỏi chờ PMO | Huỷ | `cancelled`; như SYNC-01 | 1 |
| SYNC-03 | SA hoặc Dev đang chạy | Kết thúc task | Phiên dừng; không còn "đang làm"; kết quả đến muộn bị từ chối | 1 |
| SYNC-04 | Có cờ `needs_pmo` hoặc `agent_error` | Kết thúc task | Cờ được xoá; không còn nhắc PMO | 1 |
| SYNC-05 | Có đề xuất chờ PMO đồng ý | Kết thúc task | Đề xuất đóng; không bấm đồng ý được nữa | 1 |
| SYNC-06 | Có lịch thử lại sau 5 phút hoặc chờ hạn mức | Kết thúc task, chờ quá giờ hẹn | Không có phiên nào tự mở | 1 |
| SYNC-07 | Phiên rà code sau khi kết thúc phát hiện vấn đề | Phiên ghi kết quả | Ticket vẫn `done`; chỉ thêm "Gợi ý sau khi xong"; không có câu hỏi chờ PMO | 1 |
| SYNC-08 | Còn 3 file chưa commit | Kết thúc task | Hộp xác nhận nêu 3 file; sau khi đóng, file còn nguyên và dự án có cảnh báo | 1 |
| SYNC-09 | Đang push dở | Kết thúc hoặc Huỷ | Từ chối: "đang push, chờ xong"; không để trạng thái nửa vời | 2 |
| SYNC-10 | Ticket `done` | PMO nhắn hỏi trong ticket | Được trả lời; vẫn `done`; không sinh việc chờ PMO | 2 |

### 6.2 Câu hỏi

| Mã | Tình huống | Thao tác | Kết quả phải đạt | GĐ |
|---|---|---|---|---|
| SYNC-11 | Có 1 câu hỏi mở | Trả lời trên web | Câu hỏi thành `answered`; Telegram và khay hết nhắc; agent chạy tiếp đúng một lần | 2 |
| SYNC-12 | Có 3 câu hỏi mở | Trả lời 1 câu | Hiện "còn 2 câu"; agent chưa chạy | 2 |
| SYNC-13 | Có 3 câu, đã trả lời 1 | "Tiếp tục với phần đã trả lời" | 2 câu còn lại đóng; agent chạy | 2 |
| SYNC-14 | Đã trả lời trên web | Trả lời lại từ tin Telegram cũ | Từ chối, báo đã trả lời; không mở phiên thứ hai | 2 |
| SYNC-15 | `summary.md` có chữ "Câu hỏi chờ PMO" nhưng không có câu hỏi `open` | Mở ticket | Không hiện việc chờ PMO | 2 |
| SYNC-16 | Dữ liệu cũ có câu hỏi trong tài liệu | Nâng cấp phiên bản | Nhập đúng theo BR-09; chạy lại không nhập trùng | 2 |
| SYNC-17 | Ticket đang mở, có câu hỏi thật | Mở ticket | Câu hỏi **vẫn hiện** (chống sửa quá tay) | 1 |

### 6.3 Duyệt và màn hình cũ

| Mã | Tình huống | Thao tác | Kết quả phải đạt | GĐ |
|---|---|---|---|---|
| SYNC-18 | SA cập nhật brief khi PMO đang đọc bản cũ | Bấm Chốt | Từ chối, mời xem phần thay đổi; không chốt bản chưa đọc | 2 |
| SYNC-19 | Hai tab cùng mở một ticket | Chốt ở tab A | Tab B tự đổi thẻ; bấm ở B không có tác dụng lần hai | 2 |
| SYNC-20 | Bấm Chốt hai lần liên tiếp | – | Chỉ một lần chuyển trạng thái, một phiên Dev | 2 |
| SYNC-21 | Chốt trên web và Telegram gần như cùng lúc | – | Một bên thành công, bên kia nhận trạng thái mới | 2 |
| SYNC-22 | Web Chốt, Telegram Không chốt cùng lúc | – | Thao tác tới trước có hiệu lực; bên sau bị từ chối kèm lý do | 2 |
| SYNC-23 | Đang `wait_confirm`, code trên đĩa bị sửa tay | Bấm Duyệt | Không push; gate về `not_run`; nêu lý do | 2 |
| SYNC-24 | Đang `wait_confirm`, nhánh nền có commit mới | – | Về `verify`; thẻ duyệt biến mất ở mọi kênh | 2 |
| SYNC-25 | Hai repo, một repo push được, một repo bị từ chối | Duyệt và push | Chưa `done`; hiện kết quả từng repo; làm tiếp chỉ xử lý repo lỗi | 2 |

### 6.4 Phiên agent và hàng đợi

| Mã | Tình huống | Thao tác | Kết quả phải đạt | GĐ |
|---|---|---|---|---|
| SYNC-26 | Phiên cũ đã bị dừng | Phiên cũ gọi `set_status` hoặc ghi tài liệu | Từ chối, ghi audit; trạng thái không đổi | 2 |
| SYNC-27 | Phiên kết thúc mà không đổi trạng thái và không hỏi | – | Không hiện "đang làm" mãi; áp dụng INV-6 | 2 |
| SYNC-28 | Phiên quá 30 phút | Hết giờ | Hết "đang làm"; hiện giờ thử lại hoặc việc cần PMO | 2 |
| SYNC-29 | Hết hạn mức | – | Hiện "chờ hạn mức, chạy lại lúc …", không báo lỗi | 2 |
| SYNC-30 | Ticket ở `ready`, xếp thứ 2 | Ticket đứng đầu xong | Vị trí và trạng thái cập nhật; chỉ một Dev chạy trong dự án | 2 |
| SYNC-31 | Ticket ở `ready`, repo bị ticket khác giữ | – | Nêu tên ticket đang giữ, không chỉ ghi "chờ" | 2 |
| SYNC-32 | Dev đang chạy | PMO tạm dừng rồi tiếp tục ngay | Chỉ một phiên mới; phiên cũ không ghi được | 2 |

### 6.5 Cờ, môi trường, gate

| Mã | Tình huống | Thao tác | Kết quả phải đạt | GĐ |
|---|---|---|---|---|
| SYNC-33 | Có cờ chặn | Nguyên nhân đã hết | Cờ tự mất; ticket chạy tiếp hoặc nêu bước tiếp theo | 2 |
| SYNC-34 | Gate đạt | Dev sửa thêm một dòng | Gate về `not_run` ở mọi kênh | 2 |
| SYNC-35 | PMO bỏ qua gate | Nhập lý do | `gate_result = unchecked`; nhãn "Chưa kiểm" giữ tới sau `done`; không bao giờ hiện "Đạt" | 1 |
| SYNC-36 | Thiếu JDK, PMO bấm Cài | Cài xong | Cờ môi trường mất; ticket chạy tiếp, không cần bấm thêm | 4 |
| SYNC-37 | Đang cài môi trường | Kết thúc task | Ticket đóng; việc cài hoàn tất hoặc dừng sạch; không mở lại phiên của ticket | 4 |
| SYNC-38 | Hai ticket cùng thiếu một công cụ | Cài ở một ticket | Chỉ cài một lần; cả hai được gỡ chặn | 4 |

### 6.6 Kết nối, khởi động lại, nhiều máy

| Mã | Tình huống | Thao tác | Kết quả phải đạt | GĐ |
|---|---|---|---|---|
| SYNC-39 | Mất SSE, trạng thái đổi trong lúc mất | Kết nối lại | Hiện đúng bản mới, không cần tải lại trang | 2 |
| SYNC-40 | Mất SSE kéo dài | – | Hiện "Mất kết nối, dữ liệu lúc …"; khoá nút đổi trạng thái | 2 |
| SYNC-41 | Sự kiện SSE đến sai thứ tự | – | Không quay về `revision` cũ | 2 |
| SYNC-42 | devmap tắt khi phiên đang chạy | Khởi động lại | Không còn "đang làm" ảo; đưa vào chạy lại hoặc báo PMO | 2 |
| SYNC-43 | devmap tắt khi có hàng đợi và lịch chờ hạn mức | Khởi động lại | Giữ nguyên thứ tự và giờ hẹn; giờ đã qua thì chạy một lần | 2 |
| SYNC-44 | devmap tắt giữa lúc đang Kết thúc task | Khởi động lại | Hoàn tất dọn dẹp; đạt INV-1 | 2 |
| SYNC-45 | Máy B không giữ khoá ghi | Mở ticket | Chỉ xem được; hiện máy đang giữ và giờ cập nhật | 2 |
| SYNC-46 | Máy A đóng ticket, máy B vừa đồng bộ | – | Máy B hết việc chờ PMO của ticket đó; phiên và lịch cũ của B bị huỷ | 2 |

### 6.7 Mở lại và hiển thị

| Mã | Tình huống | Thao tác | Kết quả phải đạt | GĐ |
|---|---|---|---|---|
| SYNC-47 | Ticket `done`, từng có câu hỏi đã đóng | Báo bug | Về `analysis`; câu cũ không hiện lại | 1 |
| SYNC-48 | Ticket `paused`, có câu hỏi mở | Tiếp tục | Câu hỏi hiện lại | 2 |
| SYNC-49 | Đổi trạng thái bằng tay từ `implement` sang `done` | – | Dọn như Kết thúc task; đạt INV-1 | 1 |
| SYNC-50 | Đang gõ dở tin nhắn, ticket đổi trạng thái | – | Chữ đang gõ, tab và vị trí cuộn giữ nguyên | 3 |
| SYNC-51 | Danh sách ticket và trang chi tiết cùng mở | Đổi trạng thái | Cả hai cùng đổi; bộ đếm việc chờ PMO đúng | 2 |
| SYNC-52 | Bấm nút trong tin Telegram cũ của ticket đã đóng | – | Báo ticket đã đóng; không đổi gì | 2 |

## 7. Yêu cầu: màn hình ticket và tài liệu

### 7.1 Màn hình ticket

**BR-15.** Phần đầu luôn trả lời ba câu: đang làm gì, có cần PMO không, tiếp theo là gì.

**BR-16.** Mỗi lúc chỉ hiện một thẻ "Việc cần bạn" với một nút chính. Có nhiều việc thì ghi "còn n việc". Thứ tự ưu tiên: quyết định duyệt → câu hỏi → môi trường → lỗi agent → việc khác.

**BR-17.** Hiển thị theo trạng thái:

| Trạng thái | Dòng chính | Nút chính |
|---|---|---|
| new | Chưa bắt đầu | Phân tích |
| analysis | SA đang phân tích | – |
| wait_approval | Chờ bạn chốt giải pháp | Chốt |
| ready | Chờ tới lượt (vị trí, lý do) | Triển khai, nếu đang ở chế độ tự bấm |
| implement | Dev đang làm: (việc cụ thể) | – |
| verify | Đang kiểm chứng | – |
| wait_confirm | Chờ bạn duyệt kết quả | Duyệt và push |
| done | Đã xong, kèm nhãn "Chưa kiểm" nếu có | Báo bug |
| paused | Tạm dừng | Tiếp tục |
| cancelled | Đã huỷ | Khôi phục |

Nếu `waiting_on` khác `ai`, dòng chính nêu thứ đang chờ thay vì "đang làm". Ví dụ: ở `analysis` mà có câu hỏi mở thì ghi "Chờ bạn trả lời 2 câu hỏi".

**BR-18.** Lý do đứng viết bằng lời thường kèm nút gỡ. Không hiện tên cờ kỹ thuật như `env_unavailable`.

**BR-19.** Chỉ cập nhật phần thay đổi. Brief đang đọc có bản mới thì hiện "Có bản mới [Xem phần thay đổi]", không tự thay.

**BR-20.** Bấm nút thì hiện ngay "Đang xử lý"; chỉ đổi trạng thái khi server xác nhận. Lỗi thì khôi phục nút và nêu lý do.

### 7.2 Bộ tài liệu

| File | Người đọc | Quy định |
|---|---|---|
| `brief.md` | PMO, ở cả hai cổng | Thay `analysis.md`, khoảng 1 trang |
| `plan.md` | Dev | Chỉ các bước kỹ thuật |
| `verify.md` | PMO khi cần bằng chứng | Giữ |
| `summary.md`, `changes.md`, `tests.md` | Agent, devmap | Giữ, ẩn khỏi màn hình duyệt |

**BR-21.** `brief.md` có đúng 5 mục:

```markdown
# <Tên tính năng>

## 1. Tính năng này làm gì
- Hiện tại:
- Sau khi sửa:
- Luồng chính:

## 2. Cần sửa gì
| Chỗ sửa | Hiện tại | Sẽ thành | Vì sao |
|---|---|---|---|

## 3. Case cần lưu ý khi code
| Mã | Case | Phải xử lý thế nào | Nếu bỏ sót | Test |
|---|---|---|---|---|
| AC-1 | | | | Chờ |

## 4. Không làm và phần bị ảnh hưởng

## 5. Cần bạn quyết
```

**BR-22.** Khi lập mục 3, SA rà các nhóm: dữ liệu rỗng hoặc biên, trùng lặp, chạy đồng thời, phân quyền, dữ liệu cũ, dịch vụ ngoài lỗi, rollback. Chỉ ghi nhóm có liên quan.

**BR-23.** Giữ mã `AC-n` để dùng lại phần kiểm evidence. Sau gate, devmap điền cột Test bằng code: Đạt / Lỗi / Chưa kiểm, kèm link evidence. Agent không tự điền cột này.

**BR-24.** Ticket cũ tiếp tục dùng `analysis.md`. Ticket mới dùng `brief.md`. Mọi chỗ đang đọc `analysis.md` (điều kiện chuyển trạng thái, mã bug khi mở lại, lint, ngữ cảnh, Jira) phải hỗ trợ cả hai.

**BR-25.** Khi duyệt lại, chỉ làm nổi phần đổi so với bản PMO đã chốt gần nhất.

## 8. Yêu cầu: sửa nền và môi trường

### 8.1 Sửa nền

**BR-26.** Thống nhất tiêu đề "Chỗ gọi đã kiểm" giữa prompt (`R/prompts/sa.md:36`, `R/prompts/docs-format.md:11`) và code (`P/agent/AgentTools.java:843-844`). Code vẫn chấp nhận tiêu đề cũ cho tài liệu đã có. Thêm test kiểm mọi tiêu đề code đòi hỏi đều có trong prompt.

**BR-27.** Xử lý các mâu thuẫn prompt ở `DEVMAP_CONTEXT.md` mục 4: bỏ SonarQube, `git pull`, worktree, yêu cầu test trước; thống nhất tối đa 2 phương án; thống nhất không sửa plan sau khi chốt.

**BR-28.** Bỏ qua gate phải chọn lý do: thiếu môi trường / repo không có test / test lỗi sẵn / gấp / khác. Mở lại phải ghi loại: bug / bổ sung logic. Huỷ có lựa chọn "Thực ra đã xong", chuyển sang Kết thúc task.

### 8.2 Kiểm tra và cài môi trường

**BR-29.** Kiểm tra môi trường **trước khi mở phiên Dev**, không đợi tới gate.

**BR-30.** Xác định phiên bản từ file của dự án (`pom.xml`, `.nvmrc`, `package.json`...). Không tìm thấy thì hỏi PMO, không đoán.

**BR-31.** Thẻ duyệt nêu: tên, phiên bản, căn cứ, nguồn tải, nơi cài. Nút: Cài / Tôi tự cài / Bỏ qua gate.

| Thiếu | Cách xử lý |
|---|---|
| JDK, Node, Maven, Python | Cài vào `~/.devmap/tools/` sau khi duyệt |
| Thư viện dự án | Cài theo lockfile sau khi duyệt |
| Biến môi trường | Hiện tên biến; PMO nhập giá trị; lưu vào kho khoá hệ điều hành |
| Database, Redis để test | Bật bằng Docker nếu máy có Docker và dự án có cấu hình sẵn |
| Phần mềm cần quyền admin | Chỉ hướng dẫn |

**BR-32.** Việc cài do code của devmap làm. SA và Dev không có công cụ cài đặt. Chỉ cài thứ trong danh sách cho phép, từ nguồn chính thức, có kiểm checksum.

**BR-33.** Công cụ đã cài chỉ áp dụng cho lệnh do devmap chạy. Không sửa `PATH`, `JAVA_HOME` hay cấu hình chung của máy.

**BR-34.** Giá trị biến không xuất hiện trong log, tài liệu, prompt, chat hay git. Form nhập nhắc dùng giá trị **môi trường test**, vì code do Dev viết sẽ đọc được khi gate chạy.

**BR-35.** Cài lỗi thì xoá phần dở, giữ công cụ cũ, nêu lý do và cách tự cài.

## 9. Yêu cầu: mức xử lý và việc không ra code

### 9.1 Mức xử lý

| Mức | Khi nào | Các bước | PMO duyệt |
|---|---|---|---|
| Hỏi | Chỉ cần câu trả lời | analysis → done | Không |
| Tài liệu / Quét | Đầu ra là văn bản | analysis → wait_confirm → done | 1 lần |
| Sửa nhỏ | Ít file, không chạm API, DB, quyền | Brief ngắn → Dev → gate → devmap kiểm tự động → duyệt | 1 lần |
| Sửa thường | Tính năng, đổi logic | Luồng hiện tại | 2 lần |
| Sửa rủi ro | Schema, dữ liệu cũ, bảo mật | Luồng hiện tại + mutation | 2 lần |

**BR-36.** SA đề xuất mức kèm một câu lý do. PMO đổi được bằng một nút.

**BR-37.** Sàn do code giữ: đã sửa code thì phải chạy gate và phải được PMO duyệt trước khi push. Gate không chạy được thì theo BR-28 và mang nhãn "Chưa kiểm".

**BR-38.** Tự nâng mức theo **diff thật**, không theo từ khoá trong văn bản. Không tự hạ mức. Nâng mức thì dừng và báo PMO.

**BR-39.** "Sửa nhỏ" mà bỏ qua gate thì **phải chạy phiên SA kiểm chứng**, để không mất cả hai lớp kiểm tra.

**BR-40.** Tin nhắn trong ticket đang mở: câu hỏi thì chỉ trả lời, không ghi tài liệu, không đổi trạng thái; góp ý nhỏ trong phạm vi đã chốt thì vào Dev; đổi phạm vi hoặc AC thì về SA và cổng 1. Không chắc thì hỏi lại PMO bằng nút chọn.

**BR-41.** Thêm trường `flow: code | assist`, mặc định `code`. Mức Hỏi, Tài liệu và Quét dùng `assist`: không branch, không bắt buộc repo, không gate, không push. Dùng vai SA với prompt riêng, không nạp quy trình code.

### 9.2 Quét, tài liệu, đề xuất

**BR-42.** Sản phẩm lưu ở `output/` của ticket, có phiên bản, xem được trên web.

**BR-43. Quét dự án:** lấy khung từ graph sẵn có, rồi đọc sâu từng module. Kết quả ghi commit đã quét, phần đã đọc và **phần chưa đọc**. Lần sau chỉ quét phần thay đổi.

**BR-44. Tài liệu dự án:** một file tổng quan và mỗi tính năng một file, theo cấu trúc gần với brief. Mỗi nhận định dẫn tới `file:dòng`; chưa chắc thì gắn nhãn. Khi ticket code xong, devmap đề xuất cập nhật file tính năng liên quan.

**BR-45. Đề xuất thay đổi:** mỗi dòng có vấn đề, bằng chứng `file:dòng`, lợi ích, rủi ro, độ lớn và nút Làm / Để sau / Bỏ. Bấm "Làm" tạo ticket code kèm brief nháp. Không tự sửa code.

## 10. Giai đoạn thực hiện

| GĐ | Nội dung | Yêu cầu | Xong khi |
|---|---|---|---|
| 1 | Sửa lỗi đang gặp | BR-11 (phần đóng ticket), 12, 13, 14, 26, 27, 28 | Đạt mọi case GĐ 1 ở mục 6 |
| 2 | Nguồn trạng thái chung | BR-01 đến 10, hoàn tất BR-11 | Đạt mọi case GĐ 2; hàm kiểm INV-1 đến INV-8 chạy trong test và khi khởi động |
| 3 | Màn hình ticket và `brief.md` | BR-15 đến 25 | Đạt SYNC-50; ticket cũ vẫn mở và chạy tiếp được |
| 4 | Môi trường | BR-29 đến 35 | Đạt SYNC-36 đến 38; máy chưa có JDK chạy được gate sau một lần duyệt |
| 5 | Mức xử lý | BR-36 đến 41 | Mỗi mức có một test đi trọn luồng; BR-38 và BR-39 có test |
| 6 | Quét, tài liệu, đề xuất | BR-42 đến 45 | Quét một dự án mẫu, tạo tài liệu, bấm "Làm" ra ticket code |

Ở GĐ 1, câu hỏi còn đọc từ `summary.md`; chỉ cần lọc theo trạng thái ở một chỗ dùng chung phía server. GĐ 2 mới chuyển sang `questions.json`.

**Điều kiện chung cho mọi giai đoạn:**

- `mvn verify` đạt, gồm cả test cũ.
- Dữ liệu ticket cũ đọc được, không mất nội dung.
- Có cách quay lại phiên bản trước; nêu rõ nếu định dạng dữ liệu đã đổi.
- Báo cáo cuối giai đoạn: việc đã làm, danh sách case đạt/chưa đạt, chỗ khác với BRD, phần chưa kiểm.

**Yêu cầu phi chức năng:**

- Màn hình đang kết nối cập nhật trong vòng 1 giây sau khi server đổi trạng thái (đích đề xuất).
- Giữ nguyên: lớp che bí mật, chặn file bí mật, chỉ nghe loopback, giới hạn công cụ theo vai, PMO mới được push.
- Mọi thao tác dọn dẹp tự động có dòng trong `history.md`.

## 11. Điểm cần PMO chốt

| # | Câu hỏi | Mặc định nếu chưa chốt | Cần trước |
|---|---|---|---|
| Q1 | "Sửa nhỏ" có bỏ phiên SA kiểm chứng không? | Có, bật/tắt được; thử khoảng 10 ticket rồi so tỷ lệ mở lại do bug | GĐ 5 |
| Q2 | Sản phẩm phi code lưu ở đâu? | Folder dữ liệu devmap; xuất vào repo khi PMO bấm | GĐ 6 |
| Q3 | Mức "Hỏi" có tự đóng sau khi trả lời không? | Có; nhắn tiếp được mà không cần mở lại | GĐ 5 |
| Q4 | "Kết thúc task" có giữ phiên SA rà code sau đó không? | Giữ, theo BR-14 | GĐ 1 |
| Q5 | Loại môi trường nào làm trước? | JDK, Node, Maven; rồi biến môi trường; rồi Docker | GĐ 4 |

## 12. Rủi ro

| Rủi ro | Cách giảm |
|---|---|
| Lọc quá tay làm mất câu hỏi thật | SYNC-17 bắt buộc đạt |
| Đổi nguồn trạng thái làm hỏng ticket đang chạy | Sao lưu folder dữ liệu trước khi nâng cấp; chuyển đổi chạy lại được |
| `brief.md` ảnh hưởng nhiều điều kiện đang đọc `analysis.md` | BR-24; tìm hết chỗ dùng trước khi sửa |
| Bỏ SA kiểm chứng làm lọt lỗi | BR-37, BR-38, BR-39 và đo theo Q1 |
| Tải hoặc chạy phần mềm không tin cậy | BR-32; luôn cần PMO duyệt |
| Tài liệu dự án cũ dần so với code | Ghi commit; đề xuất cập nhật khi ticket xong |
