# Tối ưu tài liệu ticket và token

> Dán file này cho agent trong repo `devmap/`. Agent đã có `CLAUDE.md`, `docs/SRS.md` và các file `docs/CHANGE-*.md`.

## 0. Bối cảnh và nguyên tắc
Token hiện đang tốn nhiều. Mục tiêu là **giảm token mà không giảm chất lượng**, đồng thời tài liệu ticket phải:
- **Agent đọc nhanh và gọn**: chỉ lấy đúng phần cần, không đọc lại phần đã biết.
- **PMO đọc hiểu được** trên tab Tài liệu đang có, bằng tiếng Việt dễ hiểu.

**Một nguồn, hai cách xem.** Mỗi tài liệu chỉ có một file nguồn. Tab Tài liệu render file đó cho PMO đọc; bộ dựng ngữ cảnh trích đúng các mục cần cho agent. **Không** tạo hai bản tài liệu riêng (một cho người, một cho máy), vì hai bản sẽ lệch nhau.

**Đo trước, sửa sau.** Không tối ưu theo cảm tính. Bước 1 là đo xem token đang đi đâu.

## 1. Bước 1 – Đo hiện trạng (làm trước mọi thay đổi)
| Mã | Yêu cầu |
|---|---|
| FR-131 | Ghi chi tiết token cho mỗi lần gọi LLM: vai (SA/Dev), bước, ticket, model; token đầu vào chia theo thành phần (system prompt, convention, lessons, schema, tài liệu ticket theo từng file/mục, chữ ký và đoạn code, kết quả công cụ, tin nhắn PMO), token đầu ra, token đọc từ cache, token ghi cache. |
| FR-132 | Lệnh `devmap tokens report [--ticket <mã>] [--since <ngày>]` và màn hình "Token" trong Cấu hình: tổng theo dự án, ticket, bước, vai; top 10 thành phần tốn nhất; tỷ lệ trúng cache. |
| FR-133 | Chạy lại 5 ticket mẫu (FEAT nhẹ, FEAT chuẩn, MAINT, BUG, mở lại vì bug) trên `samples/shop/` với `AgentProvider` thật, lưu kết quả thành **baseline** trong `docs/TOKEN_BASELINE.md`. Mọi thay đổi sau đều so với baseline này. |

Sau bước 1, báo cáo ngắn: token đang đi vào đâu nhiều nhất, và thứ tự ưu tiên tối ưu. **Dừng chờ PMO duyệt** rồi mới sang bước 2.

## 2. Bước 2 – Chuẩn hoá định dạng tài liệu
### 2.1 Quy tắc chung
| Mã | Yêu cầu |
|---|---|
| FR-134 | Mọi tài liệu ticket là Markdown có front matter YAML và **bộ tiêu đề cố định** theo từng loại file (mục 2.2). Mỗi mục có **mã ổn định** dạng `{#mã}` sau tiêu đề, ví dụ `## Tiêu chí nghiệm thu {#ac}`. |
| FR-135 | Đối tượng có mã riêng, dùng để tham chiếu chéo thay vì chép lại: `AC-n` (tiêu chí nghiệm thu), `BR-n` (business rule), `D-n` (quyết định), `Q-n` (câu hỏi cho PMO), `R-n` (rủi ro), `T-n` (việc kỹ thuật theo repo). File khác nhắc tới thì ghi mã, không chép nội dung. |
| FR-136 | **Không trùng nội dung giữa các file**: nghiệp vụ chỉ ở `analysis.md`; giải pháp kỹ thuật chỉ ở `plan.md`; bằng chứng chỉ ở `verify.md` và `evidence/`; `summary.md` chỉ tóm tắt và dẫn mã. |
| FR-137 | Ưu tiên bảng và gạch đầu dòng ngắn thay cho đoạn văn; câu dưới 25 từ; không câu dẫn dắt, không nhắc lại đề bài. |
| FR-138 | Giới hạn độ dài (token, cấu hình được): `summary.md` ≤ 300; mỗi mục "Tóm tắt" ≤ 120; mỗi AC ≤ 60; mỗi BR ≤ 60; `plan.md` mục giải pháp ≤ 800. Vượt giới hạn thì lint cảnh báo (mục 2.4). |
| FR-139 | Mỗi file bắt đầu bằng mục `## Tóm tắt {#tom-tat}`, 3–5 dòng, viết cho PMO, không thuật ngữ nội bộ. |
| FR-140 | File chỉ giữ **phiên bản hiện tại**. Phiên bản cũ lưu trong `versions/<file>/v<n>.md` (hoặc lịch sử git của folder dữ liệu). Agent không bao giờ nhận phiên bản cũ; khi cần so sánh, chỉ nhận **diff**. |

