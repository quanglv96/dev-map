package com.devmap.ticket;

import java.util.List;

/**
 * Front matter of task.md. handoff: set while the ticket waits to continue on another machine (FR-55). flags: what needs attention
 * (FR-88); reopened is the "reopened" flag (count) and stays its own field as before.
 */
public record Task(
    String id,
    String type,
    String title,
    TaskStatus status,
    TaskStatus previousStatus,
    RiskLevel riskLevel,
    int approvalRound,
    List<String> repos,
    String branch,
    int version,
    int reopened,
    String created,
    String updated,
    Handoff handoff,
    Flags flags,
    Feedback feedback) {

  public static final List<String> TYPES = List.of("FEAT", "MAINT", "BUG");

  /** FR-55: the machine that handed the ticket over and the pushed commit of each repo to continue from. */
  public record Handoff(String machine, String at, List<Repo> repos) {

    public record Repo(String repo, String branch, String commit) {
    }

    public Handoff {
      repos = repos == null ? List.of() : List.copyOf(repos);
    }
  }

  /**
   * FR-88. needsPmo: why the ticket waits for the PMO while keeping its status (null = not waiting); openProposals: proposals still
   * OPEN or NEEDS_PMO; syncPaused: automatic sync between agents is off (FR-83); midChange: AC/scope changed while implementing;
   * fileOverlap: other open tickets touching the same files; approvedPlan: plan.md version of the last PMO approval (FR-87).
   */
  public record Flags(String needsPmo, int openProposals, boolean syncPaused, boolean midChange, List<String> fileOverlap,
      Integer approvedPlan) {

    public static final Flags NONE = new Flags(null, 0, false, false, List.of(), null);

    public Flags {
      fileOverlap = fileOverlap == null ? List.of() : List.copyOf(fileOverlap);
    }

    public Flags withNeedsPmo(String reason) {
      return new Flags(reason, openProposals, syncPaused, midChange, fileOverlap, approvedPlan);
    }

    public Flags withOpenProposals(int n) {
      return new Flags(needsPmo, n, syncPaused, midChange, fileOverlap, approvedPlan);
    }

    public Flags withSyncPaused(boolean v) {
      return new Flags(needsPmo, openProposals, v, midChange, fileOverlap, approvedPlan);
    }

    public Flags withMidChange(boolean v) {
      return new Flags(needsPmo, openProposals, syncPaused, v, fileOverlap, approvedPlan);
    }

    public Flags withFileOverlap(List<String> ids) {
      return new Flags(needsPmo, openProposals, syncPaused, midChange, ids, approvedPlan);
    }

    public Flags withApprovedPlan(Integer v) {
      return new Flags(needsPmo, openProposals, syncPaused, midChange, fileOverlap, v);
    }
  }

  /**
   * FR-106: the PMO's last "Không chốt / Không đồng ý". from: the gate (wait_approval, wait_confirm); route: where it sent the ticket
   * (analysis = misunderstood requirement, implement = code fault); guessed: DevMap classified it, the PMO may change it ("Đổi").
   */
  public record Feedback(String at, TaskStatus from, TaskStatus route, String text, boolean guessed) {
  }

  public Task {
    repos = repos == null ? List.of() : List.copyOf(repos);
    flags = flags == null ? Flags.NONE : flags;
    riskLevel = riskLevel == null ? RiskLevel.STANDARD : riskLevel;
  }

  /** A new ticket (FR-05): SA proposes the risk level while analysing, STANDARD until then. */
  static Task fresh(String id, String type, String title, List<String> repos, String branch, String now) {
    return new Task(id, type, title, TaskStatus.NEW, null, RiskLevel.STANDARD, 0,
        repos, branch, 0, 0, now, now, null, null, null);
  }

  /** Any status change: the feedback of the previous gate decision no longer applies once the ticket moves on. */
  Task withStatus(TaskStatus s, String now) {
    return new Task(id, type, title, s, previousStatus, riskLevel, approvalRound,
        repos, branch, version, reopened, created, now, handoff, flags, null);
  }

  Task withPrevious(TaskStatus p) {
    return new Task(id, type, title, status, p, riskLevel, approvalRound,
        repos, branch, version, reopened, created, updated, handoff, flags, feedback);
  }

  Task withRisk(RiskLevel r, String now) {
    return new Task(id, type, title, status, previousStatus, r, approvalRound,
        repos, branch, version, reopened, created, now, handoff, flags, feedback);
  }

  Task withApprovalRound(int n) {
    return new Task(id, type, title, status, previousStatus, riskLevel, n,
        repos, branch, version, reopened, created, updated, handoff, flags, feedback);
  }

  Task withFeedback(Feedback f) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound,
        repos, branch, version, reopened, created, updated, handoff, flags, f);
  }

  Task withVersion(int v, String now) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound,
        repos, branch, v, reopened, created, now, handoff, flags, feedback);
  }

  Task withBranch(String b, String now) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound,
        repos, b, version, reopened, created, now, handoff, flags, feedback);
  }

  Task withRepos(List<String> r, String now) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound,
        r, branch, version, reopened, created, now, handoff, flags, feedback);
  }

  Task withHandoff(Handoff h, String now) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound,
        repos, branch, version, reopened, created, now, h, flags, feedback);
  }

  Task withFlags(Flags f, String now) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound,
        repos, branch, version, reopened, created, now, handoff, f, feedback);
  }

  Task withReopened(int n) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound,
        repos, branch, version, n, created, updated, handoff, flags, feedback);
  }

  /** Group F DONE → ANALYSIS: same code, reopened +1; a new round, so the flags of the previous one are cleared. */
  Task reopen(String now) {
    return new Task(id, type, title, TaskStatus.ANALYSIS, previousStatus, riskLevel, approvalRound,
        repos, branch, version, reopened + 1, created, now, handoff, new Flags(null, flags.openProposals(), flags.syncPaused(),
        false, List.of(), flags.approvedPlan()), null);
  }
}
