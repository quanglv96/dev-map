package com.devmap.ticket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * BR-21 → BR-24: the document that says what a ticket is about. New tickets have {@code brief.md}: one page in five fixed sections, the
 * PMO reads it at both gates. Tickets from before keep {@code analysis.md}. Every reader asks here which of the two a ticket has.
 */
public final class Brief {

  public static final String DOC = "brief.md";
  public static final String OLD = "analysis.md";

  /** Values of the "Test" column; only DevMap writes them (BR-23). */
  public static final String WAITING = "Chờ";
  public static final String PASSED = "Đạt";
  public static final String FAILED = "Lỗi";
  public static final String UNCHECKED = "Chưa kiểm";

  /** What the parts of analysis.md are called in brief.md; the context tables and references keep one set of names. */
  private static final Map<String, List<String>> PARTS = Map.of("tom-tat", List.of("lam-gi"), "pham-vi", List.of("khong-lam"),
      "br", List.of("lam-gi"), "ac", List.of("can-sua", "ac"), "case-bien", List.of("ac"), "q", List.of("can-quyet"));

  private static final Pattern CASE = Pattern.compile("^\\|\\s*\\**`?(AC-\\d+)`?\\**\\s*\\|.*");
  private static final Pattern CELL = Pattern.compile("(?<!\\\\)\\|");

  private Brief() {
  }

  /** One row of section 3: the case, what the code must do, what goes wrong without it. */
  public record Case(String id, String text, String handling, String missed, String test) {
  }

  /** The document of a ticket; read gives a document's text or "". */
  public static String of(Function<String, String> read) {
    return read.apply(OLD).isBlank() ? DOC : OLD;
  }

  /** The kind of a text on its own (Jira, Telegram get only the content). */
  public static String nameOf(String content) {
    return content != null && (content.startsWith("---\ndoc: " + DOC) || DocFormat.section(DOC, content, "can-sua") != null) ? DOC : OLD;
  }

  /** "analysis.md#ac" for a ticket with brief.md → the parts of brief.md that hold it; anything else unchanged. */
  public static List<String> refs(String ref, String doc) {
    int hash = ref.indexOf('#');
    if (!doc.equals(DOC) || !ref.startsWith(OLD)) {
      return List.of(ref);
    }
    return hash < 0 ? List.of(DOC) : PARTS.getOrDefault(ref.substring(hash + 1), List.of(ref.substring(hash + 1))).stream()
        .map(p -> DOC + "#" + p).toList();
  }

  /** Texts for agents name brief.md; for an older ticket they name its analysis.md. */
  public static String named(String text, String doc) {
    return doc.equals(OLD) && text != null ? text.replace(DOC, OLD) : text;
  }

  /** What the ticket does, in the PMO's words: "Tóm tắt" of analysis.md, section 1 of brief.md. */
  public static String summary(String content) {
    DocFormat.Section s = nameOf(content).equals(DOC) ? DocFormat.section(DOC, content, "lam-gi")
        : DocFormat.section(OLD, content == null ? "" : content, "tom-tat");
    return s == null ? "" : s.text();
  }

  public static List<Case> cases(String content) {
    List<Case> out = new ArrayList<>();
    int test = testColumn(content);
    for (String line : content.split("\n", -1)) {
      if (CASE.matcher(line.strip()).matches()) {
        List<String> c = cells(line);
        Function<Integer, String> at = i -> i >= 0 && i < c.size() ? c.get(i).strip() : "";
        out.add(new Case(id(line), at.apply(1), at.apply(2), at.apply(3), at.apply(test)));
      }
    }
    return out;
  }

  /** What SA still has to do before the PMO can decide on this page, null when it is complete. */
  public static String incomplete(String content) {
    List<String> ids = DocFormat.sections(DOC, content).stream().map(DocFormat.Section::id).toList();
    List<String> missing = DocFormat.SECTIONS.get(DOC).stream().filter(s -> !ids.contains(s.id())).map(DocFormat.Sec::title).toList();
    if (!missing.isEmpty()) {
      return "thiếu mục " + missing;
    }
    List<Case> cases = cases(content);
    if (cases.isEmpty()) {
      return "mục 3 chưa có case nào (mỗi case một dòng AC-n)";
    }
    List<String> empty = cases.stream().filter(c -> blank(c.text()) || blank(c.handling()) || blank(c.missed())).map(Case::id).toList();
    return empty.isEmpty() ? null : empty + " còn trống cột Case, Phải xử lý thế nào hoặc Nếu bỏ sót";
  }

