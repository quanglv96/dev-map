# CR-04 – Chuyển sang luồng vận hành ticket mới

| Mục | Nội dung |
|---|---|
| Loại tài liệu | Yêu cầu thay đổi (Change Request) |
| Người yêu cầu | PMO |
| Người soạn | SA/BA |
| Ngày | 16/11/2026 |
| Áp dụng cho | Source DevMap hiện tại, sau khi đã có: đồng bộ nhiều máy (CHANGE-SYNC), khay hệ thống (CHANGE-TRAY), room SA + Dev (CHANGE-ROOM) |
| Thay thế | Mục 2.4 "Mô hình trạng thái mới" trong PROMPT_ROOM.md và phần "Luồng một ticket" trong SRS v0.3 |
| Mã yêu cầu | FR-97 → FR-130, AC-51 → AC-72 |

> **Dành cho agent phát triển:** đọc `CLAUDE.md`, `docs/SRS.md`, `docs/DECISIONS.md` và các file `docs/CHANGE-*.md` trước. Khảo sát code hiện tại (máy trạng thái, room, orchestration, giao diện) rồi mới sửa. Tài liệu này là nguồn sự thật cho luồng ticket; chỗ nào mâu thuẫn với tài liệu cũ thì làm theo tài liệu này và ghi vào `docs/DECISIONS.md`.

---

## 1. Mục tiêu

1. **PMO chỉ phải quyết, không phải điều phối.** PMO thấy ít trạng thái, chỉ hành động ở đúng hai cổng (chốt giải pháp, duyệt kết quả) và khi có việc chặn.
2. **SA và Dev tự xoay vòng bên trong**: phân tích lại, sửa lại, kiểm chứng lại mà không cần PMO chuyển lời.
3. **Xử lý được mọi tình huống của một ticket**: không đồng ý, đổi yêu cầu giữa chừng, báo bug, lỗi agent, lỗi môi trường, xung đột nhánh nền, push lỗi, tạm dừng, huỷ, chuyển máy.
4. **Chất lượng có bằng chứng**: SA và Dev tự kiểm chứng theo mức rủi ro, chỉ đưa cho PMO khi có bằng chứng chạy được.
5. **Giao diện dễ dùng**: nhìn một lần biết task nào cần mình, bấm một lần là quyết.

## 2. Tóm tắt thay đổi

| Hạng mục | Hiện tại | Sau thay đổi |
|---|---|---|
| Trạng thái PMO nhìn thấy | 8 trạng thái chi tiết | **6 trạng thái**: AI đang xử lý, Chờ chốt giải pháp, Chờ duyệt kết quả, Done, Tạm dừng, Đã huỷ |
| Trạng thái bên trong | 8 | **9**: thêm `PAUSED`, `CANCELLED`; giữ `VERIFY` là trạng thái riêng |
| Ngoại lệ | Xử lý rải rác | **7 cờ chặn** thống nhất, hiện thành lớp phủ "Cần bạn xử lý" |
| Cổng PMO | Luôn 2 cổng | Theo **mức rủi ro**: Nhẹ 1 cổng, Chuẩn và Kỹ 2 cổng; duyệt kết quả luôn có |
| Không chốt / không đồng ý | PMO chọn quay về đâu | PMO chỉ ghi góp ý, **hệ thống tự định tuyến** về SA hay Dev |
| Tự kiểm chứng | Test + phân tích tĩnh + SA đối chiếu diff | Thêm **test-first, case biên, test bị ảnh hưởng, contract, smoke test, mutation, bằng chứng bắt buộc, lessons.md**, phân mức theo rủi ro |
| Push | Một bước | Xử lý **nhánh nền đổi, push bị từ chối, push lỗi một phần** |
| Giao diện | Danh sách + room + nút | Thêm **khu "Cần bạn"**, **thanh tiến trình bước**, **thẻ quyết định chuẩn hoá**, **thanh hành động chỉ hiện nút hợp lệ** |

## 3. Phạm vi ảnh hưởng trong code

| Module | Thay đổi |
|---|---|
| Máy trạng thái ticket | Viết lại theo mục 5–8; thêm migration (mục 12) |
| Orchestration (hàng đợi sự kiện, luật kích hoạt) | Thêm định tuyến góp ý của PMO, giới hạn tự sửa, phản ứng theo cờ |
| Agent runner | Dừng an toàn dùng chung; quy trình tự kiểm chứng theo mức rủi ro |
| Git | Kiểm nhánh nền trước duyệt, xử lý push từng repo |
| Thông báo khay hệ thống | Ánh xạ lại sự kiện theo mục 10.8 |
| Giao diện | Danh sách task, room, thẻ, thanh hành động theo mục 10 |
| Tài liệu ticket | `task.md` thêm trường mới; thêm `evidence/`; `lessons.md` cấp dự án |

---

## 4. Mô hình 3 lớp

