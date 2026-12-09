# CHANGE-JIRA – Tích hợp Jira theo dự án (một chiều, chỉ tạo và cập nhật nội dung)

Tóm tắt để PMO cập nhật vào SRS gốc. Chi tiết quyết định ở `DECISIONS.md` D-97, kiểm thử ở `TEST_PLAN.md` mục "Tích hợp Jira".

## Phạm vi
- Mỗi dự án có **Cấu hình → Jira**, mặc định **Tắt**. Tắt thì không có thẻ, nút, chip hay gợi ý Jira nào.
- Bật: sau khi SA phân tích xong (hoặc PMO chốt), DevMap dựng cây task từ `plan.md` (`T-n`) và `analysis.md` (AC), PMO duyệt trên thẻ, DevMap đẩy lên Jira.
- Kế hoạch đổi sau khi đẩy: thẻ "Cập nhật Jira" đề xuất sửa nội dung, cũng qua PMO duyệt.
- **Trạng thái Jira do PMO tự đổi.** DevMap không chuyển trạng thái, không xoá issue.
- Ngoài phạm vi: đồng bộ trạng thái, đọc thay đổi từ Jira về, tự comment khi Done, webhook, agent gọi Jira.

## Yêu cầu chức năng

| Mã | Tóm tắt |
|---|---|
| FR-161 | Tab Jira trong Cấu hình mỗi dự án, công tắc Bật (mặc định Tắt) |
| FR-162 | Kết nối: loại (Cloud / Server-DC, tự nhận), URL, email (Cloud), token (kho khóa của HĐH), Kiểm tra kết nối |
| FR-163 | Chọn project có quyền tạo issue; đọc và lưu tạm metadata tạo issue; nút Làm mới metadata |
| FR-164 | Ánh xạ loại issue FEAT/MAINT/BUG/việc T-n/task lớn, chọn từ metadata thật, báo loại project không có |
| FR-165 | Ánh xạ repo → Component, mức rủi ro → Label, người nhận, trường ước lượng; trường bắt buộc chưa ánh xạ phải có giá trị mặc định mới lưu được |
| FR-166 | Ngưỡng chia Sub-task, ngưỡng Epic, `push_after` = `analysis` / `approval` |
| FR-167 | Tuỳ chọn: tiêu đề bằng model rẻ (tắt), link PR khi xác nhận push (tắt), gợi ý trạng thái (bật) |
| FR-168 | Đẩy thử: một issue `devmap-test`, hiện link, PMO tự xoá trên Jira |
| FR-169 | Cấu hình không bí mật ở `config.yml` (`jira:`), đồng bộ giữa máy; email + token không lưu ở đó; máy mới báo "Chưa có token trên máy này" |
| FR-170 | `JiraDraftBuilder` dựng cây từ tài liệu, không gọi LLM: một issue / cha + Sub-task / Epic → Story theo nhóm → Sub-task |
| FR-171 | Nội dung theo mẫu (Tóm tắt, Phạm vi, bảng AC; ADF hoặc wiki), mỗi Sub-task có mục Mô tả (cột Mô tả của `T-n`); Component theo repo; **chỉ gắn nhãn đã cấu hình** (nhãn tuần, nhãn rủi ro nếu PMO điền), không tự thêm `devmap-*`; phụ thuộc → *blocks* |
| FR-172 | Không code, kết quả truy vấn, đường dẫn máy; qua lớp lọc bí mật trước khi hiển thị và trước khi gửi |
| FR-173 | Quy tắc viết `T-n` (một repo, **một hàm hoặc một logic**, có Mô tả, test độc lập, dẫn AC, ≤ ~0,5 ngày, ghi phụ thuộc) trong prompt SA và `devmap docs lint` |
| FR-174 | Thẻ "Đẩy lên Jira" (viền vàng): cây issue; đổi tên, gộp, tách, bỏ, sửa mô tả cha; Đẩy lên Jira / Bỏ qua |
| FR-175 | Đẩy theo thứ tự Epic → cha → Sub-task (hàng loạt) → liên kết; kiểm `jira.json` trước khi tạo (không còn tìm theo label) |
| FR-176 | Ghi key về `external_ref` (task.md), cột Jira của bảng `T-n` (plan.md), `jira.json`; thẻ thành "Đã đẩy lên Jira" |
| FR-177 | Branch chưa tạo dùng key issue cha; commit thêm `Refs: <key Sub-task của repo>` |
| FR-178 | Lỗi giữa chừng: mục nào đã tạo, mục nào lỗi, lý do dễ hiểu; Thử lại chỉ gửi phần thiếu; 429 chờ `Retry-After`; mất mạng vào hàng đợi |
| FR-179 | Bỏ qua: ticket đi tiếp không có key; menu ⋯ → Đẩy lên Jira dựng lại thẻ |
| FR-180 | Thẻ "Cập nhật Jira": `T-n` mới → tạo; sửa → cập nhật; bỏ → comment "Không còn trong phạm vi (plan v<n>)"; mô tả cha đổi → cập nhật |
| FR-181 | Đọc bản trên Jira, khác dấu đã gửi thì không ghi đè: so sánh hai bản, PMO chọn |
| FR-182 | Chip key cạnh mã ticket trong danh sách và ở đầu room; chip key từng `T-n` trong trang tài liệu |
| FR-183 | "Jira nên là: <trạng thái>" theo bảng chỉnh được, chỉ hiển thị |
| FR-184 | Tuỳ chọn link PR: khi PMO xác nhận push, thêm remote link (link branch) vào issue cha |
| FR-185 | `devmap jira status | test | draft <dự án> <mã> | push <dự án> <mã> | refresh-meta` |
| FR-186 | Nhãn tuần ISO 8601 (`Week_{w}`, `{ww}`, `{yyyy}`), theo ngày bấm Đẩy; áp dụng mọi issue / chỉ cha; khi cập nhật giữ / thêm tuần hiện tại; không xoá nhãn cũ |
| FR-187 | Form tạo ticket (Jira bật): chọn project Jira (mặc định `project_key`) và mã ticket cha tuỳ chọn; lưu ở `jira.json` |
| FR-188 | Có ticket cha: mỗi `T-n` (hoặc chính ticket khi chưa có `T-n`) là Sub-task của issue cha, trong project của cha; DevMap không tạo/sửa issue cha; cha không tồn tại hoặc là Sub-task thì báo lỗi |
| FR-188a | Form tạo ticket (Jira bật): ô "Tạo task Jira", mặc định chọn; bỏ chọn thì ticket bắt đầu ở trạng thái Bỏ qua (như FR-179), bật lại ở menu ⋯ → Đẩy lên Jira |

