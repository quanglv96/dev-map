package com.devmap.rule;

import com.devmap.config.CleanCodeConfig;
import com.devmap.graph.CodeShape;
import com.devmap.graph.CodeShape.Fn;
import com.devmap.graph.CodeShape.Type;
import com.devmap.graph.JavaCalls;
import com.devmap.graph.SourceIndexer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * FR-231 → FR-238: is the code a ticket wrote as small and plain as it can be? Looks only at functions and lines of the diff (NFR-16);
 * everything runs in this process on local files, so no tool has to be installed (D-109). Test sources are not judged.
 */
public final class CleanGate {

  /** The checks, as named in reports, history and the monthly numbers. */
  public static final String UNUSED = "unused";
  public static final String UNPLANNED = "unplanned";
  public static final String COMPLEXITY = "complexity";
  public static final String DUPLICATE = "duplicate";
  public static final String ABSTRACTION = "abstraction";
  public static final String COVERAGE = "coverage";
  public static final String LAYERING = "layering";

  /** level: error | warn. symbol: what a reason in changes.md names. */
  public record Violation(String check, String level, String file, int line, String symbol, String message) {

    /** One line for the agent (FR-239); ToolOutput.errors recognises the "error" ones. */
    @Override
    public String toString() {
      return file + ":" + line + ": " + level + " [" + check + "] `" + symbol + "` " + message;
    }

    /** Checks a written reason settles; the others are fixed or waived by the PMO. */
    public boolean excusable() {
      return level.equals("warn") || check.equals(UNUSED) || check.equals(UNPLANNED);
    }
  }

  /** A function or class the ticket created. kind: function | class. */
  public record Created(String kind, String symbol, String file, int line, int complexity) {
  }

  /** complexity: cognitive complexity the ticket added, over the changed files. */
  public record Report(List<Violation> violations, List<Created> created, int complexity, List<String> skipped) {
    public Report {
      violations = List.copyOf(violations);
      created = List.copyOf(created);
      skipped = List.copyOf(skipped);
    }
  }

  /**
   * changed: as GitService.changedLines (an empty set = a new file). base: path → text at the base commit, null when absent. planned:
   * text of the plan's "Được tạo mới" fields, null when the plan has none. coverage: off | warn | error for this ticket's risk level.
   */
  public record Input(Path root, Map<String, Set<Integer>> changed, UnaryOperator<String> base, CleanCodeConfig.Gate cfg, String planned,
      String coverage) {
  }

  /** Spring, JAX-RS, JUnit and lifecycle annotations whose method the framework calls. */
  private static final Pattern FRAMEWORK = Pattern.compile("Override|Bean|PostConstruct|PreDestroy|ExceptionHandler|InitBinder"
      + "|ModelAttribute|.*Mapping|.*Listener|.*Handler|Scheduled|.*Test|Before.*|After.*|Around|Pointcut|GET|POST|PUT|DELETE|PATCH"
      + "|JsonCreator|JsonValue|PrePersist|PreUpdate|PostLoad|Provides|decorator");
  private static final Pattern CONFIG_FILE = Pattern.compile("(^|.*/)(application|bootstrap)[^/]*\\.(ya?ml|properties)$");
  /** Settings read by the framework or a library, not by the repo's code. */
  private static final Set<String> FRAMEWORK_KEYS = Set.of("spring", "server", "management", "logging", "springdoc", "eureka", "feign",
      "resilience4j", "info", "debug", "mybatis", "mybatis-plus", "ribbon", "hystrix");
  private static final Set<String> SKIP_DIRS = Set.of("node_modules", "target", "build", "dist", "out", "bin", "vendor", "generated",
      "coverage", "__pycache__", "venv");
  private static final int MAX_BYTES = 1_000_000;

  private final Input in;
  private final CleanCodeConfig.Gate cfg;
  private final Map<String, String> sources = new TreeMap<>();
  private final Map<String, Set<Integer>> mine = new TreeMap<>();
  private final List<Violation> out = new ArrayList<>();
  private final List<Created> created = new ArrayList<>();
  private final List<String> skipped = new ArrayList<>();
  private JavaCalls calls;
  private int complexity;

  private CleanGate(Input in) {
    this.in = in;
    this.cfg = in.cfg();
  }

  public static Report check(Input in) {
    CleanGate g = new CleanGate(in);
    g.run();
    g.out.sort(Comparator.comparing(Violation::level).thenComparing(Violation::file).thenComparingInt(Violation::line));
    return new Report(g.out, g.created, g.complexity, g.skipped);
  }

