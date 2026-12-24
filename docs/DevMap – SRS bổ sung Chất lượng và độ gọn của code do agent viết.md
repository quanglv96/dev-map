# DevMap – SRS bổ sung: Chất lượng và độ gọn của code do agent viết

24 thg 12, 2026 · @Lưu Quang

## Thông tin tài liệu

Tài liệu này đặc tả phần bổ sung giúp code do agent Dev viết trong DevMap gọn hơn: không thừa hàm, không phức tạp hoá, dùng lại code có sẵn. Soạn bởi SA/BA, gửi PMO rà soát và chốt trước khi giao agent triển khai.

| Mục | Nội dung |
| --- | --- |
| Loại tài liệu | SRS bổ sung cho DevMap |
| Người yêu cầu | PMO |
| Người soạn | SA/BA |
| Phiên bản | 0.1 – bản nháp chờ PMO duyệt |
| Áp dụng cho | Source DevMap hiện tại, sau CR-04 (luồng ticket), ROOM, OPT (tối ưu token) |
| Mã yêu cầu | FR-223 → FR-252, NFR-16 → NFR-21, AC-114 → AC-128 |
| Tài liệu liên quan | SRS v0.3, CR-04, CHANGE-ROOM, CHANGE-OPT |

**Lịch sử phiên bản**

| Phiên bản | Ngày | Người sửa | Nội dung |
| --- | --- | --- | --- |
| 0.1 | 24/12/2026 | SA/BA | Bản đầu, từ phản hồi của PMO: agent coding đôi khi viết thừa hàm, phức tạp hoá code |

## Bối cảnh và mục tiêu

Các cổng hiện tại chỉ kiểm code có đúng hay không; phần bổ sung này thêm kiểm tra code có gọn hay không, và chặn ngay từ nguyên nhân là agent không biết code có sẵn.

**Hiện tượng PMO ghi nhận**

- Agent Dev tạo hàm mới trong khi repo đã có hàm tương tự.
- Tạo lớp trừu tượng thừa: interface chỉ có một cài đặt, class chỉ bọc lại một hàm.
- Thêm tham số, nhánh code, kiểm tra “để sau này dùng” hoặc cho trường hợp không thể xảy ra.
- Method dài và lồng nhiều tầng, khó đọc và khó review.

**Nguyên nhân**

| Nguyên nhân | Giải thích | Hướng xử lý |
| --- | --- | --- |
| Không biết code có sẵn | Ngữ cảnh chỉ 2–3 tầng (tối ưu token) nên agent không thấy tiện ích ở chỗ khác trong repo | Bản đồ tiện ích dùng chung, gợi ý dùng lại |
| Thói quen phòng xa của model | Model có xu hướng viết “đầy đủ” hơn mức cần | Hướng dẫn trong prompt, code mẫu từ repo, kế hoạch “Được tạo mới” |
| Không có gì chặn | Cổng hiện tại chỉ kiểm đúng/sai | Cổng gọn trên diff, bước rút gọn, SA kiểm tính tối thiểu |
| Không học từ phản hồi | PMO sửa tay nhưng lần sau agent vẫn lặp lại | Nút “Code rườm rà”, lessons.md, báo cáo xu hướng |

**Mục tiêu**

1. Mỗi thay đổi là **thay đổi nhỏ nhất đủ đáp ứng AC**.
2. **Dùng lại** code có sẵn thay vì viết mới.
3. Không có hàm mới không ai gọi, không có trùng lặp, độ phức tạp trong ngưỡng.
4. Đo được và theo dõi được độ gọn theo thời gian.
5. Không làm tăng đáng kể token và thời gian xử lý.

## Phạm vi

Phần bổ sung chỉ chấm và sửa **phần code agent vừa thay đổi** trong ticket, không chấm hay sửa code cũ của repo.

**Trong phạm vi**

- Bản đồ tiện ích dùng chung theo repo, gợi ý dùng lại khi agent định tạo hàm mới.
- Mục “Dùng lại” và “Được tạo mới” trong `plan.md`, ước lượng kích thước diff theo `T-n`.
- Cổng gọn trên diff: hàm không ai gọi, độ phức tạp, trùng lặp, trừu tượng thừa, kích thước diff, code không có test chạm tới.
- Bước rút gọn do một phiên agent riêng thực hiện sau khi test pass.
- Tiêu chí “tối thiểu” trong kiểm chứng của SA.
- Hướng dẫn chống rườm rà và đoạn code mẫu trong `conventions.md`.
- Nút “Code rườm rà” của PMO, ghi `lessons.md`, báo cáo độ gọn theo tháng.
- Hook chạy formatter và linter ngay sau mỗi lần agent sửa file.

