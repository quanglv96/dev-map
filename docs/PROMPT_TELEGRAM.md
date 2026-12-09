# Bổ sung tính năng: Chế độ "Ra ngoài" qua Telegram bot

> Dán file này cho agent trong repo `devmap/`. Agent đã có `CLAUDE.md`, `docs/SRS.md` và các file `docs/CHANGE-*.md`.

## 0. Trước khi code
1. Đọc lại `CLAUDE.md`, `docs/SRS.md`, `docs/DECISIONS.md`, `docs/CHANGE-*.md` (đặc biệt CHANGE-CR04, CHANGE-ROOM, CHANGE-TRAY, CHANGE-SYNC).
2. **Khảo sát source hiện tại**: máy trạng thái ticket và các thao tác của PMO (chốt, không chốt, trả lời câu hỏi, chọn phương án, tạm dừng…), luồng sự kiện SSE, `NotificationPolicy` và `TrayNotifier`, kho khóa, khóa mềm đồng bộ, lớp lọc bí mật, `history.md`. Không giả định; bám theo code đang có.
3. **Đọc tài liệu chính thức của Telegram Bot API** cho các phương thức dùng tới (`getUpdates`, `sendMessage`, `editMessageText`, `editMessageReplyMarkup`, `answerCallbackQuery`, `deleteMessage`, inline keyboard, `ForceReply`, giới hạn `callback_data`, xử lý lỗi 429 `retry_after`). Không đoán; ghi lại vào `docs/DECISIONS.md`.
4. Viết kế hoạch ngắn rồi làm luôn.

## 1. Mục tiêu và phạm vi
Khi PMO không ngồi ở máy, bật **chế độ Ra ngoài**. Trong chế độ này, DevMap gửi lên Telegram các việc cần PMO, PMO trả lời và quyết định ngay trên Telegram.

Các quy tắc đã chốt:
1. **Chỉ dùng Telegram khi chế độ Ra ngoài đang bật.** Chế độ tắt thì DevMap không gửi gì lên Telegram.
2. **Câu trả lời trên Telegram chính là câu trả lời của PMO**, xử lý y hệt thao tác trên máy. Khi PMO quay lại máy **không có bản tóm tắt, không hiện nhật ký**.
3. **PMO phản hồi trên máy thì chế độ tự tắt.**
4. Bật chế độ bằng **một trong hai cách**: mã hiển thị trên máy, hoặc lệnh `/away <PIN>` từ Telegram.
5. **Push code không làm được từ Telegram** (mặc định).
6. Giao diện trên Telegram dùng **nút bấm (inline keyboard) có lật trang** thay cho dropdown, và **form hỏi từng bước** trong chat. Mini App để phase sau, ngoài phạm vi prompt này.

## 2. Cơ chế kỹ thuật
- `devmap.jar` gọi **Telegram Bot API** bằng `java.net.http.HttpClient`, qua proxy hệ thống nếu có.
- DevMap chạy ở localhost nên **không dùng webhook**; nhận tin bằng **long polling `getUpdates`**.
- Module riêng `telegram` theo Controller → Service → Repository: `TelegramClient`, `AwayModeService` (trạng thái chế độ, phiên, xác thực), `TelegramNotifier` (cài đặt kênh thông báo, dùng lại `NotificationPolicy`), `TelegramCommandRouter` (lệnh, nút bấm, form), `StallWatchdog` (phát hiện task đứng).
- Mọi thao tác PMO từ Telegram gọi **đúng service** mà giao diện trên máy đang gọi. Không viết đường xử lý riêng.

## 3. Yêu cầu chức năng

