package com.devmap.rule;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * FR-151: what an agent gets of a command's output. The full output goes to evidence/; the agent gets test totals and the failing
 * tests (name, message, first 10 stack lines), or for anything else the first and last lines with a count of what was left out.
 */
public final class ToolOutput {

  public static final int MAX_LINES = 200;
  private static final int STACK = 10;
  /** Surefire/Failsafe totals: "Tests run: 12, Failures: 2, Errors: 0, Skipped: 0" (the per-class line has " -- in" after it). */
  private static final Pattern TOTAL = Pattern.compile("Tests run: \\d+, Failures: \\d+, Errors: \\d+, Skipped: \\d+\\s*$");
  /** A failing test: surefire "… <<< FAILURE!", JUnit console "✘", pytest "FAILED", jest "✕". */
  private static final Pattern FAILED = Pattern.compile("<<< (FAILURE|ERROR)!\\s*$|^\\s*(✘|✕|FAILED )");

  private ToolOutput() {
  }

  public static String digest(String output) {
    if (output == null || output.isBlank()) {
      return "";
    }
    List<String> lines = output.lines().toList();
    String total = null;
    for (String l : lines) {
      if (TOTAL.matcher(l).find()) {
        total = l.replaceFirst("^\\[\\w+]\\s*", "").strip();
      }
    }
    List<String> failures = failures(lines);
    if (total == null && failures.isEmpty()) {
      return clip(lines);
    }
    StringBuilder sb = new StringBuilder("Tổng: ").append(total == null ? "không thấy dòng tổng" : total).append('\n');
    if (failures.isEmpty()) {
      sb.append("Không có test fail.\n");
    } else {
      sb.append(failures.size()).append(" test fail:\n");
      failures.forEach(f -> sb.append(f).append('\n'));
    }
    lines.stream().filter(l -> l.contains("COMPILATION ERROR") || l.matches("^\\[ERROR] .*\\.(java|kt|ts|js):.*")).limit(20)
        .forEach(l -> sb.append(l).append('\n'));
    return sb.toString().strip();
  }

  private static final Pattern SOURCE_ERROR = Pattern.compile(
      "(?i)\\berror\\b.*\\.(java|kts?|tsx?|jsx?|py|go|cs)\\b|\\.(java|kts?|tsx?|jsx?|py|go|cs)\\b.*\\berror\\b");

  /**
   * D-65: what identifies a failure across gate runs: compile/lint error lines naming a source file and failing test lines, with
   * numbers (line, column, time) blanked so the same error still matches after the file moved. Empty = nothing recognisable.
   */
  public static List<String> errors(String output) {
    if (output == null) {
      return List.of();
    }
    List<String> lines = output.lines().toList();
    List<String> out = new ArrayList<>();
    for (int i = 0; i < lines.size(); i++) {
      String l = lines.get(i);
      if (!SOURCE_ERROR.matcher(l).find() && !(FAILED.matcher(l).find() && !l.contains(" -- in "))) {
        continue;
      }
      StringBuilder e = new StringBuilder(l.strip());
      // javac/maven "cannot find symbol" names the symbol on the lines after: two such errors in one file are not the same error
      for (int j = i + 1; j < Math.min(lines.size(), i + 6) && !SOURCE_ERROR.matcher(lines.get(j)).find(); j++) {
        if (DETAIL.matcher(lines.get(j)).find()) {
          e.append(" | ").append(lines.get(j).strip());
        }
      }
      String key = e.toString().replaceAll("\\d+(\\.\\d+)?", "#");
      if (!out.contains(key)) {
        out.add(key);
      }
    }
    return out;
  }

  private static final Pattern DETAIL = Pattern.compile("^\\s*(symbol|location|required|found|reason)\\s*:");

  /** Each failing test: its line, then the message and up to 10 stack lines, until the next log line or blank line. */
  private static List<String> failures(List<String> lines) {
    List<String> out = new ArrayList<>();
    for (int i = 0; i < lines.size(); i++) {
      String l = lines.get(i);
      if (!FAILED.matcher(l).find() || l.contains(" -- in ")) {
        continue; // the per-class summary line is not a test
      }
      StringBuilder block = new StringBuilder(l.strip());
      int stack = 0;
      for (int j = i + 1; j < lines.size(); j++) {
        String n = lines.get(j);
        if (n.isBlank() || n.startsWith("[") || FAILED.matcher(n).find()) {
          break;
        }
        boolean frame = n.strip().startsWith("at ");
        if (frame && ++stack > STACK) {
          continue;
        }
        block.append('\n').append(n);
      }
      out.add(block.toString());
    }
    return out;
  }

  /** First and last lines, MAX_LINES in all, with a line saying how many were left out. */
  public static String clip(List<String> lines) {
    if (lines.size() <= MAX_LINES) {
      return String.join("\n", lines);
    }
    int half = MAX_LINES / 2;
    return String.join("\n", lines.subList(0, half)) + "\n… (đã lược " + (lines.size() - MAX_LINES) + " dòng; bản đầy đủ trong evidence/)\n"
        + String.join("\n", lines.subList(lines.size() - half, lines.size()));
  }
}
