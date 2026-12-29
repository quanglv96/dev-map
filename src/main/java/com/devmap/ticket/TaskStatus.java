package com.devmap.ticket;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The 10 states of a ticket (CR-04 §5.1, D-83), replacing PROMPT_ROOM FR-85. Status only moves at controlled points: technical
 * rounds between SA and Dev change the runtime activity, never the status (FR-97). PAUSED and CANCELLED are side states entered from
 * many states through their own actions (group H), never through a plain transition. Old codes in task.md files are read as their
 * new state (FR-85 / CR-04 §12 migration), see {@link #parse(String)}.
 */
public enum TaskStatus {
  NEW, ANALYSIS, WAIT_APPROVAL, READY, IMPLEMENT, VERIFY, WAIT_CONFIRM, DONE, PAUSED, CANCELLED;

  /** D-13 codes and the old "Mở lại" state; "reopened" also raises the reopened counter (TaskRepository). */
  static final Map<String, TaskStatus> LEGACY = Map.of(
      "sa_analysis", ANALYSIS, "reopened", ANALYSIS, "awaiting_approval", WAIT_APPROVAL, "in_dev", IMPLEMENT,
      "sa_verify", VERIFY, "sa_review", VERIFY, "awaiting_push", WAIT_CONFIRM);

  /** States a paused ticket may return to: every state that can be paused. */
  private static final Set<TaskStatus> PAUSABLE = EnumSet.of(NEW, ANALYSIS, WAIT_APPROVAL, READY, IMPLEMENT, VERIFY, WAIT_CONFIRM);

  /** FR-105 / CR-04 §7: every pair outside this table is refused by the server. */
  private static final Map<TaskStatus, Set<TaskStatus>> NEXT = Map.of(
      NEW, EnumSet.of(ANALYSIS, PAUSED, CANCELLED),
      ANALYSIS, EnumSet.of(WAIT_APPROVAL, READY, PAUSED, CANCELLED),
      WAIT_APPROVAL, EnumSet.of(READY, IMPLEMENT, ANALYSIS, PAUSED, CANCELLED),
      READY, EnumSet.of(IMPLEMENT, WAIT_APPROVAL, PAUSED, CANCELLED),
      IMPLEMENT, EnumSet.of(VERIFY, ANALYSIS, WAIT_APPROVAL, PAUSED, CANCELLED),
      VERIFY, EnumSet.of(WAIT_CONFIRM, IMPLEMENT, ANALYSIS, PAUSED, CANCELLED),
      WAIT_CONFIRM, EnumSet.of(DONE, IMPLEMENT, ANALYSIS, VERIFY, PAUSED, CANCELLED),
      DONE, EnumSet.of(ANALYSIS),
      PAUSED, EnumSet.of(NEW, ANALYSIS, WAIT_APPROVAL, READY, IMPLEMENT, VERIFY, WAIT_CONFIRM, CANCELLED),
      CANCELLED, EnumSet.of(ANALYSIS));

  @JsonValue
  public String code() {
    return name().toLowerCase();
  }

  public Set<TaskStatus> next() {
    return NEXT.get(this);
  }

  /** BR-41: the way of a ticket without code: analysis → done (a question), analysis → wait_confirm → done (a document, a scan). */
  private static final Map<TaskStatus, Set<TaskStatus>> ASSIST = Map.of(
      NEW, EnumSet.of(ANALYSIS, PAUSED, CANCELLED),
      ANALYSIS, EnumSet.of(WAIT_CONFIRM, DONE, PAUSED, CANCELLED),
      WAIT_CONFIRM, EnumSet.of(DONE, ANALYSIS, PAUSED, CANCELLED),
      DONE, EnumSet.of(ANALYSIS),
      PAUSED, EnumSet.of(NEW, ANALYSIS, WAIT_CONFIRM, CANCELLED),
      CANCELLED, EnumSet.of(ANALYSIS));

  /** The same for a ticket that has no code (BR-41). */
  public Set<TaskStatus> next(boolean assist) {
    return assist ? ASSIST.getOrDefault(this, Set.of()) : next();
  }

  /** FR-130 (1): the two PMO gates, approve the solution and approve the result (push). */
  public boolean isPmoGate(TaskStatus to) {
    return this == WAIT_APPROVAL && (to == READY || to == IMPLEMENT) || this == WAIT_CONFIRM && to == DONE;
  }

  /** "Không chốt" / "Không đồng ý": the PMO's no at a gate, always with feedback (FR-106, FR-124). */
  public boolean isRejection(TaskStatus to) {
    return this == WAIT_APPROVAL && to == ANALYSIS || this == WAIT_CONFIRM && (to == ANALYSIS || to == IMPLEMENT);
  }

  /**
   * Group D: a change that touches AC, business rule or scope sends the ticket back to analysis; DevMap or the PMO only. From
   * WAIT_CONFIRM only DevMap moves it this way (SA changed AC while verifying); the PMO's own no there is a rejection with feedback.
   */
  public boolean isReanalysis(TaskStatus to) {
    return to == ANALYSIS && (this == IMPLEMENT || this == VERIFY || this == WAIT_CONFIRM);
  }

  /** The ticket is blocked until the PMO decides at a gate. */
  public boolean waitsForPmo() {
    return this == WAIT_APPROVAL || this == WAIT_CONFIRM;
  }

  /** Done or Cancelled: no more work, the session context is cleared (FR-45). */
  public boolean isClosed() {
    return this == DONE || this == CANCELLED;
  }

  public boolean isPausable() {
    return PAUSABLE.contains(this);
  }

  public boolean isRunning() {
    return this == ANALYSIS || this == IMPLEMENT || this == VERIFY;
  }

  /** The PMO approved the plan at least once in this round: Dev may change code (FR-73). */
  public boolean isApproved() {
    return this == READY || this == IMPLEMENT || this == VERIFY || this == WAIT_CONFIRM;
  }

  /** FR-99: the 6 states the PMO sees; the inner steps only show in the activity line and the progress bar (FR-101). */
  public String display() {
    return switch (this) {
      case NEW, ANALYSIS, READY, IMPLEMENT, VERIFY -> "ai_working";
      default -> code();
    };
  }

  @JsonCreator
  public static TaskStatus parse(String code) {
    for (TaskStatus s : values()) {
      if (s.code().equals(code)) {
        return s;
      }
    }
    TaskStatus old = LEGACY.get(code);
    if (old != null) {
      return old;
    }
    throw new IllegalArgumentException("Trạng thái không hợp lệ: " + code);
  }
}
