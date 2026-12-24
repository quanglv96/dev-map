package com.devmap.ticket;

import com.devmap.config.CleanCodeConfig;
import com.devmap.git.GitService;
import com.devmap.graph.SourceIndexer;
import com.devmap.rule.CleanGate;
import com.devmap.rule.CleanGate.Created;
import com.devmap.rule.CleanGate.Violation;
import com.devmap.rule.QualityGate;
import com.devmap.ticket.CleanReport.Part;
import com.devmap.ticket.DevState.RepoWork;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/** Runs the clean gate of one repo for a ticket: what the plan allowed, what the diff really is, and the step the gate shows. */
final class CleanCheck {

  static final String STEP = "clean_code";

  private CleanCheck() {
  }

  /** tree: the code to measure, as git.workTree. mask: every text of the result goes through it (NFR-21). */
  static Part run(GitService git, RepoWork w, String tree, List<PlanItems.Item> plan, boolean plansCreation, CleanCodeConfig cfg,
      RiskLevel risk, UnaryOperator<String> mask) {
    Path wt = Path.of(w.worktree());
    List<PlanItems.Item> mine = plan.stream().filter(i -> i.repo().equals(w.repo())).toList();
    String planned = plansCreation ? String.join("\n", mine.stream().map(PlanItems.Item::create).toList()) : null;
    // FR-237 by risk level: LIGHT no, STANDARD as configured, DEEP blocks
    String level = cfg.gate().uncoveredNewLines();
    String coverage = risk == RiskLevel.LIGHT || level.equals("off") ? "off" : risk == RiskLevel.DEEP ? "error" : level;
    CleanGate.Report r = CleanGate.check(new CleanGate.Input(wt, git.changedLines(wt, w.baseCommit()),
        f -> git.show(wt, w.baseCommit(), f), cfg.gate(), planned, coverage));
    Map<String, int[]> size = size(git, wt, w.baseCommit(), tree);
    int added = size.values().stream().mapToInt(x -> x[0]).sum();
    int removed = size.values().stream().mapToInt(x -> x[1]).sum();
    Integer estimated = estimate(mine);
    return new Part(w.repo(), size.size(), added, removed, estimated, over(mine, size, estimated, cfg.gate().diffOverEstimatePct()),
        r.complexity(), r.created().stream().map(c -> new Created(c.kind(), mask.apply(c.symbol()), c.file(), c.line(), c.complexity()))
            .toList(), r.violations().stream().map(v -> new Violation(v.check(), v.level(), v.file(), v.line(), mask.apply(v.symbol()),
                mask.apply(v.message()))).toList(), r.skipped());
  }

  /** The gate step: errors block, warnings are listed and wait for a reason at hand-over (FR-240). */
  static QualityGate.Result step(Part p, Map<String, String> reasons, long millis) {
    List<Violation> errors = p.violations().stream().filter(v -> v.level().equals("error") && CleanReport.reason(v, reasons) == null)
        .toList();
    List<String> lines = new ArrayList<>(errors.stream().map(Violation::toString).toList());
    p.violations().stream().filter(v -> !errors.contains(v)).forEach(v -> lines.add(new Violation(v.check(), "warn", v.file(), v.line(),
        v.symbol(), v.message()) + (CleanReport.reason(v, reasons) == null ? "" : " (có lý do: " + CleanReport.reason(v, reasons) + ")")));
    p.skipped().forEach(x -> lines.add("Bỏ qua: " + x));
    return new QualityGate.Result(p.repo(), List.of(new QualityGate.Step(STEP, "cổng gọn trên diff", errors.isEmpty(),
        errors.isEmpty() ? 0 : 1, millis, String.join("\n", lines))));
  }

  /** A check that cannot run never blocks a ticket (NFR-20): it is listed as skipped. */
  static Part broken(RepoWork w, RuntimeException e) {
    return new Part(w.repo(), 0, 0, 0, null, null, 0, null, null, List.of("cổng gọn lỗi, không chấm: " + e));
  }

  /** file → added, removed lines since the base; test files are not part of the size. */
  private static Map<String, int[]> size(GitService git, Path wt, String base, String tree) {
    SourceIndexer indexer = new SourceIndexer();
    Map<String, int[]> out = new LinkedHashMap<>();
    git.run(wt, "-c", "core.quotepath=off", "diff", "--numstat", "--no-renames", base, tree).output().lines()
        .map(l -> l.split("\t")).filter(c -> c.length == 3 && c[0].matches("\\d+") && indexer.indexable(c[2]))
        .forEach(c -> out.put(c[2], new int[] {Integer.parseInt(c[0]), Integer.parseInt(c[1])}));
    return out;
  }

  private static Integer estimate(List<PlanItems.Item> items) {
    int sum = 0;
    for (PlanItems.Item i : items) {
      PlanItems.DiffSize d = PlanItems.diffSize(i.diff());
      if (d == null) {
        return null;
      }
      sum += d.lines();
    }
    return items.isEmpty() ? null : sum;
  }

  /** FR-236: the whole repo against the sum of its T-n, and each T-n against the files only it names. */
  private static List<String> over(List<PlanItems.Item> items, Map<String, int[]> size, Integer estimated, int pct) {
    if (estimated == null || pct == 0) {
      return List.of();
    }
    List<String> out = new ArrayList<>();
    Map<String, Integer> actual = new LinkedHashMap<>();
    size.forEach((file, n) -> {
      String stem = file.substring(file.lastIndexOf('/') + 1).replaceAll("\\.\\w+$", "");
      List<PlanItems.Item> names = items.stream().filter(i -> i.text().contains(stem)).toList();
      if (names.size() == 1) {
        actual.merge(names.get(0).id(), n[0] + n[1], Integer::sum);
      }
    });
    for (PlanItems.Item i : items) {
      int planned = PlanItems.diffSize(i.diff()).lines();
      int real = actual.getOrDefault(i.id(), 0);
      if (tooMuch(real, planned, pct)) {
        out.add(i.id() + " " + real + "/" + planned + " dòng");
      }
    }
    int all = size.values().stream().mapToInt(n -> n[0] + n[1]).sum();
    if (out.isEmpty() && tooMuch(all, estimated, pct)) {
      out.add("cả repo " + all + "/" + estimated + " dòng");
    }
    return out;
  }

  private static boolean tooMuch(int real, int planned, int pct) {
    return real * 100L > planned * (100L + pct);
  }
}
