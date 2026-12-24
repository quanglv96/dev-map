package com.devmap.ticket;

import com.devmap.rule.CleanGate.Created;
import com.devmap.rule.CleanGate.Violation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * evidence/clean-gate.json (FR-239): what the last clean gate found per repo, and what the simplify step made of it (FR-244). Already
 * masked when written. Reasons are not stored here: they live in changes.md, where Dev may add one after the gate ran.
 */
public record CleanReport(String at, List<Part> repos, Simplified simplified) {

  public static final String FILE = "evidence/clean-gate.json";

  /** estimated: lines (added + removed) of the repo's T-n, null when the plan has none; over: what went past the estimate (FR-236). */
  public record Part(String repo, int files, int added, int removed, Integer estimated, List<String> over, int complexity,
      List<Created> created, List<Violation> violations, List<String> skipped) {
    public Part {
      over = over == null ? List.of() : List.copyOf(over);
      created = created == null ? List.of() : List.copyOf(created);
      violations = violations == null ? List.of() : List.copyOf(violations);
      skipped = skipped == null ? List.of() : List.copyOf(skipped);
    }
  }

  public record Numbers(int added, int removed, int created, int complexity) {
  }

  /** status: accepted | rejected | unchanged; note: why it was rolled back. */
  public record Simplified(String status, Numbers before, Numbers after, String note) {
  }

  public CleanReport {
    repos = repos == null ? List.of() : List.copyOf(repos);
  }

  public CleanReport withSimplified(Simplified s) {
    return new CleanReport(at, repos, s);
  }

  public Numbers numbers() {
    return new Numbers(repos.stream().mapToInt(Part::added).sum(), repos.stream().mapToInt(Part::removed).sum(),
        repos.stream().mapToInt(p -> p.created().size()).sum(), repos.stream().mapToInt(Part::complexity).sum());
  }

  public List<Violation> violations() {
    return repos.stream().flatMap(p -> p.violations().stream()).toList();
  }

  public List<Created> created() {
    return repos.stream().flatMap(p -> p.created().stream()).toList();
  }

  public boolean over() {
    return repos.stream().anyMatch(p -> !p.over().isEmpty());
  }

  /** FR-240: warnings Dev neither fixed nor explained. */
  public List<Violation> unexplained(Map<String, String> reasons) {
    return violations().stream().filter(v -> reason(v, reasons) == null).toList();
  }

  // ---------------------------------------------------------------- reasons (changes.md, FR-230 / FR-235)

  private static final Pattern REASON = Pattern.compile("^- `([^`]+)`: (.+)$");

  /** changes.md section "Lý do": thing → one line. */
  static Map<String, String> reasons(String changes) {
    DocFormat.Section s = changes == null ? null : DocFormat.section("changes.md", changes, "ly-do");
    Map<String, String> out = new LinkedHashMap<>();
    if (s != null) {
      s.text().lines().map(REASON::matcher).filter(Matcher::matches).forEach(m -> out.put(m.group(1), m.group(2)));
    }
    return out;
  }

  static String reasonsSection(Map<String, String> reasons) {
    StringBuilder sb = new StringBuilder("\n## Lý do tạo mới và cảnh báo để lại {#ly-do}\n\n");
    reasons.forEach((k, v) -> sb.append("- `").append(k).append("`: ").append(v).append('\n'));
    return reasons.isEmpty() ? "" : sb.toString();
  }

  /** The reason written for this violation, null when there is none or the check takes none. */
  static String reason(Violation v, Map<String, String> reasons) {
    return v.excusable() ? reasonFor(v.symbol(), reasons) : null;
  }

  /** "Type.method" is explained by its own name, by "method" or "method()". */
  static String reasonFor(String symbol, Map<String, String> reasons) {
    String name = symbol.substring(symbol.lastIndexOf('.') + 1);
    boolean file = symbol.matches(".*\\.(java|[cm]?[jt]sx?|py|go)");
    for (Map.Entry<String, String> r : reasons.entrySet()) {
      String k = r.getKey().replaceAll("\\(.*\\)$", "");
      if (k.equals(symbol) || !file && k.equals(name) || file && k.endsWith("/" + symbol)) {
        return r.getValue();
      }
    }
    return null;
  }

  // ---------------------------------------------------------------- verify.md (FR-244, FR-245)

  private static final String BEGIN = "<!-- devmap:clean -->";
  private static final String END = "<!-- /devmap:clean -->";
  private static final Pattern BLOCK = Pattern.compile("\\n*" + Pattern.quote(BEGIN) + ".*?" + Pattern.quote(END), Pattern.DOTALL);

  /** verify.md with DevMap's numbers at the end of "Tối thiểu"; SA's own lines in that section stay. */
  String into(String verify, Map<String, String> reasons) {
    DocFormat.Section s = DocFormat.section("verify.md", verify, "toi-thieu");
    String own = s == null ? "" : withoutBlock(s.text());
    return DocFormat.replaceSection("verify.md", verify, "toi-thieu", (own + "\n\n" + BEGIN + "\n" + markdown(reasons) + END).strip());
  }

  public static String withoutBlock(String section) {
    return BLOCK.matcher(section).replaceAll("").strip();
  }

