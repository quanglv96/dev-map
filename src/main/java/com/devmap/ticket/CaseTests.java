package com.devmap.ticket;

import com.devmap.rule.QualityGate;
import com.devmap.rule.ToolOutput;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * BR-23: which cases of brief.md the gate proved, worked out by code and never by an agent. A case counts as tested when a test file the
 * ticket changed names it (AC-1, ac1…) in a line of the ticket and the step that runs that file ran.
 */
final class CaseTests {

  /** file: repo-relative path of a test file; lines: the ones this ticket added or changed. */
  record TestFile(String file, List<String> lines) {
  }

  private static final Pattern AC = Pattern.compile("(?i)(?<![a-z])AC[-_ ]?(\\d+)");
  private static final Pattern INTEGRATION = Pattern.compile("(?i).*(IT|IntegrationTests?)$");

  private CaseTests() {
  }

  /** Adds the results of one repo to out: AC-n → Đạt | Lỗi. What stays out is "Chưa kiểm". */
  static void add(Map<String, String> out, List<TestFile> files, List<QualityGate.Result> results) {
    List<QualityGate.Step> steps = results.stream().flatMap(r -> r.steps().stream()).toList();
    for (TestFile f : files) {
      String name = f.file().replaceAll("^.*/|\\.[^./]+$", "");
      String result = result(name, steps.stream().filter(s -> s.name().equals(INTEGRATION.matcher(name).matches() ? "integration_test"
          : "unit_test")).toList());
      if (result == null) {
        continue;
      }
      Set<String> ids = new LinkedHashSet<>();
      f.lines().forEach(l -> {
        Matcher m = AC.matcher(l);
        while (m.find()) {
          ids.add("AC-" + m.group(1));
        }
      });
      ids.forEach(id -> out.merge(id, result, (a, b) -> a.equals(Brief.FAILED) ? a : b));
    }
  }

  /** null: not known, the step did not run or stopped on something else. */
  private static String result(String test, List<QualityGate.Step> steps) {
    List<QualityGate.Step> failed = steps.stream().filter(s -> !s.passed()).toList();
    Pattern named = Pattern.compile("(?<![\\w$])" + Pattern.quote(test.replaceAll("\\d+", "#")) + "(?!\\w)"); // errors() blanks numbers
    if (failed.stream().anyMatch(s -> ToolOutput.errors(s.output()).stream().anyMatch(e -> named.matcher(e).find()))) {
      return Brief.FAILED;
    }
    return steps.isEmpty() || !failed.isEmpty() ? null : Brief.PASSED;
  }

  /** The cells of the "Test" column, linked to the log of this run. */
  static Map<String, String> cells(List<Brief.Case> cases, Map<String, String> results, String evidence) {
    Map<String, String> out = new LinkedHashMap<>();
    cases.forEach(c -> out.put(c.id(), "[" + results.getOrDefault(c.id(), Brief.UNCHECKED) + "](" + evidence + ")"));
    return out;
  }

  static List<String> pick(String content, Set<Integer> changed) {
    List<String> lines = content.lines().toList();
    if (changed == null || changed.isEmpty()) {
      return lines; // untracked: the whole file is the ticket's
    }
    List<String> out = new ArrayList<>();
    changed.stream().sorted().filter(n -> n >= 1 && n <= lines.size()).forEach(n -> out.add(lines.get(n - 1)));
    return out;
  }
}
