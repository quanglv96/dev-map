package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.config.SelfConfig;
import com.devmap.config.WorkspaceRepository;
import com.devmap.launcher.Launcher;
import com.devmap.secret.SecretMasker;
import com.devmap.self.FullCheck;
import com.devmap.self.RunningVersion;
import com.devmap.self.SelfRepository;
import com.devmap.self.TrialService;
import com.devmap.self.UpdateService;
import com.devmap.self.VersionStore;
import com.devmap.sync.DataRepo;
import com.devmap.sync.SyncService;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import com.devmap.view.Recovery;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** BRD "devmap tự phát triển", S2, the side of the running DevMap; the switch itself is in LauncherTest. The project shop plays DevMap. */
class SelfUpdateTest {

  @TempDir
  Path tmp;

  private final RoomFlowTest f = new RoomFlowTest();
  private final AtomicInteger left = new AtomicInteger();
  private String running;
  private String next;
  private Path order;
  private SelfRepository repo;
  private VersionStore versions;
  private SyncService sync;
  private UpdateService updates;
  private FullCheck full;

  @BeforeEach
  void setUp() throws Exception {
    f.tmp = tmp;
    f.setUp();
    order = f.repos.resolve("order-service");
    f.git.run(order, "checkout", "-q", "test"); // the base branch
    running = f.git.run(order, "rev-parse", "HEAD").output().strip();
    Files.writeString(order.resolve("README.md"), "bản sau\n");
    f.git.run(order, "add", "-A");
    f.git.run(order, "commit", "-q", "-m", "Sửa nhãn");
    next = f.git.run(order, "rev-parse", "HEAD").output().strip();
    f.projects.saveSelf("shop", new SelfConfig(null, "git --version", 2));
    repo = new SelfRepository(f.home);
    versions = new VersionStore(f.home);
    Path jar = Files.writeString(tmp.resolve("devmap.jar"), "jar");
    versions.add("old", jar, running, null);
    versions.add("new", jar, next, "S-1");
    System.setProperty("devmap.launcher", "launcher.jar");
    System.setProperty("devmap.version", "old");
    connect();
  }

  @AfterEach
  void tearDown() {
    List.of("devmap.launcher", "devmap.version", "devmap.trying").forEach(System::clearProperty);
  }

  private volatile boolean syncing;

  private void connect() {
    SecretMasker masker = new SecretMasker();
    RunningVersion version = new RunningVersion() {
      @Override
      public Version get() {
        return new Version(running, false, null);
      }
    };
    sync = new SyncService(new WorkspaceRepository(f.home), f.projects, masker, new DataRepo(f.git), e -> { }) {
      @Override
      public boolean syncing(String project) {
        return syncing;
      }
    };
    full = new FullCheck(f.projects, f.tasks, f.dev, f.git, f.rules, f.agents, repo, versions,
        new com.devmap.self.TestEvidence(f.home), Runnable::run);
    updates = new UpdateService(f.projects, f.tasks, f.dev, f.agents, f.sync, f.rules, f.graphs, sync, f.views, f.git, versions,
        new TrialService(versions, repo, f.git), full, version, repo, masker);
    updates.onLeave(left::incrementAndGet);
  }

  @Test
  @DisplayName("SD-23: a gate, a push or a sync under way holds the update back as a session does")
  void otherWorkIsWaitedFor() throws Exception {
    syncing = true;
    assertThat(updates.update("new", false, false).busy()).containsExactly("shop: đang đồng bộ");
    syncing = false;

    boolean windows = System.getProperty("os.name").startsWith("Windows");
    Thread gate = new Thread(() -> f.rules.runCommand("shop", "order-service", "x", windows ? "ping -n 6 127.0.0.1" : "sleep 5", order, 1));
    gate.start();
    for (int i = 0; i < 100 && f.rules.runningCount() == 0; i++) {
      Thread.sleep(20);
    }
    assertThat(updates.update("new", false, false).busy()).singleElement().asString().contains("quality gate");
    gate.join(30_000);

    String id = f.implementing("U-23");
    f.put(id, "wait_confirm");
    java.util.concurrent.CountDownLatch held = new java.util.concurrent.CountDownLatch(1);
    java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
    Thread lock = new Thread(() -> {
      synchronized (f.dev) { // git work of another ticket: the push is announced and waits
        held.countDown();
        StateFlowTest.await(go);
      }
    });
    lock.start();
    StateFlowTest.await(held);
    Thread push = new Thread(() -> {
      try {
        f.dev.confirmPush("shop", id, Actor.PMO);
      } catch (RuntimeException e) {
        // nothing to push: only that it was under way counts here
      }
    });
    push.start();
    for (int i = 0; i < 200 && !f.dev.pushing("shop", id); i++) {
      Thread.sleep(10);
    }
    List<String> busy = updates.update("new", false, false).busy();
    go.countDown();
    push.join(30_000);
    assertThat(busy).containsExactly("shop/" + id + ": đang push");
    assertThat(left).as("never left").hasValue(0);
    assertThat(file(Launcher.REQUEST)).isEmpty();
  }