| Lớp | Trả lời câu hỏi | Ai thay đổi | Lưu ở |
|---|---|---|---|
| **Trạng thái** (`status`) | Task đang ở giai đoạn nào | Luồng cố định và PMO | `task.md` |
| **Hoạt động** (`activity`) | Ngay lúc này ai đang làm gì | Agent, tự động | Bộ nhớ runtime, phát qua SSE |
| **Cờ** (`flags`) | Có gì cần chú ý hoặc đang chặn | Hệ thống | `task.md` |

- **FR-97** Trao đổi kỹ thuật giữa SA và Dev, tự sửa, chạy lại test **không** làm đổi `status`, chỉ đổi `activity`.
- **FR-98** `task.md` thêm các trường:

```yaml
status: IMPLEMENT
previous_status: null        # dùng khi PAUSED
risk_level: STANDARD         # LIGHT | STANDARD | DEEP
approval_round: 2            # số lần chốt giải pháp
plan_version: 4
flags:
  needs_pmo: null            # {reason, since, question}
  agent_error: null
  env_unavailable: null
  depends_on: []             # mã task
  file_overlap: []           # mã task
  base_conflict: null
  sync_conflict: null
reopened: 1
self_fix_attempts: 0
push_state: {}               # repo -> NOT_PUSHED | PUSHED | FAILED
```

## 5. Trạng thái

### 5.1 Trạng thái bên trong

| Mã | Tên | Ai làm chính | Dev được sửa code? |
|---|---|---|---|
| `NEW` | Mới | Hệ thống (làm sạch ra spec.json) | Không |
| `ANALYSIS` | Phân tích | SA; Dev chỉ được đề xuất | Không |
| `WAIT_APPROVAL` | Chờ chốt giải pháp | PMO | Không |
| `READY` | Sẵn sàng | Hàng đợi | Không |
| `IMPLEMENT` | Triển khai | Dev; SA tự cập nhật tài liệu kỹ thuật | **Có**, trong worktree |
| `VERIFY` | Kiểm chứng | SA | Không |
| `WAIT_CONFIRM` | Chờ duyệt kết quả | PMO | Không |
| `DONE` | Hoàn thành | | Không |
| `PAUSED` | Tạm dừng | | Không |
| `CANCELLED` | Đã huỷ | | Không |

`PAUSED` và `CANCELLED` là trạng thái phụ, vào được từ nhiều trạng thái (mục 7, nhóm H).

### 5.2 Trạng thái PMO nhìn thấy

- **FR-99** Giao diện chỉ dùng 6 trạng thái hiển thị:

| Hiển thị | Gồm | Màu |
|---|---|---|
| AI đang xử lý | `NEW`, `ANALYSIS`, `READY`, `IMPLEMENT`, `VERIFY` | Xám |
| Chờ chốt giải pháp | `WAIT_APPROVAL` | Vàng |
| Chờ duyệt kết quả | `WAIT_CONFIRM` | Vàng |
| Done | `DONE` | Xanh lá |
| Tạm dừng | `PAUSED` | Xám nhạt |
| Đã huỷ | `CANCELLED` | Xám nhạt, gạch ngang |

- **FR-100** Lớp phủ **"Cần bạn xử lý"** (đỏ) hiện khi task có cờ chặn cần PMO, ở bất kỳ trạng thái nào. Không phải trạng thái riêng.
- **FR-101** Bước bên trong (`ANALYSIS`, `IMPLEMENT`, `VERIFY`…) chỉ hiện ở dòng hoạt động và thanh tiến trình (mục 10.4).

## 6. Mức rủi ro và cổng duyệt

- **FR-102** SA đề xuất mức rủi ro khi phân tích; PMO có thể đổi bất cứ lúc nào.

| Mức | Khi nào (gợi ý cho SA) | Cổng 1: chốt giải pháp | Cổng 2: duyệt kết quả |
|---|---|---|---|
| **Nhẹ** (`LIGHT`) | Sửa nhỏ, 1 service, không đổi API, không đổi DB | **Bỏ qua** | Có |
| **Chuẩn** (`STANDARD`) | Tính năng thông thường | Có | Có |
| **Kỹ** (`DEEP`) | Tiền, thanh toán, phân quyền, nhiều service, đổi DB schema, đổi contract API | Có, báo cáo chi tiết hơn | Có, kèm bằng chứng đầy đủ |

- **FR-103** Luật cứng nâng mức: chạm bảng DB, file migration, contract OpenAPI/proto, hoặc từ 2 service trở lên thì tối thiểu **Chuẩn**; chạm module được đánh dấu nhạy cảm trong `config.yml` (ví dụ `payment`, `auth`) thì **Kỹ**. Agent không hạ được dưới mức luật cứng.
- **FR-104** Task mức Nhẹ **vẫn phải chốt lại** nếu trong quá trình làm phát sinh thay đổi nghiệp vụ hoặc phạm vi.

## 7. Bảng chuyển trạng thái đầy đủ

- **FR-105** Máy trạng thái chỉ chấp nhận các bước chuyển dưới đây, kiểm ở server; bước ngoài bảng bị từ chối và ghi log.