### 2.2 Bộ tiêu đề cố định
| File | Mục (theo thứ tự) |
|---|---|
| `task.md` | front matter · Tóm tắt · Yêu cầu gốc của PMO (nguyên văn, chỉ để PMO đọc) |
| `analysis.md` | Tóm tắt · Phạm vi (trong/ngoài) · Business rule (BR-n) · Tiêu chí nghiệm thu (AC-n, dạng Given/When/Then rút gọn) · Case biên · Câu hỏi đã chốt (Q-n) |
| `plan.md` | Tóm tắt · Ảnh hưởng (repo, API, chữ ký, bảng) · Giải pháp · Quyết định (D-n) · Việc theo repo (T-n, dẫn AC) · Rủi ro (R-n) · Ảnh hưởng tới code đang làm (khi chốt lại) |
| `verify.md` | Tóm tắt · Bảng AC → test → kết quả → dòng code · Thay đổi ngoài AC (phải rỗng) · Chỗ gọi bị ảnh hưởng đã kiểm · Bước đã bỏ qua |
| `summary.md` | Trạng thái · Đã chốt (dẫn mã) · Đang làm · Còn mở (dẫn Q-n, R-n) |
| `history.md` | Bảng nhật ký: thời điểm · nguồn · sự kiện · tham chiếu |

Ví dụ AC gọn:
```markdown
## Tiêu chí nghiệm thu {#ac}
| Mã | Khi | Thì | BR |
|---|---|---|---|
| AC-1 | Hoàn 30% đơn 1.000.000đ, phí 10.000đ | Hoàn 290.000đ | BR-2 |
| AC-2 | Yêu cầu hoàn > 50% | Từ chối, mã lỗi REFUND_LIMIT | BR-1 |
```

### 2.3 Chỉ mục mục tài liệu
| Mã | Yêu cầu |
|---|---|
| FR-141 | Mỗi ticket có `index.json` tự sinh: danh sách mục và đối tượng (mã, file, tiêu đề, hash, số token, tóm tắt một dòng). Cập nhật mỗi khi file thay đổi. |

### 2.4 Kiểm tra định dạng
| Mã | Yêu cầu |
|---|---|
| FR-142 | Lệnh `devmap docs lint [--ticket <mã>]` kiểm: thiếu mục bắt buộc, sai thứ tự, mã trùng hoặc mã được tham chiếu nhưng không tồn tại, nội dung trùng giữa các file (so câu gần giống), vượt giới hạn độ dài, bí mật chưa che. Agent chạy lint sau mỗi lần ghi tài liệu; lỗi thì tự sửa trước khi kết thúc phiên. |
| FR-143 | Migration: chuyển tài liệu ticket hiện có sang định dạng mới (dùng model rẻ, mục 4.3), sao lưu bản cũ, chạy lint, báo cáo ticket nào cần PMO xem lại. |

## 3. Bước 3 – Bộ dựng ngữ cảnh cho agent
| Mã | Yêu cầu |
|---|---|
| FR-144 | Ngữ cảnh mỗi lần gọi được dựng theo **bảng vai × bước → mục được nạp** (cấu hình được), thay vì nạp nguyên file. Mặc định: |

| Vai · bước | Nạp | Không nạp |
|---|---|---|
| SA · phân tích lần đầu | spec.json, schema/chữ ký liên quan (2–3 tầng) | history, verify |
| SA · phân tích lại | spec.json, diff của thay đổi, các BR/AC bị ảnh hưởng, Ảnh hưởng của plan | toàn bộ analysis cũ |
| SA · trả lời PMO | summary.md, các mục được hỏi tới (theo mã hoặc từ khoá) | các mục còn lại |
| Dev · triển khai | Giải pháp, T-n của repo đang làm, AC được T-n dẫn tới, chữ ký và đoạn code | analysis đầy đủ, history |
| Dev · phản ứng đề xuất | đề xuất + diff plan.md + đoạn code liên quan | phần plan không đổi |
| SA · kiểm chứng | AC, Phạm vi, diff code, kết quả test (rút gọn) | lời giải thích của Dev, plan chi tiết |

