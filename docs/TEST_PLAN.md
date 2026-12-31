# TEST_PLAN – DevMap

Chạy toàn bộ: `./mvnw verify` (JUnit 5 + Checkstyle + ESLint). Dự án mẫu: `samples/shop` (xem README trong đó).

## Bản đồ AC → phase → kiểm thử

| AC | Phase | Trạng thái | Kiểm thử |
| --- | --- | --- | --- |
| AC-01 Khởi tạo | 1, 3 | Đạt (phần tự động); pull do Dev ở P4 gọi cùng cơ chế | `ProjectServiceTest.createsDataFolderWithReposAndServices`, `GraphServiceTest.noScanUntilPmoAsks`, `GraphServiceTest.incrementalUpdateParsesOnlyTheGitDiff`, `WebTest`, `CliTest`, K-01, K-03 |
| AC-02 FEAT trọn luồng | 2, 4, 5, 6 | Đạt (Claude Code thật, K-06): SA phân tích → PMO chốt → Dev pull nhánh nền, sửa, gate, commit `NYX-21: …` → SA kiểm chứng tự chạy → PMO push → Done | `AgentServiceTest.saVerificationCatchesScopeCreepAndChangedSignature`, `TicketGitServiceTest.ticketFromWorktreeToConfirmedPush`, K-04, K-06 |
| AC-03 Mở lại ticket | 2, 5 | Đạt (phần tự động): mở lại cùng mã, ngữ cảnh dựng lại từ tài liệu, SA không đạt được khi analysis.md chưa có case mới (FR-11) | `TaskServiceTest.reopenKeepsCode`, `AgentServiceTest.doneDropsSessionContextAndReopenRebuildsFromDocs`, K-02 |
| AC-04 MAINT | 2, 4, 5, 6 | Đạt (phần tự động): PMO chốt và xếp thứ tự 2 ticket MAINT; "Dev triển khai" cho Dev làm đúng thứ tự, ticket sau chỉ bắt đầu khi ticket trước qua SA kiểm chứng; gate (có unit test) đạt ở cả hai | `AgentServiceTest.queueRunsMaintTicketsInPmoOrder`, `TaskServiceTest.flowGatesAndQueue`, K-07 |
| AC-05 Push | 4 | Đạt (phần tự động): chỉ PMO push, chỉ commit đã qua gate, không force-push, không push branch bảo vệ (nhánh nền luôn bảo vệ) | `TicketGitServiceTest` (3 test), `RuleServiceTest.protectedBranchesAlwaysIncludeBaseBranches`, `TaskServiceTest.flowGatesAndQueue`, K-04 |
| AC-06 Bí mật | 2, 5 | Đạt (phần tự động): agent không có công cụ đọc file/shell; công cụ DevMap từ chối `.env`, đường dẫn ra ngoài, ghi file bí mật; nhật ký đầu vào không có giá trị nào của `.env` hay IP giả | `SecretMaskerTest`, `TaskServiceTest.createsTicketWithMaskedSpec`, `AgentServiceTest.toolsNeverServeSecretsOrWholeFiles`, `ClaudeCodeProviderTest.runsWithoutBuiltInToolsOrUserSettings`, K-05 |
| AC-07 Token | 5 | Đạt (phần tự động): 3 câu = 3 phiên mới, không gửi lại chat, câu sau dùng summary.md, token mỗi câu và cộng dồn | `AgentServiceTest.threeQuestionsAreThreeFreshSessions`, K-05 |
| AC-08 Hai dự án song song | 5, 6 | Một phần: hai dự án chạy agent cùng lúc (K-06 bước 9, Claude Code thật), mỗi dự án chỉ thấy ticket/repo của mình, nhật ký tách riêng; tiêu đề tab, biểu tượng, thông báo đã làm nhưng chưa kiểm trên trình duyệt (K-07) | `AgentServiceTest.unknownSessionTokenIsRejected`, `WebTest.mcpNeedsALiveSession`, `WebTest.projectLifecycleOverApi`, K-06, K-07 |
| AC-09 Quét toàn bộ | 3, 5 | Đạt (phần tự động): bật cho một câu hỏi thì quét đúng một lần trước câu đó, câu sau không quét | `GraphServiceTest.noScanUntilPmoAsks`, `AgentServiceTest.toolsNeverServeSecretsOrWholeFiles`, K-03, K-05 |
| AC-10 Ngữ cảnh gọn và chất lượng | 3, 4, 5, 6 | Đạt (phần tự động): nhật ký đầu vào chỉ có chữ ký và đoạn ≤ 80 dòng, không có nguyên file; system prompt giống hệt giữa các phiên (cache); thay đổi thêm Controller→Repository bị chặn ở gate (vi phạm có sẵn ở nhánh nền chỉ liệt kê, D-44); Dev không sang SA khi gate chưa đạt | `AgentServiceTest.*`, `RuleServiceTest.layerCheckFindsControllerCallingRepository`, `TicketGitServiceTest.ticketFromWorktreeToConfirmedPush` |
| AC-11 Kiểm chứng phạm vi | 5, 6 | Đạt (agent giả và Claude Code thật, K-06 bước 6): file ngoài yêu cầu và chữ ký bị đổi có nơi gọi đều nêu trong verify.md, trả về Dev, không có `awaiting_push`; SA không sửa được plan.md đã chốt | `AgentServiceTest.saVerificationCatchesScopeCreepAndChangedSignature`, K-06 |
| AC-12 Tối ưu token | 2, 5 | Đạt (phần tự động): prompt không có câu xã giao, nguyên văn hay token; nhật ký đầu vào bị xoá khi Done; mở lại trả lời từ tài liệu | `TaskServiceTest.createsTicketWithMaskedSpec`, `RequestCleanerTest`, `AgentServiceTest.threeQuestionsAreThreeFreshSessions`, `AgentServiceTest.doneDropsSessionContextAndReopenRebuildsFromDocs`, K-02, K-05 |
| AC-13 Đồng bộ cơ bản | SYNC | Đạt (tự động) | `SyncServiceTest.ticketAndDocumentsTravelBothWays`, `SyncServiceTest.commitMessageNamesProjectTicketAndAction`, K-10 |
| AC-14 Đường dẫn khác máy | SYNC | Đạt (tự động) | `ProjectServiceTest.otherMachinePicksOrClonesMissingRepos`, `SyncServiceTest.ticketAndDocumentsTravelBothWays`, K-10 |
| AC-15 Migrate | SYNC | Đạt (tự động) | `ProjectServiceTest.legacyConfigWithAbsolutePathsIsMigratedOnce` |
| AC-16 Khoá mềm | SYNC | Đạt (tự động) | `SyncServiceTest.softLockWarnsTakesOverAndExpires`, `WebTest.viewOnlyRefusesWrites`, K-10 |
| AC-17 Xung đột | SYNC | Đạt (tự động) | `SyncServiceTest.offlineEditsOfTheSameFileKeepBothVersions`, `SyncServiceTest.projectFileConflictIsResolvedWithoutATicket`, K-10 |
| AC-18 Chuyển ticket | SYNC | Đạt (tự động) | `TicketGitServiceTest.handoffPushesWipAndOtherMachineContinuesOnTheSameCommit`, K-10 |
| AC-19 Không đồng bộ thứ không cần | SYNC | Đạt (tự động) | `SyncServiceTest.rebuildableAndMachineFilesAreNotSynced` |
| AC-20 Bí mật | SYNC | Đạt (tự động) | `SyncServiceTest.secretInAChangedFileBlocksTheCommit`, `SyncServiceTest.remoteUrlNeverCarriesAToken` |
| AC-31 → AC-50 Room | ROOM | Đạt (agent giả, tự động); K-12 với Claude Code thật chưa chạy | Mục "Room và đồng bộ giữa agent" |
| AC-51 → AC-55, AC-62 → AC-65 Luồng mới | CR-04 bước 1 | Đạt (tự động, agent giả); K-13 chưa chạy | Mục "Luồng vận hành ticket mới" |
| AC-56 → AC-61 Cờ chặn, push | CR-04 bước 2 | Đạt (tự động, agent giả, git thật); K-13 chưa chạy | Mục "Luồng vận hành ticket mới" |
| AC-66 → AC-69 Tự kiểm chứng | CR-04 bước 3 | Đạt (tự động, agent giả, git thật); K-13 chưa chạy | Mục "Luồng vận hành ticket mới" |
| AC-70 → AC-72 Giao diện | CR-04 bước 4 | AC-70, AC-71 đạt (node --test + JUnit); AC-72 kiểm thủ công trên dữ liệu thử | Mục "Luồng vận hành ticket mới" |
| FR-128 Thông báo 10.8 | CR-04 bước 5 | Đạt (JUnit, notifier giả; node --test) | Mục "Luồng vận hành ticket mới" |

## Test tự động Phase 1

| Test | Kiểm |
| --- | --- |
| `ProjectServiceTest.createsDataFolderWithReposAndServices` | folder dữ liệu đủ cấu trúc SRS; 3 repo với nhánh nền `test`/`main`; mỗi repo phát hiện đúng service; `project.md` có danh sách; `graph/` rỗng (không quét) |
| `ProjectServiceTest.rejectsMissingBaseBranchAndBadNames` | nhánh nền không tồn tại, tên sai, tên dành riêng, thư mục không phải git → lỗi, không tạo folder |
| `ProjectServiceTest.removeKeepsDataAndCopiedFolderCanBeRegisteredAgain` | bỏ đăng ký giữ dữ liệu; đăng ký lại folder đã có |
| `ProjectServiceTest.updateValidatesAndKeepsPmoTextInProjectMd` | sửa cấu hình (FR-04), kiểm hợp lệ, giữ phần chữ của PMO |
| `ProjectServiceTest.scanMarksUsedFolders` | quét folder dữ liệu, đánh dấu folder dự án nào đang dùng; không xoá gì |
| `ProjectServiceTest.scanReposFindsRepoChildrenOrTheFolderItself` | folder dự án: tìm repo con (bỏ folder không phải git) hoặc chính folder; nhánh nền = nhánh đang checkout; không ghi gì |
| `ServiceDetectorTest` | FR-03: repo một service, monorepo/parent pom, bỏ `node_modules`, `src`, thư mục ẩn |
| `WebTest.rejectsRequestsWithoutToken` | NFR-08: thiếu/sai token → 401, kể cả trang HTML |
| `WebTest.oneTimeLinkSetsStrictHttpOnlyCookie` | `?token=` bị từ chối (D-67); mã một lần `?once=` → cookie HttpOnly SameSite=Strict; `/shop` trả trang dự án |
| `WebTest.rejectsNonLocalClientsEvenWithToken` | NFR-08: IP ngoài máy, Host lạ → 403 |
| `WebTest.projectLifecycleOverApi` | API tạo/xem/sửa/bỏ đăng ký dự án, phát hiện service, lỗi 400/404 |
| `CliTest.initListDoctorRemove` | FR-42: `init`, `workspace add/list/remove`, `doctor` |

## Kịch bản thủ công Phase 1

**K-01 (AC-01, phần khởi tạo)**

1. `sh samples/shop/init-repos.sh`
2. `java -jar target/devmap.jar init shop --data <folder> --repo samples/shop/repos/order-service@test --repo samples/shop/repos/payment-service@main --repo samples/shop/repos/notification-service@main`
3. `java -jar target/devmap.jar serve`: trình duyệt tự mở và đã đăng nhập; terminal chỉ in link không token (D-67).
4. Trang chủ có dự án `shop`, 3 repo, 3 service. Bấm vào → `localhost:7070/shop`: tab trình duyệt có tên và màu dự án, cột giữa liệt kê 3 service theo repo, cột phải có folder dữ liệu và nhánh nền.
5. "Cấu hình dự án": đổi nhánh nền payment-service thành `nope` → báo lỗi, không lưu; đổi lại `main`, thêm môi trường `staging` → "Đã lưu"; `config.yml` cập nhật.
6. Trên trang chủ thêm dự án thứ hai qua form → mở được ở URL riêng.
   Ô **Folder dự án** → **Chọn…** chọn `samples/shop/repos` → danh sách có 3 repo, nhánh nền và service điền sẵn; **Bỏ khỏi DevMap** một repo → chỉ mất khỏi danh sách, folder repo vẫn còn trên máy.
   Nút **Chọn…** mở hộp thoại chọn folder của hệ điều hành (Windows: kiểu File Explorer, nằm trên trình duyệt). Huỷ → ô và danh sách không đổi; gõ tay đường dẫn → không quét; chọn folder → ô điền đường dẫn và danh sách folder bên trong hiện ra.
7. Kiểm `<folder>/shop/graph/` vẫn trống: không có lần quét nào tự chạy.
8. Mở `http://localhost:7070/` trong cửa sổ ẩn danh (không cookie) → 401.

## Test tự động Phase 2

