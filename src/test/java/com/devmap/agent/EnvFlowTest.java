package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.env.EnvRepository;
import com.devmap.env.EnvService;
import com.devmap.env.EnvVars;
import com.devmap.env.Need;
import com.devmap.env.RepoEnvironment;
import com.devmap.env.ToolSources;
import com.devmap.env.Toolbox;
import com.devmap.rule.QualityGate;
import com.devmap.rule.Rules;
import com.devmap.ticket.DevState;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** BRD phase 4: the environment of a ticket (BR-29 → BR-35, SYNC-36 → SYNC-38) on the harness of {@link RoomFlowTest}. */
class EnvFlowTest {

  private static final boolean WINDOWS = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");

  @TempDir
  Path tmp;

  private final RoomFlowTest f = new RoomFlowTest();
  private final Map<String, String> keyStore = new HashMap<>();
  private final List<Runnable> later = new ArrayList<>();
  private boolean background;
  private int downloads;
  private String checksum;
  private EnvService env;
  private Toolbox toolbox;

  /** A machine with no JDK, and a publisher whose JDK only says who it is. */
  @BeforeEach
  void setUp() throws Exception {
    f.tmp = tmp;
    f.setUp();
    ToolSources sources = new ToolSources() {
      @Override
      public Archive find(String kind, String version) throws IOException {
        Path zip = zip(tmp.resolve("published-" + version + ".zip"), "jdk-" + version);
        try {
          return new Archive(version + ".0.9", URI.create("https://example.invalid/" + zip.getFileName()), "SHA-256", checksum != null
              ? checksum : HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(zip))));
        } catch (java.security.NoSuchAlgorithmException e) {
          throw new IOException(e);
        }
      }

