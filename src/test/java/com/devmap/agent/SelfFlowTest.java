package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.config.Project;
import com.devmap.config.SelfConfig;
import com.devmap.rule.QualityGate;
import com.devmap.secret.SecretMasker;
import com.devmap.self.ErrorLog;
import com.devmap.self.FullCheck;
import com.devmap.self.RunningVersion;
import com.devmap.self.SelfRepository;
import com.devmap.self.SelfService;
import com.devmap.self.VersionStore;
import com.devmap.ticket.RiskLevel;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** BRD "devmap tự phát triển", S1: the project shop of the scripted-agent tests plays DevMap itself. */
class SelfFlowTest {

  private static final String ZONE = "src/main/java/com/devmap/rule/Easy.java";
  private static final String PLAIN = "src/main/java/com/devmap/ui/Label.java";
  private static final String TEST = "src/test/java/com/devmap/ui/LabelTest.java";

  @TempDir
  Path tmp;

  private final RoomFlowTest f = new RoomFlowTest();
  private final SecretMasker masker = new SecretMasker();
  private String running;
  private final RunningVersion version = new RunningVersion() {
    @Override
    public Version get() {
      return new Version(running, false, "2026-12-31");
    }
  };
  private SelfRepository repo;
  private FullCheck full;
  private VersionStore versions;
  private SelfService self;
  private Path order;

  @BeforeEach
  void setUp() throws Exception {
    f.tmp = tmp;
    f.setUp();
    order = f.repos.resolve("order-service");
    Path origin = tmp.resolve("origin.git");
    f.git.run(tmp, "init", "--bare", "-q", origin.toString());
    f.git.run(order, "remote", "add", "origin", origin.toString());
    f.git.run(order, "push", "-q", "origin", "--all");
    running = f.git.run(order, "rev-parse", "HEAD").output().strip();
    repo = new SelfRepository(f.home);
    versions = new VersionStore(f.home);
    full = new FullCheck(f.projects, f.tasks, f.dev, f.git, f.rules, f.agents, repo, versions,
        new com.devmap.self.TestEvidence(f.home), Runnable::run);
    self = new SelfService(f.projects, f.tasks, f.dev, f.rules, f.git, f.agents, f.views, f.otherMachine, masker, repo, version, full);
  }

  private void shopIsDevmap(String fullCommand) {
    f.projects.saveSelf("shop", new SelfConfig(null, fullCommand, 2));
  }

  private String coding(String code) {
    String id = f.tasks.create("shop", "MAINT", code, "Đổi nhãn", "Đổi nhãn ở order-service", false, AgentServiceTest.MANUAL).task().id();
    f.tasks.setRepos("shop", id, List.of("order-service"), Actor.PMO);
    f.tasks.transition("shop", id, "analysis", Actor.SA);
    f.tasks.writeDoc("shop", id, "brief.md", RoomFlowTest.brief("Nhãn", "Nhãn rỗng | Hiện gạch ngang | Màn hình trống"), Actor.SA);
    f.tasks.writeDoc("shop", id, "plan.md", "# Plan\n\n- T-1: sửa ở order-service\n", Actor.SA);
    f.tasks.transition("shop", id, "wait_approval", Actor.SA);
    f.tasks.transition("shop", id, "ready", Actor.PMO);
    return id;
  }

  private String implementing(String code, String... files) throws Exception {
    String id = coding(code);
    f.dev.start("shop", id, Actor.DEV);
    for (String file : files) {
      f.devWrote(id, Map.of(file, "class " + Path.of(file).getFileName().toString().replace(".java", "") + " {\n}\n"), false);
    }
    return id;
  }

  private Task task(String id) {
    return f.tasks.detail("shop", id).task();
  }

  // ---------------------------------------------------------------- báo lỗi

