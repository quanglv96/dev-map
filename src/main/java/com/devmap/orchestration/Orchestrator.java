package com.devmap.orchestration;

import com.devmap.agent.AgentService;
import com.devmap.agent.AgentService.QuotaReset;
import com.devmap.agent.AgentService.SessionEnded;
import com.devmap.agent.ChatMessage.Card;
import com.devmap.config.Project;
import com.devmap.config.ProjectService;
import com.devmap.config.RepoConfig;
import com.devmap.config.RoomConfig;
import com.devmap.orchestration.TriggerRules.Kind;
import com.devmap.proposal.Proposal;
import com.devmap.proposal.ProposalService;
import com.devmap.ticket.Brief;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskChanged;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import com.devmap.ticket.TicketGitService;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Automatic sync between agents (FR-77 → FR-84, FR-90 → FR-96). Agents never talk to each other: a proposal or a document change
 * becomes a durable event of the ticket, the trigger table names who reacts, and the reacting session gets only the change. Per
 * ticket everything runs in one lane (finished sessions first, then the next event), so two sessions never edit a document at the
 * same time; tickets run side by side within the agent limit. After every SA session that changed plan.md / analysis.md while
 * implementing, the hard rule classifies the impact: technical goes on, AC / business rule / scope stops Dev and goes to the PMO.
 */
@Service
public class Orchestrator {

  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
  private static final Set<String> DEV_TYPES = Set.of("BUG_FOUND", "SOLUTION_CHANGE", "SCOPE_CHANGE");
  private static final int SUMMARY_LINES = 10;
  private static final String START = "start_";
  private static final String START_REPOS = "start_repos";

  private final TaskService tasks;
  private final ProposalService proposals;
  private final AgentService agents;
  private final TicketGitService dev;
  private final ProjectService projects;
  private final EventRepository events;
  private final Executor lane;
  private final Set<String> draining = ConcurrentHashMap.newKeySet();
  private final Set<String> again = ConcurrentHashMap.newKeySet();
  private final Map<String, Queue<SessionEnded>> finished = new ConcurrentHashMap<>();
  /** Tickets whose Dev session made way for SA (INV-3). */
  private final Set<String> interrupted = ConcurrentHashMap.newKeySet();

  @Autowired
  public Orchestrator(TaskService tasks, ProposalService proposals, AgentService agents, TicketGitService dev, ProjectService projects,
      EventRepository events) {
    this(tasks, proposals, agents, dev, projects, events, Executors.newCachedThreadPool(r -> {
      Thread t = new Thread(r, "devmap-sync");
      t.setDaemon(true);
      return t;
    }));
  }

  /** lane: where each ticket's lane runs (tests pass Runnable::run to run everything in the caller's thread). */
  public Orchestrator(TaskService tasks, ProposalService proposals, AgentService agents, TicketGitService dev, ProjectService projects,
      EventRepository events, Executor lane) {
    this.tasks = tasks;
    this.proposals = proposals;
    this.agents = agents;
    this.dev = dev;
    this.projects = projects;
    this.events = events;
    this.lane = lane;
  }

  // ---------------------------------------------------------------- queue

  /** FR-82: stores the event first (durable), then runs the ticket's lane. */
  public SyncEvent enqueue(String project, String id, Kind kind, Map<String, String> payload, String origin, int round) {
    Map<String, String> clean = new LinkedHashMap<>();
    payload.forEach((k, v) -> {
      if (v != null) {
        clean.put(k, v);
      }
    });
    SyncEvent e = new SyncEvent(UUID.randomUUID().toString().substring(0, 8), kind, "PENDING", now(), null, null, clean, origin, round,
        null);
    events.append(tasks.folder(project, id), e);
    boolean paused = tasks.detail(project, id).task().flags().syncPaused();
    tasks.note(project, id, Actor.DEVMAP, "Sự kiện " + kind + " (" + e.id() + ") → " + kind.role
        + (paused ? ", đồng bộ đang tạm dừng: ghi lại, chạy khi PMO bật lại" : ""));
    kick(project, id);
    return e;
  }

  public List<SyncEvent> list(String project, String id) {
    return events.read(tasks.folder(project, id));
  }

  /** Runs the ticket's lane unless it already runs; then it loops once more. */
  public void kick(String project, String id) {
    String key = project + "/" + id;
    again.add(key);
    if (held || draining.contains(key)) {
      return;
    }
    lane.execute(() -> drain(project, id));
  }

  private volatile boolean held;

  /** SD-23: on = events wait in events.json; off = the lanes that were asked for meanwhile run. */
  public void hold(boolean on) {
    held = on;
    if (!on) {
      List.copyOf(again).forEach(k -> kick(k.substring(0, k.indexOf('/')), k.substring(k.indexOf('/') + 1)));
    }
  }

  private void drain(String project, String id) {
    String key = project + "/" + id;
    if (!draining.add(key)) {
      return;
    }
    try {
      boolean moved = false;
      while (!held && again.remove(key)) {
        moved |= finished.containsKey(key);
        step(project, id, key);
      }
      if (moved) {
        tasks.changed(project, id); // the lane has decided what follows the session: show it
      }
    } catch (RuntimeException e) {
      safeNote(project, id, "Lỗi hàng đợi đồng bộ: " + e.getMessage());
    } finally {
      draining.remove(key);
    }
    if (again.contains(key)) {
      kick(project, id); // something arrived between the last loop and the release
    }
  }

