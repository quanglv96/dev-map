package com.devmap.rule;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SD-10, SD-13, SD-14: the BRD files of DevMap as data. A requirement starts a paragraph ("**SD-10.** …") or a table row ("| SELF-20 | …");
 * a brief proposes a new or changed one in a fenced block "```brd BRD_X.md SD-31", which only DevMap writes into the file.
 */
public final class Brd {

  public static final Pattern FILE = Pattern.compile("docs/BRD[\\w.-]*\\.md");
  public static final Pattern CODE = Pattern.compile("\\b(BR|SYNC|SD|SELF)-(\\d{2,})\\b");
  private static final Pattern DEF = Pattern.compile("^(?:\\*\\*|\\|\\s*)((?:BR|SYNC|SD|SELF)-\\d{2,})\\b");
  private static final Pattern RANGE = Pattern.compile("\\b(BR|SYNC|SD|SELF)-(\\d{2,})\\s*(?:→|đến)\\s*(?:\\1-)?(\\d{2,})\\b");
  private static final Pattern BLOCK = Pattern.compile("(?ms)^```brd[ \\t]+(\\S+)[ \\t]+(\\S+)[ \\t]*\\n(.*?)\\n```[ \\t]*$");

  /** line: where it is defined, from 1; lines: how many. */
  public record Item(String code, String file, int line, int lines, String text) {
    public String prefix() {
      return code.substring(0, code.indexOf('-'));
    }

    public int number() {
      return Integer.parseInt(code.substring(code.indexOf('-') + 1));
    }

    boolean row() {
      return text.startsWith("|");
    }
  }

  /** file: "docs/BRD_X.md". */
  public record Change(String file, String code, String text) {
  }

  private Brd() {
  }

  /** The requirements a file defines, in its order; a code mentioned again later is not defined again. */
  public static List<Item> items(String file, String text) {
    Map<String, Item> out = new LinkedHashMap<>();
    String[] lines = text.replace("\r\n", "\n").split("\n", -1);
    boolean fence = false;
    for (int i = 0; i < lines.length; i++) {
      fence ^= lines[i].startsWith("```");
      Matcher m = DEF.matcher(lines[i]);
      if (fence || !m.find() || out.containsKey(m.group(1))) {
        continue;
      }
      int end = i + 1;
      if (!lines[i].startsWith("|")) {
        while (end < lines.length && !lines[end].startsWith("#") && !lines[end].equals("---") && !DEF.matcher(lines[end]).find()) {
          end++;
        }
        while (lines[end - 1].isBlank()) {
          end--;
        }
      }
      out.put(m.group(1), new Item(m.group(1), file, i + 1, end - i, String.join("\n", List.of(lines).subList(i, end))));
    }
    return List.copyOf(out.values());
  }

  /** Every code in a text, "SD-19 → SD-21" as three. */
  public static java.util.Set<String> mentions(String text) {
    java.util.Set<String> out = new java.util.TreeSet<>();
    Matcher r = RANGE.matcher(text);
    while (r.find()) {
      int to = Math.min(Integer.parseInt(r.group(3)), Integer.parseInt(r.group(2)) + 100);
      for (int n = Integer.parseInt(r.group(2)); n <= to; n++) {
        out.add(String.format("%s-%02d", r.group(1), n));
      }
    }
    Matcher m = CODE.matcher(text);
    while (m.find()) {
      out.add(m.group());
    }
    return out;
  }

  /** What a brief proposes to write into the BRD. */
  public static List<Change> changes(String brief) {
    List<Change> out = new ArrayList<>();
    Matcher m = BLOCK.matcher(brief == null ? "" : brief.replace("\r\n", "\n"));
    while (m.find()) {
      String file = m.group(1).startsWith("docs/") ? m.group(1) : "docs/" + m.group(1);
      out.add(new Change(file, m.group(2), m.group(3).strip()));
    }
    return out;
  }

