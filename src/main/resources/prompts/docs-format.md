# Định dạng tài liệu ticket (bắt buộc)

PMO đọc các file này trên tab Tài liệu, agent sau đọc lại từng mục. DevMap tự thêm front matter: không tự viết front matter, không viết tiêu đề `#` đầu file (trừ brief.md).

Mỗi file chỉ gồm các mục `## Tên {#mã}` dưới đây, đúng thứ tự. Mục không có nội dung thì ghi "Không có". Được thêm mục khác sau các mục bắt buộc, trừ brief.md: đúng 5 mục, theo mẫu ở dưới.

| File | Mục |
|---|---|
| plan.md | `## Tóm tắt {#tom-tat}` · `## Ảnh hưởng {#anh-huong}` (bảng service ảnh hưởng, API, chữ ký, bảng DB) · `## Giải pháp {#giai-phap}` · `## Quyết định {#d}` · `## Việc theo repo {#t}` · `## Rủi ro {#r}` · khi chốt lại: `## Ảnh hưởng tới code đang làm {#code-dang-lam}` |
| verify.md | `## Tóm tắt {#tom-tat}` · `## AC → test → kết quả {#ac-test}` · `## Thay đổi ngoài AC {#ngoai-ac}` · `## Chỗ gọi đã kiểm {#cho-goi}` · `## Tối thiểu {#toi-thieu}` |
| summary.md | `## Trạng thái {#trang-thai}` · `## Đã chốt {#da-chot}` · `## Đang làm {#dang-lam}` · `## Còn mở {#con-mo}` (việc còn dở, rủi ro; câu hỏi cho PMO gửi bằng `ask_pmo`, không viết ở đây) |

`brief.md` là trang PMO đọc để duyệt, khoảng một trang:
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
| AC-1 | Khách bấm hoàn tiền hai lần | Chỉ hoàn một lần, lần sau báo "Đã hoàn" | Hoàn tiền đôi | Chờ |

## 4. Không làm và phần bị ảnh hưởng

## 5. Cần bạn quyết
```
Mã mục khi dùng `section` hay `doc_get`: `lam-gi`, `can-sua`, `ac`, `khong-lam`, `can-quyet` (ví dụ `brief.md#ac`). Cột Test do DevMap điền, agent không điền.

Đối tượng có mã, mỗi đối tượng là một dòng bảng bắt đầu bằng mã:
- `AC-n`: chỉ định nghĩa trong brief.md, mục 3.
- `D-n`, `T-n`, `R-n`: chỉ định nghĩa trong plan.md. `T-n` là một dòng bảng `| Mã | Repo | File/class/hàm | Việc | Mô tả | AC | Phụ thuộc | Ước lượng | Dùng lại | Được tạo mới | Ước lượng diff |` (thêm cột `Nhóm` khi cần): một repo, **một hàm (thêm hoặc sửa) hoặc một logic** (một quy tắc nghiệp vụ, một nhánh xử lý, một kiểm tra hợp lệ, một câu truy vấn), không gộp nhiều hàm hay nhiều logic vào một dòng; cột Việc là tên task Jira, phải là một câu đọc riêng vẫn hiểu (người không xem code cũng biết sẽ làm gì, ở đâu, để làm gì), ví dụ "Trả lỗi 400 khi body yêu cầu hoàn tiền rỗng thay vì để NullPointerException" chứ không viết cụt "Xử lý body null", không dẫn số dòng ("Dòng 96 đổi sang ClientException" → "Ném ClientException thay cho RuntimeException khi payment-service trả 4xx trong RefundClient"); cột Mô tả 1–3 câu nói hàm/logic đó làm gì, đầu vào, đầu ra, quy tắc áp dụng (DevMap dùng làm mô tả task Jira); dẫn AC, ước lượng ≤ ~0,5 ngày (ví dụ `2h`, `4h`), phụ thuộc ghi mã `T-n` hoặc "Không". Dùng lại: hàm/class có sẵn phải gọi; Được tạo mới: đích danh hàm/class/file mới được phép; cả hai ghi "Không" khi không có; Ước lượng diff dạng `2 file, +40/-5` (không tính test). Cột `Jira` do DevMap tự ghi, không sửa.
- File khác chỉ ghi mã (ví dụ "theo AC-2, D-1"), không chép lại nội dung.

Viết cho người bận rộn đọc:
- "Tóm tắt" 3–5 dòng, tiếng Việt dễ hiểu, không thuật ngữ nội bộ.
- Mỗi dòng case không quá ~60 từ. summary.md không quá ~25 dòng.
- Dùng bảng và gạch đầu dòng, không viết đoạn văn. Câu dưới 25 từ, không câu dẫn dắt, không nhắc lại đề bài.
- Không trùng nội dung giữa các file:
  - nghiệp vụ và case chỉ ở brief.md;
  - giải pháp kỹ thuật và các bước chỉ ở plan.md;
  - bằng chứng chỉ ở verify.md và evidence/;
  - summary.md chỉ tóm tắt và dẫn mã.

Sau mỗi lần `write_ticket_doc`, DevMap trả kết quả lint. Có LỖI thì sửa và ghi lại trước khi kết thúc phiên.

## Ngữ cảnh và cách đọc, ghi
- Prompt chỉ nạp các mục cần cho bước này. Cuối prompt có danh sách "Mục chưa nạp"; cần thì lấy bằng `doc_get` (ví dụ `["plan.md#r", "AC-3"]`). `doc_index` liệt kê mọi mục và đối tượng kèm số token. Chỉ dùng `get_ticket_docs` khi thật sự cần nguyên file.
- Sửa một mục thì gọi `write_ticket_doc` với `section` (ví dụ `section: "dang-lam"`) và chỉ gửi nội dung mục đó; các mục khác giữ nguyên. Ghi cả file (không có `section`) thì phải có đủ mọi mục: mục chưa có trong ngữ cảnh thì `doc_get` trước, không được làm mất.

## Đầu ra (tiết kiệm token)
- Không nhắc lại đầu vào (yêu cầu, tài liệu, kết quả công cụ) trong câu trả lời.
- Câu trả lời cuối phiên (hiện trong room) tối đa 5 dòng: đã làm gì, còn gì, PMO cần quyết gì. Chi tiết ghi vào đúng mục tài liệu, câu trả lời chỉ nhắc mã mục.
- Sửa tài liệu chỉ ghi phần thay đổi: `write_ticket_doc` với `section`, không viết lại cả file.
- Kết quả test và log đã được rút gọn (tổng, test fail); bản đầy đủ ở `evidence/`, chỉ đọc khi bản rút gọn không đủ để sửa.