### Nhóm A – Luồng chuẩn
| Từ → Đến | Kích hoạt |
|---|---|
| `NEW` → `ANALYSIS` | Tự động sau khi làm sạch ra spec.json |
| `ANALYSIS` → `WAIT_APPROVAL` | SA gửi giải pháp, mức Chuẩn hoặc Kỹ |
| `ANALYSIS` → `READY` | SA xong, mức Nhẹ |
| `WAIT_APPROVAL` → `READY` | **PMO chốt** (lần đầu) |
| `READY` → `IMPLEMENT` | Đến lượt hoặc PMO cho chạy song song; pull nhánh nền trước |
| `IMPLEMENT` → `VERIFY` | Dev qua đủ bước tự kiểm (mục 9) |
| `VERIFY` → `WAIT_CONFIRM` | SA xác nhận đạt, verify.md có đủ bằng chứng |
| `WAIT_CONFIRM` → `DONE` | **PMO đồng ý push**, push thành công ở mọi repo |

### Nhóm B – PMO không đồng ý
| Từ → Đến | Kích hoạt |
|---|---|
| `WAIT_APPROVAL` → `ANALYSIS` | **Không chốt** + góp ý (bắt buộc) |
| `WAIT_CONFIRM` → `IMPLEMENT` | **Không đồng ý** + góp ý, SA phân loại là lỗi code |
| `WAIT_CONFIRM` → `ANALYSIS` | **Không đồng ý** + góp ý, SA phân loại là hiểu sai yêu cầu |

- **FR-106** PMO không chọn quay về đâu. Góp ý được chuyển cho SA phân loại (một phiên ngắn, chỉ nhận góp ý + AC + tóm tắt diff); kết quả phân loại hiện cho PMO dưới dạng một dòng có nút "Đổi" nếu PMO không đồng ý.

### Nhóm C – Tự kiểm thất bại
| Từ → Đến | Kích hoạt |
|---|---|
| `IMPLEMENT` (giữ) | Test, quality gate, contract hoặc mutation fail: Dev tự sửa |
| `VERIFY` → `IMPLEMENT` | SA thấy lệch phạm vi, hồi quy hoặc thiếu bằng chứng |

- **FR-107** Đếm `self_fix_attempts` cho mỗi lần chạy `IMPLEMENT`; quá **3 lần** (cấu hình được) thì bật `needs_pmo` với tóm tắt lỗi; reset khi qua `VERIFY`.

### Nhóm D – SA và Dev tự đồng bộ
| Từ → Đến | Kích hoạt |
|---|---|
| Giữ nguyên | Đề xuất chỉ ảnh hưởng kỹ thuật: SA cập nhật plan.md, Dev làm tiếp |
| `IMPLEMENT`/`VERIFY` → `ANALYSIS` | Đề xuất đổi AC, business rule hoặc phạm vi: dừng Dev an toàn |
| `ANALYSIS` → `WAIT_APPROVAL` | Sau phân tích lại, nhãn "chốt lại · v<n>" (áp dụng cả mức Nhẹ) |
| `WAIT_APPROVAL` → `IMPLEMENT` | PMO chốt lại, task đã từng triển khai: về thẳng, không xếp hàng |

### Nhóm E – PMO đổi logic hoặc báo bug giữa chừng
Giữ đúng các case trong CHANGE-ROOM (FR-90 → FR-96):

| Case | Trạng thái |
|---|---|
| A1 làm rõ kỹ thuật | Giữ nguyên |
| A2 đổi nghiệp vụ, AC, phạm vi | Như nhóm D |
| B1 bug trong phần đang viết | Giữ `IMPLEMENT` (nếu cho thấy AC sai thì như A2) |
| B2 bug code cũ, sửa luôn trong task | Như A2 |
| B3 bug thuộc task đã Done | Task hiện tại không đổi; task cũ mở lại |
| B4 bug không thuộc task nào | Task hiện tại không đổi; tạo task BUG mới |

### Nhóm F – Sau khi Done
| Từ → Đến | Kích hoạt |
|---|---|
| `DONE` → `ANALYSIS` | **Báo bug** hoặc **Bổ sung logic**; giữ mã cũ; `reopened` +1 |

### Nhóm G – Push và nhánh nền
| Từ → Đến | Kích hoạt |
|---|---|
| `WAIT_CONFIRM` → `VERIFY` | Khi PMO mở thẻ duyệt hoặc bấm đồng ý, nhánh nền đã có commit mới kể từ lúc kiểm chứng: pull, kiểm chứng lại, rồi mới cho duyệt |
| `WAIT_CONFIRM` → `IMPLEMENT` | Push bị từ chối do xung đột: Dev rebase; không tự xử lý được thì bật `base_conflict` |
| Giữ `WAIT_CONFIRM` | Push lỗi mạng hoặc quyền: báo lỗi, PMO bấm thử lại; **không tự push lại** |
| Giữ `WAIT_CONFIRM` | Push thành công một phần: `push_state` ghi repo nào đã push; nút thử lại chỉ áp dụng repo còn lại; chưa chuyển `DONE` khi còn repo chưa push |

