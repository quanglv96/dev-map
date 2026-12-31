# DECISIONS – các quyết định khi xây DevMap

Mỗi mục: quyết định, lý do, cách đổi lại nếu PMO muốn.

## D-01 Chia 6 phase (SRS thiếu nội dung lộ trình)

Mục "Lộ trình triển khai" của SRS v0.3 chỉ có ảnh nhúng (`[embedded content: lộ trình · 6 phase…]`), không có chữ.
Từ câu "luồng ticket, graph và rule phải chạy được bằng tay trước, rồi mới giao cho agent ở phase 5", tạm chia như sau.
**Cần PMO xác nhận hoặc gửi lại nội dung ảnh.**

| Phase | Nội dung | FR/NFR chính |
| --- | --- | --- |
| 1 Nền tảng & dự án | `devmap.jar` (CLI + server + UI), init/workspace/serve/doctor, folder dữ liệu, repo + nhánh nền, phát hiện service, 127.0.0.1 + token, khung UI 3 cột, vi/en, Checkstyle + ESLint | FR-01→04, FR-42 (một phần), NFR-08, NFR-13, NFR-15 |
| 2 Ticket & tài liệu | tạo ticket, mã, trạng thái, version + diff tài liệu, mở lại, lớp lọc bí mật cho tài liệu, spec.json, SSE, trang tổng quan đầy đủ | FR-05→11, FR-35/36, FR-41, FR-44 |
| 3 Graph | chỉ mục chữ ký (JavaParser, tree-sitter, OpenAPI, proto), cập nhật tăng dần theo git diff, edge tay, màn hình Graph | FR-17, FR-19→23 |
| 4 Rule, convention, git | `.devrules.yml`, quality gate, kiểm tách lớp, pull nhánh nền, worktree, commit, xác nhận push | FR-24, 26, 27, 29→33, NFR-03, NFR-07 |
| 5 Agent | AgentProvider/ClaudeCodeProvider, MCP server nội bộ, SA/Dev, chatbox stream, verify.md, token | FR-12→16, 18, 25, 28, 34, 37→40, 43, 45 |
| 6 Hoàn thiện & nghiệm thu | thông báo, tiêu đề tab, nhật ký, giới hạn agent, chạy hàng đợi, chạy đủ AC-01→12 trên shop (dự án thật: PMO chạy) | NFR-10→12, toàn bộ AC |

## D-02 Môi trường build

Dùng JDK 17 có sẵn trên máy (xem D-12) và Maven Wrapper (`./mvnw`, Maven 3.9.11).
`mvn verify` tự tải Node vào `target/node` để chạy ESLint, không cần Node cài sẵn.

## D-03 Token kết nối (NFR-08)

`devmap serve` in ra `http://localhost:7070/?token=…`. Lần đầu mở, token đổi thành cookie `HttpOnly; SameSite=Strict` rồi redirect bỏ token khỏi URL;
các tab khác (`/nyxhub`, `/lendbiz`) dùng cookie đó. Client gọi API có thể dùng header `X-DevMap-Token`.
Ngoài token, server từ chối địa chỉ không phải loopback và Host khác `localhost/127.0.0.1` (chống DNS rebinding).

## D-04 Tên dự án và URL

Tên dự án là slug `[a-z0-9-]` (tối đa 40) để dùng thẳng làm URL `/<tên>`; cấm `api`, `assets`, `vendor`, `error`.
Folder dữ liệu của dự án là `<folder PMO chọn>/<tên>` như sơ đồ trong SRS.

## D-05 Danh sách service lưu trong config.yml

Service phát hiện theo file build (pom.xml, build.gradle, package.json, go.mod, pyproject.toml, requirements.txt), sâu tối đa 3 tầng,
bỏ qua `src`, `node_modules`, `target`…; thư mục chứa service khác (parent pom, monorepo) không tính là service.
Kết quả ghi vào `repos[].services` trong config.yml; PMO sửa trong "Cấu hình dự án". Bộ phát hiện chỉ xem tên file, không đọc nội dung.
`project.md`: DevMap chỉ ghi lại đoạn giữa `<!-- devmap:repos -->`, phần chữ khác thuộc PMO.

## D-06 `init` và `workspace add`

Cả hai cùng tham số. Folder đã có `config.yml` (ví dụ chép từ máy khác) thì chỉ đăng ký lại, không ghi đè.
`workspace remove` chỉ bỏ đăng ký, không xoá folder dữ liệu. Bỏ tuỳ chọn `--git` (xem D-47).

## D-07 `ticket_code`

`manual` (mặc định, như SRS): PMO nhập, để trống thì tự sinh. Thêm `auto`: luôn tự sinh. `ticket_pattern` là regex tuỳ chọn (CLAUDE.md §5.2), dùng ở Phase 2.

## D-08 Nhánh nền phải tồn tại

Khi lưu cấu hình, mỗi repo phải là git repo và nhánh nền phải có ở local hoặc `origin/` (kiểm bằng JGit). Sai thì báo lỗi, không lưu.

## D-09 Ngôn ngữ CLI

Help của CLI bằng tiếng Anh; thông báo kết quả/lỗi bằng tiếng Việt (giống giao diện). stdout ép UTF-8 để không lỗi dấu trên Windows.

## D-10 Repo mẫu

Mã nguồn `samples/shop/<service>` được repo DevMap theo dõi như file thường (repo git lồng nhau sẽ thành gitlink, mất nội dung).
3 repo git riêng (nhánh `main`, `test`) được sinh bằng `samples/shop/init-repos.sh` vào `samples/shop/repos/` (gitignore);
test JUnit dùng `SampleRepos` (JGit) làm việc tương tự trong thư mục tạm.

## D-11 Tách lớp trong code DevMap

Checkstyle `ImportControl` cấm package `web` và `cli` import `*Repository`: lớp giao diện/CLI chỉ gọi Service.

## D-12 Java 17 thay cho Java 21 (khác SRS)

SRS (Kiến trúc, Giả định) và CLAUDE.md ghi Java 21. PMO yêu cầu dùng JDK 17 (29/10/2026), nên `java.version` là 17 cho DevMap và repo mẫu;
`devmap doctor` yêu cầu Java 17+. Spring Boot 3 và JGit 7 đều chạy trên 17. Không dùng API chỉ có từ Java 18+.
Muốn quay lại 21: đổi `java.version` trong `pom.xml` và ngưỡng trong `DoctorCommand`.

## D-13 Tám trạng thái ticket (SRS chỉ có ảnh)

Sơ đồ luồng trong SRS là ảnh nhúng. Suy ra từ chữ: `new` → `sa_analysis` → `awaiting_approval` → `ready` → `in_dev` → `sa_verify` → `awaiting_push` → `done`.
Quay lại: `awaiting_approval → sa_analysis` (PMO yêu cầu phân tích lại), `sa_verify → in_dev` (SA trả về Dev), `awaiting_push → in_dev`.
Hai cổng chỉ PMO: `awaiting_approval → ready` (Chốt giải pháp, bắt buộc có plan.md) và `awaiting_push → done` (Xác nhận push). Kiểm ở `TaskService` (NFR-03), không ở giao diện.
Phase 2 chưa có agent nên các bước của SA/Dev được bấm tay; nút "Xác nhận push" mới chỉ chuyển trạng thái, việc push thật gắn vào ở Phase 4.
**Cần PMO xác nhận** hoặc gửi lại nội dung ảnh.

## D-14 Lớp che bí mật

Module `secret`: luật dựng sẵn (khoá riêng PEM, connection string, URL có user:pass, `key=value` với tên chứa password/secret/token/api_key…, Bearer, token có tiền tố
ghp_/sk_/AKIA/xox…/JWT, chuỗi ngẫu nhiên ≥32 ký tự lẫn hoa-thường-số, IPv4). Giá trị bị thay bằng `[MASKED_IP]`, `[MASKED_SECRET]`, `[MASKED_TOKEN]`, `[MASKED_CONN]`, `[MASKED_KEY]`.
Mặc định giữ nguyên `127.0.0.1`, `0.0.0.0`, `${placeholder}`. Dự án thêm mẫu/giá trị giữ nguyên trong `config.yml` (`secrets.patterns`, `secrets.allow`) hoặc màn hình Cấu hình.
Ưu tiên che thừa hơn lọt: số phiên bản dạng `1.2.3.4` cũng bị che như IP. Khoá chỉ gồm hex không có tên biến gợi ý thì có thể lọt (đã ghi `ponytail:` trong code).

## D-15 task.md cũng được che

SRS vừa nói "nguyên văn lưu ở task.md" vừa nói "luôn che trước khi ghi vào bất kỳ file nào". Chọn che: task.md giữ nguyên câu chữ của PMO nhưng bí mật đã bị thay.
Giao diện/CLI báo số giá trị đã che khi tạo ticket.

## D-16 Làm sạch cục bộ → spec.json

Luật thuần (không NLP nặng): bỏ cụm xã giao tiếng Việt/Anh (chào, nhờ em, giúp, nhé, ạ, cảm ơn, please…), tách câu có từ ràng buộc (không được, phải, giữ nguyên, must…) vào `constraints`,
phần còn lại là `summary`. `target_modules` = tên service/repo xuất hiện trong yêu cầu (không phân biệt hoa thường, `-`/`_`/khoảng trắng). Không tìm được thì để rỗng (CLAUDE.md §5.10).
Tiêu đề trống thì lấy câu đầu của summary. Mở lại ticket ghi đè spec.json với `action_type` `REOPEN_BUG`/`ADD_LOGIC` và `source` là file trong `bugs/`.

## D-17 Version tài liệu, hàng đợi, bug

- Mỗi lần lưu analysis.md/plan.md có nội dung khác: bản lưu ở `versions/<doc>.v<N>.md`, `version` trong task.md tăng 1. Diff dạng unified (java-diff-utils).
- PMO sửa tay được analysis.md, plan.md, summary.md; các tài liệu khác do agent ghi (Phase 4–5).
- Hàng đợi (FR-07): `tasks/queue.yml`, gồm các ticket `ready` theo thứ tự PMO xếp; vào `ready` thì thêm cuối, rời `ready` thì bỏ ra.
- Mở lại: `bugs/BUG-NN.md` (Báo bug) hoặc `bugs/LOGIC-NN.md` (Bổ sung logic), cùng mã ticket, `reopened` tăng 1.
- `history.md` ghi mọi thao tác có giờ và người làm (PMO/SA/DEV) – phần đầu của NFR-10.

## D-18 Tiếng Việt trên dòng lệnh Windows

Windows đưa tham số dòng lệnh cho Java theo code page ANSI, nên tiếng Việt trong `--request` có thể thành `?`.
`devmap task new` nhận thêm `--request-file <file UTF-8>` hoặc đọc stdin khi không có `--request`. Giao diện web không bị ảnh hưởng.

## D-19 SSE

`GET /api/events[?project=]` phát sự kiện `task` mỗi khi ticket đổi; trang dự án và trang chủ tự làm mới, không làm mới khi PMO đang mở trình soạn thảo.

## D-20 Chỉ mục đọc từ commit của nhánh nền, không đọc working tree

Indexer đọc file qua JGit từ cây commit của `origin/<nhánh nền>` (sau `git fetch`), nếu không có remote thì `<nhánh nền>` local.
Vì vậy việc PMO đang checkout nhánh nào hay có thay đổi chưa commit không ảnh hưởng chỉ mục. `git fetch` chạy bằng git CLI để dùng credential manager
sẵn có của máy (JGit không đọc được kho khoá Windows); fetch lỗi (mất mạng) thì vẫn index trên dữ liệu đã có và ghi chú lại.
Phase 3 chỉ **fetch**, không đổi working tree của PMO; pull vào worktree của ticket thuộc Phase 4.

## D-21 Khi nào chỉ mục được cập nhật (FR-17, FR-21, AIR-05/06)

- `devmap serve` không quét gì.
- Dự án mới: graph chỉ có node service; màn hình Graph hiện nút "Quét toàn bộ dự án" (CLAUDE.md §5.8). Trước khi chạy, DevMap đếm và báo số file sẽ đọc (NFR-05).
- "Cập nhật theo git diff" / `devmap index <dự án>`: fetch, diff commit đã index với commit mới nhất của nhánh nền, chỉ đọc file thêm/sửa, bỏ file xoá.
  Phase 4–5 sẽ gọi cùng hàm này sau mỗi lần pull.
- Lịch sử nhánh bị viết lại (force-push) thì không diff được: báo PMO quét lại toàn bộ.
- `scan_full_project` trong config.yml vẫn luôn là `false`; quét theo câu hỏi (AC-09) thuộc Phase 5.

## D-22 Nội dung chỉ mục và graph

- `graph/<repo>.json`: theo từng file, chỉ có chữ ký class/method/function (kèm dòng bắt đầu/kết thúc), endpoint, lời gọi HTTP, topic, bảng, tham chiếu theo tên.
  Không có thân hàm. Mọi chuỗi đi qua lớp che bí mật trước khi ghi (FR-36).
- Không bao giờ chọn đọc: file bí mật (`SecretFiles`, dùng lại cho FR-34 ở Phase 5), test, `node_modules`/`target`/`build`…, file > 1 MB.
- Java: JavaParser, không dùng symbol solver; lời gọi được nối qua kiểu của field/tham số (đủ cho Spring inject qua constructor).
  Nhận diện Spring MVC, Feign, RestClient/RestTemplate, Kafka/Rabbit/JMS, JPA entity/repository.
- TS/JS/Python/Go: tree-sitter (binding `io.github.bonede`, có sẵn bản native Windows/macOS/Linux). Nhận diện route kiểu Express, FastAPI/Flask,
  net/http/gin và lời gọi axios/fetch/requests/http.Get. NestJS decorator và URL ghép động chưa nhận diện (edge tay hoặc agent SA bù).
- OpenAPI: swagger-parser; `.proto`: đọc `service`/`rpc` bằng regex. Spring config (`application*.yml/properties`), docker-compose.
- Graph không lưu ra file; dựng lại trong bộ nhớ từ chỉ mục + `manual-edges.json` (vài trăm ms), tự dựng lại khi cấu hình dự án đổi.
- Độ tin cậy edge: `high` khi khớp chính xác (method đã biết, host trùng tên service và path khớp API); `medium` khi chỉ khớp một phía
  (chỉ host, hoặc chỉ path và duy nhất một API khớp); `low` khi đoán (docker-compose `depends_on`, path khớp nhiều API).
- Truy vấn lân cận luôn giới hạn tối đa 3 tầng (AIR-09) và 300 node.

## D-23 Edge tay nằm ngoài graph/

`manual-edges.json` ở gốc folder dữ liệu dự án, không nằm trong `graph/`: `graph/` là cache tạo lại được, xoá đi không mất edge của PMO.
Edge tay chỉ nối được giữa hai node đang có; nếu sau này node biến mất, edge vẫn giữ trong file nhưng không hiển thị.

## D-24 Kích thước devmap.jar

Thêm tree-sitter (thư viện native cho 3 hệ điều hành × 4 ngôn ngữ) và swagger-parser làm `devmap.jar` lên khoảng 40 MB. Chấp nhận vì vẫn là một file chạy offline.

## D-25 File rule và kế thừa (FR-29)

- Rule nằm trong folder dữ liệu, không ghi vào repo của PMO: `rules/_default.devrules.yml` (mặc định dự án) và `rules/<service>.devrules.yml`.
- Thứ tự: rule dựng sẵn (`src/main/resources/rules/presets.yml`) ← preset ← mặc định dự án ← rule service. Preset lấy từ file rule, không có thì theo loại service do bộ phát hiện tìm ra (maven, gradle, node, python, go; không rõ thì `none`).
- Giao diện luôn gửi rule đầy đủ; server chỉ lưu phần khác cấp trên, nên file rule ngắn và đổi mặc định dự án vẫn áp dụng cho service chưa ghi đè.
- Nhóm `git` chỉ có ở cấp dự án (một repo có thể chứa nhiều service nhưng chỉ có một lịch sử). `quality` và `scope` theo service, đường dẫn tính từ thư mục service.
- Đường dẫn trong rule là glob tự viết (`rule/Glob`), dùng `/` trên mọi hệ điều hành; mẫu không có `/` khớp tên file ở mọi thư mục.

## D-26 Rule git không tắt được (FR-30, AC-05)

- Push chỉ chạy qua `TicketGitService.confirmPush` với Actor PMO, ticket đang "Chờ PMO xác nhận"; kiểm ở server.
- Lệnh push luôn là `git push origin <sha>:refs/heads/<branch-ticket>`: không có `--force`, refspec không có `+`, nên không thể force-push.
- Branch được bảo vệ = danh sách cấu hình ∪ nhánh nền của mọi repo (không xoá được). Branch ticket khớp mẫu bảo vệ thì không bắt đầu triển khai và không push.

## D-27 Worktree và pull nhánh nền (FR-24, NFR-07)

- Worktree ở `~/.devmap/worktrees/<dự án>/<ticket>/<repo>`: ngoài folder dữ liệu (folder dữ liệu chép sang máy khác được) và ngoài repo của PMO; checkout của PMO không bị đổi.
- Worktree, merge, commit, push chạy bằng git CLI (JGit không hỗ trợ worktree; CLI dùng credential và hook sẵn có của máy).
- "Bắt đầu triển khai" và "Pull nhánh nền": `git fetch`, tạo worktree trên branch ticket từ `origin/<nhánh nền>` (hoặc nhánh local nếu không có remote), rồi merge nhánh nền mới nhất vào branch ticket. Xung đột thì huỷ merge và báo; worktree còn thay đổi chưa commit thì không pull.
- Sau mỗi lần pull, DevMap phát sự kiện để Graph cập nhật chỉ mục theo git diff ở nền (chỉ khi dự án đã có chỉ mục, D-21).
- Worktree không tự xoá khi ticket Done (mở lại dùng tiếp). `ponytail:` thêm dọn worktree khi ổ đĩa thành vấn đề.

## D-28 dev.json và hai cổng cuối

- `dev.json` trong folder ticket: mỗi repo có worktree, branch, commit nền, commit đã qua quality gate (`gate_head`), commit đã push (`pushed_head`), danh sách file PMO đã duyệt.
- `in_dev → sa_verify` chỉ được khi mọi repo của ticket có gate đạt **trên commit hiện tại** và không còn thay đổi chưa commit (AIR-13). Ticket không có repo nào thì không kiểm (luồng tay của Phase 2).
- `awaiting_push → done` chỉ được khi mọi repo có commit mới đã push đúng commit đã qua gate. Commit thêm sau khi gate đạt thì push bị từ chối, phải trả về Dev.
- PMO chọn repo của ticket ở cột phải (trước đó lấy từ module đích trong spec.json).

## D-29 Phạm vi commit (FR-32, FR-34)

- File khớp `forbidden_paths`, `schema_paths`, `dependency_files` cần PMO duyệt từng file trước khi commit (thẻ xác nhận ở giao diện); quyền duyệt chỉ của PMO, hết hiệu lực sau commit đó.
- File bí mật (`SecretFiles`: `.env*`, khoá, credentials…) không bao giờ được commit, kể cả PMO.
- Mọi commit qua DevMap mang mã ticket theo `commit_template` (mặc định `{code}: {message}`); mẫu bắt buộc có `{code}`.
- `changes.md` sinh lại từ git sau mỗi bước (branch, commit, file sửa, file chưa commit, trạng thái push), nên commit PMO tự làm trong worktree cũng hiện ra (một phần FR-28; agent Dev đọc lại ở Phase 5).

## D-30 Quality gate (FR-31, AIR-12/13, CLAUDE.md §5.9)

- Theo từng service: kiểm tách lớp có sẵn, rồi lệnh phân tích tĩnh, unit test, integration test đã cấu hình (chạy qua `cmd /c` hoặc `sh -c` trong thư mục service của worktree). Chạy đủ mọi bước để báo cáo đầy đủ; bước bật mà chưa có lệnh thì tính là không đạt.
- Kiểm tách lớp (JavaParser, chỉ Java): controller (`@Controller`, `@RestController`, tên `*Controller`) nhắc tới kiểu repository (`@Repository`, `*Repository`, `*Dao`, kế thừa Spring Data) là vi phạm. Ngôn ngữ khác dựa vào lệnh lint của dự án.
- Preset chỉ là gợi ý lệnh, cần công cụ có trên máy (ví dụ `mvn` trên PATH; dự án có Maven Wrapper thì đổi thành `mvnw.cmd`/`./mvnw`). SonarQube server: thêm lệnh `sonar-scanner` vào danh sách phân tích tĩnh nếu PMO muốn.
- Kết quả ghi `tests.md` (60 dòng cuối của mỗi bước lỗi, đã che bí mật). `devmap rules check` chạy cùng gate trên repo hoặc `--path` worktree.

## D-31 Coding convention (FR-33)

- Thu thập từ cây commit của nhánh nền (như D-20), không đọc file bí mật, không gọi LLM: số file theo ngôn ngữ, thụt lề, độ dài dòng (99%), cách inject, tách package, nháy/chấm phẩy JS/TS, thư viện test, và trích file cấu hình lint/formatter.
- Chỉ phần giữa `<!-- devmap:collected -->` được thay khi thu thập lại; phần PMO viết (chuẩn riêng, CLAUDE.md §5.6) giữ nguyên. Dòng `> Trạng thái:` ghi bản nháp/đã duyệt; mọi lần sửa hay thu thập đưa về bản nháp, PMO bấm "Duyệt".

## D-32 Actor DEVMAP

Tài liệu do chính công cụ sinh (`tests.md`, `changes.md`) ghi với Actor `DEVMAP` trong history.md, để phân biệt với thao tác của PMO, SA, Dev.

## D-33 Agent không có công cụ có sẵn nào, kể cả Dev (khác CLAUDE.md §4)

CLAUDE.md §4 gợi ý cho agent Dev dùng công cụ sửa file của Claude Code và chặn file bí mật bằng hook. Chọn cách chặt hơn: cả SA và Dev chạy với `--tools ""`
(không Read/Edit/Bash), mọi thao tác đi qua MCP server của DevMap. Dev đọc code bằng `get_snippet` (tối đa 80 dòng, từ worktree) và sửa bằng `edit_file`/`write_file`.
Lý do: chặn file bí mật ở một chỗ trong tiến trình DevMap (FR-34, NFR-01), không có shell nên AC-06 "kể cả qua lệnh shell" không có đường vòng,
không phải chạy một JVM cho mỗi lần hook, và Dev cũng không bao giờ nhận nguyên file (AIR-10). Test chạy bằng lệnh PMO cấu hình trong rule (`run_quality_gate`), không phải lệnh agent tự gõ.
Đoạn code chứa giá trị đã che (`[MASKED_…]`) thì agent không sửa được (PMO tự sửa). Muốn quay lại cách của §4: thêm `Read,Edit,Write` vào `--tools` trong `ClaudeCodeProvider` và một hook PreToolUse.

## D-34 MCP server nội bộ

- JSON-RPC 2.0 qua HTTP POST `/mcp` ngay trong `devmap serve` (MCP "streamable HTTP", trả JSON, không stream từ server; GET trả 405). Các method: `initialize`, `ping`, `tools/list`, `tools/call`.
- Mỗi phiên agent có một token ngẫu nhiên (header `X-DevMap-Session`) gắn với đúng dự án, ticket, vai. Token này không mở được API của PMO, run token cũng không mở được `/mcp`; vẫn chỉ nhận 127.0.0.1 (NFR-06, NFR-08).
- Công cụ SA: `get_spec`, `get_ticket_docs`, `search_graph`, `get_signatures`, `get_snippet`, `verify_facts`, `git_diff`, `write_ticket_doc`, `set_status`. Dev thêm `write_file`, `edit_file`, `delete_file` (D-45), `run_quality_gate`, `commit`, bỏ `verify_facts`.
- Không công cụ nào trả `task.md` hay `bugs/` (nguyên văn của PMO): agent chỉ thấy spec.json (FR-44, AC-12). `get_snippet` theo node chỉ nhận method/function; class thì chỉ có chữ ký.
- Agent chỉ chạy khi có `devmap serve`. CLI có `devmap prompt <dự án> <ticket> [--role] [--question]` để xem trước đúng nội dung một phiên sẽ nhận, không gọi LLM (FR-42).

## D-35 Gọi Claude Code

Đã kiểm bằng `claude --help` (2.1.312) và chạy thử: `claude -p --output-format stream-json --verbose --no-session-persistence --setting-sources project --strict-mcp-config
--mcp-config <mcp.json> --system-prompt-file <system.md> --tools "" --allowed-tools mcp__devmap --permission-mode dontAsk [--model …]`, prompt qua stdin.
Thư mục làm việc là một folder rỗng `~/.devmap/sessions/<dự án>/<ticket>/<n>/`, xoá ngay sau phiên; `--setting-sources project` trong folder rỗng nghĩa là không nạp hook, plugin, MCP của người dùng.
Cấu hình (`-D` hoặc biến môi trường Spring): `devmap.agent.command` (mặc định trên Windows: `claude.exe`/`claude.cmd`/`claude.bat` đầu tiên tìm thấy trên PATH; `claude` nơi khác), `devmap.agent.model`, `devmap.agent.timeout-minutes` (30),
`devmap.agent.max-concurrent` (2, NFR-12: phiên sau xếp hàng). Thay agent khác: viết một `AgentProvider` mới (NFR-14).

## D-36 Ngữ cảnh mỗi phiên (FR-37, AIR-09 → AIR-11, 5 lớp tối ưu token)

- System prompt tĩnh theo dự án và vai: hai khối nguyên văn trong SRS (`prompts/execution.md`, `prompts/workflow.md`), `prompts/sa.md` hoặc `prompts/dev.md`, quy tắc tách lớp, mẫu commit, branch bảo vệ, conventions.md.
  Giống hệt nhau giữa các phiên nên được cache (giao diện hiện "cache đọc"). Chạy thử thật: 40.159/53.919 token đầu vào đọc từ cache ngay ở phiên đầu.
- Prompt: spec.json, summary.md, analysis.md, plan.md (Dev thêm verify.md, changes.md; SA kiểm chứng thêm changes.md), graph mức service quanh service của ticket (2 tầng) và chữ ký API của chúng, việc DevMap đã làm trước phiên (pull, quét, thay đổi PMO tự làm), câu hỏi của PMO sau khi che bí mật và làm sạch bằng `RequestCleaner`.
- Không bao giờ có: lịch sử chat, task.md, bugs/, nguyên file code.
- FR-38: nếu agent không ghi summary.md, DevMap tự thêm câu hỏi + câu trả lời của phiên vào summary.md để phiên sau vẫn có ngữ cảnh.

## D-37 Vai, trạng thái và tự chạy kiểm chứng

- Không chọn vai thì: Sẵn sàng / Đang triển khai → Dev, còn lại → SA. Dev chỉ chạy ở hai trạng thái đó. SA ở "SA kiểm chứng" luôn là phiên kiểm chứng.
- Trước phiên: SA ở "Mới" → "SA phân tích"; SA luôn fetch và cập nhật chỉ mục theo git diff (AIR-04/06); Dev luôn gọi `TicketGitService.start` (tạo worktree hoặc merge nhánh nền mới nhất, FR-24).
- Agent chỉ chuyển được: SA `awaiting_approval` (cần analysis.md + plan.md), `in_dev`, `awaiting_push`; Dev `sa_verify` (vẫn qua kiểm gate của D-28). Chốt giải pháp và push vẫn chỉ PMO (NFR-03).
- AIR-03: phiên Dev kết thúc ở "SA kiểm chứng" thì DevMap tự mở một phiên SA kiểm chứng. SA trả về Dev thì không tự chạy lại Dev (tránh vòng lặp tốn token); PMO hỏi Dev.