  @Test
  @DisplayName("SELF-01 SELF-02 SD-06 SD-07: the draft has log, version, origin, session, no document; masked; no AI")
  void reportAnError() throws Exception {
    String id = coding("ORG-1");
    f.agents.ask("shop", id, "sa", "Đang tới đâu?", false);
    int calls = f.fake.calls.size();
    int devmapTickets = f.projects.list().size();
    new ErrorLog(repo, masker, version).record(new StackOverflowError());
    String now = repo.read().errors().get(0).last();
    Path log = Files.createDirectories(f.home.resolve("logs")).resolve("devmap.log");
    Files.writeString(log, "2020-01-01T00:00:00.000+07:00 INFO dòng cũ\n" + now.replace(' ', 'T')
        + ".000+07:00 ERROR gate lỗi password=Sieu-bi-mat-1\n"
        + "\tat com.devmap.rule.Duplicates.tokens(Duplicates.java:57)\n");
    var draft = self.preview(new SelfService.ReportRequest("shop", id, "POST /api/projects/shop/tasks/ORG-1/dev/gate",
        "Internal Server Error token=ghp_" + "a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6q7R8", now, null));
    assertThat(draft.title()).contains("StackOverflowError");
    assertThat(draft.text()).contains(running.substring(0, 8), "shop/ORG-1", "/dev/gate", "Internal Server Error")
        .containsPattern("Phiên agent gần nhất.*#\\d+ SA");
    assertThat(f.projects.list()).as("a draft creates nothing").hasSize(devmapTickets);
    assertThat(draft.text() + draft.attachment()).as("SD-07: no document of the other project")
        .doesNotContain("T-1: sửa", "Hiện gạch ngang");
    assertThat(draft.attachment()).contains("gate lỗi", "Duplicates.java:57", "\"ticketId\" : \"ORG-1\"").doesNotContain("dòng cũ");
    assertThat(draft.text() + draft.attachment()).doesNotContain("Sieu-bi-mat-1", "ghp_a1B2");
    assertThat(draft.masked()).isPositive();

    // the PMO puts a secret back by hand: still masked in the ticket
    f.projects.create("devmap", tmp.resolve("data"), "#000000", List.of());
    f.projects.saveSelf("devmap", SelfConfig.DEFAULT);
    Task t = self.create(new SelfService.CreateRequest(draft.title(), draft.text() + "\npassword=Sieu-bi-mat-1", draft.attachment(), "shop",
        id, true, null));
    assertThat(t.type()).hasToString("BUG");
    StringBuilder all = new StringBuilder();
    try (var files = Files.walk(f.tasks.folder("devmap", t.id()))) {
      for (Path p : files.filter(Files::isRegularFile).toList()) {
        all.append(Files.readString(p));
      }
    }
    assertThat(all).contains("gate lỗi", "shop/ORG-1").doesNotContain("Sieu-bi-mat-1");
    assertThat(f.fake.calls).hasSize(calls);
    // SD-09
    assertThat(f.views.get("shop", id).blockers()).anyMatch(b -> b.toString().contains("Bị chặn bởi lỗi devmap " + t.id()));
    self.unblock("shop", id);
    assertThat(task(id).checks()).doesNotContainKey(Task.DEVMAP_BUG);
  }

  @Test
  @DisplayName("SELF-03 SD-08 SD-30: the same error 20 times is one line that says 20, no ticket, no AI; ignored until the next build")
  void sameErrorIsCounted() {
    ErrorLog log = new ErrorLog(repo, masker, version);
    for (int i = 0; i < 20; i++) {
      log.record(new IllegalStateException("lần " + i));
    }
    int tickets = f.tasks.list("shop").size();
    assertThat(self.health()).singleElement().satisfies(h -> assertThat(h.count()).isEqualTo(20));
    assertThat(f.tasks.list("shop")).hasSize(tickets);
    assertThat(f.fake.calls).isEmpty();
    self.ignore(self.health().get(0).key());
    assertThat(self.health()).isEmpty();
    running = "0123456789012345678901234567890123456789";
    log.record(repeated());
    assertThat(self.health()).hasSize(1);
  }