  private void step(String project, String id, String key) {
    while (true) {
      SessionEnded done = finished.getOrDefault(key, new ConcurrentLinkedQueue<>()).poll();
      if (done != null) {
        ended(done);
        continue;
      }
      Task t;
      try {
        t = tasks.detail(project, id).task();
      } catch (NoSuchElementException | IllegalStateException e) {
        return;
      }
      List<SyncEvent> all = events.read(tasks.folder(project, id));
      if (all.stream().anyMatch(e -> e.status().equals("RUNNING"))) {
        return; // its SessionEnded continues the lane
      }
      SyncEvent next = all.stream().filter(e -> e.status().equals("PENDING")).findFirst().orElse(null);
      if (next == null) {
        if (interrupted.remove(key) && t.status() == TaskStatus.IMPLEMENT && t.flags().blocking().isEmpty()
            && !agents.busy(project, id) && tasks.questions(project, id).isEmpty()) {
          agents.continueWork(project, id); // Dev made way for SA and nothing else started it again
        }
        return;
      }
      if (t.status().isClosed()) {
        mark(project, id, next, "SKIPPED", "ticket đã " + t.status().code());
        continue;
      }
      if (t.flags().syncPaused() || t.status() == TaskStatus.PAUSED) {
        return; // FR-83 / group H: recorded, runs when the PMO turns sync back on or resumes the ticket
      }
      if (!next.kind().when.contains(t.status())) {
        mark(project, id, next, "SKIPPED", "ticket ở " + t.status().code() + ", luật " + next.kind() + " chỉ chạy ở "
            + next.kind().when.stream().map(TaskStatus::code).toList());
        continue;
      }
      if (agents.busy(project, id)) { // INV-3: one session writes at a time; its SessionEnded continues the lane
        if (next.kind().role.equals("SA") && "PMO".equals(next.get("source")) && !agents.busy(project, id, "SA")) {
          interrupted.add(key);
          agents.askDevToStop(project, id, "PMO đổi yêu cầu, SA cập nhật tài liệu trước");
        }
        return;
      }
      if (agents.waitingQuota(project, id)) {
        return; // out of tokens: QuotaReset, or the end of a session the PMO starts, continues the lane
      }
      RoomConfig room = room(project);
      long lastHour = all.stream().filter(e -> e.started() != null && LocalDateTime.parse(e.started(), TIME)
          .isAfter(LocalDateTime.now().minusHours(1))).count();
      if (lastHour >= room.maxAutoSessionsPerHour()) {
        String why = "Vượt trần " + room.maxAutoSessionsPerHour() + " phiên tự kích hoạt mỗi giờ";
        tasks.flags(project, id, f -> f.withSyncPaused(true).withNeedsPmo(why), Actor.DEVMAP, why + ": tạm dừng đồng bộ (FR-81)");
        agents.card(project, id, Card.notice("important", why + ". Đồng bộ tự động tạm dừng; bật lại khi đã xem xét."));
        return;
      }
      SyncEvent running = mark(project, id, next, "RUNNING", null);
      if (next.kind().role.equals("DEV")) {
        interrupted.remove(key);
      }
      try {
        agents.trigger(project, id, next.kind().role, trigger(project, id, running));
      } catch (RuntimeException e) {
        mark(project, id, running, "FAILED", e.getMessage());
      }
    }
  }

  /** BR-11: a ticket that closes drops its waiting events at once, so none of them runs if the PMO opens it again. */
  @EventListener
  public void onTaskChanged(TaskChanged e) {
    if (e.taskId() == null) {
      return;
    }
    try {
      TaskStatus st = tasks.detail(e.project(), e.taskId()).task().status();
      if (st.isClosed()) {
        interrupted.remove(e.project() + "/" + e.taskId());
        events.read(tasks.folder(e.project(), e.taskId())).stream().filter(x -> x.status().equals("PENDING"))
            .forEach(x -> mark(e.project(), e.taskId(), x, "SKIPPED", "ticket đã " + st.code()));
      }
    } catch (NoSuchElementException | IllegalStateException ex) {
      // ticket or project gone
    }
  }

  private SyncEvent mark(String project, String id, SyncEvent e, String status, String note) {
    String at = now();
    return events.update(tasks.folder(project, id), e.id(), x -> x.with(status, status.equals("RUNNING") ? at : x.started(),
        status.equals("RUNNING") ? null : at, note == null ? x.note() : note));
  }

  private AgentService.Trigger trigger(String project, String id, SyncEvent e) {
    Proposal p = e.get("proposal") == null ? null : proposals.get(project, id, e.get("proposal"));
    String change = switch (e.kind().context) {
      case PROPOSAL -> render(p);
      case DOC_DIFF -> docDiff(project, id, e);
      case TEXT -> e.get("text");
    };
    return new AgentService.Trigger(e.id(), e.kind().name(), e.kind().label, change, p == null ? List.of() : p.refs(),
        p == null ? null : p.location(), e.kind().task);
  }

  private static String render(Proposal p) {
    if (p == null) {
      return "(không có đề xuất)";
    }
    StringBuilder sb = new StringBuilder("Đề xuất `").append(p.id()).append("` (mạch `").append(p.origin()).append("`, vòng ")
        .append(p.round()).append(")\n- Tác giả: ").append(p.author()).append("\n- Loại: ").append(p.type()).append("\n- Ảnh hưởng: ")
        .append(p.affects()).append("\n- Trạng thái: ").append(p.status()).append("\n- Tóm tắt: ").append(p.summary()).append('\n');
    if (p.location() != null) {
      sb.append("- Vị trí: ").append(p.location().repo()).append(':').append(p.location().file()).append(' ')
          .append(p.location().signature() == null ? "" : p.location().signature()).append('\n');
    }
    if (p.proposal() != null && !p.proposal().isBlank()) {
      sb.append("- Đề xuất: ").append(p.proposal()).append('\n');
    }
    if (p.note() != null) {
      sb.append("- Phản hồi: ").append(p.note()).append('\n');
    }
    if (!p.refs().isEmpty()) {
      sb.append("- Refs: ").append(p.refs()).append('\n');
    }
    return sb.toString();
  }