## D-38 Kiểm chứng (FR-43, AIR-14, FR-18, FR-11, AC-11)

- `verify_facts` tính không cần LLM: file đổi (đã và chưa commit); file không phải test mà tên (bỏ đuôi) không xuất hiện trong analysis.md/plan.md → "có thể lệch phạm vi"; chữ ký class/method trước/sau (trích lại bằng indexer từ commit nền và worktree) bị đổi/xoá → nơi gọi 1 tầng trong graph, và nếu nơi gọi là API thì cả service gọi API đó qua HTTP; endpoint bị xoá/đổi → service gọi (FR-18).
- SA chỉ quyết được sau khi ghi verify.md trong chính phiên kiểm chứng. Muốn "đạt" (`awaiting_push`) thì verify.md phải nêu đích danh mọi mục bị gắn cờ; ticket mở lại thì analysis.md phải có mã mục bugs/ mới nhất (ví dụ BUG-01) (FR-11). Không đạt thì DevMap từ chối, PMO không nhận "chờ xác nhận".
- Heuristic tên file là gần đúng: plan.md phải nêu tên file/class sẽ sửa (prompt SA yêu cầu). File test luôn được coi là trong phạm vi (FR-25).

## D-39 Chat, token và xoá ngữ cảnh (FR-39, FR-40, FR-45)

- `chat.json` trong folder ticket: tin PMO, tin agent (vai, ngữ cảnh đã dùng, các bước, câu trả lời, token). Chỉ để PMO đọc lại; giữ lại khi Done như tài liệu. Mỗi bước được phát qua SSE `agent`.
- Token mỗi câu = vào (input + cache đọc + cache ghi) + ra, lấy từ dòng `result` của Claude Code; cộng dồn theo ticket và dự án từ các chat.json.
- Nhật ký đầu vào của mỗi phiên (system prompt, prompt, mọi kết quả công cụ, đã che) ở `~/.devmap/sessions/<dự án>/<ticket>/<n>.log`, xem được bằng nút "Đầu vào agent" (AC-10, AC-12). Ticket sang Done thì xoá cả thư mục đó (FR-45); mở lại thì ngữ cảnh dựng lại từ tài liệu.
- FR-28: cuối mỗi phiên Dev lưu commit hiện tại của từng worktree; phiên Dev sau thấy commit mới hoặc file chưa commit không do Dev → báo trong ngữ cảnh, ghi history.md, sinh lại changes.md.

## D-40 Che bí mật: chuỗi ghép từ không phải token

Luật "chuỗi ngẫu nhiên ≥ 32 ký tự" (D-14) che cả tên branch (`feature/NYX-9-them-hoan-tien-…`) và đường dẫn (`db/migration/V2__add_refund_column.sql`), phát hiện khi chạy thử thật.
Riêng luật đó bỏ qua giá trị gồm ≥ 3 đoạn nối bằng `/ - _ +` mà mọi đoạn là từ thường, Từ Hoa đầu, chữ HOA ≤ 10 ký tự, số, hoặc ≤ 3 ký tự. Token ngẫu nhiên có đoạn trộn hoa-thường-số nên vẫn bị che; các luật khác (IP, key=value, tiền tố…) không đổi.

## D-41 Nhật ký hành động (NFR-10)

- Mỗi dự án một file `<folder dữ liệu>/logs/audit.jsonl`, mỗi dòng một JSON: `at`, `actor` (PMO/SA/DEV/DEVMAP), `ticket`, `repo`, `service`, `rule`, `action`. Nội dung đã qua bộ che bí mật. Xem ở tab "Nhật ký" (lọc theo ticket) hoặc `GET /api/projects/<dự án>/audit`.
- Ba nguồn: (1) mọi dòng history.md của ticket (tạo, chuyển trạng thái, pull, commit, gate, push, duyệt file…) kèm repo và rule áp dụng; (2) mọi lời gọi công cụ MCP của agent, service suy ra từ đường dẫn file (`RuleService.serviceOf`), không ghi nội dung file/đoạn sửa; (3) mọi POST/PUT/DELETE thành công của PMO ngoài ticket (cấu hình, rule, convention, edge tay, quét chỉ mục, hàng đợi) qua `AuditFilter`. Request lỗi (≥ 400) và lệnh đọc không ghi.
- Ghi bằng sự kiện Spring (`AuditLog.Event`) từ các service đã có publisher, nên không đổi constructor. Đọc lại cả file khi xem; file lớn thì tách theo tháng (đánh dấu `ponytail:` trong code).

## D-42 Tiêu đề tab, biểu tượng, thông báo trình duyệt

- Tiêu đề: `(<số ticket chờ PMO>) <dự án> · <trạng thái>`; trạng thái ưu tiên: agent đang chạy (kèm mã ticket) → chờ PMO xác nhận → lỗi (phiên agent gần nhất của ticket lỗi) → DevMap. Trang chủ: `(<tổng chờ PMO>) DevMap`.
- Biểu tượng: chấm màu dự án, thêm chấm nhỏ xanh (chạy) / vàng (chờ PMO) / đỏ (lỗi). Dữ liệu từ `GET /api/projects/<dự án>/agents`, làm mới theo SSE `task`/`agent`.
- Thông báo trình duyệt khi ticket sang Chờ PMO chốt / Chờ PMO xác nhận, khi phiên agent xong hoặc lỗi; chỉ khi tab đang ẩn; `tag` theo dự án/ticket nên nhiều tab cùng dự án không chồng thông báo. Bấm vào: focus đúng tab, mở đúng ticket. Quyền thông báo xin bằng nút "Bật thông báo" (trình duyệt yêu cầu thao tác người dùng).
- Đóng tab không dừng agent (agent chạy trong `devmap serve`). Ctrl+C khi còn phiên chạy hoặc chờ lượt: in cảnh báo, Ctrl+C lần nữa trong 10 giây mới tắt.

## D-43 Chạy hàng đợi (AC-04, FR-07)

Nút "Chạy hàng đợi": Dev làm lần lượt các ticket Sẵn sàng theo thứ tự PMO xếp. Ticket sau chỉ bắt đầu khi ticket trước đã rời triển khai (SA kiểm chứng đạt → chờ push, hoặc Done). Ticket trước lỗi, bị SA trả về Dev, hoặc Dev dừng giữa chừng thì hàng đợi tự dừng để PMO xử lý. Trạng thái chạy chỉ ở bộ nhớ: khởi động lại `serve` thì bấm lại. Các ticket không nằm trong hàng đợi vẫn chạy song song như cũ (worktree riêng).

## D-44 Gate của ticket chỉ chặn vi phạm tách lớp trong file ticket sửa

Phát hiện khi chạy trọn luồng với Claude Code thật: vi phạm có sẵn ở nhánh nền (`OrderReportController`, cài cho AC-10) làm gate của mọi ticket ở order-service không bao giờ đạt. Dự án thật có nợ kỹ thuật cũ cũng sẽ bị như vậy.
Gate của ticket giờ chỉ chặn vi phạm trong file ticket đã đổi so với nhánh nền (commit + chưa commit); vi phạm có sẵn vẫn liệt kê trong tests.md ("không chặn, nên làm ticket riêng"). `devmap rules check` vẫn kiểm cả repo. AC-10 ("một thay đổi gọi thẳng Controller → Repository bị chặn") giữ nguyên.

## D-45 Sửa sau khi chạy thật (Phase 6)

- SA không ghi được plan.md khi ticket đã qua cổng chốt (Sẵn sàng trở đi): lần chạy thật, SA kiểm chứng đã tự thêm file lệch vào plan.md để hợp thức hoá. Lệch plan thì ghi verify.md và trả về Dev; đổi plan thì PMO yêu cầu phân tích lại.
- Thêm công cụ `delete_file` cho Dev (cùng kiểm tra đường dẫn và file bí mật): lần chạy thật Dev chỉ làm rỗng được file cần xoá.
- Ghi chú trước phiên Dev tách "Commit PMO tự làm" (chắc chắn của PMO) và "File chưa commit (phiên Dev trước để lại hoặc PMO sửa tay)": trước đây file chưa commit của chính Dev bị ghi là của PMO.
- `samples/shop/*/.gitignore` có `target/`: không có thì output build của gate thành "file chưa commit".

## D-46 Gõ `devmap` là mở giao diện

- `devmap` không tham số chạy `serve` và mở trình duyệt đúng link có token (`--no-open` để không mở). SRS ghi `devmap serve`; lệnh đó vẫn giữ nguyên.
- Launcher `bin/devmap.cmd` (Windows) và `bin/devmap` (macOS/Linux): tìm `devmap.jar` cạnh script, không có thì `../target/devmap.jar`. Thêm `bin/` vào PATH là gõ được `devmap` ở mọi nơi. Tuỳ chọn JVM qua biến `DEVMAP_OPTS`.
- Khi chạy, link có token được ghi vào `~/.devmap/serve.url` (xoá khi tắt). Gõ `devmap` lần nữa trong lúc server đang chạy thì chỉ mở lại link đó, không báo lỗi trùng cổng. Token vẫn đổi mỗi lần chạy (NFR-08); file nằm trong thư mục người dùng giống các dữ liệu khác của `~/.devmap`.
- NFR-09: DevMap không giữ khoá nào; khoá API do Claude Code giữ, quyền Git do git credential manager của máy giữ (fetch/push đi qua git CLI).

## D-47 Chọn folder dữ liệu, dọn folder thừa, bỏ `--git`
PMO yêu cầu bỏ tuỳ chọn khởi tạo folder dữ liệu thành git repo (khác CLAUDE.md §5.4): mỗi service đã có git riêng.
Trình duyệt không trả đường dẫn tuyệt đối nên nút **Chọn…** gọi `POST /api/folders/pick`: server (cùng máy, chỉ nghe 127.0.0.1) mở hộp thoại chọn folder của hệ điều hành —
Windows: hộp thoại kiểu Explorer (`IFileOpenDialog`, qua PowerShell `-EncodedCommand`, `src/main/resources/pick-folder.ps1`); macOS: `osascript choose folder`; Linux: `zenity`.
Chỉ khi PMO chọn xong (không phải khi gõ tay hay bấm Huỷ) form liệt kê (chỉ xem) folder con của folder dữ liệu và dự án nào đang dùng. PMO yêu cầu bỏ nút xoá folder: DevMap không xoá gì trên đĩa ở đây.

## D-48 Folder dự án và quét service
Form "Thêm dự án" có ô **Folder dự án** = folder cha chứa các repo service. Chỉ sau khi PMO chọn folder trong hộp thoại hệ điều hành, DevMap gọi `GET /api/repos/scan`:
folder là repo git thì lấy chính nó, không thì lấy các folder con trực tiếp là repo git; nhánh nền mặc định là nhánh đang checkout (detached thì `main`), service tự phát hiện. Quét không ghi gì.
Nút **Bỏ khỏi DevMap** (ở form và ở Cấu hình dự án) chỉ bỏ repo khỏi config.yml/danh sách, không bao giờ xoá file trên máy.

## D-49 Graph như canvas, tạo ticket là gửi SA, ô token & quota
- **Graph**: thanh công cụ zoom +/−, Vừa khung, chọn bố cục (tự chọn/lực đẩy/cây theo tầng/đồng tâm/vòng tròn/lưới), Sắp xếp lại; zoom tới 4×; Shift+kéo chọn nhiều; nhấp node làm mờ phần không nối trực tiếp; nhãn tự ẩn khi thu nhỏ. Vị trí node PMO kéo được nhớ theo từng góc nhìn trong `localStorage` của trình duyệt (chỉ là tiện ích, mất cũng không sao). Hộp "Bước này làm gì?" giải thích quét → nối → xem → dùng.
- **Tạo ticket**: form có ô "Gửi agent SA phân tích…" tích sẵn; tạo xong DevMap mở ngay một phiên SA (như PMO hỏi, chuyển Mới → SA phân tích). API `POST /tasks` chỉ làm vậy khi gửi `analyze: true`, để script/CLI không vô tình tốn token.
- **Token & quota** (FR-40 mở rộng): ô trên thanh đầu trang dự án hiện token hôm nay, cộng dồn dự án, chi phí ước tính và quota tài khoản. Quota lấy từ sự kiện `rate_limit_event` mà Claude Code stream (`status`, `rateLimitType`, `resetsAt`, `utilization`); DevMap giữ bản mới nhất theo từng loại trong bộ nhớ, khởi động lại thì hiện lại sau phiên agent kế tiếp. Dùng API key thì Claude Code không gửi quota.

## D-50 Tuỳ chọn push thẳng vào nhánh nền, tab Câu hỏi chờ PMO
- **Push thẳng** (PMO yêu cầu, khác FR-30 "không cấu hình bỏ được"): ở cột phải, dòng Branch có ô "Code và push thẳng vào nhánh nền (không tạo branch)", lưu `direct` trong `dev.json`. Chỉ PMO bật được (`PUT /dev/direct`) và chỉ trước khi có worktree; có worktree rồi thì khoá. Khi bật: worktree vẫn tách riêng nhưng `--detach` tại nhánh nền (không checkout branch nào, repo của PMO giữ nguyên), push `commit:refs/heads/<nhánh nền>` sau khi PMO xác nhận, bỏ qua kiểm tra branch bảo vệ chỉ cho ticket này. Quality gate, SA kiểm chứng, xác nhận push và cấm force-push vẫn giữ; nhánh nền đi trước thì push bị từ chối (không fast-forward), PMO bấm pull nhánh nền rồi làm lại.
- **Tab Câu hỏi chờ PMO**: SA ghi câu hỏi làm rõ dưới heading `## Câu hỏi chờ PMO` của summary.md (sa.md đã quy định rõ). Khi mục này có câu, ticket hiện tab đầu tiên "Câu hỏi chờ PMO (n)" màu cam, mở mặc định; mỗi câu một ô trả lời, "Gửi câu trả lời" mở một phiên agent mới với các cặp câu hỏi → trả lời (FR-13, FR-37). SA xoá câu đã trả lời khỏi summary.md nên tab tự mất khi hết câu.

## D-51 Sửa code thẳng trong repo service, Dev tự triển khai, trạng thái và thông báo
PMO yêu cầu (đợt góp ý 2026-10-31):
- **Code sửa thẳng trong repo của service** (khác NFR-07 "mỗi ticket một git worktree"): "Triển khai"/"Pull nhánh nền" checkout branch của ticket ngay trong repo (`git checkout [-b]`), rồi merge nhánh nền mới nhất. Từ chối khi repo còn file chưa commit, hoặc khi ticket khác đang triển khai/SA kiểm chứng trên repo đó (mỗi repo một ticket đang làm). Ticket chờ push không giữ checkout: commit của nó đọc từ ref của branch (`refs/heads/<branch>`), không từ HEAD; commit và quality gate từ chối nếu repo đang ở nhánh khác. Chế độ push thẳng: checkout chính nhánh nền. Ticket cũ còn worktree ở `~/.devmap/worktrees` thì worktree sạch được gỡ (`git worktree remove`), branch giữ nguyên. `ponytail:` song song nhiều ticket trên cùng repo cần quay lại worktree.
- **Dev tự triển khai**: ticket Sẵn sàng có nút chính "Triển khai" (và ▶ ở từng ticket trong hàng đợi, nút "Dev triển khai theo tài liệu" khi đang triển khai): `POST /tasks/{id}/implement` mở phiên Dev với yêu cầu "Triển khai theo plan.md đã chốt"; Dev xong (`sa_verify`) thì phiên SA kiểm chứng tự chạy như trước.
- **Rà soát nhánh nền trước khi code** (AIR-04 mở rộng): trước phiên Dev, DevMap so commit nền mới với commit lần pull trước của ticket (lần đầu: commit chỉ mục mà SA đã phân tích), đưa danh sách commit và file mới vào ngữ cảnh; dev.md yêu cầu rà soát với plan.md và ghi `## Rà soát nhánh nền` trong summary.md, ảnh hưởng làm sai plan thì nêu để SA/PMO cập nhật (Dev không tự đổi phạm vi).
- **Bớt quét lại mỗi câu hỏi**: phiên SA chỉ fetch và cập nhật chỉ mục cho repo của ticket (chưa có repo thì mọi repo), ghi một dòng khi đã mới nhất. Bảng "Service ảnh hưởng" chỉ dựng ở lần phân tích đầu; các câu sau dùng lại bảng trong tài liệu, chỉ tra graph cho điểm mới (sa.md, nhiệm vụ trong prompt).
- **Chọn repo**: cột phải chỉ hiện các service SA xác định (`set_repos`); service khác của dự án nằm trong mục thu gọn để PMO thêm khi cần.
- **Ponytail luôn bật**: plugin Claude Code của máy không chạy trong phiên agent (DevMap dùng `--setting-sources project` và system prompt riêng), nên quy tắc ponytail rút gọn nằm ở `prompts/ponytail.md`, ghép vào system prompt tĩnh của SA và Dev (được cache, gần như không tốn thêm token).
- **Trạng thái trên tab và danh sách**: `GET /agents` trả thêm `working` (ticket → SA/DEV/VERIFY) và `questions` (ticket → số câu chờ PMO). Tiêu đề tab: "(số việc chờ PMO) dự án · SA đang soạn tài liệu (FEAT-001) +1"; chấm trên icon và nhãn màu ở danh sách/ticket: SA xanh dương, Dev tím, SA kiểm chứng xanh ngọc, cần PMO vàng, lỗi đỏ. Ticket đang chạy có thanh tiến trình trên đầu (vai trò, số bước, bước mới nhất).
- **Thông báo hệ điều hành**: hiện khi trang không được focus (trước đây chỉ khi tab bị ẩn), gồm cả khi agent ghi câu hỏi mới cho PMO; thông báo cần PMO quyết định/trả lời ở lại tới khi bấm, bấm vào mở ticket (tab Câu hỏi mở mặc định).
- **Ghi file trên Windows**: lỗi "Không ghi được …chat.json.tmp -> chat.json" do Windows không cho thay một file đang có người mở (UI đọc chat.json trong lúc agent ghi từng bước). Mỗi lần ghi dùng file tạm riêng, thử thay vài lần, rồi ghi đè tại chỗ; các hàm đọc JSON/YAML dùng `Files.readAllBytes` (giữ file rất ngắn).
- **Gate chạy được trên máy thiếu công cụ** (log Dev FEAT-001): lệnh `mvn …`/`gradle …` tự đổi sang `mvnw`/`gradlew` khi service có wrapper; lệnh không tìm thấy (mã 9009/127) kèm gợi ý cài công cụ hoặc sửa lệnh ở trang Quy tắc. Gate chạy với `CI=true` để test runner không ở chế độ watch. Wrapper gọi bằng đường dẫn tường minh (`.\gradlew` trên Windows vì `NoDefaultCurrentDirectoryInExePath` làm `cmd` bỏ qua thư mục hiện tại; `sh ./gradlew` trên Unix để không phụ thuộc bit thực thi). Wrapper hỏng (thiếu `gradle-wrapper.jar`/`maven-wrapper.properties`, không tải được bản phân phối, không tìm thấy) thì gate tự chạy lại cùng lệnh bằng `gradle`/`mvn` cài sẵn; máy không có thì báo rõ file wrapper cần sửa hoặc công cụ cần cài.
  Bản dự phòng ưu tiên bản phân phối cài sẵn **cùng major** với `distributionUrl` của wrapper, lấy bản mới nhất, tìm trong cache của
  wrapper (`~/.gradle/wrapper/dists` hoặc `$GRADLE_USER_HOME`, `~/.m2/wrapper/dists`) và `~/.devmap/tools`; không có mới dùng
  `gradle`/`mvn` trên PATH. Cùng major thì vẫn chạy được build script của repo, còn minor mới hơn thì chạy được trên JDK mới hơn
  (repo đặt Gradle 7.2 không khởi động được trên JDK 19; Gradle 7.6 thì được, Gradle 8 dễ vỡ plugin Spring Boot 2.x). Không sửa repo,
  không cần cấu hình theo repo; muốn thêm bản nào thì giải nén vào `~/.devmap/tools`.
- **Preset `node`** (khác CLAUDE.md §5.9 "ESLint cho JS/TS"): `npm run lint --if-present`, `npm run build --if-present`, `npm run test --if-present -- --watch=false` thay cho `npx eslint .`/`npm test`. Repo chưa có cấu hình ESLint vẫn được kiểm biên dịch, không phải thêm file vào repo; ESLint chạy khi repo có script `lint`. Repo không có test nào thì PMO tắt `unit_test` cho service đó ở trang Quy tắc.
- **`git_diff` có tham số `commit`**: Dev/SA xem đúng một commit (commit PMO, commit mới của nhánh nền) qua `git show`, mã commit chỉ nhận 7–40 ký tự hex, file bí mật bị bỏ như diff thường. Phiên code thẳng trên nhánh nền ghi rõ ở đầu ngữ cảnh thay vì tên branch ticket; công cụ `commit` trả cả tên nhánh.

## D-52 Đồng bộ dữ liệu giữa nhiều máy (FR-46 → FR-57, `docs/PROMPT_SYNC.md`, chi tiết ở `docs/CHANGE-SYNC.md`)
PMO yêu cầu (khác D-47 "không khởi tạo git cho folder dữ liệu"): **folder dữ liệu gốc** (cha của `shop/`, `nyxhub/`…) là một repo git private riêng, DevMap tự commit/pull/push.
- **Cấu hình máy** `~/.devmap/workspaces.yml` thêm `data_dir` (folder gốc đang đồng bộ), `machine` (tuỳ chọn, mặc định tên máy), `sync.auto_push` (mặc định `true`), `repos` (khoá → đường dẫn local). Khoá = remote đã chuẩn hoá (`github.com/acme/order-service`); repo không có remote dùng `<dự án>/<tên repo>`.
- **config.yml** chỉ còn `name`, `remote`, `base_branch`, `services` của repo; `path` chỉ tồn tại trong bộ nhớ/API, ghép từ `workspaces.yml` khi đọc. Mọi chỗ dùng đường dẫn repo đi qua `RepoConfig.dir()`: repo chưa có đường dẫn trên máy này báo lỗi rõ thay vì NPE.
- **Migrate** (FR-52) chạy trong `ProjectService` khi đọc một config.yml còn `path`: đọc `origin`, ghi `remote`, chuyển `path` sang `workspaces.yml`, sao lưu `config.yml.bak` (chỉ lần đầu), log một dòng. Lần sau không còn `path` nên không chạy lại.
- **Git**: JGit cho thao tác cục bộ (init, status, add, commit, đọc các stage khi xung đột); git CLI cho fetch/rebase/push/clone để dùng git credential manager (token nằm trong kho khoá của hệ điều hành, không vào file hay URL). URL remote có `user:mật khẩu@` bị từ chối.
- **Tự commit** (FR-47): một luồng nền quét `git status` mỗi 3 giây; danh sách file đổi (kèm thời điểm sửa, kích thước) đứng yên qua một nhịp thì commit, nên các lần ghi liên tiếp trong vài giây gom thành một commit. Message suy từ đường dẫn: `data(shop/NYX-231): cập nhật analysis.md`. Không cần móc vào từng chỗ ghi file; ghi từ CLI cũng được commit khi `serve` chạy hoặc khi gõ `devmap sync`.
- **Lọc bí mật trước commit**: chạy lại `SecretMasker` (kèm `secrets.allow` của dự án) từng dòng của file đổi; có dòng bị che → không commit, trạng thái Lỗi, báo `file:dòng (loại)`, không ghi giá trị ra log. File bí mật theo tên (`SecretFiles`) cũng chặn.
- **Pull** = `fetch` + `rebase --autostash` lên `origin/<nhánh>`. Xung đột: bản đã có trên remote giữ ở file chính, bản của máy này ghi thành `<tên>.conflict-<máy>.<đuôi>` cạnh đó, rồi `rebase --continue` (rỗng thì `--skip`); quá 50 vòng thì `rebase --abort` (không mất gì). `.devmap-lock.json` và `.gitignore` xung đột thì lấy bản remote. Ticket có file `*.conflict-*` = "Có xung đột"; PMO chọn/ghép ở giao diện, lưu xong file xung đột bị xoá.
- **Khoá mềm** (FR-53): `.devmap-lock.json` (máy, từ lúc, heartbeat) nằm trong repo, heartbeat 60 giây kèm pull. Khoá máy khác còn hạn (≤10 phút) → chế độ chỉ xem cho tới khi PMO bấm "Chiếm quyền". Chế độ chỉ xem: mọi request ghi (trừ `/api/sync/**`) trả 423, không tự commit, vẫn pull. Máy bị chiếm quyền thấy ở nhịp heartbeat kế tiếp. "File khoá tạm" của FR-50/AC-19 là `*.lock`, `*.tmp`, không phải `.devmap-lock.json`. `ponytail:` tắt `serve` không nhả khoá, chờ hết hạn 10 phút.
- **auto_push=false**: không push gì tự động (cả heartbeat), trạng thái "Có thay đổi chưa đẩy", thẻ xác nhận "Đẩy lên remote".
- **Không đồng bộ** (FR-50): `.gitignore` sinh sẵn loại `graph/`, `logs/`, `cache/`, `sessions/`, `*.tmp`, `*.lock`, `*.log`, `*.bak`. `chat.json` của ticket vẫn đồng bộ (đã che bí mật, là lịch sử hỏi đáp PMO cần ở máy kia); phiên agent nằm ở `~/.devmap/sessions`, ngoài folder dữ liệu.
- **Dự án mới từ máy khác**: sau mỗi lần pull/clone, folder con có `config.yml` chưa đăng ký được tự đăng ký.
- **Chuyển ticket** (FR-55): hai bước, PMO xác nhận là bước push. Commit WIP đi qua `commit()` sẵn có (kiểm phạm vi, file bí mật), push không force vào branch ticket; ticket push thẳng nhánh nền (D-50) không chuyển được. `handoff` (máy, lúc, repo/branch/commit) ghi vào đầu task.md. Máy B: "Tiếp tục trên máy này" fetch, checkout branch tại đúng commit trong repo service (D-51: không worktree), xoá `handoff`. Lệnh `devmap ticket handoff <mã>` (`ticket` là tên khác của `task`; `--project` khi trùng mã giữa các dự án).
- **Cảnh báo remote public**: GitHub/GitLab trả 200 cho API repo khi không đăng nhập = public; chỉ cảnh báo.

