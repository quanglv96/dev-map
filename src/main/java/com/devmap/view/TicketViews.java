package com.devmap.view;

import com.devmap.agent.AgentService;
import com.devmap.agent.AgentService.AgentProgress;
import com.devmap.agent.AgentService.QueueChanged;
import com.devmap.agent.AgentService.QuotaReset;
import com.devmap.agent.AgentService.Scheduled;
import com.devmap.config.Project;
import com.devmap.config.ProjectService;
import com.devmap.env.EnvService;
import com.devmap.jira.JiraPushService;
import com.devmap.orchestration.Orchestrator;
import com.devmap.proposal.Proposal;
import com.devmap.proposal.ProposalService;
import com.devmap.sync.SyncService;
import com.devmap.sync.SyncService.SyncChanged;
import com.devmap.ticket.DevState;
import com.devmap.ticket.Question;
import com.devmap.ticket.Level;
import com.devmap.ticket.OutputService;
import com.devmap.ticket.RiskLevel;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskChanged;
import com.devmap.ticket.TaskRepository.Stored;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskStatus;
import com.devmap.ticket.TicketGitService;
import com.devmap.view.TicketView.Activity;
import com.devmap.view.TicketView.Blocker;
import com.devmap.view.TicketView.Holder;
import com.devmap.view.TicketView.PmoItem;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;

/**
 * BR-01 → BR-03: computes the {@link TicketView} of every ticket, numbers its versions and announces a new one. Listeners only mark a
 * ticket as changed; one background thread (once {@link #start}ed) works the marks off, and whoever asks gets a fresh view in any case.
 */
@Service
public class TicketViews {

  private static final Pattern STEP = Pattern.compile("\\[([^\\]]+)]");
  private static final long SOON = 120;
  private static final long AFTER_STEP = 1000;
  private static final int LOOK_AGAIN_SECONDS = 20;

  private final TaskService tasks;
  private final AgentService agents;
  private final Orchestrator lane;
  private final TicketGitService dev;
  private final ProposalService proposals;
  private final ProjectService projects;
  private final SyncService sync;
  private final ApplicationEventPublisher events;
  private final Map<String, TicketView> views = new ConcurrentHashMap<>();
  private final Set<String> dirty = ConcurrentHashMap.newKeySet();
  private final Set<String> planned = ConcurrentHashMap.newKeySet();
  private volatile ScheduledExecutorService worker;
  private JiraPushService jira;
  private EnvService environment;
  private OutputService outputs;

  @Autowired(required = false)
  public void outputs(OutputService service) {
    this.outputs = service;
  }

  @Autowired(required = false)
  public void environment(EnvService env) {
    this.environment = env;
  }

  public TicketViews(TaskService tasks, AgentService agents, Orchestrator lane, TicketGitService dev, ProposalService proposals,
      ProjectService projects, SyncService sync, ApplicationEventPublisher events) {
    this.tasks = tasks;
    this.agents = agents;
    this.lane = lane;
    this.dev = dev;
    this.proposals = proposals;
    this.projects = projects;
    this.sync = sync;
    this.events = events;
  }

  @Autowired(required = false)
  public void setJira(JiraPushService jira) {
    this.jira = jira;
  }

  // ---------------------------------------------------------------- reading

  /** The summary as it is now; a change found on the way is numbered and announced. */
  public synchronized TicketView get(String project, String id) {
    return refresh(project, tasks.stored(project).stream().filter(s -> s.task().id().equals(id)).findFirst()
        .orElseThrow(() -> new NoSuchElementException("Không có ticket " + id)));
  }

  /** Every ticket of the project, the newest first; what nothing touched since the last time is not computed again. */
  public synchronized List<TicketView> list(String project) {
    return tasks.stored(project).stream().sorted(Comparator.comparing((Stored s) -> s.task().created()).reversed()).map(s -> {
      TicketView v = views.get(key(project, s.task().id()));
      return v == null || dirty.contains(key(project, s.task().id())) ? refresh(project, s) : v;
    }).toList();
  }