  private String docDiff(String project, String id, SyncEvent e) {
    String doc = e.get("doc");
    int from = Integer.parseInt(e.payload().getOrDefault("from", "0"));
    int to = Integer.parseInt(e.payload().getOrDefault("to", "0"));
    StringBuilder sb = new StringBuilder();
    if (e.get("text") != null) {
      sb.append(e.get("text")).append("\n\n");
    }
    if (doc == null || to == 0) {
      return sb.toString();
    }
    sb.append("Diff ").append(doc).append(" v").append(from).append(" → v").append(to).append(":\n\n```diff\n")
        .append(from == 0 ? tasks.version(project, id, doc, to) : tasks.diff(project, id, doc, from, to)).append("\n```\n");
    if (e.kind() == Kind.REAPPROVED) {
      String plan = tasks.version(project, id, doc, to);
      int at = plan.indexOf("Ảnh hưởng tới code đang làm");
      if (at >= 0) {
        sb.append("\n").append(plan, Math.max(0, plan.lastIndexOf('\n', at)), Math.min(plan.length(), at + 3000)).append('\n');
      }
    }
    return sb.toString();
  }

  // ---------------------------------------------------------------- session ends

  @EventListener
  public void onSessionEnded(SessionEnded e) {
    finished.computeIfAbsent(e.project() + "/" + e.taskId(), k -> new ConcurrentLinkedQueue<>()).add(e);
    kick(e.project(), e.taskId());
  }

  /** The account has tokens again: the event that ran out of them (and what queued up behind it) runs. */
  @EventListener
  public void onQuotaReset(QuotaReset e) {
    kick(e.project(), e.taskId());
  }

  /**
   * Out of tokens: the event is pending again instead of failed. It keeps the document versions and repos its first session started
   * from, so what that session already changed is still classified by the hard rule when the rerun ends.
   */
  private void requeue(SessionEnded e, SyncEvent ev) {
    Map<String, String> payload = new LinkedHashMap<>(ev.payload());
    e.startVersions().forEach((doc, v) -> payload.putIfAbsent(START + doc, String.valueOf(v)));
    payload.putIfAbsent(START_REPOS, String.join(",", e.startRepos()));
    events.update(tasks.folder(e.project(), e.taskId()), ev.id(), x -> new SyncEvent(x.id(), x.kind(), "PENDING", x.created(), null,
        null, payload, x.origin(), x.round(), "hết token ở phiên #" + e.messageId() + ", chờ hạn mức làm mới"));
  }

  private static SessionEnded fromFirstStart(SessionEnded e, SyncEvent ev) {
    if (ev == null || ev.get(START_REPOS) == null) {
      return e;
    }
    Map<String, Integer> versions = new LinkedHashMap<>(e.startVersions());
    versions.replaceAll((doc, v) -> Integer.valueOf(ev.payload().getOrDefault(START + doc, String.valueOf(v))));
    List<String> repos = ev.get(START_REPOS).isEmpty() ? List.of() : List.of(ev.get(START_REPOS).split(","));
    return new SessionEnded(e.project(), e.taskId(), e.role(), e.mode(), e.trigger(), e.messageId(), e.ok(), e.waiting(),
        e.startStatus(), versions, repos);
  }

  private void ended(SessionEnded e) {
    String project = e.project();
    String id = e.taskId();
    SyncEvent ev = e.trigger() == null ? null : events.read(tasks.folder(project, id)).stream()
        .filter(x -> x.id().equals(e.trigger())).findFirst().orElse(null);
    if (ev != null && e.waiting()) {
      requeue(e, ev);
      return;
    }
    try {
      if (e.role().equals("SA") && !tasks.detail(project, id).task().status().isClosed()) {
        afterSa(fromFirstStart(e, ev), ev);
      }
      if (ev != null) {
        summary(project, id, ev, e.ok());
      }
    } catch (RuntimeException ex) {
      safeNote(project, id, "Lỗi xử lý sau phiên #" + e.messageId() + ": " + ex.getMessage());
    } finally {
      if (ev != null) {
        mark(project, id, ev, e.ok() ? "DONE" : "FAILED", "phiên #" + e.messageId());
      }
    }
  }