## D-53 Đồng bộ theo từng dự án (thay phần "folder dữ liệu gốc là một repo" của D-52)
PMO yêu cầu: cấu hình đồng bộ riêng cho từng dự án, không chung.
- **Mỗi folder dữ liệu dự án** (`D:/devmap-data/shop/`) là một repo git private riêng: remote riêng (`.git/config` của folder đó), khoá `.devmap-lock.json` riêng, `.gitignore` riêng. Đường dẫn trong repo tính từ folder dự án (`tasks/<mã>/analysis.md`); message commit vẫn `data(shop/NYX-231): …`, heartbeat là `data(shop/lock): …`.
- **auto_push theo dự án**: `projects[].auto_push` trong `~/.devmap/workspaces.yml`; không ghi thì dùng `sync.auto_push` của máy (mặc định `true`). `data_dir` ở đầu file chỉ còn là folder gốc mặc định khi clone/nhập zip.
- **Trạng thái, khoá, chỉ xem theo dự án**: `SyncService` giữ một trạng thái mỗi dự án; nhịp nền 3 giây đi qua mọi dự án đã bật. Dự án A bị máy khác giữ khoá chỉ chặn ghi vào `/api/projects/A/**` (trừ `/api/projects/A/sync/**`); dự án khác và trang chủ vẫn sửa được. Sự kiện SSE `sync` chỉ tới tab của dự án đó và trang chủ.
- **API**: `GET /api/sync` = trạng thái mọi dự án (trang chủ); `POST /api/sync/clone {remote, path}` clone một dự án vào `<path>/<tên trong config.yml>` rồi đăng ký; còn lại dưới `/api/projects/{tên}/sync/…` (`now`, `pull`, `push`, `lock/take`, `lock/view`, `auto-push`, `init`, `conflicts`, `conflicts/resolve`).
- **CLI**: `devmap sync <dự án>`, `devmap data init-sync <dự án> <remote>`, `devmap data clone <remote> [folder gốc]`.
- **Giao diện**: thanh đồng bộ ở trang dự án là của dự án đó; bật đồng bộ và auto push ở **Cấu hình dự án**; trang chủ hiện nhãn trạng thái cạnh từng dự án và form **Clone dự án từ repo dữ liệu** cho máy mới.
- `ponytail:` repo gốc kiểu D-52 (đã init ở folder cha) không được migrate tự động: nó ngừng đồng bộ; bật lại từng dự án ở Cấu hình dự án (mỗi dự án một remote mới). Xoá `.git` của folder cha nếu không dùng nữa.
- **Remote còn layout D-52** (dự án nằm ở `<tên>/` trong repo, task không hiện vì DevMap đọc `tasks/` ở gốc): sau mỗi pull và khi clone, `<tên>/` có `config.yml` của đúng dự án thì được chuyển lên gốc rồi commit, đẩy lại. File gốc đã có mà khác nội dung thì giữ bản gốc, bản lồng thành `*.conflict-<máy>.*` để PMO chọn ở giao diện xung đột. File không đồng bộ (`graph/`, `logs/`…) ở lại chỗ cũ. Máy khác đang giữ khoá thì không chuyển (chỉ xem không commit), chờ "Chiếm quyền". Repo D-52 chứa nhiều dự án: clone báo lỗi nêu tên các dự án.
- **Xung đột ở file cấp dự án** (`config.yml`, `conventions.md`, `project.md`, không thuộc ticket nào): xử lý ở màn `#conflicts` của trang dự án, mở từ danh sách xung đột trong thanh đồng bộ. Bản ghép của file YAML phải đọc được và không trùng khoá, nếu không bị từ chối, vì `config.yml` hỏng thì dự án không mở được.
- **Clone vào path khác trên máy đã có dự án**: đăng ký trỏ sang folder vừa clone (giữ `auto_push`), folder cũ không bị xoá và được nêu trong cảnh báo.

## D-54 Không hiện giao diện cũ sau khi cập nhật DevMap
Máy khác clone + `setup.cmd` vẫn thấy giao diện cũ. Nguyên nhân có thể: trình duyệt dùng lại JS/CSS đã cache cho `localhost:7070`; một `devmap serve` cũ còn chạy và `devmap` mở lại link của nó; `bin\devmap.jar` cũ hoặc thư mục DevMap khác nằm trước trên PATH.
- Server gửi `Cache-Control: no-cache` cho file tĩnh (`spring.web.resources.cache.cachecontrol.no-cache`): trình duyệt luôn hỏi lại (304 nếu không đổi).
- `~/.devmap/serve.url` thêm dòng 2 = bản đang chạy (đường dẫn jar + thời điểm build). `devmap` thấy server đang chạy là bản khác → báo, không mở, trả mã 1.
- Launcher ưu tiên `target/devmap.jar` (bản vừa build) hơn `bin/devmap.jar`; `setup.cmd` luôn `clean package` khi có `pom.xml` và cảnh báo `devmap.cmd` khác trên PATH.

## D-55 Báo bug / Bổ sung logic tự chạy SA
Trước đây mở lại ticket chỉ đổi trạng thái và ghi `bugs/`, chat không có gì nên PMO tưởng chưa nhận.
- Mở lại xong DevMap tự mở một phiên SA như câu hỏi của PMO: mô tả (đã che, đã làm sạch) hiện trong chat với tiền tố "Báo bug:"/"Bổ sung logic:", giao diện chuyển sang tab Chat và hiện thanh tiến trình. Không có tuỳ chọn tắt: PMO đã chủ động báo.
- Đang có phiên chạy trên ticket thì từ chối trước khi mở lại, tránh ticket đã mở lại mà không phiên nào xử lý.

## D-56 Đóng hết tab thì tắt DevMap
PMO yêu cầu tắt hoàn toàn DevMap khi đóng tab trình duyệt.
- **Nhận biết tab**: mỗi tab giữ một luồng SSE `/api/events`. Server ghi comment `ping` vào mọi luồng mỗi 5 giây; ghi lỗi nghĩa là tab đã đóng. Không dùng `beforeunload`/`sendBeacon` vì sự kiện đó cũng chạy khi tải lại trang và không chạy khi trình duyệt crash; không để tab tự gửi heartbeat vì trình duyệt làm chậm timer của tab nền.
- **Điều kiện tắt**: đã từng có tab, hiện không còn tab nào, không có agent hay quét chỉ mục đang chạy, kéo dài 15 giây kể từ nhịp ping cuối còn thấy tab, tức tắt sau khi đóng tab khoảng 10–25 giây (đủ cho tải lại trang, chuyển trang). Chưa có tab nào thì không tắt, kể cả `--no-open`.
- **SRS "Đóng tab không dừng agent" vẫn giữ**: còn agent thì server chờ xong mới tắt.
- `devmap serve --keep-running` tắt tính năng này.
- `ponytail:` trình duyệt tự giải phóng tab nền (ví dụ Memory Saver của Chrome) cũng đóng luồng SSE; nếu đó là tab DevMap duy nhất thì server tắt, chạy lại `devmap` hoặc dùng `--keep-running`. Khoá đồng bộ vẫn chờ hết hạn 10 phút như mọi lần tắt `serve` (D-52).

## D-57 Nút "Dev triển khai" / "Tạm dừng triển khai"
PMO giữ phương án chốt xong vào hàng đợi chờ Dev, đổi câu chữ và đồng bộ nút (thay tên nút ở D-43, D-51).
- Một cặp nhãn ở mọi nơi: "Chạy hàng đợi" và "Triển khai (…)" và "Dev triển khai theo tài liệu" đều thành **Dev triển khai**; "Dừng hàng đợi" thành **Tạm dừng triển khai**. Trạng thái `in_dev` đổi thành "Đang triển khai" để khỏi trùng tên nút.
- Khi hàng đợi đang chạy: ticket Sẵn sàng và ticket hàng đợi đang làm hiện "Tạm dừng triển khai" thay cho nút bắt đầu, ▶ ở khung hàng đợi ẩn đi. Hàng đợi tắt: ▶ hoặc "Dev triển khai" trên trang ticket làm riêng ticket đó.
- Tạm dừng vẫn như D-43: không ngắt phiên đang chạy (DevMap chưa có lệnh dừng phiên agent), chỉ không bắt đầu ticket kế tiếp; giao diện ghi rõ điều này. Ticket chạy riêng ngoài hàng đợi không có nút tạm dừng.
- Giao diện: nút chính và phụ trong `.actions` và khung hàng đợi cùng cỡ; khung hàng đợi gồm tiêu đề kèm số ticket, nút rộng hết cột, một dòng giải thích, rồi danh sách có ▶ ↑ ↓ thẳng cột bên phải.

## D-58 Cột giữa chỉ còn chat, mục Code thành tab, sửa nhảy scroll
- Cột giữa mở mặc định chỉ có Chat. Mục "Code" (commit, file, diff, form commit) chuyển thành tab "Code", chỉ có khi ticket đã có repo làm việc. Thẻ xác nhận push/bàn giao vẫn hiện ở cột giữa, chỉ khi PMO bấm nút đó.
- Quality gate nằm ở cột phải: dòng "Quality gate" hiện kết quả từng repo kèm liên kết mở tab Code; khi đang triển khai, nút "Chạy quality gate" đứng ngay dưới "Dev triển khai" và báo đang chạy.
- **Nhảy scroll**: mỗi lần làm mới, `renderTask` xoá cột giữa rồi mới tải lại tab nên cột ngắn đi và trình duyệt kéo scroll về đầu. Giờ tab được dựng xong ngoài trang rồi thay một lần; lần làm mới cũ hơn bị bỏ qua. Chat chỉ tự xuống cuối khi PMO đang ở cuối, tin đã xong giữ nguyên phần tử nên bước đã mở không bị đóng.

## D-59 dev.json đồng bộ giữa các máy, ticket mở lại chỉ gate repo đang làm
Lỗi "repo đang ở nhánh null": `dev.json` đi theo folder dữ liệu nên giữ đường dẫn repo của máy kia; ticket mở lại chỉ còn một repo nên "Pull nhánh nền" không ghi lại đường dẫn repo cũ, còn gate vẫn chạy mọi repo trong `dev.json` và dừng ở đó.
- Đọc `dev.json` qua `TaskService.devState`: đường dẫn không có trên máy này thì dùng đường dẫn repo của máy này (`workspaces.yml`); đường dẫn có thật (worktree cũ của máy này) giữ nguyên.
- Gate chỉ chạy repo trong `repos` của ticket, cùng phạm vi với cổng sang `sa_verify`, và kiểm nhánh mọi repo trước khi chạy bước nào. Repo ra khỏi ticket mà đã push ở vòng trước thì "Xác nhận push" bỏ qua; repo ra khỏi ticket mà chưa từng push vẫn bị chặn như cũ để không mất commit.
- `prompts/dev.md`: commit trước, gate sau. Thứ tự cũ không đạt được vì gate chỉ tính khi đã commit hết và phải đúng commit hiện tại.

## D-60 Gate tự cài thư viện Node khi repo chưa có node_modules
Lỗi "'ng' is not recognized": repo vừa clone hoặc worktree mới không có `node_modules`, `npm run build` không thấy `ng`. Agent Dev không có shell nên ticket kẹt ở `in_dev` tới khi PMO cài tay.
- Repo có `package.json`, không có `node_modules`, có lockfile: gate thêm bước `deps` trước các lệnh: `npm ci`, `pnpm install --frozen-lockfile` hoặc `yarn install --frozen-lockfile`. Các lệnh này không sửa lockfile nên gate không tạo thay đổi chưa commit. Gate vốn đã chạy script của repo nên không mở rộng phạm vi tin cậy.
- Không có lockfile thì không tự cài, vì `npm install` sẽ sinh file mới trong repo (và package trong monorepo cài ở thư mục gốc). Khi đó lệnh lỗi kèm gợi ý thiếu `node_modules`. `npm run` báo thiếu lệnh bằng mã thoát 1 nên gợi ý cũ theo mã 9009/127 không bắt được.

## D-61 Biểu tượng khay và thông báo Windows (FR-58 → FR-70)
Theo `docs/PROMPT_TRAY.md`; tóm tắt để cập nhật SRS ở `docs/CHANGE-TRAY.md`. Package `com.devmap.tray`.
- **Thay đổi D-56**: có biểu tượng khay thì đóng hết tab **không** tắt server, vì FR-63/AC-26 cần thông báo khi trình duyệt đã đóng; tắt bằng menu **Thoát DevMap** hoặc Ctrl+C. Không có khay (hoặc `--no-tray`) thì D-56 giữ nguyên, nếu không sẽ không còn cách nào thấy server đang chạy.
- **`DevMap.cmd` nằm ở thư mục gốc repo, không ở `bin/`**: tên file Windows không phân biệt hoa thường, đặt trong `bin/` sẽ đè launcher CLI `bin/devmap.cmd`. Launcher CLI vẫn dùng `java`, `devmap serve` trong terminal cũng có biểu tượng.
- **Lấy sự kiện bằng so sánh trạng thái, không đọc từng sự kiện SSE**: các sự kiện Spring vốn nuôi SSE chỉ đánh dấu "có thay đổi"; một luồng nền đọc lại ticket và so với lần trước. `AgentProgress` phát khi phiên chưa rời `busy` nên đọc ngay lúc đó sẽ thấy sai trạng thái. Nhờ so sánh, ticket chỉ đứng yên ở trạng thái chờ hoặc agent xong một bước không bật popup, và việc đã chờ từ trước khi khởi động chỉ được đếm. Hệ quả: dữ liệu kéo từ máy khác làm ticket sang trạng thái chờ cũng báo. Gate không đạt thêm sự kiện `GateFailed` vì không đổi trạng thái ticket.
- **Việc chờ** = ticket ở `awaiting_approval`/`awaiting_push` hoặc còn câu hỏi trong `summary.md`. Lỗi không cộng vào số mà là dấu lỗi. Nhiều trạng thái cùng lúc: số > lỗi > agent chạy, vì chỉ vẽ được một dấu trên icon 16 px.
- **Link từ khay**: mã ngẫu nhiên dùng một lần, sống 60 giây, tạo đúng lúc bấm (`?once=`). `TokenFilter` đổi mã lấy cookie như link token rồi chuyển hướng, chỉ giữ `ticket`. Lần chạy đầu cũng mở trình duyệt bằng mã này; link có token chỉ còn in ở terminal và trong `serve.url`, không ghi vào file log khi chạy nền.
- **Phân biệt bấm toast và double-click icon**: AWT báo cả hai bằng cùng `ActionEvent`. Double-click đi kèm sự kiện chuột, bấm toast thì không, nên có sự kiện chuột trong 1 giây là bấm icon. Chỉ toast mới nhất mở được đúng ticket; bấm toast cũ trong Action Center có thể không có tác dụng do giới hạn của `displayMessage`.
- **Một phiên duy nhất**: khoá file `~/.devmap/serve.lock`, tự mất khi tiến trình chết. Phiên thứ hai gọi `POST /api/tray/open` bằng token trong `serve.url`, phiên đang chạy tự mở trình duyệt. Khác cổng cũng tính là cùng phiên (mỗi `devmap.home` một server). Bản khác đang chạy thì báo bằng hộp thoại vì `javaw` không có console.
- **Không báo đôi**: có khay thì trang web không bật thông báo trình duyệt và ẩn nút "Bật thông báo".
- **FR-65 "đang mở đúng ticket"**: tab báo ticket khi đổi trang, đổi độ hiển thị và mỗi 30 giây; server quên tab sau 90 giây không báo. "Hiển thị" theo `document.visibilityState`, nên tab đang mở nhưng bị cửa sổ khác che hoàn toàn có thể vẫn tính là đang xem, tuỳ trình duyệt.
- **Thoát từ menu**: nhả khoá đồng bộ (tối đa 15 giây, mất mạng thì khoá tự hết hạn 10 phút như cũ), dừng tiến trình con (agent, gate), gỡ icon. Ctrl+C và tự tắt theo D-56 không nhả khoá.
- **Log khi chạy nền**: `~/.devmap/logs/devmap.log`, quá 5 MB thì đổi thành `devmap.log.1` lúc khởi động.
- **Sửa thêm**: `ApiExceptionHandler.clientGone` bắt cả lỗi có nguyên nhân là `IOException`, nên JSON sai ở mọi API trả 200 rỗng. Giờ trả 400.
- `ponytail:` `DevMap.cmd` là file `.cmd` nên vẫn loé cửa sổ console rất ngắn trước khi `javaw` chạy; shortcut Khởi động cùng Windows trỏ thẳng `javaw` nên không loé. Muốn hết loé hẳn thì tạo shortcut tới `javaw` hoặc đóng gói jpackage. Toast dùng `displayMessage` nên tiêu đề ứng dụng và icon do Windows quyết định.

## D-62 Gate Gradle không đòi plugin, gate báo file chưa commit, git_diff xem được phần bị cắt
Từ log Dev MAINT-001.
- Preset Gradle đổi `checkstyleMain` thành `check -x test`: chạy công cụ phân tích tĩnh mà repo khai báo, repo không khai báo thì không lỗi. Bước này không còn tự biên dịch khi repo không có plugin; lỗi biên dịch do bước unit test bắt, nên tắt unit test thì gate Gradle không kiểm biên dịch.
- File chưa commit thành bước `uncommitted` của gate, có danh sách file. Trước đây chỉ ghi số lượng vào tests.md, còn công cụ trả cho agent vẫn báo "ĐẠT".
- `git_diff` có tham số `file`; diff dài hiện danh sách file ở đầu. Trước đây diff quá 40.000 ký tự bị cắt và không có cách xem tiếp.
- `commit` của agent vẫn gom mọi file (FR-26), vì gate cũng cần cây sạch nên commit chọn file không gỡ được kẹt. Prompt Dev yêu cầu không commit khi có file không phải agent sửa; lớp chặn sau là SA kiểm chứng file lệch phạm vi và PMO xác nhận push.

## D-63 Gate chạy đúng service ticket sửa, không bỏ app gốc, test Node không bị cờ watch làm hỏng
Từ log Dev FEAT-003: repo Node có thư mục Python `subswap/`, gate chỉ chạy ruff/pytest (máy chưa cài) và không chạy `npm test` của app, nên 19 test của ticket chưa được chạy lần nào.
- Phát hiện service: thư mục chỉ bị coi là aggregator (bỏ, thay bằng module con) khi bên trong có service **cùng loại** (parent pom, npm workspaces). App Node có thư mục Python vẫn là một service. Dự án đã khai báo bấm "Phát hiện service" ở Cấu hình dự án để cập nhật.
- Gate của ticket chỉ chạy service có file ticket sửa (file thuộc service sâu nhất chứa nó). Ticket chưa sửa file nào, hoặc `devmap rules check`, vẫn chạy mọi service. `ponytail:` một service dùng code của service khác cùng repo mà không có build chung sẽ không được gate lại; thêm khai báo phụ thuộc khi gặp.
- Preset `node` bỏ `-- --watch=false`: `node --test test/ --watch=false` coi cờ này là tên file nên luôn lỗi. Jest/Vitest đã tắt watch nhờ `CI=true`; gate chỉ thêm `--watch=false` khi script `test` là `ng test` (Karma không đọc `CI`).

## D-64 Gate chỉ đặt `CI=true` cho bước test
Từ log Dev FEAT-003: `npm run build` của app Electron trong gate gọi GitHub releases và nhận 401, còn PMO chạy tay thì đạt. Nguyên nhân: gate đặt `CI=true` cho mọi lệnh, electron-builder thấy CI nên tự publish (CRA cũng coi warning là lỗi khi có CI).
- `CI=true` chỉ đặt cho `unit_test`, `integration_test` (để Jest/Vitest không watch). Bước khác (deps, static, build) bỏ hẳn biến `CI`, kể cả khi DevMap được chạy trong môi trường có sẵn `CI`, để chạy giống shell của PMO.
- Không thêm lối PMO bỏ qua gate: gate là điều kiện in_dev → sa_verify. `ponytail:` thêm khi gặp lỗi môi trường không sửa được bằng cấu hình lệnh.

## D-65 PMO bỏ qua quality gate có ghi lý do
Gate có thể lỗi vì môi trường máy chạy DevMap (token, công cụ, cấu hình build) dù code của ticket đạt và PMO đã kiểm tay. Trước đây không có cách chuyển in_dev → sa_verify, kể cả PMO.
- Nút "Bỏ qua gate" ở mục các bước Dev (ticket in_dev, Dev không đang chạy). Bắt buộc ghi lý do; chỉ PMO; mọi repo của ticket phải có worktree và đã commit hết.
- DevMap ghi commit hiện tại của từng repo như commit đã qua gate (`gateHead`), nên push sau này đẩy đúng commit PMO đã duyệt; commit thêm sau đó vẫn phải qua gate. Lý do ghi vào `tests.md` (SA đọc khi kiểm chứng) và nhật ký (NFR-10), rồi tự mở phiên SA kiểm chứng.
- Prompt Dev: gate lỗi vì môi trường thì không sửa, báo PMO sửa lệnh gate hoặc bỏ qua gate.
- Bỏ qua một lần là đủ cho lỗi đó: mỗi lần gate rớt, DevMap nhớ các dòng lỗi (lỗi biên dịch/lint có tên file nguồn kèm dòng `symbol:`, test fail; bỏ số dòng/cột/thời gian) vào `dev.json` (`gateFailures`). PMO bỏ qua thì các dòng đó vào `waived`. Lần gate sau của ticket (Dev sửa tiếp, SA trả lại, vòng bug) rớt chỉ vì các lỗi đã bỏ qua thì tính là đạt, `tests.md` ghi "chỉ lỗi PMO đã bỏ qua"; có thêm lỗi mới, hoặc bước rớt mà không nhận ra dòng lỗi nào, thì vẫn rớt.

## D-66 PMO huỷ task: trạng thái "Đã huỷ" (`cancelled`)
SRS chỉ có đường Done qua "Xác nhận push". Ticket bị bỏ hoặc SA kết luận không cần sửa code thì không có cách kết thúc. Tách thành trạng thái riêng để không lẫn với ticket đã làm xong.
- Trạng thái thứ 9 `cancelled`, nằm ngoài luồng 8 trạng thái: chỉ vào bằng nút "Huỷ task" (`POST …/tasks/{id}/cancel`); chỉ ra bằng "Mở lại ticket" của PMO, về Mới (cổng PMO, ghi nhật ký). Tài liệu và plan cũ giữ nguyên, PMO chạy lại "Bắt đầu phân tích".
- Nút ở mục quyết định của PMO, mọi trạng thái trừ Done và Đã huỷ, khi không có agent đang chạy cho ticket (server cũng từ chối). Bắt buộc ghi lý do (đã che bí mật); chỉ PMO.
- Không kiểm tra push; ticket ra khỏi hàng đợi; lý do ghi vào nhật ký (NFR-10). Ngữ cảnh phiên bị xoá như Done (FR-45), không mở phiên agent mới, không đếm câu hỏi chờ, không hiện ở khay. Không "Báo bug"/"Bổ sung logic" (đó là cho ticket Done). Tài liệu, worktree và branch giữ nguyên, DevMap không xoá gì trên đĩa.

## D-67 Token chạy không còn trên URL
PMO chỉ chạy DevMap trên máy mình, không cần link `?token=…`. Token chạy vẫn giữ (NFR-08): không có nó, mọi tiến trình hay trang web trên máy gọi được API chạy agent và push code.
- Server không nhận `?token=` nữa (thay D-03). Trình duyệt chỉ đăng nhập bằng mã một lần `?once=` mà DevMap tự mở (lúc khởi động, `devmap` lần hai, menu khay; D-61), đổi thành cookie như cũ. CLI vẫn dùng header `X-DevMap-Token`.
- Terminal chỉ in `http://localhost:<cổng>/`. Token chỉ nằm trong `~/.devmap/serve.url` để `devmap` lần hai nhờ server đang chạy mở trang; không gọi được thì mở link không token, vẫn vào được nếu trình duyệt còn cookie của lần chạy này.
- `--no-open`: không có link để dán; chạy `devmap` (không `--no-open`) hoặc dùng menu khay để mở trang.

## D-68 PMO yêu cầu phân tích lại sau khi đã chốt
D-13 chỉ cho `awaiting_approval → sa_analysis`. Khi PMO chốt thêm quyết định lúc Dev đang làm (analysis.md mới, plan.md cũ đã khoá), Dev đúng là không được tự mở rộng phạm vi và SA không được sửa plan.md đã chốt, nên ticket kẹt: không có nút nào đưa về SA.
- Thêm `in_dev → sa_analysis` và `awaiting_push → sa_analysis`, nút "Yêu cầu phân tích lại (đổi plan)" ở mục quyết định của PMO. Cổng chỉ PMO (có hỏi xác nhận), server từ chối khi agent đang chạy cho ticket. Bấm xong SA tự chạy ngay (như "Báo bug"), giao diện chuyển sang tab chat.
- Mọi lần PMO đưa ticket về `sa_analysis` (kể cả "Yêu cầu phân tích lại" từ `awaiting_approval`) đều mở phiên SA ngay. Trước đó nút ở `awaiting_approval` chỉ đổi trạng thái, ticket nằm ở "SA phân tích" mà không có SA nào chạy (FEAT-005).
- Branch, worktree và commit đã có giữ nguyên; SA ghi plan.md bản mới, PMO chốt lại, Dev làm tiếp trên branch cũ (pull nhánh nền merge vào branch hiện có) rồi qua gate như thường.

## D-69 Gate Maven chỉ chạy Checkstyle khi repo khai báo
Preset Maven chạy `mvn checkstyle:check`. Repo chưa có cấu hình Checkstyle thì plugin dùng mặc định `sun_checks.xml`, báo hàng nghìn lỗi ở code cũ, gate đỏ dù ticket không sai gì. Giống preset Gradle (`check -x test`, chỉ chạy công cụ repo khai báo):
- pom.xml của service có `maven-checkstyle-plugin`: chạy lệnh như cấu hình.
- Không có plugin nhưng có file `checkstyle.xml`, `config/checkstyle/checkstyle.xml`, `.checkstyle.xml` hoặc `checkstyle/checkstyle.xml`: chạy với `-Dcheckstyle.config.location=<file>`.
- Không có cả hai: bước đạt, ghi "Bỏ qua: repo không khai báo Checkstyle". Muốn bật thì thêm file cấu hình Checkstyle của dự án vào repo.
- Lệnh PMO tự ghi `-Dcheckstyle.config.location` thì giữ nguyên. `ponytail:` chỉ xem folder service, không đọc pom cha của repo nhiều module.

## D-70 Thư mục tham khảo chỉ đọc do PMO chỉ định
Agent chỉ đọc được repo của dự án, nên khi ticket cần học theo code ở nơi khác (ví dụ một project cũ không thuộc dự án) thì Dev báo "Dự án không có repo …" và dừng. PMO chỉ định thư mục tham khảo ở Cấu hình dự án → Thư mục tham khảo:
- Lưu theo máy trong `~/.devmap/workspaces.yml` (`projects[].references`), không đồng bộ, vì là đường dẫn tuyệt đối. Agent gọi thư mục theo tên folder; tên không được trùng.
- Công cụ cho cả SA và Dev: `list_reference` (danh sách thư mục, liệt kê file tối đa 300, `contains` để tìm chuỗi và trả số dòng) và `read_reference` (tối đa 80 dòng mỗi lần). Kết quả qua lớp che bí mật như mọi công cụ khác. Không có công cụ ghi.
- Không bao giờ mở: file bí mật (FR-34), file/thư mục ẩn (`.git`, `.env`…), `node_modules`, `target`, `build`, `dist`, `out`, `vendor`, `__pycache__`. Đường dẫn có `..`, đường dẫn tuyệt đối và symlink trỏ ra ngoài thư mục bị từ chối.
- System prompt liệt kê tên các thư mục tham khảo, nên agent biết mà không phải đoán.

## D-71 File mẫu biến môi trường được mở, Dev bắt buộc cập nhật
FR-34 chặn mọi `.env*`, kể cả `.env.example`, nên Dev không tạo được file mẫu khi code dùng biến môi trường mới. File mẫu chỉ chứa tên biến và giá trị giả:
- `.env.example`, `.env.sample`, `.env.template`, `.env.dist` và dạng `.env.<tên>.example` (ví dụ `.env.infra.example`) không còn là file bí mật: đọc, ghi, commit, lập chỉ mục được. Nội dung vẫn qua lớp che bí mật như mọi file khác, giá trị lỡ ghi thật vẫn bị che.
- `.env`, `.env.local`, `.env.prod`… vẫn bị chặn như cũ.
- Prompt Dev: thêm/đổi/đọc biến môi trường thì bắt buộc cập nhật `.env.example` ở gốc service, mỗi biến có chú thích (ý nghĩa, bắt buộc/tuỳ chọn, mặc định), ghi danh sách vào summary.md mục `## Biến môi trường`.