  /** FR-41 for every project; pending = what {@link TicketView#needsPmo} says, the same as in the project's own list (INV-8). */
  public List<TaskService.ProjectOverview> overview() {
    return tasks.overview().stream().map(o -> {
      Set<String> waiting = list(o.project()).stream().filter(TicketView::needsPmo).map(TicketView::ticketId)
          .collect(java.util.stream.Collectors.toSet());
      return new TaskService.ProjectOverview(o.project(), o.color(), o.running(),
          tasks.list(o.project()).stream().filter(t -> waiting.contains(t.id())).toList());
    }).toList();
  }

  private TicketView refresh(String project, Stored s) {
    String key = key(project, s.task().id());
    dirty.remove(key); // before computing: a change that comes meanwhile marks it again
    TicketView now = compute(project, s);
    TicketView old = views.get(key);
    boolean same = old != null && old.substance().equals(now.substance());
    if (same && java.util.Objects.equals(old.activity(), now.activity())) {
      return old;
    }
    long before = old == null ? 0 : old.revision();
    now = now.withRevision(same ? before : Math.max(before + 1, System.currentTimeMillis()));
    views.put(key, now);
    if (old != null) {
      events.publishEvent(new ViewChanged(project, before, now.revision(), now));
    }
    if (old == null || !old.status().equals(now.status())) { // a ticket seen for the first time may hold a repo already
      touchWaiting(project);
    }
    return now;
  }

  // ---------------------------------------------------------------- the rules of the summary

  private TicketView compute(String project, Stored s) {
    Task t = s.task();
    TaskStatus st = t.status();
    String id = t.id();
    boolean settled = st.isClosed() || st == TaskStatus.PAUSED;
    AgentService.Doing doing = agents.doing(project, id);
    boolean working = doing != null || agents.settling(project, id) || agents.closing(project, id) || dev.pushing(project, id);
    Scheduled run = settled ? null : agents.scheduled(project, id);
    List<Question> open = settled ? List.of() : tasks.questions(project, id);
    List<PmoItem> items = settled ? new ArrayList<>() : items(project, t, open);
    if (!settled && !working && run == null && lane.list(project, id).stream().noneMatch(e -> e.status().equals("RUNNING"))) {
      scope(project, t).ifPresent(items::add);
    }
    List<Blocker> blockers = new ArrayList<>();
    String on = "none";
    String why = st == TaskStatus.PAUSED ? "Đang tạm dừng" : null;
    Integer position = null;
    if (!settled) {
      Wait w = waiting(project, t, items, !open.isEmpty(), working, run, blockers);
      on = w.on();
      why = w.why();
      position = w.position();
    }
    String bug = settled ? null : t.checks().get(Task.DEVMAP_BUG);
    if (bug != null) { // SD-09
      String no = bug.substring(bug.indexOf('/') + 1).replace(" fixed", "");
      blockers.add(new Blocker("Bị chặn bởi lỗi devmap " + no, bug.endsWith(" fixed") ? "Bản devmap đang chạy đã có bản sửa: bấm Chạy tiếp"
          : "Chờ " + no + " xong và devmap được cập nhật"));
    }
    items.sort(Comparator.comparingInt(i -> TicketView.KINDS.indexOf(i.kind())));
    if (!settled && asksJira(project, id)) {
      items.add(item("jira", String.valueOf(t.version()), "Đẩy ticket lên Jira?", null, null, t.updated()));
    }
    items.stream().filter(i -> !List.of("jira", "approve", "scope", "confirm", "question", "start", "start_dev").contains(i.kind()))
        .forEach(i -> blockers.add(new Blocker(i.title() + (i.detail() == null ? "" : ": " + i.detail()), fix(i.kind()))));
    Holder holder = holder(project);
    return new TicketView(id, t.title(), t.type(), 0, t.updated(), st.code(), Level.of(t), doing == null ? null
        : new Activity(doing.role(), doing.text(), doing.since()), on, why, run == null || !on.equals("quota") && !on.equals("ai") ? null
            : run.at(), List.copyOf(items), holder != null ? List.of() : actions(project, t, items, working), List.copyOf(blockers),
        gate(project, t), next(t), position, docs(s), holder);
  }

  private String installing(String project, String id) {
    return environment == null ? null : environment.installing(project, id);
  }

  private boolean asksJira(String project, String id) {
    try {
      return jira != null && "push".equals(jira.card(project, id).state());
    } catch (RuntimeException e) {
      return false; // Jira not configured or unreadable here: nothing to ask
    }
  }

  private record Wait(String on, String why, Integer position) {
  }

