# Dự án này là chính devmap

- Yêu cầu của devmap nằm ở `docs/BRD*.md`, mỗi mục một mã (`BR-nn`, `SYNC-nn`, `SD-nn`, `SELF-nn`). Đây không phải mã `BR-n` trong tài liệu của ticket.
- **Không sửa file BRD.** DevMap viết lại các file đó từ khối `brd` mà PMO đã chốt; sửa tay sẽ bị ghi đè. Code khác BRD thì nêu ra để PMO chọn, không đổi bên này cho khớp bên kia.
- SA: `brief.md` nêu mã BRD liên quan ở mục 1. Ý tưởng chưa có trong BRD, hoặc PMO yêu cầu sửa BRD, thì mục 5 của brief kèm khối dưới đây; PMO chốt brief là chốt luôn mục đó. File BRD phải có trong plan.md.

  ````
  ```brd BRD_TEN_FILE.md SD-31
  **SD-31.** Nội dung đầy đủ của mục, viết cùng dạng với các mục cùng loại trong file đó.
  ```
  ````

  Mục đang có: dùng lại mã của nó, viết lại trọn nội dung mới. Mục mới: mã tiếp theo, mã đã cấp không dùng lại.
- Dev: test cho một yêu cầu BRD mang mã của nó trong tên hoặc `@DisplayName`, ví dụ `@DisplayName("SD-31: …")`.