  /**
   * Why the changes cannot be approved, null when they can. docs: the BRD files as they are; issued: highest number ever given per
   * prefix; own: new codes this ticket was given before.
   */
  public static String problem(List<Change> changes, Map<String, String> docs, Map<String, Integer> issued, java.util.Set<String> own) {
    java.util.Set<String> seen = new java.util.HashSet<>();
    Map<String, Integer> top = top(docs, issued);
    for (Change c : changes) {
      List<Item> there = docs.containsKey(c.file()) ? items(c.file(), docs.get(c.file())) : null;
      if (there == null) {
        return c.file() + " không phải file BRD đang có (" + docs.keySet() + ")";
      }
      List<Item> said = items(c.file(), c.text());
      if (!CODE.matcher(c.code()).matches() || said.size() != 1 || !said.get(0).code().equals(c.code()) || said.get(0).line() != 1
          || said.get(0).lines() != c.text().split("\n").length) {
        return "Khối brd của " + c.code() + " phải là đúng một mục, bắt đầu bằng \"**" + c.code() + ".**\" hoặc \"| " + c.code() + " |\"";
      }
      if (!seen.add(c.code())) {
        return c.code() + " được đề xuất hai lần";
      }
      Item now = there.stream().filter(i -> i.code().equals(c.code())).findFirst().orElse(null);
      Item like = now != null ? now : there.stream().filter(i -> i.prefix().equals(said.get(0).prefix())).findFirst().orElse(null);
      if (like == null) {
        return c.file() + " chưa có mục " + said.get(0).prefix() + " nào, đặt mục mới vào file khác";
      }
      if (like.row() != said.get(0).row() || like.row() && columns(like.text()) != columns(c.text())) {
        return c.code() + " phải viết cùng dạng với " + like.code() + (like.row() ? " (dòng bảng, cùng số cột)" : " (đoạn văn)");
      }
      int max = top.getOrDefault(said.get(0).prefix(), 0);
      if (now == null && !own.contains(c.code()) && said.get(0).number() <= max) {
        return c.code() + " đã được cấp rồi, mã không dùng lại (SD-14). Mã tiếp theo: "
            + String.format("%s-%02d", said.get(0).prefix(), max + 1);
      }
    }
    return null;
  }

  /** Codes of the changes that no file defines yet. */
  public static List<String> fresh(List<Change> changes, Map<String, String> docs) {
    java.util.Set<String> known = new java.util.HashSet<>();
    docs.forEach((f, t) -> items(f, t).forEach(i -> known.add(i.code())));
    return changes.stream().map(Change::code).filter(c -> !known.contains(c)).toList();
  }

  /** Highest number per prefix, in the files or given before. */
  public static Map<String, Integer> top(Map<String, String> docs, Map<String, Integer> issued) {
    Map<String, Integer> out = new java.util.TreeMap<>(issued);
    docs.forEach((f, t) -> items(f, t).forEach(i -> out.merge(i.prefix(), i.number(), Math::max)));
    return out;
  }

  /** text with the changes for file in it: a known requirement is replaced, a new one follows the last of its kind. */
  public static String apply(String file, String text, List<Change> changes) {
    List<String> lines = new ArrayList<>(List.of(text.replace("\r\n", "\n").split("\n", -1)));
    for (Change c : changes) {
      if (!c.file().equals(file)) {
        continue;
      }
      List<Item> all = items(file, String.join("\n", lines));
      Item now = all.stream().filter(i -> i.code().equals(c.code())).findFirst().orElse(null);
      String prefix = c.code().substring(0, c.code().indexOf('-'));
      Item last = all.stream().filter(i -> i.prefix().equals(prefix)).reduce((a, b) -> b).orElse(null);
      List<String> add = List.of(c.text().split("\n", -1));
      if (now != null) {
        lines.subList(now.line() - 1, now.line() - 1 + now.lines()).clear();
        lines.addAll(now.line() - 1, add);
      } else if (last != null) {
        int at = last.line() - 1 + last.lines();
        lines.addAll(at, add);
        if (!last.row()) {
          lines.add(at, "");
        }
      }
    }
    return String.join("\n", lines);
  }

  private static long columns(String row) {
    return row.replace("\\|", "").chars().filter(c -> c == '|').count();
  }
}
