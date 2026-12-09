# CHANGE-TELEGRAM – Chế độ "Ra ngoài" qua Telegram bot

Tóm tắt phần bổ sung theo `docs/PROMPT_TELEGRAM.md`, để PMO cập nhật vào `docs/SRS.md`. Quyết định kỹ thuật: `docs/DECISIONS.md`
D-101. Hướng dẫn dùng: `docs/USER_GUIDE.md` mục 15. Kiểm thử: `docs/TEST_PLAN.md` mục "Chế độ ra ngoài qua Telegram".

> Lưu ý đánh số: phần Jira chưa commit đang dùng FR-187, FR-188 cho "chọn project Jira / ticket cha khi tạo ticket". Cần đánh lại
> một trong hai khi cập nhật SRS.

## 1. Thay đổi so với SRS hiện tại

- Thêm chế độ **Ra ngoài** theo máy: tắt thì DevMap không gửi gì lên Telegram; bật thì việc cần PMO được gửi lên Telegram, PMO trả lời và
  quyết ngay trên đó, xử lý y hệt thao tác trên máy. Quay lại máy không có bản tóm tắt, không có nhật ký riêng.
- PMO thao tác ghi trên máy (trình duyệt hoặc CLI) thì chế độ tự tắt.
- Thông báo khay: khi chế độ bật, popup khay tạm ngừng (việc đi Telegram); tắt chế độ thì popup trở lại.
- `history.md` và `logs/audit.jsonl` thêm `source: telegram` cho thao tác từ Telegram (dữ liệu, không hiện trên giao diện).
- Prompt SA (`prompts/sa.md`): câu hỏi có phương án viết dạng `a) … b) …` trong câu (thành nút bấm trên Telegram).
- Module mới `com.devmap.telegram`: `TelegramClient`, `AwayModeService`, `TelegramNotifier`, `TelegramCommandRouter`, `StallWatchdog`,
  `PendingItems`, `TelegramRepository`, `TelegramService`, `SleepBlocker`, `Pin`. Kho khóa dùng chung `com.devmap.secret.OsKeyStore`.

## 2. Cấu hình mới

| Ở đâu | Nội dung |
| --- | --- |
| `~/.devmap/telegram.yml` (theo máy, không đồng bộ) | `chat_id`, `chat_name`, `machine_name` (trống = tên máy của `workspaces.yml`/máy tính), `pin_enabled`, `pin_hash` (PBKDF2 có salt), `levels` (`QUESTION`, `GATE`, `BLOCKED`, `STALL`, `STATUS` → `NOW`/`DIGEST`/`OFF`; mặc định Ngay, riêng STATUS là Bản tin), `digest_minutes` (30), `stall_minutes` (15), `quiet_enabled` (false), `quiet_from`/`quiet_to` (22:00/07:00), `keep_awake` (false), `confirm_auto_off` (true), `code_minutes` (5), `allow_push` (false), `away_hotkey` (`Alt+Shift+O`) |
| Kho khóa của hệ điều hành | Bot token (mục `telegram-bot.devmap.invalid`) |
| `~/.devmap/logs/telegram-security.log` | Nhật ký bảo mật: bật/tắt chế độ (cách nào, lúc nào), mã/PIN sai, khoá bật từ xa, tin từ chat lạ |
| `devmap.telegram.api` (thuộc tính Spring) | Địa chỉ Bot API, mặc định `https://api.telegram.org` (test dùng server giả) |

API mới: `GET`/`PUT /api/telegram`, `POST`/`DELETE /api/telegram/token`, `PUT /api/telegram/chat`, `POST /api/telegram/pin`,
`POST`/`GET /api/telegram/discover`, `POST /api/telegram/test`, `GET /api/away`, `POST /api/away/start|cancel|off|activity`.
SSE mới: sự kiện `away`.

## 3. Lệnh bot