| Mã | Yêu cầu |
|---|---|
| FR-145 | Agent có công cụ `doc_index(ticket)` và `doc_get(ticket, mã)` để tự lấy thêm mục khi cần, thay vì được nạp sẵn mọi thứ. Mỗi lần lấy thêm được ghi vào báo cáo token. |
| FR-146 | **Ngân sách token** mỗi lần gọi theo vai và bước (cấu hình được). Vượt ngân sách thì bỏ bớt theo thứ tự ưu tiên đã cấu hình và ghi log; không cắt giữa một mục. |
| FR-147 | Không nạp lại thứ agent đã có trong cùng phiên (theo hash). Không bao giờ nạp `history.md` hay lịch sử chat vào ngữ cảnh. |

## 4. Bước 4 – Prompt caching, kết quả công cụ, đầu ra, chọn model
### 4.1 Prompt caching
| Mã | Yêu cầu |
|---|---|
| FR-148 | Thứ tự ngữ cảnh cố định: **phần tĩnh trước** (system prompt theo vai → coding convention → quy tắc kiến trúc → schema chung → lessons) rồi mới đến **phần động** (tài liệu ticket, code, câu hỏi). Phần tĩnh phải giống nhau từng byte giữa các lần gọi: không chèn thời gian, mã ticket, đường dẫn máy, thứ tự không ổn định (sắp xếp khoá JSON, danh sách). |
| FR-149 | Đặt điểm ngắt cache sau phần tĩnh; theo dõi tỷ lệ trúng cache trong báo cáo token. Phần tĩnh thay đổi (ví dụ cập nhật convention) thì ghi log để biết vì sao cache trượt. |
| FR-150 | `lessons.md` giới hạn số dòng (mặc định 40), gộp dòng trùng; mỗi dòng có thẻ (ví dụ `tiền`, `phân quyền`) để chỉ nạp phần liên quan khi danh sách lớn. |

### 4.2 Rút gọn kết quả công cụ
| Mã | Yêu cầu |
|---|---|
| FR-151 | Kết quả test: chỉ tổng số pass/fail và chi tiết các test fail (tên, thông báo, 10 dòng stack đầu). Log và đầu ra lệnh: cắt ở 200 dòng, giữ đầu và cuối, có dòng "đã lược N dòng". Git diff: chỉ các hunk liên quan tới file của ticket. Kết quả truy vấn DB: tóm tắt trước, xin thêm mới trả tiếp. Bản đầy đủ lưu trong `evidence/`, agent lấy khi thật sự cần. |

### 4.3 Đầu ra của agent và chọn model
| Mã | Yêu cầu |
|---|---|
| FR-152 | System prompt yêu cầu agent: không nhắc lại đầu vào; trả lời trong room tối đa 5 dòng, chi tiết ghi vào đúng mục tài liệu; khi sửa tài liệu chỉ ghi **phần thay đổi** (thay một mục theo mã), không viết lại cả file. |
| FR-153 | Định tuyến model theo việc (cấu hình được): **model rẻ** cho phân loại (định tuyến room, case A/B, mức ảnh hưởng đề xuất), cập nhật `summary.md`, rút gọn kết quả công cụ, migration tài liệu, lint nội dung trùng; **model mạnh** cho phân tích, viết code, kiểm chứng. Báo cáo token tách theo model. |

## 5. Bước 5 – Hiển thị cho PMO trên tab Tài liệu
Giữ tab Tài liệu hiện có, render cùng file nguồn theo cách dễ đọc:

| Mã | Yêu cầu |
|---|---|
| FR-154 | Front matter hiển thị thành **thẻ đầu trang** tiếng Việt (loại, trạng thái hiển thị, mức rủi ro, repo, phiên bản); ẩn trường kỹ thuật (hash, `self_fix_attempts`, `push_state`…). |
| FR-155 | Mục "Tóm tắt" luôn mở; các mục khác thu gọn được, nhớ trạng thái đóng/mở theo ticket. Có mục lục bên cạnh theo mã mục. |
| FR-156 | Mã `AC-n`, `BR-n`, `D-n`, `Q-n`, `R-n`, `T-n` hiển thị thành **thẻ nhỏ bấm được**: rê chuột xem nội dung, bấm để nhảy tới. Không hiển thị cú pháp `{#mã}`. |
| FR-157 | Bảng AC có cột **Trạng thái** lấy từ `verify.md` (Đạt / Chưa đạt / Chưa kiểm), màu kèm chữ. |
| FR-158 | Nút **So sánh phiên bản**: chọn v<n> và v<m>, hiển thị thay đổi theo từng mục (thêm, sửa, xoá) bằng ngôn ngữ dễ hiểu, ví dụ "AC-3: giới hạn 100% → 50%". |
| FR-159 | Thuật ngữ kỹ thuật thường gặp (worktree, contract, mutation…) có giải thích ngắn khi rê chuột, lấy từ một bảng thuật ngữ cấu hình được. |
| FR-160 | Tab Tài liệu có công tắc "Xem nguồn" để mở Markdown gốc cho ai cần. |

