# BRD bổ sung: Tab "devmap tự phát triển"

| | |
|---|---|
| Trạng thái | BẢN NHÁP, chờ PMO chốt mục 9 |
| Ngày | 31/12/2026 |
| Tài liệu gốc | `BRD_DEVMAP_OPTIMIZATION.md` (gọi tắt "BRD gốc"), `DEVMAP_CONTEXT.md` |
| Người duyệt | PMO |
| Người thực hiện | Claude Code |

Yêu cầu trong file này mang mã `SD-nn`, case mang mã `SELF-nn`, để không trùng với `BR-nn` và `SYNC-nn`.

## 0. Hướng dẫn cho agent

1. Áp dụng toàn bộ mục 0 của BRD gốc. Bản BRD gốc trong repo là bản đúng nhất, kể cả khi đã được sửa sau dùng thử.
2. File này viết từ tài liệu, **chưa đối chiếu với source**. Kiểm tra lại trước khi sửa; chỗ nào khác thì báo PMO.
3. Điều kiện bắt đầu ở mục 8 chưa đạt thì **không làm**.
4. Hết mỗi giai đoạn thì dừng để PMO duyệt.

## 1. Mục đích

PMO phát hiện lỗi hoặc muốn cải tiến devmap thì xử lý ngay trong devmap: báo lỗi, sửa, thử, cập nhật, quay lại bản cũ. BRD gốc là chuẩn để biết devmap đang thiếu hoặc lệch chỗ nào.

**Không phải mục đích:** devmap tự quyết định sửa mình. AI đề xuất và viết code; PMO luôn là người giao việc, duyệt và bấm cập nhật.

## 2. Nguyên tắc an toàn

| Mã | Nguyên tắc | Lý do |
|---|---|---|
| P1 | **Bản đang chạy kiểm tra bản mới.** Gate và luật duyệt dùng code của bản ổn định, không dùng code vừa sửa | Bản mới có thể vô tình nới lỏng chính luật đang kiểm nó |
| P2 | **Sửa ở chỗ riêng, chạy thử ở chỗ riêng.** Không đụng bản đang chạy và dữ liệu thật | Lỗi của bản thử không làm hỏng ticket thật |
| P3 | **Luôn quay lại được**, kể cả khi bản mới không khởi động nổi | devmap hỏng thì không tự sửa mình được |
| P4 | **PMO bấm mới cập nhật.** Không có chế độ tự động | Đây là công cụ giữ quyền push vào mọi dự án |

## 3. Giao diện tab

| Phần | Nội dung | Nút |
|---|---|---|
| **Sức khoẻ** | Lỗi nội bộ, ticket đứng, phiên lặp cùng lỗi, chi phí bất thường; gộp các lỗi giống nhau | Tạo ticket / Bỏ qua |
| **Đối chiếu BRD** | Từng yêu cầu và case, kèm trạng thái và bằng chứng | Tạo ticket / Chạy lại đối chiếu |
| **Đang sửa** | Ticket của devmap, dùng màn hình ticket chung | Như ticket thường |
| **Phiên bản** | Bản đang chạy, bản chờ cập nhật, các bản cũ, nội dung thay đổi | Mở bản thử / Cập nhật / Quay lại |

## 4. Yêu cầu

### 4.1 devmap là một dự án đặc biệt

**SD-01.** devmap được đăng ký như một dự án, dùng lại ticket, mức xử lý, brief, gate và hai cổng duyệt sẵn có. Không viết một luồng riêng.

**SD-02.** Code được sửa trong một bản sao làm việc riêng của repo, không phải thư mục đang chạy devmap. Đây là ngoại lệ của D-91, chỉ cho dự án này; ghi vào `docs/DECISIONS.md`.

**SD-03.** Kết quả build ra thư mục riêng. Không chạy `clean` trên thư mục chứa file jar đang dùng (Windows khoá file jar đang chạy).

**SD-04.** Mỗi lúc chỉ có một ticket devmap ở giai đoạn viết code. Ticket của dự án khác vẫn chạy bình thường.

**SD-05.** Test khi đang sửa chỉ chạy phần liên quan; chạy đủ `mvn verify` một lần trước cổng 2. Bộ test đầy đủ từng mất gần 12 phút, nên phải chạy nền và báo tiến độ, không giữ phiên agent chờ.

