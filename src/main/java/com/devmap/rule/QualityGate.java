package com.devmap.rule;

import com.devmap.env.RunEnv;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * FR-31 / AIR-13 / CLAUDE.md §5.9: the local quality gate of one service folder. Layering check built in, then the
 * configured static analysis, unit and integration test commands. Every step runs even after a failure so the report is complete.
 * Output is returned raw; whoever writes it to a document masks it first.
 */
@Component
public class QualityGate {

  /** One step; exitCode -1 = could not run or timed out. */
  public record Step(String name, String command, boolean passed, int exitCode, long millis, String output) {
  }

  public record Result(String service, List<Step> steps) {
    public boolean passed() {
      return steps.stream().allMatch(Step::passed);
    }
  }

  /** The step keeps this much of the log (the end); evidence/ gets it, the agent a digest (ToolOutput, FR-151). */
  private static final int TAIL_LINES = 2000;
  private static final int MAX_OWN_LINES = 200;
  /** A line naming a source file: a lint violation or compiler error of that file. */
  private static final Pattern FILE_REF = Pattern.compile("[\\w.-]+\\.(java|kt|kts|groovy|ts|tsx|js|jsx|mjs|cjs|vue|py|go)\\b");
  // ponytail: known linters by name; a build/compile step is never scoped, an error it reports in an untouched file may be ours
  private static final Pattern LINE_NO = Pattern.compile("\\W{1,3}(?:line )?(\\d+)");
  private static final Pattern LINTER = Pattern.compile("checkstyle|pmd|spotbugs|lint|ruff|flake8|sonar|check -x test",
      Pattern.CASE_INSENSITIVE);

  private static String lines(List<LayerChecker.Violation> v) {
    return String.join("\n", v.stream().map(LayerChecker.Violation::toString).toList());
  }
  private static final boolean WINDOWS = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");

  private static final ThreadLocal<BooleanSupplier> CANCELLED = new ThreadLocal<>();

  /**
   * Commands started by work on this thread are killed, and work throws CancellationException, once cancelled says so: the agent
   * session that asked for the gate is gone, nobody reads the result and the gate must not keep the git lock until its timeout.
   */
  public static <T> T cancellable(BooleanSupplier cancelled, Supplier<T> work) {
    CANCELLED.set(cancelled);
    try {
      return work.get();
    } finally {
      CANCELLED.remove();
    }
  }

  private static final ThreadLocal<RunEnv> ENV = new ThreadLocal<>();

  /** Counts itself in running while the work lasts (SD-23: an update waits for it). */
  static <T> T within(java.util.concurrent.atomic.AtomicInteger running, RunEnv env, Supplier<T> work) {
    running.incrementAndGet();
    try {
      return within(env, work);
    } finally {
      running.decrementAndGet();
    }
  }

  /** BR-33: commands started by work on this thread get these tools and variables; nothing else on the machine sees them. */
  public static <T> T within(RunEnv env, Supplier<T> work) {
    RunEnv outer = ENV.get();
    ENV.set(env);
    try {
      return work.get();
    } finally {
      ENV.set(outer);
    }
  }

  /** Throws when the session behind this thread's gate has ended. */
  public static void checkCancelled() {
    BooleanSupplier c = CANCELLED.get();
    if (c != null && c.getAsBoolean()) {
      throw new CancellationException("Phiên agent đã kết thúc, dừng lệnh đang chạy");
    }
  }

  private static void kill(Process p) {
    p.descendants().forEach(ProcessHandle::destroyForcibly);
    p.destroyForcibly();
  }

  public Result run(String service, Path dir, Rules.Quality q) {
    return run(service, dir, q, null);
  }