  private void run() {
    readSources();
    in.changed().forEach((file, lines) -> {
      String text = sources.get(file);
      if (text != null) {
        Set<Integer> all = new TreeSet<>(lines);
        if (lines.isEmpty()) {
          for (int i = 1; i <= text.split("\n", -1).length; i++) {
            all.add(i);
          }
        }
        mine.put(file, all);
      }
    });
    calls = new JavaCalls(sources.entrySet().stream().filter(e -> e.getKey().endsWith(".java"))
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)));
    Thresholds repo = repoThresholds();
    if (in.planned() == null && !cfg.unplannedCreation().equals("off")) {
      skipped.add("đối chiếu \"Được tạo mới\": plan.md chưa có trường này");
    }
    mine.forEach((file, lines) -> file(file, lines, repo));
    if (cfg.duplication().minLines() + cfg.duplication().minTokens() > 0) {
      Duplicates.find(sources, mine, cfg.duplication().minLines(), cfg.duplication().minTokens())
          .forEach(m -> out.add(new Violation(DUPLICATE, "error", m.file(), m.from(), m.file().substring(m.file().lastIndexOf('/') + 1),
              "dòng " + m.from() + "-" + m.to() + " trùng code có sẵn ở " + m.originFile() + ":" + m.originLine()
                  + "; gọi lại đoạn đó thay vì chép")));
    }
    configKeys();
    layering();
    coverage();
  }

  private void file(String file, Set<Integer> lines, Thresholds repo) {
    CodeShape now = CodeShape.of(file, sources.get(file));
    if (now == null) {
      skipped.add(file + ": không phân tích được cú pháp");
      return;
    }
    CodeShape before = CodeShape.of(file, in.base().apply(file));
    Map<String, Fn> old = new HashMap<>();
    Set<String> oldTypes = new HashSet<>();
    if (before != null) {
      before.functions().forEach(f -> old.put(f.key(), f));
      before.types().forEach(t -> oldTypes.add(t.name()));
      complexity -= before.functions().stream().mapToInt(Fn::complexity).sum();
    }
    complexity += now.functions().stream().mapToInt(Fn::complexity).sum();
    Set<String> keys = now.functions().stream().map(Fn::key).collect(Collectors.toSet());
    Map<String, Type> types = new HashMap<>();
    now.types().forEach(t -> types.put(t.name(), t));
    Set<String> newTypes = new HashSet<>();
    for (Type t : now.types()) {
      if (!oldTypes.contains(t.name())) {
        newTypes.add(t.name());
        created.add(new Created("class", t.name(), file, t.line(), 0));
        planned(file, t.line(), t.name(), null);
        abstraction(file, t, now);
      }
    }
    for (Fn f : now.functions()) {
      if (lines.stream().noneMatch(l -> l >= f.line() && l <= f.end())) {
        continue; // NFR-16: untouched function
      }
      // same name whose old signature is gone: the function changed its parameters, it is not a new one
      Fn was = old.containsKey(f.key()) ? old.get(f.key()) : old.values().stream()
          .filter(o -> o.symbol().equals(f.symbol()) && !keys.contains(o.key())).findFirst().orElse(null);
      if (was == null) {
        newFunction(file, f, types.get(f.owner()), newTypes.contains(f.owner()));
      }
      size(file, f, was, repo.of(file));
      parameters(file, f, was, types.get(f.owner()));
    }
    now.fields().stream().filter(x -> !x.used() && lines.contains(x.line())).forEach(x -> warn(file, x.line(), x.symbol(),
        "field mới không có nơi đọc; bỏ nó đi"));
  }

  private void newFunction(String file, Fn f, Type owner, boolean ownerNew) {
    if (f.accessor() || f.annotations().contains("Override")) {
      return;
    }
    created.add(new Created("function", f.symbol(), file, f.line(), f.complexity()));
    planned(file, f.line(), f.symbol(), ownerNew ? f.owner() : null);
    if (cfg.unusedNewFunction().equals("off") || entryPoint(f, owner) || Glob.any(cfg.publicApiPaths(), file) && f.isPublic()
        || called(file, f)) {
      return;
    }
    add(UNUSED, cfg.unusedNewFunction(), file, f.line(), f.symbol(),
        "hàm mới không có nơi gọi; bỏ nó đi, hoặc ghi lý do bằng explain_change nếu framework gọi");
  }

  /** FR-230: something created outside "Được tạo mới" needs a reason; a method of a planned new class is planned with it. */
  private void planned(String file, int line, String symbol, String plannedOwner) {
    if (in.planned() == null || cfg.unplannedCreation().equals("off")) {
      return;
    }
    String name = symbol.substring(symbol.lastIndexOf('.') + 1);
    if (!mentions(in.planned(), name) && (plannedOwner == null || !mentions(in.planned(), plannedOwner))) {
      add(UNPLANNED, cfg.unplannedCreation(), file, line, symbol,
          "không có trong \"Được tạo mới\" của plan.md; dùng lại code có sẵn, hoặc ghi lý do một dòng bằng explain_change");
    }
  }

  private static boolean mentions(String text, String name) {
    return Pattern.compile("(?<![\\w$])" + Pattern.quote(name) + "(?![\\w$])").matcher(text).find();
  }

  private boolean entryPoint(Fn f, Type owner) {
    Set<String> marks = new HashSet<>(f.annotations());
    if (owner != null) {
      marks.addAll(owner.annotations());
    }
    return f.name().equals("main") || f.annotations().stream().anyMatch(a -> FRAMEWORK.matcher(a).matches())
        || marks.stream().anyMatch(a -> cfg.entryPointAnnotations().contains(a) || a.equals("Controller") || a.equals("FeignClient"));
  }

  /** The graph only knows the base branch, so callers are looked up in the files on disk. */
  private boolean called(String file, Fn f) {
    if (file.endsWith(".java")) {
      return calls.called(f.name(), f.params().size(), file, f.line(), f.end());
    }
    // ponytail: other languages by name: any mention outside the function itself counts as a use
    String family = family(file);
    Pattern word = Pattern.compile("(?<![\\w$])" + Pattern.quote(f.name()) + "(?![\\w$])");
    return sources.entrySet().stream().filter(e -> family(e.getKey()).equals(family)).anyMatch(e -> {
      String[] ls = Duplicates.withoutComments(e.getKey(), e.getValue()).split("\n", -1);
      for (int i = 0; i < ls.length; i++) {
        if ((!e.getKey().equals(file) || i + 1 < f.line() || i + 1 > f.end()) && word.matcher(ls[i]).find()) {
          return true;
        }
      }
      return false;
    });
  }

  private static String family(String file) {
    return file.endsWith(".java") ? "java" : file.endsWith(".py") ? "py" : file.endsWith(".go") ? "go" : "js";
  }

  private void size(String file, Fn f, Fn was, Limits repo) {
    int max = repo.complexity() ? 0 : cfg.cognitiveComplexity().max();
    int before = was == null ? 0 : was.complexity();
    if (max > 0 && (f.complexity() > max && f.complexity() > before
        || was != null && f.complexity() - before > cfg.cognitiveComplexity().maxIncrease())) {
      add(COMPLEXITY, "error", file, f.line(), f.symbol(), "độ phức tạp " + (was == null ? "" : before + " → ") + f.complexity()
          + " (tối đa " + max + (was == null ? "" : ", tăng tối đa " + cfg.cognitiveComplexity().maxIncrease())
          + "); tách điều kiện, thoát sớm");
    }
    if (!repo.length() && cfg.methodLength() > 0 && f.lines() > cfg.methodLength() && (was == null || f.lines() > was.lines())) {
      add(COMPLEXITY, "error", file, f.line(), f.symbol(), "dài " + f.lines() + " dòng (tối đa " + cfg.methodLength() + ")");
    }
    if (!repo.depth() && cfg.nestingDepth() > 0 && f.depth() > cfg.nestingDepth() && (was == null || f.depth() > was.depth())) {
      add(COMPLEXITY, "error", file, f.line(), f.symbol(), "lồng " + f.depth() + " tầng (tối đa " + cfg.nestingDepth()
          + "); thoát sớm để bớt tầng");
    }
  }

  private void parameters(String file, Fn f, Fn was, Type owner) {
    if (entryPoint(f, owner)) {
      return; // the caller fixes the signature
    }
    f.unusedParams().stream().filter(p -> was == null || !was.params().contains(p))
        .forEach(p -> warn(file, f.line(), f.symbol(), "tham số mới \"" + p + "\" không được dùng; bỏ nó đi"));
  }

  /** FR-235: an interface or abstract class with one implementation, a class that only wraps one call. Java only. */
  private void abstraction(String file, Type t, CodeShape shape) {
    if (cfg.speculativeAbstraction().equals("off") || !shape.lang().equals("java")) {
      return;
    }
    if ((t.kind().equals("interface") || t.kind().equals("abstract")) && t.annotations().isEmpty()) {
      List<String> impl = new ArrayList<>();
      sources.forEach((f, text) -> {
        if (f.endsWith(".java") && text.contains(t.name())) {
          CodeShape s = CodeShape.of(f, text);
          if (s != null) {
            s.types().stream().filter(x -> x.supers().contains(t.name())).forEach(x -> impl.add(x.name()));
          }
        }
      });
      if (impl.size() == 1) {
        warn(file, t.line(), t.name(), (t.kind().equals("interface") ? "interface" : "abstract class") + " mới chỉ có một cài đặt ("
            + impl.get(0) + "); dùng thẳng class đó");
      }
    }
    List<Fn> methods = shape.functions().stream().filter(f -> f.owner().equals(t.name())).toList();
    if (t.kind().equals("class") && methods.size() == 1 && methods.get(0).delegates() && !entryPoint(methods.get(0), t)) {
      warn(file, t.line(), t.name(), "class mới chỉ bọc lại một lời gọi; gọi thẳng nơi kia");
    }
  }

  /** FR-235: a new setting nobody reads. */
  private void configKeys() {
    if (cfg.speculativeAbstraction().equals("off")) {
      return;
    }
    in.changed().forEach((file, lines) -> {
      if (!CONFIG_FILE.matcher(file).matches()) {
        return;
      }
      String text = read(in.root().resolve(file));
      if (text == null) {
        return;
      }
      keys(file, text).forEach((line, key) -> {
        String leaf = key.substring(key.lastIndexOf('.') + 1);
        if ((lines.isEmpty() || lines.contains(line)) && !FRAMEWORK_KEYS.contains(key.split("\\.")[0]) && !read(key, leaf)) {
          warn(file, line, key, "cấu hình mới không có nơi đọc; bỏ nó đi");
        }
      });
    });
  }

  private boolean read(String key, String leaf) {
    Matcher m = Pattern.compile("-(\\w)").matcher(leaf);
    String camel = m.replaceAll(r -> r.group(1).toUpperCase(java.util.Locale.ROOT));
    return sources.values().stream().anyMatch(s -> s.contains(key) || mentions(s, camel));
  }

  /** line → full key of every leaf of a .properties or .yml file. */
  private static Map<Integer, String> keys(String file, String text) {
    Map<Integer, String> found = new TreeMap<>();
    String[] lines = text.split("\n", -1);
    TreeMap<Integer, String> path = new TreeMap<>(); // indent → key
    for (int i = 0; i < lines.length; i++) {
      String l = lines[i].replace("\r", "");
      Matcher m = Pattern.compile(file.endsWith(".properties") ? "^()([\\w.\\-\\[\\]]+)\\s*=(.*)$"
          : "^(\\s*)([\\w.\\-]+):(\\s.*|)$").matcher(l);
      if (!m.matches()) {
        continue;
      }
      path.tailMap(m.group(1).length(), true).clear();
      path.put(m.group(1).length(), m.group(2));
      if (!m.group(3).isBlank()) {
        found.put(i + 1, String.join(".", path.values()));
      }
    }
    return found;
  }

  /** FR-238: Controller → Service → Repository on the lines of the ticket. */
  private void layering() {
    if (cfg.layering().equals("off") || mine.keySet().stream().noneMatch(f -> f.endsWith(".java"))) {
      return;
    }
    LayerChecker.check(in.root()).stream().filter(v -> mine.getOrDefault(v.file(), Set.of()).contains(v.line()))
        .forEach(v -> add(LAYERING, cfg.layering(), v.file(), v.line(), v.controller(), "gọi thẳng " + v.repository()
            + "; đi qua Service"));
  }

  private void coverage() {
    if (in.coverage().equals("off") || mine.isEmpty()) {
      return;
    }
    Map<String, Set<Integer>> missed = Coverage.uncovered(in.root(), mine);
    if (missed == null) {
      skipped.add("dòng mới không có test: không thấy báo cáo coverage mới (JaCoCo XML, lcov, coverage.xml, cover.out) sau khi chạy test");
      return;
    }
    missed.forEach((file, lines) -> add(COVERAGE, in.coverage(), file, lines.iterator().next(), file.substring(file.lastIndexOf('/') + 1),
        lines.size() + " dòng mới không có test chạy qua: " + ranges(lines) + "; thêm test hoặc bỏ code đó"));
  }

  private static String ranges(Set<Integer> lines) {
    List<String> parts = new ArrayList<>();
    int from = -1;
    int last = -2;
    for (int l : lines) {
      if (l != last + 1) {
        if (from > 0) {
          parts.add(from == last ? "" + from : from + "-" + last);
        }
        from = l;
      }
      last = l;
    }
    parts.add(from == last ? "" + from : from + "-" + last);
    return String.join(", ", parts.subList(0, Math.min(10, parts.size()))) + (parts.size() > 10 ? "…" : "");
  }

  private void warn(String file, int line, String symbol, String message) {
    add(ABSTRACTION, cfg.speculativeAbstraction(), file, line, symbol, message);
  }

  private void add(String check, String level, String file, int line, String symbol, String message) {
    if (!level.equals("off")) {
      out.add(new Violation(check, level, file, line, symbol, message));
    }
  }

  // ---------------------------------------------------------------- the repo's own rules and files

  /** true = the repo's own lint config already limits this, so DevMap's threshold stays out of the way. */
  private record Limits(boolean complexity, boolean length, boolean depth) {
  }

  private record Thresholds(Limits java, Limits js, Limits python, Limits go) {
    Limits of(String file) {
      return file.endsWith(".java") ? java : file.endsWith(".py") ? python : file.endsWith(".go") ? go : js;
    }
  }

  private Thresholds repoThresholds() {
    Limits java = limits("(checkstyle|pmd|ruleset)[^/]*\\.xml", "CognitiveComplexity|CyclomaticComplexity",
        "\"MethodLength\"|NcssCount", "Nested(If|For|Try)Depth|AvoidDeeplyNestedIfStmts");
    Limits js = limits("\\.eslintrc[^/]*|eslint\\.config\\.[cm]?[jt]s", "complexity", "max-lines-per-function", "max-depth");
    Limits py = limits("pyproject\\.toml|ruff\\.toml|\\.flake8|setup\\.cfg", "C901|mccabe|max-complexity", "PLR0915", "PLR1702");
    Limits go = limits("\\.golangci\\.ya?ml", "gocognit|gocyclo|cyclop", "funlen", "nestif");
    return new Thresholds(java, js, py, go);
  }

  private Limits limits(String files, String complexityRule, String lengthRule, String depthRule) {
    StringBuilder text = new StringBuilder();
    Pattern name = Pattern.compile(files);
    for (String dir : List.of("", "config", "config/checkstyle", "config/pmd", "checkstyle")) {
      try (var list = Files.list(in.root().resolve(dir))) {
        list.filter(f -> name.matcher(f.getFileName().toString()).matches() && Files.isRegularFile(f))
            .forEach(f -> text.append(read(f)).append('\n'));
      } catch (IOException e) {
        // no such folder
      }
    }
    Limits l = new Limits(Pattern.compile(complexityRule).matcher(text).find(), Pattern.compile(lengthRule).matcher(text).find(),
        Pattern.compile(depthRule).matcher(text).find());
    if (l.complexity() || l.length() || l.depth()) {
      skipped.add("ngưỡng do cấu hình lint của repo quyết: " + (l.complexity() ? "độ phức tạp " : "") + (l.length() ? "độ dài method " : "")
          + (l.depth() ? "độ sâu lồng" : ""));
    }
    return l;
  }

  /** Every main source file on disk; tests, build output and secret files are never read (SourceIndexer.indexable). */
  private void readSources() {
    SourceIndexer indexer = new SourceIndexer();
    Path root = in.root();
    try {
      Files.walkFileTree(root, new SimpleFileVisitor<>() {
        @Override
        public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) {
          String n = d.equals(root) ? "" : d.getFileName().toString();
          return n.startsWith(".") || SKIP_DIRS.contains(n) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
          String rel = root.relativize(f).toString().replace('\\', '/');
          if (a.size() <= MAX_BYTES && CodeShape.supports(rel) && indexer.indexable(rel)) {
            String text = read(f);
            if (text != null) {
              sources.put(rel, text);
            }
          }
          return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path f, IOException e) {
          return FileVisitResult.CONTINUE;
        }
      });
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String read(Path f) {
    try {
      return Files.readString(f).replace("\r\n", "\n");
    } catch (IOException e) {
      return null; // gone or not UTF-8
    }
  }
}