  /** The first that holds, in the order of BR-05 (INV-5, INV-6): the PMO, a running session, a schedule, the environment, the queue. */
  private Wait waiting(String project, Task t, List<PmoItem> items, boolean asked, boolean working, Scheduled run,
      List<Blocker> blockers) {
    TaskStatus st = t.status();
    if (asked) {
      return new Wait("pmo", "Chờ bạn trả lời " + items.stream().filter(i -> i.kind().equals("question")).count() + " câu hỏi", null);
    }
    if (st.waitsForPmo()) {
      return new Wait("pmo", items.get(0).title(), null);
    }
    if (working) {
      return new Wait("ai", null, null);
    }
    if (run != null) {
      String who = run.role().equals("DEV") ? "Dev" : "SA";
      return run.kind().equals("quota") ? new Wait("quota", "Chờ hạn mức, " + who + " chạy lại lúc " + run.at(), null)
          : new Wait("ai", who + " gặp lỗi, tự thử lại lúc " + run.at(), null);
    }
    if (installing(project, t.id()) != null) { // BR-31: approved, nothing to do for the PMO meanwhile
      return new Wait("env", "Đang cài " + installing(project, t.id()), null);
    }
    if (items.stream().anyMatch(i -> i.kind().equals("env"))) {
      return new Wait("env", "Môi trường trên máy chưa chạy được", null);
    }
    if (!items.isEmpty()) {
      return new Wait("pmo", items.get(0).title(), null);
    }
    if (lane.list(project, t.id()).stream().anyMatch(e -> e.status().equals("PENDING") || e.status().equals("RUNNING"))) {
      if (t.flags().syncPaused()) {
        items.add(item("sync_paused", "", "Đồng bộ giữa SA và Dev đang tắt", "có việc đang chờ chạy", null, t.updated()));
        return new Wait("pmo", items.get(0).title(), null);
      }
      return new Wait("ai", "Chuẩn bị chạy bước tiếp theo", null);
    }
    if (st == TaskStatus.READY) {
      return ready(project, t, items, blockers);
    }
    items.add(st == TaskStatus.NEW ? item("start", "", "Chưa bắt đầu", null, null, t.created())
        : item("stalled", t.updated(), "Ticket đang đứng, cần chạy lại", "không có phiên nào đang chạy hay chờ chạy", null, t.updated()));
    return new Wait("pmo", items.get(0).title(), null);
  }

  private Wait ready(String project, Task t, List<PmoItem> items, List<Blocker> blockers) {
    if (!t.flags().dependsOn().isEmpty()) {
      String others = String.join(", ", t.flags().dependsOn());
      blockers.add(new Blocker("Cần " + others + " xong trước", "Tự chạy khi " + others + " xong, hoặc bỏ phụ thuộc"));
      return new Wait("queue", "Chờ " + others + " xong trước", null);
    }
    List<String> queue = tasks.queue(project).stream().map(Task::id).toList();
    int at = queue.indexOf(t.id()) + 1;
    Integer position = at == 0 ? null : at;
    Map<String, String> held = dev.holders(project, t.id());
    if (!held.isEmpty()) {
      held.forEach((repo, by) -> blockers.add(new Blocker(repo + " đang do " + by + " giữ", "Tự chạy khi " + by + " xong phần code")));
    }
    boolean byHand = tasks.options(project, t.id()).manualStart();
    if (agents.queueRunning(project) && !agents.queueSkipped(project, t.id()) && !(byHand && agents.autoQueue(project))) {
      String now = agents.queueTicket(project);
      return new Wait("queue", held.isEmpty() ? "Chờ tới lượt" + (at > 0 ? ", thứ " + at : "") + (now == null ? "" : ": " + now
          + " đang làm") : heldText(held), position);
    }
    items.add(item("start_dev", String.valueOf(t.approvalRound()), "Sẵn sàng, chờ bạn bấm Triển khai",
        held.isEmpty() ? null : heldText(held),
        null, t.updated()));
    return new Wait("pmo", items.get(0).title(), position);
  }

  private static String heldText(Map<String, String> held) {
    return String.join("; ", held.entrySet().stream().map(e -> e.getKey() + " đang do " + e.getValue() + " giữ").toList());
  }

