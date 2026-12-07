package com.devmap.ticket;

import com.devmap.agent.TokenLog;
import com.devmap.ticket.DocFormat.Obj;
import com.devmap.ticket.DocFormat.Sec;
import com.devmap.ticket.DocFormat.Section;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.stream.Collectors;

/**
 * FR-142: checks the documents of one ticket: missing or misordered sections, duplicate or dangling ids, the same content in two files
 * (FR-136), length limits (FR-138) and secrets left unmasked. Errors must be fixed by the agent before its session ends; warnings are
 * advice. A document written before FR-134 gets one FORMAT warning instead of a flood (`devmap docs migrate` converts it).
 */
public final class DocLint {

  public record Issue(String level, String file, String code, String message) {

    public boolean error() {
      return level.equals("error");
    }

    @Override
    public String toString() {
      return (error() ? "LỖI " : "cảnh báo ") + file + " [" + code + "] " + message;
    }
  }

  /** FR-138 defaults in estimated tokens; config.yml {@code docs.limits} overrides any of them. */
  public static final Map<String, Integer> LIMITS = Map.of("summary", 300, "tom-tat", 120, "ac", 60, "br", 60, "giai-phap", 800);

  private static final List<String> SHARED = List.of("analysis.md", "plan.md", "verify.md", "summary.md");
  private static final int MIN_WORDS = 8;
  private static final double SAME = 0.8;

  private DocLint() {
  }

  /** secrets: how many values the secret filter would mask in a text. */
  public static List<Issue> lint(Map<String, String> docs, Map<String, Integer> limits, ToIntFunction<String> secrets) {
    List<Issue> out = new ArrayList<>();
    Map<String, String> sorted = new TreeMap<>(docs);
    Set<String> defined = new HashSet<>();
    sorted.forEach((name, content) -> {
      if (content == null || content.isBlank() || !name.endsWith(".md")) {
        return;
      }
      if (secrets.applyAsInt(content) > 0) {
        out.add(new Issue("error", name, "SECRET", "còn giá trị giống bí mật chưa che"));
      }
      if (!DocFormat.hasFormat(name)) {
        return;
      }
      if (!name.equals("task.md") && DocFormat.format(content) < DocFormat.VERSION) {
        out.add(new Issue("warn", name, "FORMAT", "chưa theo định dạng mới (chạy `devmap docs migrate`)"));
        return;
      }
      structure(name, content, out);
      ids(name, content, defined, out);
      lengths(name, content, limits, out);
    });
    references(sorted, defined, out);
    duplicates(sorted, out);
    return out;
  }

  private static void structure(String name, String content, List<Issue> out) {
    List<Section> have = DocFormat.sections(name, content);
    List<String> ids = have.stream().map(Section::id).toList();
    Set<String> seen = new HashSet<>();
    ids.stream().filter(id -> !seen.add(id)).distinct()
        .forEach(id -> out.add(new Issue("error", name, "DUP_ID", "mục {#" + id + "} xuất hiện hai lần")));
    List<Sec> want = DocFormat.SECTIONS.get(name);
    want.stream().filter(s -> s.required() && !ids.contains(s.id()))
        .forEach(s -> out.add(new Issue("error", name, "MISSING", "thiếu mục \"" + s.title() + " {#" + s.id() + "}\"")));
    List<String> order = want.stream().map(Sec::id).filter(ids::contains).toList();
    List<String> actual = ids.stream().filter(order::contains).distinct().toList();
    if (!actual.equals(order)) {
      out.add(new Issue("error", name, "ORDER", "thứ tự mục phải là " + order + ", đang là " + actual));
    }
    if (want.get(0).id().equals("tom-tat") && !ids.isEmpty() && !ids.get(0).equals("tom-tat")) {
      out.add(new Issue("error", name, "ORDER", "mục đầu tiên phải là \"Tóm tắt {#tom-tat}\" (FR-139)"));
    }
  }

  private static void ids(String name, String content, Set<String> defined, List<Issue> out) {
    Set<String> here = new HashSet<>();
    for (Obj o : DocFormat.definitions(name, content, false)) {
      String home = DocFormat.HOME.get(o.id().substring(0, o.id().indexOf('-')));
      if (!name.equals(home)) {
        out.add(new Issue("warn", name, "OUTSIDE_HOME", o.id() + " chỉ định nghĩa ở " + home + "; ở đây ghi mã, không chép nội dung"));
      } else if (!here.add(o.id())) {
        out.add(new Issue("error", name, "DUP_ID", o.id() + " được định nghĩa hai lần"));
      }
    }
    defined.addAll(here);
  }