  /** FR-79 / FR-80: what an SA session changed, classified by the hard rule, and who has to react. */
  private void afterSa(SessionEnded e, SyncEvent ev) {
    String project = e.project();
    String id = e.taskId();
    Task t = tasks.detail(project, id).task();
    if (ev != null && ev.kind() == Kind.REANALYZE) {
      afterReanalyze(e, ev, t);
      return;
    }
    Map<String, int[]> changed = changedDocs(project, id, e.startVersions());
    boolean verifying = e.mode().equals("VERIFY");
    boolean implementing = e.startStatus() == TaskStatus.IMPLEMENT || e.startStatus() == TaskStatus.VERIFY;
    Proposal p = ev == null || ev.get("proposal") == null ? null : proposals.get(project, id, ev.get("proposal"));
    if (!implementing || changed.isEmpty() && t.repos().equals(e.startRepos())) {
      if (verifying && t.status() == TaskStatus.IMPLEMENT) {
        enqueue(project, id, Kind.VERIFY_FAILED, Map.of("text", verifyList(project, id), "source", "SA"), null, 0);
      } else if (p != null && implementing && p.author().equals("DEV") && t.status() == TaskStatus.IMPLEMENT) {
        enqueue(project, id, Kind.PROPOSAL_RESOLVED, Map.of("proposal", p.id(), "source", "SA"), p.origin(), p.round());
      }
      return;
    }
    String req = tasks.requirement(project, id);
    ImpactRules.Verdict hard = ImpactRules.classify(Brief.withoutTests(old(project, id, req, e)), Brief.withoutTests(doc(project, id, req)),
        old(project, id, "plan.md", e), doc(project, id, "plan.md"), repoNames(project), e.startRepos(), t.repos());
    String agent = p == null ? "TECHNICAL_ONLY" : p.agentAffects();
    String affects = Proposal.heavier(hard.affects(), agent);
    String source = ev == null ? (verifying ? "SA" : "PMO") : ev.payload().getOrDefault("source", "SA");
    String given = ev != null && ev.get("case") != null ? ev.get("case") : affects.equals("TECHNICAL_ONLY") ? "A1" : "A2";
    String kase = given.startsWith("B") && !affects.equals("TECHNICAL_ONLY") ? "B1→A2" : given;
    String versions = versions(changed);
    tasks.note(project, id, Actor.DEVMAP, "Thay đổi giữa chừng · nguồn " + source + " · case " + kase + " · " + versions
        + " · " + affects + (hard.technical() ? "" : " (luật cứng: " + hard.reason() + ")"));
    String why = reason(source, p);
    if (affects.equals("TECHNICAL_ONLY")) {
      if (p != null && p.status().equals("OPEN")) {
        proposals.resolve(project, id, p.id(), "APPLIED", affects, null, null, null, Actor.DEVMAP);
      }
      changed.forEach((doc, v) -> agents.card(project, id, Card.doc("SA đã " + (kase.equals("A1") && source.equals("PMO") ? "bổ sung "
          : "cập nhật ") + doc + " (v" + v[1] + ") theo " + why + (t.status() == TaskStatus.IMPLEMENT && !verifying
              ? ", Dev tiếp tục" : ""), doc, v[0], v[1])));
      if (t.status() == TaskStatus.IMPLEMENT && !verifying) {
        String doc = changed.containsKey("plan.md") ? "plan.md" : changed.keySet().iterator().next();
        int[] v = changed.get(doc);
        enqueue(project, id, Kind.DOC_CHANGED, Map.of("doc", doc, "from", String.valueOf(v[0]), "to", String.valueOf(v[1]), "source",
            "SA"), p == null ? null : p.origin(), p == null ? 0 : p.round() + 1);
      } else if (verifying && t.status() == TaskStatus.IMPLEMENT) {
        enqueue(project, id, Kind.VERIFY_FAILED, Map.of("text", verifyList(project, id), "source", "SA"), null, 0);
      }
      return;
    }
    if (p != null) {
      proposals.resolve(project, id, p.id(), "NEEDS_PMO", affects, null, hard.technical() ? null : "Luật cứng: " + hard.reason(), null,
          Actor.DEVMAP);
    }
    midChange(project, id, source, kase, (hard.technical() ? "SA đánh giá " + affects : hard.reason()) + " (" + why + ")",
        hard.repoAdded(), changed);
  }

  /**
   * FR-91 / FR-94 / FR-96: an AC, business-rule or scope change while implementing. Dev stops safely and its work stays
   * uncommitted on disk; then SA prepares the re-approval (what to keep, fix, drop). With room.skip_reapproval_for_pmo_changes,
   * a PMO change that adds no repo skips the approval and the ticket stays in IMPLEMENT.
   */
  public void midChange(String project, String id, String source, String kase, String reason, boolean repoAdded,
      Map<String, int[]> changed) {
    RoomConfig room = room(project);
    agents.stopDev(project, id, "thay đổi " + kase + ": " + reason, room.safeStopSeconds());
    List<String> wip = dev.wip(project, id, Actor.DEVMAP);
    boolean skip = room.skipReapprovalForPmoChanges() && source.equals("PMO") && !repoAdded;
    Task t = tasks.flags(project, id, f -> f.withMidChange(true).withNeedsPmo(skip ? null : "Thay đổi " + kase + " cần PMO chốt lại: "
        + reason), Actor.DEVMAP, "Dừng Dev an toàn" + (wip.isEmpty() ? "" : ", giữ code chưa commit " + wip) + " · " + reason);
    // WAIT_CONFIRM too: SA changed AC while verifying and still handed the result over; it must not be pushable on the old plan
    if (!skip && (t.status() == TaskStatus.IMPLEMENT || t.status() == TaskStatus.VERIFY || t.status() == TaskStatus.WAIT_CONFIRM)) {
      tasks.transition(project, id, TaskStatus.ANALYSIS.code(), Actor.DEVMAP);
    } else if (skip && t.status() == TaskStatus.VERIFY) {
      tasks.transition(project, id, TaskStatus.IMPLEMENT.code(), Actor.DEVMAP);
    }
    agents.card(project, id, Card.notice(skip ? "warn" : "important", "Thay đổi " + kase + " (" + reason + "). Dev đã dừng"
        + (wip.isEmpty() ? "" : ", code đang làm giữ nguyên chưa commit " + wip) + ". " + (skip
            ? "Cấu hình bỏ chốt lại: SA cập nhật tài liệu rồi Dev làm tiếp, không qua Chờ PMO chốt."
            : "Ticket về Phân tích; SA chuẩn bị bản chốt lại.")));
    StringBuilder text = new StringBuilder("Nguồn: " + source + ", case " + kase + ". " + reason + "\n");
    if (!wip.isEmpty()) {
      text.append("Code đang làm (chưa commit): ").append(wip).append('\n');
    }
    changed.forEach((doc, v) -> text.append("\nDiff ").append(doc).append(" v").append(v[0]).append(" → v").append(v[1])
        .append(":\n```diff\n").append(v[0] == 0 ? "" : tasks.diff(project, id, doc, v[0], v[1])).append("\n```\n"));
    enqueue(project, id, Kind.REANALYZE, Map.of("text", text.toString(), "source", source, "case", kase, "skip", String.valueOf(skip),
        "repo_added", String.valueOf(repoAdded)), null, 0);
  }