  private List<PmoItem> items(String project, Task t, List<Question> open) {
    List<PmoItem> out = new ArrayList<>();
    Task.Flags f = t.flags();
    if (t.status() == TaskStatus.WAIT_APPROVAL) {
      out.add(item("approve", t.approvalRound() + ":" + t.version(), t.checks().containsKey(Task.LEVEL_RAISED)
          ? "Mức xử lý đã được nâng, chờ bạn chốt lại" : "Chờ bạn chốt giải pháp", t.checks().containsKey(Task.LEVEL_RAISED)
          ? t.checks().get(Task.LEVEL_REASON) : t.approvalRound() == 0 ? "Chốt lần đầu"
          : "Chốt lại, lần " + (t.approvalRound() + 1), null, t.updated()));
    } else if (t.status() == TaskStatus.WAIT_CONFIRM && t.assist()) {
      out.add(item("confirm", t.version() + ":0", "Chờ bạn đọc và duyệt tài liệu", null, null, t.updated()));
    } else if (t.status() == TaskStatus.WAIT_CONFIRM) {
      out.add(item("confirm", t.version() + ":" + t.pushState().hashCode(), "Chờ bạn duyệt kết quả", t.pushState().isEmpty() ? null
          : String.join(", ", t.pushState().entrySet().stream().map(e -> e.getKey() + (e.getValue().equals("PUSHED") ? " đã push"
              : " chưa push được")).toList()), null, t.updated()));
    }
    open.forEach(q -> out.add(item("question", q.id(), q.text(), null, q.id(), q.asked())));
    if (f.envUnavailable() != null && installing(project, t.id()) == null) {
      Matcher m = STEP.matcher(f.envUnavailable().reason());
      out.add(item("env", f.envUnavailable().since(), f.envUnavailable().reason().startsWith("Máy này thiếu")
          ? "Máy này thiếu thứ cần để chạy test" : "Môi trường trên máy chưa chạy được", f.envUnavailable().reason(), m.find()
          ? m.group(1) : "bước kiểm thử", f.envUnavailable().since()));
    }
    if (f.agentError() != null) {
      out.add(item("agent_error", f.agentError().since(), "Agent lỗi sau khi đã tự thử lại", f.agentError().reason(), "agent_error",
          f.agentError().since()));
    }
    if (f.baseConflict() != null) {
      out.add(item("base_conflict", f.baseConflict().since(), "Xung đột khi lấy code mới từ nhánh nền", f.baseConflict().reason(),
          "base_conflict", f.baseConflict().since()));
    }
    if (f.syncConflict() != null) {
      out.add(item("sync_conflict", f.syncConflict().since(), "Xung đột dữ liệu giữa hai máy", f.syncConflict().reason(), null,
          f.syncConflict().since()));
    }
    if (!f.fileOverlap().isEmpty()) {
      out.add(item("overlap", String.join(",", f.fileOverlap()), "Chạm cùng file với " + String.join(", ", f.fileOverlap()),
          "chọn ticket làm trước", String.join(",", f.fileOverlap()), t.updated()));
    }
    List<Proposal> disputed = f.openProposals() == 0 ? List.of() : proposals.list(project, t.id()).stream()
        .filter(p -> p.status().equals("NEEDS_PMO")).toList();
    disputed.forEach(p -> out.add(item("proposal", p.id(), "Cần bạn quyết một đề xuất", p.summary(), p.id(), p.updated())));
    if (f.needsPmo() != null && disputed.isEmpty() && !(t.status() == TaskStatus.WAIT_APPROVAL && f.midChange())) {
      out.add(item("needs_pmo", Integer.toHexString(f.needsPmo().hashCode()), "Cần bạn quyết định", f.needsPmo(), "needs_pmo",
          t.updated()));
    }
    List<String> dead = f.dependsOn().isEmpty() ? List.of() : tasks.list(project).stream()
        .filter(o -> f.dependsOn().contains(o.id()) && o.status() == TaskStatus.CANCELLED).map(Task::id).toList();
    if (!dead.isEmpty()) {
      out.add(item("dependency", String.join(",", dead), "Ticket phải xong trước đã bị huỷ", String.join(", ", dead), "depends_on",
          t.updated()));
    }
    return out;
  }