  /**
   * changed: files (relative to dir) a ticket touched -> lines it changed; layering then fails only on those files and a linter
   * only on those lines, so a violation already on the base branch does not block every ticket of the repo (it is still listed).
   * null = the whole tree (`devmap rules check`).
   */
  public Result run(String service, Path dir, Rules.Quality q, Map<String, Set<Integer>> changed) {
    List<Step> steps = new ArrayList<>();
    if (q.layering()) {
      long t0 = System.currentTimeMillis();
      List<LayerChecker.Violation> all = LayerChecker.check(dir);
      List<LayerChecker.Violation> v = changed == null ? all : all.stream().filter(x -> changed.containsKey(x.file())).toList();
      List<LayerChecker.Violation> old = all.stream().filter(x -> !v.contains(x)).toList();
      String out = (v.isEmpty() ? "" : "Controller gọi thẳng Repository:\n" + lines(v))
          + (old.isEmpty() ? "" : (v.isEmpty() ? "" : "\n\n")
              + "Vi phạm có sẵn ở file ticket không sửa (không chặn, nên làm ticket riêng):\n" + lines(old));
      steps.add(new Step("layering", "Controller → Service → Repository", v.isEmpty(), v.isEmpty() ? 0 : 1,
          System.currentTimeMillis() - t0, out));
    }
    String install = installCommand(dir);
    if (install != null && (q.staticAnalysis() || q.unitTest() || q.integrationTest())) {
      steps.add(command("deps", install, dir, q.timeoutMinutes()));
    }
    if (q.staticAnalysis()) {
      if (q.staticCommands().isEmpty()) {
        steps.add(missing("static"));
      }
      q.staticCommands().forEach(c -> {
        String cmd = checkstyle(c, dir);
        steps.add(cmd == null ? new Step("static", c, true, 0, 0, NO_CHECKSTYLE)
            : command("static", cmd, dir, q.timeoutMinutes(), LINTER.matcher(cmd).find() ? changed : null));
      });
    }
    if (q.unitTest()) {
      steps.add(blank(q.unitTestCommand()) ? missing("unit_test") : command("unit_test", q.unitTestCommand(), dir, q.timeoutMinutes()));
    }
    if (q.integrationTest()) {
      steps.add(blank(q.integrationTestCommand()) ? missing("integration_test")
          : command("integration_test", q.integrationTestCommand(), dir, q.timeoutMinutes()));
    }
    return new Result(service, steps);
  }

  private static Step missing(String name) {
    return new Step(name, "", false, -1, 0, "Rule bật bước này nhưng chưa cấu hình lệnh chạy");
  }

  static final String NO_CHECKSTYLE = "Bỏ qua: repo không khai báo Checkstyle (không có maven-checkstyle-plugin trong pom.xml, "
      + "không có file checkstyle*.xml). Thêm file cấu hình vào repo để bật bước này";
  private static final List<String> CHECKSTYLE_FILES = List.of("checkstyle.xml", "config/checkstyle/checkstyle.xml",
      ".checkstyle.xml", "checkstyle/checkstyle.xml");

  // ponytail: looks in the service folder only, a parent pom of a multi-module repo is not read
  /**
   * mvn checkstyle:check on a repo that never chose Checkstyle runs sun_checks and fails on thousands of old lines. So, like the
   * Gradle preset, it runs only what the repo declares: the plugin in pom.xml as is, a checkstyle*.xml file as its config.
   * null = skip the step. Other commands are returned unchanged.
   */
  static String checkstyle(String command, Path dir) {
    if (!command.contains("checkstyle:check") || command.contains("checkstyle.config.location")) {
      return command;
    }
    try {
      Path pom = dir.resolve("pom.xml");
      if (Files.exists(pom) && Files.readString(pom).contains("maven-checkstyle-plugin")) {
        return command;
      }
    } catch (IOException e) {
      return command; // unreadable pom: Maven reports it itself
    }
    return CHECKSTYLE_FILES.stream().filter(f -> Files.isRegularFile(dir.resolve(f))).findFirst()
        .map(f -> command + " -Dcheckstyle.config.location=" + f).orElse(null);
  }

  private static boolean depsMissing(Path dir) {
    return Files.exists(dir.resolve("package.json")) && !Files.exists(dir.resolve("node_modules"));
  }

  /**
   * A Node repo without node_modules (fresh clone or worktree): the install that keeps the lockfile as it is, so the gate never
   * leaves an uncommitted change. null = nothing to install, or no lockfile to install from (a monorepo package, the PMO decides).
   */
  public static String installCommand(Path dir) {
    if (!depsMissing(dir)) {
      return null;
    }
    if (Files.exists(dir.resolve("package-lock.json"))) {
      return "npm ci";
    }
    if (Files.exists(dir.resolve("pnpm-lock.yaml"))) {
      return "pnpm install --frozen-lockfile";
    }
    return Files.exists(dir.resolve("yarn.lock")) ? "yarn install --frozen-lockfile" : null;
  }

  // ponytail: wrapper looked up in the service folder only, walk up to the repo root if a multi-module repo needs it
  /**
   * mvn/gradle → the repo's wrapper when it has one, so the gate runs on a machine without Maven/Gradle installed. On Unix it
   * goes through sh: a clone or worktree that lost the exec bit still runs it.
   */
  static String withWrapper(String command, Path dir) {
    for (String tool : List.of("mvn", "gradle")) {
      String wrapper = tool + "w";
      String file = WINDOWS ? wrapper + (tool.equals("mvn") ? ".cmd" : ".bat") : wrapper;
      if (command.startsWith(tool + " ") && Files.exists(dir.resolve(file))) {
        // .\ : cmd skips the current folder when NoDefaultCurrentDirectoryInExePath is set (Claude Code sets it)
        return (WINDOWS ? ".\\" + wrapper : "sh ./" + wrapper) + command.substring(tool.length());
      }
    }
    return command;
  }