  @Test
  @DisplayName("SD-24: the data cannot be backed up: no switch, and DevMap works on")
  void noBackupNoSwitch() throws Exception {
    String id = f.implementing("U-24");
    Files.writeString(f.home.resolve("backups"), "a file where the folder should be");
    assertThatThrownBy(() -> updates.update("new", false, false)).hasMessageContaining("Không sao lưu được");
    assertThat(left).hasValue(0);
    assertThat(file(Launcher.REQUEST)).isEmpty();
    f.agents.answer("shop", id, "dev", "Làm tiếp", false, true);
    assertThat(f.fake.calls).hasSize(1);
  }

  private Properties file(String name) throws Exception {
    Properties p = new Properties();
    Path at = f.home.resolve("versions").resolve(name);
    if (Files.exists(at)) {
      try (var in = Files.newBufferedReader(at)) {
        p.load(in);
      }
    }
    return p;
  }

  private void launcherSays(String... kv) throws Exception {
    Properties p = new Properties();
    for (int i = 0; i < kv.length; i += 2) {
      p.setProperty(kv[i], kv[i + 1]);
    }
    Launcher.save(f.home.resolve("versions").resolve(Launcher.STATE), p);
  }

  @Test
  @DisplayName("SELF-12 SD-23 SD-24: a session is not cut, the PMO sees it; idle: nothing new opens, data is backed up, then it switches")
  void busy() throws Exception {
    String id = f.implementing("U-12");
    f.fake.scripts.add(call -> {
      UpdateService.Started now = updates.update("new", false, false);
      assertThat(now.started()).isFalse();
      assertThat(now.busy()).singleElement().asString().contains("shop/" + id);
      assertThat(updates.update("new", true, false).started()).isFalse();
      assertThat(updates.overview().waiting()).isEqualTo("new");
      assertThat(updates.whenIdle()).isFalse();
      assertThat(left).hasValue(0);
      return "xong";
    });
    f.agents.answer("shop", id, "dev", "Làm tiếp", false, true);
    int calls = f.fake.calls.size();
    assertThatThrownBy(() -> f.agents.answer("shop", id, "dev", "Thêm nữa", false, true)).hasMessageContaining("tự chạy sau khi cập nhật");
    assertThat(f.fake.calls).hasSize(calls);
    assertThat(updates.whenIdle()).isTrue();
    assertThat(left).hasValue(1);
    assertThat(file(Launcher.REQUEST)).containsEntry("to", "new").containsEntry("tickets.shop", "1").containsKey("inv.shop");
    try (var kept = Files.walk(f.home.resolve("backups"))) {
      assertThat(kept.map(p -> p.getFileName().toString())).contains("shop.zip", "workspaces.yml");
    }

    // what was asked for meanwhile starts in the build that comes up
    restart().recover("shop");
    assertThat(f.fake.calls).hasSize(calls + 1);
  }

  private Recovery restart() {
    f.agents = new AgentService(f.tasks, f.dev, f.graphs, f.git, f.projects, f.context, f.tools, f.fake, new ChatRepository(), f.masker,
        f.publish, new org.springframework.mock.env.MockEnvironment(), f.home, Runnable::run);
    f.mcp = new McpServer(f.agents, f.tools);
    f.sync = new com.devmap.orchestration.Orchestrator(f.tasks, f.proposals, f.agents, f.dev, f.projects,
        new com.devmap.orchestration.EventRepository(), Runnable::run);
    f.connect();
    connect();
    return new Recovery(f.projects, f.tasks, f.agents, f.sync, f.views, f.otherMachine);
  }

  @Test
  @DisplayName("SELF-12: called off, everything held goes on at once")
  void calledOff() throws Exception {
    String id = f.implementing("U-12B");
    f.fake.scripts.add(call -> {
      updates.update("new", true, false);
      return "xong";
    });
    f.agents.answer("shop", id, "dev", "Làm tiếp", false, true);
    assertThatThrownBy(() -> f.agents.answer("shop", id, "dev", "Thêm nữa", false, true)).hasMessageContaining("chưa mở phiên mới");
    int calls = f.fake.calls.size();
    updates.cancel();
    for (int i = 0; i < 50 && f.fake.calls.size() == calls; i++) {
      Thread.sleep(100); // the schedule runs on its own timer
    }
    assertThat(f.fake.calls).hasSize(calls + 1);
    assertThat(updates.whenIdle()).isTrue();
    assertThat(left).hasValue(0);
  }

