package com.devmap.ticket;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The T-n work items of plan.md ({@code ## Việc theo repo {#t}}), read from the table by column name so SA may order or omit
 * columns: Mã · Repo · File/class · Việc · Mô tả · AC · Phụ thuộc · Ước lượng · Nhóm · Jira. Feeds the Jira draft (PROMPT_JIRA FR-170) and
 * the FR-173 lint. Items written as bullets instead of a table still parse (id, text, cited AC and T ids).
 */
public final class PlanItems {

  /**
   * estimateDays null = not written; columns tells which optional columns the table has (lint). reuse, create, diff: FR-228 "Dùng lại",
   * "Được tạo mới", "Ước lượng diff", "" when not written.
   */
  public record Item(String id, String repo, String title, String description, String files, List<String> acs,
      List<String> dependsOn, Double estimateDays, String group, String jira, String text, String reuse, String create, String diff) {
  }

  /** FR-228 "Ước lượng diff": "2 file, +40/-5" (tests not counted). */
  public record DiffSize(int files, int added, int removed) {
    public int lines() {
      return added + removed;
    }
  }

  private static final Pattern FILES = Pattern.compile("(\\d+)\\s*file", Pattern.CASE_INSENSITIVE);
  private static final Pattern ADDED = Pattern.compile("\\+\\s*(\\d+)");
  private static final Pattern REMOVED = Pattern.compile("[-−–]\\s*(\\d+)");

  /** null when the text names no number of lines. */
  public static DiffSize diffSize(String text) {
    Matcher a = ADDED.matcher(text == null ? "" : text);
    Matcher r = REMOVED.matcher(text == null ? "" : text);
    Matcher f = FILES.matcher(text == null ? "" : text);
    int added = a.find() ? Integer.parseInt(a.group(1)) : -1;
    int removed = r.find() ? Integer.parseInt(r.group(1)) : -1;
    return added < 0 && removed < 0 ? null : new DiffSize(f.find() ? Integer.parseInt(f.group(1)) : 0, Math.max(0, added),
        Math.max(0, removed));
  }

  public record Table(List<Item> items, Set<String> columns) {
  }

  private static final Pattern T_ID = Pattern.compile("T-\\d+");
  private static final Pattern AC_RANGE = Pattern.compile("AC-(\\d+)\\s*(?:\\.\\.\\.?|–|→|đến)\\s*(?:AC-)?(\\d+)");
  private static final Pattern AC = Pattern.compile("\\bAC-\\d+\\b");
  private static final Pattern DURATION = Pattern.compile("(\\d+(?:[.,]\\d+)?)\\s*(hours|hour|h|giờ|days|day|d|ngày)?(?!\\p{L})",
      Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
  /** Folded header → column kind. */
  private static final Map<String, String> COLUMNS = Map.ofEntries(Map.entry("ma", "id"), Map.entry("id", "id"),
      Map.entry("repo", "repo"), Map.entry("service", "repo"), Map.entry("viec", "title"), Map.entry("cong viec", "title"),
      Map.entry("title", "title"), Map.entry("task", "title"), Map.entry("mo ta", "desc"), Map.entry("noi dung", "desc"),
      Map.entry("chi tiet", "desc"), Map.entry("logic", "desc"), Map.entry("description", "desc"),
      Map.entry("file/class", "files"), Map.entry("file/class/ham", "files"), Map.entry("ham", "files"),
      Map.entry("function", "files"), Map.entry("method", "files"), Map.entry("file", "files"), Map.entry("class", "files"),
      Map.entry("ac", "acs"),
      Map.entry("phu thuoc", "deps"), Map.entry("depends", "deps"), Map.entry("depends on", "deps"), Map.entry("uoc luong", "estimate"),
      Map.entry("estimate", "estimate"), Map.entry("nhom", "group"), Map.entry("group", "group"), Map.entry("jira", "jira"),
      Map.entry("dung lai", "reuse"), Map.entry("reuse", "reuse"), Map.entry("duoc tao moi", "create"), Map.entry("tao moi", "create"),
      Map.entry("uoc luong diff", "diff"), Map.entry("diff", "diff"));

  private PlanItems() {
  }

  public static List<Item> parse(String plan) {
    return table(plan).items();
  }

  /** The T-n items of the plan's {#t} section with the optional columns its table has. */
  public static Table table(String plan) {
    DocFormat.Section t = plan == null ? null : DocFormat.section("plan.md", plan, "t");
    if (t == null) {
      return new Table(List.of(), Set.of());
    }
    String[] lines = t.text().split("\n");
    for (int i = 0; i + 1 < lines.length; i++) {
      if (isRow(lines[i]) && lines[i + 1].matches("\\s*\\|?[\\s:|-]+\\|?\\s*") && lines[i + 1].contains("-")) {
        return rows(lines, i);
      }
    }
    List<Item> out = new ArrayList<>(); // bullets: no columns, ids and citations from the text
    for (DocFormat.Obj o : DocFormat.objects("plan.md", plan)) {
      if (o.id().startsWith("T-")) {
        String text = o.text().replaceFirst("^[-*#\\s|]*\\**`?" + o.id() + "`?\\**[\\s:.)–-]*", "").strip();
        out.add(new Item(o.id(), "", firstLine(text), "", "", acs(text), others(o.id(), text), null, "", "", text, "", "", ""));
      }
    }
    return new Table(out, Set.of());
  }

  private static Table rows(String[] lines, int header) {
    List<String> head = cells(lines[header]);
    String[] kind = new String[head.size()];
    Set<String> columns = new LinkedHashSet<>();
    for (int c = 0; c < head.size(); c++) {
      kind[c] = COLUMNS.get(DocFormat.fold(head.get(c)).replaceAll("[*`]", "").replaceAll("\\s*\\(.*\\)$", "").strip());
      if (kind[c] != null) {
        columns.add(kind[c]);
      }
    }
    if (!columns.contains("id")) {
      kind[0] = "id";
    }
    List<Item> out = new ArrayList<>();
    for (int i = header + 2; i < lines.length && isRow(lines[i]); i++) {
      List<String> row = cells(lines[i]);
      Map<String, String> v = new java.util.HashMap<>();
      for (int c = 0; c < Math.min(row.size(), kind.length); c++) {
        if (kind[c] != null) {
          v.merge(kind[c], row.get(c), (a, b) -> a + " " + b);
        }
      }
      String id = v.getOrDefault("id", "").replaceAll("[*`]", "").strip();
      if (!T_ID.matcher(id).matches()) {
        continue;
      }
      String text = String.join(" | ", row.subList(0, Math.min(row.size(), kind.length)).stream()
          .filter(x -> !x.isBlank()).toList());
      String deps = v.getOrDefault("deps", "");
      out.add(new Item(id, v.getOrDefault("repo", "").replace("`", "").strip(), v.getOrDefault("title", "").strip(),
          v.getOrDefault("desc", "").strip(), v.getOrDefault("files", "").strip(), acs(v.getOrDefault("acs", "")), others(id, deps),
          v.containsKey("estimate") ? days(v.get("estimate")) : null, v.getOrDefault("group", "").strip(),
          v.getOrDefault("jira", "").strip(), text, v.getOrDefault("reuse", "").strip(), v.getOrDefault("create", "").strip(),
          v.getOrDefault("diff", "").strip()));
    }
    return new Table(out, columns);
  }

  /** "0.5d", "4h", "1 ngày", "2" (days) → days; 8 hours a day; null when no number. */
  public static Double days(String text) {
    Matcher m = DURATION.matcher(text == null ? "" : text);
    if (!m.find()) {
      return null;
    }
    double n = Double.parseDouble(m.group(1).replace(',', '.'));
    String unit = m.group(2) == null ? "d" : m.group(2).toLowerCase(Locale.ROOT);
    return unit.startsWith("h") || unit.equals("giờ") ? n / 8 : n;
  }

  /** AC ids of a text, ranges like "AC-1..AC-3" expanded, in order. */
  public static List<String> acs(String text) {
    Set<String> out = new LinkedHashSet<>();
    Matcher r = AC_RANGE.matcher(text);
    StringBuilder rest = new StringBuilder();
    int last = 0;
    while (r.find()) {
      for (int n = Integer.parseInt(r.group(1)); n <= Integer.parseInt(r.group(2)) && n < Integer.parseInt(r.group(1)) + 50; n++) {
        out.add("AC-" + n);
      }
      rest.append(text, last, r.start()).append(' ');
      last = r.end();
    }
    rest.append(text.substring(last));
    Matcher m = AC.matcher(rest);
    while (m.find()) {
      out.add(m.group());
    }
    return List.copyOf(out);
  }

  private static List<String> others(String self, String text) {
    Set<String> out = new LinkedHashSet<>();
    Matcher m = T_ID.matcher(text);
    while (m.find()) {
      if (!m.group().equals(self)) {
        out.add(m.group());
      }
    }
    return List.copyOf(out);
  }

  /**
   * FR-176: writes each item's Jira key in the Jira column of the {#t} table (the column is added when missing). Other sections, and a
   * plan without a table, come back unchanged.
   */
  public static String withJiraKeys(String plan, Map<String, String> keys) {
    DocFormat.Section t = plan == null ? null : DocFormat.section("plan.md", plan, "t");
    if (t == null || keys.isEmpty()) {
      return plan;
    }
    String[] lines = t.text().split("\n", -1);
    int header = -1;
    for (int i = 0; i + 1 < lines.length; i++) {
      if (isRow(lines[i]) && lines[i + 1].matches("\\s*\\|?[\\s:|-]+\\|?\\s*") && lines[i + 1].contains("-")) {
        header = i;
        break;
      }
    }
    if (header < 0) {
      return plan;
    }
    List<String> head = cells(lines[header]);
    int col = -1;
    for (int c = 0; c < head.size(); c++) {
      if (DocFormat.fold(head.get(c)).equals("jira")) {
        col = c;
      }
    }
    boolean add = col < 0;
    if (add) {
      col = head.size();
      head.add("Jira");
      lines[header] = join(head);
      List<String> sep = cells(lines[header + 1]);
      sep.add("---");
      lines[header + 1] = join(sep);
    }
    for (int i = header + 2; i < lines.length && isRow(lines[i]); i++) {
      List<String> row = cells(lines[i]);
      String id = row.isEmpty() ? "" : row.get(0).replaceAll("[*`]", "").strip();
      while (row.size() <= col) {
        row.add("");
      }
      if (keys.containsKey(id)) {
        row.set(col, keys.get(id));
      }
      lines[i] = join(row);
    }
    return DocFormat.replaceSection("plan.md", plan, "t", String.join("\n", lines));
  }

  private static boolean isRow(String line) {
    return line.strip().startsWith("|");
  }

  private static List<String> cells(String line) {
    String s = line.strip();
    s = s.startsWith("|") ? s.substring(1) : s;
    s = s.endsWith("|") ? s.substring(0, s.length() - 1) : s;
    List<String> out = new ArrayList<>();
    for (String c : s.split("(?<!\\\\)\\|", -1)) {
      out.add(c.strip());
    }
    return out;
  }

  private static String join(List<String> cells) {
    return "| " + String.join(" | ", cells) + " |";
  }

  private static String firstLine(String text) {
    String l = text.split("\n")[0].strip();
    return l.length() <= 120 ? l : l.substring(0, 119) + "…";
  }
}