**Ngoài phạm vi**

- Refactor code cũ không liên quan tới ticket.
- Thay đổi hành vi nghiệp vụ trong bước rút gọn.
- SonarQube server: chỉ dùng công cụ chạy cục bộ; SonarQube là tuỳ chọn cấu hình.

**Giả định**

- Ngôn ngữ chính của các repo nyxhub và lendbiz là Java/Spring; tài liệu vẫn đặc tả công cụ cho TypeScript/JS, Python, Go để dùng khi có repo ngôn ngữ đó.
- Graph và chỉ mục chữ ký (từ SRS gốc và CHANGE-OPT) đã có sẵn và được cập nhật theo git diff.

## Tổng quan

Code do agent viết đi qua 6 điểm kiểm soát trước khi tới PMO; ba điểm mới là Cổng gọn, Rút gọn và SA kiểm tối thiểu.

*Diagram: Ba bước mới chặn code rườm rà trước khi tới PMO (điểm kiểm soát độ gọn · 6 bước, 3 bước mới)*

+ Ô tô màu là bước mới · các ô khác là bước cũ được bổ sung
+ SA lập kế hoạch · dùng lại, tạo mới, ước diff
+ Dev triển khai · hook lint, find\_similar
+ Cổng gọn · chỉ chấm phần code thay đổi
+ Rút gọn · diff nhỏ hơn, test vẫn pass
+ SA kiểm tối thiểu · mỗi hàm mới gắn với T-n
+ PMO duyệt kết quả · nút Code rườm rà
+ SA lập kế hoạch → Dev triển khai
+ Dev triển khai → Cổng gọn: test pass
+ Cổng gọn → Rút gọn: qua cổng
+ Rút gọn → SA kiểm tối thiểu
+ SA kiểm tối thiểu → PMO duyệt kết quả
+ Cổng gọn → Dev triển khai: vi phạm mức lỗi: Dev tự sửa
+ SA kiểm tối thiểu → Dev triển khai: không tối thiểu
+ PMO duyệt kết quả → Rút gọn: Code rườm rà · ghi lessons.md

SA, Dev và phiên Rút gọn đều dùng chung ngữ cảnh được cache gồm bản đồ tiện ích, code mẫu và `lessons.md`; mỗi lần PMO bấm Code rườm rà, bài học được thêm vào ngữ cảnh này cho task sau.

## Yêu cầu chức năng

Có 30 yêu cầu chia 7 module; Must là bắt buộc cho bản đầu của phần bổ sung.

**M1. Bản đồ tiện ích dùng chung**

| Mã | Yêu cầu | Ưu tiên |
| --- | --- | --- |
| FR-223 | Từ graph và chỉ mục chữ ký, DevMap lập `utilities.json` theo repo: chữ ký, vị trí, mô tả một dòng (lấy từ Javadoc/docstring nếu có), số nơi gọi của các hàm tiện ích, helper, service và repository dùng chung. Cập nhật tăng dần theo git diff, không quét toàn bộ. | Must |
| FR-224 | Nhận diện “dùng chung” theo luật cấu hình được: package/thư mục `util`, `common`, `shared`, `helper`; class có từ 3 nơi gọi trở lên ở package khác; PMO thêm hoặc loại trừ đường dẫn. | Must |
| FR-225 | Bản đồ tiện ích của repo đang làm được đưa vào phần prompt tĩnh (được cache) dưới dạng gọn: tên, chữ ký, mô tả một dòng. Giới hạn kích thước (mặc định 1.500 token mỗi repo); vượt thì chỉ giữ mục có nhiều nơi gọi nhất và mục cùng module với ticket. | Must |
| FR-226 | Agent có công cụ `find_similar(name, signature, description)` trả về tối đa 5 hàm có sẵn gần giống (theo tên, kiểu tham số và kiểu trả về, từ khoá trong mô tả). Chạy cục bộ, không gọi LLM. | Must |
| FR-227 | Khi Dev tạo hàm hoặc class mới, DevMap tự gọi `find_similar`; có kết quả thì phiên Dev nhận nhắc “Đã có `<chữ ký>` tại `<vị trí>`, dùng lại hoặc ghi lý do không dùng”. | Must |

