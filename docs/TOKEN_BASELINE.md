# Token baseline (PROMPT_OPTIMIZE bước 1)

## 1. Hiện trạng từ dữ liệu thật (trước FR-131)
Nguồn: `usage` trong `chat.json` của mọi ticket ở `D:/san-23325/data-devmap` (hai dự án thật, 595 lần gọi), số do Claude Code báo. Chỉ lấy số, không đọc nội dung.

| Vai · chế độ | Lần gọi | Vào (mới) | Ra | Đọc cache | Ghi cache | USD* | Đọc cache / lần |
|---|---:|---:|---:|---:|---:|---:|---:|
| DEV · ask | 203 | 4.732 | 2.319.480 | 163.090.668 | 9.434.176 | 154,50 | 803 k |
| DEV · sync | 49 | 1.612 | 735.398 | 61.704.474 | 2.689.914 | 48,57 | 1.259 k |
| SA · ask | 205 | 2.594 | 2.032.725 | 46.798.937 | 7.255.216 | 108,07 | 228 k |
| SA · verify | 64 | 1.100 | 697.207 | 32.492.854 | 4.258.882 | 54,52 | 508 k |
| SA · sync | 74 | 964 | 776.779 | 17.709.254 | 2.763.200 | 41,19 | 239 k |
| **Tổng** | **595** | **11.002** | **6.561.589** | **321.796.187** | **24.401.388** | **406,85** | 541 k |

\* `total_cost_usd` Claude Code tính theo giá API; gói thuê bao không trả đúng số này, nhưng dùng được để so sánh.

Ước lượng thành phần từ 39 nhật ký phiên còn trên máy (`~/.devmap/sessions`, cách đếm `TokenLog.estimate`):

| Thành phần (nạp 1 lần / phiên) | Token ước tính / phiên |
|---|---:|
| System prompt (execution, workflow, ponytail, vai, quy tắc, convention, lessons, plugin) | ~5.100 |
| Tài liệu ticket nạp sẵn (spec, summary, analysis, plan…) | ~4.000 |
| Graph 2 tầng | ~700 |
| Kết quả công cụ (cộng dồn trong phiên) | ~7.800 |

| Công cụ | Số lần gọi | Token ước tính / lần |
|---|---:|---:|
| `get_ticket_docs` | 26 | 4.724 (trả nguyên file) |
| `git_diff` | 7 | 3.131 |
| `run_quality_gate` | 6 | 1.731 |
| `search_graph` | 39 | 671 |
| `get_snippet` | 145 | 642 |
| `read_reference` | 38 | 513 |

Chưa thấy trong nhật ký: system prompt và định nghĩa công cụ của chính Claude Code.

## 2. Token đang đi đâu
1. **Số lượt × kích thước ngữ cảnh.** 91% token thô là đọc cache. Mỗi lượt agent đọc lại toàn bộ ngữ cảnh, nên phiên Dev trung bình đọc 0,8 M token, phiên Dev sync tới 1,26 M. Ngữ cảnh lớn dần vì kết quả công cụ cộng dồn.
2. **Tính theo chi phí thì ba phần gần ngang nhau.** Đọc cache tính 0,1× giá vào, ghi cache 1,25×, đầu ra 5×. Quy ra token vào: đọc cache ≈ 32 M, ghi cache ≈ 30 M, đầu ra ≈ 33 M. Tỷ lệ trúng cache đã 93% (AC-75 đã đạt), nên tăng cache không còn lợi nhiều.
3. **Kết quả công cụ nạp nguyên khối**: `get_ticket_docs` trả cả file (~4,7 k), `git_diff` và `run_quality_gate` chưa rút gọn.
4. **Phiên sync tốn bất thường** (Dev sync 1,26 M / lần) dù chỉ xử lý một thay đổi.

## 3. Thứ tự ưu tiên đề xuất
| # | Việc | FR | Lý do |
|---|---|---|---|
| 1 | Rút gọn kết quả công cụ: test, log, diff; tài liệu theo mục (`doc_get`) thay cả file | FR-151, FR-145 | Giảm ngữ cảnh cộng dồn, nên giảm cả đọc cache lẫn ghi cache ở mọi lượt sau |
| 2 | Đầu ra gọn: room ≤ 5 dòng, sửa tài liệu theo mục, không viết lại file | FR-152 | Đầu ra chiếm ~1/3 chi phí |
| 3 | Phiên sync: model rẻ, ngân sách token, giới hạn lượt | FR-153, FR-146 | Phiên có chi phí trên mỗi lần gọi cao nhất |
| 4 | Ngữ cảnh theo vai × bước, không nạp lại cùng hash | FR-144, FR-147 | Bớt ~4 k nạp sẵn mỗi phiên, nhân với số lượt |
| 5 | Định dạng tài liệu, chỉ mục, lint | FR-134 → FR-143 | Cần có trước để `doc_get` lấy đúng mục |
| 6 | Thứ tự tĩnh/động, lessons có thẻ | FR-148 → FR-150 | Cache đã 93%, ưu tiên thấp |

Đề xuất cho AC-74: đo thêm **token quy theo giá** (vào + 0,1 × đọc cache + 1,25 × ghi cache + 5 × ra) bên cạnh tổng token thô. Tổng thô gần như chỉ là đọc cache, nên nó đánh giá thấp hai mục tiết kiệm lớn là đầu ra và ghi cache.

## 4. Baseline 5 ticket mẫu (FR-133): CHƯA CHẠY
Cần `AgentProvider` thật (Claude Code), tốn hạn mức của tài khoản, mỗi ticket chạy hết luồng mất 10–40 phút. Chờ PMO đồng ý mới chạy.

Cách chạy (DevMap đã ghi `logs/tokens.jsonl` cho mỗi lần gọi):
1. `samples/shop` đăng ký thành dự án `shop`, xoá `logs/tokens.jsonl` cũ.
2. Tạo và chạy hết luồng 5 ticket: FEAT nhẹ (sửa thông báo lỗi ở order-service), FEAT chuẩn (hoàn tiền một phần, order → payment), MAINT (tách lớp Controller → Repository ở order-service), BUG (notification bỏ sót event), mở lại vì bug (Báo bug trên ticket FEAT chuẩn đã Done).
3. `devmap tokens report shop` cho từng ticket (`--ticket`), dán kết quả vào bảng dưới. Ghi thêm số AC đạt và số vòng tự sửa.

| Ticket | Lần gọi | Tổng token | Quy theo giá | Ra | Trúng cache | AC đạt | Vòng tự sửa |
|---|---:|---:|---:|---:|---:|---:|---:|
| FEAT nhẹ | | | | | | | |
| FEAT chuẩn | | | | | | | |
| MAINT | | | | | | | |
| BUG | | | | | | | |
| Mở lại vì bug | | | | | | | |