| Test | Kiểm |
| --- | --- |
| `SecretMaskerTest.masksEverySecretInSampleRepos` | NFR-02 (phía tài liệu): không giá trị giả nào trong `samples/shop` (kể cả `.env`) còn sót sau khi che |
| `SecretMaskerTest.masksCommonFormats` / `leavesCodeAndAllowedValuesAlone` / `projectRulesAddPatternsAndAllowValues` | FR-35/36: các dạng bí mật; không che code, `${placeholder}`, 127.0.0.1, SHA commit; mẫu và allowlist theo dự án |
| `RequestCleanerTest` | FR-44: bỏ câu xã giao, tách ràng buộc, tìm module đích, slug tiếng Việt |
| `TaskServiceTest.createsTicketWithMaskedSpec` | AC-12 (phần cục bộ), FR-05/06/36/44: mã PMO nhập, branch chung, spec.json gọn và đã che, không file nào chứa token/IP |
| `TaskServiceTest.ticketCodes` | FR-05: mã tự sinh theo loại, trùng mã, regex của dự án, chế độ `auto` |
| `TaskServiceTest.flowGatesAndQueue` | FR-07/08, NFR-03: chuyển trạng thái hợp lệ, 2 cổng chỉ PMO, cần plan.md mới chốt, hàng đợi đổi thứ tự, tổng quan |
| `TaskServiceTest.versionsAndDiff` | FR-09: version + diff, che khi ghi, chặn tên tài liệu lạ (path traversal) |
| `TaskServiceTest.reopenKeepsCode` | FR-10: mở lại giữ mã, ghi `bugs/`, spec.json REOPEN_BUG/ADD_LOGIC |
| `WebTest.projectLifecycleOverApi` (phần ticket) | API ticket, diff, overview, SSE |
| `CliTest` (phần task) | FR-42: `task new/list/show` |

## Kịch bản thủ công Phase 2

**K-02 (FEAT bằng tay, AC-12 phần cục bộ)**

1. Ở `localhost:7070/shop` bấm "+ Ticket", loại FEAT, mã `NYX-231`, yêu cầu:
   `Chào em, nhờ em thêm hoàn tiền một phần cho order-service nhé. Token ghp_abcdefghijklmnopqrstuvwxyz0123456789. Không được đổi API cũ. Cảm ơn!`
2. Thấy cảnh báo "Đã che 1 giá trị". Tài liệu `spec.json`: không có "Chào/nhé/Cảm ơn", token là `[MASKED_TOKEN]`, `target_modules` = order-service, ràng buộc tách riêng.
3. Bấm "Bắt đầu phân tích", "Gửi PMO chốt". Sửa analysis.md hai lần → chọn v1 ↔ v2, "So sánh" thấy diff.
4. "Chốt giải pháp" khi chưa có plan.md → báo lỗi. Viết plan.md rồi chốt → ticket vào Hàng đợi.
5. Mở thêm một tab `localhost:7070/` → "Việc chờ PMO"/"Ticket đang chạy" tự cập nhật khi đổi trạng thái ở tab kia.
6. Đi tiếp tới Done; "Báo bug" → ticket về "SA phân tích", cùng mã, có `bugs/BUG-01.md`, số lần mở lại = 1.
7. CLI (tiếng Việt qua stdin): `echo "..." | java -jar target/devmap.jar task new shop --type BUG`; `task list shop`; `task show shop BUG-001`.

## Test tự động Phase 3

| Test | Kiểm |
| --- | --- |
| `ExtractorTest.javaSpringServiceAndClients` | FR-19/20: Spring endpoint, lời gọi qua field inject, publish/consume Kafka, entity → bảng, repository, RestClient |
| `ExtractorTest.javaFeignClientIsAnOutgoingCall` | Feign client là lời gọi ra, không phải endpoint |
| `ExtractorTest.configComposeAndOpenApi` | FR-20: URL trong application.yml, docker-compose `depends_on`/environment, OpenAPI (swagger-parser), `.proto` |
| `ExtractorTest.typescriptExpressAndAxios` / `pythonFastApiAndGoNetHttp` | tree-sitter: chữ ký, route, lời gọi HTTP, lời gọi theo tên |
| `ExtractorTest.neverSelectsSecretsTestsOrBuildOutput` | FR-34 (phía indexer): `.env`, khoá, test, build output không bao giờ được chọn đọc |
| `GraphServiceTest.noScanUntilPmoAsks` | AC-01/AIR-05: không có chỉ mục thì cập nhật tăng dần không làm gì; `graph/` trống |
| `GraphServiceTest.fullScanBuildsCrossRepoGraph` | FR-19/20/23: graph 3 repo, độ tin cậy edge, mức Service và mức API |
| `GraphServiceTest.indexHoldsNoSecretsAndNeverReadsEnvFiles` | FR-36/NFR-02: chỉ mục không chứa IP/token giả, không có thân hàm |
| `GraphServiceTest.incrementalUpdateParsesOnlyTheGitDiff` | FR-21/AIR-06/NFR-11: chỉ đọc lại file đổi trên nhánh nền, commit ở nhánh khác bị bỏ qua, file xoá bị gỡ |
| `GraphServiceTest.blastRadiusCrossesServices` | AIR-09/FR-23: blast radius xuyên service qua REST, giới hạn 3 tầng; tìm kiếm |
| `GraphServiceTest.manualEdgesSurviveReindex` | FR-22: edge tay còn sau khi quét lại; từ chối node không có |
| `GraphServiceTest.ticketHighlightsItsServices` | FR-23: service của ticket từ spec.json |
| `GraphPerfTest` (bật bằng `-Dperf=true`) | NFR-11: 232.000 dòng/2.000 file: quét toàn bộ + dựng graph 8,2 s (giới hạn 180 s); cập nhật tăng dần 0,7 s (giới hạn 20 s), đo ngày 29/10/2026 |

## Kịch bản thủ công Phase 3

**K-03 (graph, AC-01 phần graph, AC-09 phần mặc định tắt)**

1. Dự án `shop` vừa tạo (K-01). Mở tab Graph: chỉ có 3 service, khung vàng "chưa có chỉ mục", `graph/` trống.
2. Bấm "Quét toàn bộ dự án" → hộp xác nhận báo số file sẽ đọc, không tốn token → OK → khoảng 1 giây sau graph có 51 node.
3. Mức Service: order → payment (http/config/compose), order → topic `order.created` → notification, bảng `orders`, `payment`.
4. Nhấp đúp `order-service` → các API của order và `POST /api/payments` của payment. Tìm `PaymentService.pay` → chọn tầng 3 → "Blast radius" → thấy `PaymentClient.charge` của order-service.
5. Chọn một ticket ở "Tô sáng ticket…" → service của ticket có viền vàng.
6. "Nối edge tay từ node này" → chọn node khác → Lưu. "Quét toàn bộ" lại → edge tay vẫn còn.
7. Commit một file mới vào nhánh `test` của `samples/shop/repos/order-service`, bấm "Cập nhật theo git diff" → báo "đọc 1" ở order-service, "đã mới nhất" ở repo khác.
8. CLI: `java -jar target/devmap.jar index shop` và `index shop --full`.

## Test tự động Phase 4

| Test | Kiểm |
| --- | --- |
| `RuleServiceTest.serviceRulesInheritProjectDefault` | FR-29: preset theo loại service ← mặc định dự án ← rule service; file chỉ lưu phần khác; khôi phục kế thừa; mẫu commit |
| `RuleServiceTest.protectedBranchesAlwaysIncludeBaseBranches` | FR-30: nhánh nền luôn được bảo vệ; mẫu `release/*`; mẫu commit thiếu `{code}` bị từ chối |
| `RuleServiceTest.brokenWrapperFallsBackToInstalledTool` | FR-31: wrapper hỏng (thiếu `gradle-wrapper.jar`) → chạy lại bằng `gradle`/`mvn` cài sẵn; máy không có thì báo file wrapper cần sửa; Windows gọi `.\gradlew` tường minh |
| `RuleServiceTest.scopeSortsChangedFiles` | FR-32: phân loại file cấm sửa, DB schema, dependency theo service |
| `RuleServiceTest.globs` | glob của rule (`**`, `*`, tên file, thư mục) |
| `RuleServiceTest.layerCheckFindsControllerCallingRepository` | AIR-12/AC-10: `OrderReportController → OrderRepository` của repo mẫu; payment-service sạch |
| `RuleServiceTest.qualityGateRunsConfiguredCommands` | FR-31: chạy lệnh cấu hình trong thư mục service; lệnh lỗi, thiếu lệnh, vi phạm tách lớp → không đạt |
| `RuleServiceTest.conventionsCollectedFromCodeThenApproved` | FR-33: bản nháp từ code (không đọc `.env`, đã che IP), giữ phần PMO viết, duyệt, thu thập lại về bản nháp |
| `TicketGitServiceTest.ticketFromWorktreeToConfirmedPush` | FR-24/26/27, NFR-07, AC-05, AC-10: worktree từ nhánh nền mới nhất (có commit vừa push lên origin), checkout của PMO không đổi; `pom.xml` cần PMO duyệt (Dev không tự duyệt được); `.env` không commit được; commit mang mã; gate không đạt vì Controller→Repository, sửa xong thì đạt; chưa đạt thì không sang SA; Done chỉ qua xác nhận push của PMO; origin nhận đúng commit, repo không đổi thì không push; changes.md, tests.md, history.md |
| `TicketGitServiceTest.protectedBranchesAreRefused` | FR-30: branch ticket khớp mẫu bảo vệ không bắt đầu được; refspec có `+` bị từ chối |
| `TicketGitServiceTest.pushOnlyTheVerifiedCommit` | commit thêm sau khi gate đạt thì không push được |
| `TaskServiceTest.reopenKeepsCode` (cập nhật) | ticket không có repo vẫn đi tay được tới Done |

## Kịch bản thủ công Phase 4

**K-04 (AC-05, AC-10 phần chặn, AC-02 phần Dev bằng tay)**

Chuẩn bị: dự án `shop` (K-01). Mỗi repo trong `samples/shop/repos` cần một remote `origin` để push thử:
`git clone --bare samples/shop/repos/order-service <tmp>/order-service.git` rồi `git -C samples/shop/repos/order-service remote add origin <tmp>/order-service.git` (tương tự payment-service).

1. Tab "Rule & convention": mặc định dự án có preset trống, 3 ô khoá (xác nhận push, không force-push, không push branch bảo vệ) và dòng "Nhánh nền luôn được bảo vệ: test, main". Chọn `order-service` → preset `maven`, lệnh `mvn -q test`. Máy không có Maven thì đổi lệnh thành lệnh có sẵn (ví dụ `git status`) → Lưu → nút "có rule riêng"; `rules/order-service.devrules.yml` chỉ chứa phần đổi.
2. "Thu thập từ code" → coding convention có mục order-service/payment-service, nhãn "Bản nháp"; "Sửa" thêm một dòng chuẩn riêng → Lưu; "Duyệt" → nhãn "PMO đã duyệt". `conventions.md` không có giá trị trong `.env`.
3. Tạo ticket FEAT `NYX-7` nhắc order-service và payment-service, đi tới "Sẵn sàng" (K-02). Cột phải: tick/bỏ tick repo → "Lưu repo".
4. "Bắt đầu triển khai (pull nhánh nền)" → mục Code có 2 repo, branch `feature/NYX-7-…`, worktree ở `~/.devmap/worktrees/shop/NYX-7/`. Repo gốc vẫn ở nhánh cũ.
5. Trong worktree order-service: thêm một file Java và sửa `pom.xml`. Ở ticket nhập nội dung commit → "Commit" → thẻ vàng "Cần PMO duyệt: pom.xml – đổi dependency" → "PMO duyệt và commit" → commit `NYX-7: …`. Tạo `.env` trong worktree → Commit → báo không commit file bí mật (xoá file đi).
6. "Chạy quality gate" → order-service "gate chưa đạt", tests.md có `OrderReportController → OrderRepository`. Bấm "Chuyển SA kiểm chứng" → báo lỗi gate. Xoá `OrderReportController.java` trong worktree, commit, chạy lại gate → "gate đạt" → chuyển SA kiểm chứng → "SA đạt, chờ PMO xác nhận".
7. "Xác nhận push" → khung xem lại: repo → origin/branch, số commit, tests.md, diff. Bấm "Push" → ticket Done; `git -C <tmp>/order-service.git branch` có branch ticket; payment-service (không đổi) không bị push.
8. CLI: `java -jar target/devmap.jar rules show shop order-service`, `rules check shop --repo order-service` (exit 1, báo vi phạm tách lớp), `rules check shop --path ~/.devmap/worktrees/shop/NYX-7/order-service --repo order-service`.
9. Cấu hình mặc định dự án thêm `feature/*` vào branch bảo vệ → ticket mới không bắt đầu triển khai được ("branch được bảo vệ"). Xoá đi; xoá `test` khỏi danh sách → `test` vẫn hiện trong nhánh nền được bảo vệ.

## Test tự động Phase 5

Agent giả (`AgentServiceTest.FakeAgent`) gọi công cụ qua đúng `McpServer.handle` (JSON-RPC như Claude Code), chạy đồng bộ.