### Nhóm H – PMO điều khiển task
| Từ → Đến | Kích hoạt |
|---|---|
| Mọi trạng thái trừ `DONE`, `CANCELLED` → `PAUSED` | **Tạm dừng**: dừng agent an toàn, commit WIP cục bộ, lưu `previous_status` |
| `PAUSED` → `previous_status` | **Tiếp tục**; nếu về `IMPLEMENT` thì pull nhánh nền trước |
| Mọi trạng thái trừ `DONE` → `CANCELLED` | **Huỷ**: hỏi xác nhận; dừng agent; giữ tài liệu, branch và WIP cục bộ |
| `CANCELLED` → `ANALYSIS` | **Khôi phục** |
| Giữ nguyên, hoặc → `WAIT_APPROVAL` | **Đổi mức rủi ro**: nâng từ Nhẹ lên Chuẩn/Kỹ khi đang `READY` hoặc `IMPLEMENT` thì dừng Dev an toàn và về `WAIT_APPROVAL` |
| Giữ nguyên, hoặc `WAIT_CONFIRM` → `VERIFY` | **PMO tự sửa code**: SA ghi nhận vào changes.md và kiểm lại AC; nếu đang `WAIT_CONFIRM` thì kiểm chứng lại |
| Giữ nguyên | **Chuyển sang máy khác** (theo CHANGE-SYNC) |

## 8. Cờ chặn

- **FR-108** 7 cờ, mỗi cờ có lý do, thời điểm, và hành động gỡ:

| Cờ | Bật khi | Agent tự làm | PMO thấy và làm |
|---|---|---|---|
| `needs_pmo` | SA hỏi lại nghiệp vụ; SA–Dev bất đồng sau 2 vòng; tự sửa quá 3 lần; vượt trần phiên/giờ | Dừng chờ | Thẻ câu hỏi hoặc thẻ chọn phương án |
| `agent_error` | Agent lỗi, hết hạn mức, mất kết nối AI | Thử lại 2 lần, cách 1 và 5 phút | Thẻ lỗi: Thử lại / Tạm dừng task |
| `env_unavailable` | Docker, DB test, môi trường test không chạy được | Thử lại khi môi trường lên | Thẻ: Thử lại / Bỏ qua bước này (ghi rõ vào verify.md là đã bỏ qua) |
| `depends_on` | SA phát hiện cần task khác xong trước | Tự gỡ khi task kia `DONE` | Chỉ thông tin, có link tới task kia; nút "Bỏ phụ thuộc" |
| `file_overlap` | Chạm cùng file với task khác đang mở | Không chạy `IMPLEMENT` cho task bị xếp sau | Thẻ chọn task làm trước |
| `base_conflict` | Pull nhánh nền xung đột | Dev thử rebase 1 lần | Thẻ: xem file xung đột / để Dev thử lại / tự xử lý |
| `sync_conflict` | Xung đột dữ liệu đồng bộ hai máy | Giữ cả hai bản | Thẻ so sánh, chọn bản giữ |

- **FR-109** Task có cờ chặn **giữ nguyên trạng thái**; gỡ cờ thì tiếp tục đúng chỗ.
- **FR-110** `agent_error` và `env_unavailable` chưa bật lớp phủ "Cần bạn xử lý" cho đến khi hết lượt tự thử lại.

## 9. Cơ chế tự kiểm chứng theo mức rủi ro

| Bước | Nhẹ | Chuẩn | Kỹ | Ai |
|---|---|---|---|---|
| SA sinh danh sách case biên từ business rule | | ✓ | ✓ | SA |
| Dev viết test trước, chạy phải fail trước khi code | | ✓ | ✓ | Dev |
| SA duyệt bảng truy vết AC → test trước khi Dev code | | ✓ | ✓ | SA |
| Test của task pass | ✓ | ✓ | ✓ | Dev |
| Chạy test bị ảnh hưởng (theo graph, 2–3 tầng) | ✓ | ✓ | ✓ | Dev |
| Phân tích tĩnh, convention, tách lớp | ✓ | ✓ | ✓ | Dev |
| Tự review diff theo checklist | ✓ | ✓ | ✓ | Dev |
| So contract OpenAPI/proto trước–sau | | ✓ | ✓ | Dev |
| Smoke test: dựng service, gọi API theo kịch bản AC | | ✓ | ✓ | Dev |
| Mutation testing trên code vừa sửa | | | ✓ | SA |
| Kịch bản xuyên service theo plan.md | | | ✓ | SA |
| SA kiểm chứng độc lập: chỉ nhận yêu cầu gốc, AC, diff | ✓ | ✓ | ✓ | SA |
| Dùng model khác cho SA kiểm chứng (nếu cấu hình) | | | ✓ | SA |

