# Hướng dẫn sử dụng DevMap (cho PMO)

DevMap là một file `devmap.jar` chạy trên máy PMO: vừa là dòng lệnh, vừa là trang web ở `http://localhost:7070`.
PMO nhập yêu cầu, agent SA phân tích, PMO chốt, agent Dev sửa code trong worktree riêng, agent SA kiểm chứng, PMO xác nhận push.
Agent không bao giờ push và không đọc được file bí mật.

## 1. Cài đặt

- Java 17 trở lên (`java -version`).
- Git trong PATH (fetch/push dùng git của máy, nên dùng luôn quyền truy cập Git sẵn có).
- Claude Code (`claude --version`), đã đăng nhập. Khoá API do Claude Code giữ; DevMap không lưu khoá nào.
- Công cụ build của từng dự án nếu muốn chạy quality gate (Maven/Gradle/npm…).

Windows: chạy `setup.cmd` một lần (kiểm Java/Git/Claude Code, build `devmap.jar`, thêm `bin\` vào PATH, chạy `devmap doctor`), rồi mở terminal mới và gõ `devmap`.
macOS/Linux hoặc cài tay: thêm thư mục `bin/` của DevMap (chứa `devmap.cmd` và `devmap`, cạnh `devmap.jar` hoặc trong repo có `target/devmap.jar`) vào PATH. Từ đó `devmap …` thay cho `java -jar devmap.jar …`.

Kiểm tra: `devmap doctor`.

## 2. Thêm dự án

```sh
devmap init nyxhub --data D:/devmap-data \
  --repo D:/code/order-service@test --repo D:/code/payment-service@main
```

- `--repo đường_dẫn@nhánh_nền`: nhánh nền là nhánh Dev luôn pull trước khi làm (mặc định `main`).
- Cũng thêm được trên trang chủ (form "Thêm dự án"): ô **Folder dự án** (folder cha chứa các service): bấm **Chọn…**, chọn xong DevMap quét các repo git bên trong và điền sẵn danh sách repo (nhánh nền mặc định là nhánh đang checkout, service tự phát hiện); **Bỏ khỏi DevMap** chỉ bỏ repo khỏi danh sách quản lý, không xoá gì trên máy (ở trang Cấu hình dự án cũng vậy). Ô folder dữ liệu: nút **Chọn…** mở hộp thoại chọn folder của hệ điều hành (File Explorer trên Windows); chỉ khi chọn xong DevMap mới liệt kê (chỉ để xem) các folder đang có trong folder dữ liệu và dự án nào đang dùng; DevMap không xoá folder nào trên máy.
- Repo mới đặt cùng folder với các repo của dự án: mỗi lần khởi động (mở trang), DevMap tự phát hiện, trang chủ ghi "N repo mới". Vào dự án, kiểm nhánh nền rồi bấm **Thêm vào dự án**. Nút **Quét dự án** ở màn hình Tổng quan quét lại bất cứ lúc nào. Ở **Cấu hình dự án → Repo**, nút **Quét và thêm repo mới** điền sẵn mọi repo mới vào danh sách; bấm **Lưu** mới ghi.

DevMap không tự quét code khi thêm dự án. Muốn có graph đầy đủ ngay: màn hình **Graph** → "Quét toàn bộ dự án" (một lần, chỉ trích chữ ký, không gửi gì cho agent), hoặc `devmap index nyxhub --full`.
Sau đó chỉ mục tự cập nhật theo git diff mỗi lần SA làm việc.

## 3. Chạy

```sh
devmap                  # = devmap serve: chạy server và tự mở trình duyệt
devmap serve --port 7071 --no-open
```

Trình duyệt tự mở và đăng nhập sẵn (token đổi mỗi lần chạy, không hiện trên URL). Trang báo chưa đăng nhập thì chạy lại `devmap` hoặc bấm menu khay. Gõ `devmap` lần nữa khi server đang chạy thì chỉ mở lại trang. Mỗi dự án một tab: `localhost:7070/nyxhub`, `localhost:7070/lendbiz`.

- Tiêu đề tab: `(số việc chờ PMO) tên dự án · trạng thái`. Biểu tượng có chấm xanh (agent đang chạy), vàng (chờ PMO), đỏ (lỗi).
- Ticket Done hoặc Đã huỷ quá 10 ngày không được mở lại chỉ hiện mã và tiêu đề trong danh sách; bấm vào mới tải nội dung.
- Bấm "Bật thông báo" một lần để nhận thông báo trình duyệt khi agent cần PMO quyết, chạy xong hoặc lỗi; bấm thông báo để mở đúng ticket.
- Đóng hết tab DevMap thì server tự tắt sau khoảng 10–25 giây. Tải lại trang, chuyển trang hay còn tab khác đang mở thì không tắt. Muốn server chạy tiếp sau khi đóng tab: `devmap serve --keep-running`.
- Đóng tab không dừng agent: còn agent hoặc lần quét chỉ mục đang chạy thì server chờ xong rồi mới tự tắt. Tắt `serve` bằng Ctrl+C; nếu agent còn chạy, DevMap cảnh báo và cần Ctrl+C lần nữa trong 10 giây.

## 4. Một ticket từ đầu đến cuối

1. **Tạo ticket** (nút "Ticket mới" hoặc `devmap task new nyxhub --type FEAT --code NYX-231 --request "…"`). Viết tự nhiên; DevMap tự bỏ câu xã giao, che bí mật, tạo `spec.json`. Agent chỉ nhận `spec.json`, không nhận nguyên văn.
   Khung **Tuỳ chọn chạy ticket** (chọn một lần, ticket không dừng hỏi lại):
   - **Branch**: tạo và checkout branch ticket khi triển khai, hoặc code thẳng trên nhánh nền.
   - **Mức xử lý**: để SA đề xuất (kèm một câu lý do), hoặc chọn sẵn; đổi được bằng ô chọn ở đầu ticket. Mức bạn chọn thì agent không đổi được.
     - *Hỏi*: SA trả lời rồi ticket tự đóng, không cần duyệt; nhắn tiếp vẫn được trả lời.
     - *Tài liệu*, *Quét dự án*: kết quả ở tab **Kết quả**, bạn duyệt một lần. Không branch, không push.
     - *Sửa nhỏ*: bỏ bước chốt giải pháp, DevMap tự kiểm code, bạn duyệt một lần. *Sửa thường*, *Sửa rủi ro*: duyệt hai lần.
     - Dev làm xong mà code thật chạm API, schema hay quyền thì DevMap nâng mức, dừng lại và báo bạn chốt.
   - **Dev tự triển khai ngay khi sẵn sàng** (bật sẵn): chốt xong là Dev chạy, không phải bấm "Dev triển khai".
   - **PMO tự test**: bỏ smoke/integration test; SA viết "Hướng dẫn PMO tự test" trong verify.md.
   - **Bộ test API curl**: Dev viết `api-tests.md`, mỗi AC một lệnh curl; dán vào Postman bằng Import → Raw text, đặt biến `baseUrl`, `token`.
2. **Nhắn trong room** (tab Room), ví dụ "Phân tích và gửi chốt". DevMap tự chọn SA hay Dev (hoặc gõ `@SA`, `@Dev`, `@all`); mỗi câu là một phiên agent mới, agent đọc tài liệu của ticket, không đọc lại room. SA viết `analysis.md` (AC), `plan.md` (việc theo repo, tên file) rồi chuyển "Chờ PMO chốt". Xem mục 11.
3. **Chốt giải pháp** ở cột phải (hoặc "Yêu cầu phân tích lại"). Nhãn cạnh trạng thái cho biết "chốt lần đầu" (vào hàng đợi) hay "chốt lại · v<n>" (về thẳng Triển khai). Sau khi chốt, plan.md chỉ đổi qua đồng bộ tự động (mục 11), có thẻ và nút Hoàn tác.
4. **Triển khai**: hỏi Dev (ở trạng thái Sẵn sàng vai mặc định là Dev). Dev pull nhánh nền vào nhánh làm việc của ticket ngay trong repo service (branch ticket, hoặc nhánh repo đang checkout nếu chọn "Không tạo branch"), sửa code, chạy quality gate, chuyển Kiểm chứng. **Dev không commit**: code nằm chưa commit trên nhánh đó tới khi bạn xác nhận push. Sửa gì sau khi gate đạt thì phải chạy lại gate.
   - Sửa DB schema, dependency hay thư mục cấm: hiện thẻ duyệt, chỉ PMO duyệt được.
   - PMO có thể tự sửa/commit trong worktree (đường dẫn ở cột phải); phiên Dev sau được báo.
5. **Kiểm chứng** tự chạy: SA đối chiếu AC với diff, ghi `verify.md`. Lệch phạm vi hoặc chữ ký bị đổi mà nơi gọi chưa kiểm → trả về Dev, Dev tự nhận danh sách lỗi. Đạt → "Chờ PMO xác nhận push".
6. **Xác nhận push**: DevMap kiểm code đúng là code đã qua gate và kiểm chứng, **commit một lần duy nhất** (`<mã>: <tên ticket>`), rồi push lên nhánh làm việc của ticket (không bao giờ vào nhánh bảo vệ, trừ khi chọn "Không tạo branch"). Push lỗi bấm lại thì chỉ push, không commit thêm. Ticket chờ push mà repo cần cho ticket khác: DevMap cất code chưa commit của ticket đó sang một ref riêng (`refs/devmap/parked/…`) và trả lại khi quay về nhánh đó; xác nhận push vẫn commit được dù repo đang ở ticket khác. Ticket sang Done; ngữ cảnh phiên bị xoá, tài liệu giữ lại. Không muốn đưa class test lên remote: bỏ chọn **Push cả class test lên remote** ở Cấu hình dự án (`room.push_tests: false` trong `config.yml`); trên máy vẫn commit và chạy test như cũ, lúc push DevMap đẩy một commit cùng code nhưng file test giữ như ở nhánh nền.
7. **Báo bug / Bổ sung logic** sau deploy: mở lại cùng mã (về Phân tích, cờ "Mở lại" +1), SA tự cập nhật logic đúng vào brief.md trước khi giao Dev; tiến trình hiện ở tab Room.

Sau khi chốt, ticket vào khung "Hàng đợi Dev" ở cột trái: xếp thứ tự (↑↓) rồi bấm **Dev triển khai**; Dev làm lần lượt, ticket sau bắt đầu khi ticket trước đã qua SA kiểm chứng. Bấm **Tạm dừng triển khai** (ở khung này hoặc trên trang ticket) thì phiên đang chạy vẫn làm xong và ticket kế tiếp chưa bắt đầu. Ticket nào lỗi, bị trả về hoặc không bắt đầu được thì được bỏ qua chờ bạn xử lý, ticket kế tiếp vẫn chạy. Muốn làm riêng một ticket: bấm ▶ ở dòng của ticket hoặc **Dev triển khai** trên trang ticket.

**Agent hết token** (tài khoản Claude chạm hạn mức 5 giờ/7 ngày): DevMap không tính là lỗi, không gắn cờ chặn. Room hiện thẻ "hẹn tự tiếp tục lúc HH:mm" (giờ làm mới hạn mức Claude Code báo, cộng 1 phút; không rõ giờ thì thử lại sau 30 phút) và đến giờ đó phiên tự chạy tiếp. Tạm dừng/huỷ ticket, hoặc một phiên khác của cùng vai chạy xong trước giờ hẹn, thì lịch hẹn bỏ. Lịch hẹn, hàng đợi và việc đang làm dở được lưu ra file: tắt rồi mở lại `devmap serve` thì giữ nguyên thứ tự và giờ hẹn; giờ đã qua thì chạy một lần. Phiên bị tắt ngang không còn hiện "đang làm": ticket chạy tiếp theo hàng đợi hoặc báo "Ticket đang đứng, cần chạy lại".

Tick "Quét toàn bộ dự án cho câu này" khi graph thiếu quan hệ: quét đúng một lần cho câu hỏi đó (có hộp báo số file trước khi chạy).

**Kết thúc task / Huỷ**: hộp xác nhận nêu số câu hỏi chưa trả lời, số file chưa commit theo repo, gate đã đạt hay chưa và code chưa được push. Khi bấm xác nhận, DevMap dừng agent đang chạy, đóng câu hỏi và đề xuất đang chờ, gỡ cờ chặn, bỏ lịch chạy lại. Code trên máy giữ nguyên: DevMap không commit, không xoá; đầu trang dự án hiện dải nhắc repo nào còn code của ticket nào. Trong hộp Huỷ có **Thực ra đã xong** để chuyển sang Kết thúc task. Sau khi kết thúc, SA rà code một lượt chỉ đọc và ghi vào **Gợi ý sau khi xong**; bấm **Tạo ticket mới** nếu muốn làm.

**Đổi trạng thái bằng tay** (menu ⋯ trong room): PMO chuyển ticket sang bất kỳ trạng thái nào khác, kể cả Huỷ → Phân tích, Phân tích → Done, Tạm dừng. Bắt buộc ghi lý do; còn câu hỏi mở thì chọn giữ hay đóng; agent đang chạy thì DevMap dừng trước; không tự chạy agent mới.

**Câu hỏi của agent** hiện thành từng câu, trả lời trên web hoặc Telegram đều tính ngay. Agent chạy tiếp khi bạn trả lời hết, hoặc khi bạn bấm **Tiếp tục với phần đã trả lời** (các câu còn lại được đóng).

**Màn hình đã cũ**: nếu ticket vừa đổi ở tab khác, ở Telegram hay do agent, nút bạn bấm sẽ không có tác dụng và màn hình hiện trạng thái mới. Mất kết nối thì các nút đổi trạng thái bị khoá tới khi nối lại.

**Tạm dừng** giữ nguyên code chưa commit trên máy, không tạo commit WIP.

### Đọc màn hình ticket
- Ba câu ở đầu trang: đang làm gì, có cần bạn không, tiếp theo là gì.
- Thẻ **Việc cần bạn** chỉ nêu việc quan trọng nhất và một nút chính; mở **Còn n việc** để chọn việc khác.
- **Xem chi tiết** mở brief kèm nút duyệt. Khi duyệt lại, phần đã đổi được đánh dấu, phần giữ nguyên thu gọn.
- Đang đọc mà SA ghi bản mới: hiện "Có bản mới", bấm **Xem phần thay đổi** rồi mới chốt được.
- Bấm nút nào thì nút đó hiện "Đang xử lý…"; bị từ chối thì nút trở lại kèm lý do.

## 5. Các màn hình khác

| Màn hình | Dùng để |
| --- | --- |
| Graph | xem service → API → hàm, blast radius của ticket, thêm edge tay, quét chỉ mục |
| Rule và coding convention | rule theo dự án/service (`.devrules.yml`: mẫu commit, branch bảo vệ, lệnh phân tích tĩnh và unit test, thư mục cấm); convention trích từ code, PMO sửa và duyệt |
| Cấu hình dự án | repo, nhánh nền, service, quy ước mã ticket, mẫu branch, mẫu che bí mật và danh sách cho phép |
| Nhật ký | mọi thao tác của PMO, SA, Dev và DevMap: thời gian, ticket, repo, service, rule áp dụng (`logs/audit.jsonl`) |
| Trang đọc tài liệu (`localhost:7070/<dự án>/docs/<ticket>`, bấm tab "Tài liệu ↗" trong room hoặc link "Xem …" trên thẻ quyết định) | đọc mọi tài liệu của một ticket trên một tab riêng. Nav trái gộp thành 4 mục: **Tổng quan** (Yêu cầu PMO nhập ở đầu, rồi thẻ số liệu và biểu đồ, Tóm tắt, Spec, code theo repo kèm danh sách hàm đã sửa), **Phân tích**, **Kế hoạch & kiểm chứng** (plan + verify), **Nhật ký & thay đổi** (history + changes); các tài liệu khác (test, truy vết, bằng chứng…) nằm riêng bên dưới. Mục đang mở hiện mục lục dưới tên trong nav. Đầu mỗi tài liệu có nút Sửa (analysis, plan, summary) và so sánh version. Tab "Tài liệu ↗" trong room chỉ mở trang này, không còn danh sách trong room. In/PDF in trang đang mở. Tự cập nhật khi ticket đổi hoặc agent trả lời xong (chờ khi đang sửa), giữ nguyên chỗ đang đọc. Hàm đã sửa lấy từ diff bằng mẫu khai báo, chỉ thấy hàm có tiêu đề nằm trong vùng diff |

Ở mỗi tin của agent: "Đầu vào agent" cho thấy đúng những gì agent đã nhận (đã che bí mật); dòng token cho biết số token và chi phí của câu đó; cột phải có tổng theo ticket và dự án.

### Tài liệu và đề xuất
Tab **Tài liệu và đề xuất** của dự án:
- **Quét dự án** / **Quét phần còn lại**: tạo ticket Quét. Phần đã quét ghi rõ module nào chưa đọc; lần sau chỉ đọc phần mới hoặc đã đổi.
- **Viết tài liệu dự án**: một file tổng quan và mỗi tính năng một file. Tài liệu bạn duyệt hiện ở đây.
- **Đề xuất thay đổi**: **Làm** tạo ticket code kèm brief nháp, **Để sau**, **Bỏ** (đã bỏ thì không bị nêu lại).
- Muốn đưa tài liệu vào repo: mở ticket, tab **Kết quả**, **Xuất vào repo**. DevMap ghi vào `docs/`, bạn tự commit.

## 6. Quality gate

Gate chạy cho mọi service mà ticket chạm: kiểm tách lớp Controller → Service → Repository (chỉ chặn vi phạm trong file ticket sửa; vi phạm cũ được liệt kê để làm ticket riêng), lệnh phân tích tĩnh, unit test.
Lệnh lấy từ rule của service (preset theo loại dự án). Lệnh `mvn …`/`gradle …` tự chạy qua wrapper của repo (`mvnw`/`gradlew`) nếu có; wrapper hỏng thì gate tự chạy lại bằng `mvn`/`gradle` cài sẵn. Máy không có cả hai thì gate báo file wrapper cần sửa hoặc công cụ cần cài.
**Bỏ qua quality gate** phải chọn lý do: thiếu môi trường, repo không có test, test lỗi sẵn, gấp, hoặc khác (ghi rõ). Ticket mang nhãn **Chưa kiểm** tới cả sau khi xong; nhãn chỉ mất khi gate chạy thật và mọi bước đều đạt. Bấm **Bỏ qua bước này** khi môi trường lỗi cũng mang nhãn này.
Kiểm bằng dòng lệnh: `devmap rules check nyxhub --repo order-service`.

### Cổng gọn và bước rút gọn

Sau khi test đạt, gate chấm thêm độ gọn của phần code ticket vừa sửa; code cũ không bị chấm. Các kiểm tra: hàm mới không ai gọi, hàm/class tạo
ngoài kế hoạch, hàm quá phức tạp hoặc quá dài, đoạn chép lại từ chỗ khác, trừu tượng thừa, dòng mới không có test, diff lớn hơn ước lượng.

- Lỗi thì Dev tự sửa. Cảnh báo thì Dev sửa hoặc ghi lý do; lý do hiện trong `verify.md`, mục **Tối thiểu**.
- Trước khi SA kiểm chứng, một phiên **Rút gọn** bỏ phần thừa trong diff. Làm hỏng test thì DevMap trả code về bản trước.
- Kết quả đúng nhưng code dài dòng: bấm **Code rườm rà** (trên máy hoặc Telegram), chọn lý do, có thể chỉ chỗ. Ticket quay lại Triển khai, rút
  gọn theo lý do đó, và bài học được nhớ cho ticket sau.

Chỉnh ở **Cấu hình → Chất lượng code** hoặc mục `clean_code` trong `config.yml`. Bị chặn oan nhiều thì đổi mức `error` thành `warn`; mục có ngưỡng
số thì tăng số, hoặc đặt 0 để tắt; tắt hẳn bằng `enabled: false`. `devmap doctor` cho biết repo nào thiếu công cụ định dạng, lint hoặc báo cáo coverage.

### Khi máy thiếu thứ cần để chạy test

Trước khi Dev làm, DevMap kiểm máy này có đủ JDK, Node, Maven, thư viện, biến môi trường, database cho gate không. Thiếu thì ticket hiện thẻ nêu tên, phiên bản, căn cứ, nơi tải, nơi để:

- **Cài**: DevMap tải từ nguồn chính thức, kiểm checksum, để trong `~/.devmap/tools`. Không sửa `PATH`, `JAVA_HOME` của máy. Xong thì ticket tự chạy tiếp.
- Ô trống: phiên bản (dự án không ghi) hoặc giá trị biến môi trường. Chỉ nhập giá trị của **môi trường test**; giá trị nằm trong kho khoá của máy.
- **Tôi tự cài**: xem hướng dẫn, làm xong bấm **Kiểm tra lại**.
- **Bỏ qua gate**: Dev vẫn làm, kết quả mang nhãn "Chưa kiểm".
- Tắt kiểm tra này: chạy với `-Ddevmap.env.check=false`.

## 7. Dòng lệnh

| Lệnh | Việc |
| --- | --- |
| `init`, `workspace add/list/remove` | thêm, liệt kê, bỏ đăng ký dự án (bỏ đăng ký giữ nguyên dữ liệu) |
| `serve` | chạy giao diện |
| `index <dự án> [--full]` | cập nhật chỉ mục theo git diff hoặc quét toàn bộ |
| `task new/list/show` | tạo và xem ticket |
| `rules show/check` | xem rule, chạy gate |
| `prompt <dự án> <ticket> [--role sa\|dev] [--question …]` | xem trước đúng nội dung một phiên agent sẽ nhận, không gọi LLM |
| `doctor` | kiểm môi trường và cấu hình |
| `sync <dự án>` | commit, pull, push repo dữ liệu của dự án ngay |
| `data init-sync <dự án> <remote>` / `data clone <remote> [folder gốc]` | bật đồng bộ cho một dự án ở máy đầu / lấy một dự án về máy mới |
| `data export <dự án> [--out file.zip]` / `data import <file.zip> [--data]` | chuyển dữ liệu không qua git |
| `ticket handoff <mã> [--project] [--yes]` / `ticket resume <mã>` | chuyển ticket đang làm sang máy khác / làm tiếp ở máy này (`ticket` = `task`) |
| `tokens report <dự án> [--ticket <mã>] [--since yyyy-MM-dd]` | token của agent theo ticket, bước, vai, model; top 10 thành phần; tỷ lệ trúng cache (xem "Theo dõi token") |
| `docs lint <dự án> [--ticket <mã>]` / `docs migrate <dự án> [--ticket <mã>]` | kiểm định dạng tài liệu ticket / chuyển tài liệu cũ sang định dạng mới (xem "Đọc tài liệu ticket") |
| `jira status <dự án>` / `jira test <dự án>` / `jira refresh-meta <dự án>` / `jira draft <dự án> <mã>` / `jira push <dự án> <mã> [--yes]` | tích hợp Jira: trạng thái, kiểm kết nối, đọc lại metadata, xem cây sẽ đẩy, đẩy (hỏi y/N) (xem "Tích hợp Jira") |

## 8. Cấu hình máy

Truyền bằng `-D` trước `-jar`, ví dụ `java -Ddevmap.agent.max-concurrent=3 -jar devmap.jar serve`, hoặc với launcher: `set DEVMAP_OPTS=-Ddevmap.agent.max-concurrent=3` rồi `devmap`.

| Khoá | Mặc định | Ý nghĩa |
| --- | --- | --- |
| `devmap.home` | `~/.devmap` | danh sách dự án, worktree, nhật ký phiên |
| `devmap.agent.max-concurrent` | 2 | số agent chạy cùng lúc trên máy; phiên sau chờ lượt |
| `devmap.agent.command` | `claude` (Windows: tự tìm `claude.exe`/`claude.cmd` trên PATH) | lệnh Claude Code |
| `devmap.agent.model` | (mặc định của Claude Code) | model cho agent |
| `devmap.agent.timeout-minutes` | 30 | thời gian tối đa một phiên |
| `devmap.agent.plugins.sa` | `engineering,feature-dev,senior-partner,code-review,lsp-java` | plugin agent SA được dùng (xem D-89) |
| `devmap.agent.plugins.dev` | `engineering,feature-dev,senior-partner,code-simplifier,code-review,lsp-java` | plugin agent Dev được dùng |
| `devmap.lsp.java.command` | `jdtls` trên PATH | lệnh chạy Eclipse JDT.LS cho plugin lsp-java, nhiều phần tử thì cách bằng phẩy (ví dụ `C:/Python/python.exe,C:/jdtls/bin/jdtls`; Windows nên trỏ thẳng python.exe thật, không dùng `jdtls.bat` vì có lệnh `pause`). jdtls cần đúng bản Java nó yêu cầu: 1.60 chạy trên Java 21, bản snapshot mới cần Java 25 |

## 9. Dùng trên nhiều máy

Cùng một PMO, máy A (văn phòng) và máy B (ở nhà), cùng tài khoản Git. Đồng bộ **bật riêng cho từng dự án**: folder dữ liệu của dự án (ví dụ `D:/devmap-data/nyxhub/`) là **một repo git private riêng**, ví dụ `devmap-nyxhub`. Dự án không bật thì chỉ nằm trên máy này. DevMap tự commit, pull, push repo của từng dự án đã bật.

**Máy đầu tiên**

1. Tạo repo **private** rỗng cho dự án, ví dụ `devmap-nyxhub`, trên GitHub/GitLab (không README).
2. Mở dự án → **Cấu hình dự án** → **Dùng trên nhiều máy** → nhập remote → **Bật đồng bộ cho dự án này**, hoặc `devmap data init-sync nyxhub git@github.com:acme/devmap-nyxhub.git`. Làm lại cho từng dự án muốn đồng bộ.
3. Token Git: không nhập vào URL. Lần push đầu git credential manager của máy hỏi đăng nhập và giữ token trong kho khoá của hệ điều hành. Remote public thì DevMap cảnh báo.

**Máy mới**

1. Trang chủ → **Clone dự án từ repo dữ liệu** → nhập remote của dự án và folder gốc (ví dụ `D:/devmap-data`) → **Clone dự án về máy này**, hoặc `devmap data clone git@github.com:acme/devmap-nyxhub.git D:/devmap-data`. DevMap clone vào `D:/devmap-data/nyxhub` và đăng ký dự án. Mỗi dự án clone một lần.
2. Mở từng dự án: thẻ "n repo chưa có trên máy này" → **Chọn folder đã có…** (DevMap kiểm remote khớp) hoặc **Clone vào folder…**. `config.yml` chỉ ghi tên và remote của repo; đường dẫn của từng máy nằm ở `~/.devmap/workspaces.yml`.

**Hằng ngày**

- Thanh trên cùng của trang dự án hiện trạng thái của dự án đó (trang chủ hiện nhãn cạnh từng dự án): Chưa đồng bộ / Đã đồng bộ / Đang đồng bộ / Có thay đổi chưa đẩy / Lỗi đồng bộ / Có xung đột / Đang mở ở máy khác. Bấm vào để xem lần đồng bộ gần nhất, số commit chưa đẩy và nút **Đồng bộ ngay**.
- DevMap tự commit vài giây sau khi ticket, tài liệu, cấu hình, rule, convention thay đổi (`data(nyxhub/NYX-231): cập nhật analysis.md`), tự pull khi `devmap serve` chạy và trước khi mở dự án, tự push sau mỗi commit. Mất mạng vẫn làm bình thường; commit nằm ở máy, tự đẩy khi có mạng lại.
- Không đồng bộ: graph/chỉ mục, cache, log, phiên agent, file tạm. Graph mỗi máy tự cập nhật theo git diff.
- Trước mỗi commit DevMap che lại bí mật một lần nữa. Có chuỗi giống token/mật khẩu chưa che (ví dụ sửa tay file bằng trình soạn thảo): không commit, báo file và dòng (không in giá trị). Sửa file, DevMap tự thử lại; giá trị giả cần giữ thì thêm vào `secrets.allow` của dự án.
- Ô **Tự đẩy dữ liệu sau mỗi commit** ở Cấu hình dự án (ghi `auto_push` của dự án trong `~/.devmap/workspaces.yml`): tắt thì mỗi lần đẩy cần bấm **Đẩy lên remote**. Dự án chưa chỉnh dùng `sync.auto_push` của máy (mặc định `true` vì repo chỉ chứa tài liệu đã che). `machine: ten-may` đặt tên máy hiện trong khoá và tên file xung đột (mặc định tên máy tính). Push **code** của service luôn cần PMO xác nhận, không đổi.

**Mở cùng lúc hai máy**

Mỗi dự án có khoá riêng: máy đang chạy `devmap serve` giữ `.devmap-lock.json` trong folder dự án (heartbeat mỗi phút). Máy kia mở dự án lên thấy "Đang mở ở máy A": **Chỉ xem** (xem được, không sửa được gì trong dự án đó; dự án khác vẫn sửa được) hoặc **Chiếm quyền** (máy A chuyển sang chỉ xem ở lần đồng bộ kế tiếp, trong vòng một phút). Khoá quá 10 phút không heartbeat (máy A tắt, mất mạng) coi như hết hạn.

**Xung đột**

Hai máy cùng sửa một file khi chưa đồng bộ: bản đã lên remote giữ ở file chính, bản của máy kia lưu thành `analysis.conflict-<máy>.md` cạnh đó. Không bản nào mất. Ticket có nhãn "Có xung đột"; mở ticket → thẻ "Xung đột đồng bộ" hiện hai bản cạnh nhau: **Giữ bản đang dùng**, **Giữ bản máy …**, hoặc sửa ô **Ghép** rồi **Lưu bản ghép**.

**Chuyển ticket đang làm dở**

1. Máy A, ticket đang Dev triển khai: **Chuyển sang máy khác** → thẻ liệt kê từng repo, branch, file chưa commit → **Xác nhận push và chuyển** (đây là PMO xác nhận push). DevMap commit file dở thành `NYX-231: WIP: chuyển sang máy khác`, push branch ticket ở mọi repo (không force, không push branch bảo vệ), ghi `handoff` vào task.md. Dòng lệnh: `devmap ticket handoff NYX-231`.
2. Máy B: mở ticket → "Ticket được chuyển từ máy A…" → **Tiếp tục trên máy này**: fetch, checkout branch ticket đúng commit đó trong repo service, làm tiếp. Dòng lệnh: `devmap ticket resume NYX-231`.
3. Ticket chọn "Không tạo branch" không chuyển được bằng WIP: xác nhận push xong rồi chuyển. Đây là trường hợp duy nhất có commit WIP, nên ticket đã chuyển máy sẽ có hai commit.

**Không dùng git**

Cấu hình dự án → **Xuất dữ liệu dự án (zip)** (hoặc `devmap data export nyxhub`), sang máy kia: trang chủ → **Nhập** (hoặc `devmap data import devmap-nyxhub.zip --data D:/devmap-data`). Zip không có graph/cache/log; nhập không ghi đè dự án đã có.

## 10. Biểu tượng khay và thông báo

Chạy `DevMap.cmd` ở thư mục DevMap: không có cửa sổ terminal (chỉ loé rất ngắn khi khởi động), biểu tượng hiện ở góc phải thanh taskbar. Nếu Windows ẩn biểu tượng, bấm mũi tên `^` và kéo nó ra ngoài. Cần xem log trực tiếp thì chạy `DevMap-console.cmd`; log của `DevMap.cmd` nằm ở `~/.devmap/logs/devmap.log`. Chạy `DevMap.cmd` lần nữa chỉ mở trình duyệt.

**Đóng hết tab không còn tắt DevMap khi có biểu tượng**, để vẫn nhận được thông báo. Tắt bằng menu **Thoát DevMap**. Chạy với `--no-tray` hoặc trên máy không có khay thì vẫn tự tắt như mục 3.

| Biểu tượng | Ý nghĩa |
| --- | --- |
| Không có dấu | Không có gì cần làm |
| Chấm đỏ kèm số | Số việc chờ bạn: chốt giải pháp, xác nhận push, trả lời câu hỏi (trên 9 hiện `9+`) |
| Chấm đỏ có dấu ✕ | Agent lỗi, đồng bộ lỗi hoặc xung đột |
| Chấm vàng | Agent đang chạy |

Có nhiều trạng thái cùng lúc thì ưu tiên số, rồi đến lỗi, rồi đến chấm vàng. Rê chuột để xem số việc và số agent; double-click để mở trang chủ; chuột phải để mở menu.

**Popup hiện khi**: chờ chốt giải pháp, agent hỏi lại nghiệp vụ, SA kiểm chứng xong chờ xác nhận push, agent lỗi hoặc quality gate không đạt, xung đột đồng bộ hoặc máy khác giữ quyền. Bấm popup để mở đúng ticket mà không phải nhập token. Popup chỉ có tên dự án, mã ticket và trạng thái ngắn, không có code hay nội dung phân tích.

- Nhiều việc trong 10 giây gộp thành `Có 3 việc chờ bạn`; cùng một việc không báo lại trong 5 phút, nên popup có thể hiện chậm tối đa khoảng 10 giây.
- Đang mở đúng ticket đó ở tab đang hiển thị thì không có popup.
- **Trang chủ → Thông báo Windows**: bật/tắt theo loại sự kiện và dự án, đặt giờ yên lặng (mặc định 22:00–07:00; trong giờ này không popup, kể cả lỗi, biểu tượng vẫn cập nhật). Lưu ở `~/.devmap/notifications.yml`, không đồng bộ giữa các máy.
- **Menu → Tạm tắt thông báo**: 1 giờ, đến 7 giờ sáng, hoặc bật lại.
- **Menu → Khởi động cùng Windows**: tạo hoặc xoá shortcut trong thư mục Startup của bạn (không sửa registry, không cần quyền admin). Khi đó DevMap chạy nền, không tự mở trình duyệt. Shortcut lưu đường dẫn jar hiện tại; chuyển thư mục DevMap thì tắt và bật lại.
- **Menu → Thoát DevMap**: còn agent đang chạy thì hỏi xác nhận; thoát sẽ dừng agent và nhả khoá đồng bộ để máy khác mở được ngay.

## 11. Room và đồng bộ giữa agent

Trong ticket đang mở: **câu hỏi** chỉ được trả lời, không đổi tài liệu hay trạng thái; **góp ý nhỏ** (chữ, màu, căn lề) vào thẳng Dev; **đổi phạm vi hoặc case**
về SA và bạn chốt lại. Không chắc thì DevMap hỏi bạn bằng ba nút.

Mỗi ticket là một **room** ba thành viên: PMO (bên phải), SA (xanh) và Dev (tím) bên trái. Thanh trên room cho biết trạng thái ticket, agent nào đang chạy (avatar có vòng xanh) và nút **Tạm dừng đồng bộ tự động**.

**Ai nhận câu của bạn.** Gõ `@SA`, `@Dev` hoặc `@all` để chỉ định; "@SA rà nghiệp vụ, @Dev dò log" mở hai phiên chạy song song. Không gọi tên thì DevMap đoán theo từ khoá (nghiệp vụ, quy tắc, nguyên nhân → SA; sửa code, chạy test, log → Dev) rồi theo trạng thái ticket; không chắc thì hiện một dòng "Gửi SA / Gửi Dev". Việc chọn chạy trên máy, không tốn token. Bộ từ khoá sửa ở `config.yml` mục `room`.

**Trước khi chốt**, Dev chỉ trả lời và ghi đề xuất, không sửa được code (`room.dev_can_propose_before_approval`).

**Đề xuất.** SA, Dev (và câu thay đổi/báo bug của bạn khi đang triển khai) thành thẻ đề xuất: tác giả, loại, mức ảnh hưởng, trạng thái. Bấm vào để xem chi tiết; thẻ "NEEDS_PMO" có nút Đồng ý / Không đồng ý.

**Đồng bộ tự động.** Agent không nói chuyện với nhau, chỉ qua tài liệu và sự kiện:
- Dev phát hiện bug hay cần đổi giải pháp → SA tự đánh giá và cập nhật plan.md/brief.md.
- Thay đổi chỉ kỹ thuật → Dev làm tiếp; bạn thấy thẻ "SA đã cập nhật plan.md (v4) theo đề xuất của Dev" với **Xem diff** và **Hoàn tác**.
- Thay đổi chạm AC, business rule, phạm vi hay thêm repo → luôn về bạn, kể cả khi agent nói là kỹ thuật: Dev dừng ở điểm an toàn (code giữ nguyên, chưa commit, không push), ticket về Phân tích, SA ghi "Ảnh hưởng tới code đang làm" (giữ / sửa / bỏ) rồi "Chờ PMO chốt · chốt lại". Có thông báo quan trọng ở khay.
- SA kiểm chứng không đạt → Dev tự nhận danh sách lỗi. Bạn tự commit code trong repo → SA tự ghi nhận và kiểm AC (DevMap kiểm mỗi phút).
- SA và Dev bất đồng quá 2 vòng → dừng, thẻ trình bày hai quan điểm cho bạn quyết. Mỗi ticket tối đa 10 phiên tự kích hoạt mỗi giờ; vượt thì tạm dừng và báo bạn.
- Tạm dừng đồng bộ: sự kiện vẫn được ghi lại, chạy khi bạn bật lại. Tắt DevMap giữa chừng cũng không mất sự kiện.

**Thay đổi giữa chừng khi đang Triển khai.** Mọi câu về logic hay bug được chuyển cho SA phân loại trước:
- Làm rõ kỹ thuật ("dùng lại hàm format tiền có sẵn") → giữ Triển khai, SA bổ sung plan.md, Dev nhận đúng phần bổ sung.
- Đổi nghiệp vụ ("hoàn tiền tối đa 50%") → dừng Dev, phân tích lại, chốt lại. Muốn bỏ bước chốt lại cho thay đổi của chính bạn: `room.skip_reapproval_for_pmo_changes: true` (thêm repo/service mới vẫn phải chốt lại).
- Báo bug: DevMap đoán bug thuộc phần đang làm, code cũ muốn sửa luôn, task đã Done khác, hay không thuộc task nào; không chắc thì hỏi bằng 4 nút. Task Done khác chạm cùng file với task đang làm → cả hai có cờ "Chạm cùng file", bạn chọn task làm trước, task kia dừng ở điểm an toàn.

**Danh sách task** bên trái: mỗi dòng có mã, tên, trạng thái; dòng hoạt động hiện tại ("SA đang đánh giá đề xuất của Dev"); các cờ (⚑ Cần PMO quyết nổi bật nhất, ✉ đề xuất mở, ⏸ đồng bộ tạm dừng, ↻ thay đổi giữa chừng, ⧉ chạm cùng file, ↺ mở lại). Hộp token của dự án có dòng "Đồng bộ tự động: n phiên, x token" để bạn thấy chi phí của đồng bộ.

Ticket cũ được chuyển sang trạng thái mới tự động khi DevMap khởi động ("SA phân tích" → Phân tích, "Đang triển khai" → Triển khai, "SA kiểm chứng" → Kiểm chứng, "Chờ PMO xác nhận" → Chờ PMO xác nhận push); tài liệu giữ nguyên.

## 12. Theo dõi token
- Mỗi lần SA/Dev chạy, DevMap ghi một dòng vào `logs/tokens.jsonl` trong folder dữ liệu. Dòng gồm ticket, vai, bước, model, số lượt, token vào/ra, đọc/ghi cache, chi phí quy USD và ước tính từng thành phần đầu vào. Chỉ có số, không có nội dung.
- Xem ở **Cấu hình → Token** (lọc theo mã ticket, từ ngày) hoặc bằng lệnh `devmap tokens report <dự án>`.
- Cách đọc:
  - **Đọc cache** lớn là bình thường: mỗi lượt agent đọc lại toàn bộ ngữ cảnh, phần đã cache tính khoảng 1/10 giá.
  - **Quy theo giá** là con số để so sánh chi phí: vào + 0,1 × đọc cache + 1,25 × ghi cache + 5 × ra.
  - **Thành phần** là ước tính, dùng để biết phần nào nặng: system prompt, từng tài liệu, graph, kết quả từng công cụ.
- **Chất lượng theo tháng** (cùng trang Cấu hình): số lần mở lại vì bug, và với ticket xong trong tháng theo từng mức xử lý: bao nhiêu ticket có bug sau khi xong, chi phí trung vị. Dùng để so "Sửa nhỏ" với các mức khác.
- Baseline và kết quả tối ưu: `docs/TOKEN_BASELINE.md`.

## 13. Đọc tài liệu ticket
Mỗi tài liệu có bộ mục cố định, mục đầu là **Tóm tắt** (3–5 dòng):

| File | Mục |
|---|---|
| brief.md | Trang bạn đọc để duyệt, 5 mục: Tính năng này làm gì · Cần sửa gì · Case cần lưu ý (AC-n, cột Test do DevMap điền sau gate) · Không làm · Cần bạn quyết |
| analysis.md (ticket cũ) | Tóm tắt · Phạm vi · Business rule (BR-n) · Tiêu chí nghiệm thu (AC-n) · Ca kiểm thử · Câu hỏi đã chốt (Q-n) |
| plan.md | Tóm tắt · Ảnh hưởng · Giải pháp · Quyết định (D-n) · Việc theo repo (T-n) · Rủi ro (R-n) |
| verify.md | Tóm tắt (có kết luận) · AC → test → kết quả · Thay đổi ngoài AC · Chỗ gọi đã kiểm |
| summary.md | Trạng thái · Đã chốt · Đang làm · Còn mở (câu hỏi chờ bạn) |

- Mỗi thứ chỉ viết ở một chỗ: nghiệp vụ và case trong brief.md, giải pháp trong plan.md, bằng chứng trong verify.md. Chỗ khác ghi mã (ví dụ "theo AC-2"), muốn xem thì mở file gốc.
- Ticket tạo trước bản này: chạy `devmap docs migrate <dự án>` một lần.
  - DevMap dùng model rẻ chuyển từng tài liệu sang định dạng mới, bản cũ giữ trong `backup/format1/` của ticket.
  - Ticket có dòng "CẦN PMO XEM LẠI" thì mở tab Tài liệu đối chiếu với bản cũ.
- `devmap docs lint <dự án>` kiểm thiếu mục, mã sai, nội dung trùng, quá dài, bí mật chưa che.
- Giới hạn độ dài (đơn vị token) đổi được trong `config.yml`:

```yaml
docs:
  limits: { summary: 300, tom-tat: 120, ac: 60, br: 60, giai-phap: 800 }
  migrate_model: haiku
  # agent chỉ nhận các mục cần cho từng bước (vai.bước → danh sách theo thứ tự ưu tiên); bỏ trống là dùng mặc định
  context: { sa.answer: [spec.json, summary.md, asked] }
  budget: { sa.answer: 6000, dev.implement: 9000 }  # token tối đa của prompt mỗi phiên
  models: { sync.DEV_PROPOSAL: sonnet, sa.answer: "" }  # model theo việc; "" = model mặc định
  lessons_max: 40  # số bài học luôn gửi cho agent; bài cũ hơn chỉ gửi khi thẻ khớp ticket
```

Agent không nhận nguyên tài liệu: mỗi bước chỉ nạp các mục cần (ví dụ Dev triển khai nhận Giải pháp, Việc theo repo, AC), phần còn lại agent tự lấy khi cần. Vượt ngân sách thì DevMap bỏ bớt cả mục ở cuối danh sách và ghi tên mục bị bỏ trong nhật ký phiên. Nhật ký ticket (history.md) không bao giờ gửi cho agent.

Kết quả test gửi cho agent chỉ gồm dòng tổng và các test fail; log đầy đủ nằm trong `evidence/` của ticket. Các phiên chỉ phân loại hoặc ghi nhận (SA xem đề xuất của Dev, Dev đọc phản hồi…) chạy model rẻ hơn; phân tích, viết code, kiểm chứng chạy model mạnh. Đổi trong `docs.models`.

## 14. Tích hợp Jira
Một chiều: DevMap tạo và sửa **nội dung** issue trên Jira. **Trạng thái issue bạn tự đổi trên Jira**; DevMap không chuyển trạng thái, không xoá issue. Agent SA/Dev không gọi Jira.

**Bật cho một dự án** (Cấu hình dự án → Jira; mặc định tắt):
1. Bật "Bật tích hợp Jira", nhập Jira URL.
   - Cloud: email + API token (id.atlassian.com → Security → API tokens).
   - Server/Data Center: Personal Access Token, để trống email.
2. Bấm **Kiểm tra kết nối**: DevMap tự nhận Cloud hay Server/DC. Token lưu trong kho khóa của hệ điều hành (Windows: Trình quản lý thông tin xác thực), không ghi vào `config.yml`.
3. **Tải danh sách project**, chọn project, bấm **Làm mới metadata** (đọc loại issue, component, trường bắt buộc).
4. Ánh xạ loại issue (FEAT/MAINT/BUG/việc T-n/task lớn), repo → Component, mức rủi ro → label. Trường bắt buộc của công ty phải có giá trị mặc định thì mới lưu được.
5. Chỉnh ngưỡng chia task, nhãn tuần, thời điểm hiện thẻ (`Khi SA phân tích xong` hoặc `Khi PMO chốt giải pháp`), rồi **Lưu**.
6. **Đẩy thử** tạo một issue "[DevMap] Issue thử" (chỉ mang nhãn đã cấu hình, như nhãn tuần) để kiểm; bạn tự xoá nó trên Jira.

Máy khác (sau đồng bộ) có sẵn cấu hình nhưng không có token: tab Jira và thẻ báo "Chưa có token trên máy này", nhập lại token ở máy đó.

**Đẩy một ticket**
- Lúc **tạo ticket** (Jira bật) có thêm mục Jira: chọn **Project Jira** của ticket (mặc định project trong Cấu hình) và nhập **Mã ticket cha** nếu việc đã có issue trên Jira (ví dụ `LB-123`).
  Có ticket cha thì mọi việc `T-n` của ticket thành **Sub-task** của issue đó (không có `T-n` thì chính ticket là một Sub-task), đẩy vào project của ticket cha; DevMap không sửa issue cha.
- Đến lúc đã chọn, room hiện thẻ vàng **Đẩy lên Jira** với cây issue DevMap dựng từ bảng `T-n` của plan.md và bảng case của brief.md (không gọi AI):
  - 1 repo, ít việc: một issue.
  - Từ 2 repo, hoặc từ 4 việc `T-n`, hoặc tổng ước lượng > 2 ngày: issue cha + mỗi `T-n` một Sub-task.
  - Từ 4 service hoặc nhiều nhóm tính năng: Epic → Story theo nhóm → Sub-task.
- Sửa trên thẻ: đổi tiêu đề, **Gộp lên trên**, **Tách**, **Bỏ** một mục, sửa mô tả issue cha. Bấm **Đẩy lên Jira** hoặc **Bỏ qua** (ticket đi tiếp không có key; muốn đẩy sau thì menu ⋯ → Đẩy lên Jira).
- Sau khi đẩy: chip key cạnh mã ticket (danh sách, đầu room), cột Jira trong bảng `T-n` của tài liệu. Bấm chip để mở issue.
- Branch chưa tạo thì dùng key issue cha làm tên; commit có dòng `Refs: <key>` để Jira tự liên kết.
- Lỗi giữa chừng: thẻ ghi mục nào lỗi, vì sao; **Thử lại** chỉ gửi phần còn thiếu, không tạo trùng. Mất mạng: thẻ "Có thay đổi chưa gửi Jira", DevMap tự gửi lại mỗi phút.

**Kế hoạch đổi sau khi đẩy**: thẻ **Cập nhật Jira** liệt kê việc mới (tạo), việc sửa (cập nhật), việc bỏ (chỉ comment "Không còn trong phạm vi", không xoá). Bỏ chọn mục không muốn gửi. Issue đã bị ai đó sửa trên Jira thì DevMap hiện hai bản cạnh nhau để bạn chọn, không tự ghi đè.

**Gợi ý trạng thái**: cột phải của room hiện "Jira nên là: In Progress" theo trạng thái ticket; bảng gợi ý sửa được trong Cấu hình. Chỉ để nhắc, bạn tự đổi trên Jira.

**Nhãn tuần**: mặc định `Week_{w}` theo tuần ISO 8601 (thứ Hai là đầu tuần; `{ww}` hai chữ số, `{yyyy}` năm của tuần), tính theo ngày bấm Đẩy. Khi cập nhật ở tuần sau: giữ nhãn cũ hoặc thêm nhãn tuần mới; nhãn cũ không bao giờ bị xoá.

Nội dung gửi lên đã qua lớp lọc bí mật, không có code, kết quả truy vấn hay đường dẫn trên máy. Muốn plan.md tách task tốt: mỗi `T-n` một repo, test độc lập, dẫn AC, không quá ~1 ngày, ghi phụ thuộc (`devmap docs lint` cảnh báo khi thiếu).

## 15. Chế độ ra ngoài qua Telegram

Khi không ngồi ở máy, bật **Ra ngoài**: DevMap gửi lên Telegram các việc cần bạn (câu hỏi, chốt giải pháp, duyệt kết quả, việc bị chặn,
task đứng), bạn trả lời và quyết ngay trên Telegram. Câu trả lời trên Telegram chính là câu trả lời của bạn, xử lý y hệt trên máy.
Quay lại máy và thao tác bất kỳ (gửi tin room, bấm nút quyết định, tạm dừng, sửa tài liệu…) thì chế độ tự tắt.

**Cài một lần** (Trang chủ → *Cấu hình máy → Telegram*):

1. Trên Telegram, chat với **@BotFather** → `/newbot` → đặt tên → nhận **bot token** (dạng `123456:ABC…`). Dán vào ô Bot token → Lưu.
   Token nằm trong kho khóa của hệ điều hành (cần Git Credential Manager như với Jira), không nằm trong file nào.
2. Mở chat với bot vừa tạo, bấm **Start**. Trên DevMap bấm **Lấy chat ID**, rồi gửi một tin bất kỳ cho bot trong 2 phút; DevMap hiện chat
   ID và tên tài khoản, bạn xác nhận. (Hoặc nhập chat ID tay.)
3. **Gửi thử** để kiểm tra. Lỗi thường gặp: token sai; chưa bấm Start với bot; máy không ra được Internet (DevMap dùng proxy hệ thống).
4. (Tuỳ chọn) Đặt **PIN** 6–8 số để bật từ xa bằng `/<PIN>` (vd `/123456`). DevMap chỉ lưu dạng hash.
5. Chỉnh mức gửi từng loại (Ngay / Bản tin / Tắt), chu kỳ bản tin, ngưỡng task đứng, giờ yên lặng, tên máy hiển thị.

**Bật chế độ**, một trong hai cách:

- **Mã trên máy**: bấm **Ra ngoài** trên thanh trên cùng (hoặc menu khay, hoặc phím tắt, mặc định `Alt+Shift+O`). Popup hiện mã 6 số và
  đồng hồ đếm ngược; bot gửi yêu cầu lên Telegram (không kèm mã). Nhập mã vào chat với bot. Sai 3 lần hoặc quá 5 phút thì huỷ.
- **Từ xa**: gửi `/<PIN>` cho bot (lệnh cũ `/away <PIN>` vẫn dùng được). Tin chứa PIN bị xoá ngay. Trên máy hiện dải "được bật từ Telegram lúc …" để bạn biết nếu không
  phải mình bật. Sai PIN 5 lần trong 30 phút thì khoá bật từ xa 30 phút.
  Máy ngủ hoặc tắt thì không bật từ xa được; bật "Giữ máy không ngủ khi DevMap chạy" nếu cần. Khi chế độ bật, DevMap luôn giữ máy thức.

**Trên Telegram**: mỗi tin bắt đầu bằng `🔴/🟡/⚪ [dự án] mã · tên`. Bấm nút để chọn (nhiều lựa chọn thì có ‹ ›). "Không chốt",
"Không đồng ý", "Trả lời khác", "Bỏ qua bước" mở form: nhập nội dung → xem lại → Gửi / Sửa / Huỷ (form hết hạn sau 30 phút).
Trả lời (reply) vào một tin của bot để gửi vào room của task đó. Lệnh: `/pending`, `/new nội dung`, `/task`, `/ask MÃ nội dung`, `/back`, `/help`.
**Giao task từ xa**: `/new nội dung yêu cầu` – chỉ cần nội dung. Từ đầu `bug`/`lỗi`/`maint` chọn loại (mặc định FEAT), tên lấy từ
nội dung, nhiều dự án thì bot hỏi bằng nút; SA tự phân tích như khi tạo trên máy.

**Không làm được từ Telegram**: duyệt kết quả và push code (nút "Duyệt khi tôi quay lại" chỉ ghi nhắc; mở ticket trên máy sẽ thấy thẻ duyệt
đầu tiên kèm dòng nhắc), huỷ task, đổi mức xử lý, đổi cấu hình, xoá. Muốn push từ Telegram: bật "Cho phép push từ Telegram", khi đó phải
nhập PIN trong form trước khi push.

**Tắt chế độ**: thao tác trên máy, `/back`, nút **Tắt** trên thanh trên, hoặc menu khay. Các tin còn nút trên Telegram được sửa thành
"Đã chuyển về máy tính".

**Bảo mật**: chat với bot Telegram **không mã hoá đầu cuối**. DevMap chỉ gửi tóm tắt, mã AC, tên repo; không gửi code, diff, log, kết quả
truy vấn DB, đường dẫn máy, nội dung `.env`; mọi chữ đều qua lớp che bí mật. Chỉ chat riêng của admin được xử lý; tin từ chat khác bị bỏ qua.
Nhật ký bảo mật xem ở cuối thẻ Telegram. Nhiều máy cùng dùng một bot: chỉ máy đang giữ khoá đồng bộ phản hồi và gửi tin.

## 16. devmap tự phát triển
Trang chính, tab **devmap tự phát triển**.

1. **Đăng ký:** chọn folder dữ liệu và nguồn code (thư mục git hoặc địa chỉ git) rồi bấm **Đăng ký**. devmap clone code vào `~/.devmap/self/devmap` và chỉ
   sửa ở đó. Nếu một dự án khác đang dùng repo devmap thì phải gỡ repo khỏi dự án đó trước.
2. **Báo lỗi devmap:** có ở menu "⋯" của mọi ticket, cạnh thông báo lỗi nội bộ, và trong phần Sức khoẻ (**Tạo ticket sửa**). Đọc và sửa nháp trước khi
   tạo. Đánh dấu "bị chặn bởi lỗi này" thì ticket gốc hiện mã BUG và báo khi bản đang chạy đã có bản sửa.
3. **Sức khoẻ:** lỗi nội bộ (gộp, kèm số lần), ticket đứng, phiên lặp cùng lỗi, chi phí bất thường. **Bỏ qua ở bản này** ẩn mục đó tới bản sau.
4. **Duyệt kết quả một ticket devmap:** thẻ duyệt hiện riêng phần chạm vùng bảo vệ, test bị nới kèm lý do, prompt bị sửa, và tiến độ bộ kiểm đầy đủ.
   Chưa push được khi bộ kiểm chưa đạt. Phần chạm vùng bảo vệ phải xác nhận riêng, và không push được từ Telegram.
5. **Chi phí:** ticket chạm mức cảnh báo (mặc định 15 USD quy đổi) thì dừng hỏi bạn.
6. **Cài bộ khởi động (một lần):** tắt devmap, chạy `setup.cmd`, mở lại bằng `DevMap.cmd`. Khi bộ khởi động đổi cũng làm lại như vậy; tab không tự sửa nó.
7. **Mở bản thử:** ở thẻ duyệt kết quả hoặc phần Phiên bản. Bản thử có nhãn cam **BẢN THỬ**, cổng riêng, dữ liệu mẫu, agent giả lập, không Telegram, Jira,
   đồng bộ hay push. Đóng hết tab của nó thì nó tắt. "Dùng agent thật" tốn token.
8. **Cập nhật:** push và merge xong, bấm **Chuẩn bị bản mới** (kiểm và build ở nền), rồi **Cập nhật**. Còn việc đang chạy thì devmap hiện danh sách và cho chọn
   **Cập nhật khi rảnh**. Devmap sao lưu dữ liệu, khởi động lại, và tự về bản cũ nếu bản mới không khoẻ trong 60 giây; ticket liên quan được mở lại kèm log.
   Máy khởi động chậm: `set DEVMAP_OPTS=-Ddevmap.launcher.health-seconds=120`. Trước khi cập nhật, ticket hiện "Đã xong code, chưa cập nhật".
9. **Quay lại:** nút **Quay lại** ở bản trước. Nếu devmap không mở được: chạy `DevMap-rollback.cmd` (hoặc `devmap rollback`). `devmap versions` liệt kê các bản.
   Dữ liệu giữ nguyên; bản sao lưu nằm ở `~/.devmap/backups`.
10. **Đối chiếu BRD:** mỗi yêu cầu trong `docs/BRD*.md` có một trạng thái: **Đạt** (test mang mã đó đã chạy đạt trên code hiện tại, hoặc bạn xác nhận tay),
    **Lỗi**, **Chưa kiểm**, **Thiếu**, **Lệch**. Bấm vào một dòng để xem test hoặc chỗ trong code.
    - Chưa có kết quả test cho code hiện tại: bấm **Chuẩn bị bản mới** để chạy bộ kiểm. **Chạy lại đối chiếu** chỉ lấy code mới và tính lại, không tốn token.
    - **Nhờ AI xem** phân biệt Chưa kiểm, Thiếu và Lệch cho mục chưa có test. Tốn token; kết quả là tài liệu bạn duyệt trong ticket rồi mới áp dụng.
    - Mục Lệch: chọn **Sửa code theo BRD** hoặc **Sửa BRD**. Sửa BRD thì SA đề xuất câu chữ trong brief, bạn chốt brief, devmap ghi vào file. Agent không sửa được BRD.
11. **Nhiều máy:** mỗi máy tự bấm cập nhật. Máy có devmap cũ hơn định dạng dữ liệu thì chỉ xem cho tới khi cập nhật.