| Test | Kiểm |
| --- | --- |
| `AgentServiceTest.threeQuestionsAreThreeFreshSessions` | AC-07, AC-12, FR-37/38/40, AIR-11: `initialize`/`tools/list` (SA không có công cụ sửa file), 3 phiên 3 token khác nhau, system prompt giống hệt, prompt không có câu xã giao/nguyên văn/token, câu 2 thấy summary.md của câu 1 nhưng không thấy câu hỏi 1, summary.md tự ghi khi agent quên, token theo ticket và dự án, SA không chốt được, task.md không đọc được |
| `AgentServiceTest.toolsNeverServeSecretsOrWholeFiles` | AC-06, AC-09, AC-10, FR-34/35: `.env` và `../` bị từ chối, đoạn > 80 dòng và snippet cả class bị từ chối, IP trong code bị che, graph 2 tầng trong prompt, quét toàn bộ đúng một lần, nhật ký không có giá trị `.env` hay nguyên file, Dev không chạy trước khi chốt |
| `AgentServiceTest.saVerificationCatchesScopeCreepAndChangedSignature` | AC-11, FR-43, AIR-03/13/14, FR-25/28: SA phân tích → gửi chốt; Dev pull, không ghi được `.env`/ngoài worktree, chưa gate thì không sang SA, commit mang mã; SA kiểm chứng tự chạy, `verify_facts` nêu `Extra.java` và `OrderService.create` ← `OrderController.create`; verify.md thiếu thì không đạt; trả về Dev; PMO tự commit trong worktree → phiên Dev sau được báo, changes.md cập nhật |
| `AgentServiceTest.doneDropsSessionContextAndReopenRebuildsFromDocs` | FR-45, AC-12, FR-11, AC-03: Done xoá nhật ký/thư mục phiên, tài liệu còn; mở lại thì prompt có REOPEN_BUG và summary.md cũ; SA không đạt khi analysis.md chưa có BUG-01 |
| `AgentServiceTest.reportingABugStartsSaInTheChat` | FR-10, D-55: "Báo bug" tự mở phiên SA, mô tả và phiên SA có trong chat; mô tả trống hoặc đang có phiên chạy thì từ chối |
| `AgentServiceTest.unknownSessionTokenIsRejected` | NFR-06: token phiên lạ hoặc thiếu bị từ chối |
| `ClaudeCodeProviderTest.parsesStreamJson` | đọc stream-json của Claude Code 2.1.x: chữ, lời gọi công cụ, kết quả, usage, lỗi |
| `ClaudeCodeProviderTest.runsWithoutBuiltInToolsOrUserSettings` | `--tools ""`, `--strict-mcp-config`, `--setting-sources project`, `--allowed-tools mcp__devmap`, `--permission-mode dontAsk` |
| `WebTest.mcpNeedsALiveSession` | `/mcp` cần token phiên còn sống; run token không mở được; IP ngoài máy → 403 |
| `SecretMaskerTest.keepsBranchNamesAndPathsButNotRandomTokens` | D-40: branch/đường dẫn không bị che, token ngẫu nhiên vẫn bị che |

## Kịch bản thủ công Phase 5

**K-05 (Claude Code thật; AC-06, AC-07, AC-09, AC-12, một phần AC-02)**

Bước 1–3 đã chạy qua API ngày 29/10/2026 trên `samples/shop` với Claude Code 2.1.312: phiên SA dùng `get_ticket_docs`, `search_graph`, `get_signatures`, `write_ticket_doc`;
nhật ký đầu vào không có "Chào em", "Cảm ơn", IP hay mật khẩu giả; 53.919 token vào (40.159 đọc từ cache), 2.647 ra, $0,17. Các bước còn lại chưa chạy với agent thật.

1. Dự án `shop` đã quét toàn bộ (K-03). Tạo ticket `NYX-9`: "Chào em, nhờ em thêm hoàn tiền một phần cho order-service nhé. Không được đổi API cũ. Cảm ơn!"
2. Tab Chat (mặc định) → hỏi "Hoàn tiền một phần sẽ chạm những service, API và method nào?" → Gửi. Tin SA bên trái khung nét đứt, ghi "phiên mới", "Ngữ cảnh: spec.json, graph", các bước hiện dần (fetch theo git diff, từng công cụ). Ticket sang "SA phân tích".
3. "Đầu vào agent" → không có nguyên văn yêu cầu, không có giá trị trong `.env`, không có nguyên file. Cột phải "Token đã dùng" có số của ticket và dự án.
4. Hỏi tiếp 2 câu → mỗi câu một phiên mới, câu sau nhắc lại đúng điều đã chốt (nhờ summary.md).
5. Bảo SA "phân tích và gửi chốt" → analysis.md (AC Given/When/Then), plan.md (việc theo repo, tên file) → "Chờ PMO chốt". Bấm "Yêu cầu phân tích lại" một lần, hỏi lại, rồi "Chốt giải pháp".
6. Ticket "Sẵn sàng" → hỏi "Triển khai" (tự chọn Dev) → Dev pull nhánh nền, sửa, chạy gate, commit `NYX-9: …`, chuyển SA; SA kiểm chứng tự chạy, ghi verify.md.
7. Cố ý bảo Dev sửa thêm một file ngoài plan và đổi chữ ký `OrderService.create` → SA nêu cả hai trong verify.md, trả về Dev (AC-11).
8. Tick "Quét toàn bộ dự án cho câu này" → hộp xác nhận báo số file → bước "PMO bật quét toàn bộ…" chỉ có ở câu đó (AC-09).
9. Xác nhận push → Done → `~/.devmap/sessions/shop/NYX-9/` không còn; "Đầu vào agent" báo đã đóng. "Báo bug" → hỏi SA → trả lời từ tài liệu (AC-12, AC-03).
10. CLI: `java -jar target/devmap.jar prompt shop NYX-9 --role sa --question "..."` in system prompt, prompt, công cụ; không gọi LLM.

## Test tự động Phase 6

| Test | Kiểm |
| --- | --- |
| `AgentServiceTest.queueRunsMaintTicketsInPmoOrder` | AC-04, FR-07, NFR-10: PMO đổi thứ tự 2 ticket MAINT; "Chạy hàng đợi" chạy Dev ticket thứ nhất, ticket thứ hai chỉ bắt đầu khi ticket thứ nhất đã "Chờ PMO xác nhận"; gate đạt; hàng đợi tự tắt khi hết; hàng đợi trống thì báo lỗi; audit.jsonl có thao tác PMO, công cụ của DEV/SA kèm service và rule, không có nội dung file |
| `AgentServiceTest.saVerificationCatchesScopeCreepAndChangedSignature` (thêm) | D-45: SA không ghi được plan.md đã chốt; Dev xoá file bằng `delete_file`, không xoá được `.env`; ghi chú "Commit PMO tự làm" |
| `TicketGitServiceTest.ticketFromWorktreeToConfirmedPush` (sửa) | AC-10, D-44: controller mới gọi thẳng repository làm gate không đạt; vi phạm có sẵn ở nhánh nền chỉ liệt kê, gate đạt |
| `TaskServiceTest.createsTicketWithMaskedSpec` (thêm) | NFR-10: tạo ticket ghi vào audit.jsonl, đã che |
| `WebTest.projectLifecycleOverApi` (thêm) | NFR-10: quét chỉ mục của PMO và thao tác ticket có trong `/audit`, request lỗi và lệnh đọc không ghi, lọc theo ticket; `/agents`; "Chạy hàng đợi" khi trống → 400 |
| `GraphPerfTest` (`-Dperf=true`) | NFR-11, đo lại ngày 29/10/2026 sau Phase 6: 232.000 dòng/2.000 file quét toàn bộ + dựng graph 17,1 s (giới hạn 180 s), tăng dần 0,42 s (giới hạn 20 s) |

NFR-12 (tối đa 2 agent, phiên sau chờ lượt) không đổi từ Phase 5: pool cố định `devmap.agent.max-concurrent`, tin agent hiện "Đang chờ lượt" cho tới khi có chỗ.

## Kịch bản Phase 6

**K-06 (Claude Code thật, đã chạy ngày 29/10/2026; AC-02, AC-03, AC-05, AC-06, AC-07, AC-08, AC-11, AC-12, NFR-10)**

Môi trường: bản sao `samples/shop` (`init-repos.sh <thư mục>`, mỗi repo có remote `origin` là bare repo), `devmap.home` riêng, Claude Code 2.1.312, máy không có `mvn` trong PATH nên rule dự án dùng `mvnw.cmd -q -DskipTests compile` và `mvnw.cmd -q test`. Tổng chi phí 3,39 USD (cộng từ chat.json).

1. Quét toàn bộ một lần. Tạo `NYX-21` bằng câu có "Chào em… nhé… Cảm ơn!" và một token `ghp_…`: spec.json gọn, token thành `[MASKED_TOKEN]` (AC-12).
2. Hỏi SA "phân tích và gửi chốt": analysis.md có 6 AC Given/When/Then, plan.md có 2 phương án, việc theo file, ghi chú đổi DB schema; → "Chờ PMO chốt". 96.727 token vào (79.660 đọc từ cache), 0,28 USD.
3. PMO chốt. Hỏi Dev, kèm yêu cầu cố ý lệch phạm vi: Dev pull nhánh nền vào worktree, sửa, viết test, nhưng **từ chối** phần lệch vì trái plan đã chốt; commit bị chặn vì `pom.xml` thêm dependency cần PMO duyệt (FR-32). Gate lần đầu không đạt vì vi phạm có sẵn ở nhánh nền → sửa D-44.
4. PMO duyệt `pom.xml`; Dev thấy `target/` chưa có `.gitignore` nên dừng hỏi PMO thay vì commit file build → thêm `.gitignore` vào mẫu (D-45).
5. Dev commit `NYX-21: …`, gate đạt, chuyển SA; SA kiểm chứng tự chạy, nêu đúng 2 file ngoài plan nhưng tự sửa plan.md để chấp nhận → khoá plan.md sau khi chốt (D-45).
6. AC-11: PMO trả về Dev và tự commit trong worktree: đổi chữ ký `PaymentClient.charge` (nơi gọi `OrderService.create`) và thêm `util/NoteFormatter.java`. Dev chạy gate, chuyển SA. SA kiểm chứng: verify.md nêu đích danh cả hai mục, nơi gọi, "Kết luận: KHÔNG ĐẠT", trả về Dev; không có `awaiting_push`.
7. Dev làm theo phương án SA đề xuất (khôi phục chữ ký, xoá file bằng `delete_file`), SA kiểm chứng lại: ĐẠT → "Chờ PMO xác nhận".
8. PMO xác nhận push: `origin` có nhánh `feature/NYX-21-…` với 4 commit đều mang `NYX-21:`; ticket Done; `sessions/shop/NYX-21/` bị xoá, "Đầu vào agent" báo đã đóng (FR-45). Mở lại "Báo bug" → hỏi SA: ngữ cảnh chỉ spec.json, summary.md, analysis.md, plan.md, graph; trả lời đúng quy tắc BR-4 đã chốt (AC-03, AC-12).
9. AC-08: thêm dự án `lendbiz` (bản sao repo khác), hỏi SA ở `lendbiz/LB-1` và `shop/NYX-22` cùng lúc: `/agents` của mỗi dự án báo đúng ticket đang chạy; nhật ký mỗi dự án không có dòng nào của dự án kia.
10. Nhật ký đầu vào còn lại không chứa giá trị nào của `.env`, IP `10.12.0.*` hay token `ghp_…` (AC-06). `logs/audit.jsonl` của `shop`: 228 dòng, có PMO/SA/DEV, ticket, repo, service, rule; không có bí mật (NFR-10).

**K-07 (giao diện, kiểm bằng tay; AC-04, AC-08)** — chưa chạy trên trình duyệt trong Phase 6

1. Mở `/shop` và `/lendbiz` ở hai tab. Bấm "Bật thông báo" → cho phép.
2. Hỏi agent ở `shop`: tiêu đề tab `shop · SA đang soạn tài liệu (NYX-…)`, biểu tượng có chấm xanh dương (D-51). Chuyển sang tab khác: khi xong có thông báo "Agent đã chạy xong"; bấm vào → về đúng tab, mở đúng ticket.
3. Agent gửi PMO chốt: tiêu đề `(1) shop · Cần PMO duyệt (NYX-…)`, chấm vàng, thông báo "Chờ PMO chốt giải pháp…". Trang chủ: `(1) DevMap`.
4. Phiên agent lỗi (ví dụ đặt `devmap.agent.command` sai): tiêu đề `shop · Phiên agent lỗi (…)`, chấm đỏ, thông báo lỗi.
5. Hai ticket MAINT Sẵn sàng: đổi thứ tự bằng ↑↓, bấm "Dev triển khai" → nút thành "Tạm dừng triển khai", "đang làm <mã>", ▶ ẩn đi và trang ticket trong hàng đợi cũng hiện "Tạm dừng triển khai"; ticket thứ hai chỉ bắt đầu khi ticket thứ nhất sang "Chờ PMO xác nhận" (AC-04). Bấm tạm dừng ở trang ticket → khung hàng đợi đổi lại "Dev triển khai", phiên đang chạy vẫn làm xong (D-57).
6. Tab "Nhật ký": lọc theo ticket, thấy thao tác của PMO, SA, DEV.
7. Đang có agent chạy, Ctrl+C ở cửa sổ `devmap serve` → in cảnh báo, server vẫn chạy; Ctrl+C lần nữa trong 10 giây → tắt. Không có agent → Ctrl+C tắt ngay.
8. Đóng tab khi agent đang chạy → mở lại thấy agent vẫn chạy tiếp.
9. D-56 (logic ở `TabWatcherTest`): mở hai tab, đóng một → server vẫn chạy; F5 tab còn lại → vẫn chạy; đóng nốt → trong 25 giây tiến trình `java` thoát, `~/.devmap/serve.url` bị xoá. Đóng hết tab khi agent đang chạy → server chờ agent xong rồi mới thoát. `devmap serve --keep-running`: đóng hết tab, server vẫn chạy.

**K-08 (giao diện, kiểm bằng tay; D-50)**

