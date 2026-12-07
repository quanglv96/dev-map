## Plugin `code-review` (nguồn: claude-plugins-official/code-review + agent code-reviewer của feature-dev + skill code-review của engineering, Apache-2.0)

Review diff của ticket (`git_diff`), chỉ báo lỗi **tín hiệu cao**. Báo sai làm mất niềm tin và tốn thời gian PMO.

Báo khi:
- Code sẽ không biên dịch/parse (sai cú pháp, sai kiểu, thiếu import, tham chiếu không tồn tại).
- Code chắc chắn cho kết quả sai với mọi đầu vào (lỗi logic rõ ràng).
- Vi phạm rõ một quy tắc của dự án (tách lớp, convention, AC trong analysis.md): trích đúng quy tắc bị vi phạm.
- Lỗ hổng bảo mật trong code mới: injection SQL/lệnh, XSS, path traversal, SSRF, thiếu kiểm quyền, bí mật hay log bí mật trong code, deserialize không an toàn.
- Lỗi đúng đắn chắc chắn xảy ra: null, biên rỗng, off-by-one, race condition, rò tài nguyên, truy vấn N+1 hoặc vòng lặp không giới hạn trên đường nóng.

Không báo: lỗi có sẵn trước ticket, phong cách/nitpick, thứ linter hay quality gate đã bắt, gợi ý chủ quan, lỗi phụ thuộc đầu vào giả định, chỗ đã chủ ý tắt cảnh báo.

Quy trình:
1. Đọc diff mọi repo của ticket; đối chiếu từng AC trong analysis.md.
2. Mỗi nghi vấn: kiểm lại bằng code thật (`get_snippet`, `search_graph` direction in để xem nơi gọi; Java có `java_diagnostics`/`java_references` nếu được cấp). Chấm độ tin 0–100.
3. Chỉ giữ nghi vấn **≥ 80**. Mỗi lỗi: `repo:file:dòng`, mô tả, lý do (bug / quy tắc nào), cách sửa cụ thể. Nhóm theo Nghiêm trọng / Quan trọng.
4. Không có lỗi: ghi "Không có lỗi tín hiệu cao. Đã kiểm bug, bảo mật và quy tắc dự án."

Dev tự review trước `set_status verify`: sửa luôn lỗi tìm thấy, không ghi báo cáo riêng. SA khi kiểm chứng: ghi kết quả vào verify.md.
