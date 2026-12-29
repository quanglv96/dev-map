package com.devmap.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.SampleRepos;
import com.devmap.audit.AuditLog;
import com.devmap.config.ProjectConfig;
import com.devmap.config.ProjectRepository;
import com.devmap.config.ProjectService;
import com.devmap.config.ProjectService.RepoInput;
import com.devmap.config.ServiceDetector;
import com.devmap.config.WorkspaceRepository;
import com.devmap.git.GitService;
import com.devmap.secret.SecretMasker;
import com.devmap.ticket.TaskService.Actor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TaskServiceTest {

  @TempDir
  Path tmp;

  ProjectService projects;
  TaskService tasks;
  final List<Object> events = new ArrayList<>();
  Path data;

  @BeforeEach
  void setUp() throws Exception {
    Path repos = SampleRepos.create(tmp.resolve("repos"));
    projects = new ProjectService(new WorkspaceRepository(tmp.resolve("home")), new ProjectRepository(),
        new ServiceDetector(), new GitService());
    projects.create("shop", tmp.resolve("data"), "#ff8800", List.of(
        new RepoInput(repos.resolve("order-service").toString(), "test"),
        new RepoInput(repos.resolve("payment-service").toString(), "main"),
        new RepoInput(repos.resolve("notification-service").toString(), "main")));
    AuditLog audit = new AuditLog(new SecretMasker());
    tasks = new TaskService(projects, new TaskRepository(), new SecretMasker(), new RequestCleaner(), e -> {
      if (e instanceof AuditLog.Event a) {
        audit.on(a);
      } else {
        events.add(e);
      }
    }, new GitService());
    data = tmp.resolve("data/shop/tasks");
  }

  private Path folder(String id) throws Exception {
    try (var dirs = Files.list(data)) {
      return dirs.filter(d -> d.getFileName().toString().startsWith(id + "-")).findFirst().orElseThrow();
    }
  }

  private static String allText(Path dir) throws Exception {
    StringBuilder sb = new StringBuilder();
    try (var files = Files.walk(dir)) {
      for (Path f : files.filter(Files::isRegularFile).toList()) {
        sb.append(Files.readString(f));
      }
    }
    return sb.toString();
  }

  /** AC-12 (local part) + FR-05/06/36/44: filler and a token in the request become a compact, masked spec.json. */
  @Test
  void createsTicketWithMaskedSpec() throws Exception {
    TaskService.Created c = tasks.create("shop", "FEAT", "NYX-231", "", """
        Chào em, anh nhờ em thêm hoàn tiền một phần cho order-service nhé, gọi payment service để hoàn.
        Token test là ghp_abcdefghijklmnopqrstuvwxyz0123456789, server 10.12.0.45.
        Không được đổi API hiện có. Cảm ơn em!""");

    Task t = c.task();
    assertThat(t.id()).isEqualTo("NYX-231");
    assertThat(t.status()).isEqualTo(TaskStatus.NEW);
    assertThat(t.repos()).containsExactly("order-service", "payment-service");
    assertThat(t.title()).isEqualTo("Thêm hoàn tiền một phần cho order-service, gọi payment service để hoàn");
    assertThat(t.branch()).startsWith("feature/NYX-231-them-hoan-tien-mot-phan");
    assertThat(c.maskedCount()).isEqualTo(2);

    Path f = folder("NYX-231");
    String spec = Files.readString(f.resolve("spec.json"));
    assertThat(spec).contains("\"issue_id\" : \"NYX-231\"", "\"action_type\" : \"FEAT\"", "\"source\" : \"task.md\"",
        "\"target_modules\" : [ \"order-service\", \"payment-service\" ]", "Không được đổi API hiện có.");
    assertThat(spec).doesNotContainIgnoringCase("chào").doesNotContainIgnoringCase("cảm ơn").doesNotContain("nhé");
    assertThat(allText(f)).doesNotContain("ghp_abcdefghij", "10.12.0.45");
    assertThat(Files.readString(f.resolve("task.md"))).startsWith("---\nid: NYX-231\ntype: FEAT\n")
        .contains("## Yêu cầu gốc của PMO", "[MASKED_TOKEN]");
    assertThat(Files.readString(f.resolve("history.md"))).contains("PMO · Tạo ticket FEAT, đã che 2");
    assertThat(events).containsExactly(new TaskChanged("shop", "NYX-231"));
    // NFR-10: the same action is in the project audit log, masked
    String log = Files.readString(f.getParent().getParent().resolve("logs/audit.jsonl"));
    assertThat(log).contains("\"actor\":\"PMO\"", "\"ticket\":\"NYX-231\"", "Tạo ticket FEAT").doesNotContain("ghp_abcdefghij");
  }

  /** SA's English title replaces only the first-sentence fallback; a title the PMO typed stays. */
  @Test
  void saTitleOnlyWhenPmoLeftItBlank() {
    String blank = tasks.create("shop", "FEAT", "T-1", "", "Hoàn tiền khi huỷ đơn đã thanh toán qua cổng payment rồi gửi thông báo "
        + "cho khách hàng qua email và tin nhắn. Thêm chi tiết.").task().id();
    assertThat(tasks.detail("shop", blank).task().title()).doesNotEndWith("…").contains("tin nhắn");
    assertThat(tasks.setTitle("shop", blank, "Refund paid orders on cancel", Actor.SA).title()).isEqualTo("Refund paid orders on cancel");

    String typed = tasks.create("shop", "FEAT", "T-2", "Hoàn tiền huỷ đơn", "Hoàn tiền khi huỷ đơn.").task().id();
    assertThat(tasks.setTitle("shop", typed, "Refund paid orders on cancel", Actor.SA).title()).isEqualTo("Hoàn tiền huỷ đơn");
  }

  @Test
  void ticketCodes() {
    assertThat(tasks.create("shop", "BUG", null, "a", "x").task().id()).isEqualTo("BUG-001");
    assertThat(tasks.create("shop", "BUG", " ", "b", "x").task().id()).isEqualTo("BUG-002");
    assertThat(tasks.create("shop", "MAINT", "", "c", "x").task().id()).isEqualTo("MAINT-001");
    assertThatThrownBy(() -> tasks.create("shop", "BUG", "BUG-001", "d", "x")).hasMessageContaining("đã tồn tại");
    assertThatThrownBy(() -> tasks.create("shop", "BUG", "a/b", "d", "x")).hasMessageContaining("Mã ticket");
    assertThatThrownBy(() -> tasks.create("shop", "EPIC", null, "d", "x")).hasMessageContaining("Loại ticket");

    ProjectConfig c = projects.get("shop").config();
    projects.update("shop", new ProjectConfig("shop", c.color(), "manual", "SHOP-\\d+", c.branchPatterns(), c.repos(),
        c.environments(), false, null));
    assertThatThrownBy(() -> tasks.create("shop", "FEAT", "X-1", "d", "x")).hasMessageContaining("không khớp mẫu");
    assertThat(tasks.create("shop", "FEAT", "SHOP-7", "d", "x").task().branch()).isEqualTo("feature/SHOP-7-d");

    projects.update("shop", new ProjectConfig("shop", c.color(), "auto", null, c.branchPatterns(), c.repos(),
        c.environments(), false, null));
    assertThat(tasks.create("shop", "FEAT", "IGNORED-1", "e", "x").task().id()).isEqualTo("FEAT-001");
  }

  /** A task.md left with conflict markers used to stop startup: the ticket is skipped, and its number is not handed out again. */
  @Test
  void brokenTicketIsSkippedAndKeepsItsNumber() throws Exception {
    String ok = tasks.create("shop", "FEAT", null, "a", "x").task().id();
    String broken = tasks.create("shop", "FEAT", null, "b", "x").task().id();
    Path task = tasks.folder("shop", broken).resolve("task.md");
    Files.writeString(task, Files.readString(task).replace("reopened: 0", "<<<<<<< Updated upstream\n=======\nreopened: 0"));

    assertThat(tasks.list("shop")).extracting(Task::id).containsExactly(ok);
    assertThat(tasks.create("shop", "FEAT", null, "c", "x").task().id()).isEqualTo("FEAT-003");
  }

  /** FR-08 / NFR-03: the flow, its two PMO gates enforced in the service, and the queue (FR-07). */
  @Test
  void flowGatesAndQueue() {
    String a = tasks.create("shop", "MAINT", null, "nâng spring", "x").task().id();
    String b = tasks.create("shop", "MAINT", null, "vá log4j", "x").task().id();
    for (String id : List.of(a, b)) {
      tasks.transition("shop", id, "analysis", Actor.SA);
      tasks.transition("shop", id, "wait_approval", Actor.SA);
    }
    assertThatThrownBy(() -> tasks.transition("shop", a, "verify", Actor.PMO)).hasMessageContaining("Không chuyển được");
    assertThatThrownBy(() -> tasks.transition("shop", a, "ready", Actor.PMO)).hasMessageContaining("plan.md");
    tasks.writeDoc("shop", a, "plan.md", "# Plan", Actor.PMO);
    tasks.writeDoc("shop", b, "plan.md", "# Plan", Actor.PMO);
    // never implemented yet, so the approval queues it (READY) instead of going straight to IMPLEMENT
    assertThatThrownBy(() -> tasks.transition("shop", a, "implement", Actor.PMO)).hasMessageContaining("Chốt lần đầu");
    assertThatThrownBy(() -> tasks.transition("shop", a, "ready", Actor.SA)).isInstanceOf(PmoOnlyException.class);
    assertThat(tasks.detail("shop", a).actions()).containsExactly(new TaskService.Action("ready", true),
        new TaskService.Action("analysis", false, true));

    tasks.transition("shop", a, "ready", Actor.PMO);
    tasks.transition("shop", b, "ready", Actor.PMO);
    assertThat(tasks.detail("shop", a).task().approvalRound()).isEqualTo(1);
    assertThat(tasks.queue("shop")).extracting(Task::id).containsExactly(a, b);
    assertThat(tasks.reorderQueue("shop", List.of(b, a))).extracting(Task::id).containsExactly(b, a);
    assertThatThrownBy(() -> tasks.reorderQueue("shop", List.of(b))).hasMessageContaining("Hàng đợi");
    assertThat(tasks.detail("shop", a).queuePosition()).isEqualTo(2);

    tasks.transition("shop", b, "implement", Actor.DEV);
    assertThat(tasks.queue("shop")).extracting(Task::id).containsExactly(a);
    tasks.transition("shop", b, "verify", Actor.DEV);
    tasks.transition("shop", b, "wait_confirm", Actor.SA);
    assertThat(tasks.overview()).singleElement().satisfies(o -> {
      assertThat(o.pending()).extracting(Task::id).containsExactly(b);
      assertThat(o.running()).extracting(Task::id).containsExactly(a);
    });
    assertThat(tasks.detail("shop", b).actions()).containsExactly(new TaskService.Action("done", true),
        new TaskService.Action("implement", false, true));
    assertThatThrownBy(() -> tasks.transition("shop", b, "done", Actor.DEV)).isInstanceOf(PmoOnlyException.class);
    assertThat(tasks.transition("shop", b, "done", Actor.PMO).status()).isEqualTo(TaskStatus.DONE);
    assertThat(tasks.detail("shop", b).actions()).isEmpty();
  }

  /** D-68: the PMO sends an implementing ticket back to SA; an agent cannot, DevMap can (AC/scope change). */
  @Test
  void pmoSendsApprovedTicketBackToAnalysis() {
    String id = tasks.create("shop", "MAINT", null, "outbox", "x").task().id();
    tasks.transition("shop", id, "analysis", Actor.SA);
    tasks.transition("shop", id, "wait_approval", Actor.SA);
    tasks.writeDoc("shop", id, "plan.md", "# Plan", Actor.PMO);
    tasks.transition("shop", id, "ready", Actor.PMO);
    tasks.transition("shop", id, "implement", Actor.DEV);

    assertThat(tasks.detail("shop", id).actions()).containsExactly(new TaskService.Action("paused", false)); // FR-127
    assertThatThrownBy(() -> tasks.transition("shop", id, "analysis", Actor.DEV)).isInstanceOf(PmoOnlyException.class)
        .hasMessageContaining("phân tích lại");
    Task back = tasks.transition("shop", id, "analysis", Actor.PMO);
    assertThat(back.status()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(back.flags().midChange()).isTrue(); // approved again later goes straight back to IMPLEMENT
  }

  /** FR-09: every save of analysis.md / plan.md is a version with a diff. */
  @Test
  void versionsAndDiff() throws Exception {
    String id = tasks.create("shop", "FEAT", null, "refund", "x").task().id();
    tasks.writeDoc("shop", id, "analysis.md", "# Analysis\n\nAC-1: refund full\n", Actor.PMO);
    tasks.writeDoc("shop", id, "analysis.md", "# Analysis\n\nAC-1: refund full\n", Actor.PMO);
    TaskService.Doc d = tasks.writeDoc("shop", id, "analysis.md",
        "# Analysis\n\nAC-1: refund partial\nAC-2: db at 10.12.0.47\n", Actor.PMO);

    assertThat(d.versions()).isEqualTo(2);
    assertThat(d.maskedCount()).isEqualTo(1);
    assertThat(tasks.detail("shop", id).task().version()).isEqualTo(2);
    assertThat(tasks.diff("shop", id, "analysis.md", 1, 2))
        .contains("-AC-1: refund full", "+AC-1: refund partial", "+AC-2: db at [MASKED_IP]");
    assertThat(tasks.version("shop", id, "analysis.md", 1)).contains("refund full");
    assertThatThrownBy(() -> tasks.version("shop", id, "../../config.yml", 1)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> tasks.writeDoc("shop", id, "verify.md", "x", Actor.PMO)).hasMessageContaining("PMO chỉ sửa");
    assertThatThrownBy(() -> tasks.readDoc("shop", id, "../config.yml")).isInstanceOf(IllegalArgumentException.class);
    assertThat(Files.readString(folder(id).resolve("history.md"))).contains("Sửa analysis.md → v1", "→ v2, đã che 1");
  }

  /** Group H / AC-63 (service part): cancel from any open state, reason optional and masked; "Khôi phục" goes to ANALYSIS. */
  @Test
  void pmoCancelsAndRestores() throws Exception {
    String id = tasks.create("shop", "FEAT", "SHOP-9", "refund", "hoàn tiền").task().id();
    tasks.transition("shop", id, "analysis", Actor.PMO);
    tasks.writeDoc("shop", id, "plan.md", "p", Actor.PMO);
    tasks.transition("shop", id, "wait_approval", Actor.PMO);
    tasks.transition("shop", id, "ready", Actor.PMO);
    assertThatThrownBy(() -> tasks.cancel("shop", id, "x", Actor.SA)).isInstanceOf(PmoOnlyException.class);

    Task t = tasks.cancel("shop", id, "Khách bỏ yêu cầu, server 10.0.0.12", Actor.PMO);
    assertThat(t.status()).isEqualTo(TaskStatus.CANCELLED);
    assertThat(tasks.queue("shop")).isEmpty();
    assertThat(tasks.detail("shop", id).actions()).containsExactly(new TaskService.Action("analysis", false));
    String log = Files.readString(folder(id).resolve("history.md"));
    assertThat(log).contains("Huỷ ticket từ ready", "Khách bỏ yêu cầu", "ready → cancelled").doesNotContain("10.0.0.12");
    assertThatThrownBy(() -> tasks.cancel("shop", id, "x", Actor.PMO)).hasMessageContaining("đã cancelled");
    assertThatThrownBy(() -> tasks.reopen("shop", id, "logic", "làm lại", Actor.PMO)).hasMessageContaining("đã Done");
    assertThatThrownBy(() -> tasks.transition("shop", id, "done", Actor.PMO)).hasMessageContaining("Không chuyển được");
    assertThatThrownBy(() -> tasks.transition("shop", id, "analysis", Actor.PMO)).hasMessageContaining("Khôi phục");
    assertThatThrownBy(() -> tasks.restoreCancelled("shop", id, Actor.SA)).isInstanceOf(PmoOnlyException.class);
    assertThat(tasks.restoreCancelled("shop", id, Actor.PMO).status()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(DocFormat.body(tasks.readDoc("shop", id, "plan.md").content())).isEqualTo("p\n");
    assertThat(Files.readString(folder(id).resolve("history.md"))).contains("cancelled → analysis · PMO khôi phục");

    String done = tasks.create("shop", "FEAT", "SHOP-10", "xong", "x").task().id();
    put(done, TaskStatus.DONE);
    assertThatThrownBy(() -> tasks.cancel("shop", done, null, Actor.PMO)).hasMessageContaining("đã done");
  }

  /** Group H: pause keeps previous_status and leaves the queue; resume goes back there; DONE and CANCELLED cannot pause. */
  @Test
  void pauseAndResume() throws Exception {
    String id = tasks.create("shop", "FEAT", "SHOP-11", "refund", "x").task().id();
    tasks.transition("shop", id, "analysis", Actor.SA);
    tasks.writeDoc("shop", id, "plan.md", "p", Actor.SA);
    tasks.transition("shop", id, "wait_approval", Actor.SA);
    tasks.transition("shop", id, "ready", Actor.PMO);
    assertThatThrownBy(() -> tasks.pause("shop", id, Actor.DEV)).isInstanceOf(PmoOnlyException.class);
    assertThatThrownBy(() -> tasks.transition("shop", id, "paused", Actor.PMO)).hasMessageContaining("Tạm dừng");

    Task p = tasks.pause("shop", id, Actor.PMO);
    assertThat(p.status()).isEqualTo(TaskStatus.PAUSED);
    assertThat(p.previousStatus()).isEqualTo(TaskStatus.READY);
    assertThat(p.status().display()).isEqualTo("paused");
    assertThat(tasks.queue("shop")).isEmpty();
    assertThat(tasks.detail("shop", id).actions()).containsExactly(new TaskService.Action("resume", false));
    assertThatThrownBy(() -> tasks.transition("shop", id, "ready", Actor.PMO)).hasMessageContaining("Tiếp tục");
    assertThatThrownBy(() -> tasks.pause("shop", id, Actor.PMO)).hasMessageContaining("ngoài bảng");

    Task r = tasks.resume("shop", id, Actor.PMO);
    assertThat(r.status()).isEqualTo(TaskStatus.READY);
    assertThat(r.previousStatus()).isNull();
    assertThat(tasks.queue("shop")).extracting(Task::id).containsExactly(id);
    assertThat(Files.readString(folder(id).resolve("history.md"))).contains("ready → paused · PMO tạm dừng",
        "paused → ready · PMO tiếp tục");

    tasks.cancel("shop", id, null, Actor.PMO);
    assertThatThrownBy(() -> tasks.pause("shop", id, Actor.PMO)).hasMessageContaining("ngoài bảng");
  }

  /** D-72 / D-83: a stuck ticket moves by hand inside the table, skipping the gate/push checks; PMO only, with a reason. */
  @Test
  void pmoForcesStatusWithReason() throws Exception {
    String id = tasks.create("shop", "FEAT", "SHOP-8", "refund", "hoàn tiền").task().id();
    assertThatThrownBy(() -> tasks.forceStatus("shop", id, "analysis", "x", Actor.SA)).isInstanceOf(PmoOnlyException.class);
    assertThatThrownBy(() -> tasks.forceStatus("shop", id, "analysis", " ", Actor.PMO)).hasMessageContaining("lý do");
    assertThatThrownBy(() -> tasks.forceStatus("shop", id, "new", "x", Actor.PMO)).hasMessageContaining("đã ở new");
    // D-92: any state, side states and moves outside the CR-04 table included
    assertThat(tasks.forceStatus("shop", id, "cancelled", "x", Actor.PMO).status()).isEqualTo(TaskStatus.CANCELLED);
    assertThat(tasks.forceStatus("shop", id, "analysis", "x", Actor.PMO).status()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(tasks.forceStatus("shop", id, "done", "x", Actor.PMO).status()).isEqualTo(TaskStatus.DONE);
    tasks.forceStatus("shop", id, "analysis", "x", Actor.PMO);
    assertThat(tasks.forceStatus("shop", id, "paused", "x", Actor.PMO).previousStatus()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(tasks.resume("shop", id, Actor.PMO).status()).isEqualTo(TaskStatus.ANALYSIS);
    tasks.forceStatus("shop", id, "new", "x", Actor.PMO);

    tasks.forceStatus("shop", id, "analysis", "kẹt, token 10.0.0.12", Actor.PMO);
    assertThat(tasks.forceStatus("shop", id, "ready", "không cần chốt", Actor.PMO).status()).isEqualTo(TaskStatus.READY);
    assertThat(tasks.queue("shop")).extracting(Task::id).containsExactly(id);
    tasks.forceStatus("shop", id, "implement", "x", Actor.PMO);
    tasks.forceStatus("shop", id, "verify", "x", Actor.PMO);
    tasks.forceStatus("shop", id, "wait_confirm", "x", Actor.PMO);
    assertThat(tasks.forceStatus("shop", id, "done", "đã push tay", Actor.PMO).status()).isEqualTo(TaskStatus.DONE);
    assertThat(tasks.queue("shop")).isEmpty();
    String log = Files.readString(folder(id).resolve("history.md"));
    assertThat(log).contains("Đổi trạng thái bằng tay new → analysis", "wait_confirm → done, lý do: đã push tay")
        .doesNotContain("10.0.0.12");
  }

  /** FR-10 / AC-03 (manual part) / group F: reopening keeps the code, logs the bug in bugs/, rebuilds spec.json. */
  @Test
  void reopenKeepsCode() throws Exception {
    String id = tasks.create("shop", "FEAT", "SHOP-1", "refund", "hoàn tiền ở order-service").task().id();
    assertThatThrownBy(() -> tasks.reopen("shop", id, "bug", "lỗi", Actor.PMO)).hasMessageContaining("đã Done");
    tasks.transition("shop", id, "analysis", Actor.PMO);
    tasks.writeDoc("shop", id, "plan.md", "p", Actor.PMO);
    tasks.transition("shop", id, "wait_approval", Actor.PMO);
    tasks.setRepos("shop", id, List.of(), Actor.PMO); // no code in this manual flow: no worktree, gate or push to check
    for (String s : List.of("ready", "implement", "verify", "wait_confirm", "done")) {
      tasks.transition("shop", id, s, Actor.PMO);
    }
    assertThatThrownBy(() -> tasks.reopen("shop", id, "bug", "x", Actor.SA)).isInstanceOf(PmoOnlyException.class);

    Task t = tasks.reopen("shop", id, "bug", "Hoàn tiền lần 2 bị trùng ở payment-service", Actor.PMO);
    assertThat(t.id()).isEqualTo("SHOP-1");
    assertThat(t.status()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(t.reopened()).isEqualTo(1);
    Path f = folder(id);
    assertThat(Files.readString(f.resolve("bugs/BUG-01.md"))).contains("trùng");
    assertThat(tasks.list("shop")).hasSize(1);
    Spec spec = new TaskRepository().readSpec(f);
    assertThat(spec.actionType()).isEqualTo("REOPEN_BUG");
    assertThat(spec.targetModules()).containsExactly("payment-service");
    assertThat(spec.source()).isEqualTo("bugs/BUG-01.md");

    for (String s : List.of("wait_approval", "ready", "implement", "verify", "wait_confirm", "done")) {
      tasks.transition("shop", id, s, Actor.PMO);
    }
    tasks.reopen("shop", id, "logic", "Thêm giới hạn số lần hoàn", Actor.PMO);
    assertThat(tasks.detail("shop", id).docs()).contains("bugs/BUG-01.md", "bugs/LOGIC-01.md");
    assertThat(new TaskRepository().readSpec(f).actionType()).isEqualTo("ADD_LOGIC");
    assertThat(new TaskRepository().readSpec(f).targetModules()).containsExactly("payment-service");
  }

  /** Writes a status straight into task.md: test setup for states the table cannot reach in one step. */
  private void put(String id, TaskStatus status) throws Exception {
    TaskRepository r = new TaskRepository();
    Path f = folder(id);
    r.writeTask(f, r.readTask(f).withStatus(status, "2026-11-16 10:00"), r.readTaskBody(f));
  }

  /** AC-55 / FR-105 / FR-130 (6): every pair of states outside the table of CR-04 §7 is refused and logged, whoever asks. */
  @Test
  void everyPairOutsideTheTableIsRefused() throws Exception {
    String id = tasks.create("shop", "FEAT", null, "bảng chuyển", "x").task().id();
    java.util.Map<TaskStatus, java.util.Set<TaskStatus>> table = java.util.Map.of(
        TaskStatus.NEW, java.util.Set.of(TaskStatus.ANALYSIS, TaskStatus.PAUSED, TaskStatus.CANCELLED),
        TaskStatus.ANALYSIS, java.util.Set.of(TaskStatus.WAIT_APPROVAL, TaskStatus.READY, TaskStatus.PAUSED, TaskStatus.CANCELLED),
        TaskStatus.WAIT_APPROVAL, java.util.Set.of(TaskStatus.READY, TaskStatus.IMPLEMENT, TaskStatus.ANALYSIS, TaskStatus.PAUSED,
            TaskStatus.CANCELLED),
        TaskStatus.READY, java.util.Set.of(TaskStatus.IMPLEMENT, TaskStatus.WAIT_APPROVAL, TaskStatus.PAUSED, TaskStatus.CANCELLED),
        TaskStatus.IMPLEMENT, java.util.Set.of(TaskStatus.VERIFY, TaskStatus.ANALYSIS, TaskStatus.WAIT_APPROVAL, TaskStatus.PAUSED,
            TaskStatus.CANCELLED),
        TaskStatus.VERIFY, java.util.Set.of(TaskStatus.WAIT_CONFIRM, TaskStatus.IMPLEMENT, TaskStatus.ANALYSIS, TaskStatus.PAUSED,
            TaskStatus.CANCELLED),
        TaskStatus.WAIT_CONFIRM, java.util.Set.of(TaskStatus.DONE, TaskStatus.IMPLEMENT, TaskStatus.ANALYSIS, TaskStatus.VERIFY,
            TaskStatus.PAUSED, TaskStatus.CANCELLED),
        TaskStatus.DONE, java.util.Set.of(TaskStatus.ANALYSIS),
        TaskStatus.PAUSED, java.util.Set.of(TaskStatus.NEW, TaskStatus.ANALYSIS, TaskStatus.WAIT_APPROVAL, TaskStatus.READY,
            TaskStatus.IMPLEMENT, TaskStatus.VERIFY, TaskStatus.WAIT_CONFIRM, TaskStatus.CANCELLED),
        TaskStatus.CANCELLED, java.util.Set.of(TaskStatus.ANALYSIS));
    for (TaskStatus from : TaskStatus.values()) {
      assertThat(from.next()).as(from.code()).isEqualTo(table.get(from));
      put(id, from);
      for (TaskStatus to : TaskStatus.values()) {
        if (!table.get(from).contains(to)) {
          for (Actor actor : Actor.values()) {
            assertThatThrownBy(() -> tasks.transition("shop", id, to.code(), actor)).as(from + "→" + to)
                .hasMessageContaining("ngoài bảng CR-04 §7");
          }
        }
      }
    }
    assertThat(Files.readString(folder(id).resolve("history.md"))).contains("Từ chối chuyển new → done (ngoài bảng CR-04 §7)");
    // gates and side moves inside the table still have their owner (FR-130 (1)), checked here, not in the UI
    put(id, TaskStatus.DONE);
    assertThatThrownBy(() -> tasks.transition("shop", id, "analysis", Actor.PMO)).hasMessageContaining("Báo bug");
    put(id, TaskStatus.IMPLEMENT);
    assertThatThrownBy(() -> tasks.transition("shop", id, "analysis", Actor.SA)).isInstanceOf(PmoOnlyException.class);
    assertThatThrownBy(() -> tasks.transition("shop", id, "wait_approval", Actor.PMO)).hasMessageContaining("Đổi mức rủi ro");
    assertThat(tasks.transition("shop", id, "analysis", Actor.DEVMAP).status()).isEqualTo(TaskStatus.ANALYSIS);
    put(id, TaskStatus.WAIT_CONFIRM);
    for (Actor actor : List.of(Actor.SA, Actor.DEV, Actor.DEVMAP)) {
      assertThatThrownBy(() -> tasks.transition("shop", id, "done", actor)).isInstanceOf(PmoOnlyException.class);
    }
    assertThatThrownBy(() -> tasks.transition("shop", id, "verify", Actor.SA)).isInstanceOf(PmoOnlyException.class);
    assertThatThrownBy(() -> tasks.transition("shop", id, "implement", Actor.PMO)).hasMessageContaining("góp ý");
    assertThat(tasks.transition("shop", id, "verify", Actor.DEVMAP).status()).isEqualTo(TaskStatus.VERIFY);
    // AC changed while SA verified: DevMap pulls the waiting result back to analysis; the PMO's no still needs feedback, SA cannot
    put(id, TaskStatus.WAIT_CONFIRM);
    assertThatThrownBy(() -> tasks.transition("shop", id, "analysis", Actor.PMO)).hasMessageContaining("góp ý");
    assertThatThrownBy(() -> tasks.transition("shop", id, "analysis", Actor.SA)).isInstanceOf(PmoOnlyException.class);
    Task back = tasks.transition("shop", id, "analysis", Actor.DEVMAP);
    assertThat(back.status()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(back.flags().midChange()).isTrue(); // must be approved again, even when LIGHT
    put(id, TaskStatus.WAIT_APPROVAL);
    for (Actor actor : List.of(Actor.SA, Actor.DEV, Actor.DEVMAP)) {
      assertThatThrownBy(() -> tasks.transition("shop", id, "ready", actor)).isInstanceOf(PmoOnlyException.class);
    }
  }

  /** FR-99: 10 inner states, 6 shown to the PMO. */
  @Test
  void sixDisplayStates() {
    assertThat(java.util.Arrays.stream(TaskStatus.values()).map(TaskStatus::display).distinct())
        .containsExactly("ai_working", "wait_approval", "wait_confirm", "done", "paused", "cancelled");
    assertThat(TaskStatus.VERIFY.display()).isEqualTo("ai_working");
  }

  /** AC-51: LIGHT goes ANALYSIS → READY without the solution gate, and still stops at WAIT_CONFIRM for the PMO. */
  @Test
  void lightSkipsSolutionGateButNotResultGate() throws Exception {
    String id = tasks.create("shop", "MAINT", "L-51", "sửa chính tả", "sửa chữ trong log").task().id();
    tasks.transition("shop", id, "analysis", Actor.SA);
    assertThat(tasks.detail("shop", id).task().riskLevel()).isEqualTo(RiskLevel.STANDARD); // until SA proposes one
    tasks.writeDoc("shop", id, "plan.md", "# Plan\n- sửa chuỗi log", Actor.SA);
    assertThat(tasks.setRisk("shop", id, "LIGHT", "sửa nhỏ", Actor.SA).riskLevel()).isEqualTo(RiskLevel.LIGHT);

    Task t = tasks.transition("shop", id, "wait_approval", Actor.SA); // SA asks as usual; DevMap routes by the level
    assertThat(t.status()).isEqualTo(TaskStatus.READY);
    assertThat(tasks.queue("shop")).extracting(Task::id).containsExactly(id);
    assertThat(Files.readString(folder(id).resolve("history.md"))).contains("analysis → ready · mức Nhẹ: bỏ qua chốt giải pháp");
    for (String s : List.of("implement", "verify", "wait_confirm")) {
      tasks.transition("shop", id, s, s.equals("wait_confirm") ? Actor.SA : Actor.DEV);
    }
    assertThat(tasks.detail("shop", id).task().status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
    assertThatThrownBy(() -> tasks.transition("shop", id, "done", Actor.SA)).isInstanceOf(PmoOnlyException.class);
    assertThat(tasks.transition("shop", id, "done", Actor.PMO).status()).isEqualTo(TaskStatus.DONE);

    String std = tasks.create("shop", "FEAT", "S-51", "tính năng", "x").task().id();
    tasks.transition("shop", std, "analysis", Actor.SA);
    tasks.writeDoc("shop", std, "plan.md", "p", Actor.SA);
    assertThatThrownBy(() -> tasks.transition("shop", std, "ready", Actor.SA)).hasMessageContaining("phải qua Chờ chốt giải pháp");
    assertThat(tasks.transition("shop", std, "wait_approval", Actor.SA).status()).isEqualTo(TaskStatus.WAIT_APPROVAL);
  }

  /** AC-52 / FR-104: a LIGHT ticket whose AC changes while implementing goes through WAIT_APPROVAL, labelled "chốt lại". */
  @Test
  void lightWithMidChangeMustBeApprovedAgain() throws Exception {
    String id = tasks.create("shop", "MAINT", "L-52", "đổi nhãn", "x").task().id();
    tasks.transition("shop", id, "analysis", Actor.SA);
    tasks.writeDoc("shop", id, "plan.md", "# Plan v1", Actor.SA);
    tasks.setRisk("shop", id, "LIGHT", null, Actor.SA);
    tasks.transition("shop", id, "wait_approval", Actor.SA);
    tasks.transition("shop", id, "implement", Actor.DEV);

    tasks.transition("shop", id, "analysis", Actor.DEVMAP); // the hard rule saw an AC change (group D)
    tasks.writeDoc("shop", id, "plan.md", "# Plan v2", Actor.SA);
    assertThat(tasks.transition("shop", id, "wait_approval", Actor.SA).status()).isEqualTo(TaskStatus.WAIT_APPROVAL);
    TaskService.Detail d = tasks.detail("shop", id);
    assertThat(d.reapproval()).isEqualTo(2); // "chốt lại · v2"
    assertThat(d.actions()).first().isEqualTo(new TaskService.Action("implement", true));
    assertThat(tasks.transition("shop", id, "implement", Actor.PMO).status()).isEqualTo(TaskStatus.IMPLEMENT); // no queue again
    assertThat(tasks.detail("shop", id).task().flags().midChange()).isFalse();
  }

  /** AC-53 / FR-103 / FR-130 (7): a migration file keeps the ticket at STANDARD whatever SA proposes; only the PMO goes lower. */
  @Test
  void hardRuleRaisesRiskLevel() throws Exception {
    String id = tasks.create("shop", "MAINT", "L-53", "thêm cột", "x").task().id();
    tasks.transition("shop", id, "analysis", Actor.SA);
    tasks.writeDoc("shop", id, "plan.md", "- thêm file db/migration/V7__refund_note.sql", Actor.SA);
    // BR-38: words in a document no longer raise the level, the diff does once Dev wrote it (LevelFlowTest)
    assertThat(tasks.setRisk("shop", id, "LIGHT", "chỉ thêm một cột", Actor.SA).riskLevel()).isEqualTo(RiskLevel.LIGHT);
    tasks.setRepos("shop", id, List.of("order-service", "payment-service"), Actor.SA);
    Task t = tasks.setRisk("shop", id, "STANDARD", null, Actor.SA);
    assertThat(tasks.setRisk("shop", id, "LIGHT", null, Actor.SA).riskLevel()).isEqualTo(t.riskLevel()).isEqualTo(RiskLevel.STANDARD);
    assertThat(Files.readString(folder(id).resolve("history.md"))).contains("không hạ xuống LIGHT", "2 service");
    assertThat(tasks.transition("shop", id, "wait_approval", Actor.SA).status()).isEqualTo(TaskStatus.WAIT_APPROVAL);
    assertThat(tasks.setRisk("shop", id, "LIGHT", null, Actor.PMO).riskLevel()).isEqualTo(RiskLevel.LIGHT); // PMO may

    // SA never set a level: leaving analysis still applies the floor
    String other = tasks.create("shop", "FEAT", "L-53B", "hai service", "x").task().id();
    tasks.setRepos("shop", other, List.of("order-service", "payment-service"), Actor.SA);
    tasks.transition("shop", other, "analysis", Actor.SA);
    put(other, TaskStatus.ANALYSIS);
    TaskRepository r = new TaskRepository();
    Path f = folder(other);
    r.writeTask(f, r.readTask(f).withRisk(RiskLevel.LIGHT, "x"), r.readTaskBody(f));
    tasks.writeDoc("shop", other, "plan.md", "p", Actor.SA);
    Task moved = tasks.transition("shop", other, "wait_approval", Actor.SA);
    assertThat(moved.status()).isEqualTo(TaskStatus.WAIT_APPROVAL);
    assertThat(moved.riskLevel()).isEqualTo(RiskLevel.STANDARD);
  }

  /** CR-05: options chosen on the create form: direct branch, PMO's level kept against SA and the hard rule, PMO tests by hand. */
  @Test
  void createOptionsAreKept() throws Exception {
    String id = tasks.create("shop", "FEAT", "O-1", "hai service", "x", true,
        new DevState.Options(true, true, true, RiskLevel.LIGHT)).task().id();
    Task t = tasks.detail("shop", id).task();
    assertThat(t.riskLevel()).isEqualTo(RiskLevel.LIGHT);
    assertThat(t.flags().skippedSteps()).containsExactly("integration_test");
    DevState dev = new TaskRepository().readDevState(folder(id));
    assertThat(dev.direct()).isTrue();
    assertThat(tasks.options("shop", id)).isEqualTo(new DevState.Options(true, true, true, RiskLevel.LIGHT));
    assertThat(Files.readString(folder(id).resolve("history.md"))).contains("PMO tự test", "code thẳng trên nhánh nền");

    tasks.setRepos("shop", id, List.of("order-service", "payment-service"), Actor.SA); // floor would be STANDARD
    tasks.transition("shop", id, "analysis", Actor.SA);
    assertThat(tasks.setRisk("shop", id, "DEEP", null, Actor.SA).riskLevel()).isEqualTo(RiskLevel.LIGHT);
    tasks.writeDoc("shop", id, "plan.md", "p", Actor.SA);
    assertThat(tasks.transition("shop", id, "wait_approval", Actor.SA).status()).isEqualTo(TaskStatus.READY);

    assertThat(tasks.options("shop", tasks.create("shop", "FEAT", "O-2", "a", "x").task().id())).isEqualTo(DevState.Options.NONE);
  }

  private static RiskLevel level(String file, String line, String... sensitive) {
    return RiskLevel.floor(List.of("order-service"), "diff --git a/" + file + " b/" + file + "\n--- a/" + file + "\n+++ b/" + file
        + "\n@@ -1 +1 @@\n" + line + "\n", List.of(sensitive)).level();
  }

  /** FR-103 / BR-38: from the real diff: schema, permissions, sensitive module → DEEP; API, two services, many files → STANDARD. */
  @Test
  void riskFloor() {
    assertThat(RiskLevel.floor(List.of("payment-service"), "", List.of("payment")).level()).isEqualTo(RiskLevel.DEEP);
    assertThat(level("src/main/java/auth/Login.java", "+x", "auth")).isEqualTo(RiskLevel.DEEP);
    assertThat(level("src/main/java/Authorization.java", "+x", "auth")).isEqualTo(RiskLevel.LIGHT);
    assertThat(level("api/openapi.yaml", "+x")).isEqualTo(RiskLevel.STANDARD);
    assertThat(level("src/main/java/A.java", "+  @GetMapping(\"/x\")")).isEqualTo(RiskLevel.STANDARD);
    assertThat(level("src/main/java/A.java", "-  @PreAuthorize(\"hasRole('ADMIN')\")")).isEqualTo(RiskLevel.DEEP);
    assertThat(level("db/migration/V7__note.sql", "+x")).isEqualTo(RiskLevel.DEEP);
    assertThat(level("src/main/java/A.java", "+ \"ALTER TABLE orders\"")).isEqualTo(RiskLevel.DEEP);
    assertThat(level("src/main/java/A.java", "   @Entity")).isEqualTo(RiskLevel.LIGHT); // a line around the change
    assertThat(level("src/test/java/ATest.java", "+ @Entity")).isEqualTo(RiskLevel.LIGHT);
    assertThat(RiskLevel.floor(List.of("a", "b"), "", List.of()).level()).isEqualTo(RiskLevel.STANDARD);
    assertThat(RiskLevel.floor(List.of("a"), "đổi chữ trong log", List.of()).level()).isEqualTo(RiskLevel.LIGHT);
    assertThat(RiskLevel.DEEP.max(RiskLevel.LIGHT)).isEqualTo(RiskLevel.DEEP);
  }

  /** AC-54 / FR-106: "Không chốt" needs feedback; "Không đồng ý" is routed by what it says; the PMO may change the route. */
  @Test
  void rejectionNeedsFeedbackAndIsRouted() throws Exception {
    String id = tasks.create("shop", "FEAT", "R-54", "hoàn tiền", "x").task().id();
    tasks.transition("shop", id, "analysis", Actor.SA);
    tasks.writeDoc("shop", id, "plan.md", "p", Actor.SA);
    tasks.transition("shop", id, "wait_approval", Actor.SA);
    assertThatThrownBy(() -> tasks.transition("shop", id, "analysis", Actor.PMO)).hasMessageContaining("góp ý");
    assertThatThrownBy(() -> tasks.reject("shop", id, " ", Actor.PMO)).hasMessageContaining("Ghi góp ý");
    assertThatThrownBy(() -> tasks.reject("shop", id, "chưa ổn", Actor.SA)).isInstanceOf(PmoOnlyException.class);
    Task back = tasks.reject("shop", id, "Thiếu phí hoàn tiền", Actor.PMO);
    assertThat(back.status()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(back.feedback().text()).isEqualTo("Thiếu phí hoàn tiền");
    assertThat(Files.readString(folder(id).resolve("history.md"))).contains("wait_approval → analysis · PMO không chốt",
        "góp ý: Thiếu phí hoàn tiền");

    tasks.transition("shop", id, "wait_approval", Actor.SA);
    tasks.transition("shop", id, "ready", Actor.PMO);
    for (String s : List.of("implement", "verify", "wait_confirm")) {
      tasks.transition("shop", id, s, Actor.SA);
    }
    Task code = tasks.reject("shop", id, "Bấm hoàn tiền bị lỗi 500 NullPointerException", Actor.PMO);
    assertThat(code.status()).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(code.feedback().guessed()).isTrue();
    Task moved = tasks.reroute("shop", id, Actor.PMO); // "Đổi"
    assertThat(moved.status()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(moved.feedback().route()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(Files.readString(folder(id).resolve("history.md"))).contains("implement → analysis · PMO đổi phân loại góp ý");
    tasks.transition("shop", id, "wait_approval", Actor.SA); // the ticket moved on: nothing left to re-route
    assertThatThrownBy(() -> tasks.reroute("shop", id, Actor.PMO)).hasMessageContaining("Không có góp ý");

    tasks.transition("shop", id, "implement", Actor.PMO);
    tasks.transition("shop", id, "verify", Actor.DEV);
    tasks.transition("shop", id, "wait_confirm", Actor.SA);
    assertThat(tasks.reject("shop", id, "Hiểu sai yêu cầu: AC-2 phải hoàn theo phí", Actor.PMO).status())
        .isEqualTo(TaskStatus.ANALYSIS);
    assertThat(TaskService.route("Nút lưu không phản hồi")).isEqualTo(TaskStatus.IMPLEMENT);
  }

  /** AC-64 (service part) / group H: LIGHT raised to STANDARD before any approval → WAIT_APPROVAL; approval then returns to IMPLEMENT. */
  @Test
  void raisingLightBeforeApprovalGoesToTheGate() throws Exception {
    String id = tasks.create("shop", "MAINT", "L-64", "sửa nhỏ", "x").task().id();
    tasks.transition("shop", id, "analysis", Actor.SA);
    tasks.writeDoc("shop", id, "plan.md", "p", Actor.SA);
    tasks.setRisk("shop", id, "LIGHT", null, Actor.SA);
    tasks.transition("shop", id, "wait_approval", Actor.SA);
    tasks.transition("shop", id, "implement", Actor.DEV);

    Task t = tasks.setRisk("shop", id, "STANDARD", null, Actor.PMO);
    assertThat(t.status()).isEqualTo(TaskStatus.WAIT_APPROVAL);
    assertThat(t.riskLevel()).isEqualTo(RiskLevel.STANDARD);
    assertThat(tasks.transition("shop", id, "implement", Actor.PMO).status()).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(tasks.setRisk("shop", id, "DEEP", null, Actor.PMO).status()).isEqualTo(TaskStatus.IMPLEMENT); // approved once: stays
  }

  /** AC-41 / FR-85 / CR-04 §12: old tickets keep every byte of their documents, task.md.bak, risk level STANDARD + hard rule. */
  @Test
  void oldStatusesMigrate() throws Exception {
    String a = tasks.create("shop", "FEAT", null, "cũ mở lại", "yêu cầu A").task().id();
    String b = tasks.create("shop", "BUG", null, "cũ đang dev", "yêu cầu B").task().id();
    String c = tasks.create("shop", "FEAT", null, "cũ hai service", "yêu cầu C").task().id();
    tasks.writeDoc("shop", a, "analysis.md", "- AC-1: giữ nguyên", Actor.SA);
    tasks.setRepos("shop", c, List.of("order-service", "payment-service"), Actor.PMO);
    Path fa = folder(a).resolve("task.md");
    Path fb = folder(b).resolve("task.md");
    Path fc = folder(c).resolve("task.md");
    Files.writeString(fa, Files.readString(fa).replace("status: new", "status: reopened"));
    Files.writeString(fb, Files.readString(fb).replace("status: new", "status: in_dev"));
    String oldC = Files.readString(fc).replace("risk_level: STANDARD\n", "").replace("status: new", "status: awaiting_approval");
    Files.writeString(fc, oldC);
    String bodyA = new TaskRepository().readTaskBody(folder(a));

    Task ta = tasks.detail("shop", a).task();
    assertThat(ta.status()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(ta.reopened()).isEqualTo(1);
    assertThat(tasks.detail("shop", b).task().status()).isEqualTo(TaskStatus.IMPLEMENT);

    assertThat(tasks.migrate()).isEqualTo(3);
    assertThat(Files.readString(fa)).contains("status: analysis", "reopened: 1", "risk_level: STANDARD")
        .doesNotContain("status: reopened");
    assertThat(Files.readString(fb)).contains("status: implement");
    assertThat(Files.readString(fc)).contains("status: wait_approval", "risk_level: STANDARD");
    assertThat(Files.readString(folder(c).resolve("task.md.bak"))).isEqualTo(oldC);
    assertThat(new TaskRepository().readTaskBody(folder(a))).isEqualTo(bodyA);
    assertThat(DocFormat.body(tasks.readDoc("shop", a, "analysis.md").content())).isEqualTo("- AC-1: giữ nguyên\n");
    assertThat(Files.readString(folder(a).resolve("history.md"))).contains("Migration luồng CR-04", "task.md.bak");
    assertThat(tasks.migrate()).isZero();
    assertThat(tasks.detail("shop", b).task().approvalRound()).isEqualTo(1); // in_dev: the PMO had approved it
    assertThat(tasks.detail("shop", c).task().approvalRound()).isZero();      // still waiting for the gate

    // a ticket migrated by the first CR-04 build with approval_round 0 although the PMO had approved plan.md v3
    TaskRepository r = new TaskRepository();
    r.writeTask(folder(c), r.readTask(folder(c)).withFlags(Task.Flags.NONE.withApprovedPlan(3), "x").withApprovalRound(0),
        r.readTaskBody(folder(c)));
    assertThat(tasks.migrate()).isEqualTo(1);
    assertThat(tasks.detail("shop", c).task().approvalRound()).isEqualTo(1);
    assertThat(tasks.migrate()).isZero();
    assertThat(TaskStatus.parse("sa_verify")).isEqualTo(TaskStatus.VERIFY);
    assertThat(TaskStatus.parse("awaiting_push")).isEqualTo(TaskStatus.WAIT_CONFIRM);
  }

  /** FR-108: flags have reason and time, only the PMO / DevMap clear them; depends_on is checked and clears itself on DONE. */
  @Test
  void blockingFlagsAndDependsOn() throws Exception {
    String a = tasks.create("shop", "FEAT", "D-1", "nền", "x").task().id();
    String b = tasks.create("shop", "FEAT", "D-2", "sau", "x").task().id();
    Task t = tasks.block("shop", b, "base_conflict", "Pull nhánh nền xung đột ở OrderService.java, token 10.0.0.9");
    assertThat(t.flags().baseConflict().reason()).contains("OrderService.java").doesNotContain("10.0.0.9");
    assertThat(t.flags().baseConflict().since()).isNotBlank();
    assertThat(t.flags().blocking()).containsExactly("base_conflict");
    assertThat(t.needsYou()).isTrue();
    assertThatThrownBy(() -> tasks.clearFlag("shop", b, "base_conflict", Actor.DEV)).isInstanceOf(PmoOnlyException.class);
    assertThatThrownBy(() -> tasks.clearFlag("shop", b, "file_overlap", Actor.PMO)).hasMessageContaining("Cờ gỡ được");
    assertThat(tasks.clearFlag("shop", b, "base_conflict", Actor.PMO).needsYou()).isFalse();

    assertThatThrownBy(() -> tasks.dependsOn("shop", b, List.of(b), Actor.SA)).hasMessageContaining("mã task khác");
    assertThatThrownBy(() -> tasks.dependsOn("shop", b, List.of("NOPE-1"), Actor.SA)).hasMessageContaining("mã task khác");
    assertThat(tasks.dependsOn("shop", b, List.of(a), Actor.SA).flags().dependsOn()).containsExactly(a);
    assertThat(tasks.detail("shop", b).task().needsYou()).isFalse(); // informs only
    put(a, TaskStatus.WAIT_CONFIRM);
    tasks.transition("shop", a, "done", Actor.PMO);
    assertThat(tasks.detail("shop", b).task().flags().dependsOn()).isEmpty();
    assertThat(Files.readString(folder(b).resolve("history.md"))).contains("D-1 đã Done: gỡ phụ thuộc");

    assertThat(TaskService.withSkipped("# V\n\n## Kết luận\nĐẠT\n", List.of("it")))
        .contains("## Kết luận\nĐẠT", "## Bước đã bỏ qua {#bo-qua}\n\n- it: PMO bỏ qua");
    String twice = TaskService.withSkipped(TaskService.withSkipped("# V\n", List.of("it")), List.of("it", "e2e"));
    assertThat(twice.split("## Bước đã bỏ qua", -1)).hasSize(2);
    assertThat(twice).contains("- e2e:");
  }

  /** FR-115: quality of a month counted from history.md: first-pass verification, PMO refusals, bugs, self-fix, tokens by risk. */
  @Test
  void qualityCountsFromHistory() throws Exception {
    String a = tasks.create("shop", "FEAT", "Q-1", "một", "x").task().id();
    String b = tasks.create("shop", "FEAT", "Q-2", "hai", "x").task().id();
    Files.writeString(folder(a).resolve("history.md"), String.join("\n",
        "- 2026-10-02 10:00 · DEV · Tự kiểm thất bại lần 1/3, Dev tự sửa",
        "- 2026-10-02 11:00 · SA · Chuyển trạng thái verify → implement · bảng CR-04 §7",
        "- 2026-10-02 12:00 · SA · Chuyển trạng thái verify → wait_confirm · bảng CR-04 §7",
        "- 2026-10-02 13:00 · PMO · Chuyển trạng thái wait_confirm → implement · PMO không đồng ý, phân loại: lỗi code → Dev",
        "- 2026-10-03 09:00 · DEV · Trả lời câu #3, token vào 1000 (cache đọc 800), ra 200",
        "- 2026-11-01 09:00 · DEV · Trả lời câu #4, token vào 99999 (cache đọc 0), ra 1", ""));
    Files.writeString(folder(b).resolve("history.md"), String.join("\n",
        "- 2026-10-05 10:00 · SA · Chuyển trạng thái verify → wait_confirm · bảng CR-04 §7",
        "- 2026-10-06 10:00 · PMO · Báo bug bugs/BUG-01.md, mở lại lần 1",
        "- 2026-10-06 11:00 · SA · Trả lời câu #1, token vào 300 (cache đọc 0), ra 100", ""));
    TaskService.Quality q = tasks.quality("shop", "2026-10");
    assertThat(q.tickets()).isEqualTo(2);
    assertThat(q.verified()).isEqualTo(2);
    assertThat(q.firstPass()).isEqualTo(1);
    assertThat(q.pmoRejected()).isEqualTo(1);
    assertThat(q.reopenedForBug()).isEqualTo(1);
    assertThat(q.avgSelfFix()).isEqualTo(0.5);
    assertThat(q.avgTokensByRisk()).containsEntry("STANDARD", 800L); // (1200 + 400) / 2, November excluded
  }

  /** FR-122: rounds per status since the last reopen for "Triển khai ×2", time of the last move; FR-100 blocking list. */
  @Test
  void detailCountsRoundsForTheProgressBar() throws Exception {
    String id = tasks.create("shop", "FEAT", "SHOP-R1", "vòng", "x").task().id();
    Files.writeString(folder(id).resolve("history.md"), String.join("\n",
        "- 2026-10-01 09:00 · SA · Chuyển trạng thái analysis → implement · bảng CR-04 §7",
        "- 2026-10-01 10:00 · PMO · Báo bug bugs/BUG-01.md, mở lại lần 1",
        "- 2026-10-02 09:00 · SA · Chuyển trạng thái ready → implement · bảng CR-04 §7",
        "- 2026-10-02 10:00 · SA · Chuyển trạng thái implement → verify · bảng CR-04 §7",
        "- 2026-10-02 11:00 · SA · Chuyển trạng thái verify → implement · bảng CR-04 §7",
        "- 2026-10-02 12:00 · DEV · Trả lời câu #1, token vào 1 (cache đọc 0), ra 1", ""));
    tasks.block("shop", id, "agent_error", "hết lượt");
    TaskService.Detail d = tasks.detail("shop", id);
    assertThat(d.rounds()).containsEntry("implement", 2).containsEntry("verify", 1);
    assertThat(d.since()).isEqualTo("2026-10-02 11:00");
    assertThat(d.blocking()).containsExactly("agent_error");
  }

  /** D-112: only a closed ticket untouched for 10 days is dormant; a change of its task.md (reopen) shows at once. */
  @Test
  void closedTicketGoesDormantAfterTenDaysUntilReopened() throws Exception {
    tasks.create("shop", "FEAT", "OLD-1", "Cũ", "Việc đã xong");
    Path md = folder("OLD-1").resolve("task.md");
    String open = Files.readString(md).replaceFirst("(?m)^updated: .*$", "updated: \"" + stamp(11) + "\"");
    Files.writeString(md, open);
    assertThat(tasks.list("shop").get(0).dormant()).as("open ticket").isFalse();

    String done = open.replaceFirst("(?m)^status: .*$", "status: \"done\"");
    Files.writeString(md, done.replace(stamp(11), stamp(9)));
    assertThat(tasks.list("shop").get(0).dormant()).as("closed 9 days ago").isFalse();

    Files.writeString(md, done);
    assertThat(tasks.list("shop").get(0).dormant()).isTrue();
    assertThat(tasks.list("shop").get(0).dormant()).as("second read, from the cache").isTrue();

    tasks.reopen("shop", "OLD-1", "bug", "Lỗi lại", Actor.PMO);
    assertThat(tasks.list("shop").get(0).status()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(tasks.list("shop").get(0).dormant()).isFalse();
    assertThat(Files.readString(md)).doesNotContain("dormant");
  }

  private static String stamp(int daysAgo) {
    return java.time.LocalDate.now().minusDays(daysAgo) + " 10:00";
  }
}