### 3.1 Cấu hình một lần
| Mã | Yêu cầu |
|---|---|
| FR-187 | Màn hình **Cấu hình máy → Telegram** (cấu hình theo máy, không theo dự án; một chế độ Ra ngoài áp dụng cho mọi dự án đang chạy trên máy). |
| FR-188 | **Bot token**: ô mật khẩu, lưu kho khóa, sau khi lưu chỉ hiện "đã lưu" và nút Thay. **Chat ID của admin**: nhập tay, hoặc nút **Lấy chat ID** (DevMap nghe trong 2 phút, admin gửi một tin bất kỳ cho bot, DevMap hiện chat ID và tên tài khoản để PMO xác nhận). Lưu cấu hình máy. |
| FR-189 | Nút **Gửi thử**: bot gửi một tin tới admin. Báo lỗi dễ hiểu nếu token sai, admin chưa bấm Start bot, hoặc không có mạng. |
| FR-190 | **Tên máy** hiển thị trong tin nhắn (mặc định tên máy tính), để phân biệt khi có nhiều máy. |
| FR-191 | **PIN bật từ xa**: công tắc "Cho phép bật bằng `/away <PIN>`" (mặc định bật sau khi đặt PIN) và ô đặt PIN (6–8 chữ số, nhập hai lần). Chỉ lưu **hash có salt** (ví dụ PBKDF2/bcrypt) trong kho khóa hoặc cấu hình máy, không lưu PIN gốc. Nút Đổi PIN. |
| FR-192 | Tuỳ chọn khác: mức gửi theo loại sự kiện (Ngay / Bản tin / Tắt), chu kỳ bản tin (mặc định 30 phút), ngưỡng task đứng (mặc định 15 phút), giờ yên lặng (gửi không âm báo), giữ máy không ngủ khi DevMap chạy (mặc định tắt, xem FR-196), gửi dòng xác nhận khi tự tắt chế độ (mặc định bật), thời hạn mã xác thực (mặc định 5 phút). |

### 3.2 Trạng thái chế độ và phiên
| Mã | Yêu cầu |
|---|---|
| FR-193 | Ba trạng thái: `OFF`, `PAIRING` (đang chờ nhập mã), `ON`. Hiển thị trên giao diện (thanh trên cùng) và biểu tượng khay hệ thống. |
| FR-194 | Mỗi lần chuyển sang `ON` tạo một **phiên** (`session_id` ngẫu nhiên). Mọi nút bấm gửi lên Telegram gắn với phiên. Chuyển sang `OFF` thì phiên kết thúc và **mọi nút của phiên đó mất hiệu lực**. |
| FR-195 | Khi `OFF`, DevMap **giữ một kết nối nghe tối thiểu** chỉ để nhận `/away <PIN>` từ chat ID của admin (nếu tính năng PIN bật). Mọi tin khác từ admin được đánh dấu đã đọc và trả lời một dòng "Chế độ ra ngoài đang tắt. Gửi /away <PIN> để bật."; tin từ chat khác bị bỏ qua, không trả lời. Khi `OFF`, **không gửi** bất kỳ thông báo sự kiện nào. Tắt tính năng PIN thì khi `OFF` không nghe Telegram. |
| FR-196 | Khi `ON`, DevMap ngăn máy ngủ (cách theo từng hệ điều hành, không cần quyền admin); về `OFF` thì bỏ. Tuỳ chọn "giữ máy không ngủ khi DevMap chạy" giúp lệnh `/away` từ xa vẫn dùng được; giao diện ghi rõ: máy ngủ hoặc tắt thì không bật từ xa được. |
| FR-197 | Khi DevMap khởi động, **bỏ toàn bộ tin đang chờ** của bot (đẩy offset qua update mới nhất) để không xử lý lệnh cũ. |
| FR-198 | Nhiều máy cùng cấu hình một bot: chỉ máy đang giữ khóa mềm đồng bộ mới được bật chế độ và gửi tin; máy khác nhận `/away` thì không phản hồi. Tin nhắn luôn ghi tên máy. |

