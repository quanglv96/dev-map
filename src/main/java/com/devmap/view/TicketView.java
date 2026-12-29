package com.devmap.view;

import com.devmap.ticket.RiskLevel;
import java.util.List;
import java.util.Map;

/**
 * BR-01: the one summary of a ticket every channel shows (web, Telegram, tray, CLI). None of them derives a state of its own.
 *
 * @param revision grows with every change (never with the wording of the activity line alone), also across restarts
 * @param activity who works right now; null when no session runs
 * @param waitingOn what the ticket stands on: ai | pmo | env | queue | quota | none
 * @param waitingUntil "yyyy-MM-dd HH:mm" when DevMap goes on by itself, null when unknown
 * @param pmoItems what the PMO has to do, most important first
 * @param allowedActions codes of the buttons that work now
 * @param blockers why it stands still and what helps, in plain words
 * @param gateResult pass | fail | unchecked | not_run, for the code on disk now
 * @param nextSteps status codes still ahead
 * @param docs document → version, so a decision can say which text the PMO read
 * @param readOnly set when another machine holds the project: this one only shows
 */
public record TicketView(String ticketId, String title, String type, long revision, String updatedAt, String status, RiskLevel level,
    Activity activity, String waitingOn, String waitingReason, String waitingUntil, List<PmoItem> pmoItems, List<String> allowedActions,
    List<Blocker> blockers, String gateResult, List<String> nextSteps, Integer queuePosition, Map<String, Integer> docs, Holder readOnly) {

  public record Activity(String role, String text, String since) {
  }

  /**
   * One thing the PMO has to do. key: changes when the thing itself changes, so an old button can be told from a new one; kind: one of
   * {@link #KINDS}; subject: question id, proposal id, flag, step or ticket the actions are about; since: "yyyy-MM-dd HH:mm".
   */
  public record PmoItem(String key, String kind, String title, String detail, String subject, String since) {
  }

  /** Order of importance (BR-16): decisions, questions, environment, agent errors, the rest. */
  public static final List<String> KINDS = List.of("approve", "scope", "confirm", "question", "env", "agent_error", "base_conflict",
      "sync_conflict",
      "overlap", "proposal", "needs_pmo", "dependency", "sync_paused", "stalled", "jira", "start_dev", "start");

  public record Blocker(String text, String fix) {
  }

  /** The machine that holds the project's write lock and when the data here was last updated from it. */
  public record Holder(String machine, String at) {
  }

  /** Something waits for the PMO; a ticket that merely has not been started is no reminder. */
  public boolean needsPmo() {
    return pmoItems.stream().anyMatch(i -> !i.kind().equals("start"));
  }

  TicketView withRevision(long r) {
    return new TicketView(ticketId, title, type, r, updatedAt, status, level, activity, waitingOn, waitingReason, waitingUntil, pmoItems,
        allowedActions, blockers, gateResult, nextSteps, queuePosition, docs, readOnly);
  }

  /** What makes a new revision: everything but the revision itself, the time and the wording of the activity line. */
  TicketView substance() {
    return new TicketView(ticketId, title, type, 0, null, status, level, activity == null ? null
        : new Activity(activity.role(), null, activity.since()), waitingOn, waitingReason, waitingUntil, pmoItems, allowedActions, blockers,
        gateResult, nextSteps, queuePosition, docs, readOnly);
  }
}