  public String markdown(Map<String, String> reasons) {
    StringBuilder sb = new StringBuilder("_Số liệu DevMap đo, bằng chứng: " + FILE + "_\n\n");
    Numbers n = numbers();
    if (simplified != null) {
      Numbers b = simplified.before();
      Numbers a = simplified.after();
      sb.append("| | Dòng thêm | Dòng bớt | Hàm/class mới | Độ phức tạp thêm |\n| --- | --- | --- | --- | --- |\n");
      row(sb, "Trước rút gọn", b);
      row(sb, "Sau rút gọn", a);
      sb.append("\nRút gọn: ").append(switch (simplified.status()) {
        case "accepted" -> "đạt, " + sign(a.added() - b.added()) + " dòng thêm, " + sign(a.complexity() - b.complexity()) + " độ phức tạp";
        case "rejected" -> "**đã huỷ toàn bộ, giữ bản trước**: " + simplified.note();
        default -> "không có gì để rút gọn";
      }).append(".\n");
    } else {
      sb.append("- Diff: +").append(n.added()).append("/-").append(n.removed()).append(" dòng, ").append(n.created())
          .append(" hàm/class mới, độ phức tạp thêm ").append(n.complexity()).append("; chưa qua bước rút gọn.\n");
    }
    for (Part p : repos) {
      if (p.estimated() != null) {
        sb.append("- ").append(p.repo()).append(": diff ").append(p.added() + p.removed()).append(" dòng, ước lượng ").append(p.estimated())
            .append(p.over().isEmpty() ? "" : "; vượt: " + String.join(", ", p.over())).append('\n');
      }
    }
    List<String> left = violations().stream().map(v -> "- `" + v.symbol() + "` (" + v.file() + ":" + v.line() + ") " + v.message()
        + " → " + (reason(v, reasons) == null ? "**chưa có lý do**" : "lý do: " + reason(v, reasons))).toList();
    if (!left.isEmpty()) {
      sb.append("\nCảnh báo để lại:\n\n").append(String.join("\n", left)).append('\n');
    }
    List<String> notRun = repos.stream().flatMap(p -> p.skipped().stream().map(x -> "- " + p.repo() + ": " + x)).toList();
    if (!notRun.isEmpty()) {
      sb.append("\nKiểm tra không chạy:\n\n").append(String.join("\n", notRun)).append('\n');
    }
    return sb.toString();
  }

  private static void row(StringBuilder sb, String name, Numbers n) {
    sb.append("| ").append(name).append(" | ").append(n.added()).append(" | ").append(n.removed()).append(" | ").append(n.created())
        .append(" | ").append(n.complexity()).append(" |\n");
  }

  static String sign(int n) {
    return n > 0 ? "+" + n : n < 0 ? "−" + -n : "0";
  }

  /**
   * FR-245: new functions and classes that SA tied to nothing in "Tối thiểu": no line naming it with an existing T-n or AC-n, and no
   * reason in changes.md. known: ids defined in plan.md and analysis.md.
   */
  public List<String> untied(String verify, Set<String> known, Map<String, String> reasons) {
    DocFormat.Section s = DocFormat.section("verify.md", verify, "toi-thieu");
    List<String> lines = s == null ? List.of() : withoutBlock(s.text()).lines().toList();
    List<String> out = new ArrayList<>();
    for (Created c : created()) {
      String name = c.symbol().substring(c.symbol().lastIndexOf('.') + 1);
      Pattern word = Pattern.compile("(?<![\\w$])" + Pattern.quote(name) + "(?![\\w$])");
      boolean tied = lines.stream().filter(l -> word.matcher(l).find()).anyMatch(l -> {
        Matcher m = DocFormat.REF.matcher(l.toUpperCase(Locale.ROOT));
        return m.results().anyMatch(r -> known.contains(r.group()));
      });
      if (!tied && reasonFor(c.symbol(), reasons) == null) {
        out.add(c.symbol());
      }
    }
    return out;
  }

  // ---------------------------------------------------------------- history lines, read back by the monthly report (FR-250)

  static final Pattern FOUND = Pattern.compile("Cổng gọn chặn: ([^·]*)");
  static final Pattern NEW_CODE = Pattern.compile("Hàm mới: (\\d+), độ phức tạp (\\d+)");
  static final Pattern SMALLER = Pattern.compile("Rút gọn đạt: \\+(\\d+) → \\+(\\d+) dòng");

  /** "unused 1, duplicate 2" for errors the previous run had not reported; "" when there is none. */
  String newErrors(CleanReport before) {
    List<String> old = before == null ? List.of() : before.violations().stream().map(CleanReport::identity).toList();
    Map<String, Integer> n = new TreeMap<>();
    violations().stream().filter(v -> v.level().equals("error") && !old.contains(identity(v)))
        .forEach(v -> n.merge(v.check(), 1, Integer::sum));
    return String.join(", ", n.entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).toList());
  }

  private static String identity(Violation v) {
    return v.check() + "|" + v.file() + "|" + v.symbol();
  }

  /** "Hàm mới: 3, độ phức tạp 12": the functions of the code that passed. */
  String newCode() {
    List<Created> list = created().stream().filter(c -> c.kind().equals("function")).toList();
    return "Hàm mới: " + list.size() + ", độ phức tạp " + list.stream().mapToInt(Created::complexity).sum();
  }
}