- **FR-111** Mỗi bước ghi **bằng chứng** vào `tasks/<mã>/evidence/`: lệnh đã chạy, kết quả (đã che bí mật), thời điểm, commit. `verify.md` dẫn tới bằng chứng; câu khẳng định không kèm bằng chứng bị coi là chưa kiểm.
- **FR-112** `verify.md` có bảng **AC → test → kết quả → dòng code**, mục **thay đổi ngoài AC** (phải rỗng), mục **chỗ gọi bị ảnh hưởng đã kiểm**, mục **bước đã bỏ qua và lý do**.
- **FR-113** Phiên SA kiểm chứng **không nhận** lời giải thích hay suy luận của Dev.
- **FR-114** Mỗi bug sau deploy hoặc mỗi lần PMO không đồng ý vì lỗi code sinh ra: một **test hồi quy vĩnh viễn** và một dòng trong `lessons.md` của dự án (SA viết, PMO xem được). `lessons.md` nằm trong phần prompt được cache.
- **FR-115** Chỉ số chất lượng theo dự án và theo tháng: tỷ lệ qua kiểm chứng ngay lần đầu, số lần PMO không đồng ý, số lần mở lại vì bug, số lần tự sửa trung bình, token trung bình mỗi task theo mức rủi ro.

## 10. Giao diện

### 10.1 Nguyên tắc dễ dùng
1. **"Cần tôi" luôn ở trên cùng.** Mở dự án là thấy ngay việc chờ PMO, không phải tìm.
2. **Một quyết định, một thẻ, một cú bấm.** Mọi quyết định của PMO hiện dưới dạng thẻ có nút; không bắt PMO gõ lệnh.
3. **Chỉ hiện nút hợp lệ.** Nút nào không dùng được ở trạng thái hiện tại thì ẩn, không để xám gây thắc mắc.
4. **Ngôn ngữ đời thường.** Không hiện mã trạng thái (`IMPLEMENT`), không hiện thuật ngữ nội bộ; hiện "AI đang triển khai", "Chờ bạn duyệt kết quả".
5. **Tóm tắt trước, chi tiết sau.** Thẻ hiện 3 dòng tóm tắt; bấm "Xem chi tiết" mới mở diff, bằng chứng, tài liệu.
6. **Màu có nghĩa cố định:** vàng = chờ bạn quyết, đỏ = cần bạn xử lý (bị chặn), xám = AI đang làm, xanh lá = xong. Không dùng màu cho trang trí.
7. **Không hỏi xác nhận thừa.** Chỉ hỏi xác nhận với việc không hoàn tác được (push, huỷ). Việc khác có thông báo kèm nút "Hoàn tác" trong 10 giây.
8. **Luôn biết AI đang làm gì.** Không có lúc nào màn hình đứng yên mà không rõ lý do.

### 10.2 Bố cục tổng thể (giữ 3 cột)

```
┌──────────────────────┬──────────────────────────────────────┬────────────────────┐
│ DANH SÁCH TASK       │ ROOM CỦA TASK                        │ THÔNG TIN          │
│                      │ [Tiêu đề] [Trạng thái] [Mức rủi ro]  │                    │
│ ▼ Cần bạn (3)        │ ●───●───◐───○───○  thanh tiến trình  │ Repo bị ảnh hưởng  │
│   ...                │──────────────────────────────────────│ Branch             │
│ ▼ AI đang xử lý (4)  │ dòng thời gian: tin nhắn + thẻ        │ AC đạt 5/6         │
│   ...                │                                      │ Token đã dùng      │
│ ▸ Tạm dừng (1)       │                                      │ Lịch sử version    │
│ ▸ Done (12)          │──────────────────────────────────────│                    │
│ ▸ Đã huỷ (2)         │ [Thanh hành động: chỉ nút hợp lệ]    │                    │
│ [+ Task mới]         │ [Ô nhập: @SA @Dev ...]        [Gửi]  │                    │
└──────────────────────┴──────────────────────────────────────┴────────────────────┘
```

- **FR-116** Cột phải có thể thu gọn; cột trái và giữa luôn hiện.

### 10.3 Danh sách task
- **FR-117** Nhóm theo trạng thái hiển thị, thứ tự cố định: **Cần bạn** (gồm Chờ chốt, Chờ duyệt và mọi task có cờ chặn), **AI đang xử lý**, **Tạm dừng**, **Done**, **Đã huỷ**. Hai nhóm đầu mở sẵn, các nhóm sau thu gọn.
- **FR-118** Mỗi dòng 3 phần:

```
NYX-231  Đăng nhập Google                 [Chờ duyệt kết quả]
SA đã kiểm chứng xong · AC 6/6 đạt
● Mức Chuẩn   ⟳ Đã mở lại 1 lần
```

  - Dòng 1: mã, tên, nhãn trạng thái (màu theo 10.1).
  - Dòng 2: hoạt động hiện tại hoặc lý do chặn, ví dụ "Cần bạn: SA hỏi quy tắc làm tròn".
  - Dòng 3: biểu tượng mức rủi ro và cờ thông tin.