## D-72 PMO đổi trạng thái ticket bằng tay
Luồng 9 trạng thái chỉ cho đi theo `TaskStatus.next()` và các kiểm tra gate/push, nên khi một bước hỏng (SA phân tích không có phiên, Ready không đi tiếp được, gate/push không qua được vì môi trường, đã push tay ngoài DevMap) ticket bị kẹt và phải sửa file. Giống "đổi status" của Jira:
- Nút "Đổi trạng thái" ở cột phải ticket, chỉ PMO, chọn trạng thái bất kỳ khác hiện tại, **bắt buộc ghi lý do** (qua lớp che bí mật, ghi vào history.md: `Đổi trạng thái bằng tay A → B, lý do: …`).
- Bỏ qua `next()`, `requireGatePassed`, `requirePushed` có chủ đích; hàng đợi cập nhật như chuyển thường (vào Ready thì vào queue, rời Ready thì ra).
- Từ chối khi agent đang chạy cho ticket (dừng phiên trước). Không tự chạy agent; chuyển xong PMO dùng các nút như thường.
- API: `POST /api/projects/{p}/tasks/{id}/status` body `{to, reason}`.

## D-73 Launcher chạy bản sao của devmap.jar
Lỗi "Thiếu prompts/execution.md … does not exist" giữa lúc chạy ticket: launcher chạy thẳng `target/devmap.jar`, PMO build lại (`mvn package`/`setup.cmd`) khi DevMap đang chạy, jar bị thay dưới JVM nên mọi resource chưa đọc biến mất.
- `bin/devmap.cmd` và `bin/devmap` chép jar vào thư mục tạm, chạy bản sao, xoá khi thoát; truyền jar gốc qua `-Ddevmap.jar`.
- `serve.url` (D-54, kiểm "bản khác đang chạy") và shortcut khởi động dùng jar gốc (`StartupShortcut.jar()`), thời điểm build lấy từ bản sao (giữ nguyên mtime).
- Shortcut khởi động (javaw) vẫn chạy jar gốc: build lại khi bản nền đó đang chạy thì cần tắt DevMap trước.

## D-74 Mô hình trạng thái 3 lớp và migration (PROMPT_ROOM FR-85 → FR-89)
Thay 8 trạng thái của D-13 bằng `new`, `analysis`, `wait_approval`, `ready`, `implement`, `verify`, `wait_confirm`, `done` (mã thường trong `task.md`). `cancelled` (D-66) giữ nguyên, nằm ngoài bảng như cũ.
- Bảng chuyển FR-86 là `TaskStatus.next()`; mọi cặp ngoài bảng bị `TaskService.transition` từ chối ("ngoài bảng FR-86"). Cổng PMO: mọi lối ra của `wait_approval`, `wait_confirm`, `done`, `cancelled`. `implement/verify → analysis` chỉ PMO hoặc DevMap (luật cứng), không agent nào. `done → analysis` chỉ qua "Báo bug / Bổ sung logic" (FR-10), nút chuyển thường bị từ chối.
- Chốt lần đầu → `ready`; chốt lại (ticket đã có worktree trong `dev.json`) → thẳng `implement`, không vào hàng đợi; server từ chối hướng còn lại. Lúc chốt, `flags.approved_plan` ghi version plan.md để lần chốt lại chỉ đưa Dev phần diff.
- Cờ (FR-88) nằm trong `task.md` mục `flags`: `needs_pmo` (lý do, null = không), `open_proposals`, `sync_paused`, `mid_change`, `file_overlap`, `approved_plan`. Cờ `reopened` giữ là trường `reopened` sẵn có (đếm số lần).
- Hoạt động (`activity`) chỉ ở bộ nhớ (`AgentService.doing`), đi qua `GET /agents` (trường `doing`) và SSE như trước, không ghi tài liệu. Trao đổi SA ↔ Dev nhiều vòng chỉ đổi activity.
- Migration: `TaskStatus.parse` đọc mọi mã cũ (`sa_analysis`, `awaiting_approval`, `in_dev`, `sa_verify`, `awaiting_push`, và `reopened`, `sa_review` nếu có) thành trạng thái mới; `status: reopened` còn đặt `reopened` ≥ 1. Lúc khởi động (`ApplicationReadyEvent`) `TaskService.migrate()` ghi lại `task.md` còn mã cũ, chỉ đổi phần đầu YAML, thân và tài liệu giữ nguyên, ghi một dòng history.md. File đồng bộ từ máy chạy bản cũ vẫn đọc được. `set_status` của agent chỉ nhận mã mới.
- D-72 (đổi trạng thái bằng tay có lý do) giữ nguyên: là lối thoát của PMO, không phải bước của luồng.

## D-75 Room thay chatbox; định tuyến cục bộ (FR-71 → FR-74)
- Tab "Room" thay tab Chat. PMO gõ một lần, `POST …/room/send`; `RoomRouter` (không gọi LLM) chọn: `@SA`/`@Dev`/`@all` → từ khoá → trạng thái. Hai mention trong một câu tách thành hai việc, mỗi vai nhận phần chữ sau mention của mình. Không chắc → trả `ask: "role"`, UI hiện "Gửi SA / Gửi Dev", chưa lưu gì.
- Bộ từ khoá ở `config.yml` mục `room` (`sa_keywords`, `dev_keywords`, `bug_keywords`, `change_keywords`), so khớp nguyên từ. Đang `implement/verify`: câu có từ bug → SA với case B; có từ thay đổi → SA phân loại A1/A2 (PMO gọi `@Dev` thì vẫn tới Dev).
- Song song (FR-74): `busy` của AgentService tính theo ticket + vai, nên SA và Dev của cùng ticket chạy cùng lúc trong giới hạn `devmap.agent.max-concurrent`. Hai phiên cùng vai vẫn bị từ chối. `history.md` ghi dưới một khoá (`TaskRepository.appendDoc`), `chat.json` dưới khoá của AgentService.
- Quyền Dev trước khi chốt (FR-73): `room.dev_can_propose_before_approval` (mặc định `true`) cho mở phiên Dev ở mọi trạng thái chưa đóng, nhưng `edit_file`, `write_file`, `delete_file`, `commit`, `run_quality_gate` chỉ chạy khi ticket `implement` (kiểm ở server). Dev luôn có `write_proposal`. `false` thì như cũ (Dev chỉ khi đã chốt).
- Câu "Quét toàn bộ dự án" vẫn đi `POST …/ask` (một vai, ngoài router) vì AC-09 gắn với một câu hỏi.

## D-76 Đề xuất có cấu trúc (FR-75, FR-76)
- `tasks/<ticket>/proposals/<yyyyMMdd-HHmmss-SSS>-<tác giả>.json`, schema FR-75 thêm `origin` (đề xuất gốc của mạch), `round`, `agent_affects` (agent tự đánh giá) bên cạnh `affects` (sau luật cứng), `note`, `views` (hai quan điểm khi chống vòng lặp), `created`, `updated`. Mọi chữ qua lớp che bí mật.
- Công cụ: `write_proposal` (SA, Dev), `resolve_proposal` (SA). `QUESTION` vào thẳng `NEEDS_PMO` và bật `needs_pmo`. PMO quyết đề xuất `NEEDS_PMO` bằng nút Đồng ý / Không đồng ý trên thẻ; hết đề xuất chờ thì tắt `needs_pmo`.
- Câu thay đổi logic hay báo bug của PMO lúc đang triển khai cũng thành đề xuất (tác giả PMO), nên SA phân loại chúng bằng cùng công cụ như đề xuất của Dev.

## D-77 Đồng bộ tự động qua sự kiện (FR-77 → FR-84)
- `orchestration.TriggerRules` là bảng duy nhất: sự kiện → vai → trạng thái được chạy → loại ngữ cảnh → nhiệm vụ. Sự kiện: `DEV_PROPOSAL`, `DOC_CHANGED`, `PROPOSAL_RESOLVED`, `VERIFY_FAILED`, `PMO_CODE_CHANGE`, `BUG_AFTER_DEPLOY`, `PMO_CHANGE`, `PMO_BUG`, `PMO_BUG_DEV`, `REANALYZE`, `REAPPROVED`, `UNDONE`. Điều kiện không còn đúng lúc tới lượt thì sự kiện `SKIPPED` kèm ghi chú.
- Hàng đợi bền: `tasks/<ticket>/events.json` (đồng bộ theo folder dữ liệu như mọi file khác). Mỗi ticket một "làn": xử lý phiên vừa xong trước (phân loại, sinh sự kiện mới), rồi mới mở phiên kế tiếp; không mở phiên khi vai đó đang bận. Khởi động lại: `RUNNING` → `PENDING`, chạy tiếp (`Orchestrator.recover`).
- Ngữ cảnh phiên tự kích hoạt (FR-78, `ContextBuilder.buildSync`): spec.json, summary.md (≤ 3000 ký tự), phần thay đổi (đề xuất hoặc unified diff), đoạn tài liệu theo `refs` (`analysis.md#AC-2`: heading tới heading cùng cấp; dòng danh sách thì chỉ dòng đó và dòng con), chữ ký của file trong `location` + lân cận 1 tầng. Không có analysis.md/plan.md đầy đủ, không có chat. System prompt giữ nguyên theo vai nên vẫn trúng prompt cache.
- Sau khi PMO chốt, plan.md/analysis.md chỉ sửa được trong phiên tự kích hoạt (thay "plan.md đã chốt không sửa" của FR-08/D-68); phiên hỏi thường và phiên kiểm chứng không sửa plan.md (kiểm chứng vẫn được thêm ca kiểm thử vào analysis.md).
- PMO tự sửa code: DevMap quét mỗi phút các ticket `implement/verify` không có phiên chạy, tìm commit sau lần Dev cuối mà không do Dev làm; mỗi head một lần. `changes.md` do DevMap sinh lại từ git (SA không ghi được file này); SA ghi nhận vào summary.md và kiểm AC. `ponytail:` chỉ bắt commit, không bắt file chưa commit (có thể là phần Dev để lại).
- FR-84: sau mỗi phiên tự kích hoạt DevMap thêm một dòng vào summary.md mục `## Đồng bộ tự động` (giữ 10 dòng gần nhất).
- Chi phí: phiên tự kích hoạt có `mode: sync` và `trigger` trong chat.json; history.md ghi "Phiên tự kích hoạt #n (sự kiện)" kèm token; `GET /usage` có `sync`, `syncSessions`; hộp token của dự án hiện "Đồng bộ tự động: n phiên, x token".

## D-78 Luật cứng phân loại ảnh hưởng (FR-79, FR-90, FR-91)
- Sau mỗi phiên SA bắt đầu ở `implement/verify` có đổi plan.md/analysis.md hoặc repo, `ImpactRules.classify` so bản đầu phiên với bản cuối: thêm repo vào ticket hoặc plan.md nhắc repo mới của dự án → `SCOPE`; đổi mục phạm vi → `SCOPE`; đổi mục business rule/quy tắc/nghiệp vụ → `BUSINESS_RULE`; đổi dòng AC (`AC-n`, Given/When/Then, mọi dòng dưới heading AC) → `AC`. Mục "Ca kiểm thử" không tính: case bị sót của AC có sẵn là kỹ thuật (B1).
- Kết quả = nặng hơn giữa luật cứng và `affects` SA ghi khi `resolve_proposal`. `TECHNICAL_ONLY`: đề xuất `APPLIED`, thẻ "SA đã cập nhật plan.md (vN) theo …" có diff và Hoàn tác, Dev nhận `DOC_CHANGED` (chỉ khi `implement`). Khác: đề xuất `NEEDS_PMO`, xử lý như A2 (D-79).
- Mỗi lần ghi history.md một dòng FR-95: `Thay đổi giữa chừng · nguồn PMO|DEV|SA · case A1|A2|B… · plan.md v3 → v4 · mức`.

## D-79 Thay đổi giữa chừng, dừng Dev an toàn, bỏ chốt lại (FR-91 → FR-96)
- A2 (và B2, và B1 khi SA thấy AC sai): (1) dừng Dev an toàn; (2) commit WIP; (3) cờ `mid_change` + `needs_pmo` (khay coi là việc cần quyết); (4) `implement/verify → analysis` (DevMap); (5) sự kiện `REANALYZE`: SA so code trong worktree với yêu cầu mới, ghi plan.md mục `## Ảnh hưởng tới code đang làm` (giữ nguyên / phải sửa / phải bỏ). SA quên `set_status` thì DevMap tự chuyển `wait_approval` để PMO vẫn quyết. (6) Nhãn "chốt lại · v<n>"; PMO chốt → `implement`, sự kiện `REAPPROVED` đưa Dev diff plan.md từ lần chốt trước và mục ảnh hưởng.
- Dừng an toàn (FR-94): phiên Dev nhận cờ dừng; mọi lệnh công cụ sau đó bị từ chối với "DevMap yêu cầu dừng", nên thao tác sửa file đang chạy xong rồi agent kết thúc. Quá `room.safe_stop_seconds` (mặc định 60) thì `AgentProvider.cancel` giết tiến trình Claude Code (cả tiến trình con). Sau đó `TicketGitService.wipCommit` commit cục bộ `WIP(<mã>): tạm dừng do <lý do>` ở mọi repo có thay đổi, không push; hash vào changes.md qua danh sách commit. Repo có file bí mật hoặc file chờ PMO duyệt thì không commit WIP (giữ trên đĩa, ghi history) để thẻ duyệt vẫn thấy chúng. Phiên bị dừng không tự commit phần còn lại như phiên thường (commitLeftovers), để phần đó vào đúng commit WIP.
- `room.skip_reapproval_for_pmo_changes` (mặc định `false`): A2/B2 do chính PMO yêu cầu và không thêm repo thì giữ `implement`; SA cập nhật xong có thẻ "Đã áp dụng thay đổi của PMO, không chốt lại" kèm Hoàn tác, Dev nhận `REAPPROVED`. Sau phiên SA mà plan thêm repo/service thì vẫn đi đường chốt lại.
- Hoàn tác (FR-80): `POST …/room/undo` ghi lại nội dung version cũ thành version mới (hoàn tác cũng xem diff và hoàn tác được), thẻ cũ gạch ngang, Dev nhận `UNDONE` khi đang `implement`.

## D-80 Báo bug khi đang triển khai: B1–B4 đoán cục bộ (FR-92, FR-93)
- `BugCaseGuesser` lấy tên file (`*.java`, `.ts`…), tên camelCase/PascalCase, `tên(` trong câu của PMO, so với file + diff của worktree ticket, plan.md, `changes.md` của các ticket Done. "sửa luôn / trong task này" → B2. Chỉ khớp ticket đang làm → B1 (chắc). Chỉ khớp một ticket Done → B3. Khớp cả hai, chỉ khớp plan.md, hoặc không có tên nào → hỏi bằng 4 nút. Không khớp gì → B4.
- B1: đề xuất `BUG_FOUND` tác giả PMO. Nguyên nhân rõ → Dev sửa trước (`PMO_BUG_DEV`); luôn có `PMO_BUG` cho SA thêm ca kiểm thử vào AC (case sót → kỹ thuật, AC sai → luật cứng thành A2). B2: đề xuất `SCOPE_CHANGE` rồi như A2. B3: mở lại ticket Done bằng "Báo bug", chạy riêng; chạm cùng file (mục "File sửa" của changes.md) → cờ `file_overlap` cả hai và thẻ hỏi PMO làm task nào trước; task không được ưu tiên dừng an toàn, commit WIP và tạm dừng đồng bộ. B4: tạo ticket BUG mới, SA phân tích ngay.

## D-81 Chống vòng lặp và trần phiên (FR-81)
- Mỗi đề xuất mang `origin` của mạch; Dev trả lời bằng `write_proposal` với `reply_to`. Đề xuất thứ `room.max_rounds + 1` (mặc định 3) của Dev trong một mạch không mở phiên SA: đề xuất `NEEDS_PMO` với hai quan điểm (Dev: đề xuất; SA: lý do lần từ chối trước), cờ `needs_pmo`, thẻ quan trọng.
- Trần `room.max_auto_sessions_per_hour` (mặc định 10) phiên tự kích hoạt mỗi ticket trong 60 phút gần nhất (đếm theo `started` trong events.json). Vượt: sự kiện giữ `PENDING`, cờ `sync_paused` + `needs_pmo`, thẻ quan trọng. PMO bật lại đồng bộ thì xoá luôn `needs_pmo` của trần.

## D-82 Giới hạn còn lại của room
- Dừng cưỡng bức chỉ có ở `ClaudeCodeProvider` (giết tiến trình). Provider khác phải tự cài `cancel`; nếu không, phiên chỉ dừng khi agent tự kết thúc sau lần bị từ chối công cụ.
- Phiên SA phân loại A1/A2 chạy song song với phiên Dev đang làm (SA chỉ sửa tài liệu); Dev chỉ bị dừng khi kết quả là A2. Đổi lại, Dev có thể code thêm ít phút trên yêu cầu cũ trước khi dừng; phần đó nằm trong commit WIP và mục "Ảnh hưởng tới code đang làm".
- Hai phiên song song cùng ghi summary.md thì bản ghi sau thắng (writeDoc vẫn tuần tự, không hỏng file); dòng "Đồng bộ tự động" do DevMap ghi nên không mất.
- `config.yml` lưu mục `room` đầy đủ (kể cả bộ từ khoá mặc định) ở lần lưu đầu tiên, để PMO thấy và sửa được.

## D-83 CR-04 bước 1: máy trạng thái 10 trạng thái, mức rủi ro, bất biến (FR-97 → FR-107, FR-130)
- `TaskStatus` thêm `PAUSED`; bảng chuyển đúng CR-04 §7 (thay bảng FR-86 của D-74). `PAUSED`, `CANCELLED` chỉ vào/ra bằng lệnh riêng (`pause`, `resume`, `cancel`, `restoreCancelled`), không qua `transition`; mọi cặp ngoài bảng bị từ chối và ghi một dòng "Từ chối chuyển … (ngoài bảng CR-04 §7)" vào history.md (FR-105).
- 6 trạng thái hiển thị (FR-99) là `TaskStatus.display()`; giao diện mới dùng nó ở bước 4.
- `task.md` thêm `previous_status`, `risk_level` (`LIGHT|STANDARD|DEEP`, mặc định `STANDARD`), `approval_round`, `feedback` (góp ý không chốt/không đồng ý gần nhất). Các trường `self_fix_attempts`, `push_state` và cấu trúc 7 cờ mới của FR-98 làm ở bước 2 cùng xử lý ngoại lệ; `plan_version` dùng lại `version` + `flags.approved_plan` đã có.
- Rời `ANALYSIS`: DevMap tự định tuyến theo mức rủi ro. LIGHT và chưa từng triển khai → `READY` (kể cả khi SA gọi `set_status wait_approval`); còn lại → `WAIT_APPROVAL`, và xin thẳng `ready` thì bị từ chối. "Đã từng triển khai" = có worktree hoặc cờ `mid_change` (bật khi `implement/verify → analysis`, khi không đồng ý vì hiểu sai yêu cầu, khi nâng mức lúc đang triển khai), nên LIGHT phải chốt lại sau thay đổi giữa chừng (FR-104) và chốt lại đưa thẳng về `IMPLEMENT`.
- Luật cứng FR-103 (`RiskLevel.floor`): quét analysis.md, plan.md, file đã đổi so với nhánh nền và danh sách repo. Module nhạy cảm (`room.sensitive_modules` trong config.yml, mặc định rỗng) → DEEP; DB/migration/OpenAPI/proto hoặc từ 2 service → tối thiểu STANDARD. Áp khi SA gọi `set_risk` và mỗi lần rời `ANALYSIS`. PMO đặt thấp hơn được (bất biến 7 chỉ ràng agent); lần rời phân tích sau luật cứng lại nâng lên. `ponytail:` dò từ khoá, chưa so schema/contract thật.
- Không chốt / Không đồng ý (nhóm B, FR-106): `POST …/reject` bắt buộc góp ý (≥ 3 ký tự). **Lệch CR:** việc phân loại "lỗi code / hiểu sai yêu cầu" làm cục bộ bằng từ khoá (`TaskService.route`), không mở phiên SA ngắn, để PMO thấy kết quả ngay và không tốn token; PMO sửa bằng "Đổi" (`POST …/reroute`, chỉ khi ticket chưa chuyển bước). Agent đúng vai tự chạy với góp ý làm câu hỏi. Đổi sang phiên SA phân loại nếu đoán sai nhiều.
- Nhóm H: `pause`/`cancel`/đổi phân loại dừng an toàn **cả SA và Dev** (cùng cơ chế FR-94) rồi commit WIP cục bộ trước khi đổi trạng thái (bất biến 3). Tiếp tục: `IMPLEMENT` mở phiên Dev (prepare pull nhánh nền rồi làm tiếp từ WIP), `ANALYSIS/NEW` mở SA, `VERIFY` mở SA kiểm chứng; trạng thái khác chờ PMO/hàng đợi. Huỷ không bắt buộc lý do nữa, giữ tài liệu, branch, WIP; "Khôi phục" về `ANALYSIS` (thay `CANCELLED → NEW` của D-66). Sự kiện đồng bộ của ticket đang tạm dừng giữ `PENDING`.
- Nâng mức từ LIGHT khi `READY/IMPLEMENT` và **chưa từng được PMO chốt** (`approval_round = 0`) → `WAIT_APPROVAL`; đã chốt rồi thì chỉ đổi mức, giữ trạng thái.
- PMO tự sửa code khi `WAIT_CONFIRM` (AC-65): bộ quét mỗi phút thấy commit không do Dev → `WAIT_CONFIRM → VERIFY` (chỉ DevMap được đi cạnh này), DevMap chạy lại quality gate (push chỉ gửi commit đã qua gate); đạt → SA kiểm chứng lại, không đạt → `IMPLEMENT`, Dev sửa.
- D-72 "Đổi trạng thái bằng tay" vẫn còn nhưng chỉ trong bảng CR-04 §7 (bỏ qua kiểm gate/push), không vào/ra `PAUSED`/`CANCELLED`, để giữ bất biến 6. (Đã thay bằng D-92.)
- Migration (CR-04 §12): task.md còn mã cũ hoặc thiếu `risk_level` → sao lưu một lần thành `task.md.bak`, gán `STANDARD` rồi áp luật cứng, ghi history.md; chạy khi khởi động, chạy lại không đổi gì.
- Giao diện ở bước 1 chỉ nối tối thiểu (nút Chốt/Không chốt/Đồng ý push/Không đồng ý/Tạm dừng/Tiếp tục/Khôi phục, ô góp ý bằng hộp nhập của trình duyệt); thanh tiến trình, thẻ quyết định, khu "Cần bạn" làm ở bước 4.

## D-84 CR-04 bước 2: cờ chặn, tự sửa có giới hạn, push từng repo (FR-107 → FR-110, nhóm G)
- `flags` có đủ 7 cờ của FR-108: `needs_pmo` (vẫn là chuỗi lý do như trước để không phá dữ liệu cũ), `agent_error`, `env_unavailable`, `base_conflict` (dạng `{reason, since}`), `depends_on`, `file_overlap` (danh sách mã task), thêm `skipped_steps`. `Task.needsYou()` = đang chờ PMO ở một cổng hoặc có cờ chặn; nhóm "Cần bạn" của tổng quan dùng nó. `depends_on` chỉ để báo, không đưa task vào "Cần bạn".
- `sync_conflict` **không ghi vào task.md**: lúc xung đột đồng bộ, chính task.md có thể đang bị xung đột, ghi thêm chỉ đẻ thêm xung đột. Giao diện (bước 4) lấy từ danh sách xung đột của `SyncService` (đã gắn mã ticket).
- FR-107: mỗi lần quality gate không đạt khi `IMPLEMENT` là một lần tự sửa (`self_fix_attempts`). Lần thứ `room.max_self_fix + 1` (mặc định 4) bật `needs_pmo` kèm tóm tắt bước lỗi, và phiên Dev nhận lệnh dừng (mọi công cụ sau đó bị từ chối). Bộ đếm về 0 khi qua `VERIFY` hoặc khi PMO gỡ `needs_pmo`.
- AC-57: phiên agent tự lỗi (provider trả lỗi, hết hạn mức, mất kết nối) chạy lại sau `room.agent_retry_seconds` (mặc định `[60, 300]`); hết lượt mới bật `agent_error` kèm thẻ "Thử lại / Tạm dừng task". Phiên chạy lại được thì tự gỡ cờ. Không tính là lỗi agent: DevMap tự từ chối lúc chuẩn bị (repo, chồng file, phụ thuộc), phiên bị dừng an toàn, phiên của sự kiện đồng bộ (sự kiện tự ghi `FAILED`).
- AC-58: bước gate không đạt mà output chỉ là lỗi môi trường (Docker, kết nối DB/mạng, Testcontainers; `ponytail:` dò theo câu báo lỗi quen thuộc) thì bật `env_unavailable`, không tính lần tự sửa. "Bỏ qua bước này" thêm vào `skipped_steps`: gate không tính bước đó, tests.md ghi rõ, verify.md luôn được DevMap thêm mục `## Bước đã bỏ qua` mỗi lần ghi. **Lệch CR:** chưa tự thử lại khi môi trường lên; cờ bật ngay ở lần đầu, PMO bấm "Thử lại".
- AC-59: `READY → IMPLEMENT` (mọi đường, kể cả hàng đợi) bị chặn khi còn `depends_on` hoặc khi plan.md/changes.md nhắc cùng tên file với ticket đang `implement/verify/wait_confirm` trên cùng repo. Ticket bị chặn có cờ `file_overlap` và thẻ chọn. PMO chọn (dùng lại `room/priority` của B3): ticket được chọn chạy tiếp, ticket còn lại nhận `depends_on` (tự gỡ khi ticket kia Done); ticket nào đang triển khai thì bị **Tạm dừng** (thay cho `sync_paused` của D-80).
- AC-60: "Đồng ý push" fetch rồi so nhánh nền với lúc kiểm chứng. Đã đổi thì không push: `WAIT_CONFIRM → VERIFY`, pull (merge nhánh nền), chạy lại gate, SA kiểm chứng lại, PMO duyệt lại. Pull xung đột thì về `IMPLEMENT` với `base_conflict`. Chưa kiểm lúc PMO mới *mở* thẻ duyệt, chỉ lúc bấm đồng ý.
- AC-61: push từng repo, lỗi repo nào ghi repo đó; `push_state` (`PUSHED | FAILED | REJECTED`) lưu trong task.md. Còn repo lỗi thì giữ `WAIT_CONFIRM`; bấm lại chỉ push repo chưa push (repo có `pushed_head` = commit đã kiểm thì bỏ qua). Lỗi mạng/quyền không tự push lại. Push bị từ chối (remote đã đổi) → `IMPLEMENT`, Dev rebase.
- API: `POST …/flags/clear {flag}`, `POST …/skip-step {step}`, `PUT …/depends-on {tasks}`; push đi qua `Orchestrator.confirmPush`. Công cụ SA mới: `set_depends_on`. Giao diện tạm có nút gỡ cờ cạnh danh sách cờ; thẻ chặn chuẩn làm ở bước 4.

