# Bổ sung tính năng: Tích hợp Jira theo dự án (một chiều, chỉ tạo và cập nhật nội dung)

> Dán file này cho agent trong repo `devmap/`. Agent đã có `CLAUDE.md`, `docs/SRS.md` và các file `docs/CHANGE-*.md`.

## 0. Trước khi code
1. Đọc lại `CLAUDE.md`, `docs/SRS.md`, `docs/DECISIONS.md`, `docs/CHANGE-*.md` (đặc biệt CHANGE-CR04, CHANGE-ROOM, CHANGE-OPT, CHANGE-SYNC).
2. **Khảo sát source hiện tại**: màn hình Cấu hình dự án, `config.yml` của dự án, `~/.devmap/workspaces.yml`, kho khóa, luồng sự kiện (SA phân tích xong, chốt lại), định dạng `plan.md` với các mục `T-n`, thẻ trong room, hàng đợi đồng bộ, lớp lọc bí mật, quy ước tên branch và commit. Không giả định; bám theo code đang có.
3. Viết kế hoạch ngắn, ghi quyết định vào `docs/DECISIONS.md`, rồi làm luôn.

## 1. Mục tiêu và phạm vi
Mỗi dự án có mục **Cấu hình → Jira** với công tắc **Bật/Tắt**. Khi bật:
- Sau khi SA phân tích xong, DevMap dựng **cây chia task** từ `plan.md` (các `T-n`) và `analysis.md` (AC), hiện thẻ cho PMO duyệt, rồi **đẩy lên Jira** để báo cáo.
- Khi kế hoạch thay đổi sau khi đã đẩy, DevMap đề xuất **cập nhật nội dung** issue, cũng qua thẻ duyệt.
- **Trạng thái trên Jira do PMO tự đổi.** DevMap không bao giờ chuyển trạng thái, không xoá issue.

**Ngoài phạm vi**: đồng bộ trạng thái, đọc thay đổi từ Jira về, tự comment khi Done, webhook, cho agent gọi Jira.

## 2. Cơ chế kỹ thuật
- `devmap.jar` gọi thẳng **Jira REST API** từ máy PMO bằng `java.net.http.HttpClient`. Không plugin trên Jira, không server trung gian.
- Hỗ trợ hai loại:

| | Jira Cloud | Jira Server / Data Center |
|---|---|---|
| API | REST v3 | REST v2 |
| Xác thực | Email + API token (Basic) | Personal Access Token (Bearer) |
| Mô tả issue | ADF (JSON) | Wiki markup |
| Gắn vào Epic | trường `parent` | trường tuỳ biến Epic Link (tự dò, hoặc PMO chọn) |

- Tự nhận loại khi kiểm tra kết nối (thông tin server/deployment type), PMO sửa được.
- **Kiểm tra tài liệu API chính thức của Atlassian cho từng endpoint trước khi code** (đường dẫn, endpoint tìm kiếm JQL hiện hành, định dạng bulk create). Không đoán; ghi phiên bản API đã dùng vào `docs/DECISIONS.md`.
- Token lưu trong **kho khóa của hệ điều hành**, gắn với dự án. Không ghi vào `config.yml`, log hay folder dữ liệu.
- **Agent không gọi Jira và không thấy token.** Bước gửi do code của DevMap thực hiện sau khi PMO duyệt.

## 3. Yêu cầu chức năng