  private static final Pattern WRAPPER_CMD = Pattern.compile("^(?:sh )?(?:\\.[/\\\\])?(gradle|mvn)w(?:\\.bat|\\.cmd)?(\\s.*)?$");
  /** The wrapper itself failed (jar/properties missing, distribution not downloadable), not the build it runs. */
  private static final Pattern WRAPPER_BROKEN = Pattern.compile("GradleWrapperMain|org\\.gradle\\.wrapper|Could not install Gradle "
      + "distribution|MavenWrapperMain|org\\.apache\\.maven\\.wrapper|maven-wrapper|distributionUrl|gradle-wrapper\\.jar"
      + "|no main manifest attribute|corrupt jarfile|Unable to access jarfile", Pattern.CASE_INSENSITIVE);
  private static final Pattern DIST_VERSION = Pattern.compile("(?:gradle|apache-maven)-(\\d+(?:\\.\\d+)*)");

  /** The version the repo's wrapper asks for (distributionUrl), or null. */
  static String wrapperVersion(String tool, Path dir) {
    Path props = dir.resolve(tool.equals("gradle") ? "gradle/wrapper/gradle-wrapper.properties" : ".mvn/wrapper/maven-wrapper.properties");
    try {
      Matcher m = DIST_VERSION.matcher(Files.readString(props));
      return m.find() ? m.group(1) : null;
    } catch (IOException e) {
      return null;
    }
  }

  /** Where installed Gradle/Maven distributions are looked for: the wrappers' own download caches, then DevMap's tools folder. */
  static List<Path> toolRoots() {
    Path home = Path.of(System.getProperty("user.home"));
    String gradleHome = System.getenv("GRADLE_USER_HOME");
    return List.of(gradleHome == null ? home.resolve(".gradle/wrapper/dists") : Path.of(gradleHome, "wrapper", "dists"),
        home.resolve(".m2/wrapper/dists"),
        Path.of(System.getProperty("devmap.home", home.resolve(".devmap").toString()), "tools"));
  }

  /**
   * The newest complete install of tool with the major version the wrapper asks for: the same major still runs the repo's build
   * script, a newer minor also runs on a newer JDK (Gradle 7.2 does not start on JDK 19, 7.6 does). null = none, or no version.
   */
  static Path localInstall(String tool, String version, List<Path> roots) {
    if (version == null) {
      return null;
    }
    int major = parts(version)[0];
    Pattern name = Pattern.compile((tool.equals("gradle") ? "gradle-" : "apache-maven-") + "(\\d+(?:\\.\\d+)*)");
    String exe = tool + (WINDOWS ? (tool.equals("mvn") ? ".cmd" : ".bat") : "");
    Path best = null;
    int[] bestVersion = null;
    for (Path root : roots) {
      if (!Files.isDirectory(root)) {
        continue;
      }
      // dists/gradle-7.2-all/<hash>/gradle-7.2/bin, dists/apache-maven-3.9.6/<hash>/bin (Maven wrapper 3.3+), tools/gradle-7.6.4/bin
      try (var found = Files.find(root, 5, (p, a) -> a.isRegularFile() && p.getFileName().toString().equals(exe)
          && p.getParent().getFileName().toString().equals("bin"))) {
        for (Path p : found.toList()) {
          int[] v = null;
          for (Path d = p.getParent().getParent(); v == null && d != null && d.startsWith(root); d = d.getParent()) {
            Matcher m = name.matcher(d.getFileName().toString());
            v = m.matches() ? parts(m.group(1)) : null;
          }
          if (v != null && v[0] == major && (bestVersion == null || Arrays.compare(v, bestVersion) > 0)) {
            best = p;
            bestVersion = v;
          }
        }
      } catch (IOException | UncheckedIOException e) {
        // unreadable folder: try the next
      }
    }
    return best;
  }

  /** "9.6.0" -> [9, 6, 0]; Runtime.Version.parse rejects a trailing .0, which Gradle/Maven versions have. */
  private static int[] parts(String version) {
    return Arrays.stream(version.split("\\.")).mapToInt(Integer::parseInt).toArray();
  }