  private void afterReanalyze(SessionEnded e, SyncEvent ev, Task t) {
    String project = e.project();
    String id = e.taskId();
    Map<String, int[]> changed = changedDocs(project, id, e.startVersions());
    boolean skip = Boolean.parseBoolean(ev.get("skip"));
    if (skip) {
      ImpactRules.Verdict hard = ImpactRules.classify("", "", old(project, id, "plan.md", e), doc(project, id, "plan.md"),
          repoNames(project), e.startRepos(), t.repos());
      if (!hard.repoAdded()) {
        tasks.flags(project, id, f -> f.withMidChange(false).withNeedsPmo(null), Actor.DEVMAP,
            "Đã áp dụng thay đổi của PMO, không chốt lại (room.skip_reapproval_for_pmo_changes)");
        changed.forEach((doc, v) -> agents.card(project, id, Card.doc("Đã áp dụng thay đổi của PMO, không chốt lại: " + doc + " v" + v[0]
            + " → v" + v[1], doc, v[0], v[1])));
        int[] v = changed.getOrDefault("plan.md", null);
        if (v != null) {
          enqueue(project, id, Kind.REAPPROVED, Map.of("doc", "plan.md", "from", String.valueOf(v[0]), "to", String.valueOf(v[1]),
              "source", "PMO"), null, 0);
        }
        return;
      }
      // a new repo or service still needs the PMO (FR-96)
      tasks.flags(project, id, f -> f.withNeedsPmo("Thay đổi thêm repo/service mới: cần PMO chốt lại"), Actor.DEVMAP, hard.reason()
          + ": vẫn phải chốt lại");
      if (t.status() == TaskStatus.IMPLEMENT) {
        tasks.transition(project, id, TaskStatus.ANALYSIS.code(), Actor.DEVMAP);
      }
      t = tasks.detail(project, id).task();
    }
    if (t.status() == TaskStatus.ANALYSIS && !doc(project, id, "plan.md").isBlank()
        && !doc(project, id, tasks.requirement(project, id)).isBlank()) {
      tasks.transition(project, id, TaskStatus.WAIT_APPROVAL.code(), Actor.DEVMAP); // SA forgot set_status: the PMO still decides
    }
    if (tasks.detail(project, id).task().status() == TaskStatus.WAIT_APPROVAL) {
      int v = tasks.detail(project, id).reapproval() == null ? 0 : tasks.detail(project, id).reapproval();
      changed.forEach((doc, x) -> agents.card(project, id, Card.doc("SA đã cập nhật " + doc + " (v" + x[1] + ") cho bản chốt lại", doc,
          x[0], x[1])));
      agents.card(project, id, Card.notice("important", "Chờ PMO chốt lại · v" + v + ": xem "
          + tasks.requirement(project, id) + " (AC đổi) và plan.md mục "
          + "\"Ảnh hưởng tới code đang làm\" (giữ / sửa / bỏ)."));
    }
  }

  /** Approved again after a mid-change (WAIT_APPROVAL → IMPLEMENT): Dev gets only the plan diff since the previous approval. */
  public Task transition(String project, String id, String to) {
    Task before = tasks.detail(project, id).task();
    int planBefore = docVersion(project, id, "plan.md");
    Task moved = agents.transition(project, id, to);
    if (before.status() == TaskStatus.WAIT_APPROVAL && moved.status() == TaskStatus.IMPLEMENT) {
      Integer from = before.flags().approvedPlan();
      enqueue(project, id, Kind.REAPPROVED, Map.of("doc", "plan.md", "from", String.valueOf(from == null ? 0 : Math.min(from, planBefore)),
          "to", String.valueOf(planBefore), "source", "PMO"), null, 0);
    }
    return moved;
  }

  // ---------------------------------------------------------------- proposals, undo, pause, bug after deploy

  /** BR-08: the room shows what the agent asked. */
  @EventListener
  public void onAsked(TaskService.Asked a) {
    agents.card(a.project(), a.taskId(), Card.notice("important", (a.role().equals("DEV") ? "Dev" : "SA") + " hỏi bạn:\n"
        + String.join("\n", a.questions().stream().map(q -> "- " + q.id() + ": " + q.text()).toList())));
  }

  /** FR-76 card for every proposal; FR-77 Dev's findings go to SA; FR-81 the third round goes to the PMO instead. */
  @EventListener
  public void onProposal(ProposalService.Created c) {
    Proposal p = c.proposal();
    String who = switch (p.author()) {
      case "DEV" -> "Dev";
      case "SA" -> "SA";
      default -> "PMO";
    };
    agents.card(c.project(), c.taskId(), Card.proposal(who + " ghi đề xuất " + p.type() + " (" + p.affects() + "): " + p.summary(),
        p.id()));
    if (!p.author().equals("DEV") || !DEV_TYPES.contains(p.type())) {
      return;
    }
    int max = room(c.project()).maxRounds();
    if (p.round() > max) {
      loopGuard(c.project(), c.taskId(), p, max);
      return;
    }
    enqueue(c.project(), c.taskId(), Kind.DEV_PROPOSAL, Map.of("proposal", p.id(), "source", "DEV"), p.origin(), p.round());
  }

