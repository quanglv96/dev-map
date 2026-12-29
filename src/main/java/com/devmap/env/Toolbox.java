package com.devmap.env;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The tools of this machine and the ones DevMap installed under &lt;home&gt;/tools (BR-31 → BR-33, BR-35). Nothing outside that folder
 * is written: no PATH, no JAVA_HOME, no registry. A tool is unpacked next to its place and moved in at the end, so a broken install
 * never replaces one that works.
 */
@Component
public class Toolbox {

  /** home: what JAVA_HOME would be; own: installed by DevMap. */
  public record Tool(String version, Path home, boolean own) {
  }

  private static final boolean WINDOWS = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
  private static final String PARTIAL = ".partial-";
  private static final Map<String, String> EXE = Map.of("jdk", "javac", "node", "node", "maven", "mvn", "python", "python");
  private static final Map<String, String> FOLDER = Map.of("jdk", "jdk-", "node", "node-", "maven", "apache-maven-", "python", "python-");

  private final Path tools;
  private final ToolSources sources;
  private final Map<String, String> machine;
  /** Executable → its version, asked once per run of DevMap; "" = it does not run. */
  private final Map<Path, String> asked = new ConcurrentHashMap<>();

  @Autowired
  public Toolbox(@Value("${devmap.home:${user.home}/.devmap}") Path home, ToolSources sources) {
    this(home, sources, System.getenv());
  }

  /** machine: the environment DevMap runs in; tests pass one without the tools. */
  public Toolbox(Path home, ToolSources sources, Map<String, String> machine) {
    this.tools = home.resolve("tools");
    this.sources = sources;
    this.machine = machine;
  }

  public Path folder() {
    return tools;
  }

  public Map<String, String> machine() {
    return machine;
  }

  /** The PMO installed something by hand: look again. */
  public void forget() {
    asked.clear();
  }

  /** Leftovers of an install that was cut off (DevMap killed): never a finished tool, so they go. */
  public void clean() {
    for (Path p : children()) {
      if (p.getFileName().toString().startsWith(PARTIAL)) {
        delete(p);
      }
    }
  }

  /**
   * What a command of this kind would run with: the machine's tool when it is new enough, else the one DevMap installed. A newer
   * release than the project names is accepted (javac --release, Node LTS); null = nothing here fits.
   */
  public Tool fitting(String kind, String version) {
    Tool m = onMachine(kind);
    if (m != null && (version == null || ProjectTools.compare(m.version(), version) >= 0)) {
      return m;
    }
    return installed(kind).stream().filter(t -> version == null || ProjectTools.compare(t.version(), version) >= 0)
        .min(Comparator.comparing(Tool::version, ProjectTools::compare)).orElse(null); // the closest one above what is asked for
  }

  List<Tool> installed(String kind) {
    List<Tool> out = new ArrayList<>();
    for (Path p : children()) {
      Matcher m = Pattern.compile(Pattern.quote(FOLDER.get(kind)) + "(\\d+(?:\\.\\d+)*)").matcher(p.getFileName().toString());
      if (m.matches() && exe(kind, p) != null) {
        out.add(new Tool(m.group(1), p, true));
      }
    }
    return out;
  }

  private List<Path> children() {
    if (!Files.isDirectory(tools)) {
      return List.of();
    }
    try (Stream<Path> all = Files.list(tools)) {
      return all.filter(Files::isDirectory).toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** A tool DevMap only gives guidance for: is it on the PATH at all? */
  boolean has(String name) {
    return onPath().stream().anyMatch(d -> in(d, name) != null);
  }

  private List<Path> onPath() {
    List<Path> dirs = new ArrayList<>();
    String path = value("PATH");
    for (String d : path == null ? new String[0] : path.split(Pattern.quote(java.io.File.pathSeparator))) {
      try {
        if (!d.isBlank()) {
          dirs.add(Path.of(d.replace("\"", "")));
        }
      } catch (java.nio.file.InvalidPathException e) {
        // a broken PATH entry holds no tool
      }
    }
    return dirs;
  }

  private Tool onMachine(String kind) {
    List<Path> dirs = onPath();
    String javaHome = value("JAVA_HOME");
    if (kind.equals("jdk") && javaHome != null && !javaHome.isBlank()) {
      dirs.add(0, Path.of(javaHome, "bin"));
    }
    for (Path d : dirs) {
      Path exe = in(d, EXE.get(kind));
      exe = exe == null && kind.equals("python") ? in(d, "python3") : exe;
      String v = exe == null ? "" : kind.equals("maven") ? "999" : asked.computeIfAbsent(exe, e -> ask(e, kind));
      if (!v.isEmpty()) {
        return new Tool(v, d.getFileName() != null && d.endsWith("bin") ? d.getParent() : d, false);
      }
    }
    return null;
  }

  /** "Path" on Windows. */
  private String value(String name) {
    return machine.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name)).map(Map.Entry::getValue).findFirst().orElse(null);
  }

  private static Path in(Path dir, String name) {
    for (String ext : WINDOWS ? List.of(".exe", ".cmd", ".bat") : List.of("")) {
      Path f = dir.resolve(name + ext);
      if (Files.isRegularFile(f)) {
        return f;
      }
    }
    return null;
  }