1. Ticket Sẵn sàng, chưa có worktree: tích "Code và push thẳng vào nhánh nền" → hộp xác nhận → dòng Branch thành "Nhánh nền của từng repo (push thẳng)". Bấm Bắt đầu triển khai: thẻ repo hiện `main ← main`, ô tích biến mất.
2. Đi hết gate → SA kiểm chứng → Xác nhận push: hộp xác nhận ghi `→ origin/main`; origin/main lên commit đó, không có branch `feature/*` (tự động: `TicketGitServiceTest.directModePushesToTheBaseBranch`).
3. Ticket mơ hồ: SA trả lời câu hỏi đánh số, summary.md có `## Câu hỏi chờ PMO` → tab "Câu hỏi chờ PMO (n)" hiện đầu tiên. Trả lời 1 câu, bấm Gửi → chuyển sang Chat, phiên SA mới nhận đúng câu hỏi → trả lời; xong phiên, câu đã trả lời mất khỏi tab.

**K-09 (giao diện, kiểm bằng tay; D-51)** — tự động phần backend: `AgentServiceTest.approvedTicketImplementsItselfAfterReviewingNewBaseCommits`, `queueRunsMaintTicketsInPmoOrder`, `TicketGitServiceTest`, `YamlTest`

1. Tạo ticket mơ hồ, chuyển sang ứng dụng khác: khi SA ghi `## Câu hỏi chờ PMO`, thông báo hệ điều hành "Agent cần PMO trả lời n câu hỏi…" ở lại tới khi bấm; bấm → mở ticket, tab Câu hỏi. Danh sách ticket có nhãn vàng "Cần PMO trả lời (n)".
2. Cột phải "Repo" chỉ có các service SA đã `set_repos`; "Service khác của dự án (n)" mở ra mới thấy phần còn lại.
3. Hỏi SA câu thứ hai: bước đầu phiên là "Chỉ mục … repo của ticket đã mới nhất…", không có bảng "Service ảnh hưởng" dựng lại.
4. PMO chốt → Sẵn sàng: bấm "Triển khai": repo của service chuyển sang branch ticket (`git branch --show-current` trong folder service), thanh tiến trình tím "Dev đang triển khai · n bước · <bước mới nhất>" chạy trên đầu ticket; tiêu đề tab đổi theo. Dev xong → tự sang "SA đang kiểm chứng" (xanh ngọc) → "Cần PMO xác nhận push".
5. Có commit mới trên nhánh nền sau khi SA phân tích: phiên Dev có bước "Nhánh nền có commit mới ở …", summary.md có `## Rà soát nhánh nền`.
6. Repo service còn file chưa commit của PMO: "Triển khai" báo "repo đang ở nhánh … với n file chưa commit…", không đổi gì.


## Đồng bộ nhiều máy (SYNC, `docs/CHANGE-SYNC.md`)

Hai "máy" giả lập trong thư mục tạm của test: `machineA/`, `machineB/` (mỗi máy `home/` = `~/.devmap` riêng, `data/` = folder dữ liệu riêng, `machine` riêng trong `workspaces.yml`) và một bare repo cục bộ `remote/devmap-data.git` làm remote. Không cần mạng.

| Test | Kiểm |
| --- | --- |
| `SyncServiceTest.ticketAndDocumentsTravelBothWays` | AC-13 (đồng bộ theo dự án, D-53): A bật đồng bộ cho shop, tạo ticket, sửa analysis.md, đồng bộ → B clone repo dữ liệu của shop vào folder gốc, thấy dự án (tự đăng ký), ticket, đúng nội dung; B sửa → A thấy sau khi đồng bộ, có sự kiện `pulled`. AC-14: `config.yml` trên B có `remote`, không có đường dẫn tuyệt đối; repo của B chưa có đường dẫn |
| `SyncServiceTest.commitMessageNamesProjectTicketAndAction` | FR-47: `data(shop/NYX-231): cập nhật analysis.md`, `data(shop): …`, `data(lock): heartbeat …`; thay đổi phải đứng yên một nhịp mới commit |
| `SyncServiceTest.softLockWarnsTakesOverAndExpires` | AC-16: A giữ khoá (có trên remote) → B mở: "Đang mở ở máy machineA", chỉ xem, chờ chọn; B chiếm quyền → A chuyển chỉ xem ở heartbeat sau; máy C với đồng hồ +11 phút thấy khoá hết hạn, tự lấy khoá |
| `SyncServiceTest.offlineEditsOfTheSameFileKeepBothVersions` | AC-17: A và B cùng sửa analysis.md khi chưa đồng bộ → file chính = bản A (đã lên remote), `analysis.conflict-machineB.md` = bản B, trạng thái Có xung đột, ticket NYX-231; máy A cũng thấy; PMO ghép → hết xung đột, đồng bộ lại |
| `SyncServiceTest.rebuildableAndMachineFilesAreNotSynced` | AC-19: graph/, logs/, cache/, sessions/, `.bak`, `.tmp`, `.lock` không có trong repo dữ liệu; zip xuất không có graph; nhập không ghi đè |
| `SyncServiceTest.secretInAChangedFileBlocksTheCommit` | AC-20: token `ghp_…` ghi thẳng vào history.md → không commit, báo `history.md:<dòng> (TOKEN)`, log không chứa giá trị, remote không có; sửa xong thì commit được |
| `SyncServiceTest.remoteUrlNeverCarriesAToken` | URL remote dạng `https://user:token@…` bị từ chối |
| `ProjectServiceTest.legacyConfigWithAbsolutePathsIsMigratedOnce` | AC-15: `path` tuyệt đối → `remote` trong config.yml, đường dẫn sang `workspaces.yml` (khoá remote chuẩn hoá hoặc `shop/<repo>`), `config.yml.bak` đúng bản cũ, chỉ chạy một lần |
| `ProjectServiceTest.otherMachinePicksOrClonesMissingRepos` | AC-14: máy B không có đường dẫn → `problems` báo, `dir()` báo rõ; clone giúp vào folder chọn; chọn folder có remote không khớp bị từ chối; đường dẫn của A không đổi |
| `TicketGitServiceTest.handoffPushesWipAndOtherMachineContinuesOnTheSameCommit` | AC-18: Dev không chuyển được (chỉ PMO xác nhận push), chưa xác nhận thì origin chưa có branch; xác nhận → commit `NYX-7: WIP: …`, origin có đúng commit, task.md có `handoff`; máy B (clone riêng, `~/.devmap` riêng) tiếp tục: đúng branch, đúng commit, có file WIP, `handoff` được xoá |
| `WebTest.viewOnlyRefusesWrites` | FR-53: chế độ chỉ xem → ghi trả 423, đọc và `/api/sync` vẫn chạy |

**K-10 (giao diện, kiểm bằng tay trên hai máy thật; AC-13, AC-14, AC-16, AC-17, AC-18)** — chưa chạy

1. Máy A: tạo repo private rỗng `devmap-data`; trang chủ → Dùng trên nhiều máy → nhập remote → Bật đồng bộ. Thanh trên cùng: "Đã đồng bộ".
2. Máy B: trang chủ → Clone dữ liệu về máy này (folder trống). Dự án hiện ở danh sách; mở dự án: thẻ "n repo chưa có trên máy này" → Chọn folder đã có / Clone vào folder…; thẻ biến mất.
3. Máy A đang mở; máy B chạy `devmap`: dải vàng "Đang mở ở máy A" với Chỉ xem / Chiếm quyền. Chỉ xem: sửa gì cũng báo "chỉ xem". Chiếm quyền: trong vòng một phút máy A hiện dải vàng "Máy B đã chiếm quyền…".
4. Rút mạng cả hai máy, cùng sửa analysis.md của một ticket (Cấu hình → sửa tay hoặc qua agent): thanh trên "Có thay đổi chưa đẩy". Cắm mạng, Đồng bộ ngay ở cả hai: ticket có nhãn đỏ "Có xung đột"; mở ticket thấy hai bản cạnh nhau; Lưu bản ghép → nhãn mất ở cả hai máy sau lần đồng bộ sau.
5. Ticket đang Dev triển khai trên A: Chuyển sang máy khác → thẻ liệt kê repo/branch/file → Xác nhận push và chuyển. Máy B: mở ticket → Tiếp tục trên máy này → `git log -1` trong repo service của B là commit WIP.
6. `~/.devmap/workspaces.yml` máy A: `sync: {auto_push: false}`, khởi động lại; sửa một tài liệu → thanh trên có thẻ "… commit dữ liệu chờ đẩy" và nút Đẩy lên remote.

## Biểu tượng khay và thông báo (TRAY, `docs/CHANGE-TRAY.md`)

| Test | Kiểm |
| --- | --- |
| `NotificationTest.importantChangesRaiseANotice`, `lightEventsAndStatesThatJustStayRaiseNothing` | AC-21: đúng loại thì báo; agent xong bước, đồng bộ xong, ticket đứng yên không báo |
| `NotificationTest.quietHoursCrossMidnightAndHoldForErrorsToo`, `snoozeEndsByItself`, `kindsAndProjectsTurnOffOneByOne` | AC-21: giờ yên lặng, tạm tắt, bật/tắt theo loại và dự án |
| `NotificationTest.theTicketOnScreenDoesNotPopUp`, `TrayServiceTest.theTicketOpenInAVisibleTabStaysQuiet` | FR-65: đang mở đúng ticket thì không popup |
| `NotificationTest.threeEventsInTenSecondsBecomeOneNotification`, `theSameEventOfTheSameTicketWaitsFiveMinutes` | AC-22 |
| `NotificationTest.aTokenInAnEventNeverReachesTheScreen`, `noticesCarryFixedLinesOnly` | AC-23 |
| `TrayTest.withoutATrayTheNotifierDeclinesQuietly`, `WebTest.serverRunsWithoutATray` | AC-24 |
| `TrayServiceTest` | Ticket thật qua notifier giả: popup, số việc, việc có từ trước khi chạy, giờ yên lặng, gate không đạt |
| `TrayTest.eachStateIsDrawnAtEachSize`, `picksThePreparedSizeForTheScreenScale` | FR-59: 4 trạng thái ở 16/24/32 px |
| `TrayTest.autostartWritesAndRemovesTheShortcut` | FR-70: tạo và xoá `.lnk` thật ở thư mục tạm (chỉ Windows) |
| `WebTest.oneTimeLinkLogsInOnceAndKeepsTheTicket`, `TrayTest.loginLinksWorkOnceAndExpire` | Link khay dùng một lần, hết hạn, giữ ticket |
| `SyncServiceTest.quittingReleasesTheLockSoTheOtherMachineNeedNotWait`, `quittingLeavesAnotherMachinesLock` | FR-67: nhả đúng khoá của máy này |

**K-11 (kiểm bằng tay trên Windows 10 và Windows 11, có ảnh chụp nếu được)** — chưa chạy

- [ ] **AC-25** Chạy `DevMap.cmd`: không còn cửa sổ terminal sau khi khởi động; biểu tượng hiện ở khay, rõ nét ở 100% và 150% DPI.
- [ ] **AC-26** Đóng trình duyệt, cho agent chạy tới bước cần chốt giải pháp: toast hiện ở góc màn hình; bấm vào mở đúng dự án, đúng ticket, không phải nhập token.
- [ ] **AC-27** Biểu tượng hiện chấm đỏ kèm số việc chờ; hết việc chờ thì chấm mất.
- [ ] **AC-28** Menu chuột phải hiển thị đúng tiếng Việt có dấu; "Việc chờ bạn" mở đúng ticket; Thoát hỏi xác nhận khi còn agent chạy; sau khi thoát biểu tượng mất và Task Manager không còn `javaw`.
- [ ] **AC-29** Chạy `DevMap.cmd` lần hai: không có server thứ hai, trình duyệt mở ra.
- [ ] **AC-30** Bật "Khởi động cùng Windows", đăng xuất rồi đăng nhập lại: DevMap tự chạy, biểu tượng hiện, không tự mở trình duyệt. Tắt mục này: shortcut trong `shell:startup` mất.
- [ ] **D-65** Ticket in_dev có gate không đạt: bấm "Bỏ qua gate", để trống lý do → báo lỗi; ghi lý do → ticket sang "SA kiểm chứng", `tests.md` có mục "PMO bỏ qua gate" kèm lý do, tab chat mở phiên SA kiểm chứng. Test tự động: `TicketGitServiceTest.pmoWaivesGateWithReason`.
- [ ] **D-66** Ticket chưa Done, agent không chạy: bấm "Huỷ task", để trống lý do → báo lỗi; ghi lý do → ticket sang "Đã huỷ" (badge gạch ngang, lọc được ở danh sách), ra khỏi hàng đợi, không còn nút chuyển trạng thái hay Báo bug, nhật ký có dòng "Huỷ ticket từ …" kèm lý do đã che bí mật, tab chat trống, hỏi agent bị từ chối. Bấm "Mở lại ticket" (hỏi xác nhận) → ticket về "Mới", nhật ký có `cancelled → new`. Test tự động: `TaskServiceTest.pmoCancelsTicketWithReason`.
- [ ] **D-72** Ticket kẹt (ví dụ SA phân tích không có phiên), agent không chạy: bấm "Đổi trạng thái", chọn trạng thái, để trống lý do → báo lỗi; ghi lý do → ticket sang trạng thái đã chọn dù gate/push chưa qua, nhật ký có "Đổi trạng thái bằng tay A → B, lý do: …" đã che bí mật; chọn Sẵn sàng → ticket vào hàng đợi. Agent đang chạy → nút ẩn, API từ chối. Test tự động: `TaskServiceTest.pmoForcesStatusWithReason`.

## Room và đồng bộ giữa agent (ROOM, `docs/CHANGE-ROOM.md`)

Agent giả (`FakeAgent`) đi qua MCP thật, repo git thật của `samples/shop`, folder dữ liệu thật; hàng đợi đồng bộ chạy trong luồng test nên thứ tự phiên xác định.