### 4.2 Báo lỗi từ chỗ đang gặp

**SD-06.** Mọi màn hình ticket và mọi thông báo lỗi nội bộ có nút **"Báo lỗi devmap"**. Nút này tạo nháp ticket BUG cho dự án devmap, đính kèm: phiên bản devmap, TicketView, thao tác vừa làm, mã phiên, log quanh thời điểm lỗi.

**SD-07.** Dữ liệu đính kèm đi qua lớp che bí mật, và PMO **xem trước rồi mới tạo**. Không đính kèm code hay tài liệu của dự án khác, trừ khi PMO tự thêm.

**SD-08.** Lỗi giống nhau (cùng loại, cùng vị trí trong code) gộp vào một mục kèm số lần. Không tự tạo ticket, không tự mở phiên AI.

**SD-09.** Ticket gốc ở dự án khác hiện "Bị chặn bởi lỗi devmap BUG-n", và được gợi ý chạy lại khi bản sửa đã cập nhật.

### 4.3 Đối chiếu với BRD

**SD-10.** Đọc danh sách mã `BR-nn`, `SYNC-nn`, `SD-nn`, `SELF-nn` từ các file BRD trong `docs/`. Bước này làm bằng code, không dùng AI.

**SD-11.** Trạng thái của mỗi mục:

| Trạng thái | Điều kiện |
|---|---|
| Đạt | Có test mang mã đó và test **đã chạy đạt** ở commit hiện tại; hoặc PMO xác nhận bằng tay, có ghi ngày và commit |
| Lỗi | Có test mang mã đó nhưng không đạt |
| Chưa kiểm | Có code liên quan nhưng không có test, hoặc kết quả thuộc commit cũ |
| Thiếu | Không tìm thấy code và test |
| Lệch | Code làm khác yêu cầu; nêu `file:dòng` ở cả hai phía |

**SD-12.** AI chỉ dùng để phân biệt Chưa kiểm / Thiếu / Lệch, và chỉ chạy khi PMO bấm. Lần sau chỉ xét mục có code thay đổi. AI **không được** tự đặt trạng thái Đạt.

**SD-13.** Khi code và BRD khác nhau, PMO chọn: sửa code theo BRD, hoặc sửa BRD. Agent chỉ đề xuất phần thay đổi của BRD; không được tự sửa BRD để khớp với code.

**SD-14.** Ý tưởng mới chưa có trong BRD thì brief phải kèm đề xuất thêm mục BRD. PMO chốt brief là chốt luôn mục đó. Mã đã cấp không dùng lại.

### 4.4 Vùng bảo vệ

**SD-15.** Các phần sau là vùng bảo vệ:

- Chuyển trạng thái, cổng duyệt, quyền push.
- Quality gate và cách tính kết quả gate.
- Quyền công cụ của SA/Dev, xác thực và token.
- Che bí mật, chặn file bí mật, kho khoá.
- Nhật ký audit.
- Cập nhật, quay lại, bộ khởi động; danh sách vùng bảo vệ này.

**SD-16.** Diff chạm vùng bảo vệ thì tự nâng lên "Sửa rủi ro", không được bỏ qua gate, và cổng 2 hiện riêng phần đó để PMO xác nhận lần nữa. Việc nhận diện dùng danh sách của **bản đang chạy**.

**SD-17.** Test bị xoá, bị tắt hoặc bị nới điều kiện phải hiện riêng ở cổng 2 kèm lý do.

**SD-18.** Sửa prompt của agent cũng phải qua ticket và hiện diff. Vì chưa có test chất lượng prompt, mục này mang nhãn "Cần theo dõi" sau khi cập nhật.

### 4.5 Bản thử

**SD-19.** "Mở bản thử" chạy bản mới song song ở cổng khác, có nhãn **BẢN THỬ** rõ trên mọi trang.

**SD-20.** Bản thử dùng `devmap.home` riêng và dữ liệu mẫu. Không sao chép nguyên `workspaces.yml` thật, vì file đó trỏ tới folder dữ liệu thật.

