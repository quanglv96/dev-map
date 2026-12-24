package com.devmap.rule;

import com.devmap.config.CleanCodeConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * FR-251: right after Dev edited a file, format it and lint it, and tell the agent in the same turn. Only the edited lines count
 * (NFR-16): a formatter that would rewrite the rest of an old file is undone, a lint error elsewhere is not reported. A missing tool is
 * silently skipped here; devmap doctor names it (NFR-20).
 */
public final class EditHook {

  private static final long SECONDS = 5; // NFR-18, for all commands of one edit
  private static final int MAX_LINES = 10;
  /** Also what keeps a file name from being read as an option or by a shell. */
  private static final Pattern SAFE = Pattern.compile("[\\w./@-]+");
  private static final Pattern LINE = Pattern.compile(":(\\d+)(?::|\\b)");
  private static final ObjectMapper JSON = new ObjectMapper();

  /** Lines first..last (from 1) of the new text differ from the old one; tail: unchanged lines after them. */
  private record Region(int first, int last, int tail) {
    static Region of(List<String> before, List<String> after) {
      int head = 0;
      while (head < before.size() && head < after.size() && before.get(head).equals(after.get(head))) {
        head++;
      }
      int tail = 0;
      while (tail < before.size() - head && tail < after.size() - head
          && before.get(before.size() - 1 - tail).equals(after.get(after.size() - 1 - tail))) {
        tail++;
      }
      return new Region(head + 1, after.size() - tail, tail);
    }

    boolean has(int line) {
      return line >= first && line <= last;
    }
  }

  private EditHook() {
  }

  /** before: the file's text before the edit, null for a new file. Returns "" or lines for the agent (not masked). */
  public static String after(Path root, String rel, String before, CleanCodeConfig.Hooks cfg) {
    if (!SAFE.matcher(rel).matches() || rel.startsWith("-") || !cfg.formatOnEdit() && !cfg.lintOnEdit()) {
      return "";
    }
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(SECONDS);
    String ext = rel.substring(rel.lastIndexOf('.') + 1);
    Path f = root.resolve(rel);
    List<String> out = new ArrayList<>();
    try {
      if (cfg.formatOnEdit()) {
        String mine = Files.readString(f);
        String note = format(root, rel, ext, before, mine, cfg.formatCommands().get(ext), end);
        if (!note.isEmpty()) {
          out.add(note);
        }
      }
      if (cfg.lintOnEdit()) {
        String now = Files.readString(f);
        Region r = Region.of(lines(before), lines(now));
        List<String> errors = lint(root, rel, ext, before, now, r, cfg.lintCommands().get(ext), end);
        errors.stream().limit(MAX_LINES).forEach(out::add);
        if (errors.size() > MAX_LINES) {
          out.add("…còn " + (errors.size() - MAX_LINES) + " lỗi nữa");
        }
      }
    } catch (IOException e) {
      return ""; // not UTF-8 or just removed: nothing to say about it
    }
    return out.isEmpty() ? "" : "\nHook: " + String.join("\n- ", out);
  }

  // ---------------------------------------------------------------- format

  private static String format(Path root, String rel, String ext, String before, String mine, String custom, long end) throws IOException {
    Path f = root.resolve(rel);
    if (custom == null && ext.equals("java")) {
      String tidy = tidy(before, mine);
      if (!tidy.equals(mine)) {
        Files.writeString(f, tidy);
        return "đã sửa khoảng trắng ở các dòng vừa viết; lấy lại đoạn code trước khi sửa tiếp";
      }
      return "";
    }
    List<String> cmd = custom != null ? command(custom, rel) : switch (ext) {
      case "ts", "tsx", "js", "jsx", "mjs", "cjs", "css", "html", "vue" -> prettier(root, rel);
      case "py" -> configured(root, "ruff") ? List.of("ruff", "format", "--quiet", rel) : List.of();
      case "go" -> List.of("gofmt", "-w", rel);
      default -> List.<String>of();
    };
    Output o = run(root, cmd, end);
    if (o == null) {
      return "";
    }
    String now = Files.readString(f);
    if (o.exit() != 0) {
      if (!now.equals(mine)) {
        Files.writeString(f, mine);
      }
      return "formatter báo lỗi: " + firstLines(o.text(), 3);
    }
    if (now.equals(mine)) {
      return "";
    }
    if (before != null && !keepsRest(lines(before), lines(mine), lines(now))) {
      Files.writeString(f, mine);
      return ""; // the old part of the file is not formatted: reformatting it is not this ticket's work
    }
    return "đã format file; lấy lại đoạn code trước khi sửa tiếp";
  }