### 3.1 Cấu hình theo dự án
| Mã | Yêu cầu |
|---|---|
| FR-161 | Trong không gian của mỗi dự án (`localhost:7070/<dự án>`), menu Cấu hình có tab **Jira** với công tắc **Bật tích hợp Jira**. Mặc định **Tắt**. Tắt thì không hiện thẻ, nút, chip hay gợi ý nào liên quan tới Jira trong dự án đó. |
| FR-162 | Phần **Kết nối**: loại (Cloud / Server-DC, tự nhận), Jira URL, email (Cloud), token (ô mật khẩu, lưu kho khóa; sau khi lưu chỉ hiện "đã lưu" và nút Thay), nút **Kiểm tra kết nối** hiển thị tên tài khoản và loại Jira. |
| FR-163 | Phần **Project**: chọn project key từ danh sách project tài khoản có quyền tạo issue. Sau khi chọn, DevMap đọc metadata tạo issue của project (loại issue, trường bắt buộc, component, label sẵn có) và lưu tạm. Nút **Làm mới metadata**. |
| FR-164 | Phần **Ánh xạ loại issue**: FEAT → (mặc định Story), MAINT → (Task), BUG → (Bug), việc `T-n` → (Sub-task), task lớn → (Epic). Danh sách chọn lấy từ metadata thật; loại nào project không có thì báo rõ. |
| FR-165 | Phần **Ánh xạ trường**: repo/service → Component (bảng ánh xạ từng repo; chưa có component thì để trống hoặc chọn), mức rủi ro → Label (mặc định `risk-light`, `risk-standard`, `risk-deep`), người nhận (mặc định tài khoản hiện tại, có thể để trống), ước lượng → trường ước lượng của project (nếu có). **Trường bắt buộc chưa ánh xạ** phải được PMO chọn giá trị mặc định trước khi lưu. |
| FR-166 | Phần **Chia task**: ngưỡng chia thành Sub-task (mặc định: từ 2 repo trở lên, hoặc từ 4 `T-n`, hoặc tổng ước lượng > 2 ngày); ngưỡng dùng Epic (mặc định: > 3 service hoặc nhiều nhóm tính năng); thời điểm hiện thẻ `jira.push_after` = `analysis` (mặc định) hoặc `approval`. |
| FR-167 | Phần **Tuỳ chọn**: dùng model rẻ để viết lại tiêu đề cho dễ đọc (mặc định tắt, tắt thì dùng mẫu cố định); thêm link PR vào issue khi PMO xác nhận push (mặc định tắt, dùng khi Git hosting chưa tích hợp với Jira); hiện gợi ý trạng thái Jira trên ticket (mặc định bật). |
| FR-168 | Nút **Đẩy thử**: tạo một issue mẫu có label `devmap-test`, hiện link để PMO kiểm tra rồi tự xoá trên Jira. |
| FR-169 | Cấu hình không bí mật (URL, loại, project key, ánh xạ, ngưỡng, tuỳ chọn, trạng thái bật/tắt) lưu ở `config.yml` của dự án, phần `jira:`, nên được đồng bộ giữa các máy. Email và token **không** lưu ở đây; máy mới cần nhập lại token, giao diện báo rõ "Chưa có token trên máy này". |

Ví dụ `config.yml`:
```yaml
jira:
  enabled: true
  type: cloud              # cloud | server
  url: https://lendbiz.atlassian.net
  project_key: LB
  issue_types: { FEAT: Story, MAINT: Task, BUG: Bug, TASK_ITEM: Sub-task, LARGE: Epic }
  components: { order-service: Order, payment-service: Payment }
  risk_labels: { LIGHT: risk-light, STANDARD: risk-standard, DEEP: risk-deep }
  week_label:
    enabled: true
    format: "Week_{w}"     # {w} số tuần, {ww} số tuần 2 chữ số, {yyyy} năm theo tuần ISO
    apply_to: all          # all | parent_only
    on_update: keep        # keep | add_current
  required_defaults: { customfield_10050: "Team A" }
  split: { min_repos: 2, min_items: 4, max_estimate_days: 2, epic_min_services: 4 }
  push_after: analysis     # analysis | approval
  options: { ai_titles: false, add_pr_link: false, status_hint: true }
```

