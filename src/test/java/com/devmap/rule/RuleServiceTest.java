package com.devmap.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.SampleRepos;
import com.devmap.config.ProjectRepository;
import com.devmap.config.ProjectService;
import com.devmap.config.ProjectService.RepoInput;
import com.devmap.config.ServiceDetector;
import com.devmap.config.WorkspaceRepository;
import com.devmap.git.GitService;
import com.devmap.secret.SecretMasker;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RuleServiceTest {

  @TempDir
  Path tmp;

  RuleService rules;
  ProjectService projects;
  Path repos;
  Path data;

  @BeforeEach
  void setUp() throws Exception {
    repos = SampleRepos.create(tmp.resolve("repos"));
    projects = new ProjectService(new WorkspaceRepository(tmp.resolve("home")), new ProjectRepository(),
        new ServiceDetector(), new GitService());
    projects.create("shop", tmp.resolve("data"), "#ff8800", List.of(
        new RepoInput(repos.resolve("order-service").toString(), "test"),
        new RepoInput(repos.resolve("payment-service").toString(), "main")));
    rules = new RuleService(projects, new RuleRepository(), new QualityGate());
    data = tmp.resolve("data/shop");
  }

  /** FR-29: preset by service kind ← project default ← service file; files keep only the differences. */
  @Test
  void serviceRulesInheritProjectDefault() throws Exception {
    Rules order = rules.effective("shop", "order-service");
    assertThat(order.preset()).isEqualTo("maven");
    assertThat(order.quality().unitTestCommand()).isEqualTo("mvn -q test");
    assertThat(order.quality().layering()).isTrue();

    Rules def = rules.projectDefault("shop");
    rules.saveDefault("shop", new Rules(null, new Rules.Git("[{code}] {message}", List.of("main", "prod")),
        def.quality(), new Rules.Scope(List.of("legacy/"), def.scope().schemaPaths(), def.scope().dependencyFiles())));
    assertThat(Files.readString(data.resolve("rules/_default.devrules.yml"))).contains("legacy/", "prod").doesNotContain("schema_paths");

    order = rules.effective("shop", "order-service");
    Rules.Quality q = order.quality();
    rules.saveService("shop", "order-service", new Rules("maven", order.git(), new Rules.Quality(q.layering(), q.staticAnalysis(),
        q.staticCommands(), true, "mvn -q -Pfast test", q.integrationTest(), q.integrationTestCommand(), 5), order.scope()));
    String stored = Files.readString(data.resolve("rules/order-service.devrules.yml"));
    assertThat(stored).contains("mvn -q -Pfast test", "timeout_minutes: 5").doesNotContain("layering", "preset");

    order = rules.effective("shop", "order-service");
    assertThat(order.quality().unitTestCommand()).isEqualTo("mvn -q -Pfast test");
    assertThat(order.scope().forbiddenPaths()).containsExactly("legacy/");
    assertThat(rules.effective("shop", "payment-service").quality().unitTestCommand()).isEqualTo("mvn -q test");
    assertThat(rules.view("shop").overridden()).containsEntry("order-service", true).containsEntry("payment-service", false);

    rules.resetService("shop", "order-service");
    assertThat(rules.effective("shop", "order-service").quality().unitTestCommand()).isEqualTo("mvn -q test");
    assertThat(rules.commitMessage("shop", "NYX-1", "add refund")).isEqualTo("[NYX-1] add refund");
  }

  /** A repo added while empty was saved with no service: its build file found later still picks the preset and gate commands. */
  @Test
  void repoSavedWithoutServicesIsDetectedAgain() throws Exception {
    Path cfg = data.resolve("config.yml");
    String yml = Files.readString(cfg);
    String noServices = yml.replaceAll("services:\\R  - name: order-service\\R    path: \"\"\\R    kind: maven", "services: []");
    assertThat(noServices).isNotEqualTo(yml);
    Files.writeString(cfg, noServices);
    Rules order = rules.effective("shop", "order-service");
    assertThat(order.preset()).isEqualTo("maven");
    assertThat(order.quality().unitTestCommand()).isEqualTo("mvn -q test");
  }

  /** FR-30: base branches are always protected, on top of the configured list. */
  @Test
  void protectedBranchesAlwaysIncludeBaseBranches() {
    Rules def = rules.projectDefault("shop");
    rules.saveDefault("shop", new Rules(null, new Rules.Git("{code}: {message}", List.of("release/*")), def.quality(), def.scope()));
    assertThat(rules.protectedBranches("shop")).containsExactly("release/*", "test", "main");
    assertThat(rules.isProtected("shop", "test")).isTrue();
    assertThat(rules.isProtected("shop", "release/1.2")).isTrue();
    assertThat(rules.isProtected("shop", "feature/NYX-1-refund")).isFalse();
    assertThatThrownBy(() -> rules.saveDefault("shop", new Rules(null, new Rules.Git("{message}", List.of()), def.quality(), def.scope())))
        .hasMessageContaining("{code}");
  }

  /** FR-32: forbidden folders, DB schema and dependency changes are told apart per service. */
  @Test
  void scopeSortsChangedFiles() {
    Rules def = rules.projectDefault("shop");
    rules.saveDefault("shop", new Rules(null, def.git(), def.quality(),
        new Rules.Scope(List.of("src/main/java/com/shop/order/legacy/"), def.scope().schemaPaths(), def.scope().dependencyFiles())));
    RuleService.ScopeReport r = rules.scope("shop", "order-service", List.of("src/main/java/com/shop/order/Order.java",
        "src/main/java/com/shop/order/legacy/Old.java", "src/main/resources/db/migration/V2__refund.sql", "pom.xml"));
    assertThat(r.forbidden()).containsExactly("src/main/java/com/shop/order/legacy/Old.java");
    assertThat(r.schema()).containsExactly("src/main/resources/db/migration/V2__refund.sql");
    assertThat(r.dependency()).containsExactly("pom.xml");
    assertThat(rules.scope("shop", "order-service", List.of("README.md")).clean()).isTrue();
  }

  /** FR-33: draft collected from the base branches (no .env read, secrets masked), PMO text kept, approval explicit. */
  @Test
  void conventionsCollectedFromCodeThenApproved() throws Exception {
    ConventionService conv = new ConventionService(projects, new RuleRepository(), new GitService(), new SecretMasker());
    conv.write("shop", "# Coding convention – shop\n\n## Chuẩn của PMO\n\nTên biến tiếng Anh. DB 10.1.2.3\n");
    ConventionService.View v = conv.collect("shop");
    assertThat(v.approved()).isFalse();
    assertThat(v.content()).contains("bản nháp", "Chuẩn của PMO", "### order-service", "**Java**", "2 dấu cách",
        "repository, service, web", "inject qua constructor", "[MASKED_IP]").doesNotContain("10.1.2.3");
    String secretInEnv = Files.readString(repos.resolve("order-service/.env")).lines()
        .filter(l -> l.contains("=")).findFirst().orElseThrow().split("=", 2)[1].strip();
    assertThat(v.content()).contains("Code mẫu", "**Controller** (`", "**Service** (`").doesNotContain(secretInEnv); // FR-247

    assertThat(conv.approve("shop").approved()).isTrue();
    v = conv.collect("shop");
    assertThat(v.approved()).isFalse();
    assertThat(v.content()).containsOnlyOnce("<!-- devmap:collected -->").contains("Chuẩn của PMO");
    assertThat(Files.readString(data.resolve("conventions.md"))).isEqualTo(v.content());
  }

  @Test
  void gateUsesBuildWrapperWhenRepoHasOne(@TempDir Path dir) throws Exception {
    assertThat(QualityGate.withWrapper("mvn -q test", dir)).isEqualTo("mvn -q test");
    boolean win = System.getProperty("os.name").toLowerCase().contains("win");
    Files.writeString(dir.resolve(win ? "mvnw.cmd" : "mvnw"), "");
    assertThat(QualityGate.withWrapper("mvn -q test", dir)).isEqualTo((win ? ".\\mvnw" : "sh ./mvnw") + " -q test");
    assertThat(QualityGate.withWrapper("mvnx test", dir)).isEqualTo("mvnx test");
  }

  /** A broken wrapper (jar missing) falls back to the installed tool, or says to fix the wrapper / install the tool. */
  @Test
  void brokenWrapperFallsBackToInstalledTool(@TempDir Path dir) throws Exception {
    assertThat(QualityGate.installedTool("./gradlew -q test")).isEqualTo("gradle -q test");
    assertThat(QualityGate.installedTool("sh ./mvnw verify")).isEqualTo("mvn verify");
    assertThat(QualityGate.installedTool("gradlew.bat")).isEqualTo("gradle");
    assertThat(QualityGate.installedTool("gradle test")).isNull();
    boolean win = System.getProperty("os.name").toLowerCase().contains("win");
    String err = "Error: Could not find or load main class org.gradle.wrapper.GradleWrapperMain";
    Files.writeString(dir.resolve(win ? "gradlew.bat" : "gradlew"),
        win ? "@echo " + err + "\r\n@exit /b 1\r\n" : "echo '" + err + "'\nexit 1\n");
    QualityGate.Step st = QualityGate.command("unit_test", "gradle --version", dir, 2);
    // gradle installed or not, the step never stops at the bare wrapper error
    assertThat(st.output()).contains("Wrapper của repo hỏng");
    if (!st.command().startsWith("gradle ")) { // no gradle on this machine
      assertThat(st.output()).contains("gradle-wrapper.jar");
    }
  }

  /** Broken wrapper: the newest installed distribution of the wrapper's major version (7.2 asked → 7.6.4, not 8.x). */
  @Test
  void brokenWrapperPicksInstalledDistributionOfSameMajor(@TempDir Path dir) throws Exception {
    boolean win = System.getProperty("os.name").toLowerCase().contains("win");
    String exe = win ? "gradle.bat" : "gradle";
    Path cache = dir.resolve("dists");
    Path tools = dir.resolve("tools");
    for (Path p : List.of(cache.resolve("gradle-7.2-all/abc/gradle-7.2"), tools.resolve("gradle-7.6.4"),
        tools.resolve("gradle-8.14.3"))) {
      Files.createDirectories(p.resolve("bin"));
      Files.writeString(p.resolve("bin").resolve(exe), "");
    }
    Files.createDirectories(tools.resolve("gradle-7.9/bin")); // no executable: an unfinished unzip is skipped
    Path repo = dir.resolve("repo");
    Files.createDirectories(repo.resolve("gradle/wrapper"));
    Files.writeString(repo.resolve("gradle/wrapper/gradle-wrapper.properties"),
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-7.2-all.zip\n");
    String version = QualityGate.wrapperVersion("gradle", repo);
    assertThat(version).isEqualTo("7.2");
    assertThat(QualityGate.localInstall("gradle", version, List.of(cache, tools)))
        .isEqualTo(tools.resolve("gradle-7.6.4/bin").resolve(exe));
    assertThat(QualityGate.localInstall("gradle", "6.9", List.of(cache, tools))).isNull();
    assertThat(QualityGate.localInstall("gradle", null, List.of(cache, tools))).isNull();
    Path mvn = cache.resolve("apache-maven-3.9.6/0123abcd/bin").resolve(win ? "mvn.cmd" : "mvn"); // Maven wrapper 3.3+ layout
    Files.createDirectories(mvn.getParent());
    Files.writeString(mvn, "");
    assertThat(QualityGate.localInstall("mvn", "3.8.1", List.of(cache, tools))).isEqualTo(mvn);
    // trailing .0 (Runtime.Version.parse rejects it: "Invalid version string")
    assertThat(QualityGate.localInstall("gradle", "8.0", List.of(cache, tools))).isEqualTo(tools.resolve("gradle-8.14.3/bin").resolve(exe));
    assertThat(QualityGate.localInstall("mvn", "3.9.0", List.of(cache, tools))).isEqualTo(mvn);
  }

  /** Maven checkstyle:check runs only when the repo declares Checkstyle, else sun_checks fails every old line. */
  @Test
  void checkstyleRunsOnlyWhenRepoDeclaresIt(@TempDir Path dir) throws Exception {
    String c = "mvn -q -DskipTests checkstyle:check";
    assertThat(QualityGate.checkstyle("mvn -q test", dir)).isEqualTo("mvn -q test");
    assertThat(QualityGate.checkstyle(c, dir)).isNull();
    Files.writeString(dir.resolve("pom.xml"), "<project></project>");
    assertThat(QualityGate.checkstyle(c, dir)).isNull();
    Files.createDirectories(dir.resolve("config/checkstyle"));
    Files.writeString(dir.resolve("config/checkstyle/checkstyle.xml"), "<module name=\"Checker\"/>");
    assertThat(QualityGate.checkstyle(c, dir)).isEqualTo(c + " -Dcheckstyle.config.location=config/checkstyle/checkstyle.xml");
    Files.writeString(dir.resolve("pom.xml"), "<plugin><artifactId>maven-checkstyle-plugin</artifactId></plugin>");
    assertThat(QualityGate.checkstyle(c, dir)).isEqualTo(c);
  }

  /** --watch=false only for ng test: node --test would take it as a test file. */
  @Test
  void npmTestGetsNoWatchOnlyForKarma(@TempDir Path dir) throws Exception {
    Files.writeString(dir.resolve("package.json"), "{\"scripts\":{\"test\":\"node --test test/\"}}");
    assertThat(QualityGate.noWatch("npm run test --if-present", dir)).isEqualTo("npm run test --if-present");
    Files.writeString(dir.resolve("package.json"), "{\"scripts\":{\"test\":\"ng test\"}}");
    assertThat(QualityGate.noWatch("npm run test --if-present", dir)).isEqualTo("npm run test --if-present -- --watch=false");
    assertThat(QualityGate.noWatch("npm test -- --ci", dir)).isEqualTo("npm test -- --ci --watch=false");
    assertThat(QualityGate.noWatch("mvn -q test", dir)).isEqualTo("mvn -q test");
  }

  /** A changed file belongs to the deepest service holding it, so a ticket gates only the services it touched. */
  @Test
  void changedFileBelongsToDeepestService() {
    RuleService.Unit app = new RuleService.Unit("ntt", "ntt", "", "node");
    RuleService.Unit tool = new RuleService.Unit("ntt", "subswap", "subswap", "python");
    List<RuleService.Unit> units = List.of(app, tool);
    assertThat(RuleService.owner(units, "src/affLinks.js")).isEqualTo(app);
    assertThat(RuleService.owner(units, "subswap/main.py")).isEqualTo(tool);
    assertThat(RuleService.owner(units, "subswapper.js")).isEqualTo(app);
    assertThat(RuleService.owner(List.of(tool), "src/a.js")).isNull();
  }

  /** A fresh Node clone gets the install that keeps its lockfile; without a lockfile the failure says what is missing. */
  @Test
  void gateInstallsNodeDependenciesWhenMissing(@TempDir Path dir) throws Exception {
    assertThat(QualityGate.installCommand(dir)).isNull();
    Files.writeString(dir.resolve("package.json"), "{}");
    assertThat(QualityGate.installCommand(dir)).isNull();
    assertThat(QualityGate.command("static", "java -no-such-flag", dir, 1).output()).contains("không có node_modules");

    Files.writeString(dir.resolve("yarn.lock"), "");
    assertThat(QualityGate.installCommand(dir)).isEqualTo("yarn install --frozen-lockfile");
    Files.writeString(dir.resolve("package-lock.json"), "{}");
    assertThat(QualityGate.installCommand(dir)).isEqualTo("npm ci");

    Files.createDirectory(dir.resolve("node_modules"));
    assertThat(QualityGate.installCommand(dir)).isNull();
    assertThat(QualityGate.command("static", "java -no-such-flag", dir, 1).output()).doesNotContain("node_modules");
  }

  /** CI=true only for test steps: under CI electron-builder publishes a release from npm run build (D-64). */
  @Test
  void gateSetsCiOnlyForTests(@TempDir Path dir) {
    String printCi = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win") ? "set CI" : "printenv CI";
    assertThat(QualityGate.command("unit_test", printCi, dir, 1).passed()).isTrue();
    assertThat(QualityGate.command("integration_test", printCi, dir, 1).passed()).isTrue();
    assertThat(QualityGate.command("static", printCi, dir, 1).passed()).isFalse();
  }

  /** A linter fails a ticket only on the files it touched; old violations elsewhere are counted, not blocking. */
  @Test
  void lintFailsOnlyOnTouchedFiles() {
    QualityGate.Step failed = new QualityGate.Step("static", "mvn checkstyle:check", false, 1, 5, "tail");
    List<String> log = List.of("[ERROR] D:\\w\\svc\\src\\main\\java\\Old.java:3:1: Line is longer than 80 characters. [LineLength]",
        "[ERROR] Failed to execute goal ... You have 1 Checkstyle violation.");
    QualityGate.Step old = QualityGate.scoped(failed, log, Map.of("src/main/java/New.java", Set.of()));
    assertThat(old.passed()).isTrue();
    assertThat(old.output()).contains("không sửa): 1 dòng");
    QualityGate.Step own = QualityGate.scoped(failed, log, Map.of("src/main/java/Old.java", Set.of(3)));
    assertThat(own.passed()).isFalse();
    assertThat(own.output()).contains("Old.java:3:1");
    // a legacy file the ticket edits elsewhere: its old violations do not block
    assertThat(QualityGate.scoped(failed, log, Map.of("src/main/java/Old.java", Set.of(40, 41))).passed()).isTrue();
    assertThat(QualityGate.scoped(failed, List.of("[WARN] Old.java:[41,5] (x) Y"), Map.of("Old.java", Set.of(41))).passed()).isFalse();
    // untracked file (empty set): the whole file is the ticket's
    assertThat(QualityGate.scoped(failed, log, Map.of("src/main/java/Old.java", Set.of())).passed()).isFalse();
    // nothing names a file (plugin/config error): the failure stands
    assertThat(QualityGate.scoped(failed, List.of("[ERROR] Failed to execute goal"), Map.of("a.java", Set.of())).passed()).isFalse();
  }

  @Test
  void globs() {
    assertThat(Glob.matches("pom.xml", "a/b/pom.xml")).isTrue();
    assertThat(Glob.matches("**/*.sql", "V1.sql")).isTrue();
    assertThat(Glob.matches("**/db/migration/**", "src/main/resources/db/migration/V1.sql")).isTrue();
    assertThat(Glob.matches("legacy/", "legacy/x/y.java")).isTrue();
    assertThat(Glob.matches("legacy/", "src/legacy/y.java")).isFalse();
    assertThat(Glob.matches("src/*.java", "src/a/b.java")).isFalse();
  }

  /** AC-10 / AIR-12: OrderReportController calls OrderRepository directly; payment-service is clean. */
  @Test
  void layerCheckFindsControllerCallingRepository() {
    assertThat(LayerChecker.check(repos.resolve("order-service"))).singleElement().satisfies(v -> {
      assertThat(v.controller()).isEqualTo("OrderReportController");
      assertThat(v.repository()).isEqualTo("OrderRepository");
      assertThat(v.file()).endsWith("web/OrderReportController.java");
    });
    assertThat(LayerChecker.check(repos.resolve("payment-service"))).isEmpty();
  }

  /** FR-31: configured commands run in the service folder; a missing command for an enabled step fails the gate. */
  @Test
  void qualityGateRunsConfiguredCommands() {
    QualityGate gate = new QualityGate();
    QualityGate.Result ok = gate.run("payment-service", repos.resolve("payment-service"),
        new Rules.Quality(true, true, List.of("git status"), true, "java -version", false, "", 1));
    assertThat(ok.passed()).isTrue();
    assertThat(ok.steps()).extracting(QualityGate.Step::name).containsExactly("layering", "static", "unit_test");

    QualityGate.Result bad = gate.run("order-service", repos.resolve("order-service"),
        new Rules.Quality(true, false, List.of(), true, "java -no-such-flag", true, "", 1));
    assertThat(bad.passed()).isFalse();
    assertThat(bad.steps()).extracting(QualityGate.Step::passed).containsExactly(false, false, false);
    assertThat(bad.steps().get(0).output()).contains("OrderReportController");
    assertThat(bad.steps().get(2).output()).contains("chưa cấu hình");
  }

  /** A gate whose agent session ended is killed at once instead of holding the git lock until the step's timeout. */
  @Test
  void commandOfAnEndedSessionIsKilled(@TempDir Path dir) {
    boolean win = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win");
    String hang = win ? "ping -n 60 127.0.0.1" : "sleep 60";
    long t0 = System.nanoTime();
    java.util.function.BooleanSupplier ended = () -> System.nanoTime() - t0 > 1_500_000_000L;
    assertThatThrownBy(() -> QualityGate.cancellable(ended, () -> QualityGate.command("unit_test", hang, dir, 5)))
        .isInstanceOf(java.util.concurrent.CancellationException.class);
    assertThat(java.time.Duration.ofNanos(System.nanoTime() - t0)).isLessThan(java.time.Duration.ofSeconds(20));
    assertThat(ProcessHandle.current().descendants().filter(ProcessHandle::isAlive)
        .filter(p -> p.info().command().orElse("").toLowerCase(java.util.Locale.ROOT).matches(".*(ping|sleep)(\\.exe)?"))).isEmpty();
    QualityGate.checkCancelled(); // cleared: the pooled thread's next call is not cancelled
  }
}