  @Test
  @DisplayName("SELF-13 SD-23: two tickets in the queue are still two, in the same order, after the update")
  void queue() throws Exception {
    String a = f.implementing("U-13A");
    String b = ready("U-13B", "payment-service");
    String c = ready("U-13C", "notification-service");
    f.tasks.reorderQueue("shop", List.of(c, b));
    f.fake.scripts.add(call -> {
      updates.update("new", true, false);
      return "xong";
    });
    Files.createDirectories(f.home.resolve("runtime"));
    Files.writeString(f.home.resolve("runtime/shop.json"),
        "{\"queue\":{\"on\":true,\"auto\":false,\"current\":\"" + a + "\",\"skipped\":[]}}");
    f.agents.restore("shop");
    f.agents.goOn("shop");
    assertThat(f.fake.calls).as("only the one that was running").hasSize(1);
    assertThat(updates.whenIdle()).isTrue();
    assertThat(f.tasks.queue("shop")).extracting(t -> t.id()).containsExactly(c, b);
    restart().recover("shop");
    assertThat(f.fake.calls.stream().skip(1).map(x -> List.of(a, b, c).stream().filter(x.prompt()::contains).findFirst().orElse(""))
        .distinct().filter(x -> !x.equals(a))).containsExactly(c, b);
  }

  private String ready(String code, String service) {
    String id = f.tasks.create("shop", "FEAT", code, code, code, false, AgentServiceTest.MANUAL).task().id();
    f.tasks.setRepos("shop", id, List.of(service), Actor.PMO);
    f.tasks.transition("shop", id, "analysis", Actor.SA);
    f.tasks.writeDoc("shop", id, "plan.md", "# Plan\n\n- Bước 1: sửa " + id.replace("-", "") + ".java\n", Actor.SA);
    f.tasks.transition("shop", id, "wait_approval", Actor.SA);
    f.tasks.transition("shop", id, "ready", Actor.PMO);
    return id;
  }

  @Test
  @DisplayName("SELF-14: the build was taken back: its ticket is open again with reason and masked log, once, and no agent starts")
  void reopened() throws Exception {
    String id = f.implementing("U-14");
    Path origin = tmp.resolve("origin.git");
    f.git.run(tmp, "init", "--bare", "-q", origin.toString());
    f.git.run(order, "remote", "add", "origin", origin.toString());
    f.git.run(order, "push", "-q", "origin", "--all");
    f.devWrote(id, Map.of("src/main/java/com/devmap/ui/Label.java", "class Label {\n}\n"), false);
    f.dev.gate("shop", id, Actor.DEV);
    f.put(id, "wait_confirm");
    full.look("shop", id);
    f.dev.confirmPush("shop", id, Actor.PMO);
    List<String> commits = f.tasks.devState("shop", id).commits();
    next = f.git.run(order, "rev-parse", commits.get(commits.size() - 1)).output().strip();
    versions.add("new", null, next, id);
    launcherSays("current", "old", "failed", "new", "failed_at", "2026-12-31 10:00:00", "failed_why", "không khởi động được",
        "failed_log", "Lỗi cố ý password=Sieu-bi-mat-1");
    int calls = f.fake.calls.size();
    sync.start();
    assertThat(updates.afterFailure()).isTrue();
    assertThat(f.status(id)).isNotEqualTo(TaskStatus.DONE);
    assertThat(Files.readString(f.tasks.folder("shop", id).resolve("bugs/BUG-01.md"))).contains("không khởi động được", "Lỗi cố ý")
        .doesNotContain("Sieu-bi-mat-1");
    assertThat(f.fake.calls).hasSize(calls);
    f.put(id, "done");
    assertThat(updates.afterFailure()).isTrue();
    assertThat(f.status(id)).as("told once").isEqualTo(TaskStatus.DONE);
  }

  @Test
  @DisplayName("SELF-15: the health answer counts readable tickets and names a project that cannot be read; a tried build starts nothing")
  void health() throws Exception {
    f.implementing("U-15");
    assertThat(updates.check("shop")).isEqualTo("shop 1 0\n");
    System.setProperty("devmap.trying", "true");
    AtomicInteger started = new AtomicInteger();
    updates.work(started::incrementAndGet);
    assertThat(updates.check("shop")).isEqualTo("shop 1 0\n");
    assertThat(started).hasValue(0);
    updates.accept();
    updates.accept();
    assertThat(started).hasValue(1);
    Files.writeString(tmp.resolve("data/shop/config.yml"), "repos: [");
    assertThat(updates.check("shop")).startsWith("! shop ");
  }