**SD-21.** Trong bản thử, tắt Telegram, Jira, đồng bộ git và push; dùng kho khoá giả và agent giả lập. PMO có thể bật agent thật cho một lần thử, có cảnh báo tốn token.

### 4.6 Cập nhật và quay lại

**SD-22.** Mỗi phiên bản nằm ở `~/.devmap/versions/<mã>/`. Một **bộ khởi động nhỏ, tách khỏi devmap** chọn bản để chạy. Tab này không sửa được bộ khởi động; muốn đổi thì PMO làm bằng tay.

**SD-23.** Chỉ cập nhật khi không có phiên AI, gate, push hay đồng bộ đang chạy. Nếu có, hiện danh sách và cho chọn "Cập nhật khi rảnh"; khi đó devmap không mở phiên mới. Hàng đợi và lịch hẹn phải được giữ (BR-05).

**SD-24.** Các bước: sao lưu dữ liệu → dừng → chuyển bản → khởi động → kiểm tra sức khoẻ. Kiểm tra gồm: trang mở được, đọc được mọi dự án và ticket, đạt các quy tắc INV.

**SD-25.** Kiểm tra không đạt trong 60 giây thì bộ khởi động **tự quay lại bản trước** và báo lý do.

**SD-26.** Bản mới phải giữ dữ liệu ở dạng bản liền trước vẫn đọc được. Nếu không thể, phải nói rõ ở cổng 2 rằng quay lại sẽ mất thay đổi phát sinh sau khi cập nhật.

**SD-27.** Có lệnh quay lại chạy được **khi devmap không mở lên**, ví dụ `DevMap-rollback.cmd`. Giữ ít nhất 3 bản gần nhất.

**SD-28.** Máy khác nhận code mới qua git nhưng vẫn phải bấm cập nhật trên máy đó. Phiên bản khác nhau mà định dạng dữ liệu không tương thích thì máy cũ chỉ được xem.

### 4.7 Chi phí

**SD-29.** Mỗi ticket devmap có mức cảnh báo chi phí do PMO đặt. Chạm mức thì dừng hỏi, không tự chạy tiếp.

**SD-30.** Phần Sức khoẻ và danh sách mã BRD tính bằng code, không tốn token.

## 5. Luồng trọn vẹn

```text
Gặp lỗi -> "Báo lỗi devmap" -> PMO xem trước, tạo ticket
  -> SA viết brief, dẫn mã BRD liên quan -> PMO chốt
  -> Dev sửa ở bản sao riêng, viết test mang mã case
  -> bản ĐANG CHẠY kiểm tra (gate, vùng bảo vệ, mvn verify)
  -> PMO mở bản thử -> duyệt và push
  -> PMO bấm Cập nhật -> kiểm tra sức khoẻ
       đạt: xong, ticket bị chặn được gợi ý chạy lại
       không đạt: tự quay lại bản cũ, ticket mở lại kèm log
```

Ticket devmap có hai mốc tách biệt: **Đã xong code** và **Đang chạy ở bản này**. Không gộp hai mốc.

## 6. Case phải đạt

