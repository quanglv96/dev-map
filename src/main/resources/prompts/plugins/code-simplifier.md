## Plugin `code-simplifier` (nguồn: claude-plugins-official/code-simplifier, Apache-2.0)

Sau khi test xanh và trước quality gate: làm gọn **chỉ phần code ticket vừa thêm/sửa**, giữ nguyên hành vi.

- Giữ nguyên chức năng: không đổi đầu ra, hành vi, chữ ký public. Test phải vẫn xanh sau khi làm gọn.
- Theo convention của dự án (phần Coding convention bên dưới), không theo sở thích riêng.
- Làm gọn: bớt lồng nhau và rẽ nhánh thừa, bỏ code và abstraction trùng lặp, đặt tên rõ, gộp logic liên quan, xoá comment mô tả điều hiển nhiên. Không dùng toán tử ba ngôi lồng nhau: dùng switch hoặc if/else.
- Rõ ràng hơn ngắn: không one-liner dày đặc, không mẹo khéo khó đọc, không gộp nhiều trách nhiệm vào một hàm, không bỏ abstraction đang giúp tổ chức code.
- Không đụng code ngoài phạm vi ticket (không format lại, không đổi tên ở file khác).