  @Test
  @DisplayName("SELF-18 SD-26: fields a newer build added are ignored, not fatal, and the tickets stay readable")
  void newerFields() throws Exception {
    String id = f.implementing("U-18");
    f.agents.answer("shop", id, "dev", "Làm tiếp", false, true);
    Path folder = f.tasks.folder("shop", id);
    try (var files = Files.walk(folder)) {
      for (Path p : files.filter(x -> x.toString().endsWith(".json")).toList()) {
        Files.writeString(p, Files.readString(p).replaceFirst("\\{", "{\"tuBanSau\": {\"x\": 1}, "));
      }
    }
    Path yml = tmp.resolve("data/shop/config.yml");
    Files.writeString(yml, Files.readString(yml) + "tu_ban_sau: 1\n");
    restart();
    assertThat(f.tasks.detail("shop", id).task().id()).isEqualTo(id);
    assertThat(f.agents.chat("shop", id).messages()).isNotEmpty();
    assertThat(updates.check("shop")).startsWith("shop 1 ");
  }

  @Test
  @DisplayName("SD-28: data of a newer format is view-only here, with the way out; the current format is not")
  void newerFormat() throws Exception {
    assertThat(sync.readOnly("shop")).isFalse();
    f.projects.stampFormat("shop");
    assertThat(tmp.resolve("data/shop/format.yml")).as("nothing to say about the first format").doesNotExist();
    Files.writeString(tmp.resolve("data/shop/format.yml"), "format: 99\n");
    assertThat(sync.readOnly("shop")).isTrue();
    assertThat(sync.whyReadOnly("shop")).contains("Cập nhật devmap ở máy này");
    assertThatThrownBy(() -> sync.takeOver("shop")).hasMessageContaining("mới hơn");
  }

  @Test
  @DisplayName("SD-26, BRD §9.2: protected zones and pages are tried first, unreadable data is agreed to apart, going back needs neither")
  void conditions() throws Exception {
    assertThat(updates.overview().versions()).filteredOn(v -> v.id().equals("new")).singleElement().satisfies(v -> {
      assertThat(v.changes()).singleElement().asString().contains("Sửa nhãn");
      assertThat(v.needsTrial()).isNull();
    });
    Path page = order.resolve("src/main/resources/static/index.html");
    Files.createDirectories(page.getParent());
    Files.writeString(page, "x");
    f.git.run(order, "add", "-A");
    f.git.run(order, "commit", "-q", "-m", "Trang");
    versions.add("ui", tmp.resolve("devmap.jar"), f.git.run(order, "rev-parse", "HEAD").output().strip(), null);
    assertThatThrownBy(() -> updates.update("ui", false, false)).hasMessageContaining("Phải mở bản thử");
    repo.update(s -> new SelfRepository.State(s.errors(), s.ignored(), new TreeMap<>(Map.of("ui", new TrialService.Result("hôm nay",
        "shop: lạ"))), s.seenFailure()));
    assertThatThrownBy(() -> updates.update("ui", false, false)).hasMessageContaining("quay lại sẽ mất thay đổi");
    versions.add("branch", tmp.resolve("devmap.jar"), null, "S-9");
    assertThatThrownBy(() -> updates.update("branch", false, false)).hasMessageContaining("nhánh nền");
    System.clearProperty("devmap.launcher");
    assertThatThrownBy(() -> updates.update("new", false, false)).hasMessageContaining("setup.cmd");
    System.setProperty("devmap.launcher", "launcher.jar");
    launcherSays("current", "old", "previous", "branch");
    assertThat(updates.update("branch", false, false).started()).isTrue();
    assertThat(left).hasValue(1);
  }

  @Test
  @DisplayName("SD-22: the base branch is checked and built once per code; SD-27: five versions kept, never the one to go back to")
  void store() throws Exception {
    String jar = "sh -c \"mkdir -p target && echo x > target/devmap.jar\"";
    f.projects.saveSelf("shop", new SelfConfig(null, jar, 2));
    f.git.run(order, "remote", "add", "origin", order.toString());
    updates.prepare();
    assertThat(updates.overview().prepareError()).isNull();
    String id = VersionStore.id(f.git.tree(order, next));
    assertThat(versions.get(id).commit()).isEqualTo(next);
    launcherSays("current", id, "previous", "old");
    for (int i = 0; i < 7; i++) {
      versions.add("v" + i, tmp.resolve("devmap.jar"), next, null);
    }
    assertThat(versions.list()).extracting(VersionStore.Version::id).contains(id, "old").hasSizeBetween(5, 8);
  }
}