**M2. Kế hoạch dùng lại của SA**

| Mã | Yêu cầu | Ưu tiên |
| --- | --- | --- |
| FR-228 | Mỗi `T-n` trong `plan.md` có thêm ba trường: **Dùng lại** (hàm, class có sẵn), **Được tạo mới** (hàm, class, file mới được phép), **Ước lượng diff** (số file, số dòng thêm/bớt). | Must |
| FR-229 | SA dùng `find_similar` và bản đồ tiện ích khi lập kế hoạch; `devmap docs lint` cảnh báo `T-n` thiếu ba trường trên. | Must |
| FR-230 | Dev tạo thứ không có trong “Được tạo mới” thì phải ghi lý do một dòng vào `changes.md`; thiếu lý do thì cổng gọn báo lỗi. | Must |

**M3. Cổng gọn trên diff**

| Mã | Yêu cầu | Ưu tiên |
| --- | --- | --- |
| FR-231 | Cổng gọn chạy sau khi test của task pass, trước khi chuyển sang Kiểm chứng; chỉ chấm các file và method có trong diff so với nhánh nền. | Must |
| FR-232 | **Hàm mới không ai gọi**: dùng graph, hàm/method mới có 0 nơi gọi và không phải điểm vào (endpoint, `@Scheduled`, listener, `main`, test, method public của thư viện được cấu hình) → lỗi. | Must |
| FR-233 | **Độ phức tạp**: cognitive complexity của từng method bị sửa ≤ ngưỡng (mặc định 15) và không tăng quá mức cho phép so với trước khi sửa (mặc định +5); độ dài method ≤ 60 dòng; độ sâu lồng ≤ 4. | Must |
| FR-234 | **Trùng lặp**: chạy CPD/jscpd giữa code mới và toàn repo; đoạn trùng ≥ 10 dòng (hoặc ≥ 75 token) → lỗi, kèm vị trí đoạn trùng để Dev dùng lại. | Must |
| FR-235 | **Trừu tượng thừa**: interface hoặc abstract class mới chỉ có 1 cài đặt; class mới chỉ có một method gọi thẳng sang nơi khác; tham số mới không được dùng; cấu hình hoặc cờ mới không có nơi đọc → cảnh báo, cần lý do trong `changes.md`. | Must |
| FR-236 | **Kích thước diff**: diff thực tế của mỗi `T-n` vượt ước lượng hơn 50% (cấu hình được) → kích hoạt bước rút gọn. | Must |
| FR-237 | **Code không có test chạm tới**: chạy coverage trên phần mới (JaCoCo, c8/istanbul, coverage.py, `go test -cover`); dòng mới không có test nào chạy qua → Dev thêm test hoặc bỏ code đó. | Should |
| FR-238 | **Tách lớp**: luật ArchUnit (hoặc tương đương) chạy như test; vi phạm trong phần mới → lỗi. | Must |
| FR-239 | Kết quả cổng gọn ghi vào `evidence/clean-gate.json` (đã che bí mật) và rút gọn cho agent: chỉ danh sách vi phạm, mỗi vi phạm một dòng có vị trí và gợi ý sửa. | Must |
| FR-240 | Vi phạm mức lỗi thì Dev tự sửa; tính vào `self_fix_attempts` của CR-04 (tối đa 3 lần rồi bật `needs_pmo`). Vi phạm mức cảnh báo có lý do thì cho qua và hiện trong `verify.md`. | Must |

**M4. Bước rút gọn**