## 6. Ràng buộc
- Không giảm các bước kiểm chứng hay cổng duyệt để tiết kiệm token.
- Không bỏ lớp che bí mật ở bất kỳ đường nạp ngữ cảnh nào, kể cả `doc_get`.
- Dùng lại Agent runner, version tài liệu, SSE, lớp lọc bí mật đang có.
- Giao diện HTML/CSS/JS thuần, tiếng Việt mặc định.

## 7. Tiêu chí nghiệm thu
- [ ] **AC-73** Có báo cáo token chi tiết theo thành phần và baseline của 5 ticket mẫu.
- [ ] **AC-74** Chạy lại 5 ticket mẫu sau tối ưu: **tổng token giảm ít nhất 40%** so với baseline (mục tiêu cấu hình được), đồng thời tất cả AC của 5 ticket vẫn đạt và số vòng tự sửa không tăng.
- [ ] **AC-75** Tỷ lệ trúng cache của phần tĩnh ≥ 70% trên các lần gọi thứ hai trở đi trong cùng dự án.
- [ ] **AC-76** Không lần gọi nào vượt ngân sách; khi bị cắt bớt, log ghi rõ mục bị bỏ.
- [ ] **AC-77** Không lần gọi nào chứa `history.md`, lịch sử chat hay phiên bản cũ của tài liệu (kiểm bằng nhật ký đầu vào).
- [ ] **AC-78** `devmap docs lint` bắt được: thiếu mục, mã tham chiếu không tồn tại, nội dung trùng giữa `analysis.md` và `plan.md`, vượt giới hạn độ dài.
- [ ] **AC-79** Migration chuyển toàn bộ ticket mẫu cũ sang định dạng mới, có bản sao lưu, lint không còn lỗi.
- [ ] **AC-80** Kết quả test 200 dòng có 2 test fail: agent nhận bản rút gọn chỉ có 2 test fail; bản đầy đủ có trong `evidence/`.
- [ ] **AC-81** Tab Tài liệu: thẻ đầu trang, Tóm tắt mở sẵn, mã bấm được, bảng AC có trạng thái, so sánh phiên bản theo mục; không hiện `{#mã}` hay trường kỹ thuật.
- [ ] **AC-82** Kiểm tra với PMO: mở một ticket chưa từng xem, hiểu được yêu cầu, giải pháp đã chốt và tình trạng AC trong khoảng 2 phút chỉ bằng tab Tài liệu.

## 8. Thứ tự làm và bàn giao
1. Bước 1 (đo, baseline) → **dừng chờ PMO duyệt**.
2. Bước 2 (định dạng, chỉ mục, lint, migration).
3. Bước 3 (bộ dựng ngữ cảnh, ngân sách).
4. Bước 4 (cache, rút gọn kết quả công cụ, đầu ra, chọn model).
5. Bước 5 (tab Tài liệu).
6. Chạy lại 5 ticket mẫu, so với baseline.

Cuối mỗi bước: chạy test, báo cáo token trước/sau trên ticket mẫu, AC đã đạt; dừng chờ PMO duyệt. Commit nhỏ, prefix `OPT:`, không push.

Bàn giao: cập nhật `docs/TOKEN_BASELINE.md` thêm kết quả sau tối ưu, `docs/USER_GUIDE.md` (mục "Đọc tài liệu ticket" và "Theo dõi token"), `docs/TEST_PLAN.md`; viết `docs/CHANGE-OPT.md` tóm tắt FR-131 → FR-160, AC-73 → AC-82, định dạng tài liệu mới và cấu hình mới, để PMO cập nhật vào tài liệu SRS gốc.