  private static RuntimeException repeated() {
    return new IllegalArgumentException("bản sau");
  }

  // ---------------------------------------------------------------- bản sao riêng

  @Test
  @DisplayName("SELF-04 SELF-05 SD-01 SD-02 SD-03: an ordinary project on its own clone; the source and the locked jar stay as they are")
  void ownClone() throws Exception {
    Path source = tmp.resolve("source");
    f.git.cloneRepo(order.toString(), source);
    f.git.run(source, "remote", "set-url", "origin", "https://example.invalid/devmap.git");
    Files.writeString(source.resolve("dang-sua.txt"), "chưa commit");
    Path jar = Files.createDirectories(source.resolve("target")).resolve("devmap.jar");
    Files.writeString(jar, "đang chạy");
    String head = f.git.run(source, "rev-parse", "HEAD").output();
    try (FileChannel open = FileChannel.open(jar, StandardOpenOption.READ, StandardOpenOption.WRITE); FileLock lock = open.lock()) {
      assertThat(lock.isValid()).isTrue();
      Project p = self.register(tmp.resolve("data").toString(), source.toString(), "");
      Path clone = p.config().repos().get(0).dir();
      assertThat(clone).isEqualTo(f.home.resolve("self/devmap"));
      assertThat(f.git.remoteUrl(clone)).isEqualTo("https://example.invalid/devmap.git");
      assertThat(p.config().repos().get(0).services()).singleElement().satisfies(s -> assertThat(s.path()).isEmpty());
      assertThat(f.projects.selfProject()).isEqualTo("devmap");
      assertThat(clone.resolve("dang-sua.txt")).doesNotExist();
      // a build wipes the clone's own target, not the one in use
      Files.createDirectories(clone.resolve("target"));
      assertThat(f.rules.runCommand("devmap", p.config().repos().get(0).name(), "x", "git clean -fdxq", clone, 1).passed()).isTrue();
      assertThat(clone.resolve("target")).doesNotExist();
    }
    assertThat(jar).hasContent("đang chạy");
    assertThat(source.resolve("dang-sua.txt")).exists();
    assertThat(f.git.run(source, "rev-parse", "HEAD").output()).isEqualTo(head);
    assertThat(f.projects.self("shop")).isNull();
    assertThatThrownBy(() -> self.register(tmp.resolve("data").toString(), source.toString(), "")).hasMessageContaining("đã được đăng ký");
  }

  @Test
  @DisplayName("SELF-06: commands of a DevMap gate get a home of their own; a test JVM without one set does not see ~/.devmap")
  void gateHasItsOwnHome() {
    QualityGate.Step before = f.rules.runCommand("shop", "order-service", "x", "java -XshowSettings:properties -version", order, 1);
    String own = order.resolve("target").resolve("gate-home").toString(); // the gate this test may run in has another one
    assertThat(before.output()).doesNotContain(own);
    shopIsDevmap(null);
    QualityGate.Step st = f.rules.runCommand("shop", "order-service", "x", "java -XshowSettings:properties -version", order, 1);
    assertThat(st.passed()).isTrue();
    assertThat(st.output()).contains("devmap.home = " + own);
  }

  @Test
  @DisplayName("SD-04: DevMap is one repo, so one of its tickets at a time is being coded")
  void oneAtATime() throws Exception {
    implementing("ONE-1");
    String free = coding("ONE-2");
    shopIsDevmap(null);
    assertThatThrownBy(() -> f.dev.start("shop", free, Actor.DEV)).hasMessageContaining("ONE-1");
    assertThat(task(free).status()).isEqualTo(TaskStatus.READY);
  }

  // ---------------------------------------------------------------- vùng bảo vệ, test, bộ kiểm đầy đủ