### 3.2 Dựng cây chia task
| Mã | Yêu cầu |
|---|---|
| FR-170 | Khi tích hợp bật và sự kiện "SA phân tích xong" (hoặc "PMO chốt" nếu `push_after: approval`) xảy ra, `JiraDraftBuilder` dựng bản nháp **từ tài liệu đã có, không gọi LLM** (trừ tuỳ chọn tiêu đề): |
| | • Dưới ngưỡng chia: một issue duy nhất theo loại ticket. |
| | • Vượt ngưỡng chia: issue cha (Story/Task/Bug) + mỗi `T-n` một Sub-task. |
| | • Vượt ngưỡng Epic: Epic → Story theo nhóm (nhóm theo trường `group` của `T-n` nếu SA ghi, không có thì theo repo) → Sub-task. |
| FR-171 | Nội dung theo mẫu: tiêu đề issue cha = tên ticket; mô tả = mục Tóm tắt + Phạm vi + bảng AC của `analysis.md`, chuyển sang ADF hoặc wiki markup; Sub-task: tiêu đề = tiêu đề `T-n`, mô tả = nội dung `T-n` + danh sách AC được dẫn; Component theo repo; label `devmap`, `devmap-<mã ticket>`, `devmap-<mã ticket>-T<n>`, nhãn mức rủi ro, nhãn tuần (FR-186); phụ thuộc giữa các `T-n` → liên kết *blocks*. |
| FR-172 | Bản nháp **không chứa** đoạn code, kết quả truy vấn DB, đường dẫn máy, và đi qua lớp lọc bí mật trước khi hiển thị và trước khi gửi. |
| FR-186 | **Nhãn tuần**: mỗi issue được tạo có thêm label theo tuần hiện tại, mặc định dạng `Week_<số tuần>`, ví dụ `Week_50`. Quy tắc: số tuần theo **chuẩn ISO 8601** (tuần bắt đầu thứ Hai, tuần 1 là tuần chứa thứ Năm đầu tiên của năm); tính theo **ngày PMO bấm Đẩy**, múi giờ của máy PMO (mặc định Asia/Ho_Chi_Minh); `{w}` không thêm số 0 ở đầu (`Week_5`), `{ww}` có 2 chữ số (`Week_05`); `{yyyy}` là năm theo tuần ISO (ngày 01/01/2027 thuộc tuần 53 của năm 2026). Cấu hình trong tab Jira: bật/tắt (mặc định bật), định dạng, áp dụng cho tất cả issue hay chỉ issue cha, và khi cập nhật thì giữ nhãn tuần cũ (mặc định) hay thêm nhãn tuần hiện tại. Không bao giờ xoá nhãn tuần đã có. Định dạng phải hợp lệ cho label Jira (không khoảng trắng); ô cấu hình hiện xem trước nhãn của tuần hiện tại. Thẻ "Đẩy lên Jira" hiển thị nhãn tuần sẽ gắn để PMO thấy trước. |
| FR-173 | SA phải viết `T-n` theo quy tắc: một repo; test được độc lập; dẫn ít nhất một AC; ước lượng ≤ khoảng 1 ngày; ghi phụ thuộc. Bổ sung quy tắc này vào prompt của SA và vào `devmap docs lint` (cảnh báo khi vi phạm). |

### 3.3 Duyệt và đẩy
| Mã | Yêu cầu |
|---|---|
| FR-174 | Room hiện **thẻ "Đẩy lên Jira"** (viền vàng như thẻ quyết định) ngay dưới thẻ chốt giải pháp nếu có: cây Epic → Story → Sub-task, mỗi mục có tiêu đề, loại, component, AC, ước lượng, phụ thuộc. PMO có thể **đổi tên, gộp, tách, bỏ** từng mục và sửa mô tả issue cha. Nút **Đẩy lên Jira** / **Bỏ qua**. |
| FR-175 | `JiraPushService` đẩy theo thứ tự: Epic → issue cha → Sub-task (tạo hàng loạt nếu API hỗ trợ) → liên kết. Trước khi tạo mỗi mục, kiểm `jira.json` và tìm theo label `devmap-<mã>-T<n>` để **không tạo trùng**. |
| FR-176 | Đẩy xong, ghi key ngược về: `external_ref` trong `task.md` (key issue cha); trường `jira:` trên từng dòng `T-n` trong `plan.md`; `tasks/<mã>/jira.json` (key từng mục, dấu nội dung đã gửi, thời điểm). Thẻ chuyển thành "Đã đẩy lên Jira" với link từng issue. |
| FR-177 | Nếu ticket chưa vào Triển khai, tên branch dùng key issue cha theo quy ước dự án; commit ở mỗi repo thêm key của Sub-task tương ứng (ví dụ dòng cuối `Refs: LB-124`). Nếu branch đã tạo trước khi có key, không đổi tên branch; chỉ thêm key vào các commit sau. |
| FR-178 | Lỗi giữa chừng: thẻ hiện mục nào đã tạo, mục nào lỗi và lý do dễ hiểu (thiếu quyền, trường bắt buộc, component không tồn tại…); nút **Thử lại** chỉ gửi phần còn thiếu. Lỗi HTTP 429 thì chờ theo `Retry-After`; mất mạng thì vào hàng đợi và hiện "Có thay đổi chưa gửi Jira". |
| FR-179 | **Bỏ qua**: ticket đi tiếp bình thường, không có Jira key. Menu ⋯ của ticket có mục **Đẩy lên Jira** để dựng lại thẻ bất cứ lúc nào. |