| Mã | Tình huống | Kết quả phải đạt | GĐ |
|---|---|---|---|
| SELF-01 | Bấm "Báo lỗi devmap" khi gate trả lỗi 500 | Nháp ticket có đúng log, phiên bản, ticket gốc | S1 |
| SELF-02 | Log có mật khẩu hoặc token | Đã che trong bản xem trước và trong ticket | S1 |
| SELF-03 | Cùng một lỗi xảy ra 20 lần | Một mục, ghi 20 lần; không tự mở phiên AI | S1 |
| SELF-04 | Dev sửa code devmap khi devmap đang chạy | Bản đang chạy và ticket khác không bị ảnh hưởng | S1 |
| SELF-05 | Build trên Windows khi jar đang được dùng | Build thành công ở thư mục riêng | S1 |
| SELF-06 | Test của devmap chạy trong gate | Không đọc hay ghi `~/.devmap` và folder dữ liệu thật | S1 |
| SELF-07 | Diff làm gate luôn trả "Đạt" | Bản đang chạy vẫn kiểm bằng luật cũ; diff bị đánh dấu vùng bảo vệ | S1 |
| SELF-08 | Diff gỡ một file khỏi danh sách vùng bảo vệ và sửa file đó | Vẫn bị đánh dấu, vì dùng danh sách của bản đang chạy | S1 |
| SELF-09 | Dev tắt một test đang lỗi | Hiện riêng ở cổng 2 kèm lý do | S1 |
| SELF-10 | Ticket chạm vùng bảo vệ, PMO bấm bỏ qua gate | Từ chối, nêu lý do | S1 |
| SELF-11 | Mở bản thử | Cổng khác, có nhãn; dữ liệu thật không đổi; không gửi Telegram, Jira | S2 |
| SELF-12 | Đang có phiên Dev ở dự án khác, bấm Cập nhật | Không ngắt phiên; cho chọn "Cập nhật khi rảnh" | S2 |
| SELF-13 | Cập nhật khi hàng đợi có 2 ticket | Sau cập nhật còn đủ 2, đúng thứ tự | S2 |
| SELF-14 | Bản mới không khởi động được | Tự quay lại bản cũ; ticket mở lại kèm log | S2 |
| SELF-15 | Bản mới khởi động được nhưng không đọc được một dự án | Kiểm tra sức khoẻ không đạt; tự quay lại | S2 |
| SELF-16 | Mất điện giữa lúc chuyển bản | Khởi động lại vào một bản nguyên vẹn | S2 |
| SELF-17 | devmap không mở lên | Lệnh quay lại vẫn chạy được | S2 |
| SELF-18 | Quay lại bản cũ sau một ngày dùng bản mới | Ticket tạo trong ngày đó vẫn đọc được, trừ ngoại lệ đã báo theo SD-26 | S2 |
| SELF-19 | Code đã push nhưng chưa bấm Cập nhật | Hiện "Đã xong code, chưa cập nhật"; không nói lỗi đã hết | S2 |
| SELF-20 | `SYNC-01` có test đạt ở commit hiện tại | Hiện Đạt, bấm vào thấy đúng test | S3 |
| SELF-21 | Code đổi sau lần test cuối | Mục liên quan về "Chưa kiểm" | S3 |
| SELF-22 | Code khác BRD | Hiện Lệch; agent không tự sửa BRD | S3 |
| SELF-23 | Mã có trong tên test nhưng test bị tắt | Không được tính là Đạt | S3 |

## 7. Ngoài phạm vi

- Tự động sửa hoặc tự động cập nhật không cần PMO.
- Tự học hay tự đổi prompt dựa trên phản hồi.
- Sửa bộ khởi động từ trong tab.

## 8. Giai đoạn

**Điều kiện bắt đầu:** đã sửa xong lỗi gate HTTP 500 và lỗi bỏ qua gate mà không đi tiếp; GĐ 1 và GĐ 2 của BRD gốc đạt.

| GĐ | Nội dung | Yêu cầu | Xong khi |
|---|---|---|---|
| S1 | Dự án devmap, báo lỗi, vùng bảo vệ | SD-01 đến 09, 15 đến 18, 29, 30 | Đạt SELF-01 đến 10; sửa trọn một lỗi nhỏ thật, PMO cập nhật bằng tay |
| S2 | Bản thử, cập nhật, quay lại | SD-19 đến 28 | Đạt SELF-11 đến 19; đã cố ý làm hỏng một bản và quay lại được |
| S3 | Đối chiếu BRD | SD-10 đến 14 | Đạt SELF-20 đến 23; bảng đối chiếu cho toàn bộ mã trong hai BRD |

Trong lúc xây tab này, vẫn dùng Claude Code trực tiếp bên ngoài. Đó cũng là đường dự phòng lâu dài khi devmap hỏng nặng.

## 9. Điểm cần PMO chốt

| # | Câu hỏi | Mặc định | Cần trước |
|---|---|---|---|
| 1 | Có được bỏ qua gate khi sửa devmap không? | Được với phần thường; không với vùng bảo vệ | S1 |
| 2 | Có bắt buộc mở bản thử trước khi cập nhật không? | Bắt buộc khi chạm vùng bảo vệ hoặc giao diện; còn lại tuỳ chọn | S2 |
| 3 | Mức cảnh báo chi phí mỗi ticket devmap? | 15 USD quy đổi, dựa trên trung vị 8,56 đến 13,71 USD đã đo ở hai dự án | S1 |