  private static boolean blank(String s) {
    return s.replaceAll("[-–—.…\\s]", "").isEmpty();
  }

  /** The text without the results DevMap filled in: what counts as a change of the requirement. */
  public static String withoutTests(String content) {
    return eachCase(content, id -> old -> WAITING);
  }

  /** What an agent or the PMO writes never decides the results: they stay as they were for a case that did not change (BR-23). */
  public static String keepTests(String now, String before) {
    Map<String, Case> had = new LinkedHashMap<>();
    cases(before == null ? "" : before).forEach(c -> had.put(c.id(), c));
    Map<String, Case> has = new LinkedHashMap<>();
    String text = withColumn(now);
    cases(text).forEach(c -> has.putIfAbsent(c.id(), c));
    return eachCase(text, id -> old -> {
      Case a = had.get(id);
      Case b = has.get(id);
      return a != null && !a.test().isEmpty() && a.text().equals(b.text()) && a.handling().equals(b.handling()) ? a.test() : WAITING;
    });
  }

  /** results: AC-n → text of its cell; a case without one keeps its cell. */
  public static String withTests(String content, Map<String, String> results) {
    return eachCase(content, id -> old -> results.getOrDefault(id, old));
  }

  private static String eachCase(String content, Function<String, UnaryOperator<String>> change) {
    int at = testColumn(content);
    if (at < 0) {
      return content;
    }
    List<String> out = new ArrayList<>();
    for (String line : content.split("\n", -1)) {
      if (!CASE.matcher(line.strip()).matches()) {
        out.add(line);
        continue;
      }
      List<String> c = new ArrayList<>(cells(line));
      while (c.size() <= at) {
        c.add(" ");
      }
      c.set(at, " " + change.apply(id(line)).apply(c.get(at).strip()) + " ");
      out.add("|" + String.join("|", c) + "|");
    }
    return String.join("\n", out);
  }

  /** The table of section 3 with a last column "Test" when the writer left it out. */
  private static String withColumn(String content) {
    if (testColumn(content) >= 0) {
      return content;
    }
    List<String> lines = new ArrayList<>(Arrays.asList(content.split("\n", -1)));
    int head = head(lines);
    if (head < 0) {
      return content;
    }
    lines.set(head, lines.get(head).stripTrailing() + " Test |");
    if (head + 1 < lines.size() && lines.get(head + 1).strip().matches("\\|[\\s:|-]+\\|")) {
      lines.set(head + 1, lines.get(head + 1).stripTrailing() + "---|");
    }
    return String.join("\n", lines);
  }

  private static int testColumn(String content) {
    List<String> lines = Arrays.asList(content.split("\n", -1));
    int head = head(lines);
    List<String> names = head < 0 ? List.of() : cells(lines.get(head)).stream().map(DocFormat::fold).toList();
    return names.indexOf("test");
  }

  /** The header line of the table the first case stands in. */
  private static int head(List<String> lines) {
    for (int i = 0; i < lines.size(); i++) {
      if (CASE.matcher(lines.get(i).strip()).matches()) {
        int j = i;
        while (j > 0 && lines.get(j - 1).strip().startsWith("|")) {
          j--;
        }
        return j < i ? j : -1;
      }
    }
    return -1;
  }

  private static List<String> cells(String line) {
    String l = line.strip();
    l = l.substring(1, l.endsWith("|") && l.length() > 1 ? l.length() - 1 : l.length());
    return Arrays.asList(CELL.split(l, -1));
  }

  private static String id(String line) {
    Matcher m = CASE.matcher(line.strip());
    return m.matches() ? m.group(1) : "";
  }
}