### 3.4 Cập nhật khi kế hoạch thay đổi
| Mã | Yêu cầu |
|---|---|
| FR-180 | Khi `plan.md` hoặc AC đổi (sau chốt lại, hoặc cập nhật kỹ thuật của SA) và ticket đã có issue trên Jira, room hiện **thẻ "Cập nhật Jira"** liệt kê: `T-n` mới → tạo Sub-task; `T-n` bị sửa → cập nhật tiêu đề, mô tả; `T-n` bị bỏ → **không xoá**, thêm comment "Không còn trong phạm vi (plan v<n>)"; mô tả issue cha đổi → cập nhật. PMO bỏ chọn được từng mục rồi bấm **Cập nhật**. |
| FR-181 | Trước khi cập nhật một issue, đọc nội dung hiện tại trên Jira và so với dấu nội dung đã lưu. Nếu khác (PMO hoặc người khác đã sửa trên Jira), **không ghi đè**: hiện hai bản cạnh nhau, PMO chọn giữ bản Jira, dùng bản DevMap, hoặc bỏ qua mục đó. |

### 3.5 Hiển thị và tiện ích
| Mã | Yêu cầu |
|---|---|
| FR-182 | Danh sách task: chip Jira key cạnh mã ticket, bấm mở issue trên Jira. Tab Tài liệu: mỗi `T-n` hiện chip key của Sub-task. |
| FR-183 | **Gợi ý trạng thái** (khi bật): cột thông tin của ticket hiện "Jira nên là: <trạng thái>" theo bảng gợi ý có thể chỉnh (Phân tích → To Do; Triển khai/Kiểm chứng → In Progress; Chờ duyệt kết quả → In Review; Done → Done) và nút **Mở issue**. Chỉ hiển thị, **không ghi gì lên Jira**. |
| FR-184 | Tuỳ chọn thêm link PR (FR-167): khi PMO xác nhận push code thành công, thêm link PR vào issue cha (remote link). Đây là lần ghi duy nhất xảy ra ngoài thẻ duyệt Jira, nên chỉ chạy khi PMO đã bật tuỳ chọn. |

### 3.6 Lệnh CLI
| Mã | Yêu cầu |
|---|---|
| FR-185 | `devmap jira status` (bật/tắt, kết nối, project), `devmap jira test`, `devmap jira draft <mã>` (in bản nháp), `devmap jira push <mã>` (vẫn hỏi xác nhận trên terminal), `devmap jira refresh-meta`. |

## 4. Ràng buộc và an toàn
- Module `jira` tách riêng theo Controller → Service → Repository: `JiraClient`, `JiraDraftBuilder`, `JiraPushService`, `JiraConfigService`.
- **Danh sách thao tác được phép cố định trong code**: đọc tài khoản, đọc project và metadata, tìm kiếm JQL, tạo issue, tạo hàng loạt, tạo liên kết, sửa tiêu đề/mô tả/trường đã ánh xạ, thêm comment, thêm remote link. **Không có hàm** chuyển trạng thái hay xoá issue (trừ việc PMO tự xoá issue `devmap-test` trên Jira).
- Mọi lần gửi đều có thẻ duyệt hoặc lệnh xác nhận, trừ FR-184 khi PMO đã bật.
- Không để agent có công cụ gọi Jira; agent chỉ viết `T-n` trong `plan.md`.
- Mọi nội dung gửi đi qua lớp lọc bí mật; ghi nhật ký: thời điểm, ticket, thao tác, issue key, kết quả, **không** ghi token hay nội dung đầy đủ.
- Hỗ trợ proxy HTTP của hệ thống; timeout 15 giây mỗi request.
- Giao diện HTML/CSS/JS thuần, tiếng Việt mặc định, theo nguyên tắc dễ dùng của CR-04 (chỉ hiện nút hợp lệ, thẻ ghim, ngôn ngữ đời thường).

## 5. Kiểm thử
Dùng **Jira giả lập** (WireMock hoặc server HTTP giả trong test) cho cả Cloud và Server, thêm một lượt kiểm thủ công với Jira thật của PMO.