| Lệnh | Tác dụng |
| --- | --- |
| `/away <PIN>` | Bật chế độ (khi tính năng PIN bật); tin chứa PIN bị xoá |
| `/back` | Tắt chế độ |
| `/pending` | Gửi lại mọi việc đang chờ |
| `/task` | Chọn dự án → ticket ("❗" = cần bạn, lên đầu) → Hỏi SA, Hỏi Dev, Tạm dừng, Tiếp tục, Xem tóm tắt |
| `/ask <mã ticket> <nội dung>` | Gửi vào room của ticket (bộ định tuyến room chọn SA/Dev) |
| `/help` | Danh sách lệnh |
| Reply vào tin của bot | Nội dung vào room của ticket của tin đó |

## 4. Yêu cầu chức năng FR-187 → FR-222

| Mã | Yêu cầu | Đã làm |
| --- | --- | --- |
| FR-187 | Màn hình Cấu hình máy → Telegram | Thẻ "Cấu hình máy → Telegram" ở Trang chủ; một chế độ cho mọi dự án trên máy. |
| FR-188 | Token vào kho khóa; chat ID nhập tay hoặc "Lấy chat ID" | Có. Token kiểm bằng `getMe` trước khi lưu; sau khi lưu chỉ hiện "Đã lưu", nút Thay/Xoá. Lấy chat ID nghe 2 phút, PMO xác nhận. |
| FR-189 | Gửi thử, lỗi dễ hiểu | Có: token sai, admin chưa Start/chặn bot, mất mạng/proxy. |
| FR-190 | Tên máy trong tin | Có, mặc định tên máy của DevMap. |
| FR-191 | PIN 6–8 số, nhập 2 lần, chỉ lưu hash có salt, công tắc | Có (PBKDF2-HMAC-SHA256, 120 000 vòng). |
| FR-192 | Mức gửi, bản tin, ngưỡng đứng, giờ yên lặng, giữ máy thức, dòng xác nhận, hạn mã | Có, thêm `allow_push`, phím tắt. |
| FR-193 | 3 trạng thái, hiện trên thanh trên và khay | Có: nút/nhãn ở thanh trên (trang chủ, trang dự án), tooltip và menu khay. |
| FR-194 | Mỗi lần ON một phiên; OFF thì nút của phiên mất hiệu lực | Có. |
| FR-195 | OFF chỉ nghe `/away`, trả một dòng cho tin khác, bỏ qua chat khác; tắt PIN thì không nghe | Có. |
| FR-196 | ON thì ngăn máy ngủ; tuỳ chọn giữ thức khi DevMap chạy | Có, tiến trình con không cần quyền admin. |
| FR-197 | Khởi động bỏ tin đang chờ | Có, mỗi lần bắt đầu nghe (`offset=-1`). |
| FR-198 | Chỉ máy giữ khoá mềm bật chế độ và gửi tin | Có (D-101). |
| FR-199 | Nút Ra ngoài (thanh trên, khay, phím tắt), mã 6 số, popup đếm ngược, mã không gửi qua Telegram | Có. |
| FR-200 | Bot gửi yêu cầu kèm ForceReply | Có. |
| FR-201 | Đúng mã → ON, popup "Đã kết nối Telegram", sửa tin yêu cầu, xoá tin chứa mã, gửi việc chờ | Có. |
| FR-202 | Sai tối đa 3 lần, hết hạn huỷ, Huỷ trên popup | Có. |
| FR-203 | `/away <PIN>` → ON, xoá tin PIN, trả lời, gửi việc chờ | Có. |
| FR-204 | Dải thông báo cố định trên máy + nhật ký bảo mật | Có; dải hiện tới khi chế độ tắt. |
| FR-205 | Sai PIN, 5 lần/30 phút khoá 30 phút, hướng dẫn cú pháp | Có; trên máy hiện dải cảnh báo khoá. |
| FR-206 | Tự tắt khi PMO thao tác ghi trên máy; `/back`; nút Tắt | Có (D-101). |
| FR-207 | OFF: sửa tin còn nút, một dòng xác nhận, không tóm tắt | Có. |
| FR-208 | ON: gửi mọi việc chờ, cũ nhất trước | Có. |
| FR-209 | Câu hỏi: phương án thành nút, Trả lời khác, Tóm tắt | Có; phương án tách từ câu hỏi (D-101). Mỗi câu một tin "câu i/n", gửi ngay (không chờ gộp 1 phút). Câu trả lời giữ lại tới khi đủ mọi câu của ticket rồi gửi agent **một phiên**; tắt chế độ giữa chừng thì gửi các câu đã trả lời. |
| FR-210 | Cổng và yêu cầu bỏ qua cổng | Chốt/Không chốt; Duyệt khi tôi quay lại/Không đồng ý; Thử lại/Bỏ qua bước; chọn task làm trước; chọn phương án khi SA/Dev bất đồng; Đẩy/Bỏ qua Jira. Thêm: agent lỗi (Thử lại/Tạm dừng), `needs_pmo` khác (Trả lời/Gỡ cờ), xung đột nhánh nền (chỉ báo). |
| FR-211 | Task đứng, chẩn đoán, 4 nút; watchdog chạy cả khi OFF | Có; khi OFF chỉ có thẻ cảnh báo trong room. |
| FR-212 | Đổi trạng thái theo mức, mặc định bản tin | Có. |
| FR-213 | Gộp sự kiện 1 phút; giờ yên lặng | Có, trừ câu hỏi của agent (gửi ngay, xem FR-209). |
| FR-214 | Dòng đầu `<biểu tượng> [dự án] mã · tên` | Có (🔴/🟡/⚪). |
| FR-215 | Inline keyboard 6 lựa chọn/trang, ‹ ›, sửa tin khi chọn, luôn answerCallbackQuery | Có. |
| FR-216 | Form nhiều bước, 30 phút, một form một lúc | Có. |
| FR-217 | Reply vào tin của bot → room | Có. |
| FR-218 | Các lệnh, đăng ký với bot | Có (`setMyCommands`). |
| FR-219 | Tóm tắt task ≤ 10 dòng | Có. |
| FR-220 | Gọi đúng service như trên máy, không nhãn Telegram | Có. |
| FR-221 | `source: telegram` trong history.md, audit | Có. |
| FR-222 | Hai bên cùng quyết: bên sau bị từ chối | Có ("Đã được xử lý", bỏ nút). |