| Mã | Yêu cầu | Ưu tiên |
| --- | --- | --- |
| FR-241 | Phiên agent vai **Rút gọn** chạy sau khi cổng gọn qua (hoặc khi FR-236 kích hoạt), nhận: diff, kết quả cổng gọn, AC, bản đồ tiện ích, `conventions.md`. Không nhận lời giải thích của Dev. | Must |
| FR-242 | Nhiệm vụ duy nhất: **làm diff nhỏ hơn mà hành vi không đổi**. Được phép: dùng lại hàm có sẵn, gộp helper chỉ dùng một lần, bỏ tham số/nhánh/kiểm tra thừa, bỏ lớp trừu tượng không cần, bỏ comment nhắc lại code, làm phẳng điều kiện lồng nhau. Không được: đổi chữ ký public đang có nơi khác gọi, đổi hành vi, sửa file ngoài diff. | Must |
| FR-243 | Sau khi rút gọn: chạy lại test của task, test bị ảnh hưởng, phân tích tĩnh và cổng gọn. Chỉ chấp nhận khi tất cả pass **và** diff nhỏ hơn (số dòng thêm hoặc độ phức tạp giảm); không đạt thì huỷ toàn bộ thay đổi của bước rút gọn và giữ bản trước. | Must |
| FR-244 | Ghi kết quả vào `verify.md`: số dòng thêm/bớt, số hàm mới, độ phức tạp trước và sau rút gọn. | Must |

**M5. Kiểm chứng tính tối thiểu của SA**