  private void loopGuard(String project, String id, Proposal p, int max) {
    String sa = proposals.list(project, id).stream()
        .filter(x -> x.origin().equals(p.origin()) && !x.id().equals(p.id()) && x.note() != null)
        .reduce((a, b) -> b).map(Proposal::note).orElse("(SA chưa ghi lý do)");
    List<String> views = List.of("Dev: " + p.summary() + (p.proposal() == null || p.proposal().isBlank() ? "" : " – " + p.proposal()),
        "SA: " + sa);
    proposals.resolve(project, id, p.id(), "NEEDS_PMO", null, null, "SA và Dev chưa thống nhất sau " + max + " vòng", views, Actor.DEVMAP);
    tasks.flags(project, id, f -> f.withNeedsPmo("SA và Dev chưa thống nhất sau " + max + " vòng: " + p.summary()), Actor.DEVMAP,
        "Chống vòng lặp (FR-81): dừng mạch " + p.origin() + " sau " + max + " vòng, chờ PMO quyết");
    agents.card(project, id, Card.notice("important", "SA và Dev chưa thống nhất sau " + max + " vòng về: " + p.summary()
        + "\n\n- " + views.get(0) + "\n- " + views.get(1) + "\n\nPMO quyết ở thẻ đề xuất."));
  }

  /** FR-80 / AC-38: the document goes back to version n; Dev is told when it is implementing. */
  public TaskService.Doc undo(String project, String id, String doc, int from, int to) {
    TaskService.Doc d = tasks.restore(project, id, doc, from, Actor.PMO);
    agents.markUndone(project, id, doc, to);
    agents.card(project, id, Card.notice("info", "PMO hoàn tác " + doc + " v" + to + " → nội dung v" + from + " (v" + d.versions() + ")"));
    if (tasks.detail(project, id).task().status() == TaskStatus.IMPLEMENT) {
      enqueue(project, id, Kind.UNDONE, Map.of("doc", doc, "from", String.valueOf(to), "to", String.valueOf(d.versions()), "source",
          "PMO"), null, 0);
    }
    return d;
  }

  /** FR-83: off keeps recording events; on runs what was recorded. Turning on also clears the hourly-cap stop. */
  public Task pause(String project, String id, boolean paused) {
    Task t = tasks.flags(project, id, f -> {
      Task.Flags out = f.withSyncPaused(paused);
      return !paused && f.needsPmo() != null && f.needsPmo().startsWith("Vượt trần") ? out.withNeedsPmo(null) : out;
    }, Actor.PMO, paused ? "Tạm dừng đồng bộ tự động" : "Bật lại đồng bộ tự động");
    if (!paused) {
      kick(project, id);
    }
    return t;
  }

  /** FR-77 / FR-10: PMO reports a bug on a Done ticket; it reopens and SA puts the right logic in analysis.md before Dev. */
  public Task reportAfterDeploy(String project, String id, String kind, String description) {
    agents.requireIdle(project, id);
    Task t = tasks.reopen(project, id, kind, description, Actor.PMO);
    List<String> bugs = tasks.detail(project, id).docs().stream().filter(d -> d.startsWith("bugs/")).toList();
    String entry = bugs.isEmpty() ? "" : bugs.get(bugs.size() - 1);
    agents.card(project, id, Card.notice("info", ("bug".equals(kind) ? "PMO báo bug sau deploy" : "PMO bổ sung logic") + " (" + entry
        + "): " + description));
    enqueue(project, id, Kind.BUG_AFTER_DEPLOY, Map.of("text", ("bug".equals(kind) ? "Báo bug " : "Bổ sung logic ") + entry + ":\n"
        + tasks.readDoc(project, id, entry).content(), "source", "PMO"), null, 0);
    return t;
  }

  // ---------------------------------------------------------------- PMO edits code by hand, restart

  /** FR-77: commits in an implementing ticket's worktrees that no Dev session made → SA records them (once per head). */
  public int scanPmoChanges() {
    int n = 0;
    for (Project p : projects.list()) {
      if (p.error() != null || readOnly.test(p.name())) {
        continue;
      }
      for (Task t : tasks.list(p.name())) {
        boolean waiting = t.status() == TaskStatus.WAIT_CONFIRM;
        if ((t.status() != TaskStatus.IMPLEMENT && t.status() != TaskStatus.VERIFY && !waiting) || agents.busy(p.name(), t.id())
            || dev.pushing(p.name(), t.id())) {
          continue;
        }
        try {
          AgentService.PmoChange c = agents.pmoCodeChange(p.name(), t.id());
          if (c == null || list(p.name(), t.id()).stream().anyMatch(e -> c.fingerprint().equals(e.get("fingerprint")))) {
            continue;
          }
          dev.writeChanges(p.name(), t.id());
          agents.card(p.name(), t.id(), Card.notice("info", "Phát hiện PMO tự sửa code:\n" + c.text()));
          if (waiting) {
            verifyAgain(p.name(), t.id());
          }
          enqueue(p.name(), t.id(), Kind.PMO_CODE_CHANGE, Map.of("text", "Commit PMO tự làm:\n" + c.text(), "fingerprint", c.fingerprint(),
              "source", "PMO"), null, 0);
          n++;
        } catch (RuntimeException e) {
          // a repo that cannot be read now is checked again on the next round
        }
      }
    }
    return n;
  }