### 3.3 Bật chế độ – Cách 1: mã hiển thị trên máy
| Mã | Yêu cầu |
|---|---|
| FR-199 | PMO bấm **Ra ngoài** (thanh trên cùng, menu khay, phím tắt cấu hình được). DevMap chuyển `PAIRING`, sinh **mã 6 chữ số ngẫu nhiên** (nguồn ngẫu nhiên an toàn), hiện **popup trên máy**: mã, đồng hồ đếm ngược, nút Huỷ. **Mã không bao giờ được gửi qua Telegram.** |
| FR-200 | Cùng lúc, bot gửi admin: "🔐 DevMap trên máy *<tên máy>* yêu cầu bật chế độ ra ngoài. Nhập mã đang hiển thị trên máy." kèm `ForceReply`. |
| FR-201 | Admin nhập mã. Đúng mã, còn hạn, đúng chat ID → `ON`: popup đóng với dòng "Đã kết nối Telegram"; bot sửa tin yêu cầu thành "✅ Đã bật chế độ ra ngoài" và xoá tin chứa mã admin vừa gửi; bắt đầu gửi việc đang chờ (FR-207). |
| FR-202 | Sai mã: tối đa 3 lần, mỗi lần báo số lần còn lại; quá 3 lần hoặc hết hạn thì huỷ, về `OFF`, popup báo lý do. PMO bấm Huỷ trên popup thì bot sửa tin yêu cầu thành "Đã huỷ". |

### 3.4 Bật chế độ – Cách 2: `/away <PIN>` từ Telegram
| Mã | Yêu cầu |
|---|---|
| FR-203 | Admin gửi `/away 123456`. DevMap so với hash PIN. Đúng → `ON`, tạo phiên, **xoá tin chứa PIN** khỏi chat, bot trả "✅ Đã bật chế độ ra ngoài trên *<tên máy>*", gửi việc đang chờ. |
| FR-204 | Trên máy hiện **dải thông báo cố định** "Chế độ ra ngoài được bật từ Telegram lúc HH:mm" (để biết nếu không phải mình bật) và mục trong nhật ký bảo mật. |
| FR-205 | Sai PIN: xoá tin chứa PIN sai, báo "PIN không đúng". Sai **5 lần trong 30 phút** thì khoá bật từ xa trong 30 phút, bot báo thời gian mở khoá, trên máy hiện cảnh báo. Lệnh `/away` không kèm PIN thì hướng dẫn cú pháp. |

### 3.5 Tắt chế độ
| Mã | Yêu cầu |
|---|---|
| FR-206 | Tự chuyển `OFF` khi PMO **phản hồi trên máy**: gửi tin trong room; bấm bất kỳ nút quyết định nào; tạm dừng, tiếp tục, huỷ, đổi mức rủi ro, báo bug, bổ sung logic; sửa tài liệu ticket; chạy lệnh CLI có thay đổi dữ liệu. **Không** tự tắt khi chỉ mở trang, xem, cuộn, rê chuột, gõ phím ở ứng dụng khác, hay khi thao tác từ Telegram. Ngoài ra tắt bằng `/back` trên Telegram hoặc nút Tắt trên máy. |
| FR-207 | Khi chuyển `OFF`: sửa mọi tin còn nút chưa xử lý của phiên thành "Đã chuyển về máy tính" và bỏ nút; gửi một dòng "Đã tắt chế độ ra ngoài vì bạn thao tác trên máy." (nếu tắt do thao tác trên máy và tuỳ chọn đang bật) hoặc "Đã tắt chế độ ra ngoài." (do `/back`); kết thúc phiên; bỏ ngăn máy ngủ; thông báo quay về popup khay hệ thống. **Không gửi bản tóm tắt** và trên máy **không hiện nhật ký** những gì đã làm qua Telegram. |

