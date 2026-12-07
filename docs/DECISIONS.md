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