## D-85 CR-04 bước 3: tự kiểm chứng theo mức rủi ro, bằng chứng, lessons.md (mục 6, 9; FR-111 → FR-115)
- `task.md` thêm `checks` (ghi nhận tự kiểm): `test_first_required`, `test_first` (file bằng chứng), `trace_approved`, `mutation`, `lesson_needed`, `lesson`. Mỗi lần ghi có một dòng history.md và sự kiện `CheckRecorded`.
- Bằng chứng (FR-111): `tasks/<mã>/evidence/<thời điểm>-<loại>.md` do DevMap ghi, đã che bí mật: mỗi lần chạy gate (commit từng repo + toàn bộ kết quả), test viết trước, contract, mutation. Agent không tự ghi được bằng chứng.
- AC-66 (STANDARD/DEEP): `READY → IMPLEMENT` bật `test_first_required`. Tới khi có `test_first` **và** `trace_approved`, công cụ sửa file của Dev chỉ nhận file test (theo đường dẫn: `src/test/`, `*Test.java`, `*.spec.ts`, `test_*.py`, `*_test.go`…). `run_test_first` đòi `trace.md` (Dev ghi), diff so với nhánh nền chỉ gồm file test, và unit test phải **fail**. Bằng chứng đó tự mở phiên SA `TRACE_REVIEW`; `approve_trace` kiểm mọi AC của analysis.md có trong trace.md rồi tự mở phiên Dev `TRACE_APPROVED`. Ticket bắt đầu triển khai trước bước 3 (ví dụ FEAT-006) không có `test_first_required` nên không bị chặn. Ca biên: SA không gửi chốt mức STANDARD/DEEP nếu mục "Ca kiểm thử" chưa có dòng loại "biên".
- AC-67 / FR-112: SA chỉ cho qua kiểm chứng khi mỗi AC của analysis.md có một dòng trong verify.md dẫn tới một file `evidence/…md` có thật; có mục "Thay đổi ngoài AC" (chỉ được ghi "Không có") và "Chỗ gọi bị ảnh hưởng đã kiểm"; DevMap tự thêm "Bước đã bỏ qua".
- FR-113: phiên kiểm chứng của SA không nhận summary.md, trace.md (lời giải thích, bảng do Dev viết); `get_ticket_docs` từ chối hai file này trong phiên kiểm chứng.
- Test bị ảnh hưởng: gate chạy toàn bộ unit test của service bị chạm, bao trùm test bị ảnh hưởng 2–3 tầng; không chọn lọc riêng (`ponytail:` chọn test theo graph khi bộ test quá chậm). Nơi gọi bị ảnh hưởng vẫn kiểm qua `verify_facts`.
- Contract (STANDARD/DEEP): mỗi lần gate, DevMap diff các file `openapi*/swagger*.yaml|json`, `*.proto` ticket đã đổi; dòng bị xoá được nêu trong tests.md kèm bằng chứng. So sánh dạng văn bản, chưa so ngữ nghĩa OpenAPI.
- Smoke test (STANDARD/DEEP): dùng bước integration test của Quy tắc; chưa cấu hình thì DevMap ghi vào "Bước đã bỏ qua" thay vì im lặng.
- AC-68 (DEEP): SA gọi `run_mutation`, chạy `room.mutation_command` ở từng repo, đọc điểm (PIT "Killed n (x%)", Stryker "Mutation score"), dưới `room.mutation_min_score` (mặc định 60) thì DevMap ghi verify.md và trả ticket về Dev. Chưa cấu hình lệnh thì ghi bỏ qua. DEEP còn cần mục "Kịch bản xuyên service" trong verify.md. `room.verify_model` (tuỳ chọn) chạy phiên kiểm chứng của ticket DEEP bằng model khác (`--model` của Claude Code).
- AC-69 / FR-114: bug sau deploy và "Không đồng ý" phân loại lỗi code bật `lesson_needed`; SA phải `add_lesson` (một câu, ≥ 10 ký tự, che bí mật) trước khi kiểm chứng đạt. `<data>/<dự án>/lessons.md` nằm trong phần tĩnh của system prompt mọi agent của dự án, nên được prompt cache. Test hồi quy: Dev được nhắc trong câu hỏi khi sửa theo góp ý; SA kiểm khi kiểm chứng.
- FR-115: `GET /api/projects/{p}/quality?month=yyyy-MM` đếm từ history.md: số ticket, qua kiểm chứng ngay lần đầu, số lần PMO không đồng ý, mở lại vì bug, số lần tự sửa trung bình, token trung bình theo mức rủi ro. Màn hình hiển thị làm ở bước 4.

## D-86 CR-04 bước 4: giao diện (mục 10; FR-116 → FR-129, AC-70 → AC-72)
- Quy tắc hiển thị nằm trong một module thuần `static/assets/flow.js` (nhóm, màu, nhãn đời thường, bước tiến trình, nút của thanh hành động, AC đạt), test bằng `node --test` (`src/test/js/flow.test.js`) chạy trong `mvn verify` (`npm test`) cùng Node cục bộ của ESLint. Không thêm framework hay bước build.
- FR-117 → FR-120: cột trái chia 5 nhóm cố định (`<details>`), hai nhóm đầu mở. "Cần bạn" = chờ chốt/duyệt, có cờ chặn (FR-100), agent đang hỏi PMO, hoặc agent lỗi; sắp theo thời điểm bắt đầu chờ: cờ chặn cũ nhất, nếu không có thì `updated` (`ponytail:` `updated` cũng đổi khi ghi khác lúc đang chờ; thời điểm chuyển trạng thái chính xác có ở `GET /tasks/{id}` → `since`). Ô tìm theo mã/tên, lọc loại và mức rủi ro.
- FR-122: `GET /tasks/{id}` thêm `rounds` (số lần vào mỗi trạng thái kể từ lần mở lại gần nhất, đếm từ history.md), `since`, `blocking`. Thanh bước: Phân tích · Chốt giải pháp · Triển khai · Kiểm chứng · Duyệt kết quả · Xong; mức Nhẹ chưa từng chốt hiện "bỏ qua (mức Nhẹ)"; Tạm dừng/Đã huỷ hiện bước đang dừng (`previous_status`).
- FR-123 → FR-126: thẻ quyết định (viền vàng) và thẻ chặn (viền đỏ) ghim ngay dưới đầu room. "Chốt" không hỏi xác nhận; "Không chốt / Không đồng ý" mở ô góp ý trong thẻ (≥ 5 ký tự); "Đồng ý push" mở hộp xác nhận duy nhất liệt kê repo → branch; nhánh nền đổi thì hiện "đang kiểm chứng lại"; push một phần hiện trạng thái từng repo và nút "Thử lại repo lỗi". Sau "Không đồng ý", thẻ "SA hiểu đây là … · Đổi" gọi `/reroute`.
- FR-127 / AC-71: thanh hành động lấy đúng danh sách `TaskService.actions` (+ "Báo bug · Bổ sung logic" khi Done), không có nút xám. Menu "⋯": đổi mức rủi ro, chuyển máy, tạm dừng/bật đồng bộ, huỷ (hộp xác nhận ghi rõ tài liệu và code dở được giữ), lịch sử trạng thái; các công cụ Dev của bước triển khai (chạy gate, pull nhánh nền, bỏ qua gate, đổi trạng thái theo bảng) cũng chuyển vào menu này, ngoài bảng 10.7 của CR.
- 10.9 phím tắt J/K, G rồi N, A, R, `/`; A trên thẻ duyệt kết quả luôn qua hộp xác nhận push (FR-129). Ctrl+Enter gửi tin: chưa làm (ô nhập dùng nút Gửi).
- 10.10: mất luồng SSE → dải "Mất kết nối, đang thử lại…", nút quyết định tắt; kết nối lại thì vẽ lại trang.
- AC-72: trang chủ đã có danh sách việc chờ PMO dẫn thẳng tới ticket → chốt: 2 cú bấm (mở ticket, Chốt); push: 3 (mở ticket, Đồng ý push, xác nhận).
- Lệch CR: (1) chưa có "Hoàn tác trong 10 giây" (10.1 (7)) cho Chốt / tạm dừng; (2) giao diện chưa có chế độ tối nên chỉ kiểm tương phản ở giao diện sáng; cỡ chữ nhỏ nhất nâng lên 13px; (3) thẻ hoạt động gộp bước liên tiếp và thẻ cập nhật tài liệu giữ như room hiện có; (4) chỉ số chất lượng FR-115 chưa có màn hình; (5) thông báo khay theo 10.8 làm ở bước 5.

## D-87 CR-04 bước 5: thông báo theo 10.8 (FR-128)
- Khay hệ thống vẫn lấy sự kiện bằng so sánh hai lần đọc ticket (D-61), nay so thêm danh sách cờ chặn `Task.Flags.blocking()`: popup + âm báo khi có **thẻ quyết định mới** (vào `wait_approval` → DECISION, vào `wait_confirm` → PUSH) hoặc **thẻ chặn mới** (câu hỏi mới → QUESTION; cờ mới: `needs_pmo`, `file_overlap` → DECISION; `agent_error`, `env_unavailable` → FAILURE; `base_conflict`, `sync_conflict` → SYNC). Chữ trong popup là câu cố định theo cờ, không lấy lý do của cờ (AC-23).
- Bỏ sự kiện `GateFailed`: gate không đạt là việc Dev tự sửa (FR-108), không làm phiền PMO; quá giới hạn tự sửa thì thành `needs_pmo` và báo theo cờ. Phiên agent lỗi đang tự thử lại (`Activity.failed`) không còn bật popup, không làm đỏ icon, không vào nhóm "Cần bạn" và không hiện trong thẻ chặn: chỉ dòng hoạt động trong room; icon khay đỏ khi có `agent_error` hoặc `env_unavailable`.
- Âm báo: dùng âm mặc định của toast Windows (`TrayIcon.MessageType.INFO`); trang không phát âm riêng. Chuyển trạng thái thường, cập nhật tài liệu, xong bước: chỉ trong trang (bỏ thông báo trình duyệt "Agent đã chạy xong" và "Phiên agent bị lỗi").
- "Không bật popup nếu PMO đang xem đúng room đó": giữ cơ chế tab báo ticket đang xem (FR-65) cho khay; thông báo trình duyệt (khi không có khay) chỉ bật khi trang không có focus. Các nhóm tắt tiếng trong thẻ cài đặt giữ 5 loại cũ, nhãn đổi theo ánh xạ mới.


## D-88 Bỏ test-first (PMO đổi, khác FR-111 / AC-66 của CR-04)
- PMO yêu cầu Dev giao code hoàn chỉnh, test pass, không dừng ở bước chỉ viết test. Bước "viết test → commit riêng test → `run_test_first` phải fail → SA `approve_trace` → mới được sửa code" bị bỏ.
- Đã gỡ: cờ `test_first_required` khi vào triển khai, chặn sửa file code trong `AgentTools.editable`, công cụ `run_test_first` / `approve_trace`, `TicketGitService.testFirst`, sự kiện `CheckRecorded` và luồng `TRACE_REVIEW` / `TRACE_APPROVED`. Hai giá trị enum này còn giữ để `events.json` cũ đọc được, không bao giờ được đưa vào hàng đợi nữa.
- Vẫn giữ: test bắt buộc cho mọi ca kiểm thử, gate chạy unit test, SA kiểm chứng có bằng chứng (AC-67), mutation mức DEEP.
- Test không lên remote: dùng `room.push_tests: false` (Cấu hình dự án). Trên máy vẫn commit và chạy test; lúc push DevMap đẩy commit chỉ có code, file test giữ như nhánh nền.
- Ticket cũ đã có cờ `test_first_required` trong checks: cờ còn đó nhưng không còn chặn gì.

## D-89 Plugin cho agent SA/Dev (engineering, code-review, senior-partner, code-simplifier, feature-dev, lsp-java)
- Plugin Claude Code của máy không chạy trong phiên agent (D-35: `--setting-sources project`, `--tools ""`): skill/agent con của plugin dùng Read/Grep/Bash/Task và `gh`, trái AIR-09/AIR-10 (agent không đọc file trực tiếp, mọi nội dung qua lớp che bí mật). Vì vậy làm như ponytail: nội dung từng plugin rút gọn thành `prompts/plugins/<tên>.md`, ánh xạ sang công cụ `devmap`, bỏ agent con, `gh`, push. Nguồn đều Apache-2.0, ghi ở đầu mỗi file.
  - `engineering` (anthropics/knowledge-work-plugins): system-design, ADR, testing-strategy, debug, tech-debt, documentation. Bỏ standup, incident-response, deploy-checklist (không thuộc luồng ticket).
  - `feature-dev`, `code-review`, `code-simplifier` (claude-plugins-official): 7 giai đoạn feature-dev ánh xạ vào phân tích (SA) / triển khai (Dev); code-review giữ luật "chỉ tín hiệu cao, độ tin ≥ 80", gộp thêm agent code-reviewer và các chiều review của engineering.
  - `senior-partner` (bjgreenberg/senior-engineering-partner, 92 KB): chỉ giữ kỷ luật kiểm trước khi khẳng định, spec → plan → build → verify, TDD, debug, sàn bảo mật, chất lượng test. Bỏ push/Definition of Done (trái "không push"), secret manager, macOS, các ngôn ngữ khác.
  - `lsp-java`: thay cho plugin jdtls-lsp (LSP của Claude Code đọc file trực tiếp). DevMap tự chạy Eclipse JDT.LS qua stdio (`JavaLsp`), mỗi worktree/repo một server, tối đa 3, và đưa ra 3 công cụ MCP `java_definition`, `java_references`, `java_diagnostics`; kết quả chỉ vị trí + một dòng, qua lớp che bí mật, file bí mật không hiện dòng code. Không có jdtls thì công cụ báo lỗi rõ, agent dùng `search_graph`/`get_snippet`; `devmap doctor` cảnh báo.
- Cấp quyền theo vai bằng cấu hình máy `devmap.agent.plugins.sa` / `devmap.agent.plugins.dev` (danh sách tên, phẩy). Mặc định SA: engineering, feature-dev, senior-partner, code-review, lsp-java; Dev: thêm code-simplifier. Plugin không được cấp thì không vào prompt, công cụ `java_*` không hiện và bị từ chối. Tên sai thì DevMap không khởi động.
- Plugin được cấp nằm trong system prompt tĩnh của vai (cache, AIR-11); prompt của từng phiên ghi một dòng "Plugin dùng ở bước này":
  | Bước | Plugin |
  |---|---|
  | SA phân tích (new/analysis) | feature-dev → engineering → senior-partner → lsp-java |
  | SA câu hỏi khác | engineering → senior-partner |
  | SA kiểm chứng | code-review → senior-partner → lsp-java |
  | Dev trước khi chốt (đề xuất) | engineering → senior-partner |
  | Dev triển khai (ready/implement) | feature-dev → senior-partner → lsp-java → code-simplifier → code-review |
  | Phiên tự kích hoạt (sync) | senior-partner |
- ponytail: cấp quyền theo máy, chưa theo dự án; thêm mục `plugins` vào config.yml của dự án khi một dự án cần bộ khác.

## D-90 CR-05 (PMO yêu cầu, 01/12/2026): tuỳ chọn khi tạo ticket, bớt chỗ chờ giữa các bước
- Form tạo ticket có khung **Tuỳ chọn chạy ticket**, chọn một lần lúc tạo nên ticket không phải dừng hỏi lại. Lưu trong `dev.json` → `options` (cạnh `direct` có sẵn), giữ qua lần mở lại; API `POST /tasks` thêm `branch` (`ticket` | `direct`), `risk` (rỗng = SA đề xuất), `autoRun`, `pmoTest`, `apiTest`. CLI và ticket BUG tạo từ room (B4) dùng mặc định: branch ticket, SA đề xuất mức, Dev tự chạy.
  - **Branch**: "Tạo và checkout branch ticket khi triển khai" (như cũ) hoặc "Code thẳng trên nhánh nền" (= nút `direct` đã có ở bước triển khai, nay chọn được ngay lúc tạo).
  - **Mức rủi ro**: PMO đặt sẵn thì giữ nguyên: luật cứng FR-103 không tự nâng khi rời phân tích và đề xuất `set_risk` của SA/Dev bị bỏ qua (ghi history). Khác FR-103: PMO đã quyết trước khi thấy phân tích; đổi lại được bất cứ lúc nào qua "Đổi mức rủi ro". Chọn Nhẹ = bỏ cổng chốt giải pháp, cổng duyệt kết quả vẫn còn.
  - **Dev tự triển khai ngay khi sẵn sàng** (mặc định bật): ticket vừa vào `READY` (PMO chốt, hoặc mức Nhẹ) thì DevMap tự chạy hàng đợi, không chờ PMO bấm "Dev triển khai". Vẫn một Dev mỗi dự án, theo thứ tự hàng đợi. Chỉ tính bước chuyển vào `READY` thấy được trong lúc chạy: khởi động lại không tự chạy mọi ticket đang Sẵn sàng. Bỏ tick = PMO tự bấm như cũ; hàng đợi do DevMap tự chạy bỏ qua các ticket này, hàng đợi PMO bấm thì vẫn lấy.
  - **PMO tự test**: bước `integration_test` của gate được ghi là đã bỏ qua ngay từ đầu (không bật `env_unavailable` vì thiếu môi trường test), SA viết mục "Hướng dẫn PMO tự test" trong verify.md (cách chạy, từng bước theo AC, kết quả mong đợi).
  - **Bộ test API curl/Postman**: Dev ghi `api-tests.md` (tài liệu mới của ticket, chỉ Dev ghi): mỗi AC một lệnh curl với `{{baseUrl}}`, `{{token}}`, không ghi bí mật thật (vẫn qua lớp che). Postman nhập thẳng curl (Import → Raw text) nên không sinh file collection riêng. ponytail: DevMap không tự chạy các lệnh này; thêm bước gate chạy curl khi có môi trường test cố định.
- **Hàng đợi không dừng cả dòng khi một ticket lỗi** (khác FR-07 / AC-04 "ticket lỗi thì hàng đợi dừng"): ticket không bắt đầu được (repo bẩn, chồng file, phụ thuộc) hoặc bị trả về/lỗi khi đang triển khai được bỏ qua trong lượt chạy đó và chờ PMO; ticket kế tiếp chạy luôn. Mỗi ticket bị bỏ qua tối đa một lần mỗi lượt, nên không lặp.
- Các chỗ chặn còn lại cố ý giữ: hai cổng PMO (trừ mức Nhẹ), `needs_pmo` sau 3 lần tự sửa, chồng file với ticket khác, push chỉ khi PMO đồng ý.

## D-91 PMO yêu cầu (01/12/2026): code trên nhánh hiện tại, chỉ commit một lần khi PMO chốt
- **Nhánh làm việc** theo tuỳ chọn Branch của ticket: "Tạo và checkout branch ticket" như cũ (pull nhánh nền rồi checkout branch ticket); "Không tạo branch" (`direct`) nay **không checkout gì**: code trên nhánh repo đang checkout lúc bắt đầu (nhớ lại ở các lần pull sau), pull nhánh nền vào nhánh đó, push vào chính nhánh đó. Trước đây `direct` luôn checkout nhánh nền. Repo đang detached HEAD thì từ chối.
- **Dev không commit** (khác FR-26 "commit mang mã ticket" ở từng bước, FR-94 "commit WIP"): bỏ công cụ `commit` của agent Dev và việc DevMap tự commit file Dev bỏ sót cuối phiên; bỏ nút Commit ở tab Code; dừng an toàn/tạm dừng/huỷ/thay đổi giữa chừng giữ nguyên code chưa commit (không còn `WIP(<id>)`).
- **Gate và SA kiểm chứng nhận code bằng cây git của file trên đĩa** (`gateHead` = tree, gồm cả file chưa commit/chưa track, theo .gitignore; dựng bằng index tạm, không đụng index thật): sửa gì sau khi gate đạt là phải chạy lại gate. Bỏ bước gate "uncommitted". "Bỏ qua gate" của PMO không còn bắt commit trước. Diff (tab Code, `git_diff` của agent, BugCaseGuesser) tính từ nhánh nền tới cây đó nên thấy cả file mới chưa track.
- **Commit duy nhất ở "Xác nhận push"**: DevMap kiểm cây hiện tại đúng cây đã qua gate, kiểm file bí mật/phạm vi cần PMO duyệt, commit một lần với message `{mẫu commit}` + tên ticket, rồi push. Push lỗi bấm lại chỉ push (commit đã có). Done chỉ khi code (kể cả phần chưa commit) đã được commit và push.
- **Hai ticket cùng repo** (hàng đợi): ticket chờ PMO (chờ push, tạm dừng, chờ chốt lại) còn code chưa commit thì khi ticket khác cần repo, DevMap **cất** code đó vào `refs/devmap/parked/<branch>` (một snapshot, không nằm trên nhánh), dọn file; checkout lại nhánh đó thì code về đĩa, vẫn chưa commit. Xác nhận push khi repo đang ở ticket khác thì commit snapshot thẳng lên nhánh không cần checkout. Ticket đang IMPLEMENT/VERIFY vẫn giữ repo như cũ. Nhánh bị thêm commit trong lúc cất → từ chối, PMO xử lý tay.
- Mỗi lần pull nhánh nền (đầu mỗi phiên Dev), code chưa commit của chính ticket được stash rồi áp lại; pull lỗi thì trả code về nhánh cũ, không để kẹt trong stash (nếu áp lại lỗi thì báo mã stash).
- Ngoại lệ còn lại: **"Chuyển sang máy khác" (FR-55)** vẫn tạo commit WIP để push sang máy kia (PMO xác nhận), nên ticket đó sẽ có hai commit. `dev.json` cũ có `gateHead` là mã commit: chạy lại gate một lần.
- ponytail: snapshot cất code chỉ cho nhánh ticket; ticket `direct` còn code chưa commit vẫn giữ repo tới khi push.

## D-92 PMO yêu cầu (04/12/2026): "Đổi trạng thái" bằng tay sang trạng thái bất kỳ
Bug: PMO không chuyển được ví dụ `CANCELLED → ANALYSIS`, `ANALYSIS → DONE` vì D-83 giới hạn D-72 trong bảng CR-04 §7 và chặn vào/ra `PAUSED`/`CANCELLED`.
- `forceStatus` bỏ kiểm bảng §7 và chặn trạng thái phụ: PMO chọn trạng thái bất kỳ khác hiện tại, vẫn bắt buộc lý do, vẫn chỉ PMO, vẫn từ chối khi agent đang chạy, vẫn ghi history.md, không tự chạy agent.
- Vào `PAUSED` ghi `previous_status` = trạng thái cũ để "Tiếp tục" quay lại đúng chỗ; rời `PAUSED`/vào trạng thái khác xoá `previous_status`.
- Bất biến 6 (FR-130) vẫn áp cho mọi bước chuyển của luồng (`transition`, agent, DevMap); đây là lối thoát có chủ đích của PMO, giống "change status" của Jira. Khác CR-04 §11.6 ở điểm này.

## D-93 PROMPT_OPTIMIZE bước 1: đo token (FR-131, FR-132)
- Mỗi lần gọi agent ghi một dòng vào `<data>/logs/tokens.jsonl` (`TokenLog`): thời điểm, ticket, vai, bước, model, số lượt, token vào/ra/đọc cache/ghi cache, USD, và **ước tính** token của từng thành phần đầu vào. Chỉ tên và số, không ghi nội dung.
- Bước = `chế độ/trạng thái lúc bắt đầu`, hoặc `sync/<loại sự kiện>` (ví dụ `ask/analysis`, `verify/verify`, `sync/proposal`).
- Thành phần: `system:prompt|rules|conventions|lessons|plugins`, `ticket`, `doc:<file>`, `graph`, `notes`, `task`, `pmo`, `change`, `doc:refs`, `tool:<tên công cụ>` (kết quả công cụ cộng dồn trong phiên). `ContextBuilder` cắt theo đúng chỗ nó ghép chuỗi, không tách lại theo tiêu đề Markdown (tài liệu ticket cũng có `##`).
- Claude Code chỉ báo tổng token của cả phiên, không báo theo thành phần. Vì vậy thành phần dùng ước tính (`TokenLog.estimate`: 4 ký tự ASCII ≈ 1 token, ký tự khác ≈ 1 token, sai khoảng ±20%), còn tổng lấy đúng số của provider. Model và số lượt lấy từ `modelUsage` và `num_turns` trong dòng `result`.
- Báo cáo: `devmap tokens report <dự án> [--ticket] [--since]` và mục "Token" ở trang Cấu hình (`GET /api/projects/{p}/tokens`). Có thêm "quy theo giá" (vào + 0,1 đọc cache + 1,25 ghi cache + 5 ra), vì tổng token thô gần như chỉ là đọc cache (xem TOKEN_BASELINE.md mục 2).
- FR-133 (5 ticket mẫu với agent thật) chưa chạy: tốn hạn mức tài khoản, chờ PMO đồng ý. TOKEN_BASELINE.md đã có hiện trạng từ 595 lần gọi thật và cách chạy.

## D-94 PROMPT_OPTIMIZE bước 2: định dạng tài liệu, index.json, lint, migration (FR-134 → FR-143)
- `DocFormat` giữ bộ mục cố định theo PROMPT_OPTIMIZE 2.2 (`## Tên {#mã}`), front matter, cách tách mục và đối tượng, và dựng `index.json`. `DocLint` kiểm tài liệu. Agent nhận quy tắc qua `prompts/docs-format.md` (phần tĩnh của system prompt, được cache).
- Front matter do DevMap tự ghi khi lưu (`TaskRepository.writeDoc`, chỗ duy nhất mọi lần ghi đi qua): `doc`, `format: 2`. Không ghi giờ hay phiên bản vào front matter, để diff giữa các phiên bản không đổi vô cớ. Agent và prompt nhận tài liệu đã bỏ front matter. Trang đọc bỏ front matter và `{#mã}` khi hiển thị (`lib.js readable`); thẻ đầu trang làm ở bước 5.
- Tên mục giữ đúng chữ mà code đang dò, để các chỗ đọc tài liệu cũ vẫn chạy:
  - "Ca kiểm thử" mang mã `{#case-bien}`: `set_status` kiểm chữ "biên" trong nội dung mục, nên tên mục không được chứa chữ "biên".
  - "Ảnh hưởng tới code đang làm" là mục tuỳ chọn của plan.md.
  - "Bước đã bỏ qua" là mục tuỳ chọn của verify.md, DevMap ghi kèm `{#bo-qua}`.
  - Câu hỏi cho PMO nằm ở `### Câu hỏi chờ PMO` trong mục "Còn mở" của summary.md (mẫu dò chấp nhận mọi cấp tiêu đề).
- Khác PROMPT_OPTIMIZE:
  - `summary.md` theo bảng 2.2 (Trạng thái, Đã chốt, Đang làm, Còn mở), không có mục "Tóm tắt" vì cả file đã là tóm tắt.
  - `history.md` giữ dạng dòng `- thời điểm · nguồn · sự kiện`, không đổi sang bảng: 4 chỗ đang đọc dạng này (docstats.js, thống kê chất lượng FR-115, chi tiết ticket, nhật ký), và file này không bao giờ vào ngữ cảnh agent (FR-147).
  - Phiên bản cũ vẫn ở `versions/<doc>.v<n>.md` (FR-09), tương đương `versions/<file>/v<n>.md`. Agent không đọc được phiên bản cũ: `get_ticket_docs` chỉ nhận tên tài liệu hiện tại.