### 3.6 Sự kiện gửi lên Telegram (chỉ khi `ON`)
| Mã | Yêu cầu |
|---|---|
| FR-208 | Ngay khi chuyển `ON`: gửi **mỗi việc đang chờ PMO** ở mọi dự án thành một tin có nút (sắp xếp chờ lâu nhất trước). Không có việc nào thì gửi "Không có việc nào đang chờ bạn". |
| FR-209 | **Câu hỏi cần PMO** (`needs_pmo` loại câu hỏi, `Q-n` của SA, câu hỏi định tuyến không chắc chắn trong room): tin gồm câu hỏi, bối cảnh tối đa 3 dòng, các phương án SA đưa ra thành nút, nút **Trả lời khác ✏️**, nút **Tóm tắt task**. |
| FR-210 | **Cổng và yêu cầu bỏ qua cổng**: chốt giải pháp (tóm tắt, mức rủi ro, repo, AC thay đổi so với lần trước; nút Chốt / Không chốt), duyệt kết quả (AC đạt, số test, thay đổi ngoài AC; nút **Duyệt khi tôi quay lại** / Không đồng ý), bỏ qua bước kiểm chứng do môi trường (`env_unavailable`; nút Thử lại / Bỏ qua bước này), chọn task làm trước (`file_overlap`), chọn phương án khi SA và Dev bất đồng, đẩy lên Jira (nếu dự án bật Jira; nút Đẩy / Bỏ qua, không sửa cây được trên Telegram). |
| FR-211 | **Task đứng**: `StallWatchdog` kiểm tra mỗi 5 phút; task bị coi là đứng khi: đang ở trạng thái AI xử lý, không có phiên agent nào chạy, không có sự kiện chờ trong hàng đợi, không có cờ chờ PMO, kéo dài quá ngưỡng. Tin gồm trạng thái, lần hoạt động cuối, chẩn đoán ngắn (agent dừng không báo lỗi / hàng đợi kẹt / chờ phụ thuộc), nút **Chạy tiếp**, **Giao SA xem lại**, **Tạm dừng task**, **Bỏ qua 1 giờ**. Watchdog chạy cả khi chế độ `OFF` (để báo trên máy), chỉ gửi Telegram khi `ON`. |
| FR-212 | **Đổi trạng thái**: theo mức cấu hình; mặc định gộp vào **bản tin** định kỳ (mỗi task một dòng: mã, tên, trạng thái cũ → mới). Không có thay đổi thì không gửi bản tin. |
| FR-213 | Gộp nhiều sự kiện của cùng ticket trong 1 phút thành một tin. Giờ yên lặng: chỉ gửi mức Ngay, không âm báo. |

### 3.7 Giao diện trên Telegram
| Mã | Yêu cầu |
|---|---|
| FR-214 | **Gắn đúng task**: dòng đầu mọi tin là `<biểu tượng mức> [<dự án>] <mã ticket> · <tên>`. Biểu tượng: 🔴 bị chặn, 🟡 chờ quyết, ⚪ thông tin. |
| FR-215 | **Chọn kiểu dropdown**: lựa chọn là inline keyboard, tối đa 6 lựa chọn mỗi trang, có nút ‹ › khi nhiều hơn. Bấm chọn thì tin được sửa lại để hiện lựa chọn đã chọn và bỏ nút; luôn gọi `answerCallbackQuery` để Telegram không quay vòng chờ. |
| FR-216 | **Form trả lời nhiều bước**: ví dụ "Không chốt" → nhập góp ý (bắt buộc, `ForceReply`) → xem lại → **Gửi / Sửa / Huỷ**; "Trả lời khác" → nhập câu trả lời → xem lại → Gửi. Form có thời hạn 30 phút; hết hạn thì huỷ và báo. Mỗi lúc chỉ một form đang mở; mở form mới khi form cũ chưa xong thì hỏi có bỏ form cũ không. |
| FR-217 | **Trả lời (reply) vào một tin của bot** thì nội dung được gửi vào room của ticket đó như tin nhắn của PMO (bộ định tuyến room quyết định SA hay Dev nhận, như trên máy). |
| FR-218 | Lệnh: `/away <PIN>`, `/back`, `/task` (chọn dự án → chọn ticket, nhóm "Cần bạn" lên đầu → chọn hành động: Hỏi SA, Hỏi Dev, Tạm dừng, Tiếp tục, Xem tóm tắt), `/ask <mã ticket> <nội dung>`, `/pending` (gửi lại danh sách việc đang chờ), `/help`. Đăng ký danh sách lệnh với bot để Telegram gợi ý. |
| FR-219 | **Tóm tắt task** (nút hoặc lệnh): trạng thái hiển thị, mục Tóm tắt của analysis.md, việc đang chờ, tối đa 10 dòng. |