| Test | AC |
| --- | --- |
| `RoomRouterTest`, `RoomFlowTest.vagueMessageAsksWithoutAnyLlmCall` | AC-31: `@Dev chạy lại test` → Dev; "quy tắc hoàn tiền khi có phí là gì?" → SA; câu mơ hồ → nút chọn, không gọi agent |
| `AgentServiceTest.toolsNeverServeSecretsOrWholeFiles` | AC-32: trước khi chốt Dev bị từ chối `edit_file`/`commit`/`run_quality_gate`, ghi được `write_proposal`; tắt cấu hình thì không mở được phiên Dev |
| `RoomFlowTest.devTechnicalFindingUpdatesPlanAndDevContinues` | AC-33, AC-35, FR-84, token phiên đồng bộ |
| `RoomFlowTest.acChangeFromDevProposalNeedsThePmoWhateverTheAgentSays`, `ImpactRulesTest` | AC-34 |
| `RoomFlowTest.loopStopsAfterTwoRoundsAndHourlyCapPauses` | AC-36, AC-40 (nhiều vòng SA ↔ Dev không đổi status) |
| `RoomFlowTest.eventsRunInOrderAndSurviveARestart` | AC-37, FR-83 |
| `RoomFlowTest.undoRestoresThePreviousVersionAndTellsDev` | AC-38 |
| `RoomFlowTest.twoJobsInOneMessageRunInParallel` | AC-39 (hai luồng thật, mỗi phiên thấy phiên kia đang chạy) |
| `TaskServiceTest.everyPairOutsideTheTableIsRefused` | AC-40 (nay theo bảng CR-04 §7, xem AC-55) |
| `TaskServiceTest.oldStatusesMigrate` | AC-41 |
| `RoomFlowTest.caseA1KeepsImplementing` | AC-42 |
| `RoomFlowTest.caseA2StopsDevCommitsWipAndReapproves` | AC-43 |
| `RoomFlowTest.caseB1BugInTheWorkInProgress` | AC-44 |
| `RoomFlowTest.caseB2FixOldBugHereGoesLikeA2` | AC-45 |
| `RoomFlowTest.caseB3ReopensTheOtherTicketAndFlagsOverlap` | AC-46 |
| `RoomFlowTest.caseB4CreatesANewBugTicket` | AC-47 |
| `RoomFlowTest.bugCasesAreGuessedLocally` | AC-48 |
| `RoomFlowTest.devThatDoesNotStopIsCancelledAndItsWorkCommitted` | AC-49 (huỷ sau 1 giây trong test; cấu hình mặc định 60 giây) |
| `RoomFlowTest.skipReapprovalUnlessANewRepoIsAdded` | AC-50 |
| `RoomFlowTest.pmoHandEditsAndBugsAfterDeployReachSa` | FR-77: PMO tự commit → SA ghi nhận một lần; báo bug sau deploy → SA cập nhật analysis.md trước Dev |

**K-12 (Claude Code thật trên `samples/shop`)** — chưa chạy

- [ ] Ticket FEAT order-service: SA phân tích qua room, PMO chốt, Dev triển khai. Trong lúc Dev chạy, gõ "dùng lại hàm format tiền có sẵn": SA bổ sung plan.md, thẻ diff hiện, Dev nhận phần bổ sung.
- [ ] Gõ "hoàn tiền tối đa 50%": Dev dừng trong 60 giây, code giữ nguyên chưa commit (không có commit mới), ticket qua Phân tích → "Chờ PMO chốt · chốt lại"; plan.md có "Ảnh hưởng tới code đang làm"; chốt → Triển khai, Dev làm tiếp từ code đó.
- [ ] Ghi token vào/ra của từng phiên tự kích hoạt (history.md, hộp token "Đồng bộ tự động") để tính trung bình một lần đồng bộ.
- [ ] Bấm Hoàn tác trên thẻ cập nhật; bấm "Tạm dừng đồng bộ", để Dev ghi một đề xuất, bật lại: sự kiện chạy.
- [ ] Folder dữ liệu thật có ticket `in_dev`/`sa_verify`: khởi động DevMap, trạng thái hiện đúng, history.md có dòng migration.

## Luồng vận hành ticket mới (CR-04, `docs/CR-luong-van-hanh-ticket.md`)

Bước 1: máy trạng thái, mức rủi ro, bất biến, migration. Agent giả, git thật của `samples/shop`.

| Test | AC |
| --- | --- |
| `TaskServiceTest.lightSkipsSolutionGateButNotResultGate` | AC-51: LIGHT `analysis → ready`, vẫn dừng ở `wait_confirm`, chỉ PMO đưa sang Done; STANDARD xin `ready` bị từ chối |
| `TaskServiceTest.lightWithMidChangeMustBeApprovedAgain` | AC-52: LIGHT đổi AC giữa chừng → `wait_approval` "chốt lại · v2", chốt → `implement` |
| `TaskServiceTest.hardRuleRaisesRiskLevel`, `TaskServiceTest.riskFloor` | AC-53, FR-103, bất biến 7 |
| `TaskServiceTest.rejectionNeedsFeedbackAndIsRouted`, `AgentServiceTest.reanalysisBeforeApprovalStartsSa` | AC-54: góp ý bắt buộc, lỗi code → `implement`, hiểu sai → `analysis`, "Đổi" |
| `TaskServiceTest.everyPairOutsideTheTableIsRefused`, `RoomFlowTest.loopStopsAfterTwoRoundsAndHourlyCapPauses` | AC-55, FR-130 (1), (6): mọi cặp ngoài bảng, mọi vai, có dòng log; SA ↔ Dev nhiều vòng không đổi `status` |
| `TaskServiceTest.pauseAndResume`, `RoomFlowTest.pauseWhileImplementingKeepsWipAndResumePullsBase` | AC-62 (commit WIP khi tạm dừng, D-100), bất biến 3 |
| `RoomFlowTest.finishMakesDoneThenSaReviewsCodeAndDocs` | D-100: PMO "Kết thúc task" → Done, SA rà code và cập nhật tài liệu |
| `TaskServiceTest.pmoCancelsAndRestores`, `RoomFlowTest.cancelThenRestoreKeepsEverything` | AC-63 |
| `TaskServiceTest.raisingLightBeforeApprovalGoesToTheGate`, `RoomFlowTest.raisingLightWhileImplementingStopsDevAndAsksApproval` | AC-64 |
| `RoomFlowTest.pmoEditWhileWaitingForApprovalVerifiesAgain` | AC-65 |
| `TaskServiceTest.sixDisplayStates` | FR-99 |
| `TaskServiceTest.oldStatusesMigrate` | CR-04 §12: `task.md.bak`, `risk_level`, `approval_round` của task đã chốt, chạy lại không đổi |
| `RoomFlowTest.selfFixFailsThreeTimesThenNeedsPmo` | AC-56, FR-107 |
| `RoomFlowTest.agentErrorRetriesTwiceThenBlocks` | AC-57, FR-110 |
| `RoomFlowTest.envDownSkipStepIsRecordedInVerify` | AC-58 |
| `RoomFlowTest.twoTicketsOnTheSameFileWaitForThePmo`, `RoomFlowTest.caseB3ReopensTheOtherTicketAndFlagsOverlap` | AC-59 |
| `RoomFlowTest.baseMovedAtApprovalVerifiesAgain` | AC-60 |
| `RoomFlowTest.partialPushKeepsWaitingAndRetriesOnlyTheRest` | AC-61 |
| `TaskServiceTest.blockingFlagsAndDependsOn` | FR-108: lý do + thời điểm, che bí mật, chỉ PMO/DevMap gỡ, `depends_on` tự gỡ |
| `RoomFlowTest.devWritesCodeAndTestsTogether` | D-88: ticket STANDARD, Dev viết code ngay (không bị chặn chờ test trước), `run_test_first` không còn |
| `RoomFlowTest.verifyNeedsEvidenceForEveryAc` | AC-67, FR-112, FR-113 (phiên kiểm chứng không thấy summary.md) |
| `RoomFlowTest.deepMutationBelowThresholdGoesBackToDev` | AC-68, model riêng cho kiểm chứng DEEP, mục "Kịch bản xuyên service" |
| `RoomFlowTest.bugAfterDeployOwesALessonThatLaterTasksSee`, `AgentServiceTest.doneDropsSessionContextAndReopenRebuildsFromDocs` | AC-69, FR-114 |
| `RoomFlowTest.contractDiffIsEvidence` | Mục 9: so contract OpenAPI trước–sau |
| `src/test/js/flow.test.js` (npm test) | AC-70 nhóm "Cần bạn" trên cùng, sắp theo thời gian chờ; AC-71 nút thanh hành động đúng bảng 10.7; FR-122 bước, mức Nhẹ bỏ qua, số vòng; "AC đạt" |
| `TaskServiceTest.detailCountsRoundsForTheProgressBar` | FR-122 `rounds`, `since`; FR-100 `blocking` |
| `NotificationTest.newBlockingFlagsRaiseANotice` | FR-128: cờ chặn mới bật popup một lần, đúng nhóm tắt tiếng; cờ còn nguyên không bật lại |
| `TrayServiceTest.onlyTheBlockingFlagPopsUpNotTheRetries` | FR-128: ghi chú tự thử lại không bật popup; `agent_error` sau khi hết lượt bật popup, icon đỏ |
| `TrayServiceTest.theTicketOpenInAVisibleTabStaysQuiet` | 10.8: không bật popup khi PMO đang xem đúng room |
| `TaskServiceTest.qualityCountsFromHistory` | FR-115 |

**K-13 (Claude Code thật trên `samples/shop`)** — chưa chạy

- [ ] Ticket MAINT sửa chữ ở order-service: SA gọi `set_risk LIGHT`, ticket đi thẳng Sẵn sàng, không có bước chốt.
- [ ] Ticket có plan nhắc file `db/migration/…sql`: SA đề xuất LIGHT, history.md ghi "không hạ xuống LIGHT".
- [ ] Chờ duyệt kết quả, bấm "Không đồng ý" với "bấm hoàn tiền lỗi 500": Dev tự chạy với góp ý; bấm "Đổi" → Dev dừng, SA chạy.
- [ ] Đang triển khai bấm Tạm dừng: không có commit mới, code vẫn chưa commit; merge một commit vào nhánh `test`; Tiếp tục: Dev chạy trên code đã pull, code chưa commit vẫn còn.
- [x] Folder dữ liệu cũ (trước CR-04): khởi động DevMap, mỗi ticket có `task.md.bak`, `risk_level`, dòng "Migration luồng CR-04" (16/11/2026, `D:/san-23325/data-devmap`, 15 ticket; FEAT-006 và các ticket Done được sửa thêm `approval_round: 1`).
- [ ] Tắt Docker rồi để Dev chạy gate có test Testcontainers: cờ "Môi trường test không chạy", bấm "Bỏ qua bước này", verify.md có mục "Bước đã bỏ qua".
- [ ] Ngắt mạng lúc agent đang chạy: hai lần tự thử lại (1 và 5 phút) rồi mới có thẻ "Agent lỗi".
- [ ] Ticket STANDARD/DEEP thật: Dev viết code + test trong một phiên, gate pass rồi `set_status verify`; verify.md mỗi AC có link evidence/.
- [x] Giao diện trên dữ liệu thử 8 ticket (Chrome headless, 2026-11-16): nhóm Cần bạn (3) trên cùng theo thời gian chờ, thẻ chốt/duyệt ghim, push một phần hiện ✓/✗ và "Thử lại repo lỗi", "Triển khai ×2", Done chỉ có "Báo bug · Bổ sung logic", dải mất kết nối.
- [ ] Thông báo 10.8 trên Windows thật: toast có âm báo khi có thẻ chốt/duyệt/chặn mới; không có toast khi đang mở đúng room đó; không có toast khi agent tự thử lại.
- [ ] AC-72 với PMO thật: từ trang chủ tới chốt một giải pháp ≤ 3 cú bấm, tới đồng ý push ≤ 3 cú bấm.
- [ ] Ticket DEEP trên dự án Java có PIT: `room.mutation_command: mvn -q org.pitest:pitest-maven:mutationCoverage`, điểm thấp thì về Dev.
- [ ] Ticket hai repo, một repo chưa có quyền push: "Đồng ý push" báo lỗi repo đó, ticket vẫn chờ duyệt; cấp quyền rồi bấm lại chỉ push repo còn lại.


## Plugin cho agent (D-89)
Tự động: `AgentPluginsTest` (bước chỉ dùng plugin được cấp, system prompt chỉ chứa plugin được cấp, tên sai bị từ chối), `JavaLspTest` (client LSP với server giả: khung Content-Length, trả lời theo id, trả lời `workspace/configuration`, chờ `ServiceReady`, diagnostics; định dạng vị trí trong/ngoài repo).

Thủ công:
- [ ] Cài jdtls (Java 21+) vào PATH, `devmap doctor` báo `[OK] jdtls …`; không có jdtls thì `[WARN]`.
- [x] JDT.LS thật (2026-11-26, jdtls 1.60.0 trên Java 21, Windows, bản sao `samples/shop/order-service`): `java_definition PaymentClient` (OrderService:18) → `PaymentClient.java:10` sau 23 giây (khởi động + nạp project); `java_references` → 3 chỗ ở OrderService (import, field, constructor); `java_diagnostics` sạch → "không có lỗi biên dịch", thêm `int broken = "text";` → `LỖI …OrderService.java:25: Type mismatch`. Bản snapshot jdtls mới nhất cần Java 25, không chạy trên Java 21.
- [ ] Ticket Java ở order-service, Dev triển khai: log phiên có `java_diagnostics` sau khi sửa file, `java_references PaymentClient` trả các dòng ở OrderService; lần đầu chờ JDT.LS nạp project ≤ 3 phút.
- [ ] `-Ddevmap.agent.plugins.dev=engineering,senior-partner`: log phiên Dev không có mục `Plugin \`code-review\``, công cụ `java_*` không có trong danh sách tools, gọi thẳng bị từ chối.
- [ ] SA kiểm chứng: verify.md liệt kê lỗi theo `repo:file:dòng` kèm lý do, không có nitpick; không lỗi thì có câu "Không có lỗi tín hiệu cao".


