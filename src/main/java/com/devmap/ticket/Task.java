package com.devmap.ticket;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
    int selfFixAttempts,
    Map<String, String> pushState,
    Map<String, String> checks,
    List<String> repos,
    String branch,
    int version,
    int reopened,
    String created,
    String updated,
    Handoff handoff,
    Flags flags,
    Feedback feedback,
    String externalRef) {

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
   * FR-88 / FR-108: what needs attention. needsPmo: why the ticket waits for the PMO while keeping its status (null = not waiting);
   * openProposals: proposals still OPEN or NEEDS_PMO; syncPaused: automatic sync between agents is off (FR-83); midChange: AC/scope
   * changed while implementing; fileOverlap: open tickets touching the same files, this one waits for the PMO's choice;
   * approvedPlan: plan.md version of the last PMO approval (FR-87); agentError, envUnavailable, baseConflict, syncConflict: blocking
   * flags with reason and time; dependsOn: tickets that must be Done first (cleared by itself); skippedSteps: quality-gate steps the
   * PMO chose to skip while the test environment was down (AC-58).
   */
  public record Flags(String needsPmo, int openProposals, boolean syncPaused, boolean midChange, List<String> fileOverlap,
      Integer approvedPlan, Block agentError, Block envUnavailable, List<String> dependsOn, Block baseConflict, Block syncConflict,
      List<String> skippedSteps) {

    public static final Flags NONE = new Flags(null, 0, false, false, List.of(), null, null, null, List.of(), null, null, List.of());

    public Flags {
      fileOverlap = fileOverlap == null ? List.of() : List.copyOf(fileOverlap);
      dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
      skippedSteps = skippedSteps == null ? List.of() : List.copyOf(skippedSteps);
    }

    /** An entry of skippedSteps is the step's name, or "name: reason" when the PMO typed one (Telegram). */
    public static boolean skips(List<String> skipped, String step) {
      return skipped.stream().anyMatch(s -> s.equals(step) || s.startsWith(step + ":"));
    }

    /** FR-100: the blocking flags that need the PMO now ("Cần bạn xử lý"); depends_on only informs, it clears by itself. */
    public List<String> blocking() {
      List<String> out = new java.util.ArrayList<>();
      if (needsPmo != null) {
        out.add("needs_pmo");
      }
      if (agentError != null) {
        out.add("agent_error");
      }
      if (envUnavailable != null) {
        out.add("env_unavailable");
      }
      if (!fileOverlap.isEmpty()) {
        out.add("file_overlap");
      }
      if (baseConflict != null) {
        out.add("base_conflict");
      }
      if (syncConflict != null) {
        out.add("sync_conflict");
      }
      return out;
    }

    /**
     * BR-11: what a closed ticket keeps: no blocking flag, no open proposal. depends_on and skipped_steps stay for a restore. A sync
     * pause DevMap set itself (hourly cap) goes with the flag that explained it, or a reopened ticket would stand still unexplained.
     */
    public Flags settled() {
      boolean paused = syncPaused && (needsPmo == null || !needsPmo.startsWith("Vượt trần"));
      return new Flags(null, 0, paused, midChange, List.of(), approvedPlan, null, null, dependsOn, null, null, skippedSteps);
    }

    public Flags withNeedsPmo(String v) {
      return new Flags(v, openProposals, syncPaused, midChange, fileOverlap, approvedPlan, agentError, envUnavailable,
          dependsOn, baseConflict, syncConflict, skippedSteps);
    }

    public Flags withOpenProposals(int v) {
      return new Flags(needsPmo, v, syncPaused, midChange, fileOverlap, approvedPlan, agentError, envUnavailable,
          dependsOn, baseConflict, syncConflict, skippedSteps);
    }

    public Flags withSyncPaused(boolean v) {
      return new Flags(needsPmo, openProposals, v, midChange, fileOverlap, approvedPlan, agentError, envUnavailable,
          dependsOn, baseConflict, syncConflict, skippedSteps);
    }

    public Flags withMidChange(boolean v) {
      return new Flags(needsPmo, openProposals, syncPaused, v, fileOverlap, approvedPlan, agentError, envUnavailable,
          dependsOn, baseConflict, syncConflict, skippedSteps);
    }

    public Flags withFileOverlap(List<String> v) {
      return new Flags(needsPmo, openProposals, syncPaused, midChange, v, approvedPlan, agentError, envUnavailable,
          dependsOn, baseConflict, syncConflict, skippedSteps);
    }

    public Flags withApprovedPlan(Integer v) {
      return new Flags(needsPmo, openProposals, syncPaused, midChange, fileOverlap, v, agentError, envUnavailable,
          dependsOn, baseConflict, syncConflict, skippedSteps);
    }

    public Flags withAgentError(Block v) {
      return new Flags(needsPmo, openProposals, syncPaused, midChange, fileOverlap, approvedPlan, v, envUnavailable,
          dependsOn, baseConflict, syncConflict, skippedSteps);
    }

    public Flags withEnvUnavailable(Block v) {
      return new Flags(needsPmo, openProposals, syncPaused, midChange, fileOverlap, approvedPlan, agentError, v,
          dependsOn, baseConflict, syncConflict, skippedSteps);
    }

    public Flags withDependsOn(List<String> v) {
      return new Flags(needsPmo, openProposals, syncPaused, midChange, fileOverlap, approvedPlan, agentError,
          envUnavailable, v, baseConflict, syncConflict, skippedSteps);
    }

    public Flags withBaseConflict(Block v) {
      return new Flags(needsPmo, openProposals, syncPaused, midChange, fileOverlap, approvedPlan, agentError,
          envUnavailable, dependsOn, v, syncConflict, skippedSteps);
    }

    public Flags withSyncConflict(Block v) {
      return new Flags(needsPmo, openProposals, syncPaused, midChange, fileOverlap, approvedPlan, agentError,
          envUnavailable, dependsOn, baseConflict, v, skippedSteps);
    }

    public Flags withSkippedSteps(List<String> v) {
      return new Flags(needsPmo, openProposals, syncPaused, midChange, fileOverlap, approvedPlan, agentError,
          envUnavailable, dependsOn, baseConflict, syncConflict, v);
    }
  }

  /** FR-108: a blocking flag: why, and since when. */
  public record Block(String reason, String since) {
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
    pushState = pushState == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(pushState));
    checks = checks == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(checks));
  }

  /**
   * Section 9: self-check records of the ticket, e.g. test_first_required, test_first (evidence file), trace_approved (trace.md
   * version), mutation (score), lesson_needed (why a lesson is owed), lesson (the line written). null value removes the key.
   */
  Task withCheck(String key, String value) {
    Map<String, String> m = new LinkedHashMap<>(checks);
    if (value == null) {
      m.remove(key);
    } else {
      m.put(key, value);
    }
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound, selfFixAttempts, pushState, m, repos, branch,
        version, reopened, created, updated, handoff, flags, feedback, externalRef);
  }

  /** FR-100: the ticket shows in "Cần bạn": a gate waits for the PMO or a blocking flag is up. */
  public boolean needsYou() {
    return !status.isClosed() && (status.waitsForPmo() || !flags.blocking().isEmpty());
  }

  private static final int DORMANT_DAYS = 10;
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

  /** D-112: closed and not reopened for 10 days: shown by title only and left out of the repeated file reads. Never an open ticket. */
  public boolean dormant() {
    return status.isClosed() && !needsYou() && updated != null
        && updated.compareTo(LocalDateTime.now().minusDays(DORMANT_DAYS).format(TIME)) < 0;
  }

  /** FR-107: one more failed self-check in IMPLEMENT (0 resets it). */
  Task withSelfFix(int n) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound, n, pushState, checks, repos, branch,
        version, reopened,
        created, updated, handoff, flags, feedback, externalRef);
  }

  /** Group G: repo → PUSHED | FAILED of the current push round. */
  Task withPushState(Map<String, String> m) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound, selfFixAttempts, m, checks, repos, branch, version,
        reopened, created, updated, handoff, flags, feedback, externalRef);
  }

  /** A new ticket (FR-05): SA proposes the risk level while analysing, STANDARD until then. */
  static Task fresh(String id, String type, String title, List<String> repos, String branch, String now) {
    return new Task(id, type, title, TaskStatus.NEW, null, RiskLevel.STANDARD, 0, 0, Map.of(), Map.of(),
        repos, branch, 0, 0, now, now, null, null, null, null);
  }

  /** PROMPT_JIRA FR-176: the key of the ticket's top issue on Jira once pushed (null = not on Jira). */
  Task withExternalRef(String key, String now) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound, selfFixAttempts, pushState, checks,
        repos, branch, version, reopened, created, now, handoff, flags, feedback, key);
  }

  /** Any status change: the feedback of the previous gate decision no longer applies once the ticket moves on. */
  Task withStatus(TaskStatus s, String now) {
    return new Task(id, type, title, s, previousStatus, riskLevel, approvalRound, selfFixAttempts, pushState, checks,
        repos, branch, version, reopened, created, now, handoff, flags, null, externalRef);
  }

  Task withPrevious(TaskStatus p) {
    return new Task(id, type, title, status, p, riskLevel, approvalRound, selfFixAttempts, pushState, checks,
        repos, branch, version, reopened, created, updated, handoff, flags, feedback, externalRef);
  }

  Task withRisk(RiskLevel r, String now) {
    return new Task(id, type, title, status, previousStatus, r, approvalRound, selfFixAttempts, pushState, checks,
        repos, branch, version, reopened, created, now, handoff, flags, feedback, externalRef);
  }

  Task withApprovalRound(int n) {
    return new Task(id, type, title, status, previousStatus, riskLevel, n, selfFixAttempts, pushState, checks,
        repos, branch, version, reopened, created, updated, handoff, flags, feedback, externalRef);
  }

  Task withFeedback(Feedback f) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound, selfFixAttempts, pushState, checks,
        repos, branch, version, reopened, created, updated, handoff, flags, f, externalRef);
  }

  Task withVersion(int v, String now) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound, selfFixAttempts, pushState, checks,
        repos, branch, v, reopened, created, now, handoff, flags, feedback, externalRef);
  }

  Task withTitle(String t, String now) {
    return new Task(id, type, t, status, previousStatus, riskLevel, approvalRound, selfFixAttempts, pushState, checks,
        repos, branch, version, reopened, created, now, handoff, flags, feedback, externalRef);
  }

  Task withBranch(String b, String now) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound, selfFixAttempts, pushState, checks,
        repos, b, version, reopened, created, now, handoff, flags, feedback, externalRef);
  }

  Task withRepos(List<String> r, String now) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound, selfFixAttempts, pushState, checks,
        r, branch, version, reopened, created, now, handoff, flags, feedback, externalRef);
  }

  Task withHandoff(Handoff h, String now) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound, selfFixAttempts, pushState, checks,
        repos, branch, version, reopened, created, now, h, flags, feedback, externalRef);
  }

  Task withFlags(Flags f, String now) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound, selfFixAttempts, pushState, checks,
        repos, branch, version, reopened, created, now, handoff, f, feedback, externalRef);
  }

  Task withReopened(int n) {
    return new Task(id, type, title, status, previousStatus, riskLevel, approvalRound, selfFixAttempts, pushState, checks,
        repos, branch, version, n, created, updated, handoff, flags, feedback, externalRef);
  }

  /** SD-09: checks key: "project/BUG-n" of the DevMap bug this ticket is stuck on; " fixed" follows once this DevMap has the fix. */
  public static final String DEVMAP_BUG = "devmap_bug";
  /** SD-05: checks key of a DevMap ticket: "fingerprint time" of the code the whole check passed on. */
  public static final String FULL_CHECK = "self_full_check";
  /** SD-29: checks key of a DevMap ticket: the cost in USD the PMO let it go to. */
  public static final String COST_LIMIT = "self_cost_limit";
  /** SD-18: checks key of a DevMap ticket: the agent prompts its pushed code changed. */
  public static final String PROMPTS = "self_prompts";

  /** SYNC-35: checks key: why the PMO skipped the gate; kept past DONE and a reopen, gone once a real gate passes. */
  public static final String GATE_UNCHECKED = "gate_unchecked";
  /**
   * BR-41: checks key: "assist" for work that needs no code, absent = "code". In checks, not a field of its own: a DevMap from before it
   * refuses a task.md with a field it does not know.
   */
  public static final String FLOW = "flow";
  /** Checks key: which assist work it is ({@link Level} ASK, DOC or SCAN). */
  public static final String WORK = "work";
  /** BR-36: checks key: one sentence why the ticket has its level, from SA or from the diff. */
  public static final String LEVEL_REASON = "level_reason";
  /** BR-38: checks key: the level the diff asked for, once the PMO was told; the PMO may go below it and is not stopped again. */
  public static final String LEVEL_TOLD = "level_told";
  /** BR-38: checks key: set while the raise waits for the PMO's approval. */
  public static final String LEVEL_RAISED = "level_raised";

  /** BR-41: a question, a document or a scan: no branch, repo, gate or push. */
  public boolean assist() {
    return "assist".equals(checks.get(FLOW));
  }

  /** BR-25: checks key: version of brief.md / analysis.md the PMO approved last; the next approval shows only what changed since. */
  public static final String APPROVED_BRIEF = "approved_brief";

  /** SD-14, checks key: new BRD codes this ticket was given when the PMO approved its brief; they are its own in later rounds too. */
  public static final String BRD_CODES = "brd_codes";

  /** Group F DONE → ANALYSIS: same code, reopened +1; a new round, so the flags of the previous one are cleared. */
  Task reopen(String now) {
    Flags fresh = Flags.NONE.withSyncPaused(flags.syncPaused()).withApprovedPlan(flags.approvedPlan());
    Map<String, String> kept = new LinkedHashMap<>(checks);
    kept.keySet().retainAll(java.util.Set.of(GATE_UNCHECKED, APPROVED_BRIEF, BRD_CODES, FLOW, WORK, LEVEL_REASON));
    return new Task(id, type, title, TaskStatus.ANALYSIS, previousStatus, riskLevel, approvalRound, 0, Map.of(), kept,
        repos, branch, version, reopened + 1, created, now, handoff, fresh, null, externalRef);
  }
}