  /** A cited id must exist once its home file is in the new format. */
  private static void references(Map<String, String> docs, Set<String> defined, List<Issue> out) {
    Set<String> homes = new HashSet<>();
    docs.forEach((name, c) -> {
      if (DocFormat.HOME.containsValue(name) && DocFormat.format(c) >= DocFormat.VERSION) {
        homes.add(name);
      }
    });
    docs.forEach((name, content) -> {
      if (content == null || !name.endsWith(".md") || name.equals("history.md")) {
        return;
      }
      Set<String> missing = new LinkedHashSet<>();
      Matcher m = DocFormat.REF.matcher(DocFormat.body(content));
      while (m.find()) {
        if (homes.contains(DocFormat.HOME.get(m.group(1))) && !defined.contains(m.group())) {
          missing.add(m.group());
        }
      }
      missing.forEach(id -> out.add(new Issue("error", name, "MISSING_REF", id + " được nhắc tới nhưng không có trong "
          + DocFormat.HOME.get(id.substring(0, id.indexOf('-'))))));
    });
  }

  private static void lengths(String name, String content, Map<String, Integer> limits, List<Issue> out) {
    if (name.equals("summary.md")) {
      over(name, "summary.md", TokenLog.estimate(DocFormat.body(content)), limit(limits, "summary"), out);
    }
    for (Section s : DocFormat.sections(name, content)) {
      if (s.id().equals("tom-tat")) {
        over(name, "mục Tóm tắt", TokenLog.estimate(s.text()), limit(limits, "tom-tat"), out);
      } else if (name.equals("plan.md") && s.id().equals("giai-phap")) {
        over(name, "mục Giải pháp", TokenLog.estimate(s.text()), limit(limits, "giai-phap"), out);
      }
    }
    for (Obj o : DocFormat.objects(name, content)) {
      String kind = o.id().substring(0, o.id().indexOf('-'));
      if (kind.equals("AC") || kind.equals("BR")) {
        over(name, o.id(), TokenLog.estimate(o.text()), limit(limits, kind.toLowerCase(java.util.Locale.ROOT)), out);
      }
    }
  }

  private static int limit(Map<String, Integer> limits, String key) {
    return limits != null && limits.get(key) != null ? limits.get(key) : LIMITS.get(key);
  }

  private static void over(String file, String what, int tokens, int max, List<Issue> out) {
    if (tokens > max) {
      out.add(new Issue("warn", file, "TOO_LONG", what + " ~" + tokens + " token, giới hạn " + max + " (FR-138)"));
    }
  }

  /**
   * FR-136: a sentence (or table row) of 8+ words that appears, nearly word for word, in two of analysis/plan/verify/summary. Ids,
   * file paths and code names alone do not make a duplicate: they are what a citation is made of.
   */
  private static void duplicates(Map<String, String> docs, List<Issue> out) {
    List<String> names = SHARED.stream().filter(n -> docs.get(n) != null && DocFormat.format(docs.get(n)) >= DocFormat.VERSION).toList();
    for (int i = 0; i < names.size(); i++) {
      List<Set<String>> a = sentences(docs.get(names.get(i)));
      for (int j = i + 1; j < names.size(); j++) {
        List<Set<String>> b = sentences(docs.get(names.get(j)));
        int same = 0;
        String example = null;
        for (Set<String> x : a) {
          for (Set<String> y : b) {
            if (jaccard(x, y) >= SAME) {
              same++;
              example = example == null ? String.join(" ", x).substring(0, Math.min(80, String.join(" ", x).length())) : example;
              break;
            }
          }
        }
        if (same > 0) {
          out.add(new Issue("warn", names.get(j), "DUP_TEXT", same + " câu trùng với " + names.get(i) + " (ví dụ: \"" + example
              + "…\"); ghi một chỗ, chỗ kia dẫn mã"));
        }
      }
    }
  }

  // ponytail: O(n·m) sentence pairs, fine for ticket documents (a few hundred lines); shingle hashing if docs ever get huge
  private static List<Set<String>> sentences(String content) {
    List<Set<String>> out = new ArrayList<>();
    for (String s : DocFormat.body(content).split("(?<=[.!?])\\s+|\\n")) {
      if (s.startsWith("#") || s.matches("\\s*\\|?[\\s:|-]+\\|?\\s*")) {
        continue;
      }
      Set<String> words = Arrays.stream(DocFormat.fold(s).split("[^\\p{L}\\p{N}]+")).filter(w -> w.length() > 1)
          .collect(Collectors.toCollection(LinkedHashSet::new));
      if (words.size() >= MIN_WORDS) {
        out.add(words);
      }
    }
    return out;
  }

  private static double jaccard(Set<String> a, Set<String> b) {
    long common = a.stream().filter(b::contains).count();
    return (double) common / (a.size() + b.size() - common);
  }
}