## Tuỳ chọn khi tạo ticket, hàng đợi không dừng (D-90)
Tự động: `TaskServiceTest.createOptionsAreKept` (branch thẳng nhánh nền, mức PMO đặt giữ trước SA và luật cứng, PMO tự test bỏ `integration_test`, ghi history), `AgentServiceTest.readyTicketStartsDevUnlessPmoStartsByHand` (vào Sẵn sàng thì Dev tự chạy, ticket bỏ tick thì chờ; prompt Dev có yêu cầu `api-tests.md`), `AgentServiceTest.queueRunsMaintTicketsInPmoOrder` (hàng đợi PMO bấm vẫn lấy ticket bỏ tick tự chạy).

Thủ công:
- [ ] Tạo ticket với "PMO tự test" + "Bộ test API curl": verify.md có "Hướng dẫn PMO tự test"; `api-tests.md` có lệnh curl theo AC, không có token thật; Postman Import → Raw text nhận được.
- [ ] Tạo ticket "Code thẳng trên nhánh nền": cột phải hiện đã chọn đẩy thẳng, triển khai không tạo branch ticket.
- [ ] Hai ticket Sẵn sàng, ticket đầu có repo còn file chưa commit: ticket đầu được bỏ qua, ticket sau vẫn được Dev triển khai.

## Code trên nhánh hiện tại, một commit khi PMO chốt (D-91)

| Test | Kiểm |
| --- | --- |
| `TicketGitServiceTest.ticketFromWorktreeToConfirmedPush` | Dev gọi `commit` bị từ chối; gate đạt trên code chưa commit (HEAD không đổi); sửa file sau gate → không sang Kiểm chứng được; Done không được khi chưa push; Xác nhận push tạo đúng một commit `NYX-7: Hoàn tiền` (có cả pom.xml PMO đã duyệt) rồi push |
| `TicketGitServiceTest.directModePushesToTheBaseBranch` | "Không tạo branch" trên repo đang ở `main`: một commit, push vào `main` |
| `TicketGitServiceTest.directModeCodesOnTheCheckedOutBranch` | Repo đang ở `hotfix/local`: DevMap không checkout, lần pull sau giữ code chưa commit (stash rồi áp lại, không sót stash), push một commit vào `hotfix/local` |
| `TicketGitServiceTest.pushOnlyTheVerifiedCommit` | Code đổi sau gate (commit tay) → không push |
| `AgentServiceTest.queueRunsMaintTicketsInPmoOrder` | Hai ticket một repo: ticket chờ push được cất code (`refs/devmap/parked`), cả hai vẫn "gate đạt", không ticket nào có commit |
| `RoomFlowTest.devThatDoesNotStopIsCancelledAndItsWorkCommitted`, `pauseWhileImplementingKeepsWipAndResumePullsBase`, `cancelThenRestoreKeepsEverything`, `caseA2StopsDevCommitsWipAndReapproves` | Dừng an toàn / tạm dừng / huỷ / thay đổi giữa chừng: không commit, code giữ nguyên qua lần pull nhánh nền |

Kiểm tay:
- [ ] Ticket A chờ push (code chưa commit), ticket B cùng repo bắt đầu triển khai: `git stash list` trống, `git for-each-ref refs/devmap/parked` có nhánh của A; Xác nhận push A → `git log -1 <branch A>` là commit của A, ref parked biến mất, repo vẫn ở nhánh B.

## Trang đọc tài liệu của ticket

| Test | Kiểm |
| --- | --- |
| `WebTest` (đăng nhập) | `/<dự án>/docs/<ticket>` chuyển tới `docs.html` khi có cookie, 401 khi không |
| `src/test/js/docstats.test.js` | Số hoạt động và token theo vai trò, lần agent lỗi, thời gian ở từng trạng thái từ history.md; đếm bước đạt/không đạt trong tests.md |

Kiểm tay:
- [ ] Bấm tab "Tài liệu ↗" trong room: chỉ mở trang đọc ở tab mới (mục Tổng quan), room vẫn ở tab đang xem, không hiện danh sách tài liệu. Nav trái có 4 mục gộp: Tổng quan (Yêu cầu ở đầu, số liệu, Tóm tắt, Spec, code + "Hàm đã sửa"), Phân tích, Kế hoạch & kiểm chứng (plan.md rồi verify.md), Nhật ký & thay đổi (history.md rồi changes.md); sau đó các tài liệu khác (tests, evidence…) theo tên. Bấm một mục: bên phải hiện mọi tài liệu của mục, mục lục (tên tài liệu và h1–h3) mở dưới tên trong nav; bấm mục lục thì cuộn tới. Link "Xem verify.md" trên thẻ quyết định mở mục Kế hoạch & kiểm chứng, cuộn tới verify.md. Sửa plan.md ở đầu tài liệu trong trang đọc, lưu xong so sánh v1 ↔ v2 ra diff. Nút Back/Forward chuyển giữa các mục đã xem. Hàm đã sửa: kiểm tự động `src/test/js/docstats.test.js`.
- [ ] Ticket đã có Dev: thẻ commit/file khớp tab Code; AC có bằng chứng khớp thẻ ở cột phải.
- [ ] Trang đọc đang mở, agent trả lời xong hoặc PMO sửa plan.md ở trang đọc khác: trang đọc tự hiện nội dung mới trong khoảng 1 giây, giữ vị trí cuộn và tài liệu đang chọn ở nav; tắt `devmap` → hiện "Mất kết nối", bật lại → tự tải lại. Đang mở ô sửa thì không tự tải lại, hủy hoặc lưu xong mới tải.
- [ ] Đổi ngôn ngữ sang English, nhãn đổi theo; "In / PDF" ẩn thanh trên.

## PROMPT_OPTIMIZE bước 1: đo token (FR-131 → FR-133, AC-73)

| Test | Kiểm |
| --- | --- |
| `TokenLogTest.estimateCountsVietnameseHeavierThanAscii` | Cách ước tính token |
| `TokenLogTest.reportGroupsAndRanks` | Tổng theo ticket, bước, vai, model; top thành phần; tỷ lệ trúng cache; quy theo giá; lọc `--ticket`, `--since` |
| `AgentServiceTest.threeQuestionsAreThreeFreshSessions` | Mỗi lần gọi một dòng `tokens.jsonl` có ticket, vai, bước, thành phần (system, tài liệu, nhiệm vụ, câu PMO, kết quả công cụ); không chứa nội dung hay bí mật |
| `ClaudeCodeProviderTest.parsesStreamJson` | Đọc `num_turns` và model từ dòng `result` |
| `TaskServiceTest.pmoForcesStatusWithReason` | D-92: PMO đổi tay sang trạng thái bất kỳ (Huỷ → Phân tích, Phân tích → Done, vào Tạm dừng rồi Tiếp tục đúng chỗ) |

Kiểm tay:
- [ ] Hỏi SA một câu trên dự án thật: `devmap tokens report <dự án> --ticket <mã>` có một lần gọi, model đúng, số lượt > 0; trang Cấu hình → mục Token hiện cùng số.
- [ ] AC-73 (phần baseline): chạy 5 ticket mẫu theo TOKEN_BASELINE.md mục 4, điền bảng.

## PROMPT_OPTIMIZE bước 2: định dạng tài liệu, index, lint, migration (FR-134 → FR-143, AC-78, AC-79)

| Test | Kiểm |
| --- | --- |
| `DocLintTest.frontMatterIsCanonicalAndIdempotent` | FR-134: front matter chuẩn, ghi lại không đổi; history.md, file trống không bị thêm |
| `DocLintTest.sectionsAndObjectsParse` | Tách mục theo `{#mã}` hoặc theo tên; đối tượng chỉ tính ở file gốc; mục index.json có hash, token, tóm tắt một dòng (FR-141) |
| `DocLintTest.cleanDocumentsPass` | Tài liệu đúng định dạng: lint không có gì |
| `DocLintTest.catchesWhatAc78Lists` | **AC-78**: thiếu mục, mã được nhắc mà không tồn tại, nội dung trùng giữa analysis.md và plan.md, vượt giới hạn độ dài |
| `DocLintTest.catchesOrderDuplicatesOutsideHomeSecretsAndOldFormat` | Sai thứ tự, mã trùng, định nghĩa ngoài file gốc, bí mật chưa che, file cũ chỉ một cảnh báo FORMAT |
| `DocLintTest.limitsComeFromConfig` | `docs.limits` thay giới hạn mặc định |
| `AgentServiceTest.migrationConvertsBacksUpAndLints` | **AC-79**: model rẻ, không có MCP; bản sao lưu `backup/format1/`; kết quả sai định dạng thì giữ bản cũ và báo cần PMO xem lại; chạy lại không gọi model; lint không còn lỗi |
| `AgentServiceTest.threeQuestionsAreThreeFreshSessions` | `write_ticket_doc` trả kết quả lint; prompt agent không có front matter |

Kiểm tay:
- [ ] `devmap docs lint <dự án>` trên dự án có ticket cũ: mỗi tài liệu cũ chỉ một cảnh báo FORMAT. `devmap docs migrate <dự án>` chuyển xong; chạy lại lint thì không còn lỗi; ticket bị báo "CẦN PMO XEM LẠI" có lý do.
- [ ] Mở tab Tài liệu của ticket đã chuyển: không thấy `---`/`format: 2` hay `{#mã}`; nội dung đủ như bản cũ (so với `backup/format1/`).

## PROMPT_OPTIMIZE bước 3: bộ dựng ngữ cảnh (FR-144 → FR-147, AC-76, AC-77)

| Test | Kiểm |
| --- | --- |
| `AgentServiceTest.contextFollowsTheStepTableAndTheBudget` | FR-144: bước `sa.answer` nạp summary.md và đúng mục/mã câu hỏi nhắc tới, không nạp nguyên tài liệu. FR-145: `doc_index`, `doc_get`, token ghi ở `tool:doc_get`. FR-147: không gửi lại thứ đã có. **AC-77**: prompt không có history.md; `get_ticket_docs` từ chối history.md. **AC-76**: ngân sách hẹp thì bỏ cả mục, prompt và nhật ký token ghi tên mục bỏ, prompt không vượt ngân sách. Ghi một mục bằng `section` |
| `DocLintTest.replaceSectionKeepsTheRest` | Ghi một mục giữ nguyên các mục khác; mục chưa có được chèn đúng thứ tự |
| `AgentServiceTest.saVerificationCatchesScopeCreepAndChangedSignature` | Tài liệu bố cục cũ vẫn được nạp nguyên file |
| `AgentServiceTest.verificationSkippedWhileSaWasBusyStartsAfterThatSession` | Dev bàn giao lúc SA bận: phiên SA kết thúc thì SA kiểm chứng |

Kiểm tay:
- [ ] `devmap prompt <dự án> <ticket>` ở từng trạng thái: phần "Mục chưa nạp" liệt kê đúng các mục không nạp; không có `history.md`.
- [ ] Lấy `logs/tokens.jsonl` của 5 ticket mẫu chạy lại: không dòng nào có `budget:over`; dòng có `dropped:` thì prompt trong nhật ký phiên có "Bỏ vì vượt ngân sách".

## PROMPT_OPTIMIZE bước 4: cache, kết quả công cụ, đầu ra, model (FR-148 → FR-153, AC-75, AC-80)

| Test | Kiểm |
| --- | --- |
| `ToolOutputTest.twoHundredLinesWithTwoFailuresGiveOnlyTheTwoFailures` | **AC-80**: log 200 dòng có 2 test fail → bản rút gọn chỉ có dòng tổng và 2 test fail (10 dòng stack đầu), không có log khác |
| `ToolOutputTest.otherOutputKeepsHeadAndTail` | Log khác: 100 dòng đầu, 100 dòng cuối, "đã lược N dòng" |
| `AgentServiceTest.staticPromptLessonsAndModelRouting` | FR-148: hai ticket cùng một system prompt. FR-149: thêm bài học → nhật ký ghi `static-changed:system:lessons`, lần sau không ghi. FR-150: bài học trùng không thêm; quá giới hạn thì bài cũ chỉ vào prompt khi thẻ khớp yêu cầu. FR-153: phiên DEV_PROPOSAL chạy `sonnet`, phân tích chạy model mặc định |

Kiểm tay:
- [ ] Chạy gate có test fail ở repo mẫu: tests.md và câu trả lời của `run_quality_gate` chỉ có test fail; file `evidence/…-gate.md` có log đầy đủ (AC-80).
- [ ] Báo cáo token (`devmap tokens report shop`) sau khi chạy lại 5 ticket mẫu: tỷ lệ trúng cache từ lần gọi thứ hai trong dự án ≥ 70% (AC-75); có dòng theo model `sonnet`.

## Tích hợp Jira (PROMPT_JIRA: FR-161 → FR-186, AC-83 → AC-98)

