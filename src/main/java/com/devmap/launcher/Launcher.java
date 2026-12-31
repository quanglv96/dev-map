package com.devmap.launcher;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * SD-22: picks which build of DevMap runs, and takes a build that does not work back (SD-25). A jar of its own (devmap-launcher.jar,
 * this class only) that setup.cmd puts into ~/.devmap/launcher; DevMap never writes there. Uses nothing but the JDK and nothing of
 * DevMap, so it works when DevMap does not (SD-27).
 *
 * <p>~/.devmap/versions: &lt;id&gt;/devmap.jar + version.properties (sha256, commit), never changed once there; state.properties
 * (current, previous, trying, failed…), written by this class only; request.properties, written by DevMap right before it exits with
 * {@link #SWITCH}. Every write is a rename, so a power cut leaves the old or the new content (SELF-16).
 */
public final class Launcher {

  /** Exit code of a DevMap that asks for the switch in request.properties. */
  public static final int SWITCH = 75;
  public static final String STATE = "state.properties";
  public static final String REQUEST = "request.properties";
  public static final String VERSION = "version.properties";

  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
  private static final Pattern WORD = Pattern.compile("\"([^\"]*)\"|(\\S+)");
  private static final int LOG_TAIL = 6000;

  private final Path home;
  private final Path versions;
  private final Path fallback;
  private final List<String> jvm;
  private final long healthMillis;

  /** fallback: the jar of the source checkout or release folder, run while no version was ever chosen; null = remembered from before. */
  Launcher(Path home, Path fallback, List<String> jvm, long healthMillis) {
    this.home = home;
    this.versions = home.resolve("versions");
    this.jvm = jvm;
    this.healthMillis = healthMillis;
    String known = read(STATE).getProperty("fallback");
    this.fallback = fallback != null ? fallback.toAbsolutePath().normalize() : known == null ? null : Path.of(known);
  }

  public static void main(String[] args) throws Exception {
    String home = System.getProperty("devmap.home", System.getProperty("user.home") + "/.devmap");
    String jar = System.getProperty("devmap.fallback");
    List<String> jvm = new ArrayList<>();
    Matcher m = WORD.matcher(System.getenv().getOrDefault("DEVMAP_OPTS", ""));
    while (m.find()) {
      jvm.add(m.group(1) != null ? m.group(1) : m.group(2));
    }
    try { // in one console Ctrl+C reaches both: DevMap decides (it warns while agents run), this one ends when DevMap has
      sun.misc.Signal.handle(new sun.misc.Signal("INT"), sig -> { });
    } catch (IllegalArgumentException e) {
      // the JVM keeps the signal for itself
    }
    System.exit(new Launcher(Path.of(home).toAbsolutePath(), jar == null ? null : Path.of(jar), jvm,
        Long.getLong("devmap.launcher.health-seconds", 60) * 1000).run(args));
  }

  int run(String[] args) throws IOException, InterruptedException {
    remember();
    String command = args.length == 0 ? "serve" : args[0];
    switch (command) {
      case "rollback":
        return rollback(Arrays.asList(args).subList(1, args.length));
      case "reset": // setup.cmd: the PMO built DevMap by hand, that build runs from now on
        Properties s = read(STATE);
        if (s.getProperty("current") != null) {
          s.setProperty("previous", s.getProperty("current"));
        }
        s.remove("current");
        s.remove("trying");
        write(STATE, s);
        return 0;
      case "versions":
        list();
        return 0;
      default:
        return command.equals("serve") || command.startsWith("--") && !command.matches("--help|--version") ? serve(Arrays.asList(args))
            : start(current(), Arrays.asList(args), false).waitFor();
    }
  }

  private void remember() throws IOException {
    Properties s = read(STATE);
    if (fallback != null && !fallback.toString().equals(s.getProperty("fallback"))) {
      s.setProperty("fallback", fallback.toString());
      write(STATE, s);
    }
  }

  // ---------------------------------------------------------------- running and switching

  private int serve(List<String> args) throws IOException, InterruptedException {
    if (free()) { // else a DevMap runs already and this start only opens its page
      Properties s = read(STATE);
      if (s.remove("trying") != null) { // the machine went off in the middle of a switch: the build from before it is still the current one
        s.setProperty("failed", s.getProperty("target", ""));
        s.setProperty("failed_at", now());
        s.setProperty("failed_why", "Máy tắt giữa lúc cập nhật: giữ bản đang dùng trước đó");
        write(STATE, s);
      }
      Files.deleteIfExists(versions.resolve(REQUEST)); // asked for before a crash: the PMO presses again (P4)
      Path jar = current();
      if (fallback != null && !jar.equals(fallback) && Files.exists(fallback)
          && Files.getLastModifiedTime(fallback).compareTo(Files.getLastModifiedTime(jar)) > 0) {
        say("Có bản tự build mới hơn (" + fallback + ") chưa dùng. Muốn dùng: tắt DevMap, chạy setup.cmd hoặc `devmap reset`.");
      }
    }
    Process p = start(current(), args, false);
    while (true) {
      int code = p.waitFor();
      Properties request = read(REQUEST);
      if (code != SWITCH || request.getProperty("to") == null) {
        return code;
      }
      Files.deleteIfExists(versions.resolve(REQUEST));
      Process kept = change(request, args);
      p = kept != null ? kept : start(current(), args, false); // taken back: the build from before runs again
    }
  }

  /** SD-24 / SD-25: starts the asked build, watches it, and keeps it only when it is healthy in time. Null: taken back. */
  private Process change(Properties request, List<String> args) throws IOException, InterruptedException {
    String to = request.getProperty("to");
    Properties s = read(STATE);
    String before = s.getProperty("current", "");
    s.setProperty("trying", to);
    s.setProperty("target", to);
    write(STATE, s);
    String why;
    Process p = null;
    try {
      if (!intact(to)) {
        throw new IOException("file của bản " + to + " không nguyên vẹn");
      }
      waitFree();
      p = start(versions.resolve(to).resolve("devmap.jar"), args, true);
      why = watch(p, request);
    } catch (IOException e) {
      why = e.getMessage();
    }
    s = read(STATE);
    s.remove("trying");
    if (why == null) {
      s.setProperty("current", to);
      if (!before.equals(to)) {
        s.setProperty("previous", before.isEmpty() ? request.getProperty("from", "") : before); // from: the unchosen build that ran
      }
      s.setProperty("switched_at", now());
      List.of("failed", "failed_at", "failed_why", "failed_log").forEach(s::remove);
      write(STATE, s);
      why = call("POST", "/api/self/accept").startsWith("200") ? null : "bản mới không nhận lệnh bắt đầu làm việc";
      if (why == null) {
        say("Đã chuyển sang bản " + to);
        return p;
      }
      s.setProperty("current", before);
      if (before.isEmpty()) {
        s.remove("current");
      }
    }
    s.setProperty("failed", to);
    s.setProperty("failed_at", now());
    s.setProperty("failed_why", why);
    s.setProperty("failed_log", tail());
    write(STATE, s);
    say("Bản " + to + " không đạt: " + why + ". Quay lại bản trước.");
    stop(p);
    waitFree();
    return null;
  }

  /** Null once the build is healthy, else why not. */
  private String watch(Process p, Properties expected) throws InterruptedException {
    long end = System.currentTimeMillis() + healthMillis;
    String why = "chưa trả lời";
    while (System.currentTimeMillis() < end) {
      if (!p.isAlive()) {
        return "không khởi động được (mã thoát " + p.exitValue() + ")";
      }
      String page = call("GET", "/");
      if (page.startsWith("200")) {
        String inv = String.join(",", expected.stringPropertyNames().stream().filter(k -> k.startsWith("inv.")).map(k -> k.substring(4))
            .toList());
        String check = call("GET", "/api/self/check?inv=" + inv);
        why = check.startsWith("200") ? judge(check, expected) : "không trả lời phần kiểm tra sức khoẻ: " + clip(check);
        if (why == null) {
          return null;
        }
      } else {
        why = page.isEmpty() ? "chưa mở được trang" : "trang lỗi: " + clip(page);
      }
      Thread.sleep(500);
    }
    return "sau " + healthMillis / 1000 + " giây vẫn chưa khoẻ: " + why;
  }

  /**
   * The build that ran before says what the new one must be able to read: every project with at least as many tickets, and no rule (INV)
   * broken that held before. Lines of the answer: "project tickets broken", or "! project reason" for one it cannot read; that only
   * counts when the build before could.
   */
  static String judge(String answer, Properties expected) {
    Map<String, int[]> seen = new TreeMap<>();
    for (String line : answer.split("\\R")) {
      String[] bad = line.split(" ", 3);
      if (bad.length == 3 && bad[0].equals("!") && expected.containsKey("tickets." + bad[1])) {
        return "không đọc được dự án " + bad[1] + ": " + bad[2];
      }
      String[] w = line.trim().split(" ");
      if (w.length == 3 && w[1].matches("\\d+") && w[2].matches("-?\\d+")) {
        seen.put(w[0], new int[] {Integer.parseInt(w[1]), Integer.parseInt(w[2])});
      }
    }
    for (String key : expected.stringPropertyNames()) {
      if (!key.startsWith("tickets.") && !key.startsWith("inv.")) {
        continue;
      }
      String project = key.substring(key.indexOf('.') + 1);
      int want = Integer.parseInt(expected.getProperty(key));
      int[] got = seen.get(project);
      if (got == null) {
        return "không đọc được dự án " + project;
      }
      if (key.startsWith("tickets.") && got[0] < want) {
        return "dự án " + project + " chỉ đọc được " + got[0] + "/" + want + " ticket";
      }
      if (key.startsWith("inv.") && got[1] > want) {
        return "dự án " + project + " sai " + got[1] + " quy tắc INV (trước đó " + want + ")";
      }
    }
    return null;
  }

  // ---------------------------------------------------------------- going back without DevMap (SD-27)

  private int rollback(List<String> args) throws IOException, InterruptedException {
    if (!free()) {
      say("DevMap đang chạy. Tắt nó (menu khay hoặc Ctrl+C) rồi chạy lại, hoặc dùng nút Quay lại trong tab.");
      return 1;
    }
    Properties s = read(STATE);
    String current = s.getProperty("current", "");
    String to = s.getProperty("previous", "");
    if (to.isEmpty() || to.equals(current) || !intact(to)) {
      to = newest(current);
    }
    if (to == null && (current.isEmpty() || fallback == null || !Files.exists(fallback))) {
      say("Không có bản nào khác để quay lại.");
      return 1;
    }
    s.remove("trying");
    if (to == null) {
      s.remove("current");
    } else {
      s.setProperty("current", to);
    }
    s.setProperty("previous", current);
    s.setProperty("switched_at", now());
    write(STATE, s);
    Files.deleteIfExists(versions.resolve(REQUEST));
    say("Quay lại bản " + (to == null ? fallback : to));
    return serve(args.isEmpty() ? List.of("serve") : args);
  }

  private String newest(String not) {
    return ids().stream().filter(id -> !id.equals(not) && intact(id)).findFirst().orElse(null);
  }

  /** Newest first. */
  private List<String> ids() {
    try (Stream<Path> dirs = Files.list(versions)) {
      return dirs.filter(d -> Files.exists(d.resolve(VERSION))).sorted(Comparator.comparing((Path d) -> props(d.resolve(VERSION))
          .getProperty("added", "")).reversed()).map(d -> d.getFileName().toString()).toList();
    } catch (IOException e) {
      return List.of();
    }
  }

  private void list() {
    String current = read(STATE).getProperty("current", "");
    ids().forEach(id -> say((id.equals(current) ? "* " : "  ") + id + "  " + props(versions.resolve(id).resolve(VERSION))
        .getProperty("added", "") + (intact(id) ? "" : "  (hỏng)")));
  }

  /** The jar to run: the chosen version, else one that is whole, else the build of the source folder. */
  Path current() throws IOException {
    Properties s = read(STATE);
    String id = s.getProperty("current");
    if (id != null) {
      for (String x : Stream.concat(Stream.of(id, s.getProperty("previous", "")), ids().stream()).toList()) {
        if (!x.isEmpty() && intact(x)) {
          if (!x.equals(id)) {
            say("Bản " + id + " hỏng, chạy bản " + x);
          }
          return versions.resolve(x).resolve("devmap.jar");
        }
      }
    }
    if (fallback == null || !Files.exists(fallback)) {
      throw new IOException("Không tìm thấy devmap.jar nào để chạy; chạy setup.cmd");
    }
    return fallback;
  }

  boolean intact(String id) {
    Path dir = versions.resolve(id);
    String sha = id.matches("[\\w.-]+") ? props(dir.resolve(VERSION)).getProperty("sha256") : null;
    try {
      return sha != null && sha.equals(sha256(dir.resolve("devmap.jar")));
    } catch (IOException e) {
      return false;
    }
  }

  // ---------------------------------------------------------------- processes

  private Process start(Path jar, List<String> args, boolean trying) throws IOException {
    Path run = jar;
    if (!jar.startsWith(versions)) { // rebuilding target/devmap.jar under a running JVM makes its not-yet-read resources vanish (D-73)
      run = Files.createTempFile("devmap-", ".jar");
      Files.copy(jar, run, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
    }
    boolean windows = File.pathSeparatorChar == ';';
    boolean window = !(windows && args.contains("--background"));
    List<String> argv = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", window ? "java" : "javaw").toString()));
    argv.addAll(jvm);
    argv.addAll(List.of("-Ddevmap.home=" + home, "-Ddevmap.jar=" + jar, "-Ddevmap.launcher=" + self()));
    if (jar.startsWith(versions)) {
      String id = jar.getParent().getFileName().toString();
      argv.add("-Ddevmap.version=" + id);
      argv.add("-Ddevmap.commit=" + props(jar.resolveSibling(VERSION)).getProperty("commit", ""));
    }
    if (trying) {
      // its output goes to a file: without these a Windows JVM writes it in the ANSI codepage
      argv.addAll(List.of("-Ddevmap.trying=true", "-Dstdout.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
          "-Dsun.stderr.encoding=UTF-8"));
    }
    argv.addAll(List.of("-jar", run.toString()));
    argv.addAll(args);
    ProcessBuilder pb = new ProcessBuilder(argv);
    if (trying) {
      Files.deleteIfExists(tryLog());
      pb.redirectErrorStream(true).redirectOutput(tryLog().toFile());
      pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
    } else {
      pb.inheritIO();
    }
    Process p = pb.start();
    Path copy = run;
    if (!run.equals(jar)) {
      p.onExit().thenRun(() -> copy.toFile().delete());
    }
    Runtime.getRuntime().addShutdownHook(new Thread(p::destroy)); // closed console, logging off: DevMap goes too
    return p;
  }

  private static String self() {
    return Path.of(System.getProperty("java.class.path").split(File.pathSeparator)[0]).toAbsolutePath().toString();
  }

  private static void stop(Process p) throws InterruptedException {
    if (p == null) {
      return;
    }
    p.descendants().forEach(ProcessHandle::destroyForcibly);
    p.destroyForcibly().waitFor(20, TimeUnit.SECONDS);
  }

  /** Whether no DevMap holds the lock of this home. */
  private boolean free() throws IOException {
    Files.createDirectories(home);
    try (FileChannel c = FileChannel.open(home.resolve("serve.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock l = c.tryLock()) {
      return l != null;
    }
  }

  private void waitFree() throws IOException, InterruptedException {
    for (int i = 0; i < 40 && !free(); i++) {
      Thread.sleep(250);
    }
    Files.deleteIfExists(home.resolve("serve.url")); // only the new process may write the next one
  }

  /** "200 body" or "503 body"; "" when nobody answers. The address and token are the ones DevMap wrote for this machine. */
  private String call(String method, String path) {
    try {
      URI link = URI.create(Files.readAllLines(home.resolve("serve.url")).get(0).trim());
      HttpURLConnection c = (HttpURLConnection) link.resolve(path).toURL().openConnection();
      c.setRequestMethod(method);
      c.setConnectTimeout(2000);
      c.setReadTimeout(20000);
      c.setRequestProperty("X-DevMap-Token", link.getQuery().substring("token=".length()));
      int code = c.getResponseCode();
      try (InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream()) {
        return code + " \n" + (in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8));
      }
    } catch (IOException | RuntimeException e) {
      return "";
    }
  }

  // ---------------------------------------------------------------- files

  private Path tryLog() {
    return versions.resolve("trying.log");
  }

  /** What the build printed, then the end of devmap.log (in the background DevMap writes there itself). */
  private String tail() {
    StringBuilder out = new StringBuilder();
    for (Path f : List.of(tryLog(), home.resolve("logs").resolve("devmap.log"))) {
      try {
        if (Files.size(f) > 0 && out.length() == 0) {
          String text = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
          out.append(text.substring(Math.max(0, text.length() - LOG_TAIL)));
        }
      } catch (IOException e) {
        // no log
      }
    }
    return out.toString();
  }

  Properties read(String name) {
    return props(versions.resolve(name));
  }

  private static Properties props(Path file) {
    Properties p = new Properties();
    try (var in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      p.load(in);
    } catch (IOException | IllegalArgumentException e) {
      return new Properties(); // missing or broken: as if it said nothing
    }
    return p;
  }

  private void write(String name, Properties p) throws IOException {
    save(versions.resolve(name), p);
  }

  /** Written next to it, forced to the disk, then renamed over it. */
  public static void save(Path file, Properties p) throws IOException {
    Files.createDirectories(file.getParent());
    Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
    try (FileOutputStream out = new FileOutputStream(tmp.toFile())) {
      p.store(out, null);
      out.getFD().sync();
    }
    try {
      Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  public static String sha256(Path file) throws IOException {
    try (InputStream in = Files.newInputStream(file)) {
      MessageDigest d = MessageDigest.getInstance("SHA-256");
      byte[] buf = new byte[1 << 16];
      for (int n = in.read(buf); n > 0; n = in.read(buf)) {
        d.update(buf, 0, n);
      }
      return HexFormat.of().formatHex(d.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String now() {
    return LocalDateTime.now().format(TIME);
  }

  private static String clip(String s) {
    return s.length() <= 300 ? s : s.substring(0, 300);
  }

  private static void say(String text) {
    System.out.println(text);
  }
}