  /** FR-32: uncommitted files in a forbidden folder, a DB schema or a dependency file wait for the PMO before the ticket can be pushed. */
  private Optional<PmoItem> scope(String project, Task t) {
    if (t.assist() || t.status() != TaskStatus.IMPLEMENT && t.status() != TaskStatus.VERIFY && t.status() != TaskStatus.WAIT_CONFIRM) {
      return Optional.empty();
    }
    List<String> files = new ArrayList<>();
    for (String repo : t.repos()) {
      try {
        dev.checkScope(project, t.id(), repo).needApproval().forEach(f -> files.add(repo + "/" + f));
      } catch (RuntimeException e) {
        // no branch in this repo yet, or it cannot be read now
      }
    }
    return files.isEmpty() ? Optional.empty() : Optional.of(item("scope", Integer.toHexString(files.hashCode()),
        "Cần bạn duyệt " + files.size() + " file nhạy cảm trước khi push", String.join(", ", files), String.join(",", t.repos()),
        t.updated()));
  }

  private static PmoItem item(String kind, String version, String title, String detail, String subject, String since) {
    return new PmoItem(kind + ":" + version, kind, title, detail, subject, since == null ? "" : since);
  }

  private static String fix(String kind) {
    return switch (kind) {
      case "env" -> "Duyệt cài trên thẻ của ticket, hoặc tự cài rồi thử lại";
      case "agent_error", "stalled" -> "Bấm Chạy tiếp";
      case "base_conflict" -> "Để Dev thử lại, hoặc tự xử lý xung đột trên máy";
      case "sync_conflict" -> "Chọn bản giữ lại ở thanh đồng bộ";
      case "overlap" -> "Chọn ticket làm trước";
      case "proposal" -> "Đồng ý hoặc từ chối đề xuất";
      case "dependency" -> "Bỏ phụ thuộc, hoặc khôi phục ticket kia";
      case "sync_paused" -> "Bật lại đồng bộ";
      default -> "Trả lời trong phòng trao đổi, hoặc cho chạy tiếp";
    };
  }

  /**
   * BR-01: the one list of buttons of a ticket; page and Telegram show none that is not in it (D-146). The server still checks each call.
   * Nothing changes a ticket that is being pushed or closed.
   */
  private List<String> actions(String project, Task t, List<PmoItem> items, boolean working) {
    if (dev.pushing(project, t.id()) || agents.closing(project, t.id())) {
      return List.of();
    }
    List<String> out = new ArrayList<>();
    List<String> kinds = items.stream().map(PmoItem::kind).toList();
    switch (t.status()) {
      case NEW -> out.add("analyze");
      case WAIT_APPROVAL -> out.addAll(List.of("approve", "reject"));
      case READY -> out.add("implement");
      case WAIT_CONFIRM -> out.addAll(t.assist() ? List.of("accept", "reject") : List.of("push", "reject", "verbose"));
      case DONE -> out.addAll(List.of("report_bug", "add_logic"));
      case PAUSED -> out.add("resume");
      case CANCELLED -> out.add("restore");
      default -> { }
    }
    if (kinds.contains("question")) {
      out.add("answer");
    }
    if (!working && (kinds.contains("stalled") || kinds.contains("agent_error") || kinds.contains("base_conflict")
        || kinds.contains("needs_pmo") || kinds.contains("env"))) {
      out.add("continue");
    }
    DevState code = tasks.devState(project, t.id());
    boolean started = !code.repos().isEmpty();
    if (t.status() == TaskStatus.IMPLEMENT) {
      out.add("pull_base");
      if (!working && !(agents.queueRunning(project) && t.id().equals(agents.queueTicket(project)))) {
        out.add("implement");
      }
      if (!working && started) {
        out.addAll(List.of("run_gate", "waive_gate"));
      }
    }
    if (t.status().isPausable()) {
      out.add("pause");
    }
    if (!t.status().isClosed()) {
      out.addAll(List.of("finish", "cancel", "level", "sync_pause"));
      if (started && !code.direct() && !working) {
        out.add("handoff");
      }
    }
    out.add("force_status");
    return List.copyOf(out);
  }