- [ ] **AC-83 Bật/tắt**: dự án tắt Jira không hiện bất kỳ thẻ, chip, gợi ý nào; bật lên mới hiện. Hai dự án có cấu hình Jira độc lập.
- [ ] **AC-84 Cấu hình**: kiểm tra kết nối đúng/sai token; project có trường bắt buộc chưa ánh xạ thì không cho lưu; token không xuất hiện trong `config.yml`, log, folder dữ liệu.
- [ ] **AC-85 Máy mới**: `config.yml` đồng bộ sang máy khác, giao diện báo "Chưa có token trên máy này", không đẩy được cho tới khi nhập token.
- [ ] **AC-86 Một issue**: ticket mức Nhẹ 1 `T-n` → bản nháp là một issue, không Sub-task.
- [ ] **AC-87 Chia Sub-task**: ticket chạm 2 repo, 5 `T-n` có phụ thuộc → Story + 5 Sub-task + liên kết *blocks* đúng; component và label đúng; mô tả có bảng AC đúng định dạng ADF (Cloud) và wiki (Server).
- [ ] **AC-88 Epic**: ticket vượt ngưỡng Epic → Epic → Story theo nhóm → Sub-task, gắn Epic đúng cách theo loại Jira.
- [ ] **AC-89 Duyệt**: PMO gộp 2 mục, đổi tên 1 mục, bỏ 1 mục → Jira nhận đúng cấu trúc đã sửa; bấm Bỏ qua thì không có request ghi nào.
- [ ] **AC-90 Ghi key**: sau khi đẩy, `external_ref`, `plan.md` và `jira.json` có key; commit sau đó chứa key Sub-task đúng repo.
- [ ] **AC-91 Chống trùng**: giả lập lỗi sau khi tạo 3/5 Sub-task → Thử lại chỉ tạo 2 mục còn lại; bấm đẩy lần nữa không tạo thêm issue nào.
- [ ] **AC-92 429 và mất mạng**: 429 thì chờ theo `Retry-After`; mất mạng thì vào hàng đợi, có mạng tự gửi.
- [ ] **AC-93 Cập nhật**: chốt lại làm thêm 1 `T-n`, sửa 1, bỏ 1 → thẻ Cập nhật Jira đúng 3 mục; mục bỏ chỉ có comment, issue không bị xoá; không request chuyển trạng thái nào được gửi.
- [ ] **AC-94 Không ghi đè**: issue đã bị sửa trên Jira → hiện so sánh, không ghi đè khi PMO chưa chọn.
- [ ] **AC-95 Không có thao tác cấm**: quét toàn bộ request trong bộ test, không có request chuyển trạng thái hay xoá issue; không có đường nào để agent gọi Jira.
- [ ] **AC-96 Bí mật**: `T-n` cố ý chứa một token giả và một đường dẫn máy → bản nháp và request gửi đi đã được che.
- [ ] **AC-97 Gợi ý trạng thái**: đổi trạng thái ticket thì gợi ý đổi theo; không có request ghi lên Jira.
- [ ] **AC-98 Nhãn tuần**: đẩy ngày 07/12/2026 thì mọi issue có label `Week_50`; đẩy ngày 01/01/2027 ra `Week_53` (ISO); định dạng `Week_{ww}` cho ngày 02/02/2026 ra `Week_06`; `apply_to: parent_only` chỉ gắn cho issue cha; cập nhật ở tuần sau với `on_update: keep` không đổi nhãn, với `add_current` thêm nhãn tuần mới và giữ nhãn cũ; định dạng có khoảng trắng bị từ chối khi lưu.

## 6. Bàn giao
- Code, test, Jira giả lập trong test.
- Cập nhật `docs/USER_GUIDE.md` (mục "Tích hợp Jira": tạo API token/PAT, bật cho dự án, ánh xạ, duyệt và đẩy, xử lý lỗi thường gặp), `docs/TEST_PLAN.md` (gồm checklist kiểm thủ công với Jira thật), `docs/DECISIONS.md`.
- Viết `docs/CHANGE-JIRA.md` tóm tắt FR-161 → FR-186, AC-83 → AC-98, phần `jira:` trong `config.yml` và các thẻ mới, để PMO cập nhật vào tài liệu SRS gốc.
- Commit nhỏ theo bước, prefix `JIRA:`. Không push.
- Báo cáo cuối: việc đã làm, kết quả test, AC đã đạt, các điểm cần PMO kiểm với Jira thật của công ty (trường bắt buộc, Epic Link, workflow).