  @Test
  @DisplayName("SELF-07 SELF-10: a protected zone makes the ticket Sửa rủi ro for good, no way around the gate, and asks the PMO once more")
  void protectedZone() throws Exception {
    shopIsDevmap("git --version");
    String id = implementing("ZONE-1", ZONE);
    assertThatThrownBy(() -> f.dev.waiveGate("shop", id, "other", "gấp", Actor.PMO)).hasMessageContaining("vùng bảo vệ");
    assertThatThrownBy(() -> f.tasks.skipStep("shop", id, "unit_test", Actor.PMO)).hasMessageContaining("vùng bảo vệ");
    assertThat(f.dev.gate("shop", id, Actor.DEV)).allMatch(QualityGate.Result::passed);
    f.tasks.setRisk("shop", id, "DEEP", "theo diff", Actor.PMO);
    assertThatThrownBy(() -> f.tasks.setRisk("shop", id, "LIGHT", "cho nhanh", Actor.PMO)).hasMessageContaining("vùng bảo vệ");
    f.put(id, "wait_confirm");
    assertThat(task(id).riskLevel()).isEqualTo(RiskLevel.DEEP);
    full.look("shop", id);
    assertThat(self.review("shop", id).review().protectedFiles()).singleElement().satisfies(p -> assertThat(p.file()).isEqualTo(ZONE));
    assertThatThrownBy(() -> f.dev.confirmPush("shop", id, Actor.PMO)).hasMessageContaining("xác nhận riêng");
    f.dev.confirmPush("shop", id, Actor.PMO, true);
    assertThat(task(id).status()).isEqualTo(TaskStatus.DONE);
    assertThat(f.history(id)).contains("PMO xác nhận riêng phần chạm vùng bảo vệ: " + ZONE);
  }

  @Test
  @DisplayName("SD-16: a diff in a protected zone raises the level by itself, also when the PMO took an earlier raise back")
  void zoneRaisesTheLevel() throws Exception {
    shopIsDevmap("git --version");
    String id = implementing("ZONE-2", "src/main/java/com/devmap/ui/Note.java");
    Path entity = order.resolve("src/main/java/com/devmap/ui/Note.java");
    Files.writeString(entity, "package com.devmap.ui;\n\nimport jakarta.persistence.Entity;\n\n@Entity\nclass Note {\n}\n");
    f.dev.gate("shop", id, Actor.DEV);
    assertThat(f.tasks.transition("shop", id, "verify", Actor.DEV).status()).as("schema: raised once").isEqualTo(TaskStatus.WAIT_APPROVAL);
    f.tasks.transition("shop", id, "implement", Actor.PMO);
    f.tasks.setRisk("shop", id, "STANDARD", "chỉ là ví dụ", Actor.PMO);
    f.devWrote(id, Map.of(ZONE, "class " + Path.of(ZONE).getFileName().toString().replace(".java", "") + " {\n}\n"), false);
    f.dev.gate("shop", id, Actor.DEV);
    Task t = f.tasks.transition("shop", id, "verify", Actor.DEV);
    assertThat(t.riskLevel()).isEqualTo(RiskLevel.DEEP);
    assertThat(t.status()).as("the PMO approves the new level").isEqualTo(TaskStatus.WAIT_APPROVAL);
    assertThat(f.views.get("shop", id).pmoItems().get(0).detail()).contains("vùng bảo vệ");
    f.tasks.transition("shop", id, "implement", Actor.PMO);
    f.dev.gate("shop", id, Actor.DEV);
    assertThat(f.tasks.transition("shop", id, "verify", Actor.DEV).status()).as("asked once").isEqualTo(TaskStatus.VERIFY);
  }