- **FR-119** Trong nhóm "Cần bạn", sắp theo thời gian chờ lâu nhất lên trên; hiện "chờ 2 giờ" khi quá 1 giờ.
- **FR-120** Ô tìm theo mã hoặc tên; bộ lọc nhanh theo loại ticket (FEAT, MAINT, BUG) và mức rủi ro.

### 10.4 Đầu room: tiêu đề và thanh tiến trình
- **FR-121** Đầu room hiện: mã + tên, nhãn trạng thái hiển thị, mức rủi ro (bấm để đổi), menu "⋯".
- **FR-122** **Thanh tiến trình bước** cho PMO biết task đang ở đâu mà không cần hiểu trạng thái bên trong:

```
Phân tích ── Chốt giải pháp ── Triển khai ── Kiểm chứng ── Duyệt kết quả ── Xong
   ●              ●                ◐
```

  - `●` xong, `◐` đang làm (kèm hoạt động: "Dev đang chạy test bị ảnh hưởng"), `○` chưa tới.
  - Mức Nhẹ: bước "Chốt giải pháp" hiện "bỏ qua (mức Nhẹ)".
  - Vòng quay lại (ví dụ Kiểm chứng → Triển khai) hiện số vòng nhỏ cạnh bước: "Triển khai ×2".

### 10.5 Dòng thời gian trong room
Mọi thứ trong room là **tin nhắn** hoặc **thẻ**:

| Loại | Hiển thị | Ví dụ |
|---|---|---|
| Tin nhắn PMO | Bong bóng bên phải | "Hoàn tiền tối đa 50% thôi" |
| Tin nhắn SA / Dev | Bong bóng bên trái, avatar và màu riêng | "Đã xác định 2 service bị ảnh hưởng" |
| Thẻ hoạt động | Một dòng xám, gộp các bước liên tiếp | "Dev đã chạy 3 bước tự kiểm · Xem" |
| Thẻ cập nhật tài liệu | Tiêu đề + diff thu gọn + nút Hoàn tác | "SA cập nhật plan.md (v4) theo đề xuất của Dev" |
| **Thẻ quyết định** | Viền vàng, ghim trên cùng khi chưa xử lý | Chốt giải pháp, Duyệt kết quả |
| **Thẻ chặn** | Viền đỏ, ghim trên cùng khi chưa xử lý | Câu hỏi của SA, lỗi agent, xung đột |
| Thẻ chuyển trạng thái | Một dòng nhỏ có giờ | "14:02 · Chuyển sang Kiểm chứng" |

- **FR-123** Thẻ quyết định và thẻ chặn chưa xử lý được **ghim ở đầu dòng thời gian** để PMO không phải cuộn tìm.

### 10.6 Thẻ quyết định

**Thẻ chốt giải pháp**
```
┌ Chờ bạn chốt giải pháp · lần 2 (v4) ───────────────────────┐
│ Mức: Chuẩn · 2 service: order-service, payment-service       │
│ Tóm tắt: Thêm hoàn tiền một phần, tối đa 50%, có tính phí.    │
│ Thay đổi so với lần trước: AC-3 đổi giới hạn 100% → 50%       │
│ ▸ Xem giải pháp đầy đủ   ▸ Xem AC   ▸ So sánh với v3          │
│                                                              │
│ [ Chốt ]   [ Không chốt ]                                    │
└──────────────────────────────────────────────────────────────┘
```

**Thẻ duyệt kết quả**
```
┌ Chờ bạn duyệt kết quả ───────────────────────────────────────┐
│ AC đạt 6/6 · Test 42 pass · Không có thay đổi ngoài AC        │
│ order-service: 4 file · payment-service: 2 file               │
│ Bỏ qua: không có                                              │
│ ▸ Xem diff   ▸ Xem bằng chứng   ▸ Xem verify.md               │
│                                                              │
│ [ Đồng ý push ]   [ Không đồng ý ]                           │
└──────────────────────────────────────────────────────────────┘
```

- **FR-124** Bấm **Không chốt / Không đồng ý** mở ô góp ý ngay trong thẻ (bắt buộc nhập, tối thiểu một câu); gửi xong thẻ hiện "SA hiểu đây là: lỗi code → chuyển Dev · [Đổi]".
- **FR-125** Bấm **Đồng ý push** hiện hộp xác nhận liệt kê repo và branch sẽ push; đây là hộp xác nhận duy nhất của luồng chuẩn. Nếu nhánh nền đã thay đổi (nhóm G), thẻ đổi thành "Nhánh nền có thay đổi mới, đang kiểm chứng lại" thay vì push.
- **FR-126** Push thành công một phần: thẻ hiện danh sách repo với trạng thái từng repo và nút "Thử lại repo lỗi".

### 10.7 Thanh hành động và menu "⋯"
- **FR-127** Thanh hành động dưới room **chỉ hiện nút hợp lệ** với trạng thái hiện tại:

| Trạng thái | Nút hiện |
|---|---|
| AI đang xử lý | Tạm dừng |
| Chờ chốt giải pháp | Chốt · Không chốt |
| Chờ duyệt kết quả | Đồng ý push · Không đồng ý |
| Done | Báo bug · Bổ sung logic |
| Tạm dừng | Tiếp tục |
| Đã huỷ | Khôi phục |

- Menu "⋯": Đổi mức rủi ro · Chuyển sang máy khác · Tạm dừng đồng bộ tự động · Huỷ task · Xem lịch sử trạng thái.
- **Huỷ** luôn hỏi xác nhận, ghi rõ: tài liệu và code dở được giữ, có thể khôi phục.
- Ô nhập luôn hiện; gõ `@` gợi ý `@SA`, `@Dev`, `@all`.

### 10.8 Thông báo
- **FR-128** Ánh xạ sự kiện → kênh:

| Sự kiện | Trong trang | Khay hệ thống | Âm báo |
|---|---|---|---|
| Thẻ quyết định mới (chốt, duyệt) | ✓ | ✓ | ✓ |
| Thẻ chặn mới (câu hỏi, lỗi sau khi hết tự thử, xung đột) | ✓ | ✓ | ✓ |
| Chuyển trạng thái thường, cập nhật tài liệu, xong bước | ✓ | | |
| Agent đang tự thử lại | Chỉ dòng hoạt động | | |

- Không bật popup nếu PMO đang xem đúng room đó.

### 10.9 Phím tắt
| Phím | Tác dụng |
|---|---|
| `J` / `K` | Task tiếp theo / trước trong danh sách |
| `G` rồi `N` | Nhảy tới việc "Cần bạn" lâu nhất |
| `A` | Chốt / Đồng ý (khi thẻ quyết định đang ghim) |
| `R` | Không chốt / Không đồng ý, mở ô góp ý |
| `/` | Tìm task |
| `Ctrl+Enter` | Gửi tin nhắn |

- **FR-129** Phím `A` luôn mở hộp xác nhận với thao tác push; không có phím tắt nào push thẳng.

### 10.10 Trạng thái trống, đang tải, lỗi
- Không có việc chờ: "Không có việc nào cần bạn. AI đang xử lý 4 task."
- Agent đang chạy lâu (trên 2 phút một bước): dòng hoạt động hiện thời gian đã chạy và nút "Xem chi tiết".
- Mất kết nối tới `devmap serve`: dải thông báo trên cùng "Mất kết nối, đang thử lại…", tắt các nút quyết định cho tới khi kết nối lại.
- Thông báo lỗi luôn có: chuyện gì xảy ra, ảnh hưởng gì, bạn có thể làm gì. Không hiện stack trace; có link "Chi tiết kỹ thuật".

### 10.11 Tiếp cận
- Màu luôn đi kèm chữ hoặc biểu tượng (không chỉ dựa vào màu).
- Mọi nút dùng được bằng bàn phím; thứ tự Tab hợp lý.
- Cỡ chữ tối thiểu 13px; tương phản đạt WCAG AA ở cả giao diện sáng và tối.

## 11. Bất biến (luôn đúng)
- **FR-130** Server kiểm và từ chối mọi vi phạm sau, có test riêng cho từng điều:
  1. Chỉ PMO đưa task qua hai cổng; agent không thể tự chốt hay tự đồng ý.
  2. Dev chỉ sửa code khi task ở `IMPLEMENT`.
  3. Mọi lần dừng Dev đều commit WIP cục bộ trước; không mất code; không push.
  4. Không bước chuyển nào tự push code; push chỉ xảy ra sau thao tác "Đồng ý push".
  5. Mỗi bước chuyển ghi một dòng vào `history.md`: thời điểm, từ → đến, nguồn kích hoạt.
  6. Bước chuyển ngoài bảng mục 7 bị từ chối.
  7. Agent không hạ mức rủi ro dưới mức luật cứng (FR-103).

## 12. Migration dữ liệu cũ
| Trạng thái cũ | Trạng thái mới |
|---|---|
| Mới | `NEW` |
| SA phân tích / `ANALYSIS` | `ANALYSIS` |
| Chờ PMO chốt / `WAIT_APPROVAL` | `WAIT_APPROVAL` |
| Sẵn sàng / `READY` | `READY` |
| Dev triển khai / `IMPLEMENT` | `IMPLEMENT` |
| SA đối chiếu / `VERIFY` | `VERIFY` |
| Chờ PMO xác nhận / `WAIT_CONFIRM` | `WAIT_CONFIRM` |
| Done | `DONE` |
| Mở lại | `ANALYSIS`, `reopened` +1 |

- Ticket cũ chưa có `risk_level`: gán `STANDARD`, rồi áp luật cứng FR-103.
- Sao lưu `task.md` cũ thành `task.md.bak` trước khi đổi; migration chạy một lần, có log.

## 13. Tiêu chí nghiệm thu

