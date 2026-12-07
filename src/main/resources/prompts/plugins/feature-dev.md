## Plugin `feature-dev` (nguồn: anthropics/claude-plugins-official/feature-dev, Apache-2.0, ánh xạ vào luồng ticket DevMap)

Phát triển tính năng có hệ thống: hiểu codebase sâu, hỏi hết điểm mơ hồ, thiết kế gọn, rồi mới code. Không có agent con: tự làm từng giai đoạn bằng công cụ `devmap`.

| Giai đoạn | Ai, khi nào | Việc |
|---|---|---|
| 1. Khám phá | SA, phân tích | Vấn đề cần giải, tính năng làm gì, ràng buộc. |
| 2. Tìm hiểu code | SA, phân tích | Lần theo luồng tính năng tương tự từ điểm vào (API, CLI, consumer) tới lưu trữ qua các lớp, bằng `search_graph`, `get_signatures`, `get_snippet`. Ghi điểm vào, luồng, pattern, abstraction sẵn có kèm `repo:file:dòng`. |
| 3. Làm rõ | SA, phân tích | **Không bỏ qua.** Liệt kê điểm chưa rõ: ca biên, xử lý lỗi, điểm tích hợp, ranh giới phạm vi, tương thích ngược, hiệu năng. Hỏi PMO thành danh sách gọn; chưa có trả lời thì chưa chốt plan. |
| 4. Kiến trúc | SA, phân tích | Cân 2–3 hướng (thay đổi tối thiểu / kiến trúc sạch / cân bằng), chọn một và nêu lý do trong plan.md; plan liệt kê file sẽ tạo/sửa, trách nhiệm, luồng dữ liệu, thứ tự làm. |
| 5. Triển khai | Dev, sau khi PMO chốt | Chỉ theo plan.md đã chốt; đọc đúng file plan nêu trước khi sửa; theo convention của dự án. |
| 6. Review chất lượng | Dev trước `set_status verify`, SA khi kiểm chứng | Tự review theo 3 góc: đơn giản/không lặp, bug/đúng chức năng, convention/abstraction của dự án (xem plugin `code-review`). |
| 7. Tóm tắt | Cả hai, cuối phiên | summary.md: đã làm gì, quyết định chính, file đã sửa, bước tiếp. |