  private static boolean keepsRest(List<String> before, List<String> mine, List<String> now) {
    Region r = Region.of(before, mine);
    int head = r.first() - 1;
    return now.size() >= head + r.tail() && now.subList(0, head).equals(mine.subList(0, head))
        && now.subList(now.size() - r.tail(), now.size()).equals(mine.subList(mine.size() - r.tail(), mine.size()));
  }

  /** Java without a formatter command: trailing blanks, tabs in a file indented with spaces, the final newline. Edited lines only. */
  static String tidy(String before, String mine) {
    String nl = mine.contains("\r\n") ? "\r\n" : "\n";
    List<String> now = new ArrayList<>(lines(mine));
    Region r = Region.of(lines(before), now);
    boolean spaces = now.stream().filter(l -> l.startsWith("  ")).count() >= now.stream().filter(l -> l.startsWith("\t")).count();
    boolean two = now.stream().anyMatch(l -> l.matches("  \\S.*"));
    for (int i = r.first() - 1; i < r.last(); i++) {
      String l = now.get(i).stripTrailing();
      String indent = l.substring(0, l.length() - l.stripLeading().length());
      now.set(i, spaces ? indent.replace("\t", two ? "  " : "    ") + l.stripLeading() : l);
    }
    String out = String.join(nl, now);
    return r.tail() == 0 && !out.endsWith("\n") ? out + nl : out;
  }

  // ---------------------------------------------------------------- lint

  private static List<String> lint(Path root, String rel, String ext, String before, String text, Region r,
      String custom, long end) {
    if (custom != null) {
      Output o = run(root, command(custom, rel), end);
      return o == null || o.exit() == 0 ? List.of() : o.text().lines().map(String::strip).filter(l -> !l.isEmpty()).filter(l -> {
        Matcher m = LINE.matcher(l);
        return !m.find() || r.has(Integer.parseInt(m.group(1)));
      }).toList();
    }
    return switch (ext) {
      case "java" -> java(rel, before, text);
      case "ts", "tsx", "js", "jsx", "mjs", "cjs" -> eslint(root, rel, r, end);
      case "py" -> ruff(root, rel, r, end);
      default -> List.of();
    };
  }