**Luồng và cổng**
- [ ] **AC-51** Task mức Nhẹ đi `ANALYSIS` → `READY` không qua `WAIT_APPROVAL`; vẫn dừng ở `WAIT_CONFIRM`.
- [ ] **AC-52** Task mức Nhẹ phát sinh đổi AC giữa chừng thì phải qua `WAIT_APPROVAL` nhãn "chốt lại".
- [ ] **AC-53** Luật cứng: task chạm file migration được SA đề xuất mức Nhẹ vẫn bị nâng lên Chuẩn.
- [ ] **AC-54** "Không chốt" bắt buộc góp ý; "Không đồng ý" với góp ý về code về `IMPLEMENT`, với góp ý về hiểu sai yêu cầu về `ANALYSIS`; PMO đổi được kết quả phân loại.
- [ ] **AC-55** Mọi bước chuyển ngoài bảng mục 7 bị server từ chối; trao đổi SA–Dev nhiều vòng không đổi `status`.

**Ngoại lệ**
- [ ] **AC-56** Tự sửa thất bại 3 lần thì bật `needs_pmo`, task hiện trong nhóm "Cần bạn".
- [ ] **AC-57** Agent lỗi: tự thử lại 2 lần; chỉ sau đó mới hiện thẻ chặn.
- [ ] **AC-58** Môi trường test không chạy: chọn "Bỏ qua bước này" thì verify.md ghi rõ bước đã bỏ qua.
- [ ] **AC-59** Hai task chạm cùng file: task bị xếp sau không vào `IMPLEMENT` cho tới khi PMO chọn.
- [ ] **AC-60** Nhánh nền có commit mới khi đang `WAIT_CONFIRM`: bấm đồng ý thì kiểm chứng lại trước, không push ngay.
- [ ] **AC-61** Push thành công 1/2 repo: không chuyển `DONE`; nút thử lại chỉ push repo còn lại.
- [ ] **AC-62** Tạm dừng khi đang `IMPLEMENT` rồi tiếp tục: có commit WIP, pull nhánh nền, Dev làm tiếp từ WIP.
- [ ] **AC-63** Huỷ rồi khôi phục: tài liệu, branch, WIP còn nguyên; task về `ANALYSIS`.
- [ ] **AC-64** Nâng mức từ Nhẹ lên Chuẩn khi đang `IMPLEMENT`: Dev dừng an toàn, task về `WAIT_APPROVAL`.
- [ ] **AC-65** PMO tự sửa code khi đang `WAIT_CONFIRM`: task về `VERIFY`, SA kiểm chứng lại.

**Tự kiểm chứng**
- [ ] **AC-66** Mức Chuẩn: test viết trước và fail trước khi có code; có bảng AC → test được SA duyệt.
- [ ] **AC-67** verify.md thiếu bằng chứng cho một AC thì không được qua `VERIFY`.
- [ ] **AC-68** Mức Kỹ: mutation testing chạy; test yếu (mutant sống quá ngưỡng cấu hình) thì trả về Dev.
- [ ] **AC-69** Bug sau deploy sinh test hồi quy và một dòng `lessons.md`; task sau thấy lessons trong ngữ cảnh đã cache.

**Giao diện**
- [ ] **AC-70** Mở dự án: nhóm "Cần bạn" ở trên cùng, sắp theo thời gian chờ; thẻ quyết định ghim đầu room.
- [ ] **AC-71** Ở mỗi trạng thái, thanh hành động chỉ có đúng các nút trong bảng 10.7; không có nút xám.
- [ ] **AC-72** Kiểm tra dễ dùng với PMO: từ lúc mở DevMap tới khi chốt một giải pháp hoặc đồng ý push một task đang chờ, không quá **3 cú bấm** (không tính đọc chi tiết).

## 14. Kế hoạch triển khai gợi ý
1. Máy trạng thái mới + bảng chuyển + bất biến + migration (mục 5, 7, 11, 12). Test AC-51 → AC-55, AC-62 → AC-65.
2. Cờ chặn và xử lý ngoại lệ (mục 8, nhóm G, H). Test AC-56 → AC-61.
3. Tự kiểm chứng theo mức rủi ro, bằng chứng, lessons.md (mục 6, 9). Test AC-66 → AC-69.
4. Giao diện (mục 10). Test AC-70 → AC-72 và kiểm tra thủ công.
5. Cập nhật thông báo khay hệ thống theo 10.8.

Mỗi bước: commit nhỏ, prefix `CR04:`, không push; cuối bước báo cáo kết quả test và AC đã đạt, dừng chờ PMO duyệt rồi mới sang bước sau.

## 15. Bàn giao
- Code, test, migration.
- Cập nhật `docs/USER_GUIDE.md` (mục "Làm việc với task" viết cho PMO, có ảnh chụp màn hình), `docs/TEST_PLAN.md`, `docs/DECISIONS.md`.
- `docs/CHANGE-CR04.md`: tóm tắt thay đổi so với trước, để PMO cập nhật tài liệu SRS gốc.