      @Override
      protected void download(Archive a, Path to) throws IOException {
        downloads++;
        Files.copy(tmp.resolve(to.getFileName()), to);
      }
    };
    toolbox = new Toolbox(f.home, sources, Map.of("PATH", ""));
    EnvRepository repo = new EnvRepository(f.home);
    RepoEnvironment machine = new RepoEnvironment(toolbox, repo, new EnvVars(repo, f.masker) {
      @Override
      protected String load(String project, String repoName, String name) {
        return keyStore.get(name);
      }

      @Override
      protected void store(String project, String repoName, String name, String value) {
        keyStore.put(name, value);
      }
    });
    env = new EnvService(f.tasks, f.rules, f.projects, machine, f.masker, e -> {
      f.publish.publishEvent(e);
      if (e instanceof EnvService.Ready r) {
        f.agents.onEnvironmentReady(r);
      }
    }, true, r -> {
      if (background) {
        later.add(r);
      } else {
        r.run();
      }
    });
    f.rules.environment(machine);
    f.dev.environment(env);
    f.agents.environment(env);
    f.views.environment(env);
  }

  private static Path zip(Path to, String top) throws IOException {
    try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(to))) {
      for (String exe : List.of("java", "javac")) {
        out.putNextEntry(new ZipEntry(top + "/bin/" + exe + (WINDOWS ? ".cmd" : "")));
        out.write((WINDOWS ? "@echo devmap-test-jdk %JAVA_HOME%\r\n" : "#!/bin/sh\necho devmap-test-jdk $JAVA_HOME\n").getBytes());
      }
    }
    return to;
  }

  private void unitTest(String command) {
    Rules r = f.rules.projectDefault("shop");
    f.rules.saveDefault("shop", new Rules("maven", r.git(),
        new Rules.Quality(false, true, List.of("git status"), true, command, false, "", 2),
        r.scope()));
  }

  /** Approved by the PMO; auto: Dev starts by itself once it is Ready. */
  private String approved(String code, boolean auto) {
    String id = f.tasks.create("shop", "FEAT", code, "Hoàn tiền", "Hoàn tiền khi huỷ đơn", false,
        auto ? DevState.Options.NONE : AgentServiceTest.MANUAL).task().id();
    f.tasks.setRepos("shop", id, List.of("order-service"), Actor.PMO);
    f.tasks.transition("shop", id, "analysis", Actor.SA);
    f.tasks.writeDoc("shop", id, "brief.md", RoomFlowTest.brief("Hoàn tiền", "Bấm hai lần | Hoàn một lần | Hoàn đôi"), Actor.SA);
    f.tasks.writeDoc("shop", id, "plan.md", RoomFlowTest.PLAN, Actor.SA);
    f.tasks.transition("shop", id, "wait_approval", Actor.SA);
    f.tasks.transition("shop", id, "ready", Actor.PMO);
    return id;
  }

  private EnvService.Card installAll(String id) {
    return env.install("shop", id, new EnvService.Approval(env.card("shop", id).needs().stream().map(Need::key).toList(), null, null));
  }

  private Task.Block flag(String id) {
    return f.flags(id).envUnavailable();
  }

  /** A command nobody runs through DevMap's gate. */
  private static String plain(List<String> command) throws IOException {
    return new String(new ProcessBuilder(command).redirectErrorStream(true).start().getInputStream().readAllBytes());
  }

  private List<String> toolFolder() throws IOException {
    if (!Files.isDirectory(toolbox.folder())) {
      return List.of();
    }
    try (Stream<Path> all = Files.list(toolbox.folder())) {
      return all.map(p -> p.getFileName().toString()).sorted().toList();
    }
  }

  @Test
  @DisplayName("SYNC-36 BR-29 BR-33 no JDK: Dev waits, one approval installs it, only the gate runs with it, the machine stays as it was")
  void oneApprovalAndTheTicketGoesOn() throws Exception {
    String id = approved("E-36", true);
    assertThat(f.fake.calls).as("no Dev session without the environment").isEmpty();
    assertThat(flag(id).reason()).contains("JDK 17", "order-service/pom.xml: java.version");
    assertThat(f.views.get("shop", id).pmoItems()).extracting(i -> i.kind()).containsExactly("env");
    Need need = env.card("shop", id).needs().get(0);
    assertThat(need.source()).contains("adoptium.net");
    assertThat(need.place()).isEqualTo(f.home.resolve("tools").toString());

    f.fake.scripts.add(c -> {
      List<QualityGate.Result> gate = f.dev.gate("shop", id, Actor.DEV);
      assertThat(gate).allMatch(QualityGate.Result::passed);
      assertThat(gate.get(0).steps()).anySatisfy(st -> assertThat(st.output()).contains("devmap-test-jdk", "jdk-17.0.9"));
      return "ok";
    });
    Map<String, String> machine = Map.copyOf(new ProcessBuilder().environment());
    installAll(id);
    assertThat(new ProcessBuilder().environment()).isEqualTo(machine);
    assertThat(plain(WINDOWS ? List.of("cmd", "/c", "set") : List.of("env"))).doesNotContain(toolbox.folder().toString());
    assertThat(flag(id)).isNull();
    assertThat(f.fake.calls).as("no further click").hasSize(1);
    assertThat(f.status(id)).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(toolFolder()).containsExactly("jdk-17.0.9");
    assertThat(f.history(id)).contains("Đã cài JDK 17 vào", "PMO duyệt");
    assertThat(f.views.violations("shop")).isEmpty();
  }

  @Test
  @DisplayName("SYNC-37 the ticket is finished while its environment installs: the install ends cleanly, no session opens")
  void finishWhileInstalling() throws Exception {
    String id = approved("E-37", true);
    background = true;
    installAll(id);
    assertThat(f.views.get("shop", id).waitingReason()).isEqualTo("Đang cài JDK 17");
    assertThat(f.views.get("shop", id).pmoItems()).isEmpty();
    assertThat(f.views.violations("shop")).isEmpty();
    f.agents.finish("shop", id, "không cần nữa");
    later.forEach(Runnable::run);
    assertThat(f.status(id)).isEqualTo(TaskStatus.DONE);
    assertThat(env.installing("shop", id)).isNull();
    assertThat(f.agents.chat("shop", id).messages()).as("only the read-only review of BR-14").noneMatch(m -> m.from().equals("DEV"));
    assertThat(toolFolder()).noneMatch(n -> n.startsWith(".partial"));
    assertThat(f.views.violations("shop")).isEmpty();
  }

  @Test
  @DisplayName("SYNC-38 two tickets miss the same tool: one download, both go on")
  void oneInstallForTwoTickets() throws Exception {
    String a = approved("E-38A", false);
    String b = approved("E-38B", false);
    assertThatThrownBy(() -> f.agents.implement("shop", a)).hasMessageContaining("JDK 17");
    assertThatThrownBy(() -> f.agents.implement("shop", b)).hasMessageContaining("JDK 17");
    background = true;
    installAll(a);
    installAll(b);
    assertThatThrownBy(() -> installAll(a)).hasMessageContaining("Đang cài");
    background = false;
    later.forEach(Runnable::run);
    assertThat(downloads).isEqualTo(1);
    assertThat(flag(a)).isNull();
    assertThat(flag(b)).isNull();
    assertThat(f.fake.calls).isNotEmpty();
  }

  @Test
  @DisplayName("BR-31 BR-28 Bỏ qua gate: Dev starts, DevMap's own checks still run, the result is Chưa kiểm")
  void skipIsUnchecked() {
    String id = approved("E-31", true);
    f.fake.scripts.add(c -> {
      assertThat(f.dev.gate("shop", id, Actor.DEV)).allMatch(QualityGate.Result::passed);
      return "ok";
    });
    env.skip("shop", id);
    assertThat(f.fake.calls).hasSize(1);
    assertThat(f.tasks.detail("shop", id).task().checks()).containsEntry(Task.GATE_UNCHECKED, "thiếu môi trường: JDK 17");
    assertThat(f.tasks.readDoc("shop", id, "brief.md").content()).contains("[Chưa kiểm](evidence/").doesNotContain("[Đạt]");
    assertThat(f.views.get("shop", id).gateResult()).isEqualTo("unchecked");
  }

  @Test
  @DisplayName("BR-30 the project names no version: the PMO is asked, nothing is installed before the answer")
  void unknownVersionIsAsked() throws Exception {
    Path pom = f.repos.resolve("order-service/pom.xml");
    Files.writeString(pom, Files.readString(pom).replaceFirst("<properties>.*</properties>", ""));
    String id = approved("E-30", true);
    Need need = env.card("shop", id).needs().get(0);
    assertThat(need.version()).isNull();
    installAll(id);
    assertThat(downloads).isZero();
    f.git.run(f.repos.resolve("order-service"), "checkout", "--", "pom.xml"); // Dev needs a clean repo; the answer stays valid
    Files.writeString(pom, Files.readString(pom).replaceFirst("<properties>.*</properties>", ""));
    f.git.run(f.repos.resolve("order-service"), "commit", "-qam", "no java version");
    assertThatThrownBy(() -> env.install("shop", id, new EnvService.Approval(List.of(need.key()),
        Map.of("order-service:jdk", "21; rm"), null)))
        .hasMessageContaining("phải là số");
    env.install("shop", id, new EnvService.Approval(List.of(need.key()), Map.of("order-service:jdk", "21"), null));
    assertThat(toolFolder()).containsExactly("jdk-21.0.9");
    assertThat(flag(id)).isNull();
  }

  @Test
  @DisplayName("BR-35 a download that does not match its checksum leaves nothing, the working tool stays, the card says why")
  void brokenInstallLeavesNothing() throws Exception {
    Files.createDirectories(toolbox.folder().resolve("jdk-11.0.1/bin"));
    Files.writeString(toolbox.folder().resolve("jdk-11.0.1/bin/javac" + (WINDOWS ? ".cmd" : "")), "");
    String id = approved("E-35", true);
    checksum = "00";
    installAll(id);
    assertThat(toolFolder()).containsExactly("jdk-11.0.1");
    assertThat(env.card("shop", id).error()).contains("Checksum", "Tự làm");
    assertThat(flag(id)).isNotNull();
    assertThat(f.fake.calls).isEmpty();
    checksum = null;
    installAll(id);
    assertThat(toolFolder()).containsExactly("jdk-11.0.1", "jdk-17.0.9");
    assertThat(env.card("shop", id).error()).isNull();
  }

  @Test
  @DisplayName("BR-34 the value of a variable reaches the test run and nothing else")
  void valuesStayHidden() throws Exception {
    String value = "s3cr3t-Test-Pass";
    Files.createDirectories(f.repos.resolve("order-service/src/test/resources"));
    Files.writeString(f.repos.resolve("order-service/src/test/resources/application.yml"), "password: ${DB_PASSWORD}\n");
    f.git.run(f.repos.resolve("order-service"), "add", ".");
    f.git.run(f.repos.resolve("order-service"), "commit", "-qm", "test config");
    unitTest(WINDOWS ? "echo seen %DB_PASSWORD% & exit 1" : "echo seen $DB_PASSWORD; exit 1");
    String id = approved("E-34", true);
    Need need = env.card("shop", id).needs().get(0);
    assertThat(need.kind()).isEqualTo("var");
    f.fake.scripts.add(c -> {
      String out = f.tool(c, "run_quality_gate", Map.of());
      assertThat(out).contains("seen [MASKED_ENV]").doesNotContain(value);
      f.tool(c, "write_ticket_doc", Map.of("name", "summary.md", "content", "# x\n\nmật khẩu là " + value));
      return "Giá trị là " + value;
    });
    env.install("shop", id, new EnvService.Approval(List.of(need.key()), null, Map.of(need.key(), value)));
    assertThat(f.fake.calls).hasSize(1);
    assertThat(keyStore).containsEntry("DB_PASSWORD", value);
    for (Path root : List.of(tmp.resolve("data"), f.home, f.repos)) {
      try (Stream<Path> all = Files.walk(root)) {
        assertThat(all.filter(Files::isRegularFile).filter(p -> !p.toString().contains(".git")).toList())
            .noneSatisfy(p -> assertThat(new String(Files.readAllBytes(p))).contains(value));
      }
    }
    assertThat(f.agents.chat("shop", id).messages()).noneSatisfy(m -> assertThat(m.toString()).contains(value));
  }

  @Test
  @DisplayName("BR-29 a variable only the test run shows to be missing: no self-fix attempt of Dev, the card asks for it")
  void gateTeachesWhatIsMissing() {
    unitTest("echo Could not resolve placeholder 'PAY_KEY' && exit 1");
    String id = approved("E-29", false);
    f.fake.scripts.add(c -> {
      assertThat(f.tool(c, "run_quality_gate", Map.of())).contains("Không sửa code vì lỗi này");
      return "ok";
    });
    f.agents.implement("shop", id);
    assertThat(f.tasks.detail("shop", id).task().selfFixAttempts()).isZero();
    assertThat(flag(id).reason()).contains("PAY_KEY");
    assertThat(env.card("shop", id).needs()).extracting(Need::name).containsExactly("PAY_KEY");
  }

  @Test
  @DisplayName("BR-32 no agent has a tool that installs anything")
  void agentsCannotInstall() {
    unitTest("git --version");
    String id = approved("E-32", false);
    f.fake.scripts.add(c -> {
      for (String name : List.of("install", "env_install", "install_tool")) {
        assertThat(f.tool(c, name, Map.of("name", "jdk"))).startsWith("ERR");
      }
      return "ok";
    });
    f.agents.implement("shop", id);
    assertThat(f.fake.calls).hasSize(1);
  }
}