### 3.8 Tương đương với thao tác trên máy
| Mã | Yêu cầu |
|---|---|
| FR-220 | Mỗi thao tác từ Telegram gọi đúng service như trên máy, qua cùng kiểm tra quyền, bảng chuyển trạng thái và bất biến của CR-04. Kết quả trong room hiển thị **giống hệt** thao tác trên máy (tin nhắn PMO bình thường, thẻ đã xử lý), **không** có nhãn "từ Telegram". |
| FR-221 | `history.md` và nhật ký kiểm toán ghi thêm trường `source: telegram` (dữ liệu, không hiển thị trên giao diện thường). |
| FR-222 | Thao tác trên máy và trên Telegram cho cùng một quyết định: bên tới trước được thực hiện; bên sau bị từ chối do phiên bản trạng thái đã đổi, Telegram nhận "Đã được xử lý", tin cũ được sửa và bỏ nút. |

### 3.9 Thao tác được phép từ Telegram
| Thao tác | Mặc định |
|---|---|
| Trả lời câu hỏi, chọn phương án | Được |
| Chốt / Không chốt giải pháp | Được |
| Không đồng ý kết quả (kèm góp ý) | Được |
| Bỏ qua bước kiểm chứng do môi trường lỗi (bắt buộc lý do, ghi vào verify.md) | Được |
| Chọn task làm trước khi trùng file | Được |
| Tạm dừng, tiếp tục, chạy tiếp task đứng, giao SA xem lại | Được |
| Gửi câu hỏi vào room (`/ask`, reply) | Được |
| Đẩy lên Jira (không sửa cây) | Được, nếu dự án bật Jira |
| **Duyệt kết quả và push code** | **Không**. Nút "Duyệt khi tôi quay lại" chỉ gắn cờ nhắc; khi PMO mở ticket trên máy, thẻ duyệt hiện đầu tiên. Cấu hình `telegram.allow_push` (mặc định `false`); nếu bật thì bắt buộc nhập PIN trong form trước khi push |
| Huỷ task, đổi mức rủi ro, đổi cấu hình, truy vấn DB, mọi thao tác xoá | Không |

## 4. An toàn
- Chỉ xử lý update từ **đúng chat ID của admin, chat riêng**. Mọi chat khác bị bỏ qua, ghi nhật ký bảo mật (không ghi nội dung).
- `callback_data` chỉ chứa **mã tham chiếu ngắn** trỏ tới bản ghi phía DevMap gồm (phiên, dự án, ticket, hành động, phiên bản trạng thái, hạn dùng 24 giờ). Bấm nút: kiểm phiên còn hiệu lực, chưa hết hạn, phiên bản trạng thái chưa đổi; sai thì báo "Đã thay đổi, xem lại" và không làm gì.
- Mã xác thực và PIN: không ghi log, không gửi qua Telegram, xoá tin chứa chúng sau khi xử lý; giới hạn số lần thử như FR-202, FR-205.
- **Nội dung gửi lên Telegram tối thiểu và đã che bí mật**: tóm tắt, mã AC, tên repo. Không gửi code, diff, kết quả truy vấn DB, log, đường dẫn máy, nội dung `.env`. Chat bot Telegram không mã hoá đầu cuối, ghi rõ điều này trong hướng dẫn sử dụng.
- Lỗi 429: chờ đúng `retry_after`. Mất mạng: hàng đợi gửi lại; tin quá 1 giờ chưa gửi được thì bỏ, khi có mạng gửi `/pending` thay thế.
- Nhật ký bảo mật: bật/tắt chế độ (cách nào, lúc nào), thử mã/PIN sai, khoá bật từ xa.

## 5. Kiểm thử
Dùng **Telegram API giả lập** (WireMock hoặc server HTTP giả) cho test tự động, cộng một lượt kiểm thủ công với bot thật.