Thao tác được phép đúng bảng §3.9 của prompt. Không có trên Telegram: huỷ task, đổi mức rủi ro, đổi cấu hình, truy vấn DB, xoá.
Push: không có nút trừ khi `allow_push: true`, khi đó bắt buộc PIN trong form.

## 5. Tiêu chí nghiệm thu AC-99 → AC-113

| AC | Kiểm thử tự động (`TelegramFlowTest`, Telegram giả lập) | Thủ công với bot thật |
| --- | --- | --- |
| AC-99 | `ac99ConfigurationKeepsTokenAndPinOutOfFilesAndExplainsErrors` | K-T1 |
| AC-100 | `ac100OffSendsNothingAndOnlyListensForAway` | K-T2 |
| AC-101 | `ac101CodeShownOnTheMachine` | K-T3 |
| AC-102 | `ac102PinFromTelegram` | K-T4 |
| AC-103 | `ac103MessagesSentWhileDevMapWasDownAreDropped` | K-T5 |
| AC-104 | `ac104ActingOnTheMachineTurnsAwayModeOff` | K-T6 (mở/cuộn trang vẫn ON) |
| AC-105 | `ac105TelegramActsLikeTheMachine` | K-T7 |
| AC-106 | `ac106RepliesAndCommandsReachTheRightRoom` | K-T8 |
| AC-107 | `ac107PagedChoicesAndForms` | K-T9 |
| AC-108 | `ac108OldButtonsDoNothing` | K-T10 |
| AC-109 | `ac109StalledTask` | K-T11 |
| AC-110 | `ac110NoPushFromTelegramByDefault` | K-T12 |
| AC-111 | `ac111WhatLeavesForTelegramIsCleaned` | K-T13 |
| AC-112 | `ac112OnlyTheLockHolderSpeaks` | K-T14 |
| AC-113 | `ac113GroupedDigestAndQuietHours`, `floodControlWaitsRetryAfter` | K-T15 |