  /** ./gradlew -q test → gradle -q test; null when the command is not a wrapper. */
  static String installedTool(String command) {
    Matcher m = WRAPPER_CMD.matcher(command.trim());
    return m.matches() ? m.group(1) + (m.group(2) == null ? "" : m.group(2)) : null;
  }

  private static final String NOT_FOUND = "Không tìm thấy lệnh trên máy chạy DevMap";

  private static boolean notFound(Step st) {
    return st.output().contains(NOT_FOUND);
  }

  private static final Pattern NPM_TEST = Pattern.compile("^npm (run )?test\\b.*");

  /**
   * Karma (ng test) ignores CI=true and watches forever; jest/vitest honour CI, and node --test would read a --watch=false after
   * its paths as one more test file. So the flag goes in only when the test script is ng test without its own --watch.
   */
  static String noWatch(String command, Path dir) {
    if (!NPM_TEST.matcher(command).matches() || command.contains("--watch")) {
      return command;
    }
    try {
      String script = new ObjectMapper().readTree(dir.resolve("package.json").toFile()).path("scripts").path("test").asText("");
      return script.matches(".*\\bng test\\b.*") && !script.contains("--watch")
          ? command + (command.contains(" -- ") ? " --watch=false" : " -- --watch=false") : command;
    } catch (IOException e) {
      return command; // no or broken package.json: npm reports it itself
    }
  }

  /** false for a Checkstyle command the gate leaves out because the repo declares no Checkstyle. */
  public static boolean runs(String command, Path dir) {
    return checkstyle(command, dir) != null;
  }

  public static Step command(String name, String configured, Path dir, int timeoutMinutes) {
    return command(name, configured, dir, timeoutMinutes, null);
  }

  /**
   * Runs one configured command through the OS shell, output to a temp file (no pipe to drain, no deadlock). changed non-null: a
   * failing linter fails only on violations at a line the ticket changed; old ones (other files, or untouched lines of a legacy
   * file the ticket edits) are counted, not blocking.
   */
  static Step command(String name, String configured, Path dir, int timeoutMinutes, Map<String, Set<Integer>> changed) {
    String command = noWatch(withWrapper(configured, dir), dir);
    Step st = exec(name, command, dir, timeoutMinutes, changed);
    String installed = installedTool(command);
    if (st.passed() || installed == null || !notFound(st) && !WRAPPER_BROKEN.matcher(st.output()).find()) {
      return st;
    }
    // a broken wrapper is an environment error, not the code's: the same command with the tool installed on this machine,
    // a distribution of the wrapper's major version first (wrapper cache, ~/.devmap/tools), else the one on PATH
    String tool = installed.split(" ", 2)[0];
    Path local = localInstall(tool, wrapperVersion(tool, dir), toolRoots());
    String exe = local == null ? tool : local.toString().contains(" ") ? "\"" + local + "\"" : local.toString();
    String fallback = exe + installed.substring(tool.length());
    Step again = exec(name, fallback, dir, timeoutMinutes, changed);
    String why = "Wrapper của repo hỏng (" + command + "), ";
    return notFound(again)
        ? new Step(name, command, false, st.exitCode(), st.millis() + again.millis(), st.output() + "\n\n" + why
            + "máy chạy DevMap cũng không có " + tool + " (PATH, ~/.devmap/tools, cache của wrapper). Sửa wrapper ("
            + (tool.equals("gradle") ? "gradle/wrapper/gradle-wrapper.jar, gradle-wrapper.properties"
                : ".mvn/wrapper/maven-wrapper.properties")
            + ") hoặc cài " + tool + " (thêm vào PATH, hoặc giải nén bản phân phối vào ~/.devmap/tools), rồi chạy lại gate")
        : new Step(name, fallback, again.passed(), again.exitCode(), st.millis() + again.millis(),
            why + "đã chạy lại bằng " + exe + ":\n" + again.output());
  }

  /** BR-34: the value of a variable a command prints never gets into a step. */
  private static Step exec(String name, String command, Path dir, int timeoutMinutes, Map<String, Set<Integer>> changed) {
    RunEnv env = ENV.get() == null ? RunEnv.NONE : ENV.get();
    Step st = exec(name, command, dir, timeoutMinutes, changed, env);
    return env.hidden().isEmpty() ? st
        : new Step(st.name(), st.command(), st.passed(), st.exitCode(), st.millis(), env.hide(st.output()));
  }

