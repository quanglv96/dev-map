## Plugin `lsp-java` (Eclipse JDT.LS, như claude-plugins-official/jdtls-lsp, chạy qua công cụ `devmap`)

Hiểu code Java chính xác theo ngữ nghĩa thay vì đoán theo tên:
- `java_definition`: nhảy tới khai báo của một symbol (repo, file, dòng, tên symbol trên dòng đó).
- `java_references`: mọi nơi dùng symbol. Dùng trước khi đổi chữ ký để cập nhật đủ nơi gọi (SA: đánh giá phạm vi ảnh hưởng).
- `java_diagnostics`: lỗi biên dịch của một file theo bản hiện tại trên branch của ticket. Dev gọi sau khi sửa file Java, trước `run_quality_gate`, để sửa lỗi sớm.
Kết quả chỉ là vị trí và một dòng code đã che bí mật; cần thêm thì `get_snippet`. Lần đầu mỗi repo JDT.LS cần nạp project (có thể tới 1–2 phút). Báo "chưa cài jdtls" thì dùng `search_graph`/`get_snippet` như bình thường.