Jira giả lập bằng `FakeJira` (HttpServer trong test), trả lời theo đặc tả REST v3 (Cloud) và v2 (Server/DC). Token giả, lưu bằng một kho khóa trong bộ nhớ.

| Test | Kiểm |
| --- | --- |
| `JiraPushServiceTest.offMeansNothingAndCardsNeverCallJira` | **AC-83**: tích hợp tắt → không thẻ, không request. **AC-97**: đọc thẻ và gợi ý trạng thái không gọi Jira |
| `JiraPushServiceTest.configChecksAndKeepsTheTokenOffDisk` | **AC-84**: kiểm tra kết nối đúng/sai; trường bắt buộc chưa ánh xạ chặn lưu; token không có trong `config.yml`, folder dữ liệu, `~/.devmap` |
| `JiraPushServiceTest.detectsServer` | FR-162: tự nhận Server/DC qua `serverInfo` |
| `JiraPushServiceTest.newMachineWithoutToken` | **AC-85**: `config.yml` từ máy khác, không token → "Chưa có token trên máy này", không đẩy được |
| `JiraDraftBuilderTest.oneItemIsOneIssue` | **AC-86**: LIGHT, một `T-n` → một issue, không Sub-task |
| `JiraDraftBuilderTest.splitsIntoSubtasks`, `descriptionInAdfAndWiki` | **AC-87** (bản nháp): cha + 5 Sub-task, Component, label, AC từng mục; ADF (Cloud) / wiki (Server) |
| `JiraPushServiceTest.cloudPushSplitsLinksAndWritesKeysBack` | **AC-87 / AC-90**: Cloud: Story + 5 Sub-task (hàng loạt) + liên kết *blocks*; key ghi vào task.md, cột Jira của plan.md, jira.json; branch đổi theo key; commit có `Refs:` |
| `JiraDraftBuilderTest.largeTicketGetsAnEpic`, `JiraPushServiceTest.serverEpicUsesEpicLinkAndWiki`, `cloudEpicUsesParent` | **AC-88**: vượt ngưỡng → Epic → Story theo nhóm → Sub-task; Server dùng Epic Link + Epic Name, Cloud dùng `parent` |
| `JiraPushServiceTest.pmoEditsTheTreeOrSkips` | **AC-89**: gộp, đổi tên, bỏ → Jira nhận đúng cây đã sửa; Bỏ qua không gửi gì; menu ⋯ dựng lại thẻ |
| `JiraPushServiceTest.retrySendsOnlyWhatIsMissing`, `findsIssuesByLabelBeforeCreating` | **AC-91**: lỗi sau 3/5 Sub-task → Thử lại chỉ tạo 2; đẩy lại không tạo trùng; mất `jira.json` vẫn tìm thấy issue theo label |
| `JiraPushServiceTest.waitsOnRateLimitAndQueuesWhenOffline` | **AC-92**: 429 chờ `Retry-After`; mất mạng → hàng đợi, có mạng thì gửi |
| `JiraPushServiceTest.updateCardAfterThePlanChanged` | **AC-93**: thêm/sửa/bỏ một `T-n` → 3 mục cập nhật; mục bỏ chỉ được comment |
| `JiraPushServiceTest.neverOverwritesAnIssueEditedOnJira` | **AC-94**: issue bị sửa trên Jira không bị ghi đè; Giữ bản Jira / Dùng bản DevMap / Bỏ qua |
| `JiraPushServiceTest.noForbiddenOperationExists`, `noForbiddenRequest` (sau mọi test) | **AC-95**: không có hàm và không có request chuyển trạng thái hay xoá; agent không có công cụ Jira |
| `JiraDraftBuilderTest.draftHasNoSecretsCodeOrPaths`, `JiraPushServiceTest.requestsCarryNoSecrets` | **AC-96**: token giả, đường dẫn máy, khối code không có trong bản nháp và request |
| `JiraDraftBuilderTest.weekLabel`, `JiraPushServiceTest.weekLabelsOnPushAndUpdate` | **AC-98**: tuần ISO (`{w}`, `{ww}`, `{yyyy}`, ranh giới năm), định dạng có khoảng trắng bị từ chối; `parent_only`; cập nhật tuần sau giữ/thêm nhãn, không xoá |
| `JiraDraftBuilderTest.readsTheWorkItemTable`, `lintWarnsAboutLooseWorkItems` | FR-173: đọc bảng `T-n`, ghi cột Jira; lint cảnh báo thiếu phụ thuộc, ước lượng, repo, AC, việc quá lớn |
| `JiraPushServiceTest.prLinkOnlyWhenTurnedOn`, `aiTitlesAreAskedOnce` | FR-184: remote link chỉ khi bật; FR-167: tiêu đề AI gọi một lần, giữ lại |

Kiểm tay với Jira thật (PMO, dùng project thử, không dùng project thật đang chạy):
- [ ] Cloud: nhập URL, email, API token → Kiểm tra kết nối hiện đúng tài khoản; token sai báo lỗi dễ hiểu.
- [ ] Server/DC (nếu công ty dùng): PAT, loại tự nhận Server/DC.
- [ ] Mở Trình quản lý thông tin xác thực của Windows: có mục `git:https://jira.<dự án>.devmap.invalid`; `config.yml` không có token, email.
- [ ] Tải danh sách project, Làm mới metadata: loại issue và component đúng như trên Jira. **Trường bắt buộc của công ty** hiện ra và chặn lưu khi chưa chọn giá trị.
- [ ] Đẩy thử → mở link, issue "[DevMap] Issue thử" chỉ có nhãn đã cấu hình (nhãn tuần). **Tự xoá issue này trên Jira.**
- [ ] Ticket 1 repo, 1 `T-n` → đẩy → một issue; chip key ở danh sách, đầu room; mở được issue.
- [ ] Ticket 2 repo, ≥ 4 `T-n` → issue cha + Sub-task; trên Jira kiểm Component, label, nhãn tuần, **chiều liên kết "blocks / is blocked by"** đúng: `T-1` blocks `T-2`.
- [ ] Ticket vượt ngưỡng Epic: Epic → Story → Sub-task. Server/DC: **Epic Link** trỏ đúng Epic, Epic Name có giá trị. Cloud: Story nằm dưới Epic.
- [ ] Mô tả hiển thị đúng định dạng (tiêu đề, bảng AC); không có code, đường dẫn máy.
- [ ] Sửa issue trên Jira, đổi plan, duyệt lại → thẻ Cập nhật Jira hiện so sánh hai bản, không ghi đè khi chưa chọn.
- [ ] Bỏ một `T-n` → issue cũ chỉ có comment "Không còn trong phạm vi", **không bị xoá, không đổi trạng thái**.
- [ ] Rút mạng khi đẩy → thẻ "Có thay đổi chưa gửi Jira"; cắm lại → trong ~1 phút tự gửi.
- [ ] **Workflow**: DevMap không chuyển trạng thái; gợi ý "Jira nên là" khớp tên trạng thái trong workflow của công ty (sửa bảng trong Cấu hình nếu khác).
- [ ] Bật link PR, xác nhận push: issue cha có link branch.
- [ ] Tắt tích hợp: không còn thẻ, chip, gợi ý, menu Jira.
- [ ] Tạo ticket chọn project Jira khác project cấu hình → issue tạo trong project đã chọn (FR-187, test `ticketProjectOverridesTheConfiguredOne`).
- [ ] Tạo ticket có mã cha (issue có sẵn) → mỗi `T-n` là Sub-task dưới issue cha, issue cha không bị sửa; branch giữ mã ticket (FR-188, test `parentIssueTakesEveryItemAsSubtask`).
- [ ] Mã cha là Sub-task hoặc không tồn tại → thẻ báo lỗi, không tạo gì (test `badParentIsRefused`).
- [ ] Tạo ticket bỏ chọn "Tạo task Jira" (mặc định chọn) → SA xong không hiện thẻ Đẩy lên Jira, room ghi chú lý do; menu ⋯ → Đẩy lên Jira hiện lại thẻ (test `untickedAtCreationStartsSkipped`).

## Chế độ ra ngoài qua Telegram (PROMPT_TELEGRAM: FR-187 → FR-222, AC-99 → AC-113)

Tự động: `TelegramFlowTest` (17 test) chạy với Telegram Bot API giả lập (`FakeTelegram`, server HTTP trong JDK) và các service thật của
ticket, room, agent (agent kịch bản, không gọi LLM). Bảng AC → test ở `docs/CHANGE-TELEGRAM.md` mục 5.

Kiểm thủ công với **bot thật** (tạo bot riêng để test với @BotFather, Telegram trên điện thoại):

- [ ] **K-T1 (AC-99)** Dán token sai → báo "Bot token sai…". Token đúng → "Đã lưu". Lấy chat ID: gửi "hi" cho bot → hiện đúng chat ID và
      @username. Gửi thử → nhận tin có tên máy. Mở `~/.devmap/telegram.yml`, `~/.devmap/logs/*`: không có token, không có PIN.
- [ ] **K-T2 (AC-100)** Chế độ tắt: tạo câu hỏi/cổng chốt ở một ticket → điện thoại không nhận gì. Gửi "hi" → một dòng "đang tắt…".
- [ ] **K-T3 (AC-101)** Bấm Ra ngoài: popup có mã, tin trên điện thoại không có mã. Nhập sai 3 lần → popup báo, về tắt. Làm lại, nhập đúng →
      popup "Đã kết nối Telegram", tin mã biến mất khỏi chat, việc đang chờ được gửi. Để quá 5 phút → huỷ.
- [ ] **K-T4 (AC-102)** `/away <PIN>` → bật, tin PIN biến mất, máy có dải "được bật từ Telegram lúc …". Sai 5 lần → khoá 30 phút, máy có
      cảnh báo. Tắt công tắc PIN, chế độ tắt: `/away` không có phản hồi.
- [ ] **K-T5 (AC-103)** Tắt DevMap, gửi `/away <PIN>`, bật lại DevMap → không bật chế độ.
- [ ] **K-T6 (AC-104)** Đang bật, chỉ mở và cuộn trang ticket → vẫn bật. Gửi một tin trong room trên máy → tắt; tin còn nút trên điện thoại
      đổi thành "Đã chuyển về máy tính"; đúng một dòng "Đã tắt chế độ ra ngoài vì bạn thao tác trên máy."; không có bản tóm tắt.
      Chạy `devmap task new …` trong terminal khi đang bật → tắt.
- [ ] **K-T7 (AC-105)** Trả lời một câu hỏi bằng nút và "Không chốt" kèm góp ý từ điện thoại → trên máy: room hiện như tin của PMO, không
      có chữ Telegram; trạng thái và phiên SA giống thao tác trên máy; `history.md` có `source: telegram`. Mở sẵn 3 tab DevMap (trang chủ,
      trang dự án, trang ticket) rồi bấm "✅ Chốt" trên điện thoại → cả 3 tab tự đổi sang Sẵn sàng/Triển khai, không cần F5.
- [ ] **K-T8 (AC-106)** Reply vào tin của ticket A → vào room A. `/ask <mã B> …` → vào room B. `/task` → chọn dự án, ticket, Hỏi SA.
- [ ] **K-T9 (AC-107)** Ticket có câu hỏi 9 phương án (hoặc dự án nhiều ticket ở `/task`) → 2 trang có ‹ ›. Chọn → tin đổi, nút biến mất,
      không quay vòng chờ. Form Không chốt: góp ý ngắn bị từ chối, có bước xem lại; để 30 phút → tự huỷ.
- [ ] **K-T10 (AC-108)** Chốt trên máy trước rồi bấm nút Chốt trên điện thoại (bật lại chế độ bằng `/away`) → "Đã thay đổi, xem lại",
      không đổi gì. Khi chế độ vẫn bật (chốt bằng `devmap` không qua trình duyệt, hoặc agent chuyển trạng thái), trong vòng vài giây tin
      chốt cũ trên điện thoại tự đổi thành "Đã được xử lý" và mất nút.
- [ ] **K-T11 (AC-109)** Ticket ở Phân tích, dừng agent (tắt mạng hoặc kill tiến trình claude) → sau ngưỡng có tin "Task đứng" với chẩn đoán;
      "Chạy tiếp" → agent chạy lại; "Bỏ qua 1 giờ" → không báo lại trong 1 giờ.
- [ ] **K-T12 (AC-110)** Ticket chờ duyệt kết quả: không có nút push; "Duyệt khi tôi quay lại" → mở ticket trên máy thấy dòng nhắc trên thẻ duyệt.
      Bật "Cho phép push từ Telegram" → có nút push, sai PIN không push.
- [ ] **K-T13 (AC-111)** Câu hỏi của SA có token giả, đường dẫn `D:\…`, đoạn code → tin trên điện thoại đã che/lược.
- [ ] **K-T14 (AC-112)** Hai máy cùng bot, cùng dự án đồng bộ: máy chỉ xem không phản hồi `/away`, không gửi tin; tin luôn có tên máy.
- [ ] **K-T15 (AC-113)** 4 sự kiện cùng ticket trong 1 phút → 1 tin; đổi trạng thái vào bản tin 30 phút; đặt giờ yên lặng → tin không kêu.
- [ ] Khay (Windows): menu có "Ra ngoài (Telegram)…" / "Tắt chế độ ra ngoài"; khi bật, popup khay không hiện; tắt thì popup trở lại.
- [ ] Máy không ngủ khi chế độ bật (`powercfg /requests` thấy yêu cầu SYSTEM của powershell); tắt chế độ thì hết.

