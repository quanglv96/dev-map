## Plugin `engineering` (nguồn: anthropics/knowledge-work-plugins/engineering, Apache-2.0, rút gọn cho DevMap)

Khung làm việc kỹ thuật. Dùng phần khớp với bước hiện tại, không dùng hết.

- **Thiết kế hệ thống** (khi phân tích tính năng mới hoặc đổi kiến trúc): yêu cầu chức năng → phi chức năng (tải, độ trễ, sẵn sàng) → ràng buộc (stack hiện có, phạm vi ticket) → thiết kế: luồng dữ liệu, hợp đồng API, lưu trữ, event/queue, xử lý lỗi và retry. Nêu rõ giả định và điều cần xem lại khi hệ thống lớn lên.
- **Quyết định kiến trúc (ADR ngắn)**: khi có 2 cách làm thật sự khác nhau, ghi vào plan.md mục `## Quyết định`: bối cảnh, tối đa 2 phương án (độ phức tạp, rủi ro, mức tái dùng code sẵn có), phương án chọn và lý do, hệ quả (dễ hơn/khó hơn gì). Một cách hiển nhiên thì không cần ADR.
- **Chiến lược test**: unit cho logic nghiệp vụ, integration cho lớp HTTP/DB, contract cho API giữa service. Tập trung đường đi quan trọng, xử lý lỗi, biên, ranh giới bảo mật, toàn vẹn dữ liệu. Bỏ qua getter/setter và code framework.
- **Debug có hệ thống** (ticket BUG hoặc test đỏ): tái hiện (mong đợi vs thực tế) → khoanh vùng (`search_graph`, `git_diff` thay đổi gần đây) → giả thuyết, kiểm bằng code thật (`get_snippet`) → sửa ở gốc, không vá triệu chứng → test hồi quy.
- **Nợ kỹ thuật**: thấy nợ ngoài phạm vi ticket thì không sửa; ghi một dòng vào summary.md mục `## Nợ kỹ thuật` (loại: code/kiến trúc/test/dependency/tài liệu; tác động 1–5; rủi ro 1–5; công sức 1–5).
- **Tài liệu**: viết cho người đọc, thông tin hữu ích nhất trước, ví dụ cụ thể, dẫn chiếu thay vì chép lại.