  /** Only where there is code to judge; a closed ticket keeps the label of a skipped gate, the rest is history. */
  private String gate(String project, Task t) {
    if (t.assist()) {
      return "not_run";
    }
    boolean code = t.status() == TaskStatus.IMPLEMENT || t.status() == TaskStatus.VERIFY || t.status() == TaskStatus.WAIT_CONFIRM;
    if (!code) {
      return t.checks().containsKey(Task.GATE_UNCHECKED) ? "unchecked" : t.status() == TaskStatus.DONE && !t.pushState().isEmpty()
          && t.pushState().values().stream().allMatch("PUSHED"::equals) ? "pass" : "not_run";
    }
    try {
      return TicketGitService.worst(dev.view(project, t.id()).repos().stream().filter(r -> t.repos().contains(r.repo())).toList());
    } catch (RuntimeException e) {
      return "not_run"; // a repo that cannot be read now
    }
  }

  private static final List<TaskStatus> WAY = List.of(TaskStatus.NEW, TaskStatus.ANALYSIS, TaskStatus.WAIT_APPROVAL, TaskStatus.READY,
      TaskStatus.IMPLEMENT, TaskStatus.VERIFY, TaskStatus.WAIT_CONFIRM, TaskStatus.DONE);

  private static final List<TaskStatus> ASSIST_WAY = List.of(TaskStatus.NEW, TaskStatus.ANALYSIS, TaskStatus.WAIT_CONFIRM, TaskStatus.DONE);

  private static List<String> next(Task t) {
    TaskStatus at = t.status() == TaskStatus.PAUSED && t.previousStatus() != null ? t.previousStatus() : t.status();
    if (t.assist()) {
      return ASSIST_WAY.stream().skip(ASSIST_WAY.indexOf(at) + 1L)
          .filter(x -> x != TaskStatus.WAIT_CONFIRM || Level.of(t) != Level.ASK).map(TaskStatus::code).toList();
    }
    int i = WAY.indexOf(at);
    return i < 0 ? List.of() : WAY.subList(i + 1, WAY.size()).stream()
        .filter(x -> x != TaskStatus.WAIT_APPROVAL || t.riskLevel() != RiskLevel.LIGHT || t.approvalRound() > 0).map(TaskStatus::code)
        .toList();
  }

  private Map<String, Integer> docs(Stored s) {
    Map<String, Integer> out = new TreeMap<>();
    for (String doc : com.devmap.ticket.TaskDocs.VERSIONED) {
      int n = tasks.versions(s, doc);
      if (n > 0) {
        out.put(doc, n);
      }
    }
    if (outputs != null && s.task().assist()) {
      outputs.list(s).forEach(o -> out.put("output/" + o.name(), o.versions()));
    }
    return out;
  }

  private Holder holder(String project) {
    if (!sync.readOnly(project)) {
      return null;
    }
    SyncService.Status st = sync.status(project);
    return new Holder(st.lock() == null ? "máy khác" : st.lock().machine(), st.lastSync());
  }

  // ---------------------------------------------------------------- INV-1 → INV-8

  /** Every broken rule of BRD §5.2 in the project, "" free: "INV-1 FEAT-001: …". Used by the tests and at start. */
  public List<String> violations(String project) {
    List<String> out = new ArrayList<>();
    List<String> queue = tasks.queueIds(project);
    list(project); // works off what is marked as changed; that may mark tickets waiting for others
    Map<String, TicketView> shown = new TreeMap<>(); // what every channel reads: the page, Telegram, the tray, the file of the CLI
    list(project).forEach(v -> shown.put(v.ticketId(), v));
    for (Stored s : tasks.stored(project)) {
      Task t = s.task();
      TicketView v = get(project, t.id());
      String at = " " + t.id() + ": ";
      boolean asks = tasks.allQuestions(project, t.id()).stream().anyMatch(Question::open);
      List<String> kinds = v.pmoItems().stream().map(PmoItem::kind).toList();
      TicketView seen = shown.get(t.id());
      check(out, v.status().equals(t.status().code()) && (seen == null || seen.status().equals(v.status())
          && seen.pmoItems().equals(v.pmoItems())), "INV-8" + at + "các kênh đang đọc bản tóm tắt cũ");
      if (t.status().isClosed()) {
        check(out, v.pmoItems().isEmpty() && !asks && t.flags().blocking().isEmpty() && t.flags().openProposals() == 0,
            "INV-1" + at + "ticket đã đóng còn việc chờ PMO");
        check(out, !queue.contains(t.id()) && agents.scheduled(project, t.id()) == null, "INV-1" + at + "ticket đã đóng còn lịch chạy");
        check(out, !agents.writing(project, t.id()), "INV-2" + at + "phiên trên ticket đã đóng có quyền ghi");
        continue;
      }
      check(out, agents.writerCount(project, t.id()) <= 1, "INV-3" + at + "nhiều phiên cùng được ghi");
      long gates = kinds.stream().filter(k -> k.equals("approve") || k.equals("confirm")).count();
      check(out, gates == (t.status().waitsForPmo() ? 1 : 0), "INV-4" + at + gates + " thẻ quyết định ở " + v.status());
      if (t.status() == TaskStatus.PAUSED) {
        continue;
      }
      check(out, !asks || v.waitingOn().equals("pmo"), "INV-5" + at + "còn câu hỏi mà đang chờ " + v.waitingOn());
      check(out, !v.waitingOn().equals("none") && (!v.waitingOn().equals("pmo") || !v.pmoItems().isEmpty()),
          "INV-6" + at + "đứng yên không rõ lý do");
      check(out, !v.gateResult().equals("pass") || dev.gatePassed(project, t.id()), "INV-7" + at + "gate ghi đạt cho code khác");
    }
    return out;
  }