- Đối tượng có mã chỉ được định nghĩa ở file gốc: AC, BR, Q ở analysis.md; D, T, R ở plan.md. Định nghĩa là dòng bảng, gạch đầu dòng hoặc tiêu đề `###` bắt đầu bằng mã; mọi chỗ khác chỉ là trích dẫn.
- Lint gồm hai mức:
  - Lỗi: thiếu mục, sai thứ tự, mã trùng, mã được nhắc nhưng không tồn tại, bí mật chưa che.
  - Cảnh báo: vượt độ dài (FR-138), định nghĩa nằm ngoài file gốc, câu gần giống nhau giữa hai file (từ 8 từ, độ giống Jaccard ≥ 0,8), file chưa chuyển định dạng.
- File cũ chỉ nhận một cảnh báo FORMAT, không bị báo hàng loạt lỗi. Giới hạn độ dài cấu hình ở `config.yml` mục `docs.limits`.
- Lint chạy sau mỗi `write_ticket_doc`, kết quả trả trong câu trả lời của công cụ; prompt yêu cầu agent sửa hết lỗi trước khi kết thúc phiên. DevMap không chặn kết thúc phiên vì lỗi lint, để agent không lặp vô hạn.
- Migration (`devmap docs migrate`): mỗi tài liệu cũ gọi model rẻ (`docs.migrate_model`, mặc định `haiku`) một lần, không có công cụ: `ClaudeCodeProvider` nhận `mcpUrl` null thì chạy với cấu hình MCP rỗng. Trước khi chuyển, bản cũ chép vào `backup/format1/`. Kết quả không có `{#` thì giữ nguyên bản cũ và báo cần PMO xem lại. task.md cũ được thêm mục "Tóm tắt" lấy từ `spec.json`, không gọi LLM. Token của lần chuyển ghi vào `tokens.jsonl` với bước `migrate/<file>`.
- AC-74 (PMO đồng ý 05/12/2026): ngoài tổng token thô, so sánh thêm token quy theo giá (`TokenLog.Row.priced`).

## D-95 PROMPT_OPTIMIZE bước 3: bộ dựng ngữ cảnh theo vai × bước, doc_index/doc_get, ngân sách token (FR-144 → FR-147)
- Bước của một phiên (`ContextBuilder.step`):
  - `sa.first`: SA phân tích, chưa có analysis.md.
  - `sa.reanalysis`: SA phân tích lại, đã có analysis.md.
  - `sa.answer`: SA trả lời sau khi đã phân tích.
  - `sa.verify`: SA kiểm chứng.
  - `dev.implement`: Dev ở ready hoặc implement.
  - `dev.answer`: Dev trước khi PMO chốt.
  - `sync`: phiên tự kích hoạt (đề xuất, thay đổi tài liệu). Bảng PROMPT_OPTIMIZE gọi đây là "Dev · phản ứng đề xuất".
- Bảng nạp mặc định nằm ở `DocsConfig.CONTEXT`; PMO đổi được trong `config.yml` mục `docs.context.<bước>`. Thứ tự trong danh sách là thứ tự ưu tiên.
  - Mỗi mục là: một tài liệu, một mục (`plan.md#giai-phap`), `graph`, hoặc `asked` (mã và tên mục có trong câu hỏi của PMO).
  - `config.yml` chỉ lưu phần PMO đổi, không chép bảng mặc định vào, để lần nâng cấp sau đổi được mặc định.
- Khác bảng PROMPT_OPTIMIZE:
  - SA · phân tích lần đầu nạp thêm `summary.md`: câu hỏi và trả lời trước khi có analysis.md chỉ nằm ở đó.
  - Dev · triển khai nạp nguyên mục Việc theo repo (T) và Tiêu chí nghiệm thu (AC), không lọc theo repo đang làm. Mục này thường nhỏ, và lọc sai thì Dev thiếu việc.
  - SA · kiểm chứng nạp thêm Ca kiểm thử (sa.md yêu cầu đối chiếu ca kiểm thử với test) và Ảnh hưởng (để kiểm các chỗ gọi). Diff code và kết quả test vẫn lấy qua `git_diff` và `verify_facts`, như trước.
  - SA · phân tích lại nạp BR, AC và Ảnh hưởng hiện có. Phần thay đổi đến từ câu hỏi của PMO hoặc mô tả bug.
- Ngân sách (`docs.budget.<bước>`, mặc định 6.000–9.000 token) tính trên prompt của phiên. System prompt không tính vì là phần tĩnh, được cache.
  - Vượt ngân sách thì bỏ cả mục từ cuối danh sách, không cắt giữa mục.
  - Prompt ghi dòng "Bỏ vì vượt ngân sách …". Nhật ký token ghi `dropped:<mục>`.
  - Phần luôn phải gửi (đầu phiên, nhiệm vụ, câu hỏi PMO) mà vẫn vượt thì ghi `budget:over`. Vì vậy AC-76 kiểm được bằng nhật ký.
  - Bỏ giới hạn cắt 12.000 ký tự của mỗi tài liệu.
- Cuối prompt có danh sách "Mục chưa nạp" (mã mục, tên, số token), để agent lấy bằng `doc_get` khi cần.
- Công cụ mới:
  - `doc_index`: mục lục tài liệu, đánh dấu `*` thứ đã có trong phiên.
  - `doc_get(ids)`: lấy mục hoặc đối tượng theo mã.
  - Hai công cụ không nhận tham số ticket, vì phiên MCP đã gắn với một ticket.
  - Token của mỗi lần lấy ghi vào báo cáo dưới `tool:doc_get` (FR-145).
  - Kết quả đi qua lớp che bí mật như mọi công cụ khác.
- FR-147:
  - Phiên giữ hash của từng thứ đã gửi, trong prompt và qua `doc_get`. `doc_get` trả "đã có trong ngữ cảnh" khi hash không đổi.
  - `history.md` không còn đọc được qua `get_ticket_docs`. Danh sách file PMO đã duyệt (trước đây agent tra trong history.md) nay được đưa vào prompt kiểm chứng.
- `write_ticket_doc` có thêm tham số `section`: chỉ thay mục đó (`DocFormat.replaceSection`), các mục khác giữ nguyên.
  - Agent chỉ có một phần tài liệu thì không còn phải ghi lại cả file và làm mất mục chưa đọc.
  - Đầu ra cũng ngắn hơn.
  - Ghi cả file mà thiếu mục thì lint báo MISSING.
- Tài liệu bố cục cũ (không có mục bắt buộc nào của định dạng mới, chưa migrate) vẫn được nạp nguyên file như trước. Front matter thôi chưa đủ để coi là định dạng mới, vì DevMap gắn front matter vào mọi lần ghi.
- Sửa lỗi phát hiện khi chạy baseline (không thuộc tối ưu):
  - Lỗi: Dev chuyển sang `verify` trong lúc một phiên SA khác đang chạy thì DevMap bỏ qua bước kiểm chứng và không thử lại; ticket đứng ở Kiểm chứng.
  - Sửa: phiên SA nào kết thúc (trừ chính phiên kiểm chứng) mà ticket đang `verify` và SA rảnh thì SA kiểm chứng.

## D-96 PROMPT_OPTIMIZE bước 4: cache, rút gọn kết quả công cụ, đầu ra, chọn model (FR-148 → FR-153)
- FR-148: phần tĩnh của system prompt theo thứ tự cố định: prompt theo vai → coding convention → quy tắc kiến trúc → lessons → plugin.
  - Các danh sách (branch bảo vệ, repo, thư mục tham khảo) được sắp xếp, để byte giống nhau giữa các lần gọi.
  - Phần tĩnh không có thời gian, mã ticket hay đường dẫn máy. Test kiểm hai ticket khác nhau nhận cùng một system prompt.
  - Không có "schema chung" riêng: chữ ký và schema nằm ở graph, là phần động theo ticket.
- FR-149: DevMap không đặt được điểm ngắt cache. Claude Code tự cache system prompt (truyền riêng khỏi prompt), nên phần tĩnh giữ nguyên byte là đủ để trúng cache; tỷ lệ trúng đã có trong báo cáo token (bước 1).
  - DevMap giữ hash từng phần tĩnh của lần gọi trước theo dự án và vai. Phần nào khác thì nhật ký token ghi `static-changed:<phần>`, để biết vì sao cache trượt.
  - Hash giữ trong bộ nhớ: lần gọi đầu sau khi khởi động lại không so được.
- FR-150: `add_lesson` nhận thêm thẻ; dòng có dạng `- ngày · ticket · [thẻ] nội dung`.
  - Bài học trùng nội dung (bỏ dấu, bỏ hoa thường) thì không thêm.
  - System prompt chỉ nạp các bài học mới nhất (`docs.lessons_max`, mặc định 40), để phần cache không lớn mãi.
  - Bài học cũ hơn được nạp vào prompt của phiên khi thẻ của nó có trong yêu cầu (spec.json) hoặc câu hỏi của PMO.
  - lessons.md vẫn giữ đủ mọi dòng, không xoá.
- FR-151:
  - Mỗi bước gate giữ tối đa 2.000 dòng cuối của log (trước đây 60). Bản này lưu nguyên trong `evidence/`.
  - Agent (`run_quality_gate`) và tests.md nhận bản rút gọn (`ToolOutput.digest`): dòng tổng của test, mỗi test fail (tên, thông báo, 10 dòng stack đầu) và lỗi biên dịch.
  - Log không phải kết quả test thì giữ 100 dòng đầu, 100 dòng cuối, kèm dòng "đã lược N dòng".
  - Không đổi `git_diff`: nó đã chỉ là diff của ticket (worktree so với commit nền), lọc được theo file, và bị giới hạn độ dài như mọi công cụ.
  - DevMap không có công cụ truy vấn DB, nên phần kết quả truy vấn DB không áp dụng.
- FR-152: quy tắc đầu ra nằm trong `prompts/docs-format.md` (phần tĩnh):
  - Không nhắc lại đầu vào.
  - Câu trả lời trong room tối đa 5 dòng.
  - Sửa tài liệu thì ghi theo mục (`section`).
  - Kết quả đầy đủ chỉ đọc khi cần.
  - Bảng "Service ảnh hưởng" của lần phân tích đầu chuyển từ câu trả lời sang plan.md mục Ảnh hưởng.
- FR-153: phân loại room, case A/B, mức ảnh hưởng (luật cứng), rút gọn kết quả công cụ và lint đều là code tất định, không gọi LLM, nên không cần model.
  - Chọn model áp dụng cho các phiên agent, theo `docs.models` (khoá là vai.bước hoặc `sync.<loại sự kiện>`).
  - Mặc định dùng `sonnet` cho các phiên chỉ phân loại hoặc ghi nhận: SA xem đề xuất của Dev, SA ghi nhận code PMO tự sửa, Dev đọc phản hồi đề xuất, Dev đọc lại sau hoàn tác. Migration dùng `haiku` (bước 2).
  - Phân tích, viết code, kiểm chứng dùng model mặc định của Claude Code (model mạnh).
  - `room.verify_model` cho ticket DEEP vẫn được ưu tiên.
  - Giá trị rỗng trong config.yml tắt một tuyến mặc định. Báo cáo token đã tách theo model.

## D-97 PROMPT_JIRA: tích hợp Jira theo dự án, một chiều (FR-161 → FR-186)

- **Phiên bản API đã dùng** (đối chiếu file OpenAPI chính thức của Atlassian, tải ngày 07/12/2026, vì trang tài liệu không đọc được bằng công cụ tự động):
  - Cloud: `swagger-v3.v3.json` (REST v3, bản `1001.0.0-SNAPSHOT`). Endpoint: `GET /rest/api/3/myself`, `GET /rest/api/3/serverInfo`,
    `GET /rest/api/3/project/search?action=create`, `GET /rest/api/3/issue/createmeta/{key}/issuetypes[/{id}]` (bản cũ `/issue/createmeta` đã deprecated),
    `GET /rest/api/3/search/jql` (bản `/rest/api/3/search` đang bị gỡ), `POST /rest/api/3/issue`, `POST /rest/api/3/issue/bulk` (tối đa 50),
    `POST /rest/api/3/issueLink`, `PUT /rest/api/3/issue/{key}`, `GET /rest/api/3/issue/{key}`, `POST …/comment`, `POST …/remotelink`, `GET /rest/api/3/field`,
    `GET /rest/api/3/project/{key}/components`. Mô tả dạng ADF.
  - Server/Data Center: `jira_software_dc_11003_swagger.v3.json` (Jira Software DC 11.3). Cùng các endpoint dưới `/rest/api/2`, tìm kiếm bằng
    `GET /rest/api/2/search`, danh sách project bằng `GET /rest/api/2/project`, mô tả dạng wiki markup, xác thực Bearer PAT.
  - Liên kết *blocks*: `outwardIssue` = issue chặn, `inwardIssue` = issue bị chặn (theo mô tả "comment thêm vào issue outward" của Atlassian). **Cần PMO kiểm với Jira thật.**
- **Token**: kho khóa của hệ điều hành qua `git credential` (Git Credential Manager → Windows Credential Manager / macOS Keychain / libsecret), cùng cơ chế
  D-44 đã dùng cho git, không thêm thư viện. Tên mục `jira.<dự án>.devmap.invalid` (host giả, không trùng remote thật). Gọi không tương tác
  (`GCM_INTERACTIVE=never`, `GCM_PROVIDER=generic`). Máy có `credential.helper` trống hoặc `store` (lưu chữ thường) bị từ chối lưu token.
  Email Cloud lưu cùng token (trường username), không ghi vào `config.yml`.
- **Thẻ suy ra từ trạng thái, không bám sự kiện**: mỗi lần room đọc thẻ, DevMap dựng lại bản nháp từ tài liệu và so với `jira.json`.
  - "Đẩy lên Jira": `push_after: analysis` → ticket đã rời Phân tích; `approval` → PMO đã chốt; và chưa có gì trên Jira, chưa bấm Bỏ qua.
  - "Cập nhật Jira": dấu (hash) của từng mục lúc dựng khác dấu đã lưu khi đẩy. Không hiện khi ticket đang Phân tích (SA đang viết dở).
  - Ưu điểm: máy B (sau đồng bộ folder dữ liệu) thấy đúng thẻ, không có sự kiện nào bị lỡ.
- **Chống trùng**: mỗi mục có một label riêng: `devmap-<mã>-T<n>` (theo SRS), thêm `devmap-<mã>-main` (issue cha), `devmap-<mã>-epic`,
  `devmap-<mã>-G-<nhóm>` (Story theo nhóm). Trước khi tạo, DevMap kiểm `jira.json` rồi tìm theo label. `jira.json` được ghi sau mỗi issue tạo xong.
- **PMO sửa cây**: gộp (một issue mang mọi label `T<n>` của các mục gộp, `jira.json` trỏ các `T-n` về cùng key), tách (mục mới `T-3.2`, không có dấu gốc
  nên không bao giờ bị đề xuất comment "không còn trong phạm vi"), bỏ (ghi vào `dropped`, không đề xuất tạo lại khi cập nhật).
  Server làm sạch lại mọi chữ từ trình duyệt (lọc bí mật, bỏ code, đường dẫn) và tự gắn lại label hệ thống, loại issue.
- **Dấu nội dung (FR-181)**: `sent` = hash của tiêu đề + chữ trong mô tả (bỏ khoảng trắng, ký hiệu định dạng), tính trên đúng bản đã gửi; Jira
  có thể thêm thuộc tính vào ADF nhưng chữ giữ nguyên. Chọn "Giữ bản Jira" thì DevMap lấy bản Jira làm mốc, không đề xuất lại cho tới khi plan đổi tiếp.
- **Hàng đợi khi mất mạng**: phần đã duyệt lưu ở `jira.json.pending`; bộ hẹn giờ mỗi phút (khi `devmap serve` chạy) gửi lại. 429 chờ `Retry-After` (tối đa 3 lần, tối đa 120 giây).
- **Ghi key về** (FR-176): `external_ref` trong task.md; cột `Jira` thêm vào bảng `T-n` của plan.md, ghi thẳng file (không tạo phiên bản plan mới, không kích hoạt
  đồng bộ agent: đây là sổ sách của DevMap). SA viết lại cả plan thì cột mất, lần cập nhật sau ghi lại; chip trong trang tài liệu đọc từ cột này.
- **Branch và commit (FR-177)**: branch chưa tạo ở repo nào thì mã ticket trong tên branch được thay bằng key issue cha. Commit thêm dòng cuối
  `Refs: <key sub-task của repo>` (không có sub-task thì key issue cha), chỉ khi tích hợp đang bật.
- **Ngưỡng Epic**: "số service" tính bằng số repo khác nhau mà các `T-n` chạm (mỗi repo coi là một service). "Nhiều nhóm tính năng" = ≥ 2 giá trị cột Nhóm.
- **Issue cha trong chế độ Epic** là Epic: `external_ref` = key Epic, Story theo nhóm dùng loại issue của ticket.
- **Tiêu đề AI (FR-167)**: model rẻ (`docs.migrate_model`, mặc định haiku), không công cụ, một lần cho mọi tiêu đề chưa có; kết quả giữ ở `jira.json.titles`
  nên không gọi lại. Dấu so sánh cập nhật tính trên tiêu đề theo mẫu, nên câu chữ AI khác nhau không tạo cập nhật giả.
- **Link PR (FR-184)**: DevMap không tạo PR, nên link là branch đã push (`https://<host>/<repo>/tree/<branch>`, GitLab `/-/tree/`), `globalId`
  `devmap:<repo>:<branch>` để gọi lại chỉ cập nhật link cũ.
- **Server/DC**: danh sách project là các project tài khoản thấy được (API v2 không lọc theo quyền tạo); project không tạo được issue sẽ báo lỗi ở bước metadata.
  Epic Link / Epic Name tự dò qua `GET /rest/api/2/field` (`gh-epic-link`, `gh-epic-label`), Epic Name lấy tiêu đề Epic.
- **Lọc nội dung (FR-172)**: bỏ khối ``` (code, kết quả truy vấn), đường dẫn máy (`C:\…`, `\máy\…`, `/home/…`, `/Users/…`…), rồi qua lớp lọc bí mật của dự án.
- **Metadata** lưu tạm ở `~/.devmap/jira-meta/<dự án>.json` (của máy, không đồng bộ). Lưu cấu hình đang bật cần metadata của đúng project để kiểm trường bắt buộc.
- **Không có hàm** chuyển trạng thái hay xoá trong `JiraClient` (test AC-95 quét bằng reflection và quét mọi request của bộ test). Issue `devmap-test` do PMO tự xoá.
- Khác với CLAUDE.md (commit nhỏ theo bước, prefix `JIRA:`): theo yêu cầu của PMO ngày 17/11/2026, chưa commit cho tới khi PMO kiểm và duyệt, rồi gộp một commit.

## D-98 Jira: project và ticket cha chọn theo từng ticket (bổ sung D-97)

- **Vì sao**: mỗi ticket chạm repo khác nhau, thuộc project Jira khác nhau; có khi việc đã có issue cha trên Jira (Epic/Story do BA tạo).
- **Lúc tạo ticket** (chỉ khi Jira bật): chọn **Project Jira** (danh sách project tài khoản có quyền tạo, mặc định `project_key` của cấu hình;
  máy chưa có token thì chỉ có project mặc định) và **Mã ticket cha** tuỳ chọn (dạng `KEY-123`). Sai định dạng thì từ chối trước khi tạo ticket.
- **Lưu ở `tasks/<mã>/jira.json`** (`project`, `parent`), không thêm trường vào task.md: đây là dữ liệu Jira của ticket, đồng bộ cùng folder dữ liệu.
  `jira.json` chỉ có hai trường này không làm thẻ "Đẩy lên Jira" hiện sớm; menu ⋯ → Đẩy lên Jira giờ ghi `asked: true`
  (file cũ do menu tạo, không có `project`/`parent`, vẫn tính là đã yêu cầu).
- **Có ticket cha**: project lấy theo tiền tố của mã cha (Sub-task phải cùng project với cha), bỏ qua project đã chọn. Bản nháp chế độ `subtask`:
  - mỗi `T-n` một Sub-task dưới issue cha, **không áp ngưỡng chia / Epic** (Sub-task không lồng được);
  - plan.md chưa có `T-n`: chính ticket là một Sub-task (ref `ticket`, label `devmap-<mã>-ticket`).
  - Issue cha **không bao giờ bị tạo hay sửa**: trên thẻ hiện là "issue cha có sẵn", không có dấu nội dung nên không vào thẻ Cập nhật Jira.
  - Trước khi đẩy, DevMap đọc issue cha: không có / không đọc được → báo lỗi; là Sub-task → từ chối.
  - `external_ref`: key Sub-task của ticket nếu có (và đổi tên branch như D-97), không thì key issue cha **nhưng không đổi tên branch**
    (nhiều ticket chung một cha sẽ trùng branch). Commit `Refs:` dùng Sub-task của repo, rồi Sub-task của ticket, rồi issue cha.
- **Project khác project cấu hình**: metadata tạo issue đọc mới mỗi lần đẩy/cập nhật (không ghi đè cache của project mặc định), kiểm loại issue và
  trường bắt buộc **chỉ cho các loại issue lần đẩy này dùng**. Ánh xạ loại issue, component, giá trị mặc định dùng chung cấu hình dự án;
  component không có trong project đích thì bỏ qua (như D-97).

## D-99 Jira: mô tả task, chỉ nhãn đã cấu hình, chia task theo hàm/logic (bổ sung D-97)
- **Mô tả task**: bảng `T-n` có thêm cột `Mô tả` (1–3 câu: hàm/logic làm gì, đầu vào, đầu ra, BR). Cột này thành mục `## Mô tả` đầu mô tả
  Sub-task, rồi `## Thông tin` (việc, repo, file/class/hàm, ước lượng, phụ thuộc) và AC. Thẻ "Đẩy lên Jira" cho sửa mô tả mọi issue, không chỉ cha.
  Trước đây tiêu đề cột "Mô tả" được hiểu là "Việc"; nay là cột riêng.
- **Nhãn**: DevMap không tự gắn `devmap`, `devmap-<mã>`, `devmap-<mã>-T<n>` nữa; chỉ gắn nhãn PMO cấu hình: nhãn tuần (mặc định `Week_{w}`)
  và nhãn rủi ro khi PMO điền (mặc định rỗng). Hệ quả: bỏ bước tìm issue theo label trước khi tạo (FR-175); chống trùng chỉ dựa vào
  `jira.json` (lưu sau mỗi issue / mỗi lô). Nếu DevMap chết đúng giữa lúc Jira trả key và lúc lưu, Thử lại có thể tạo trùng, PMO xoá tay.
- **Chia nhỏ**: mỗi `T-n` là một hàm (thêm/sửa) hoặc một logic (business rule, nhánh, kiểm tra hợp lệ, truy vấn), ước lượng ≤ ~0,5 ngày.
  Prompt SA và `docs-format.md` ghi quy tắc; lint cảnh báo `T_SPLIT` (cột File/class/hàm có nhiều mục), `T_DESC` (thiếu cột Mô tả),
  `T_ESTIMATE` (> 1 ngày).
- **Tiền tố tiêu đề** `jira.title_prefix` (mặc định `[BE]`, `""` = không thêm): đứng trước tiêu đề mọi issue DevMap tạo, không lặp lại khi
  PMO sửa tiêu đề; khi bật tiêu đề AI, model nhận tiêu đề không có tiền tố, DevMap gắn lại sau.

## D-100 Tạm dừng / Kết thúc task commit WIP; "Kết thúc task" kèm SA rà code
- **Tạm dừng**: sau khi SA/Dev dừng an toàn, code chưa commit của từng repo thành một commit WIP mang mã ticket trên nhánh ticket
  (`WIP: paused by PMO`), cùng kiểm tra scope và file bí mật như mọi commit; **không push**. Đúng AC-62 của CR-04 ("có commit WIP"),
  trước đây code để nguyên chưa commit. Repo bị từ chối commit (file bí mật, scope chưa duyệt) hoặc ticket code thẳng trên nhánh nền:
  không commit, code vẫn trên đĩa, lý do ghi vào nhật ký; tạm dừng vẫn thực hiện. Cây code không đổi nên gate đã đạt vẫn giữ; khi PMO
  xác nhận push, các commit WIP được push cùng.
- **Kết thúc task** (menu ⋯, chỉ PMO, bắt buộc lý do): code chưa commit thành commit WIP (`WIP: finished by PMO`) theo đúng quy tắc
  của tạm dừng ở trên, không push; rồi ticket chuyển Done ngay như "Đổi trạng thái" (bỏ qua gate, push), cập nhật
  changes.md, rồi tự mở một phiên SA rà code (git_diff, đối chiếu spec.json, plan.md) và cập nhật summary.md, plan.md cho khớp code thật.
  SA không sửa code, không push.

## D-101 Chế độ "Ra ngoài" qua Telegram bot (PROMPT_TELEGRAM: FR-187 → FR-222, AC-99 → AC-113)
Tóm tắt để cập nhật SRS ở `docs/CHANGE-TELEGRAM.md`. Package `com.devmap.telegram`.
- **Telegram Bot API (đã đọc core.telegram.org/bots/api)**: mọi phản hồi là `{ok, result}` hoặc `{ok:false, error_code, description,
  parameters.retry_after}`; 429 chờ đúng `retry_after` rồi gửi lại (tối đa 3 lần). `getUpdates` long polling 20 giây; `offset=-1`
  trả về update mới nhất và quên mọi update trước, offset kế tiếp = id đó + 1 (FR-197). Update chỉ được lưu 24 giờ phía Telegram.
  `callback_data` 1–64 byte nên nút chỉ mang `r:<12 ký tự>` trỏ tới bản ghi trong DevMap. `answerCallbackQuery` luôn được gọi (text
  ≤ 200 ký tự). `ForceReply` có `input_field_placeholder` ≤ 64 ký tự. Trả lời tin dùng `reply_parameters` (thay `reply_to_message_id`).
  `deleteMessage`: bot xoá được tin đến trong chat riêng, chỉ trong 48 giờ. `setMyCommands`: lệnh 1–32 ký tự chữ thường. Gửi bằng
  `parse_mode=HTML`, mọi nội dung escape `& < >`. Sửa tin không đổi nội dung ("message is not modified") bị bỏ qua.
- **Một luồng long polling, không webhook** (DevMap chạy localhost). Chỉ nghe khi cần: `ON`, `PAIRING`, PIN đang bật, hoặc đang
  "Lấy chat ID". Mỗi lần bắt đầu nghe lại (kể cả lúc khởi động) đều bỏ tin cũ, nên lệnh gửi trong lúc không nghe không bao giờ được thực hiện.
- **Tương đương với máy (FR-220)**: router gọi đúng service controller gọi (`Orchestrator.transition`, `AgentService.reject/pause/
  resume/clearFlag/skipStep`, `RoomService.send/decide/priority`, `ProposalService.pmoAnswered` + `AgentService.ask` như tab Câu hỏi,
  `JiraPushService.push/skip`). Kênh được đánh dấu bằng `ActionSource` (ThreadLocal) trong lúc gọi: `history.md` thêm ` · source: telegram`
  ở cuối dòng, `audit.jsonl` thêm trường `source` (FR-221). Giao diện không đọc hai chỗ này nên room không có nhãn Telegram.
- **"Phiên bản trạng thái" của nút (§4, FR-222)** = khoá của việc chờ (`PendingItems.Item.key`): cổng chốt gồm `approval_round` +
  version, câu hỏi gồm hash nội dung câu, cờ gồm thời điểm `since`, đề xuất gồm id. Bấm nút: phiên còn sống, chưa quá 24 giờ, việc
  đó còn chờ; không thì "Đã thay đổi, xem lại" / "Đã được xử lý" và bỏ nút. Service vẫn tự từ chối chuyển trạng thái sai như trên máy.