  private static Step exec(String name, String command, Path dir, int timeoutMinutes, Map<String, Set<Integer>> changed, RunEnv env) {
    checkCancelled();
    long t0 = System.currentTimeMillis();
    Path log = null;
    try {
      log = Files.createTempFile("devmap-gate", ".log");
      List<String> argv = WINDOWS ? List.of("cmd", "/c", command) : List.of("sh", "-c", command);
      ProcessBuilder pb = new ProcessBuilder(argv).directory(dir.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
      // jest/vitest/karma run once instead of watching. Only tests: under CI electron-builder publishes a release and CRA
      // fails a build on warnings, so a build or lint step runs as the PMO's own shell does (D-64)
      if (name.endsWith("test")) {
        pb.environment().put("CI", "true");
      } else {
        pb.environment().remove("CI");
      }
      env.apply(pb.environment());
      Process p = pb.start();
      long end = System.nanoTime() + TimeUnit.MINUTES.toNanos(timeoutMinutes);
      while (!p.waitFor(1, TimeUnit.SECONDS)) {
        try {
          checkCancelled();
        } catch (CancellationException e) {
          kill(p);
          throw e;
        }
        if (System.nanoTime() < end) {
          continue;
        }
        kill(p);
        return new Step(name, command, false, -1, System.currentTimeMillis() - t0,
            "Quá " + timeoutMinutes + " phút, đã dừng\n" + tail(log));
      }
      // cmd: 9009, sh: 127 = command not found; cmd /c can also say so with exit 1
      boolean notFound = p.exitValue() == 9009 || p.exitValue() == 127
          || p.exitValue() != 0 && tail(log).contains("is not recognized as an internal or external command");
      String hint = notFound ? "\n" + NOT_FOUND + ": cài công cụ (có trong PATH khi chạy devmap) hoặc sửa lệnh ở trang Quy tắc"
          // npm run reports a missing ng/tsc as exit 1, so the code above does not see it
          : p.exitValue() != 0 && depsMissing(dir) ? "\nRepo chưa cài thư viện (không có node_modules): đây là lỗi môi trường, "
          + "không phải lỗi code. Chạy npm install trong repo rồi chạy lại gate" : "";
      Step st = new Step(name, command, p.exitValue() == 0, p.exitValue(), System.currentTimeMillis() - t0, tail(log) + hint);
      return st.passed() || changed == null || !hint.isEmpty() ? st : scoped(st, read(log), changed);
    } catch (IOException e) {
      return new Step(name, command, false, -1, System.currentTimeMillis() - t0, "Không chạy được: " + e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Step(name, command, false, -1, System.currentTimeMillis() - t0, "Bị ngắt");
    } finally {
      if (log != null) {
        try {
          Files.deleteIfExists(log);
        } catch (IOException e) {
          // temp file, the OS cleans it later
        }
      }
    }
  }

  /** No file named in the log (plugin/config error): the failure stands as it is. */
  static Step scoped(Step st, List<String> log, Map<String, Set<Integer>> changed) {
    List<String> refs = log.stream().filter(l -> FILE_REF.matcher(l).find()).toList();
    if (refs.isEmpty()) {
      return st;
    }
    List<String> own = refs.stream().filter(l -> own(l.replace('\\', '/'), changed)).toList();
    String out = (own.isEmpty() ? "" : "Lỗi ở dòng ticket sửa (" + own.size() + "):\n"
        + String.join("\n", own.subList(0, Math.min(own.size(), MAX_OWN_LINES))) + "\n\n")
        + "Lỗi có sẵn (file hoặc dòng ticket không sửa): " + (refs.size() - own.size())
        + " dòng (không chặn, không sửa trong ticket này)";
    return new Step(st.name(), st.command(), own.isEmpty(), st.exitCode(), st.millis(), out);
  }

  /**
   * A log line is the ticket's when it names a changed file and either gives no line number (eslint stylish header) or one the
   * ticket changed. Line forms: "Foo.java:12:5", "Foo.java:[12,5]", "Foo.java(12,5)", "Foo.java line 12".
   */
  private static boolean own(String line, Map<String, Set<Integer>> changed) {
    for (Map.Entry<String, Set<Integer>> e : changed.entrySet()) {
      int at = line.indexOf(e.getKey());
      if (at >= 0) {
        Matcher m = LINE_NO.matcher(line.substring(at + e.getKey().length()));
        return e.getValue().isEmpty() || !m.lookingAt() || e.getValue().contains(Integer.parseInt(m.group(1)));
      }
    }
    return false;
  }

  private static List<String> read(Path log) {
    try {
      return new String(Files.readAllBytes(log), StandardCharsets.UTF_8).lines().toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String tail(Path log) {
    List<String> lines = read(log);
    return String.join("\n", lines.subList(Math.max(0, lines.size() - TAIL_LINES), lines.size()));
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }
}
