package com.devmap.ticket;

import com.devmap.agent.TokenLog;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * FR-134 → FR-141: the ticket document format. One source file per document, Markdown with a small front matter, a fixed set of
 * {@code ## Title {#id}} sections per file (PROMPT_OPTIMIZE 2.2) and objects with stable ids (AC-n, BR-n, D-n, Q-n, R-n, T-n) defined
 * in one home file and cited by id elsewhere. The same parse feeds index.json (FR-141), the lint (FR-142) and the context builder.
 */
public final class DocFormat {

  /** Marks a document already in this format (written by DevMap, never by hand). */
  public static final int VERSION = 2;

  public record Sec(String id, String title, boolean required) {
  }

  /** A parsed {@code ##} section: id from {#id} or from the known title, the body without the heading. */
  public record Section(String id, String title, String text) {
  }

  /** An object definition: AC-1 → its table row, bullet or heading block. */
  public record Obj(String id, String text) {
  }

  /** One index.json entry (FR-141): id is "file#section" or the object id. */
  public record Entry(String id, String file, String title, String hash, int tokens, String summary) {
  }

  public static final Map<String, List<Sec>> SECTIONS = Map.of(
      "task.md", List.of(sec("tom-tat", "Tóm tắt"), sec("yeu-cau", "Yêu cầu gốc của PMO")),
      "brief.md", List.of(sec("lam-gi", "Tính năng này làm gì"), sec("can-sua", "Cần sửa gì"), sec("ac", "Case cần lưu ý khi code"),
          sec("khong-lam", "Không làm và phần bị ảnh hưởng"), sec("can-quyet", "Cần bạn quyết")),
      "analysis.md", List.of(sec("tom-tat", "Tóm tắt"), sec("pham-vi", "Phạm vi"), sec("br", "Business rule"),
          sec("ac", "Tiêu chí nghiệm thu"), sec("case-bien", "Ca kiểm thử"), sec("q", "Câu hỏi đã chốt")),
      "plan.md", List.of(sec("tom-tat", "Tóm tắt"), sec("anh-huong", "Ảnh hưởng"), sec("giai-phap", "Giải pháp"),
          sec("d", "Quyết định"), sec("t", "Việc theo repo"), sec("r", "Rủi ro"),
          new Sec("code-dang-lam", "Ảnh hưởng tới code đang làm", false)),
      "verify.md", List.of(sec("tom-tat", "Tóm tắt"), sec("ac-test", "AC → test → kết quả"), sec("ngoai-ac", "Thay đổi ngoài AC"),
          sec("cho-goi", "Chỗ gọi đã kiểm"), new Sec("toi-thieu", "Tối thiểu", false),
          new Sec("bo-qua", "Bước đã bỏ qua", false)),
      "summary.md", List.of(sec("trang-thai", "Trạng thái"), sec("da-chot", "Đã chốt"), sec("dang-lam", "Đang làm"),
          sec("con-mo", "Còn mở")));

  /** FR-135 / FR-136: where each kind of object is defined; other files cite it by id. The AC of a new ticket are in brief.md (BR-23). */
  public static final Map<String, String> HOME = Map.of("AC", "analysis.md", "BR", "analysis.md", "Q", "analysis.md",
      "D", "plan.md", "T", "plan.md", "R", "plan.md");

  /** Documents DevMap gives a front matter (task.md has its own, history.md and spec.json none). */
  private static final List<String> FRONT = List.of("brief.md", "analysis.md", "plan.md", "verify.md", "summary.md", "changes.md",
      "tests.md",
      "trace.md", "api-tests.md");

  public static final Pattern REF = Pattern.compile("\\b(AC|BR|D|Q|R|T)-(\\d+)\\b");
  private static final Pattern HEADING = Pattern.compile("^##\\s+(.+?)\\s*(?:\\{#([\\w-]+)})?\\s*$");
  private static final Pattern DEF = Pattern.compile(
      "^(?:\\|\\s*|[-*]\\s+|#{3,6}\\s+)\\**`?((?:AC|BR|D|Q|R|T)-\\d+)`?\\**(?=[\\s|:.)–-]|$)");

  private DocFormat() {
  }

  /** The document that defines objects of this kind, given the one looked at. */
  static boolean isHome(String kind, String name) {
    return name.equals(HOME.get(kind)) || kind.equals("AC") && name.equals(Brief.DOC);
  }

  private static Sec sec(String id, String title) {
    return new Sec(id, title, true);
  }

  public static boolean hasFormat(String name) {
    return SECTIONS.containsKey(name);
  }

  /**
   * FR-134: the canonical front matter (doc, format) on top of the body, replacing any the writer put there. Idempotent; a blank body
   * stays blank. Other documents come back unchanged.
   */
  public static String normalize(String name, String content) {
    if (!FRONT.contains(name) || content == null) {
      return content;
    }
    String body = body(content).strip();
    return body.isEmpty() ? content : "---\ndoc: " + name + "\nformat: " + VERSION + "\n---\n\n" + body + "\n";
  }

  /** The document without its front matter: what an agent or a reader needs. */
  public static String body(String content) {
    if (content == null || !content.startsWith("---\n")) {
      return content == null ? "" : content;
    }
    int end = content.indexOf("\n---", 4);
    if (end < 0) {
      return content;
    }
    int nl = content.indexOf('\n', end + 4);
    return nl < 0 ? "" : content.substring(nl + 1).replaceFirst("^\n+", "");
  }

  /** The front matter's format number, 0 when there is none (written before FR-134). */
  public static int format(String content) {
    if (content == null || !content.startsWith("---\n")) {
      return 0;
    }
    Matcher m = Pattern.compile("(?m)^format:\\s*(\\d+)\\s*$").matcher(content.substring(0, Math.max(0, content.indexOf("\n---", 4))));
    return m.find() ? Integer.parseInt(m.group(1)) : 0;
  }

  /** The {@code ##} sections in order; text before the first one is dropped (title line). */
  public static List<Section> sections(String name, String content) {
    List<Section> out = new ArrayList<>();
    String title = null;
    String id = null;
    StringBuilder text = new StringBuilder();
    boolean fence = false;
    for (String line : body(content).split("\n", -1)) {
      fence ^= line.startsWith("```");
      Matcher m = fence ? null : HEADING.matcher(line);
      if (m != null && m.matches()) {
        if (title != null) {
          out.add(new Section(id, title, text.toString().strip()));
        }
        title = m.group(1).strip();
        id = m.group(2) != null ? m.group(2) : idOf(name, title);
        text.setLength(0);
      } else if (title != null) {
        text.append(line).append('\n');
      }
    }
    if (title != null) {
      out.add(new Section(id, title, text.toString().strip()));
    }
    return out;
  }

  /** The known section id of a title without {#id} ("Business rule" → br), else a slug of the title. */
  static String idOf(String name, String title) {
    String t = fold(title).replaceFirst("^\\d+[.)]\\s*", "");
    for (Sec s : SECTIONS.getOrDefault(name, List.of())) {
      if (t.startsWith(fold(s.title()))) {
        return s.id();
      }
    }
    return t.replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
  }

  /** Lowercase without diacritics: "Tiêu chí" → "tieu chi". */
  public static String fold(String s) {
    return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").replace('đ', 'd').replace('Đ', 'D')
        .toLowerCase(Locale.ROOT).strip();
  }

  /**
   * Object definitions of the file, in order: a table row, a bullet (with its indented continuation lines) or a {@code ###} heading
   * block starting with the id. Only kinds whose home is this file count; elsewhere an id is a citation.
   */
  public static List<Obj> objects(String name, String content) {
    return definitions(name, content, true);
  }

  /** Every line that defines an object of any kind, home or not (FR-136 lint: a definition outside its home file). */
  static List<Obj> definitions(String name, String content, boolean homeOnly) {
    List<Obj> out = new ArrayList<>();
    String[] lines = body(content).split("\n", -1);
    boolean fence = false;
    for (int i = 0; i < lines.length; i++) {
      fence ^= lines[i].startsWith("```");
      Matcher m = fence ? null : DEF.matcher(lines[i]);
      if (m == null || !m.find()) {
        continue;
      }
      String id = m.group(1);
      if (homeOnly && !isHome(id.substring(0, id.indexOf('-')), name)) {
        continue;
      }
      StringBuilder text = new StringBuilder(lines[i]);
      boolean heading = lines[i].startsWith("#");
      for (int j = i + 1; j < lines.length; j++) {
        String l = lines[j];
        boolean more = heading ? !l.startsWith("#") : l.startsWith("  ") && !l.isBlank();
        if (!more) {
          break;
        }
        text.append('\n').append(l);
        i = j;
      }
      out.add(new Obj(id, text.toString().strip()));
    }
    return out;
  }

  /** FR-141: sections and objects of every formatted document, with hash, token estimate and a one-line summary. */
  public static List<Entry> index(Map<String, String> docs) {
    List<Entry> out = new ArrayList<>();
    new java.util.TreeMap<>(docs).forEach((name, content) -> {
      if (!name.endsWith(".md") || name.equals("history.md") || content == null || content.isBlank()) {
        return;
      }
      for (Section s : sections(name, content)) {
        out.add(new Entry(name + "#" + s.id(), name, s.title(), hash(s.text()), TokenLog.estimate(s.text()), oneLine(s.text())));
      }
      for (Obj o : objects(name, content)) {
        out.add(new Entry(o.id(), name, oneLine(o.text()), hash(o.text()), TokenLog.estimate(o.text()), oneLine(o.text())));
      }
    });
    return out;
  }

  /** First meaningful line, table pipes and Markdown marks removed, at most 120 characters. */
  static String oneLine(String text) {
    for (String l : text.split("\n")) {
      String s = l.replaceAll("^[#>*\\-\\s|]+|[\\s|]+$", "").replaceAll("\\s*\\|\\s*", " · ").replace("**", "").strip();
      if (!s.isEmpty() && !s.matches("[·\\-:\\s]+")) {
        return s.length() <= 120 ? s : s.substring(0, 119) + "…";
      }
    }
    return "";
  }

  public static String hash(String s) {
    try {
      byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(d, 0, 6);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The section with this id (or known title), null when absent. */
  public static Section section(String name, String content, String id) {
    return sections(name, content).stream().filter(s -> s.id().equals(id)).findFirst().orElse(null);
  }

  /**
   * FR-144: replaces the body of one section, so an agent that holds only that section never rewrites (and loses) the rest. A section
   * the document lacks goes before the next known section of the fixed order, else at the end. text may repeat the heading line.
   */
  public static String replaceSection(String name, String content, String id, String text) {
    String body = text.strip().replaceFirst("^##\\s[^\\n]*\\n?", "").strip();
    List<String> lines = new ArrayList<>(List.of((content == null ? "" : content).split("\n", -1)));
    List<String> order = SECTIONS.getOrDefault(name, List.of()).stream().map(Sec::id).toList();
    int start = -1;
    int next = -1;
    boolean fence = false;
    for (int i = 0; i < lines.size(); i++) {
      fence ^= lines.get(i).startsWith("```");
      Matcher m = fence ? null : HEADING.matcher(lines.get(i));
      if (m == null || !m.matches()) {
        continue;
      }
      String sid = m.group(2) != null ? m.group(2) : idOf(name, m.group(1).strip());
      if (start >= 0) {
        next = i;
        break;
      }
      if (sid.equals(id)) {
        start = i;
      } else if (next < 0 && order.indexOf(id) >= 0 && order.indexOf(sid) > order.indexOf(id)) {
        next = i; // first section that comes after the missing one
        break;
      }
    }
    int end = next < 0 ? lines.size() : next;
    List<String> block = new ArrayList<>();
    if (start < 0) {
      String title = SECTIONS.getOrDefault(name, List.of()).stream().filter(s -> s.id().equals(id)).map(Sec::title).findFirst()
          .orElseThrow(() -> new IllegalArgumentException(name + " không có mục {#" + id + "}; các mục: " + order));
      block.add(name.equals(Brief.DOC) ? "## " + (order.indexOf(id) + 1) + ". " + title : "## " + title + " {#" + id + "}");
      start = end;
    } else {
      block.add(lines.get(start));
    }
    block.add("");
    block.addAll(List.of(body.split("\n", -1)));
    block.add("");
    List<String> out = new ArrayList<>(lines.subList(0, start));
    if (start == lines.size() && !out.isEmpty() && !out.get(out.size() - 1).isBlank()) {
      out.add("");
    }
    out.addAll(block);
    out.addAll(lines.subList(end, lines.size()));
    return String.join("\n", out).replaceAll("\n{3,}", "\n\n");
  }

  /** "## Đang làm" → "## Đang làm {#dang-lam}" for the headings of the fixed layout that lack their id (outside code fences). */
  public static String withIds(String name, String content) {
    StringBuilder out = new StringBuilder();
    boolean fence = false;
    Set<String> known = new java.util.HashSet<>();
    SECTIONS.getOrDefault(name, List.of()).forEach(s -> known.add(s.id()));
    for (String line : content.split("\n", -1)) {
      fence ^= line.startsWith("```");
      Matcher m = fence ? null : HEADING.matcher(line);
      if (m != null && m.matches() && m.group(2) == null && known.contains(idOf(name, m.group(1).strip()))) {
        line = "## " + m.group(1).strip() + " {#" + idOf(name, m.group(1).strip()) + "}";
      }
      out.append(line).append('\n');
    }
    return out.substring(0, out.length() - 1);
  }

  /** At least one required section of the fixed layout is there. */
  public static boolean hasRequiredSection(String name, String content) {
    Set<String> required = new java.util.HashSet<>();
    SECTIONS.getOrDefault(name, List.of()).stream().filter(Sec::required).forEach(s -> required.add(s.id()));
    return sections(name, content).stream().anyMatch(s -> required.contains(s.id()));
  }

  /** id → definition text of all home objects across the documents. */
  public static Map<String, String> allObjects(Map<String, String> docs) {
    Map<String, String> out = new LinkedHashMap<>();
    docs.forEach((name, content) -> objects(name, content).forEach(o -> out.putIfAbsent(o.id(), o.text())));
    return out;
  }
}