- **Tự tắt khi PMO thao tác trên máy (FR-206)**: `AwayActivityFilter` = mọi request ghi thành công dưới `/api/projects/**` (trừ
  `sync/pull` trang tự gửi khi mở); lệnh CLI thay đổi dữ liệu gọi `POST /api/away/activity` của server đang chạy (token trong `serve.url`).
  Xem, cuộn, đổi tab, báo focus không phải request ghi nên không tắt. Thao tác của PMO từ Telegram không đi qua HTTP nên không tắt.
- **Khoá đồng bộ nhiều máy (FR-198)**: máy "giữ khoá" = không có dự án nào bật đồng bộ, hoặc giữ khoá mềm của ít nhất một dự án đồng
  bộ. Máy không giữ khoá không gọi `getUpdates` (tránh hai máy giành update của cùng bot), không bật được chế độ, không gửi tin.
  Dự án đang chỉ xem trên máy này: không có việc chờ, thao tác từ Telegram bị từ chối như request bị 423.
- **Câu hỏi có phương án (FR-209)**: summary.md không có cấu trúc phương án, nên DevMap tách `a) … b) …` / `(1) … (2) …` trong câu
  hỏi thành nút; `sa.md` thêm một câu yêu cầu SA viết phương án dạng này. Không tách được thì chỉ có "Trả lời khác ✏️".
- **Gộp trong 1 phút (FR-213)**: việc mới của một ticket đợi đủ 60 giây; một việc → một tin có nút; nhiều việc → một tin liệt kê, mỗi
  việc một nút "Mở: …" gửi riêng tin có nút của việc đó. Ngoại lệ: câu hỏi của agent và hai cổng PMO (chốt giải pháp, duyệt kết quả)
  gửi ngay, mỗi việc một tin đủ nội dung và nút: lúc vào `wait_approval` Jira cũng hỏi "Đẩy task lên Jira?" cùng lúc, nếu gộp thì thẻ
  chốt chỉ còn một dòng tiêu đề sau nút "Mở:" và PMO không thấy tóm tắt/rủi ro/AC. Đổi trạng thái mặc định vào bản tin (30 phút); không có gì thì không gửi.
  Giờ yên lặng (mặc định tắt): chỉ gửi mức Ngay với `disable_notification`, bản tin để sau giờ yên lặng.
- **Đồng bộ hai chiều Telegram ↔ máy**: (1) mỗi trang chỉ mở **một** EventSource, `away.js` nghe sự kiện `away` trên chính kết nối
  của trang (HTTP/1.1 cho 6 kết nối mỗi host: hai SSE mỗi tab thì 3 tab là hết, mọi `fetch` treo và trang không cập nhật trạng thái
  PMO vừa chốt trên Telegram); (2) `EventController.onTaskChanged` chạy trước mọi listener khác (`@Order(HIGHEST_PRECEDENCE)`), vì
  listener của `AgentService` có thể khởi động Dev đồng bộ (checkout, pull) hoặc ném lỗi; (3) việc chờ đã được xử lý ở nơi khác (trên
  máy mà chế độ chưa tắt, agent, CLI) thì ở lần quét kế tiếp tin Telegram của việc đó tự đổi thành "Đã được xử lý" và bỏ nút.
- **Khay**: menu thêm "Ra ngoài (Telegram)…" (mở trang với popup mã) / "Tắt chế độ ra ngoài"; tooltip ghi trạng thái. Khi `ON` khay
  không bật popup (việc đi Telegram), về `OFF` thì popup trở lại (FR-207).
- **Giữ máy không ngủ (FR-196)**: một tiến trình con không cần quyền admin (Windows `SetThreadExecutionState` qua PowerShell,
  macOS `caffeinate -w`, Linux `systemd-inhibit`), tự kết thúc khi DevMap tắt.
- **Task đứng (FR-211)**: `StallWatchdog` mỗi 5 phút; "hoạt động cuối" = muộn nhất của `updated` trong task.md và tin room không phải
  thẻ DevMap. Mỗi đợt đứng có một thẻ cảnh báo trong room (để thấy trên máy khi `OFF`). "Chạy tiếp" = `AgentService.continueWork`
  (agent của bước hiện tại chạy lại với câu hỏi "Task đứng…").
- **Lưu trữ**: `~/.devmap/telegram.yml` (theo máy, không đồng bộ); bot token trong kho khóa của hệ điều hành (`OsKeyStore`, tách từ
  `JiraSecrets`, host giả `telegram-bot.devmap.invalid`); PIN chỉ lưu `pbkdf2$120000$salt$hash`; nhật ký bảo mật
  `~/.devmap/logs/telegram-security.log` (không bao giờ có mã, PIN, token, nội dung tin).
- **Lệch / giới hạn** (`ponytail:`): (1) đếm sai PIN, khoá 30 phút, "Duyệt khi tôi quay lại", nút và form chỉ giữ trong bộ nhớ: khởi
  động lại DevMap thì mất (khởi động lại cũng làm mọi nút cũ hết hiệu lực vì phiên mới); (2) "AC thay đổi so với lần trước" chưa so
  diff, tin chốt liệt kê mã AC hiện có; (3) "số test" ở tin duyệt kết quả chưa có, chỉ có AC đạt n/m theo verify.md; (4) tin chỉ chứa
  thông tin của máy đang giữ khoá; máy khác không báo gì; (5) phím tắt Ra ngoài chỉ có tác dụng khi đang mở trang DevMap.
- **Trùng mã**: phần Jira chưa commit (TEST_PLAN mục Jira) đang dùng "FR-187, FR-188" cho chọn project/ticket cha khi tạo ticket;
  PROMPT_TELEGRAM cũng bắt đầu từ FR-187. PMO cần đánh lại số một trong hai khi cập nhật SRS.

## D-102 Ticket Done mở lại sau khi branch đã merge: code bổ sung trên branch mới

- Khi PMO "Bổ sung logic" / "Báo bug" một ticket Done, lần `start` kế tiếp (Dev bắt đầu làm) fetch từng repo và kiểm commit đã push
  (`pushedHead`) có nằm trong nhánh nền (`origin/<base>`) chưa. Có ít nhất một repo đã merge → cả ticket đổi sang branch mới
  `<branch>-r<n>` (n = số lần mở lại, tăng tiếp nếu tên đã có; bỏ hậu tố `-rN` cũ trước khi thêm). Một tên branch chung cho mọi repo
  (mặc định 3 ở CLAUDE.md): repo đã merge tạo branch mới từ nhánh nền, repo chưa merge tạo từ đầu branch cũ để giữ commit chưa merge.
  Chưa merge ở đâu cả → làm tiếp trên branch cũ như trước. Lịch sử ticket ghi lý do đổi branch.
- `pushedHead` của repo ở branch mới đặt lại rỗng (chưa push gì), nên lần `start` sau không đổi branch lần nữa.
- **Giới hạn** (`ponytail:`): chỉ nhận ra merge commit / fast-forward / rebase giữ nguyên commit; squash merge không làm commit đã push
  thành tổ tiên của nhánh nền nên không phát hiện, ticket làm tiếp trên branch cũ. Thêm kiểm tra cây (`git merge-tree`) khi cần.

## D-103 Phòng ticket: Jira thành tab ở cột phải, thẻ chốt giải pháp gọn + modal
- Thẻ Jira (đẩy / cập nhật / chờ gửi / đã đẩy) và dòng "Jira nên là" chuyển từ cột giữa sang tab **Jira** cạnh tab **Thông tin**
  ở cột phải, cột giữ nguyên chiều rộng. Thẻ Jira đang chờ PMO thì tab có dấu ●.
- Khác SRS 10.1 (5): thẻ "Chờ bạn chốt giải pháp" không còn hiện dòng tóm tắt; chỉ còn tiêu đề và 3 nút **Chốt / Không chốt / Xem chi tiết**.
  "Xem chi tiết" mở modal: mức rủi ro, service, mục Tóm tắt của `analysis.md` (không có thì cả file), link plan/AC, và cùng 2 nút quyết định.
  Phím A / R giữ nguyên.
- Các thẻ trên phòng chat nằm chung một vùng tự cuộn, cao tối đa 32vh; cột giữa không cuộn nữa, phần chat luôn lấp phần còn lại của màn hình.

## D-104 Hết token giữa phiên tự kích hoạt: sự kiện chờ, không FAILED
- Phiên do sự kiện đồng bộ mở mà hết hạn mức (ví dụ "You've hit your 5-hour limit") → sự kiện về `PENDING`, hàng đợi của ticket nghỉ tới
  khi hạn mức làm mới rồi tự chạy lại. PMO mở phiên bằng tay thì hết chờ ngay. Trong lúc chờ không báo "Task đứng".
- Sự kiện giữ phiên bản tài liệu và danh sách repo lúc phiên đầu bắt đầu (`start_*` trong payload), nên phần SA đã sửa trước khi bị ngắt
  vẫn qua luật cứng (FR-79) khi chạy lại xong.
- DevMap khởi động lại trong lúc chờ: sự kiện `PENDING` chạy lại ngay; nếu vẫn hết token thì hẹn tiếp.

## D-105 Tự phát hiện repo mới của dự án
- Mỗi lần mở trang (nên cũng là mỗi lần DevMap khởi động và mở trình duyệt) DevMap liệt kê folder cha của các repo đã khai báo, tìm repo
  git chưa thuộc dự án nào. Nút **Quét dự án** ở Tổng quan quét lại. Chỉ xem tên folder và file build, không đọc code, không index: không
  trái AIR-05.
- Chỉ đề xuất, PMO bấm Thêm mới ghi `config.yml`: folder cha có thể chứa repo không liên quan, và nhánh đang checkout chưa chắc là nhánh nền.
- Bỏ qua: repo/folder dữ liệu của dự án khác, git worktree, bản clone thứ hai (cùng remote).

## D-106 Gate không đạt: nút bấm thay cho câu hỏi
- Gate không đạt (ticket `implement`, không có phiên đang chạy): phòng ticket hiện thẻ "Quality gate chưa đạt: <repo>" với **Bỏ qua gate**,
  **Chạy quality gate**, "Xem lỗi gate". Agent vẫn hỏi về bỏ qua gate thì câu đó ở tab Câu hỏi cũng có nút **Bỏ qua gate**.
- Bấm một lần là xong, không phải gõ lý do (bổ sung D-65): lý do lấy từ câu hỏi của agent, không có thì ghi "PMO bấm Bỏ qua gate trên thẻ".
  Còn file cần PMO duyệt (FR-32) hoặc file bí mật thì mở form D-65 với lý do điền sẵn.
- Bỏ qua gate từ bất kỳ nút nào đều đồng bộ: câu hỏi về gate chuyển sang "PMO đã trả lời", gỡ cờ "Dev tự sửa thất bại" và "môi trường
  test không chạy được". Câu hỏi khác của agent giữ nguyên.
- **Giới hạn**: gõ "bỏ qua gate" vào ô trả lời, phòng chat hoặc Telegram vẫn chỉ là tin nhắn cho agent, không đổi trạng thái; phải bấm nút.

## D-107 Agent đọc được file Excel
- `read_reference`, `list_reference` (tìm bằng `contains`) và `get_snippet` đọc được `.xlsx`, `.xlsm`, `.xls`; không thêm công cụ mới. PMO để
  file vào thư mục tham khảo (D-70), hoặc file nằm sẵn trong repo.
- Workbook đổi thành văn bản: dòng 1 là danh sách sheet kèm khoảng dòng, sau đó mỗi hàng có dữ liệu một dòng `Sheet!5 | A=… | C=…`. Công thức
  lấy giá trị đã tính, ngày ghi dạng ISO, kèm ghi chú của ô, sheet ẩn có đánh dấu. Vẫn tối đa 80 dòng mỗi lần.
- Che bí mật: ngoài lớp lọc chung, giá trị giống mật khẩu nằm bên phải ô nhãn, hoặc dưới tiêu đề cột, kiểu "password", "token", "mật khẩu" bị che.
- Thư viện Apache POI (vì cần cả `.xls`, định dạng ngày và số).
- **Giới hạn**: chỉ đọc, không ghi; file tối đa 10 MB; không đọc ảnh, biểu đồ, `.xlsb`, file có mật khẩu.

## D-108 Branch theo mã Jira khi mã có sau
- Ticket nhận mã Jira sau khi đã tạo branch: DevMap thay mã ticket trong tên branch bằng mã Jira ở mọi repo của ticket. Branch chưa push thì
  đổi tên; branch đã push thì tạo và checkout branch mới từ branch cũ, branch cũ trên remote giữ nguyên. Code chưa commit đi theo.
- Giữ branch cũ khi ticket đã đóng, đang chuyển máy, code thẳng trên nhánh nền, hoặc mã Jira là issue cha dùng chung. Đã có branch trùng tên
  mới thì không đổi repo nào và ghi lý do vào nhật ký ticket; lần ghi mã Jira sau sẽ thử lại.

## D-109 Code gọn (SRS bổ sung Chất lượng và độ gọn): cổng gọn viết sẵn trong DevMap
- Khác SRS "Công cụ theo ngôn ngữ": không gọi PMD, CPD, jscpd, ArchUnit, knip, vulture, gocognit… DevMap tự tính trên cây cú pháp đã có
  (JavaParser, tree-sitter): hàm không ai gọi, độ phức tạp, độ dài, độ sâu lồng, trùng lặp, trừu tượng thừa, tách lớp. Lý do: các công cụ đó
  chấm cả repo, mỗi ngôn ngữ một bản cài, còn cổng chỉ được chấm dòng trong diff (NFR-16). Không phải cài gì thêm cho phần này.
- Repo có ngưỡng riêng trong Checkstyle/ESLint thì ngưỡng đó thắng. Lệnh phân tích tĩnh trong Quy tắc vẫn chạy như cũ.
- Dòng mới không có test: chỉ đọc báo cáo coverage có sẵn và mới hơn code (JaCoCo XML, lcov, coverage.xml, cover.out), không tự chạy
  coverage. Không có thì ghi "Bỏ qua" trong `verify.md`. Mức Nhẹ: không chấm; Chuẩn: theo cấu hình; Kỹ: luôn chặn.
- Cổng gọn chỉ chạy khi các bước test đã đạt hoặc được PMO bỏ qua. Vì vậy PMO bỏ qua lỗi test xong vẫn có thể thấy lỗi cổng gọn lần đầu.
- Cảnh báo chưa sửa thì phải có lý do (`explain_change`, ghi vào `changes.md`) mới chuyển được sang SA. Lỗi "không ai gọi" và "ngoài kế
  hoạch" cũng qua được bằng lý do; phức tạp, trùng lặp, tách lớp thì phải sửa hoặc PMO bỏ qua gate.
- Khoá cấu hình thêm ngoài SRS: `unplanned_creation`, `public_api_paths`, `format_commands`, `lint_commands`. Dự án cũ không có mục
  `clean_code` thì dùng mặc định, tức cổng gọn **bật ngay** sau khi nâng cấp; tắt bằng `clean_code.enabled: false`.
- Mặc định cho các điểm PMO chưa chốt: hỗ trợ Java, TS/JS, Python, Go; ngưỡng như SRS; **chặn ngay**, không có 2 tuần chỉ cảnh báo (muốn thử
  thì đổi mức sang `warn`; độ phức tạp, độ dài, trùng lặp chỉ có ngưỡng, đặt 0 để tắt); mức Nhẹ chỉ rút gọn khi cổng có vấn đề.

## D-110 Bước rút gọn
- Phiên agent riêng, vai Dev, chạy sau khi gate đạt và trước khi SA kiểm chứng. Chỉ nhận diff, vi phạm, AC, `T-n`; không thấy lời giải thích
  của Dev. DevMap chặn: file ngoài diff, file test, tạo file mới, đổi chữ ký public đang được gọi ở nơi khác.
- Xong thì chạy lại toàn bộ gate. Không đạt, hoặc phiên bị lỗi hay bị dừng, thì trả cây file về đúng bản trước và SA kiểm bản đó. Lần thử
  hỏng này không tính vào số lần Dev tự sửa.
- PMO bấm **Code rườm rà**: ticket về Triển khai, rút gọn chạy với lý do của PMO, SA ghi bài học thẻ `clean-code`. Yêu cầu không làm được
  trong phạm vi rút gọn thì chuyển thành việc của Dev.

## D-111 Hook sau mỗi lần sửa file, code mẫu, bộ lọc bí mật
- Định dạng Java: bản dựng sẵn chỉ dọn khoảng trắng và xuống dòng trên dòng vừa sửa; muốn google-java-format hoặc Spotless thì khai
  `format_commands`. JS/TS dùng Prettier/ESLint của repo, Python dùng ruff, Go dùng gofmt. Formatter đụng dòng cũ thì bị hoàn tác.
- Mục "Code mẫu" của quy ước do DevMap chọn bằng luật trên code có sẵn, không gọi agent; PMO duyệt như các mục quy ước khác.
- Bộ lọc bí mật bỏ qua đúng dạng `max_tokens: <số>`, `min_tokens: <số>`, `max_tokens_per_repo: <số>` (tối đa 6 chữ số). Không có ngoại lệ này
  thì mục `clean_code` trong `config.yml` chặn đồng bộ dữ liệu của chính dự án. Mọi khoá khác có chữ "token" vẫn bị che.

## D-112 Ticket đã đóng quá 10 ngày chỉ hiện tiêu đề
- Ticket Done hoặc Đã huỷ, quá 10 ngày không cập nhật (mở lại là một lần cập nhật), không có cờ chặn: danh sách chỉ hiện mã và tiêu đề, bấm
  vào mới tải nội dung. DevMap không đọc phòng chat của chúng để tính trạng thái, `task.md` chỉ đọc lại khi file đổi.
- Tổng token dự án vẫn tính đủ; số liệu lấy từ `chat.json` của mọi ticket được giữ trong bộ nhớ, chỉ đọc lại file nào đổi.

## D-113 Đóng ticket dọn hết việc đang chờ (BRD tối ưu, GĐ1: BR-11 → BR-13)
- Mọi đường vào hoặc ra khỏi Done / Đã huỷ (push xong, Kết thúc task, Huỷ, đổi trạng thái bằng tay, mở lại, khôi phục) dùng chung một bước dọn
  trong `TaskService`: đóng câu hỏi (chỉ đổi tiêu đề mục trong `summary.md`, chữ giữ nguyên), đóng đề xuất (trạng thái mới `CLOSED`), gỡ cờ
  chặn, một dòng trong `history.md`. Ticket đã đóng từ bản cũ được dọn lúc mở lại.
- **Kết thúc task không còn tạo commit WIP** (thay phần đó của D-100): code giữ nguyên trên máy. "Tạm dừng" cũng đổi theo ở D-117.
- Ticket đang chạy agent vẫn kết thúc được: DevMap dừng phiên rồi mới đóng, trong lúc đó không phiên nào mở được.
- Code chưa commit của ticket đã đóng hiện thành dải cảnh báo ở đầu trang dự án, nêu tên ticket. DevMap không xoá, không commit.
- Cờ `sync_conflict` không bao giờ được đặt trên ticket trong code hiện tại; xung đột đồng bộ đã hiện ở cấp dự án, nên không phải xử lý thêm.

## D-114 Phiên rà code sau khi xong chỉ gợi ý (BR-14, thay phần rà code của D-100)
- Chế độ phiên riêng `REVIEW`, chỉ được dùng công cụ đọc. Câu trả lời của SA do DevMap ghi vào mục "Gợi ý sau khi xong" của `summary.md`;
  SA không còn sửa `summary.md`, `plan.md` trong phiên này. Nút **Tạo ticket mới** điền sẵn nội dung gợi ý.
- Tắt bằng `-Ddevmap.agent.review-after-finish=false` (mặc định bật, Q4 của BRD).
- Mọi phiên trên ticket đã đóng (cả hỏi đáp) chỉ có công cụ đọc (INV-2).

## D-115 Bỏ qua gate phải chọn lý do và mang nhãn "Chưa kiểm" (BR-28, thay "một nút bấm" của D-106)
- Năm lý do: thiếu môi trường, repo không có test, test lỗi sẵn, gấp, khác (phải ghi rõ). Lưu ở `checks.gate_unchecked` của `task.md`.
- Nhãn giữ tới sau Done và cả khi mở lại; chỉ mất khi gate chạy thật và mọi bước đều đạt. Gate đạt nhờ lỗi đã được bỏ qua vẫn là "Chưa kiểm".

## D-116 Sửa prompt lệch với code (BR-26, BR-27)
- Tiêu đề thống nhất "Chỗ gọi đã kiểm"; code vẫn nhận tiêu đề cũ. `PromptHeadingsTest` kiểm mọi tiêu đề code đòi đều có trong prompt.
- `execution.md`, `workflow.md` bỏ SonarQube và `git pull` nên **khác nguyên văn trong SRS**; `docs/SRS.md` giữ nguyên.

## D-117 Một nguồn trạng thái: TicketView (BRD tối ưu, GĐ2: BR-01 → BR-03)
- `TicketViews` tính bản tóm tắt duy nhất của ticket; web, Telegram, khay và CLI chỉ vẽ lại, không tự suy ra. `revision` riêng của bản tóm
  tắt, không dùng `version` của `task.md`: `version` chỉ tăng khi mở lại hoặc đổi trạng thái, trong khi bản tóm tắt còn đổi theo phiên agent,
  hàng đợi, code trên đĩa.
- Câu mô tả việc agent đang làm đổi liên tục nên không tăng `revision` (nếu tăng, nút của PMO sẽ bị từ chối vô cớ giữa lúc agent chạy).
- Mọi lệnh đổi ticket gửi `X-DevMap-Revision` và `X-DevMap-Op`; bản cũ nhận 409 kèm bản mới. Nhắn trong phòng, ghi tài liệu, chạy gate, Jira
  không kiểm `revision` vì không quyết định trạng thái. Lệnh không gửi header (script cũ) vẫn chạy.
- CLI là tiến trình riêng, không biết phiên nào đang chạy: `devmap serve` ghi bản tóm tắt ra `<home>/runtime/views/<dự án>.json`, CLI in từ đó.
- Hàm `TicketViews.violations` kiểm INV-1 → INV-8, dùng chung cho test và bước khởi động.

## D-118 Câu hỏi chờ PMO nằm ở `questions.json` (BR-07 → BR-10)
- Agent hỏi bằng công cụ `ask_pmo`; tiêu đề "Câu hỏi chờ PMO" trong `summary.md` không còn ý nghĩa. Câu trả lời tính ngay từng câu; agent chạy
  tiếp khi hết câu mở hoặc PMO bấm "Tiếp tục với phần đã trả lời".
- Dữ liệu cũ nhập một lần khi mở dự án, tài liệu giữ nguyên. **Quay về bản cũ:** file `questions.json` bị bỏ qua, câu hỏi mới hỏi sau khi nâng
  cấp sẽ không hiện ở bản cũ; các đề xuất loại QUESTION đã chuyển thì ở trạng thái `CLOSED` (cần bản từ GĐ1 trở lên để đọc).

## D-119 Phiên agent, hàng đợi và khởi động lại (BR-04 → BR-06, BR-11, INV-3)
- Mỗi ticket tối đa một phiên được ghi. Phiên hỏi đáp mở khi đang có phiên ghi chỉ được đọc, `write_proposal`, `ask_pmo`. PMO đổi yêu cầu khi
  Dev đang chạy: Dev **dừng an toàn** rồi SA mới xử lý, sau đó Dev làm tiếp (trước đây hai bên chạy song song).
- Phiên đã dừng gọi công cụ thì bị từ chối và ghi vào audit.
- Hàng đợi, lịch thử lại, lịch chờ hạn mức và việc đóng ticket dở dang lưu ở `<home>/runtime/<dự án>.json`. Chỉ `devmap serve` khôi phục;
  lệnh CLI không còn chạy lại sự kiện dở (trước đây một lệnh CLI bất kỳ cũng kích hoạt).
- **Tạm dừng không tạo commit WIP**: code giữ nguyên trên đĩa. Bàn giao sang máy khác vẫn commit WIP vì phải push.
- Ticket đứng (không phiên, không lịch, không hàng đợi, không việc chờ) hiện ngay trên màn hình; Telegram và khay chỉ nhắc sau ngưỡng
  `stallMinutes` để không báo nhầm lúc chuyển bước.

## D-120 `brief.md` thay `analysis.md` cho ticket mới (BRD tối ưu, GĐ3: BR-21 → BR-24)
- Ticket có `analysis.md` không trống thì dùng tiếp `analysis.md`; còn lại dùng `brief.md`. Quyết định theo nội dung, không thêm cờ. Mọi nơi đọc
  hỏi `Brief.of` / `TaskService.requirement`. Ticket cũ chưa có tài liệu nào sẽ viết `brief.md`.
- Prompt chỉ dạy `brief.md`; ticket cũ được thêm một đoạn nói rõ nó dùng `analysis.md`. Bảng ngữ cảnh (`docs.context`) giữ tên mục cũ, tự đổi
  sang mục tương ứng của `brief.md`.
- `brief.md` không có `BR-n`, `Q-n`, `TC-n`: chỉ còn `AC-n`, mỗi case một dòng. SA chỉ gửi chốt được khi đủ 5 mục và mỗi case có "Phải xử lý
  thế nào" và "Nếu bỏ sót" (thay cho luật "phải có chữ biên").
- **Khác nguyên văn SRS** ở tên tài liệu; `docs/SRS.md` giữ nguyên.
- **Quay về bản cũ:** bản trước không biết `brief.md` nên ticket mới sẽ hiện như chưa có phân tích; file vẫn nằm trong folder ticket.

## D-121 Cột Test do code điền (BR-23)
- Một case tính là có test khi file test mà ticket thêm hoặc sửa có nêu mã case (`AC-1`, `ac1…`) trên dòng của ticket và bước gate chạy file đó
  đã chạy. Bước đạt → Đạt. Bước lỗi và lỗi nêu tên lớp test đó → Lỗi. Còn lại → Chưa kiểm. Prompt Dev yêu cầu ghi mã case vào test.
- Giới hạn: tính theo lớp test, nên một test lỗi làm mọi case trong cùng lớp hiện Lỗi cho tới lần gate sau. Kết quả nói "có test nêu mã này và
  bước test đạt", không chứng minh test kiểm đúng điều cần kiểm; việc đó vẫn thuộc SA kiểm chứng.
- Ghi cột Test không tạo bản mới, không tính là đổi yêu cầu. Agent hay PMO sửa cột này thì DevMap trả về giá trị cũ; đổi nội dung case thì về "Chờ".

## D-122 Màn hình ticket: ba câu trả lời, một thẻ việc (BR-15 → BR-20, BR-25)
- Đầu trang luôn có: đang làm gì, có cần bạn không, tiếp theo là gì. Thẻ "Việc cần bạn" lấy từ `pmoItems` của bản tóm tắt, một nút chính, việc
  khác nằm trong "Còn n việc". Các câu hỏi gộp thành một việc.
- Thêm loại việc `scope` (file nhạy cảm chờ duyệt) để thẻ này cũng có trên Telegram; chỉ tính khi không có phiên nào chạy.
- Trang chia thành vùng, vùng nào đổi dữ liệu mới vẽ lại (`regions.js`). Trước đây trang ngừng cập nhật hoàn toàn khi PMO đang gõ. Tin nhắn và câu
  trả lời gõ dở giữ được cả khi chuyển tab hay sang ticket khác (mất khi tải lại trang).
- Phiên bản PMO chốt gần nhất lưu ở `checks.approved_brief`, giữ qua lần mở lại.