  /**
   * Group H: the PMO changed code while the ticket waited for result approval. WAIT_CONFIRM → VERIFY; DevMap runs the quality gate
   * on the new commit (push only sends a commit that passed it), then SA verifies again; a failing gate goes back to Dev.
   */
  private void verifyAgain(String project, String id) {
    tasks.transition(project, id, TaskStatus.VERIFY.code(), Actor.DEVMAP);
    gateThenVerify(project, id);
  }

  private void gateThenVerify(String project, String id) {
    boolean passed;
    try {
      passed = dev.gate(project, id, Actor.DEVMAP).stream().allMatch(r -> r.passed());
    } catch (RuntimeException e) {
      passed = false;
      tasks.note(project, id, Actor.DEVMAP, "Không chạy được quality gate sau khi PMO sửa code: " + e.getMessage());
    }
    agents.card(project, id, Card.notice("important", "Code đổi khi đang chờ duyệt kết quả: " + (passed
        ? "quality gate đạt, SA kiểm chứng lại trước khi duyệt." : "quality gate không đạt, trả về Dev sửa.")));
    if (passed) {
      agents.verify(project, id);
    } else {
      tasks.transition(project, id, TaskStatus.IMPLEMENT.code(), Actor.DEVMAP);
      agents.implement(project, id);
    }
  }

  /**
   * "Đồng ý push" (FR-125, group G). The base branch moved since verification (AC-60) → no push: pull it, gate and SA verify again,
   * then the PMO approves again. Otherwise push repo by repo (AC-61): a partial push keeps WAIT_CONFIRM and push_state, a retry
   * pushes only what is left; a rejected push (remote moved) goes back to Dev to rebase; network or permission errors wait for
   * the PMO's retry, never an automatic one.
   */
  public TicketGitService.View confirmPush(String project, String id) {
    return confirmPush(project, id, false);
  }

  /** zonesSeen: see {@link TicketGitService#confirmPush(String, String, Actor, boolean)}. */
  public TicketGitService.View confirmPush(String project, String id, boolean zonesSeen) {
    if (tasks.detail(project, id).task().status() == TaskStatus.WAIT_CONFIRM) {
      if (onNewBase(project, id)) {
        return dev.view(project, id);
      }
    }
    try {
      return dev.confirmPush(project, id, Actor.PMO, zonesSeen);
    } catch (TicketGitService.PushFailed e) {
      if (e.rejected()) {
        tasks.transition(project, id, TaskStatus.IMPLEMENT.code(), Actor.DEVMAP);
        agents.card(project, id, Card.notice("important", e.getMessage() + "\n\nPush bị từ chối: Dev rebase rồi kiểm chứng lại."));
        agents.implement(project, id);
        return dev.view(project, id);
      }
      agents.card(project, id, Card.notice("important", e.getMessage() + "\n\nBấm \"Thử lại repo lỗi\" khi mạng/quyền đã ổn."));
      throw e;
    }
  }

  /** While DevMap serves: every minute, what changes without telling DevMap (code edited by hand, blocks whose cause is gone, new base). */
  public void watch() {
    var timer = Executors.newSingleThreadScheduledExecutor(r -> {
      Thread t = new Thread(r, "devmap-sync-watch");
      t.setDaemon(true);
      return t;
    });
    // ponytail: polls every minute; a git hook or file watcher if a minute of delay ever matters
    timer.scheduleWithFixedDelay(() -> {
      try {
        scanPmoChanges();
        recheck();
        if (minute++ % BASE_MINUTES == 0) {
          scanBases();
        }
      } catch (RuntimeException e) {
        // next round
      }
    }, 1, 1, TimeUnit.MINUTES);
  }

  private static final int BASE_MINUTES = 5;
  private int minute;

  /** SYNC-33: blocks whose cause is gone clear by themselves; a ticket nobody works on goes on. */
  public void recheck() {
    forOpen(t -> !t.flags().fileOverlap().isEmpty() || t.flags().baseConflict() != null, (project, t) -> {
      if (dev.recheckBlocks(project, t.id()) && t.status() == TaskStatus.IMPLEMENT && !agents.busy(project, t.id())
          && tasks.detail(project, t.id()).task().flags().blocking().isEmpty()) {
        agents.continueWork(project, t.id());
      }
    });
  }

  /** SYNC-24: the base branch moved on while the ticket waits for the PMO: verified again on the new base before it can be approved. */
  public void scanBases() {
    forOpen(t -> t.status() == TaskStatus.WAIT_CONFIRM, (project, t) -> {
      if (!dev.pushing(project, t.id()) && !agents.busy(project, t.id())) {
        onNewBase(project, t.id());
      }
    });
  }

  private void forOpen(java.util.function.Predicate<Task> which, java.util.function.BiConsumer<String, Task> work) {
    for (Project p : projects.list()) {
      if (p.error() == null && !readOnly.test(p.name())) {
        for (Task t : tasks.list(p.name())) {
          if (!t.status().isClosed() && which.test(t)) {
            try {
              work.accept(p.name(), t);
            } catch (RuntimeException e) {
              // a repo that cannot be read now is checked again on the next round
            }
          }
        }
      }
    }
  }

  private java.util.function.Predicate<String> readOnly = p -> false;

  /** FR-53: projects another machine holds are not touched. */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setSync(com.devmap.sync.SyncService sync) {
    readOnly = sync::readOnly;
  }

