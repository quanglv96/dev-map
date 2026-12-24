package com.devmap.rule;

import com.devmap.graph.CodeShape;
import com.devmap.graph.CodeShape.Fn;
import com.devmap.graph.CodeShape.Type;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * FR-247 "Code mẫu": one short piece of the project's own code per layer, picked while the conventions are collected (no LLM); the PMO
 * approves or replaces them with the rest of conventions.md. Of all candidates the one nearest to IDEAL lines wins.
 */
final class CodeSamples {

  private static final int MIN = 4;
  private static final int MAX = 15;
  private static final int IDEAL = 9;
  private static final Pattern ERROR = Pattern.compile("\\bcatch\\b|\\bthrow\\b|\\bexcept\\b|\\braise\\b|err != nil");
  private static final Pattern TEST_PATH = Pattern.compile("(^|/)(tests?|__tests__)/"
      + "|(Test|Tests|IT)\\.java$|[._](test|spec)\\.|(^|/)test_");

  private record Sample(String where, String lang, String code, int distance) {
  }

  private final Map<String, Sample> best = new LinkedHashMap<>();

  CodeSamples() {
    for (String layer : new String[] {"Controller", "Service", "Repository", "Test", "Xử lý lỗi"}) {
      best.put(layer, null);
    }
  }

  void add(String repo, String path, String text) {
    CodeShape shape = CodeShape.of(path, text);
    if (shape == null) {
      return;
    }
    String[] lines = text.replace("\r\n", "\n").split("\n", -1);
    boolean test = TEST_PATH.matcher(path).find();
    for (Type t : shape.types()) {
      if (!test && t.name().endsWith("Repository") && t.kind().equals("interface")) {
        offer("Repository", repo, path, shape.lang(), lines, t.line(), t.end());
      }
    }
    for (Fn f : shape.functions()) {
      String owner = (f.owner() + " " + path).toLowerCase(java.util.Locale.ROOT);
      String layer = test ? f.annotations().contains("Test") || f.name().startsWith("test") ? "Test" : null
          : owner.contains("controller") || owner.contains("handler") || owner.contains("route") ? "Controller"
          : owner.contains("service") ? "Service" : owner.contains("repositor") || owner.contains("dao") ? "Repository" : null;
      if (layer != null && !f.accessor() && f.isPublic() | test) {
        offer(layer, repo, path, shape.lang(), lines, f.line(), f.end());
      }
      if (!test && ERROR.matcher(cut(lines, f.line(), f.end())).find()) {
        offer("Xử lý lỗi", repo, path, shape.lang(), lines, f.line(), f.end());
      }
    }
  }

  private void offer(String layer, String repo, String path, String lang, String[] lines, int from, int to) {
    int n = to - from + 1;
    String code = cut(lines, from, to);
    Sample old = best.get(layer);
    int distance = Math.abs(n - IDEAL);
    boolean taken = best.values().stream().anyMatch(s -> s != null && s.code().equals(code));
    if (n >= MIN && n <= MAX && !taken && (old == null || distance < old.distance())) {
      best.put(layer, new Sample(repo + ":" + path + ":" + from, lang, code, distance));
    }
  }

  private static String cut(String[] lines, int from, int to) {
    return String.join("\n", java.util.Arrays.asList(lines).subList(from - 1, Math.min(to, lines.length))).stripIndent();
  }

  /** "" when the project has nothing short enough. */
  String markdown() {
    StringBuilder sb = new StringBuilder();
    best.forEach((layer, s) -> {
      if (s != null) {
        sb.append("\n**").append(layer).append("** (`").append(s.where()).append("`)\n\n```").append(s.lang()).append('\n').append(s.code())
            .append("\n```\n");
      }
    });
    return sb.isEmpty() ? "" : "\n### Code mẫu (viết theo cách này)\n" + sb;
  }
}