  private static String ask(Path exe, String kind) {
    try {
      Process p = new ProcessBuilder(exe.toString(), kind.equals("jdk") ? "-version" : "--version").redirectErrorStream(true).start();
      p.getOutputStream().close();
      if (!p.waitFor(20, TimeUnit.SECONDS)) {
        p.destroyForcibly();
        return "";
      }
      String v = p.exitValue() == 0 ? ProjectTools.NUMBERS.apply(new String(p.getInputStream().readAllBytes(),
          java.nio.charset.StandardCharsets.UTF_8)) : null;
      return v == null ? "" : kind.equals("jdk") ? ProjectTools.release(v) + v.substring(Math.min(v.length(), v.startsWith("1.") ? 3
          : ProjectTools.release(v).length())) : v;
    } catch (IOException e) {
      return "";
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return "";
    }
  }

  /** Folders a tool puts on the PATH of a gate command. */
  static List<Path> bin(String kind, Path home) {
    return WINDOWS && kind.equals("node") ? List.of(home)
        : WINDOWS && kind.equals("python") ? List.of(home, home.resolve("Scripts")) : List.of(home.resolve("bin"));
  }

  private static Path exe(String kind, Path home) {
    return bin(kind, home).stream().map(d -> in(d, EXE.get(kind))).filter(java.util.Objects::nonNull).findFirst().orElse(null);
  }

  /** BR-31 / BR-32: download, check, unpack, move in. Returns the installed tool; on any failure nothing of it stays (BR-35). */
  public Tool install(String kind, String version) throws IOException, InterruptedException {
    Files.createDirectories(tools);
    Path work = Files.createDirectory(tools.resolve(PARTIAL + UUID.randomUUID()));
    try {
      ToolSources.Archive a = sources.find(kind, version);
      Path place = tools.resolve(FOLDER.get(kind) + a.version());
      if (Files.isDirectory(place) && exe(kind, place) != null) {
        return new Tool(a.version(), place, true);
      }
      String name = a.url().getPath().substring(a.url().getPath().lastIndexOf('/') + 1);
      Path file = work.resolve(name);
      sources.download(a, file);
      String sum = checksum(file, a.algorithm());
      if (!sum.equalsIgnoreCase(a.checksum())) {
        throw new IOException("Checksum của " + name + " không khớp bản nhà phát hành công bố, đã bỏ file tải về");
      }
      Path unpacked = Files.createDirectory(work.resolve("x"));
      unpack(file, unpacked);
      Path home = home(kind, unpacked);
      if (home == null) {
        throw new IOException(name + " không chứa " + EXE.get(kind));
      }
      if (Files.exists(place)) {
        delete(place); // a folder of that name without the tool in it: an old broken copy
      }
      move(home, place);
      return new Tool(a.version(), place, true);
    } finally {
      delete(work);
    }
  }

  /** Windows may hold a fresh file for a moment (virus scanner): try again before giving up. */
  private static void move(Path from, Path to) throws IOException, InterruptedException {
    for (int i = 0;; i++) {
      try {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        return;
      } catch (IOException e) {
        if (i == 20) {
          throw e;
        }
        Thread.sleep(500);
      }
    }
  }

  private static String checksum(Path file, String algorithm) throws IOException {
    try (var in = Files.newInputStream(file)) {
      MessageDigest md = MessageDigest.getInstance(algorithm);
      byte[] buf = new byte[1 << 16];
      for (int n = in.read(buf); n > 0; n = in.read(buf)) {
        md.update(buf, 0, n);
      }
      return HexFormat.of().formatHex(md.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IOException("Không có thuật toán checksum " + algorithm, e);
    }
  }

  /** The folder that has the executable in its usual place, whatever the archive wraps it in ("Contents/Home", "tools"). */
  private static Path home(String kind, Path root) throws IOException {
    try (Stream<Path> dirs = Files.walk(root, 4)) {
      return dirs.filter(Files::isDirectory).filter(d -> exe(kind, d) != null).findFirst().orElse(null);
    }
  }

  private static void unpack(Path file, Path to) throws IOException, InterruptedException {
    if (file.toString().endsWith(".tar.gz")) { // keeps the executable bits, which java.util.zip does not
      Process p = new ProcessBuilder("tar", "-xzf", file.toString(), "-C", to.toString()).redirectErrorStream(true)
          .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
      if (!p.waitFor(10, TimeUnit.MINUTES) || p.exitValue() != 0) {
        p.destroyForcibly();
        throw new IOException("Không giải nén được " + file.getFileName());
      }
      return;
    }
    try (ZipFile zip = new ZipFile(file.toFile())) {
      for (ZipEntry e : java.util.Collections.list(zip.entries())) {
        Path out = to.resolve(e.getName()).normalize();
        if (!out.startsWith(to)) {
          throw new IOException("File nén có đường dẫn ra ngoài: " + e.getName());
        }
        if (e.isDirectory()) {
          Files.createDirectories(out);
        } else {
          Files.createDirectories(out.getParent());
          try (var in = zip.getInputStream(e)) {
            Files.copy(in, out);
          }
        }
      }
    }
  }

  static void delete(Path dir) {
    try (Stream<Path> all = Files.walk(dir)) {
      all.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
    } catch (IOException | UncheckedIOException e) {
      // in use now: clean() takes it at the next start
    }
  }
}