## D-106 Nút Bỏ qua gate
- [ ] Ticket `implement` có gate không đạt, Dev đã dừng → thẻ "Quality gate chưa đạt: <repo>". Bấm "Bỏ qua gate" → ticket sang SA kiểm chứng,
      thẻ, câu hỏi về gate và cờ đỏ của gate đều mất. Test tự động: `RoomFlowTest.waivingTheGateSettlesItsQuestionsAndFlags`, `flow.test.js`.

## D-107 Đọc file Excel
- [x] Test tự động: `ExcelTextTest` (xlsx, xls, ngày, công thức, sheet ẩn, che mật khẩu), `AgentServiceTest.referenceFolderIsReadOnlyAndMasked`.
- [ ] Để một file Excel yêu cầu thật vào thư mục tham khảo, hỏi SA "đọc file … và tóm tắt" → SA trả đúng nội dung các sheet.

## D-108 Branch theo mã Jira
- [x] Test tự động trong `TicketGitServiceTest`: branch chưa push được đổi tên, branch đã push thì tạo branch mới, code chưa commit đi theo.
- [ ] Ticket thật chưa có mã Jira, đã có branch → đẩy lên Jira → branch mang mã Jira ở mọi repo.

## Code gọn (SRS bổ sung: FR-223 → FR-252, AC-114 → AC-128, D-109 → D-111)
- [x] **AC-114** `GraphServiceTest.utilitiesMapFollowsGitDiff`
- [x] **AC-115** `CleanFlowTest` (nhắc `MoneyUtils.round` khi Dev viết `roundAmount`), `GraphServiceTest.utilitiesMapFollowsGitDiff`
- [x] **AC-116** `DocLintTest.workItemsNameWhatTheyReuseAndCreate`, `CleanGateTest.createdOutsideThePlanIsReported`, `CleanFlowTest`
- [x] **AC-117** `CleanGateTest.newMethodNobodyCallsIsBlockedButEntryPointsAreNot`
- [x] **AC-118** `CleanGateTest.complexityOfTouchedMethodsOnly`, `oldViolationsAreNeverReported`
- [x] **AC-119** `CleanGateTest.copiedLinesNameTheirOrigin`
- [x] **AC-120** `CleanGateTest.needlessAbstractionIsAWarning`; lý do cho qua: `CleanFlowTest`
- [x] **AC-121** `CleanGateTest.controllerCallingRepositoryIsBlockedOnNewLinesOnly` (luật của DevMap, không phải ArchUnit: D-109)
- [x] **AC-122** `CleanGateTest.oldViolationsAreNeverReported`
- [x] **AC-123** `CleanFlowTest.simplifyMakesTheDiffSmallerThenSaChecksItIsMinimal`
- [x] **AC-124** `CleanFlowTest.simplifyThatBreaksATestIsUndoneCompletely`; chặn file ngoài diff và chữ ký: test của AC-123
- [x] **AC-125** `CleanFlowTest.simplifyThatBreaksATestIsUndoneCompletely`
- [x] **AC-126** `CleanFlowTest.simplifyMakesTheDiffSmallerThenSaChecksItIsMinimal`, `TelegramFlowTest.verboseCodeFromTelegram`
- [x] **AC-127** `EditHookTest` (định dạng Java dựng sẵn, lệnh khai báo riêng). Chưa có test với Prettier, ESLint, ruff, gofmt thật.
- [ ] **AC-128** Phần thời gian: `CleanGateTest.bigDiffStaysFarUnderAMinute`. Phần token phải làm tay: chạy lại 5 ticket mẫu với agent thật, so
      `devmap tokens report` trước và sau, tổng tăng ≤ 15%.
- [ ] Một ticket thật của nyxhub hoặc lendbiz đi hết luồng; xem mục Tối thiểu trong `verify.md` có đúng và có chặn oan không.
- [x] Trên Chrome (dữ liệu mẫu): nút **Code rườm rà** mở form, mục **Chất lượng code** hiện đủ và lưu vào `config.yml`.
- [ ] Trên trình duyệt với ticket thật: gửi form Code rườm rà, xem phần độ gọn trong Báo cáo có số liệu.

## BRD tối ưu, giai đoạn 1 (D-113 → D-116)
- [x] SYNC-01 → 08, 17, 35, 47, 49: `ClosingFlowTest`, mỗi test mang mã case.
- [x] BR-26, BR-27: `PromptHeadingsTest`.
- [ ] Trên trình duyệt với ticket thật: hộp Kết thúc / Huỷ nêu đúng số câu hỏi, số file, gate, "chưa push".

## BRD tối ưu, GĐ2: một nguồn trạng thái
- [x] SYNC-09 → 16, 18 → 34, 45, 48: `StateFlowTest`; SYNC-25 (push thật hai repo): `RoomFlowTest.partialPushKeepsWaitingAndRetriesOnlyTheRest`.
- [x] SYNC-42, 43, 44, 46: `RestartTest` (dựng lại toàn bộ dịch vụ trên cùng thư mục, như sau khi bị tắt ngang).
- [x] SYNC-19, 39, 40, 41, 51: `store.test.js`; BR-17: `flow.test.js`.
- [x] SYNC-14, 52 trên Telegram: `TelegramFlowTest`. BR-03 qua HTTP: `WebTest`. CLI: `CliTest`.
- [x] INV-1 → INV-8: `TicketViews.violations` gọi trong các test trên và khi khởi động (`Recovery`).

## BRD tối ưu, GĐ3: màn hình ticket và brief.md
- [x] SYNC-50: `ticket.test.js` (vùng đang gõ không bị vẽ lại). Đã kiểm trên Edge với server tạm, dữ liệu mẫu: trang đổi trạng thái sau 235 ms,
      chữ, con trỏ, vùng chọn trong ô chat giữ nguyên.
- [x] BR-15 → BR-17, BR-19, BR-20: `ticket.test.js`, `flow.test.js`; trên Edge: một thẻ, một nút chính, "Có bản mới" khoá nút Chốt tới khi xem.
- [x] BR-21, BR-23, BR-24: `BriefTest`, `BriefFlowTest`; BR-22, BR-26: `PromptHeadingsTest`; BR-25: `BriefFlowTest`, `ticket.test.js`.
- [x] Ticket cũ dùng `analysis.md` đi tiếp được: `RoomFlowTest`, `StateFlowTest` chạy hết trên ticket có `analysis.md`; `BriefFlowTest`.
- [ ] Với agent thật: SA viết `brief.md` khoảng một trang, đúng 5 mục, đủ nhóm case; Dev ghi mã `AC-n` vào test.

## BRD tối ưu, GĐ4: môi trường
- [x] SYNC-36, 37, 38; BR-28 → BR-35: `EnvFlowTest`; phiên bản, biến, compose: `ProjectToolsTest`; dữ liệu gửi từ thẻ: `ticket.test.js`.
- [x] Chạy thật trên Windows (server tạm, dữ liệu mẫu, dự án đòi JDK 21, máy có JDK 17, không có Maven): một lần duyệt, tải từ nguồn chính thức,
      cờ tự gỡ, Dev tự chạy tiếp, `mvn -q test` đạt và class sinh ra là Java 21.
- [ ] Cài thật Node, Python; bật Docker compose; lưu biến vào kho khoá thật. Mới kiểm bằng giả lập.
- [ ] macOS, Linux.

## BRD tối ưu, GĐ5: mức xử lý
- [x] Mỗi mức đi trọn luồng: `LevelFlowTest` (Hỏi, Tài liệu, Quét, Sửa nhỏ, Sửa thường, Sửa rủi ro kèm mutation).
- [x] BR-36, BR-38, BR-39, BR-40, BR-41: `LevelFlowTest`; bảng dấu hiệu trong diff: `TaskServiceTest.riskFloor`; bước và nhãn trên màn hình: `ticket.test.js`.
- [ ] Với agent thật: SA chọn đúng mức cho yêu cầu mập mờ; câu trả lời của mức Hỏi dẫn đúng `file:dòng`.

## BRD tối ưu, GĐ6: quét, tài liệu, đề xuất
- [x] BR-42 → BR-45 trên dự án mẫu `samples/shop`: `ScanFlowTest` (quét, quét lại phần đổi, tạo tài liệu, "Làm" ra ticket code, xuất vào repo).
- [x] Trên trình duyệt (server tạm, dữ liệu mẫu, không agent): form ẩn lựa chọn code, tab Kết quả, đổi phiên bản, xuất vào repo, duyệt, trang Tài liệu và
      đề xuất, Bỏ, Làm.
- [ ] Với agent thật: chất lượng tài liệu và đề xuất, số module đọc được trong một phiên, token đã dùng.

## BRD tối ưu, bù phần thiếu (D-131)
- [x] SYNC-35 khi bỏ qua một bước: `RoomFlowTest.envDownSkipStepIsRecordedInVerify`, `ClosingFlowTest.skippedStepStaysUnchecked`.
- [x] BR-11 tắt giữa lúc tạm dừng, đổi trạng thái: `RestartTest`. INV-8: `RestartTest.anOldSummaryIsFound`, `TelegramFlowTest.everyChannelSaysTheSame`.
- [x] Mục 2 và Q1, số liệu theo mức: `ClosingFlowTest.qualityByLevel`.
- [ ] Trên trình duyệt: bảng theo mức trong Cấu hình → Chất lượng theo tháng.

## Báo nhầm "PMO tự sửa code" (D-132)
- [x] `RoomFlowTest.commitsDevMapMakesAreNotPmoEdits`; commit PMO thật vẫn báo: `pmoHandEditsAndBugsAfterDeployReachSa`, `pmoEditWhileWaitingForApprovalVerifiesAgain`.

## Một repo pull lỗi không chặn repo khác (D-133)
- [x] `TicketGitServiceTest.aRepoThatCannotBePulledDoesNotKeepTheOthersClosed`.

## BRD devmap tự phát triển, S1 (D-134 → D-138)
- [x] Điều kiện bắt đầu: `CleanGateTest.longStringOnOneLineDoesNotOverflow`, `LevelFlowTest.waivedGateGoesOnToThePmo`.
- [x] SELF-01, 02, 03, 04, 05, 06, 07, 09, 10, SD-04, SD-05, SD-29: `SelfFlowTest` (agent giả lập, dữ liệu tạm).
- [x] SELF-07, 08, 09, SD-15, SD-18, chọn test liên quan: `SelfRulesTest`. Nút báo lỗi, ticket bị chặn, tiến độ bộ kiểm: `self.test.js`.
- [ ] Với agent thật: sửa trọn một lỗi nhỏ của devmap, PMO build và khởi động lại bằng tay.
- [ ] SELF-05 với `mvn verify` thật của devmap trong bản clone khi jar thật đang chạy: mới kiểm bằng file jar bị khoá và lệnh giả.
- [ ] macOS, Linux.

## BRD devmap tự phát triển, S2 (D-139 → D-142)
- [x] SELF-14, 15, 16, 17, SD-22: `LauncherTest` (tiến trình thật, jar giả).
- [x] SELF-12, 13, 14 (mở lại ticket), 15, 18, SD-26, SD-28, mục 9.2, kho phiên bản: `SelfUpdateTest`.
- [x] SELF-11: `TrialServiceTest`. SELF-19: `self.test.js`.
- [x] Thử thật trên home tạm, cổng 7199, jar devmap thật (31/12/2026): cập nhật sang bản cố ý làm hỏng rồi tự về bản cũ; cập nhật sang bản tốt; bản đang chọn không
  mở được thì `rollback` mở lại được; tắt ngang lúc đang chuyển thì lần sau chạy bản cũ. Tab Phiên bản và nhãn BẢN THỬ xem trên Chrome.
- [x] `bin\devmap.cmd`, `bin/devmap`, `DevMap-rollback.cmd`, đoạn cài bộ khởi động của `setup.cmd`: chạy với hồ sơ người dùng giả.
- [ ] Bấm "Mở bản thử" và "Chuẩn bị bản mới" trên máy PMO (mở trình duyệt thật, chạy `mvn verify` thật).
- [ ] `setup.cmd` trọn vẹn, `DevMap.cmd` có biểu tượng khay, shortcut khởi động cùng máy sau khi có bộ khởi động.
- [ ] Bản thử với agent thật. Hai máy khác bản thật. macOS, Linux.

## BRD devmap tự phát triển, S3 (D-143, D-144)
- [x] SELF-20, 21, 22, 23, SD-11, SD-12, SD-13, SD-14: `SelfBrdTest` (agent giả lập, BRD mẫu).
- [x] SD-10 trên hai file BRD thật, ghi mục đã chốt, không cấp lại mã: `BrdTest`. Thứ tự và nút của từng dòng: `self.test.js`.
- [ ] "Nhờ AI xem" và ticket sửa BRD với agent thật.

## S4: test cho các mã còn thiếu (D-145)
- [x] BR-01, 03, 04, 05, 07 → 10, 12 → 14, 33, 37: `StateFlowTest`, `RestartTest`, `ClosingFlowTest`, `EnvFlowTest`, `TelegramFlowTest`, `WebTest`, `ticket.test.js`.
- [x] SD-01, 02, 03, 06, 07, 08, 16, 17, 30: `SelfFlowTest`, `SelfRulesTest`, `SelfBrdTest`. SD-19, 20, 21: `TrialServiceTest`. SD-23, 24, 25: `SelfUpdateTest`, `LauncherTest`.

## BR-01: một danh sách nút (D-146)
- [x] BR-01 `StateFlowTest.theButtonsOfEveryStatus` (danh sách ở từng trạng thái, lúc AI đang chạy), `flow.test.js` (thanh hành động, nút trên thẻ).