## D-123 Kiểm tra môi trường trước phiên Dev (BRD tối ưu, GĐ4: BR-29 → BR-31)
- DevMap suy ra công cụ từ chính lệnh gate của service (mvn, npm, pytest…), kiểm trước khi mở phiên Dev và trước mỗi lần gate. Thiếu thì bật cờ
  `env_unavailable` như cũ, kèm thẻ duyệt; không mở phiên, không tính là lần tự sửa thất bại. Repo nhiều service: chỉ xét service có tên trong
  `plan.md`, không nêu tên nào thì xét hết.
- **Bản mới hơn được chấp nhận** (dự án ghi 17, máy có 21 thì không đòi cài), để không bắt cài thứ không cần. Dự án không ghi phiên bản: có sẵn
  công cụ thì dùng, chưa có thì hỏi PMO.
- Thư viện Node không còn tự cài khi gate chạy: thiếu `node_modules` thì vào thẻ duyệt. `devmap rules check` chạy tay vẫn tự cài như trước.
- Biến môi trường: lấy tên từ `${TEN_BIEN}` không có mặc định trong cấu hình Spring mà test dùng, và từ lỗi "Could not resolve placeholder" khi
  gate chạy. Không đọc `.env`. Dự án Node, Python chỉ được hỏi khi lỗi gate có dạng đó.
- Database, Redis: chỉ bật service có image quen thuộc trong file compose của repo, khi rule bật integration test hoặc gate báo không kết nối được.
- "Bỏ qua gate" lúc này: Dev vẫn chạy, DevMap vẫn kiểm tách lớp và độ gọn, kết quả mang nhãn "Chưa kiểm: thiếu môi trường". Có lại môi trường thì
  gate chạy đủ.
- Tắt toàn bộ: `-Ddevmap.env.check=false`.

## D-124 Cài công cụ (BR-32 → BR-35)
- Nguồn cố định trong code: Temurin (adoptium.net/GitHub), nodejs.org, Maven Central, gói `python` của PSF trên nuget.org (chỉ Windows x64). Bắt
  buộc https và khớp checksum nhà phát hành. Gradle, Go, pnpm, ruff… chỉ có hướng dẫn.
- Giải nén vào thư mục tạm cạnh đích rồi mới đổi tên, nên cài lỗi không đụng bản đang dùng. Mỗi lúc một việc cài; ticket thứ hai cần cùng công cụ
  thì thấy đã có và bỏ qua (SYNC-38).
- Công cụ và biến chỉ được đưa vào tiến trình của lệnh gate. Máy vẫn dùng kho `~/.m2`, cache npm như lệnh chạy tay.
- Giá trị biến nằm trong kho khoá hệ điều hành, tên biến ở `<home>/env/<dự án>.json`. Kết quả gate che mọi giá trị; ngoài gate, lớp che bí mật
  nhớ các giá trị trông như bí mật (không che "localhost", vì sẽ che cả code). Dev cố tình biến đổi giá trị rồi in ra thì không che được: vì vậy
  form nhắc chỉ dùng giá trị môi trường test.
- **Quay về bản cũ:** `<home>/env`, `<home>/tools` bị bỏ qua, không đổi định dạng dữ liệu ticket (thêm khoá `env_skip` trong `checks`).

## D-125 Mức xử lý và luồng không ra code (BR-36 → BR-41)
- Sáu mức: Hỏi, Tài liệu, Quét (luồng `assist`) và Sửa nhỏ, Sửa thường, Sửa rủi ro (chính là LIGHT, STANDARD, DEEP cũ, dữ liệu không đổi).
- `flow` nằm trong `checks` của task.md (`flow: assist`, `work: ASK|DOC|SCAN`), không phải trường riêng: bản DevMap cũ từ chối mở task.md có trường
  lạ. Không có `flow` = `code`.
- Hỏi: trả lời xong thì đóng; nhắn tiếp vẫn được trả lời mà không mở lại (BRD Q3). Tài liệu, Quét: chỉ sang chờ duyệt khi `output/` có bản mới.
- SA đề xuất bằng `set_risk`, bắt buộc một câu lý do. PMO đã tự chọn mức thì agent không đổi được nữa. Ticket đã có code không đổi sang luồng `assist`.
- **Khác SRS FR-43:** Sửa nhỏ không mở phiên SA kiểm chứng (BRD Q1). DevMap kiểm: gate đạt trên đúng code, mọi file đã đổi có trong tài liệu, không đổi chữ
  ký hay API đang được gọi, không có file nhạy cảm. Có điểm nào không tự kết luận được, gate bị bỏ qua hay một bước bị bỏ qua (BR-39) thì vẫn mở phiên SA.
  Tắt hẳn: chạy với `-Ddevmap.agent.verify-small-fix=true`.

## D-126 Nâng mức theo diff thật (BR-38), thay luật từ khoá của FR-103
- **Khác SRS FR-103:** từ khoá trong brief, plan không còn nâng mức. Chỉ tính dòng thêm/bớt trong diff, bỏ qua file test: file migration, `.sql`, câu lệnh
  tạo/đổi bảng, `@Entity`/`@Column`, phân quyền, module nhạy cảm → Sửa rủi ro; OpenAPI/proto, `@…Mapping`, hơn 5 file → Sửa thường. Từ 2 repo vẫn là ít nhất
  Sửa thường ngay lúc phân tích.
- Xét khi Dev giao (implement → verify). Phải nâng thì ticket về cổng 1 với lý do, code giữ nguyên. Mỗi mức chỉ báo một lần: PMO hạ xuống lại thì không nâng
  lại. PMO tự bỏ qua gate thì chỉ nâng mức, không dừng.
- Giới hạn: dò theo mẫu trong diff, có thể sót schema khai báo kiểu khác (ví dụ Prisma, XML mapping).

## D-127 Phân loại tin nhắn (BR-40)
- Câu hỏi (kết thúc bằng "?" hoặc có từ để hỏi mà không có từ yêu cầu sửa): phiên chỉ đọc, không giữ quyền ghi, lỗi thì không tự thử lại.
- Góp ý nhỏ chỉ nhận chắc khi có từ về chữ và hình thức (chính tả, màu, căn lề, đổi nhãn…); câu đổi logic vẫn đi đường cũ: SA phân loại rồi cổng 1.
- Không chắc: ba nút "Chỉ hỏi / Góp ý nhỏ / Đổi phạm vi" thay cho "Gửi SA / Gửi Dev", cả trên Telegram. Khi đang chờ duyệt kết quả, mọi góp ý không rõ đều
  hỏi lại, vì chọn rồi là ticket rời bước duyệt.

## D-128 Quét dự án (BR-42, BR-43)
- Module = thư mục có file code trong chỉ mục, bỏ file test. File chỉ được tính là "đã đọc" khi phiên quét đã mở nó bằng `get_snippet`; lời agent không
  đủ. "Đã đọc" nghĩa là mở ít nhất một đoạn, không phải đọc hết file.
- `knowledge/scan.json` giữ commit, file đã đọc và tóm tắt của từng module. Lần sau so `git diff` từ commit đó; module không đổi thì không đọc lại.
- `pham-vi-quet.md` do DevMap viết: commit từng repo, phần đã đọc, phần chưa đọc.
- Repo chưa có chỉ mục: ticket Quét tự tạo chỉ mục chữ ký lần đầu. Vẫn đúng mặc định "không tự quét", vì PMO đã tạo ticket Quét.

## D-129 Tài liệu dự án (BR-44)
- Khi PMO duyệt ticket Tài liệu hoặc Quét, `tong-quan.md` và `tinh-nang-*.md` được chép vào `knowledge/docs/`; các file khác chỉ nằm trong ticket.
- `write_output` từ chối dẫn chứng `repo/file:dòng` không có thật trên nhánh nền. Dòng thiếu dẫn chứng và thiếu nhãn "(chưa chắc)" thì chỉ nhắc agent,
  không chặn: code không phân biệt chắc được câu nào là nhận định.
- Ticket code xong mà đổi file một tài liệu đang dẫn: thêm một dòng đề xuất cập nhật tài liệu đó. Bấm "Làm" ra ticket Tài liệu.
- Xuất vào repo (BRD Q2): ghi `docs/<tên>` ở thư mục đang checkout, không commit. Từ chối khi repo đang có code của ticket khác, hoặc ở đó đã có nội dung
  không phải do DevMap ghi. File chưa commit sẽ chặn ticket code sau trên repo đó, nên màn hình nhắc commit.

## D-130 Đề xuất thay đổi (BR-45)
- `knowledge/suggestions.json`. Bằng chứng phải có thật. Trùng tiêu đề hoặc trùng bằng chứng đầu tiên thì không thêm lại, kể cả khi PMO đã bỏ.
- "Làm" tạo đúng một ticket MAINT kèm `brief.md` nháp rồi cho SA phân tích. Bản nháp thiếu cột "Phải xử lý thế nào" nên không gửi duyệt được khi SA chưa
  viết đủ. Không bước nào tự sửa code.
- **Quay về bản cũ:** `knowledge/` và `output/` bị bỏ qua, không mất. Ticket `assist` sẽ hiện như ticket code thường ở bản cũ: đừng chạy tiếp chúng ở đó.

## D-131 Bù phần còn thiếu của BRD tối ưu (BR-11, BR-28, INV-8, mục 2, Q1)
- **Bỏ qua một bước gate** ("Bỏ qua bước này", AC-58) cũng là "Chưa kiểm": bước lỗi được bỏ qua thì gate cho đi tiếp nhưng mang nhãn
  "thiếu môi trường: bỏ qua <bước>". Nhãn mất khi mọi bước đạt thật. Lý do luôn là thiếu môi trường vì nút này chỉ hiện khi môi trường lỗi.
- Bước bỏ qua từ Telegram lưu dạng "bước: lý do"; trước đây không khớp tên bước nên bỏ qua không có tác dụng. Nay nhận cả hai dạng.
- Ticket đã xong bằng cách bỏ qua một bước trước bản này không được gắn nhãn lại.
- **INV-8** nằm trong `TicketViews.violations`: bản tóm tắt các kênh đang đọc phải khớp bản tính lại từ dữ liệu.
- **BR-11:** Tạm dừng và Đổi trạng thái bằng tay cũng được ghi ra `<home>/runtime` khi bắt đầu; tắt giữa chừng thì lần khởi động sau làm nốt.
- **Số liệu theo mức** (Cấu hình → Token, Chất lượng theo tháng): tính trên ticket xong trong tháng, theo mức lúc xong; có bug = PMO báo bug sau
  đó, tính tới hôm nay; chi phí là trung vị USD quy đổi của cả đời ticket. Ticket Hỏi, Tài liệu, Quét có dòng riêng.

## D-132 Commit do DevMap tạo không phải "PMO tự sửa code" (FR-28, FR-77, AC-65)
- Lỗi: DevMap commit code của Dev khi PMO bấm "Đồng ý push", bộ quét mỗi phút thấy commit mới và báo nhầm là PMO tự sửa.
- `dev.json` có thêm `commits`: mọi commit DevMap tạo cho ticket. Khi tìm commit của PMO, bỏ qua `commits` và `pushed_head` của mọi ticket trong dự
  án, và commit đã nằm trong nhánh nền vừa pull. Không quét ticket đang push. Bộ quét và phiên Dev dùng chung `TicketGitService.handWork`.
- Commit PMO tự làm ngoài DevMap (kể cả commit nâng phiên bản) vẫn được báo.
- **Quay về bản cũ:** bản cũ không đọc được `dev.json` có trường `commits`; phải xoá trường này ở các ticket đã chạy bằng bản mới.

## D-133 Một repo pull lỗi không chặn các repo khác của ticket (FR-24)
- Lỗi: ticket mở lại có thêm repo; repo đầu không pull được (commit đã push bị amend bằng tay) thì DevMap bỏ luôn các repo sau. Dev thấy "ticket chưa
  mở branch ở repo này" và hỏi PMO mở repo mãi, khởi động lại cũng không hết.
- Ticket đang triển khai: mở mọi repo mở được rồi mới báo các repo lỗi. Ticket còn Sẵn sàng: vẫn dừng ở repo lỗi đầu tiên.
- Lỗi pull nói rõ local và origin lệch mấy commit. DevMap không tự sửa nhánh bị lệch: đó là lịch sử git của PMO.
- Repo mới thêm có file chưa commit vẫn bị từ chối, để thay đổi của PMO không lẫn vào commit của ticket.

## D-134 Gate lỗi 500 và vòng lặp sau khi bỏ qua gate (điều kiện bắt đầu của BRD devmap tự phát triển)
- **Lỗi 500:** regex tìm chuỗi trong `Duplicates` đệ quy theo độ dài chuỗi, một dòng có chuỗi dài làm tràn stack. Đổi sang regex không quay lui;
  mọi lỗi bất ngờ của phần Clean trong gate thành "không kiểm được" thay vì lỗi 500.
- **Vòng lặp:** bỏ qua gate không để lại file bằng chứng nên `verify.md` không bao giờ hợp lệ, SA bị trả về mãi. Bỏ qua gate nay ghi
  `evidence/<giờ>-gate-waived.md`, prompt kiểm chứng nói rõ, và mức Sửa rủi ro không đòi mutation khi gate "Chưa kiểm".

## D-135 devmap là một dự án của chính nó (SD-01 → SD-05)
- **Ngoại lệ của D-91:** devmap làm việc trong bản clone riêng `~/.devmap/self/devmap`, `origin` trỏ về remote thật. Thư mục nguồn PMO đang dùng
  và `target/devmap.jar` đang chạy không bị đụng.
- Dự án là devmap khi folder dữ liệu có `self.yml` (mức chi phí, lệnh kiểm đầy đủ, số phút). File riêng để bản cũ vẫn đọc được `config.yml`.
- Gate trong lúc code chỉ chạy test liên quan: `{related_tests}` trong lệnh unit test. Bộ đầy đủ `mvn -B verify` chạy nền một lần khi Dev bàn giao,
  trên bản xuất của đúng cây file đó ở `~/.devmap/self/verify`.
- **Khác BRD:** cổng 2 có thể mở khi bộ đầy đủ còn chạy, nhưng nút push bị từ chối tới khi bộ này đạt trên đúng code đó. Không đạt thì trả về Dev kèm log;
  quá `max_self_fix` lần thì chờ PMO.
- SELF-06: mọi lệnh gate của dự án devmap có `JAVA_TOOL_OPTIONS=-Ddevmap.home=<repo>/target/gate-home`.
- SD-04 không cần luật mới: devmap là một repo, mà mỗi repo chỉ một ticket được checkout.

## D-136 Vùng bảo vệ và test bị nới (SD-15 → SD-18)
- Danh sách ở `rules/self-protected.txt` **trong jar đang chạy**; diff sửa danh sách không đổi được cách kiểm. `SelfRulesTest` kiểm mọi dòng còn khớp file thật.
- Chạm vùng bảo vệ: mức Sửa rủi ro, PMO cũng không hạ được; không bỏ qua gate, bước gate hay môi trường; push cần xác nhận riêng trên trang ticket
  (không push được từ Telegram).
- Test bị xoá, tắt, bớt hoặc đổi dòng kiểm được dò bằng regex trên diff. Dev phải ghi lý do bằng `explain_change` mới bàn giao được. Dò dư (viết lại
  một dòng kiểm tương đương) là chấp nhận được, chỉ tốn một dòng lý do.
- Sửa prompt: push xong ticket mang nhãn "Cần theo dõi".

## D-137 Báo lỗi devmap và Sức khoẻ (SD-06 → SD-09, SD-30)
- Lỗi có ngoại lệ ghi ở mức ERROR được gộp theo loại + vị trí trong code devmap, lưu ở `~/.devmap/self/state.json`. Chỉ đếm, không tạo ticket, không gọi AI.
- 500 do devmap chủ ý từ chối (`IllegalStateException` từ code devmap) không có nút báo lỗi; mọi 500 khác có.
- Nháp được che bí mật hai lần: lúc xem trước và lúc tạo. Log lấy từ 2 phút trước tới 1 phút sau lỗi.
- "Đã xong code" và "Đang chạy ở bản này" là hai mốc: mốc sau tìm mã ticket trong lịch sử của commit đã build ra bản đang chạy (`git.properties`),
  nên squash hoặc rebase vẫn nhận ra nếu commit còn ghi mã ticket.
- Ticket gốc bị chặn giữ ở `checks.devmap_bug`.

## D-138 Mức cảnh báo chi phí (SD-29)
- Mặc định 15 USD quy đổi mỗi ticket devmap, đổi trong tab. Kiểm trước mỗi phiên, vì chi phí chỉ biết khi phiên kết thúc: một phiên có thể vượt mức.
- PMO cho chạy tiếp thì mức tăng thêm một nấc.
- **Quay về bản cũ (D-134 → D-138):** dùng lại jar cũ là được. `self.yml`, `~/.devmap/self` và các khoá mới trong `checks` bị bỏ qua; dự án devmap
  hiện như dự án thường, không còn vùng bảo vệ, nên đừng chạy ticket devmap ở bản cũ.

## D-139 Bộ khởi động tách khỏi devmap (SD-22, SD-25, SD-27)
- `devmap-launcher.jar` là một class chỉ dùng JDK, build cùng dự án, `setup.cmd` chép vào `~/.devmap/launcher`. Devmap không ghi vào đó; mã nguồn của
  nó là vùng bảo vệ. Đổi bộ khởi động = PMO chạy lại `setup.cmd`.
- Bộ khởi động là tiến trình cha (tối đa 64 MB heap). Devmap muốn đổi bản thì ghi `versions/request.properties` rồi thoát với mã 75.
- Mọi file trạng thái ghi ra file tạm rồi đổi tên, mỗi bản có sha256. Mất điện giữa chừng thì lần sau vẫn chạy bản cũ; bản hỏng file thì chạy bản khác.
- Bản mới chỉ "trả lời" cho tới khi bộ khởi động nhận: chưa đồng bộ, chưa chạy hàng đợi, chưa bật Telegram. Khoẻ = mở được trang, đọc được mọi dự án
  bản cũ đọc được với đủ số ticket, và không sai thêm quy tắc INV. Dự án đã hỏng từ trước không làm trượt.
- Mức 60 giây đổi bằng `DEVMAP_OPTS=-Ddevmap.launcher.health-seconds=120`. Máy thiếu RAM khởi động mất gần 40 giây.
- `setup.cmd` build tay thì bản vừa build được dùng ngay (lệnh `reset`), bản đang chọn trước đó thành "bản trước".
- **Khác BRD:** BRD không nói bản đang chạy lúc cài S2 là bản nào. Devmap tự cất nó thành bản `goc-…` ở lần cập nhật đầu, để luôn có đường về.

## D-140 Kho phiên bản và điều kiện cập nhật (SD-23, SD-24, mục 9.2)
- Mã bản = 12 ký tự đầu của mã cây git, nên bản đã kiểm ở ticket và code sau khi merge mà giống hệt nhau thì là một bản, không build lại.
- Chỉ cập nhật được bản có code đã nằm trên nhánh nền ("Chuẩn bị bản mới"). Giữ 5 bản mới nhất, cộng bản đang chạy và bản trước.
- Bắt buộc mở bản thử khi thay đổi chạm vùng bảo vệ hoặc `static/`, hoặc khi không so được với bản đang chạy. "Quay lại" bản trước thì không cần.
- Còn phiên AI, gate, push, đồng bộ, quét chỉ mục hay đang cài công cụ thì không cập nhật, chỉ hiện danh sách. "Cập nhật khi rảnh": không mở phiên mới,
  việc được giao trong lúc chờ lưu như lịch hẹn và tự chạy sau khi cập nhật.
- Sao lưu vào `~/.devmap/backups` (giữ 3 lần). Quay lại **không** phục hồi bản sao lưu, để không mất ticket mới; bản sao lưu để PMO dùng khi cần.
- Bản bị gỡ: ticket devmap đã Done nằm trong bản đó mà không nằm trong bản đang chạy được mở lại kèm lý do và log đã che; không agent nào tự chạy.

## D-141 Bản thử (SD-19 → SD-21)
- Chạy ở `~/.devmap/self/trial`, cổng trống đầu tiên từ 7071, dữ liệu mẫu dựng từ `samples/shop`, repo không có remote. Cookie đăng nhập đặt tên khác, vì
  trình duyệt dùng chung cookie giữa các cổng của `localhost`.
- Tắt ngay tại chỗ gọi ra ngoài: push, Jira, Telegram, đồng bộ git, shortcut khởi động. Kho khoá nằm trong bộ nhớ. Agent giả lập; chọn agent thật thì hỏi lại.
- Bản thử vẫn đọc hạn mức tài khoản Claude để hiện trên thanh đầu trang; việc này không tốn token.
- Đóng bản thử xong, bản đang chạy đọc lại toàn bộ dữ liệu nó ghi. Không đọc được thì báo ở cổng 2 và phải xác nhận riêng trước khi cập nhật (SD-26).

## D-142 Dữ liệu giữa các bản (SD-26, SD-28)
- Từ bản này devmap bỏ qua trường lạ trong file dữ liệu, thay vì báo lỗi. Bản cũ hơn S2 thì chưa có tính chất này.
- `format.yml` trong folder dữ liệu chỉ xuất hiện khi định dạng lên số 2. Máy có devmap cũ hơn thấy số cao hơn thì chuyển sang chỉ xem, không chiếm quyền được.
- **Quay về bản trước S2 (D-139 → D-142):** xoá `~/.devmap/launcher` rồi chạy `DevMap.cmd` với jar cũ. `~/.devmap/versions`, `backups`, `self/trial` bị bỏ qua.
  Nếu đã bật "khởi động cùng máy" thì bật lại, vì shortcut đang trỏ vào bộ khởi động.

## D-143 Đối chiếu BRD bằng code (SD-10 → SD-12)
- Đọc mọi file `docs/BRD*.md` ở commit của nhánh nền trong bản clone, không đọc thư mục nguồn của PMO. Mục = đoạn bắt đầu bằng `**MÃ.` hoặc dòng bảng `| MÃ |`.
- Test "mang mã" khi mã nằm trong tên hoặc `@DisplayName`, hoặc tên test JS. Mã trong chú thích không tính. Khoảng mã kiểu `SD-19 → SD-21` trong tên test
  chỉ tính hai mã được viết ra.
- Kết quả test lấy từ báo cáo của bộ kiểm đầy đủ (`surefire-reports`, `target/js-tests.xml`), lưu theo mã cây git ở `~/.devmap/self/tests`, giữ 5 lần. Không
  chạy lại test khi đối chiếu.
- Một mục có nhiều test thì **mọi** test phải đạt; chỉ một test bị tắt là Chưa kiểm.
- "Code đổi sau lần test cuối": mọi file ngoài `docs/` đổi thì mọi kết quả test hết hiệu lực. Không đoán test nào bị ảnh hưởng, vì đoán sai thì Đạt giả.
- PMO xác nhận tay (và kết luận của AI) còn hiệu lực tới khi yêu cầu hoặc file nhắc mã đó đổi; mục không có code nào nhắc mã thì tới khi bất kỳ file
  `src/main` nào đổi. Xác nhận lưu ở `brd.json` trong folder dữ liệu, nên theo dự án sang máy khác; kết quả test thì riêng từng máy.
- AI chạy trong một ticket Tài liệu, tối đa 40 mục mỗi lần, PMO duyệt tài liệu rồi mới tính. Code chỉ nhận Chưa kiểm / Thiếu / Lệch; "Đạt", mã không được hỏi
  và Lệch không chỉ ra chỗ trong code đều bị bỏ hoặc hạ xuống Chưa kiểm.
- "Có code liên quan" khi chưa hỏi AI nghĩa là có code nhắc mã. Mục không ai nhắc hiện Thiếu kèm chữ "chưa chắc".

## D-144 Sửa BRD chỉ qua PMO (SD-13, SD-14)
- Brief đề xuất mục BRD trong khối ` ```brd FILE MÃ ` ở mục 5. Chọn mục 5 để giữ đúng 5 mục của BR-21.
- PMO chốt brief thì devmap (không phải agent) ghi mục đó vào BRD trong nhánh của ticket. Trước mỗi lần chạy gate, devmap đặt lại các file BRD đúng bằng nhánh nền
  cộng mục đã chốt, nên agent sửa BRD thế nào cũng mất tác dụng. Đề xuất viết thêm vào brief sau khi chốt không được tính.
- Mã cao nhất từng cấp giữ ở `self.yml` (`issued`). Cấp ngay khi chốt brief, nên hai ticket đang làm không trùng mã; mục bị xoá khỏi BRD cũng không trả lại mã.
- Ticket FEAT của devmap phải dẫn một mã BRD hoặc kèm đề xuất mới qua được bước phân tích. BUG và MAINT không bắt buộc.
- Có đề xuất BRD thì ticket mức Sửa nhỏ cũng phải qua cổng chốt giải pháp.
- **Quay về bản cũ (D-143, D-144):** `brd.json`, `self/tests` và khoá `issued` bị bản S2 bỏ qua. Bản S2 không chặn agent sửa BRD.

## D-145 S4: test cho 28 mã BRD còn thiếu
- S4 không có trong BRD tự phát triển (chỉ có S1 → S3); PMO chốt phạm vi ngày 31/12/2026: test cho 28 mã mà bảng đối chiếu báo Thiếu hoặc Chưa kiểm.
- Test cũ chỉ được gắn mã khi đã kiểm đúng yêu cầu; thiếu phần nào thì viết thêm phần đó.
- Hai chỗ code lệch BRD, đã sửa code theo BRD:
  - **SD-16:** ticket từng được tự nâng mức vì lý do khác, PMO hạ xuống, rồi diff mới chạm vùng bảo vệ thì không được nâng lại. Nay chạm vùng bảo vệ luôn nâng
    lên Sửa rủi ro và quay về cổng chốt.
  - **SD-21:** trong bản thử, đẩy dữ liệu đồng bộ bằng tay không bị chặn nếu PMO tự thêm một folder dữ liệu có git. Nay chặn ngay ở lệnh push dữ liệu.
- **Còn để ngỏ, BR-01:** các nút của web lấy từ `TaskService.actions`, không lấy từ `allowed_actions` của TicketView. Cả hai do server tính và server vẫn kiểm từng
  lệnh, nhưng là hai danh sách. Chưa đổi vì đụng màn hình ticket, chờ PMO chọn.

## D-146 BR-01: một danh sách nút cho mỗi ticket
- Thanh hành động, menu "⋯", ô đổi mức và nút trên thẻ "Việc cần bạn" chỉ hiện khi mã nút có trong `allowed_actions` của TicketView; Telegram (Tạm dừng, Tiếp tục)
  cũng đọc danh sách này. Trước đây web tự tính từ trạng thái và `TaskService.actions`.
- `allowed_actions` thêm: `implement` và `pull_base` (Dev triển khai), `handoff`, `level`, `sync_pause`. `run_gate`, `waive_gate` chỉ có khi đã có worktree.
- `TaskService.actions` chỉ còn cho biết "Chốt" dẫn tới trạng thái nào. Xem lịch sử, Jira, Báo lỗi devmap và tạm dừng cả hàng đợi không phải lệnh trên ticket nên
  không nằm trong danh sách.
- Khác trước: khi đang push hoặc đang đóng ticket, và khi máy khác giữ quyền ghi, các nút này không hiện. Lúc chờ chốt hoặc chờ duyệt, "Tạm dừng" vẫn hợp lệ nhưng
  web không hiện, theo bảng 10.7.
- Thay phần "còn để ngỏ" của D-145.