- [ ] **AC-99 Cấu hình**: lấy chat ID, gửi thử, token sai báo lỗi dễ hiểu; token và PIN không có trong file cấu hình hay log, PIN chỉ lưu dạng hash.
- [ ] **AC-100 Chỉ khi bật**: chế độ `OFF` → phát sinh câu hỏi, cổng, task đứng, đổi trạng thái: không có `sendMessage` nào; chỉ nghe `/away`.
- [ ] **AC-101 Cách 1**: bấm Ra ngoài → popup có mã, bot gửi yêu cầu không chứa mã; nhập đúng → `ON`, tin chứa mã bị xoá, việc đang chờ được gửi; sai 3 lần → về `OFF`; hết 5 phút → huỷ.
- [ ] **AC-102 Cách 2**: `/away <PIN đúng>` → `ON`, tin PIN bị xoá, máy hiện dải thông báo; sai 5 lần trong 30 phút → khoá 30 phút; tắt tính năng PIN thì `/away` không có tác dụng và khi `OFF` không nghe Telegram.
- [ ] **AC-103 Bỏ tin cũ**: tin gửi cho bot trong lúc DevMap tắt không được xử lý khi DevMap khởi động lại.
- [ ] **AC-104 Tự tắt**: đang `ON`, PMO gửi tin trong room trên máy → `OFF`, tin còn nút được sửa và bỏ nút, có đúng một dòng xác nhận, không có bản tóm tắt; PMO chỉ mở và cuộn trang → vẫn `ON`.
- [ ] **AC-105 Tương đương**: trả lời Q-2 và Không chốt (kèm góp ý) từ Telegram → trạng thái, kích hoạt SA, tài liệu giống hệt khi làm trên máy; room hiển thị như tin của PMO, không có nhãn Telegram; `history.md` có `source: telegram`.
- [ ] **AC-106 Gắn task**: reply vào tin của LB-231 → nội dung vào room LB-231; `/task` chọn được dự án, ticket, hành động; `/ask NYX-12 …` vào đúng room.
- [ ] **AC-107 Dropdown và form**: 9 lựa chọn hiển thị 2 trang có ‹ ›; chọn xong tin được sửa, nút biến mất; form Không chốt bắt buộc góp ý, có bước xem lại, hết 30 phút tự huỷ.
- [ ] **AC-108 Nút cũ**: bấm nút của phiên trước, nút đã hết hạn, hoặc nút của quyết định đã xử lý trên máy → bị từ chối, không có thay đổi trạng thái.
- [ ] **AC-109 Task đứng**: giả lập agent dừng không báo lỗi → sau ngưỡng có tin task đứng với chẩn đoán; bấm Chạy tiếp → agent chạy lại; "Bỏ qua 1 giờ" không báo lại trong 1 giờ.
- [ ] **AC-110 Push**: trên Telegram không có nút push; "Duyệt khi tôi quay lại" chỉ gắn cờ; bật `allow_push` thì bắt buộc PIN trước khi push.
- [ ] **AC-111 Bí mật**: sự kiện có chuỗi giống token, đường dẫn máy, đoạn code → nội dung gửi Telegram đã che hoặc lược bỏ.
- [ ] **AC-112 Hai máy**: chỉ máy giữ khóa mềm phản hồi `/away` và gửi tin; tin luôn có tên máy.
- [ ] **AC-113 Chống làm phiền**: 4 sự kiện cùng ticket trong 1 phút ra 1 tin; đổi trạng thái vào bản tin 30 phút; giờ yên lặng không âm báo.

## 6. Bàn giao
- Code, test, Telegram giả lập trong test.
- Cập nhật `docs/USER_GUIDE.md` (mục "Chế độ ra ngoài": tạo bot với BotFather, lấy chat ID, đặt PIN, bật bằng mã hoặc `/away`, các lệnh, giới hạn bảo mật của Telegram), `docs/TEST_PLAN.md` (gồm checklist kiểm thủ công với bot thật), `docs/DECISIONS.md`.
- Viết `docs/CHANGE-TELEGRAM.md` tóm tắt FR-187 → FR-222, AC-99 → AC-113, cấu hình mới, các lệnh bot, để PMO cập nhật vào tài liệu SRS gốc.
- Commit nhỏ theo bước, prefix `TELE:`. Không push.
- Báo cáo cuối: việc đã làm, kết quả test, AC đã đạt, các điểm PMO cần kiểm với bot thật.