  private static void check(List<String> out, boolean ok, String text) {
    if (!ok) {
      out.add(text);
    }
  }

  // ---------------------------------------------------------------- keeping up

  /** devmap serve: from now on changes are worked off in the background within a second and announced. */
  public synchronized void start() {
    if (worker != null) {
      return;
    }
    worker = Executors.newSingleThreadScheduledExecutor(r -> {
      Thread t = new Thread(r, "devmap-views");
      t.setDaemon(true);
      return t;
    });
    // edits on disk by hand, the clock and git leave no event: look at the tickets in progress again
    worker.scheduleWithFixedDelay(() -> quietly(this::lookAgain), 1, LOOK_AGAIN_SECONDS, TimeUnit.SECONDS);
  }

  private void lookAgain() {
    for (Project p : projects.list()) {
      if (p.error() == null) {
        for (Stored s : tasks.stored(p.name())) {
          if (!s.task().status().isClosed() || !views.containsKey(key(p.name(), s.task().id()))) {
            quietly(() -> get(p.name(), s.task().id()));
          }
        }
      }
    }
  }

  private static void quietly(Runnable r) {
    try {
      r.run();
    } catch (RuntimeException e) {
      // a ticket or repo that cannot be read now is looked at again on the next round
    }
  }

  private void touch(String project, String id, long delay) {
    String key = key(project, id);
    dirty.add(key);
    ScheduledExecutorService w = worker;
    if (w != null && planned.add(key)) {
      w.schedule(() -> {
        planned.remove(key);
        quietly(() -> get(project, id));
      }, delay, TimeUnit.MILLISECONDS);
    }
  }

  /** Tickets whose line depends on others: waiting for a turn, a repo or another ticket. */
  private void touchWaiting(String project) {
    views.forEach((key, v) -> {
      if (key.startsWith(project + "/") && (v.status().equals(TaskStatus.READY.code())
          || v.status().equals(TaskStatus.IMPLEMENT.code()) || v.waitingOn().equals("queue"))) {
        touch(project, v.ticketId(), SOON);
      }
    });
  }

  @EventListener
  @Order(Ordered.HIGHEST_PRECEDENCE)
  public void onTaskChanged(TaskChanged e) {
    if (e.taskId() != null) {
      touch(e.project(), e.taskId(), SOON);
    } else {
      touchWaiting(e.project());
    }
  }

  @EventListener
  public void onAgent(AgentProgress e) {
    touch(e.project(), e.taskId(), e.state().equals("running") ? AFTER_STEP : SOON);
  }

  @EventListener
  public void onQueue(QueueChanged e) {
    touchWaiting(e.project());
  }

  @EventListener
  public void onQuota(QuotaReset e) {
    touch(e.project(), e.taskId(), SOON);
  }

  /** The lock changed hands or data arrived from the other machine: every ticket may look different. */
  @EventListener
  public void onSync(SyncChanged e) {
    String project = e.status().project();
    views.forEach((key, v) -> {
      if (key.startsWith(project + "/") && (e.pulled() || (v.readOnly() != null) != sync.readOnly(project))) {
        touch(project, v.ticketId(), SOON);
      }
    });
  }

  private static String key(String project, String id) {
    return project + "/" + id;
  }
}