  /** AC-60: back to VERIFY on the new base when it moved: pull, gate, SA. False = the base is the one the ticket was verified on. */
  private boolean onNewBase(String project, String id) {
    List<String> moved = dev.baseMoved(project, id);
    if (moved.isEmpty()) {
      return false;
    }
    tasks.transition(project, id, TaskStatus.VERIFY.code(), Actor.DEVMAP);
    agents.card(project, id, Card.notice("important", "Nhánh nền có thay đổi mới ở " + moved + ", đang kiểm chứng lại; chưa push."));
    try {
      dev.start(project, id, Actor.DEVMAP);
    } catch (RuntimeException e) {
      tasks.transition(project, id, TaskStatus.IMPLEMENT.code(), Actor.DEVMAP);
      tasks.block(project, id, "base_conflict", "Pull nhánh nền xung đột: " + e.getMessage());
      agents.card(project, id, Card.notice("important", "Pull nhánh nền bị xung đột: " + e.getMessage()
          + "\n\nXem file xung đột, để Dev thử lại hoặc tự xử lý."));
      return true;
    }
    gateThenVerify(project, id);
    return true;
  }

  /** Running → pending again (the session was lost with the process), then every ticket with pending events runs. */
  public int recover(String project) {
    int n = 0;
    for (Task t : tasks.list(project)) {
      try {
        for (SyncEvent e : list(project, t.id())) {
          if (e.status().equals("RUNNING") && !agents.busy(project, t.id())) {
            events.update(tasks.folder(project, t.id()), e.id(), x -> x.with("PENDING", null, null, "chạy lại sau khi DevMap khởi động"));
            tasks.note(project, t.id(), Actor.DEVMAP, "DevMap khởi động lại: chạy lại việc đồng bộ " + e.id() + " bị ngắt");
            n++;
          }
        }
        if (list(project, t.id()).stream().anyMatch(e -> e.status().equals("PENDING"))) {
          kick(project, t.id());
        }
      } catch (RuntimeException e) {
        // a broken events.json stays for the PMO to see
      }
    }
    return n;
  }

  // ---------------------------------------------------------------- helpers

  /** FR-84: one line per automatic sync in summary.md, so the next session starts from the right picture. */
  private void summary(String project, String id, SyncEvent ev, boolean ok) {
    String head = "## Đồng bộ tự động";
    String text = doc(project, id, "summary.md");
    String line = "- " + now().substring(0, 16) + " · " + ev.kind() + " → " + ev.kind().role + (ok ? "" : " (lỗi)")
        + (ev.get("case") == null ? "" : " · case " + ev.get("case"));
    int at = text.indexOf(head);
    List<String> lines = new ArrayList<>();
    String before = text;
    String after = "";
    if (at >= 0) {
      before = text.substring(0, at);
      String rest = text.substring(at + head.length());
      int next = rest.indexOf("\n## ");
      String body = next < 0 ? rest : rest.substring(0, next);
      after = next < 0 ? "" : rest.substring(next);
      body.lines().filter(l -> l.startsWith("- ")).forEach(lines::add);
    }
    lines.add(line);
    List<String> keep = lines.subList(Math.max(0, lines.size() - SUMMARY_LINES), lines.size());
    String out = (before.isBlank() ? "# Tóm tắt – " + id + "\n\n" : before.stripTrailing() + "\n\n") + head + "\n\n"
        + String.join("\n", keep) + "\n" + after;
    tasks.writeDoc(project, id, "summary.md", out, Actor.DEVMAP);
  }

  private String verifyList(String project, String id) {
    String v = doc(project, id, "verify.md");
    return v.length() <= 6000 ? v : v.substring(0, 6000) + "\n…(còn tiếp trong verify.md)";
  }

  private Map<String, int[]> changedDocs(String project, String id, Map<String, Integer> start) {
    Map<String, int[]> out = new LinkedHashMap<>();
    for (String doc : List.of("plan.md", tasks.requirement(project, id))) {
      int before = start.getOrDefault(doc, 0);
      int now = docVersion(project, id, doc);
      if (now > before) {
        out.put(doc, new int[] {before, now});
      }
    }
    return out;
  }

  private static String versions(Map<String, int[]> changed) {
    return changed.isEmpty() ? "không đổi tài liệu" : String.join(", ", changed.entrySet().stream()
        .map(x -> x.getKey() + " v" + x.getValue()[0] + " → v" + x.getValue()[1]).toList());
  }

  private static String reason(String source, Proposal p) {
    if (p == null) {
      return "yêu cầu của " + (source.equals("DEV") ? "Dev" : source);
    }
    return switch (p.author()) {
      case "DEV" -> "đề xuất của Dev";
      case "PMO" -> p.type().equals("BUG_FOUND") ? "bug PMO báo" : "yêu cầu của PMO";
      default -> "đề xuất của SA";
    };
  }

  private String old(String project, String id, String doc, SessionEnded e) {
    int v = e.startVersions().getOrDefault(doc, 0);
    return v == 0 ? "" : tasks.version(project, id, doc, v);
  }

  private int docVersion(String project, String id, String doc) {
    try {
      return tasks.readDoc(project, id, doc).versions();
    } catch (NoSuchElementException e) {
      return 0;
    }
  }

  private String doc(String project, String id, String doc) {
    try {
      return tasks.readDoc(project, id, doc).content();
    } catch (NoSuchElementException e) {
      return "";
    }
  }

  private List<String> repoNames(String project) {
    return projects.get(project).config().repos().stream().map(RepoConfig::name).toList();
  }

  private RoomConfig room(String project) {
    return projects.get(project).config().room();
  }

  private void safeNote(String project, String id, String text) {
    try {
      tasks.note(project, id, Actor.DEVMAP, text);
    } catch (RuntimeException e) {
      // ticket gone
    }
  }

  private static String now() {
    return LocalDateTime.now().format(TIME);
  }
}