## Tiêu chí nghiệm thu
AC-83 → AC-98 như trong `PROMPT_JIRA.md` §5; test tự động và kiểm tay ở `TEST_PLAN.md`.

## `config.yml` – phần `jira:`

```yaml
jira:
  enabled: true
  type: cloud              # cloud | server
  url: https://congty.atlassian.net
  project_key: LB
  issue_types: { FEAT: Story, MAINT: Task, BUG: Bug, TASK_ITEM: Sub-task, LARGE: Epic }
  components: { order-service: Order, payment-service: Payment }
  risk_labels: { LIGHT: "", STANDARD: "", DEEP: "" }   # rỗng = không gắn; chỉ nhãn tuần mặc định
  week_label: { enabled: true, format: "Week_{w}", apply_to: all, on_update: keep }
  required_defaults: { customfield_10050: "Team A" }
  split: { min_repos: 2, min_items: 4, max_estimate_days: 2, epic_min_services: 4 }
  push_after: analysis     # analysis | approval
  options: { ai_titles: false, add_pr_link: false, status_hint: true }
  assignee: me             # me | "" (không gán) | accountId (Cloud) / tên (Server)
  estimate_field: ""       # "" | timetracking | customfield_xxx (số ngày)
  epic_link_field: ""      # Server/DC; "" = tự dò
  title_prefix: "[BE]"     # thêm trước tiêu đề mọi issue DevMap tạo; "" = không thêm
  status_hints: { new: To Do, analysis: To Do, wait_approval: To Do, ready: To Do, implement: In Progress, verify: In Progress, wait_confirm: In Review, done: Done }
```

Ba khoá cuối (`assignee`, `estimate_field`, `epic_link_field`) và `status_hints` là phần bổ sung so với ví dụ trong PROMPT_JIRA, để hiện thực FR-165 và FR-183.

## File mới trong folder dữ liệu
- `tasks/<mã>/jira.json`: key từng mục, dấu nội dung đã gửi, liên kết đã tạo, mục đã comment/bỏ, lỗi, phần chờ gửi, tiêu đề AI. Không chứa token.
- `~/.devmap/jira-meta/<dự án>.json` (của máy): metadata tạo issue.

## Thẻ mới trong room
- **Đẩy lên Jira** (viền vàng, dưới thẻ chốt giải pháp): cây issue sửa được, nhãn tuần sẽ gắn, lỗi từng mục; Đẩy lên Jira / Thử lại / Bỏ qua.
- **Có thay đổi chưa gửi Jira** (viền vàng): khi mất mạng; Thử lại ngay (DevMap cũng tự gửi mỗi phút).
- **Cập nhật Jira** (viền vàng): danh sách tạo / sửa / comment chọn được; so sánh hai bản khi issue đã bị sửa trên Jira.
- **Đã đẩy lên Jira** (ghi chú, gập được): link từng issue.

## Bổ sung định dạng `plan.md`
Bảng `T-n`: `| Mã | Repo | File/class | Việc | AC | Phụ thuộc | Ước lượng |`, thêm `Nhóm` khi cần. Cột `Jira` do DevMap ghi.