  private static List<String> java(String rel, String before, String text) {
    ParseResult<CompilationUnit> p = new JavaParser(new ParserConfiguration()
        .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)).parse(text);
    if (!p.isSuccessful()) {
      return p.getProblems().stream().map(x -> rel + ":" + x.getLocation().flatMap(l -> l.getBegin().getRange()).map(g -> g.begin.line)
          .orElse(0) + ": lỗi cú pháp: " + firstLines(x.getMessage(), 1)).toList();
    }
    List<String> out = new ArrayList<>();
    for (ImportDeclaration i : p.getResult().orElseThrow().getImports()) {
      // anywhere in the file: removing the last use of an import is this edit's doing; one unused before it is old
      if (!i.isAsterisk() && unused(i, text) && (before == null || !before.contains(i.getNameAsString() + ";") || !unused(i, before))) {
        out.add(rel + ":" + i.getBegin().map(b -> b.line).orElse(0) + ": import không dùng " + i.getNameAsString());
      }
    }
    return out;
  }

  private static boolean unused(ImportDeclaration i, String text) {
    return !Pattern.compile("\\b" + Pattern.quote(i.getName().getIdentifier()) + "\\b")
        .matcher(text.replaceAll("(?m)^import .*$", "")).find();
  }

  private static List<String> eslint(Path root, String rel, Region r, long end) {
    Path bin = root.resolve("node_modules/eslint/bin/eslint.js");
    if (!Files.isRegularFile(bin)) {
      return List.of();
    }
    Output o = run(root, List.of("node", "node_modules/eslint/bin/eslint.js", "--format", "json", rel), end);
    List<String> out = new ArrayList<>();
    for (JsonNode file : json(o)) {
      for (JsonNode m : file.path("messages")) {
        if (r.has(m.path("line").asInt())) {
          out.add(rel + ":" + m.path("line").asInt() + ": " + m.path("message").asText() + " (" + m.path("ruleId").asText("") + ")");
        }
      }
    }
    return out;
  }

  private static List<String> ruff(Path root, String rel, Region r, long end) {
    List<String> out = new ArrayList<>();
    for (JsonNode m : json(run(root, List.of("ruff", "check", "--quiet", "--output-format", "json", rel), end))) {
      if (r.has(m.path("location").path("row").asInt())) {
        out.add(rel + ":" + m.path("location").path("row").asInt() + ": " + m.path("message").asText() + " (" + m.path("code").asText("")
            + ")");
      }
    }
    return out;
  }

  private static JsonNode json(Output o) {
    try {
      return o == null ? JSON.createArrayNode() : JSON.readTree(o.text().substring(Math.max(0, o.text().indexOf('['))));
    } catch (IOException e) {
      return JSON.createArrayNode(); // the tool printed something else (its own config error): the quality gate shows it
    }
  }

  // ---------------------------------------------------------------- tools

  private static List<String> prettier(Path root, String rel) {
    for (String bin : List.of("node_modules/prettier/bin/prettier.cjs", "node_modules/prettier/bin-prettier.js")) {
      if (Files.isRegularFile(root.resolve(bin)) && configured(root, "prettier")) {
        return List.of("node", bin, "--write", "--log-level", "error", rel);
      }
    }
    return List.of();
  }

  /** The repo asks for this tool itself; DevMap never imposes a whole-file format of its own. */
  private static boolean configured(Path root, String tool) {
    try (Stream<Path> files = Files.list(root)) {
      if (files.anyMatch(f -> f.getFileName().toString().matches("\\.?" + tool + "(rc|\\.).*|\\.?" + tool))) {
        return true;
      }
    } catch (IOException e) {
      return false;
    }
    return read(root.resolve("package.json")).contains("\"prettier\": {") && tool.equals("prettier")
        || read(root.resolve("pyproject.toml")).contains("[tool." + tool);
  }

  /** FR-251 / NFR-20 for devmap doctor: what this repo would need for the hook and the coverage check, one line per missing tool. */
  public static List<String> missing(Path repo) {
    List<String> out = new ArrayList<>();
    if (Files.exists(repo.resolve("package.json"))) {
      if (!Files.isRegularFile(repo.resolve("node_modules/eslint/bin/eslint.js"))) {
        out.add("chưa có ESLint trong node_modules (npm install, hoặc npm i -D eslint)");
      }
      if (prettier(repo, "x.js").isEmpty()) {
        out.add("chưa có Prettier kèm cấu hình (npm i -D prettier và thêm .prettierrc)");
      }
    }
    if ((Files.exists(repo.resolve("pyproject.toml")) || Files.exists(repo.resolve("requirements.txt")))
        && !runs(repo, "ruff", "--version")) {
      out.add("không tìm thấy ruff trên PATH (pip install ruff)");
    }
    if (Files.exists(repo.resolve("go.mod")) && !runs(repo, "go", "version")) {
      out.add("không tìm thấy go/gofmt trên PATH (cài Go)");
    }
    boolean java = Files.exists(repo.resolve("pom.xml")) || Files.exists(repo.resolve("build.gradle"));
    if (java && !(read(repo.resolve("pom.xml")) + read(repo.resolve("build.gradle"))).contains("jacoco")) {
      out.add("build chưa có JaCoCo: kiểm tra \"dòng mới không có test\" sẽ bị bỏ qua (thêm jacoco-maven-plugin, xuất báo cáo XML)");
    }
    return out;
  }

  private static boolean runs(Path dir, String... cmd) {
    Output o = run(dir, List.of(cmd), System.nanoTime() + TimeUnit.SECONDS.toNanos(SECONDS));
    return o != null && o.exit() == 0;
  }

  /** "npx prettier --write {file}" → arguments; split on blanks, never through a shell. "" = turned off. */
  private static List<String> command(String template, String rel) {
    return template.isBlank() ? List.of() : Stream.of(template.strip().split("\\s+")).map(a -> a.replace("{file}", rel)).toList();
  }

  private record Output(int exit, String text) {
  }

  /** null: nothing to run, not installed, or out of time. */
  private static Output run(Path dir, List<String> cmd, long end) {
    long left = end - System.nanoTime();
    if (cmd.isEmpty() || left <= 0) {
      return null;
    }
    Path log = null;
    try {
      log = Files.createTempFile("devmap-hook", ".log"); // a file, not a pipe: a full pipe would block the tool past the limit
      Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
      p.getOutputStream().close();
      if (!p.waitFor(left, TimeUnit.NANOSECONDS)) {
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly().waitFor(2, TimeUnit.SECONDS);
        return null;
      }
      return new Output(p.exitValue(), new String(Files.readAllBytes(log), java.nio.charset.StandardCharsets.UTF_8));
    } catch (IOException e) {
      return null; // not installed
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    } finally {
      try {
        if (log != null) {
          Files.deleteIfExists(log);
        }
      } catch (IOException e) {
        log.toFile().deleteOnExit();
      }
    }
  }

  private static List<String> lines(String text) {
    return text == null ? List.of() : List.of(text.replace("\r\n", "\n").split("\n", -1));
  }

  private static String firstLines(String text, int n) {
    return String.join(" | ", text.lines().map(String::strip).filter(l -> !l.isEmpty()).limit(n).toList());
  }

  private static String read(Path f) {
    try {
      return Files.isRegularFile(f) ? Files.readString(f) : "";
    } catch (IOException e) {
      return "";
    }
  }
}