  @Test
  @DisplayName("SELF-09 SD-17: a test switched off needs a reason from Dev, and gate 2 shows both")
  void weakenedTest() throws Exception {
    f.devWrote("x", Map.of(TEST, "class LabelTest {\n  @Test\n  void a() {\n    assertThat(1).isEqualTo(1);\n  }\n}\n"), false);
    f.git.run(order, "add", "-A");
    f.git.run(order, "commit", "-qm", "test");
    f.git.run(order, "push", "-q", "origin", "HEAD");
    shopIsDevmap("git --version");
    String id = coding("TST-1");
    f.dev.start("shop", id, Actor.DEV);
    f.devWrote(id, Map.of(TEST, "class LabelTest {\n  @Disabled\n  @Test\n  void a() {\n    assertThat(1).isEqualTo(1);\n  }\n}\n"), false);
    assertThat(f.dev.gate("shop", id, Actor.DEV)).allMatch(QualityGate.Result::passed);
    assertThatThrownBy(() -> f.tasks.transition("shop", id, "verify", Actor.DEV)).hasMessageContaining("LabelTest.java");
    f.dev.explain("shop", id, "LabelTest.java", "phụ thuộc đồng hồ, sửa ở BUG-9", Actor.DEV);
    f.tasks.transition("shop", id, "verify", Actor.DEV);
    assertThat(self.review("shop", id).review().tests()).singleElement().satisfies(w -> {
      assertThat(w.what()).anyMatch(x -> x.contains("@Disabled"));
      assertThat(w.reason()).contains("BUG-9");
    });
  }

  @Test
  @DisplayName("SD-05 SD-01 SD-03: usual gates; no push before the whole check, in its own folder, passed on this code; else back to Dev")
  void wholeCheck() throws Exception {
    shopIsDevmap("git --version");
    String id = implementing("FULL-1", PLAIN);
    assertThat(f.dev.gate("shop", id, Actor.DEV)).allMatch(QualityGate.Result::passed);
    f.put(id, "wait_confirm");
    assertThatThrownBy(() -> f.dev.confirmPush("shop", id, Actor.PMO)).hasMessageContaining("bộ kiểm đầy đủ");
    f.projects.saveSelf("shop", new SelfConfig(null, "git khong-co-lenh-nay", 1));
    full.look("shop", id);
    assertThat(task(id).status()).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(f.fake.calls).last().satisfies(c -> assertThat(c.prompt()).contains("bộ kiểm đầy đủ", "khong-co-lenh-nay"));
    f.dev.gate("shop", id, Actor.DEV);
    f.put(id, "wait_confirm");
    shopIsDevmap("git --version");
    full.look("shop", id);
    assertThat(f.home.resolve("self/verify").resolve(PLAIN)).exists();
    assertThat(self.review("shop", id).review().fullCheckAt()).isNotNull();
    f.dev.confirmPush("shop", id, Actor.PMO);
    assertThat(task(id).status()).isEqualTo(TaskStatus.DONE);
    assertThat(f.fake.calls.stream().filter(c -> c.prompt().contains("Rà code"))).hasSizeLessThan(2);

    // "Đã xong code" is not "đang chạy ở bản này" until the build that runs has it
    assertThat(self.running("shop", id)).isFalse();
    running = f.git.run(order, "rev-parse", f.tasks.devState("shop", id).commits().get(0)).output().strip();
    assertThat(self.running("shop", id)).isTrue();
  }

  @Test
  @DisplayName("SD-29: at the cost limit no session starts until the PMO lets the ticket go on")
  void costLimit() throws Exception {
    f.projects.saveSelf("shop", new SelfConfig(0.015, null, null));
    String id = implementing("COST-1", PLAIN);
    f.agents.implement("shop", id);
    f.agents.implement("shop", id);
    int calls = f.fake.calls.size();
    assertThatThrownBy(() -> f.agents.implement("shop", id)).hasMessageContaining("mức cảnh báo");
    assertThat(f.fake.calls).hasSize(calls);
    assertThat(task(id).flags().needsPmo()).contains("mức cảnh báo");
    f.agents.clearFlag("shop", id, "needs_pmo");
    f.agents.implement("shop", id);
    assertThat(f.fake.calls.size()).isGreaterThan(calls);
  }
}