| Mã | Yêu cầu | Ưu tiên |
| --- | --- | --- |
| FR-245 | `verify.md` có thêm mục **Tối thiểu** {#toi-thieu}: mỗi hàm/class mới gắn với `T-n` và mục “Được tạo mới” hoặc lý do; danh sách cảnh báo còn lại kèm lý do; số liệu của FR-244. SA từ chối (về Triển khai) khi có hàm mới không gắn được với AC hay kế hoạch. | Must |

**M6. Hướng dẫn và code mẫu**

| Mã | Yêu cầu | Ưu tiên |
| --- | --- | --- |
| FR-246 | Prompt tĩnh của Dev và Rút gọn có các quy tắc: ưu tiên sửa hàm có sẵn hơn tạo mới; chỉ tạo lớp trừu tượng khi có từ 2 nơi dùng; không thêm tham số, cấu hình, nhánh “để sau này”; không kiểm tra trường hợp không thể xảy ra; theo đúng cách viết của code xung quanh; không comment nhắc lại code. | Must |
| FR-247 | `conventions.md` có mục **Code mẫu**: 3–5 đoạn ngắn lấy từ chính repo (controller, service, repository, test, xử lý lỗi), do agent đề xuất khi thu thập convention và PMO duyệt. Nằm trong phần prompt được cache. | Must |

**M7. Phản hồi, học và theo dõi**

| Mã | Yêu cầu | Ưu tiên |
| --- | --- | --- |
| FR-248 | Thẻ duyệt kết quả có nút **Code rườm rà**: mở form chọn lý do (thừa hàm, trùng code có sẵn, trừu tượng thừa, quá phức tạp, khác) và chỉ vị trí (tuỳ chọn). Gửi xong task quay về Triển khai, phiên Rút gọn chạy với lý do đó. Có trên cả máy và Telegram. | Must |
| FR-249 | Mỗi lần PMO bấm Code rườm rà, SA viết một dòng vào `lessons.md` có thẻ `clean-code`, ví dụ “Không bọc repository trong service chỉ để gọi lại một hàm”; gộp với dòng gần giống đã có. | Must |
| FR-250 | Báo cáo độ gọn theo dự án và theo tháng: số hàm mới không ai gọi bị chặn, độ phức tạp trung bình của method mới, số đoạn trùng bị chặn, tỷ lệ diff giảm sau rút gọn, số lần PMO bấm Code rườm rà. Hiện trong màn hình Báo cáo cạnh báo cáo token. | Should |
| FR-251 | **Hook sau mỗi lần sửa file** (khi agent là Claude Code): chạy formatter và linter trên file vừa sửa, trả lỗi ngắn gọn cho agent trong cùng lượt. | Should |
| FR-252 | Cấu hình theo dự án trong `config.yml` phần `clean_code:` (mục Cấu hình bên dưới); màn hình **Cấu hình → Chất lượng code** để bật/tắt từng kiểm tra và chỉnh ngưỡng. | Must |

## Công cụ và cấu hình

Mọi công cụ chạy cục bộ trên máy PMO và chỉ chấm phần code thay đổi; DevMap tự nhận ngôn ngữ của từng repo và dùng bộ công cụ tương ứng.

**Công cụ theo ngôn ngữ**

| Kiểm tra | Java / Spring | TypeScript / JS | Python | Go |
| --- | --- | --- | --- | --- |
| Code không dùng tới | PMD (UnusedPrivateMethod, UnusedFormalParameter, UnusedLocalVariable) + graph của DevMap | knip, ESLint no-unused-vars | vulture, ruff | staticcheck (unused) |
| Độ phức tạp | PMD CognitiveComplexity, Checkstyle (MethodLength, NestedIfDepth) | ESLint complexity, max-depth, eslint-plugin-sonarjs | ruff (mccabe), radon | gocognit, gocyclo |
| Trùng lặp | PMD CPD | jscpd | jscpd | dupl |
| Tách lớp | ArchUnit | dependency-cruiser | import-linter | go-arch-lint |
| Coverage phần mới | JaCoCo | c8 / istanbul | coverage.py | go test -cover |
| Định dạng (hook) | Spotless + google-java-format | Prettier | ruff format | gofmt |

- Repo đã có cấu hình lint riêng (ví dụ `checkstyle.xml`, `.eslintrc`) thì **dùng cấu hình của repo**, ngưỡng của DevMap chỉ bổ sung cho phần repo chưa quy định.
- Công cụ chưa có trên máy: `devmap doctor` báo thiếu và gợi ý cách cài; kiểm tra tương ứng bị bỏ qua và ghi rõ vào `verify.md`, không chặn task.

**Cấu hình trong `config.yml` của dự án**

```yaml
clean_code:
  enabled: true
  utilities:
    shared_paths: ["**/util/**", "**/common/**", "**/shared/**", "**/helper/**"]
    min_callers_to_be_shared: 3
    exclude_paths: []
    max_tokens_per_repo: 1500
  gate:
    unused_new_function: error
    cognitive_complexity: { max: 15, max_increase: 5 }
    method_length: 60
    nesting_depth: 4
    duplication: { min_lines: 10, min_tokens: 75 }
    speculative_abstraction: warn
    diff_over_estimate_pct: 50
    uncovered_new_lines: warn      # off | warn | error
    layering: error
    entry_point_annotations: ["RestController", "Scheduled", "EventListener", "KafkaListener"]
  simplify:
    run_on: [STANDARD, DEEP]       # mức Nhẹ chỉ chạy khi cổng báo vấn đề
  hooks:
    format_on_edit: true
    lint_on_edit: true
```

## Phân mức, luồng ticket và token

Phần bổ sung không thêm trạng thái mới; các bước chạy bên trong trạng thái Triển khai và Kiểm chứng của CR-04, và được bật theo mức rủi ro của task.

**Phân mức theo rủi ro**

| Bước | Nhẹ | Chuẩn | Kỹ |
| --- | --- | --- | --- |
| Bản đồ tiện ích trong prompt, `find_similar` khi tạo hàm mới | ✓ | ✓ | ✓ |
| Dùng lại / Được tạo mới / Ước lượng diff trong `T-n` | ✓ | ✓ | ✓ |
| Hook format và lint khi sửa file | ✓ | ✓ | ✓ |
| Cổng gọn: hàm không ai gọi, độ phức tạp, trùng lặp, tách lớp | ✓ | ✓ | ✓ |
| Cổng gọn: trừu tượng thừa, kích thước diff | ✓ | ✓ | ✓ |
| Cổng gọn: dòng mới không có test |  | ✓ (cảnh báo) | ✓ (lỗi) |
| Bước rút gọn | Chỉ khi cổng báo vấn đề hoặc vượt ước lượng | Luôn chạy | Luôn chạy |
| SA kiểm tính tối thiểu | ✓ | ✓ | ✓ |

**Vị trí trong luồng ticket**

1. `ANALYSIS`: SA điền Dùng lại, Được tạo mới, Ước lượng diff cho từng `T-n`.
2. `IMPLEMENT`: Dev code; hook format/lint mỗi lần sửa file; `find_similar` khi tạo hàm mới.
3. `IMPLEMENT`: test pass → cổng gọn → vi phạm mức lỗi thì Dev tự sửa (tính vào `self_fix_attempts`).
4. `IMPLEMENT`: bước rút gọn (theo mức) → chạy lại test và cổng; không đạt thì huỷ thay đổi rút gọn.
5. `VERIFY`: SA kiểm thêm mục Tối thiểu; không đạt thì về `IMPLEMENT`.
6. `WAIT_CONFIRM`: PMO có thêm nút Code rườm rà → về `IMPLEMENT`, chạy Rút gọn với lý do của PMO.

Dòng hoạt động và thanh tiến trình hiển thị các bước này, ví dụ “Dev đang sửa 2 vi phạm cổng gọn”, “Đang rút gọn: −38 dòng”.

**Ảnh hưởng tới token**

| Thành phần | Tác động | Cách giữ chi phí thấp |
| --- | --- | --- |
| Bản đồ tiện ích, code mẫu | Tăng phần prompt tĩnh | Nằm trong phần được cache, giới hạn 1.500 token mỗi repo |
| `find_similar`, cổng gọn, hook | Không gọi LLM | Chạy cục bộ; kết quả trả agent chỉ là danh sách vi phạm |
| Bước rút gọn | Thêm một phiên agent | Chỉ nhận diff, vi phạm, AC; mức Nhẹ thường bỏ qua |
| Giảm vòng sửa sau | Giảm token | Ít lần PMO không đồng ý, ít lần SA trả về vì code rườm rà |

Mục tiêu: tổng token mỗi task tăng không quá 15% so với baseline của CHANGE-OPT (NFR-17).

## Yêu cầu phi chức năng

Ưu tiên là không chặn oan và không đổi hành vi; sau đó mới đến token và thời gian.

| Mã | Nhóm | Yêu cầu |
| --- | --- | --- |
| NFR-16 | Đúng phạm vi | Mọi kiểm tra chỉ áp vào file và method có trong diff của ticket; vi phạm có sẵn từ trước trong repo không chặn task và không được agent tự sửa |
| NFR-17 | Token | Tổng token mỗi task tăng không quá 15% so với baseline của CHANGE-OPT, đo trên 5 ticket mẫu |
| NFR-18 | Thời gian | Cổng gọn chạy dưới 60 giây với diff dưới 500 dòng; hook mỗi lần sửa file dưới 5 giây |
| NFR-19 | Hành vi | Bước rút gọn không bao giờ để lại trạng thái test fail: hoặc toàn bộ thay đổi được chấp nhận, hoặc bị huỷ hết |
| NFR-20 | Khả năng tắt | Mỗi kiểm tra bật/tắt được theo dự án; thiếu công cụ thì bỏ qua có ghi nhận, không chặn task |
| NFR-21 | Bí mật | Kết quả công cụ và đoạn code trong vi phạm đi qua lớp lọc bí mật trước khi tới agent hoặc ghi vào `evidence/` |

## Tiêu chí nghiệm thu

Phần bổ sung đạt khi chạy trọn 15 kịch bản dưới đây trên `samples/shop/` (có cài sẵn các “bẫy” tương ứng) và ít nhất một task thật của nyxhub hoặc lendbiz.

- [ ] **AC-114 Bản đồ tiện ích**: repo mẫu có `MoneyUtils.round()`; `utilities.json` liệt kê hàm này; thêm một hàm dùng chung mới và commit thì bản đồ cập nhật theo git diff, không quét toàn bộ.
- [ ] **AC-115 Gợi ý dùng lại**: Dev định tạo `roundAmount(BigDecimal)` → phiên Dev nhận nhắc tới `MoneyUtils.round()`; `find_similar` không tạo lần gọi LLM nào.
- [ ] **AC-116 Kế hoạch**: `T-n` thiếu Dùng lại, Được tạo mới hoặc Ước lượng diff thì lint cảnh báo; Dev tạo class ngoài danh sách mà không ghi lý do thì cổng gọn báo lỗi.
- [ ] **AC-117 Hàm không ai gọi**: method mới không có nơi gọi bị chặn; endpoint mới có `@RestController` và method `@Scheduled` mới không bị chặn.
- [ ] **AC-118 Độ phức tạp**: method sửa làm cognitive complexity từ 8 lên 16 bị chặn; method cũ đã là 20 trước khi sửa và không đổi thì không bị chặn.
- [ ] **AC-119 Trùng lặp**: code mới chép 12 dòng từ service khác bị chặn, kèm vị trí đoạn gốc.
- [ ] **AC-120 Trừu tượng thừa**: interface mới chỉ có 1 cài đặt và tham số mới không dùng đều bị cảnh báo; có lý do trong `changes.md` thì cho qua và hiện trong `verify.md`.
- [ ] **AC-121 Tách lớp**: controller mới gọi thẳng repository bị chặn bởi luật ArchUnit.
- [ ] **AC-122 Chỉ chấm diff**: repo mẫu có sẵn 5 vi phạm cũ ngoài ticket → không vi phạm nào trong số đó được báo, agent không sửa chúng.
- [ ] **AC-123 Rút gọn thành công**: diff có helper chỉ dùng một lần và kiểm tra null thừa → sau rút gọn diff nhỏ hơn, toàn bộ test pass, số liệu trước/sau có trong `verify.md`.
- [ ] **AC-124 Rút gọn bị huỷ**: giả lập bước rút gọn làm một test fail → toàn bộ thay đổi rút gọn bị huỷ, code trở về bản trước; bước rút gọn không sửa được file ngoài diff hay chữ ký public có nơi khác gọi.
- [ ] **AC-125 SA tối thiểu**: có hàm mới không gắn được với `T-n` hay AC → SA trả về Triển khai; `verify.md` có mục Tối thiểu đầy đủ.
- [ ] **AC-126 Code rườm rà**: PMO bấm nút (trên máy và trên Telegram) với lý do “trừu tượng thừa” → task về Triển khai, Rút gọn chạy với lý do đó, `lessons.md` có dòng mới thẻ `clean-code`; task sau có dòng này trong ngữ cảnh được cache.
- [ ] **AC-127 Hook**: Dev sửa file sai định dạng → formatter tự sửa ngay; lỗi lint trả về agent trong cùng lượt.
- [ ] **AC-128 Token và thời gian**: chạy lại 5 ticket mẫu, tổng token tăng ≤ 15% so với baseline, cổng gọn dưới 60 giây; số hàm mới không ai gọi và đoạn trùng trong diff cuối bằng 0.

## Rủi ro và điểm cần PMO chốt

Rủi ro lớn nhất là ngưỡng quá chặt khiến agent bị chặn liên tục và tốn thêm vòng sửa; vì vậy nên chạy thử với mức cảnh báo trước rồi mới chuyển sang chặn.

**Rủi ro**

| Rủi ro | Ảnh hưởng | Cách giảm |
| --- | --- | --- |
| Ngưỡng không hợp với code base | Chặn oan, tăng vòng tự sửa | 2 tuần đầu chạy mọi kiểm tra ở mức cảnh báo, xem báo cáo rồi chỉnh ngưỡng |
| Graph thiếu nơi gọi (reflection, Spring bean, gọi qua cấu hình) | Báo nhầm “hàm không ai gọi” | Danh sách annotation điểm vào cấu hình được; cho phép ghi lý do để cho qua |
| Rút gọn làm đổi hành vi mà test không bắt được | Lỗi lọt | Rút gọn chỉ trong diff; SA kiểm chứng chạy sau rút gọn; mức Kỹ có mutation testing |
| Bản đồ tiện ích quá lớn | Tăng token, cache kém hiệu quả | Giới hạn 1.500 token mỗi repo, ưu tiên hàm nhiều nơi gọi và cùng module |
| Thiếu công cụ trên máy | Một số kiểm tra không chạy | `devmap doctor` báo thiếu; ghi rõ bước bị bỏ qua trong `verify.md` |

**Điểm cần PMO chốt**

- [ ] Ngôn ngữ của các repo trong nyxhub và lendbiz: chỉ Java/Spring, hay có cả TypeScript, Python, Go?
- [ ] Ngưỡng mặc định (cognitive complexity 15, method 60 dòng, trùng 10 dòng, vượt ước lượng 50%) có phù hợp không?
- [ ] Giai đoạn đầu: chạy toàn bộ ở mức cảnh báo trong 2 tuần, hay chặn ngay?
- [ ] Task mức Nhẹ: chỉ rút gọn khi cổng báo vấn đề (mặc định), hay luôn rút gọn?
- [ ] Dòng mới không có test: cảnh báo với mức Chuẩn và chặn với mức Kỹ như tài liệu đang ghi, có đúng ý không?
- [ ] Các repo đã có cấu hình Checkstyle/ESLint riêng chưa; nếu có, DevMap dùng cấu hình của repo làm chuẩn.
