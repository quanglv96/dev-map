package com.devmap.jira;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * PROMPT_JIRA FR-171 / FR-172: the small Markdown DevMap writes into a draft (## headings, bullets, tables, paragraphs) as Jira wants
 * it: ADF on Cloud, wiki markup on Server/DC. Also strips what never leaves the machine (code blocks, query output, machine paths)
 * and turns what Jira returns back into plain text, so a hash tells whether someone edited an issue on Jira (FR-181).
 */
public final class JiraFormat {

  private static final Pattern FENCE = Pattern.compile("(?s)```.*?(```|$)");
  private static final Pattern WIN_PATH = Pattern.compile("(?i)(?<![\\w/])[a-z]:[\\\\/][^\\s|`)\"'<>]*");
  private static final Pattern UNIX_PATH = Pattern.compile("(?<![\\w.~])/(?:home|Users|root|var|opt|tmp|mnt|srv|etc|usr)/[^\\s|`)\"'<>]*");
  private static final Pattern UNC_PATH = Pattern.compile("\\\\\\\\[\\w.-]+\\\\[^\\s|`)\"'<>]*");

  private JiraFormat() {
  }

  /** FR-172: no code blocks (nor the query results they hold), no paths of this machine. Secrets are masked by the caller. */
  public static String strip(String md) {
    if (md == null) {
      return "";
    }
    String s = FENCE.matcher(md).replaceAll("_(đoạn code đã lược bỏ)_");
    s = WIN_PATH.matcher(s).replaceAll("[đường dẫn máy]");
    s = UNC_PATH.matcher(s).replaceAll("[đường dẫn máy]");
    return UNIX_PATH.matcher(s).replaceAll("[đường dẫn máy]");
  }

  /** Text of a cell or line without Markdown emphasis and code marks. */
  static String inline(String s) {
    return s.replace("**", "").replace("__", "").replace("`", "").replaceAll("\\[([^]]*)]\\([^)]*\\)", "$1").strip();
  }

  private record Block(String kind, List<String> lines) {
  }

  /** Paragraph, heading, bullets, table: consecutive lines of one kind form one block. */
  private static List<Block> blocks(String md) {
    List<Block> out = new ArrayList<>();
    for (String raw : md.split("\\R")) {
      String line = raw.stripTrailing();
      String kind = line.isBlank() ? null : line.startsWith("#") ? "h" : line.strip().startsWith("|") ? "table"
          : line.strip().matches("^[-*+]\\s+.*|^\\d+[.)]\\s+.*") ? "list" : "p";
      if (kind == null) {
        out.add(new Block("gap", List.of()));
        continue;
      }
      Block last = out.isEmpty() ? null : out.get(out.size() - 1);
      if (last != null && last.kind().equals(kind) && !kind.equals("h")) {
        last.lines().add(line);
      } else {
        List<String> l = new ArrayList<>();
        l.add(line);
        out.add(new Block(kind, l));
      }
    }
    return out.stream().filter(b -> !b.kind().equals("gap")).toList();
  }

  private static List<List<String>> rows(List<String> lines) {
    List<List<String>> out = new ArrayList<>();
    for (String l : lines) {
      String s = l.strip().replaceFirst("^\\|", "").replaceFirst("\\|$", "");
      if (s.matches("[\\s:|-]+")) {
        continue; // separator line
      }
      List<String> cells = new ArrayList<>();
      for (String c : s.split("(?<!\\\\)\\|", -1)) {
        cells.add(inline(c));
      }
      out.add(cells);
    }
    return out;
  }

  private static String item(String line) {
    return inline(line.strip().replaceFirst("^([-*+]|\\d+[.)])\\s+", ""));
  }

  // ------------------------------------------------------------------ ADF (Cloud)

  public static ObjectNode adf(String md) {
    ObjectNode doc = JiraClient.JSON.createObjectNode().put("type", "doc").put("version", 1);
    ArrayNode content = doc.putArray("content");
    for (Block b : blocks(md == null ? "" : md)) {
      switch (b.kind()) {
        case "h" -> {
          String l = b.lines().get(0);
          int level = Math.min(6, Math.max(1, (int) l.chars().takeWhile(c -> c == '#').count()));
          ObjectNode h = content.addObject().put("type", "heading");
          h.putObject("attrs").put("level", Math.max(3, level));
          text(h.putArray("content"), inline(l.replaceFirst("^#+\\s*", "").replaceAll("\\s*\\{#[\\w-]+}\\s*$", "")));
        }
        case "list" -> {
          ArrayNode items = content.addObject().put("type", "bulletList").putArray("content");
          b.lines().forEach(l -> paragraph(items.addObject().put("type", "listItem").putArray("content"), item(l)));
        }
        case "table" -> {
          List<List<String>> rows = rows(b.lines());
          if (rows.isEmpty()) {
            continue;
          }
          ArrayNode tr = content.addObject().put("type", "table").putArray("content");
          for (int i = 0; i < rows.size(); i++) {
            ArrayNode cells = tr.addObject().put("type", "tableRow").putArray("content");
            for (String c : rows.get(i)) {
              paragraph(cells.addObject().put("type", i == 0 ? "tableHeader" : "tableCell").putArray("content"), c);
            }
          }
        }
        default -> paragraph(content, inline(String.join(" ", b.lines())));
      }
    }
    return doc;
  }

  private static void paragraph(ArrayNode parent, String text) {
    text(parent.addObject().put("type", "paragraph").putArray("content"), text);
  }

  private static void text(ArrayNode parent, String text) {
    if (!text.isEmpty()) { // ADF refuses empty text nodes
      parent.addObject().put("type", "text").put("text", text);
    }
  }

  // ------------------------------------------------------------------ wiki markup (Server/DC)

  public static String wiki(String md) {
    StringBuilder out = new StringBuilder();
    for (Block b : blocks(md == null ? "" : md)) {
      switch (b.kind()) {
        case "h" -> out.append("h3. ").append(esc(inline(b.lines().get(0).replaceFirst("^#+\\s*", "")
            .replaceAll("\\s*\\{#[\\w-]+}\\s*$", "")))).append('\n');
        case "list" -> b.lines().forEach(l -> out.append("* ").append(esc(item(l))).append('\n'));
        case "table" -> {
          List<List<String>> rows = rows(b.lines());
          for (int i = 0; i < rows.size(); i++) {
            String sep = i == 0 ? "||" : "|";
            out.append(sep);
            rows.get(i).forEach(c -> out.append(c.isEmpty() ? " " : esc(c).replace("|", "\\|")).append(sep));
            out.append('\n');
          }
        }
        default -> out.append(esc(inline(String.join(" ", b.lines())))).append('\n');
      }
      out.append('\n');
    }
    return out.toString().strip();
  }

  private static String esc(String s) {
    return s.replace("{", "\\{").replace("[", "\\[");
  }

  /** The description in the format of the site. */
  public static JsonNode description(String md, boolean cloud) {
    return cloud ? adf(md) : TextNode.valueOf(wiki(md));
  }

  // ------------------------------------------------------------------ back to text (FR-181)

  /** Readable text of an ADF document or a wiki string, one line per block. */
  public static String plain(JsonNode n) {
    if (n == null || n.isNull() || n.isMissingNode()) {
      return "";
    }
    if (n.isTextual()) {
      return n.asText();
    }
    StringBuilder out = new StringBuilder();
    walk(n, out);
    return out.toString().strip();
  }

  private static void walk(JsonNode n, StringBuilder out) {
    if (n.has("text")) {
      out.append(n.path("text").asText());
    }
    n.path("content").forEach(c -> walk(c, out));
    String type = n.path("type").asText();
    if (List.of("paragraph", "heading", "tableRow").contains(type)) {
      out.append('\n');
    } else if (List.of("tableHeader", "tableCell").contains(type)) {
      out.append(" | ");
    }
  }

  /** Hash of summary + description ignoring layout and whitespace: equal when nobody changed the words on Jira. */
  public static String fingerprint(String summary, JsonNode description) {
    String text = (summary == null ? "" : summary) + "\n" + plain(description);
    return com.devmap.ticket.DocFormat.hash(text.replaceAll("[\\s|*#_{}\\[\\]\\\\]+", ""));
  }
}
