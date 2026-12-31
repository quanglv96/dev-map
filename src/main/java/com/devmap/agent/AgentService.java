package com.devmap.agent;

import com.devmap.agent.AgentProvider.Usage;
import com.devmap.agent.AgentSession.Mode;
import com.devmap.agent.AgentSession.Role;
import com.devmap.agent.ChatMessage.Step;
import com.devmap.audit.AuditLog;
import com.devmap.config.ProjectService;
import com.devmap.env.EnvService;
import com.devmap.git.GitService;
import com.devmap.graph.GraphService;
import com.devmap.secret.SecretMasker;
import com.devmap.secret.SecretsConfig;
import com.devmap.proposal.Proposal;
import com.devmap.ticket.PmoOnlyException;
import com.devmap.ticket.CleanReport;
import com.devmap.ticket.RiskLevel;
import com.devmap.ticket.PmoQuestions;
import com.devmap.ticket.Question;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskChanged;
import com.devmap.ticket.TaskRepository;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import com.devmap.ticket.TicketGitService;
import com.devmap.ticket.TicketGitService.RepoView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/**
 * Agent runner (FR-37 → FR-40, FR-43, FR-45, AIR-03/04). Each PMO question starts one new session built only from the ticket's
 * documents; the chat is stored for the PMO but never sent. SA sessions first update the index by git diff (pull), Dev sessions
 * first pull the base branch into the ticket worktree. When Dev hands over (verify), an SA verification session starts by itself.
 * When the ticket is Done, the session scratch (input logs, work folders) is deleted; documents stay.
 */
@Service
public class AgentService {

  /** For the UI: the chat plus token totals of the ticket and of the whole project (FR-40). */
  public record ChatView(List<ChatMessage> messages, Usage ticket, Usage project, boolean running, List<String> runningRoles) {
  }

  /**
   * A session started by a sync event instead of a PMO question (FR-77, FR-78). change: the proposal or document diff it is about;
   * refs/location: the document sections and code it may look at; task: what the role must do, from the trigger table.
   */
  public record Trigger(String eventId, String kind, String label, String change, List<String> refs, Proposal.Location location,
      String task) {

    public Trigger {
      refs = refs == null ? List.of() : List.copyOf(refs);
    }
  }

  /** The usage window of a ticket that waited for tokens has reset: its sync lane goes on. */
  public record QuotaReset(String project, String taskId) {
  }

  /**
   * Published once a session ended and its slot is free: the orchestration compares the documents with how they were when the
   * session started (FR-79) and picks the next event of the ticket (FR-82). startVersions: plan.md and brief.md (analysis.md) then.
   * waiting: it ran out of tokens and DevMap resumes it when the usage window resets.
   */
  public record SessionEnded(String project, String taskId, String role, String mode, String trigger, int messageId, boolean ok,
      boolean waiting, TaskStatus startStatus, Map<String, Integer> startVersions, List<String> startRepos) {
  }

  /** Commits in the worktrees no Dev session made since the last one (FR-77, PMO edits code by hand). */
  public record PmoChange(String fingerprint, String text) {
  }

  /** Published on every step of a session; the web layer forwards it as the SSE event "agent". */
  public record AgentProgress(String project, String taskId, int messageId, String state) {
  }

  /**
   * Token/quota box of the project page: tokens of the project (all time and today), sessions running on this machine, and the
   * latest rate-limit window per type Claude Code reported (five_hour, seven_day…; empty with an API key).
   */
  public record UsageView(Usage project, Usage today, int running, List<Quota> quota, Usage sync, int syncSessions) {
  }

  /** resetsAt in epoch seconds, utilization as reported (fraction of the window) or null when Claude Code leaves it out. */
  public record Quota(String type, String status, Long resetsAt, Double utilization, String seenAt) {
  }

  /**
   * Tab title and icon (SRS "Hiển thị tiến trình"): tickets with an agent running and what it does (SA, DEV or VERIFY), tickets
   * whose last session failed, and open questions to the PMO per ticket (summary.md "Câu hỏi chờ PMO").
   */
  public record Activity(List<String> running, Map<String, String> working, List<String> failed, Map<String, Integer> questions,
      String queueTicket, boolean queueRunning, Map<String, String> doing) {
  }

  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
  private static final ObjectMapper JSON = new ObjectMapper();
  /** Question of the SA session DevMap starts by itself when the PMO creates a ticket with "analyse now". */
  static final String AUTO_ANALYZE = "Ticket mới: phân tích yêu cầu, đánh giá ảnh hưởng và đề xuất hướng xử lý cho PMO duyệt.";
  static final String REANALYZE = "PMO yêu cầu phân tích lại: plan.md đã chốt không còn khớp với các quyết định mới. Đọc brief.md, "
      + "summary.md, plan.md và code hiện có, ghi plan.md bản mới chỉ gồm phần còn phải làm, rồi set_status wait_approval.";
  static final String REVISE = "PMO yêu cầu phân tích lại: phương án chưa được chốt. Đọc spec.json, summary.md, brief.md, plan.md, "
      + "xem lại phương án, sửa brief.md và plan.md nếu cần, rồi set_status wait_approval.";
  static final String IMPLEMENT = "Triển khai theo plan.md đã chốt";
  static final String RESUME_DEV = "PMO cho tiếp tục sau khi tạm dừng. DevMap đã pull nhánh nền, code đang làm còn nguyên (chưa "
      + "commit); làm tiếp plan.md từ đó, không làm lại phần đã có.";
  static final String RESTARTED_DEV = "DevMap khởi động lại khi phiên trước đang chạy. Đọc summary.md, tests.md, làm tiếp plan.md từ "
      + "code hiện có, không làm lại phần đã có.";
  static final String ANSWERS = "PMO đã trả lời các câu hỏi của agent. Ghi điều đã chốt vào đúng tài liệu rồi làm tiếp bước đang dở:";
  /** BR-14: section of summary.md the review after "Kết thúc task" lands in. */
  static final String SUGGESTIONS = "Gợi ý sau khi xong";
  static final String FINISH_REVIEW = "PMO đã kết thúc ticket (Done). Rà code của ticket: dùng git_diff xem thay đổi trên các repo, "
      + "đối chiếu với spec.json và plan.md. Chỉ đọc: không sửa code, không ghi tài liệu, không hỏi PMO. Trả lời bằng một danh sách "
      + "ngắn, mỗi gợi ý một dòng \"- \": vấn đề hoặc việc còn lại, ở file nào, nên làm gì. DevMap ghi danh sách này vào mục \""
      + SUGGESTIONS + "\" của summary.md. Không có gì đáng nêu thì trả lời đúng một dòng: Không có gợi ý.";
  static final String RESUME_SA = "PMO cho tiếp tục ticket. Đọc spec.json, summary.md, brief.md, plan.md, làm tiếp phần phân tích "
      + "còn dở rồi set_status wait_approval.";
  static final String RETRY_DEV = "PMO cho chạy tiếp sau khi gỡ cờ chặn. Đọc summary.md, tests.md, làm tiếp từ code hiện có.";
  static final String STALLED_DEV = "Task đứng: không có phiên nào chạy. PMO cho chạy tiếp. Đọc summary.md, tests.md, làm tiếp "
      + "plan.md từ code hiện có, không làm lại phần đã có.";
  static final String STALLED_SA = "Task đứng: không có phiên nào chạy. PMO cho chạy tiếp. Đọc spec.json, summary.md, brief.md, "
      + "plan.md rồi làm tiếp bước đang dở.";
  static final String RETRY_SA = "PMO cho chạy tiếp sau khi gỡ cờ chặn. Đọc spec.json, summary.md, brief.md, plan.md rồi làm tiếp.";
  static final String FIX_ON_FEEDBACK = "DevMap phân loại góp ý là lỗi code. Sửa theo góp ý, thêm test hồi quy cho đúng lỗi này, "
      + "chạy quality gate rồi set_status verify.";
  private final TaskService tasks;
  private final TicketGitService dev;
  private final GraphService graphs;
  private final GitService git;
  private final ProjectService projects;
  private final ContextBuilder context;
  private final AgentTools tools;
  private final AgentProvider provider;
  private final ChatRepository chats;
  private final SecretMasker masker;
  private final ApplicationEventPublisher events;
  private final Environment env;
  private final Path sessions;
  private final Executor runner;
  private final Map<String, AgentSession> live = new ConcurrentHashMap<>();
  private final Set<String> busy = ConcurrentHashMap.newKeySet();
  private final TokenLog tokenLog = new TokenLog();
  /** project/ticket → SA, DEV or VERIFY while a session runs or waits for a slot (tab title and progress bar). */
  private final Map<String, String> working = new ConcurrentHashMap<>();
  private final Map<String, String> since = new ConcurrentHashMap<>();
  /** FR-89 activity line, project/ticket/ROLE → "SA đang cập nhật plan.md theo đề xuất của Dev"; runtime only, never written. */
  private final Map<String, String> doing = new ConcurrentHashMap<>();
  /** FR-94: stop asked for a Dev session that has not reached the provider yet. */
  private final Map<String, String> stopRequests = new ConcurrentHashMap<>();
  /** Queue runs, schedules and closings under way; {@link #save} mirrors them to disk so a restart goes on with them (BR-06). */
  private final Map<String, String> queueRuns = new ConcurrentHashMap<>();
  private final RuntimeStore runtime;
  /** INV-3: ticket → the role whose session may write; a second session on the ticket only reads. */
  private final Map<String, Role> writers = new ConcurrentHashMap<>();
  /** Tickets between the end of a session and what DevMap does next: neither idle nor stalled. */
  private final Map<String, Integer> settling = new ConcurrentHashMap<>();
  /** BR-04: sessions that are over, so a late call is refused by name and leaves a trace. The newest ones only. */
  private final Map<String, AgentSession> over = java.util.Collections.synchronizedMap(new LinkedHashMap<>() {
    @Override
    protected boolean removeEldestEntry(Map.Entry<String, AgentSession> eldest) {
      return size() > 200;
    }
  });
  /** Closings that began and did not finish, by project/ticket. */
  private final Map<String, RuntimeStore.Closing> closings = new ConcurrentHashMap<>();
  /** Tickets being closed right now: no session may start between the safe stop and the new status (BR-11). */
  private final Set<String> closing = ConcurrentHashMap.newKeySet();
  /** CR-05: tickets the running queue passed over (could not start, or failed); they wait for the PMO, the line goes on. */
  private final Map<String, Set<String>> queueSkipped = new ConcurrentHashMap<>();
  /** CR-05: last status seen per ticket, so only the move into READY starts Dev by itself, not every later change of it. */
  private final Map<String, TaskStatus> lastStatus = new ConcurrentHashMap<>();
  /** CR-05: projects whose queue run DevMap started by itself; it passes over tickets the PMO starts by hand. */
  private final Set<String> autoQueue = ConcurrentHashMap.newKeySet();
  // ponytail: the account quota lives in memory, refreshed by every session; after a restart it shows again after the next one
  private final Map<String, Quota> quota = new ConcurrentHashMap<>();

  @Autowired
  public AgentService(TaskService tasks, TicketGitService dev, GraphService graphs, GitService git, ProjectService projects,
      ContextBuilder context, AgentTools tools, AgentProvider provider, ChatRepository chats, SecretMasker masker,
      ApplicationEventPublisher events, Environment env, @Value("${devmap.home:${user.home}/.devmap}") Path home,
      @Value("${devmap.agent.max-concurrent:2}") int maxConcurrent) {
    this(tasks, dev, graphs, git, projects, context, tools, provider, chats, masker, events, env, home,
        // NFR-12: at most N agents at once on this machine, the rest wait in line
        Executors.newFixedThreadPool(Math.max(1, maxConcurrent), r -> {
          Thread t = new Thread(r, "devmap-agent");
          t.setDaemon(true);
          return t;
        }));
  }

  AgentService(TaskService tasks, TicketGitService dev, GraphService graphs, GitService git, ProjectService projects,
      ContextBuilder context, AgentTools tools, AgentProvider provider, ChatRepository chats, SecretMasker masker,
      ApplicationEventPublisher events, Environment env, Path home, Executor runner) {
    this.tasks = tasks;
    this.dev = dev;
    this.graphs = graphs;
    this.git = git;
    this.projects = projects;
    this.context = context;
    this.tools = tools;
    this.provider = provider;
    this.chats = chats;
    this.masker = masker;
    this.events = events;
    this.env = env;
    this.sessions = home.resolve("sessions");
    this.runtime = new RuntimeStore(home);
    this.runner = runner;
  }

  /**
   * A PMO question (FR-37). role: "sa", "dev" or blank (by status: Ready/In dev → Dev, otherwise SA). fullScan: AC-09, the full
   * signature scan runs once for this question only and is not remembered. Returns the agent's message, filled in as it runs.
   */
  public ChatMessage ask(String project, String id, String role, String question, boolean fullScan) {
    if (question == null || question.isBlank()) {
      throw new IllegalArgumentException("Chưa nhập câu hỏi");
    }
    return answer(project, id, role, question, fullScan, true);
  }

  /** withPmo: false when the room already showed the PMO's message (one message, two roles: FR-74). */
  public ChatMessage answer(String project, String id, String role, String question, boolean fullScan, boolean withPmo) {
    if (question == null || question.isBlank()) {
      throw new IllegalArgumentException("Chưa nhập câu hỏi");
    }
    Task t = tasks.detail(project, id).task();
    Role r = t.assist() && t.status() != TaskStatus.CANCELLED ? Role.SA
        : role(role, t.status(), projects.get(project).config().room().devCanProposeBeforeApproval());
    String q = masker.mask(question.strip(), projects.get(project).config().secrets()).text();
    boolean verify = t.status() == TaskStatus.VERIFY && r == Role.SA && !busy(project, id);
    return submit(project, id, r, verify ? Mode.VERIFY : Mode.ASK, q, fullScan, null, withPmo, Access.BESIDE);
  }

  /** BR-40: the PMO only asked: a session that reads and answers; no document, status or code changes, whatever else is running. */
  public ChatMessage reply(String project, String id, String role, String question) {
    Task t = tasks.detail(project, id).task();
    Role r = t.assist() ? Role.SA : Role.valueOf(role.toUpperCase(Locale.ROOT));
    if (t.status() == TaskStatus.CANCELLED) {
      throw new IllegalArgumentException("Ticket đã huỷ, không mở phiên agent");
    }
    String q = masker.mask(question.strip(), projects.get(project).config().secrets()).text();
    return submit(project, id, r, Mode.ASK, q, false, null, false, Access.ANSWER);
  }

  /** BR-40: a small remark inside the agreed scope goes to Dev; a ticket already verified or waiting for the push goes back to it first. */
  public ChatMessage tweak(String project, String id, String text) {
    Task t = tasks.detail(project, id).task();
    if (t.status() == TaskStatus.WAIT_CONFIRM) {
      requireIdle(project, id);
      startOnFeedback(project, id, tasks.rejectTo(project, id, text, TaskStatus.IMPLEMENT, Actor.PMO));
      return last(project, id);
    }
    if (t.status() == TaskStatus.VERIFY) {
      halt(project, id, "PMO góp ý khi đang kiểm chứng");
      tasks.transition(project, id, TaskStatus.IMPLEMENT.code(), Actor.DEVMAP);
    }
    return answer(project, id, "dev", TWEAK + text, false, false);
  }

  /** BR-40: the PMO changes scope or a case while the result waits: back to analysis, then gate 1. */
  public void changeScope(String project, String id, String text) {
    requireIdle(project, id);
    startOnFeedback(project, id, tasks.rejectTo(project, id, text, TaskStatus.ANALYSIS, Actor.PMO));
  }

  static final String TWEAK = "PMO góp ý nhỏ, trong phạm vi đã chốt: sửa rồi chạy quality gate và set_status verify như thường. Nếu góp ý "
      + "này thật ra đổi AC hay phạm vi thì không sửa, ghi write_proposal. Góp ý: ";

  private ChatMessage last(String project, String id) {
    List<ChatMessage> all = chat(project, id).messages();
    return all.get(all.size() - 1);
  }

  /** What an answer did: left = questions still open; message: the session it started, null when none did yet. */
  public record Answered(int left, ChatMessage message) {
  }

  /**
   * BR-10: the PMO answers questions one by one from any channel. The agent goes on once none is open: all answered, or proceed ("Tiếp
   * tục với phần đã trả lời") closes the rest. An answer to a question that is not open any more is refused (SYNC-14).
   */
  public Answered answerQuestions(String project, String id, Map<String, String> answers, boolean proceed) {
    if (answers.isEmpty() && !proceed) {
      throw new IllegalArgumentException("Chưa có câu trả lời nào");
    }
    if (!answers.isEmpty()) {
      tasks.answer(project, id, answers, false, Actor.PMO);
    }
    if (proceed) {
      List<Question> all = tasks.allQuestions(project, id);
      if (all.stream().noneMatch(q -> q.status().equals(Question.ANSWERED) && !q.sent())) {
        throw new IllegalArgumentException("Chưa trả lời câu nào: trả lời ít nhất một câu, hoặc nhắn trong phòng trao đổi");
      }
      tasks.closeQuestions(project, id, "PMO cho làm tiếp với phần đã trả lời", Actor.PMO);
    }
    return new Answered(tasks.questions(project, id).size(), afterAnswers(project, id));
  }

  /** One session carries every answer no session has seen; not while a question is open, the ticket rests or an agent works. */
  private ChatMessage afterAnswers(String project, String id) {
    TaskStatus st = tasks.detail(project, id).task().status();
    if (st.isClosed() || st == TaskStatus.PAUSED || !tasks.questions(project, id).isEmpty() || busy(project, id)) {
      return null;
    }
    List<Question> fresh = tasks.takeAnswers(project, id);
    if (fresh.isEmpty()) {
      return null;
    }
    StringBuilder text = new StringBuilder(ANSWERS).append('\n');
    fresh.forEach(q -> text.append('\n').append(q.id()).append(". ").append(q.text()).append("\n   → ").append(q.answer()));
    try {
      Role r = st == TaskStatus.READY || st == TaskStatus.IMPLEMENT ? Role.DEV : Role.SA;
      return submit(project, id, r, st == TaskStatus.VERIFY ? Mode.VERIFY : Mode.ASK, text.toString(), false, null, true);
    } catch (RuntimeException e) {
      tasks.putBack(project, id, fresh);
      throw e;
    }
  }

  /** The PMO's message in the room, shown once before it is routed (FR-71); masked like any question. */
  public ChatMessage pmoMessage(String project, String id, String text) {
    String q = masker.mask(text.strip(), projects.get(project).config().secrets()).text();
    return append(project, id, no -> new ChatMessage(no, now(), "PMO", "ask", q, List.of(), List.of(), null, "done", null));
  }

  /** FR-76 / FR-80: a DevMap card in the room (masked). */
  public ChatMessage card(String project, String id, ChatMessage.Card card) {
    SecretsConfig secrets = projects.get(project).config().secrets();
    ChatMessage.Card c = new ChatMessage.Card(card.type(), masker.mask(card.text(), secrets).text(), card.doc(), card.from(), card.to(),
        card.proposal(), card.level(), card.options(), card.undone());
    ChatMessage m = append(project, id, no -> new ChatMessage(no, now(), "DEVMAP", "card", "", List.of(), List.of(), null, "done", null,
        c, null));
    progress(project, id, m.id(), "done");
    return m;
  }

  /** FR-80: the doc card whose change was undone keeps its place in the room, marked as undone. */
  public void markUndone(String project, String id, String doc, int to) {
    synchronized (this) {
      Path folder = tasks.folder(project, id);
      List<ChatMessage> all = new ArrayList<>(chats.read(folder));
      all.replaceAll(m -> m.card() != null && "doc".equals(m.card().type()) && doc.equals(m.card().doc())
          && Integer.valueOf(to).equals(m.card().to()) ? new ChatMessage(m.id(), m.at(), m.from(), m.mode(), m.text(), m.context(),
              m.steps(), m.usage(), m.state(), m.heads(), m.card().asUndone(), m.trigger()) : m);
      chats.write(folder, all);
    }
  }

  private synchronized ChatMessage append(String project, String id, java.util.function.IntFunction<ChatMessage> make) {
    Path folder = tasks.folder(project, id);
    List<ChatMessage> all = new ArrayList<>(chats.read(folder));
    ChatMessage m = make.apply(all.size() + 1);
    all.add(m);
    chats.write(folder, all);
    return m;
  }

  /** FR-77: a session started by a sync event; the caller checked that the role is free (busy() is false). */
  public ChatMessage trigger(String project, String id, String role, Trigger trigger) {
    Role r = Role.valueOf(role.toUpperCase(Locale.ROOT));
    return submit(project, id, r, Mode.SYNC, trigger.change(), false, trigger, false);
  }

  /** Any session of this role (SA, DEV) runs or waits for a slot on the ticket. */
  public boolean busy(String project, String id, String role) {
    return busy.contains(key(project, id, Role.valueOf(role.toUpperCase(Locale.ROOT))));
  }

  public boolean busy(String project, String id) {
    return busy.contains(key(project, id, Role.SA)) || busy.contains(key(project, id, Role.DEV));
  }

  /** Out of tokens, a resume is scheduled: the ticket waits on purpose, the stall check must not call it stalled. */
  public boolean waitingQuota(String project, String id) {
    return waits.values().stream().anyMatch(w -> w.kind().equals(RuntimeStore.QUOTA)
        && (key(project, id, Role.SA).equals(w.key(project)) || key(project, id, Role.DEV).equals(w.key(project))));
  }

  /** A run DevMap has scheduled by itself: role, "retry" or "quota", and when ("yyyy-MM-dd HH:mm"). */
  public record Scheduled(String role, String kind, String at) {
  }

  /** The next scheduled run of the ticket, null when there is none. */
  public Scheduled scheduled(String project, String id) {
    return java.util.stream.Stream.of(Role.SA, Role.DEV).map(r -> waits.get(key(project, id, r))).filter(w -> w != null)
        .min(java.util.Comparator.comparingLong(RuntimeStore.Wait::at))
        .map(w -> new Scheduled(w.role().name(), w.kind(), LocalDateTime.ofInstant(java.time.Instant.ofEpochSecond(w.at()),
            java.time.ZoneId.systemDefault()).format(TIME))).orElse(null);
  }

  /** A session just ended and DevMap still decides what follows. */
  public boolean settling(String project, String id) {
    return settling.containsKey(project + "/" + id);
  }

  /** The ticket is being closed right now. */
  public boolean closing(String project, String id) {
    return closing.contains(project + "/" + id);
  }

  /** The run of the ready queue: on, and the ticket it works on (null when none). */
  public boolean queueRunning(String project) {
    return queueRuns.containsKey(project);
  }

  /** The running queue passed over this ticket: it waits for the PMO. */
  public boolean queueSkipped(String project, String id) {
    return queueSkipped.getOrDefault(project, Set.of()).contains(id);
  }

  public boolean autoQueue(String project) {
    return autoQueue.contains(project);
  }

  /** The ticket the queue works on, null when it works on none. */
  public String queueTicket(String project) {
    String q = queueRuns.get(project);
    return q == null || q.isEmpty() ? null : q;
  }

  /** Published when the queue starts, stops, moves on or a run is scheduled or dropped. */
  public record QueueChanged(String project) {
  }

  /** Who works on the ticket now: SA, DEV or VERIFY, the activity line and since when; null when nobody does. */
  public record Doing(String role, String text, String since) {
  }

  public Doing doing(String project, String id) {
    if (!busy(project, id)) {
      return null;
    }
    return new Doing(working.getOrDefault(project + "/" + id, "SA"), activityLine(project, id), since.get(project + "/" + id));
  }

  private String activityLine(String project, String id) {
    return String.join(" · ", java.util.stream.Stream.of(Role.SA, Role.DEV)
        .map(r -> live.values().stream().filter(s -> s.activity != null && s.project.equals(project) && s.taskId.equals(id)
            && s.role == r).map(s -> s.activity).findFirst().orElse(doing.get(key(project, id, r))))
        .filter(x -> x != null).toList());
  }

  /** INV-3: sessions that may write on the ticket right now. */
  public long writerCount(String project, String id) {
    return live.values().stream().filter(s -> s.project.equals(project) && s.taskId.equals(id) && !s.reader && s.mode != Mode.REVIEW)
        .count();
  }

  /** INV-2: a session on a closed ticket is only a problem when it is neither a review nor held to read-only tools. */
  public boolean writing(String project, String id) {
    return live.values().stream().filter(s -> s.project.equals(project) && s.taskId.equals(id))
        .anyMatch(s -> tools.list(s).stream().anyMatch(t -> !AgentTools.READ_ONLY.contains(t.name())));
  }

  /** INV-3: SA has a change to write while Dev's session holds the ticket: Dev stops after its current edit, nobody waits here. */
  public void askDevToStop(String project, String id, String reason) {
    String key = key(project, id, Role.DEV);
    if (busy.contains(key) && stopRequests.putIfAbsent(key, reason) == null) {
      live.values().stream().filter(s -> s.project.equals(project) && s.taskId.equals(id) && s.role == Role.DEV)
          .forEach(s -> s.stop = reason);
      tasks.note(project, id, Actor.DEVMAP, "Yêu cầu Dev dừng an toàn sau thao tác hiện tại: " + reason);
    }
  }

  /**
   * FR-94 safe stop: the running Dev session may finish the file edit it is doing, every later tool call is refused, and it ends.
   * Still running after {@code seconds}: the provider ends it. Returns false when no Dev session was running.
   */
  public boolean stopDev(String project, String id, String reason, int seconds) {
    return stop(project, id, Role.DEV, reason, seconds);
  }

  /** FR-94 safe stop of one role's session (SA stops the same way: every later tool call is refused). */
  private boolean stop(String project, String id, Role role, String reason, int seconds) {
    String key = key(project, id, role);
    if (!busy.contains(key)) {
      return false;
    }
    stopRequests.put(key, reason);
    List<AgentSession> mine = live.values().stream()
        .filter(s -> s.project.equals(project) && s.taskId.equals(id) && s.role == role).toList();
    mine.forEach(s -> s.stop = reason);
    String who = role == Role.DEV ? "Dev" : "SA";
    tasks.note(project, id, Actor.DEVMAP, "Yêu cầu " + who + " dừng an toàn sau thao tác hiện tại: " + reason);
    if (!waitIdle(key, seconds * 1000L)) {
      live.values().stream().filter(s -> s.project.equals(project) && s.taskId.equals(id) && s.role == role)
          .forEach(s -> provider.cancel(s.token));
      tasks.note(project, id, Actor.DEVMAP, who + " không dừng trong " + seconds + " giây: huỷ phiên");
      waitIdle(key, 10_000L);
    }
    return true;
  }

  /** FR-130 (3): every agent of the ticket stops safely; Dev's work stays uncommitted on disk (committed only when the PMO confirms). */
  private List<String> halt(String project, String id, String reason) {
    int seconds = projects.get(project).config().room().safeStopSeconds();
    stop(project, id, Role.SA, reason, seconds);
    stop(project, id, Role.DEV, reason, seconds);
    return dev.wip(project, id, Actor.DEVMAP);
  }

  private boolean waitIdle(String key, long millis) {
    long end = System.currentTimeMillis() + millis;
    while (busy.contains(key) && System.currentTimeMillis() < end) {
      try {
        Thread.sleep(100);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return !busy.contains(key);
      }
    }
    return !busy.contains(key);
  }

  /** PMO approved the plan (Ready / In dev): Dev implements it on its own; SA verifies by itself when Dev hands over (AIR-03). */
  public ChatMessage implement(String project, String id) {
    Task t = tasks.detail(project, id).task();
    if (t.status() != TaskStatus.READY && t.status() != TaskStatus.IMPLEMENT) {
      throw new IllegalArgumentException("Chỉ triển khai được khi PMO đã chốt giải pháp (Sẵn sàng / Đang triển khai)");
    }
    if (t.repos().isEmpty()) {
      throw new IllegalArgumentException("Ticket chưa có repo nào; SA hoặc PMO chọn repo ở cột phải");
    }
    return submit(project, id, Role.DEV, Mode.ASK, IMPLEMENT, false, null, true);
  }

  /** SA verifies the current code again (group H: the PMO changed code while the ticket waited for result approval). */
  public ChatMessage verify(String project, String id) {
    return submit(project, id, Role.SA, Mode.VERIFY, "", false, null, false);
  }

  /** A new ticket goes to SA right away (PMO ticked "analyse now" on the form); SA moves it New → SA analysis as usual. */
  public ChatMessage analyzeNew(String project, String id) {
    return submit(project, id, Role.SA, Mode.ASK, AUTO_ANALYZE, false, null, true);
  }

  /** Group H "Huỷ": agents stop safely, uncommitted code, documents and branch stay; FR-45 purge runs on the change event. */
  public Task cancel(String project, String id, String reason) {
    refuseClosed(project, id);
    return close(project, id, "PMO huỷ task", TaskStatus.CANCELLED, reason);
  }

  private void refuseClosed(String project, String id) {
    TaskStatus st = tasks.detail(project, id).task().status();
    if (st.isClosed()) {
      throw new IllegalArgumentException("Ticket đã " + st.code());
    }
  }

  /**
   * BR-11: one way to close a ticket by hand. The running sessions stop and none can start until the status has changed; the status
   * change itself settles questions, proposals and flags ({@link TaskService}); code not committed stays as it is and is recorded so the
   * project page can say who left it (BR-13).
   */
  private Task close(String project, String id, String what, TaskStatus to, String reason) {
    String key = project + "/" + id;
    if (!closing.add(key)) {
      throw new IllegalArgumentException("Ticket " + id + " đang được đóng");
    }
    try {
      refusePushing(project, id); // after closing.add: a push started meanwhile sees the closing, or this sees the push
      return remembered(project, new RuntimeStore.Closing(id, to.code(), reason, null), () -> {
        halt(project, id, what);
        return finishClosing(project, id, to, reason);
      });
    } finally {
      closing.remove(key);
    }
  }

  /** BR-11: on disk while it runs, so a start after a crash finishes it ({@link #restore}); done or refused, nothing is left to finish. */
  private Task remembered(String project, RuntimeStore.Closing c, java.util.function.Supplier<Task> work) {
    String key = project + "/" + c.ticket();
    closings.put(key, c);
    save(project);
    try {
      return work.get();
    } finally {
      closings.remove(key);
      save(project);
    }
  }

  private Task finishClosing(String project, String id, TaskStatus to, String reason) {
    Task t = to == TaskStatus.CANCELLED ? tasks.cancel(project, id, reason, Actor.PMO)
        : tasks.forceStatus(project, id, to.code(), reason, Actor.PMO);
    dev.recordLeftCode(project, id);
    return t;
  }

  /** SYNC-09: a push is never cut in half. */
  private void refusePushing(String project, String id) {
    if (dev.pushing(project, id)) {
      throw new IllegalArgumentException("Ticket " + id + " đang push, chờ xong rồi làm lại");
    }
  }

  /** Group H "Tạm dừng": agents stop safely, scheduled runs go, Dev's code stays uncommitted as it is (BR-11); nothing is pushed. */
  public Task pause(String project, String id) {
    TaskStatus from = tasks.detail(project, id).task().status();
    if (!from.isPausable()) {
      throw new IllegalArgumentException("Không tạm dừng được ticket đang " + from.code());
    }
    refusePushing(project, id);
    return remembered(project, new RuntimeStore.Closing(id, TaskStatus.PAUSED.code(), null, null), () -> {
      halt(project, id, "PMO tạm dừng task");
      dropSchedules(project, id);
      return tasks.pause(project, id, Actor.PMO);
    });
  }

  /**
   * PMO "Kết thúc task": the ticket is Done at once (reason required, no gate, nothing committed or pushed); then SA reads the ticket's
   * code against spec.json / plan.md and only leaves suggestions (BR-14). -Ddevmap.agent.review-after-finish=false skips that review.
   */
  public Task finish(String project, String id, String reason) {
    if (reason == null || reason.isBlank()) {
      throw new IllegalArgumentException("Chưa ghi lý do đổi trạng thái");
    }
    if (tasks.detail(project, id).task().status() == TaskStatus.DONE) {
      throw new IllegalArgumentException("Ticket đã done");
    }
    Task t = close(project, id, "PMO kết thúc task", TaskStatus.DONE, reason);
    if (!t.repos().isEmpty()) {
      dev.writeChanges(project, id);
      if (env.getProperty("devmap.agent.review-after-finish", Boolean.class, true) && overBudget(project, id) == null) {
        submit(project, id, Role.SA, Mode.REVIEW, FINISH_REVIEW, false, null, false);
      }
    }
    return t;
  }

  /** What closing the ticket now would leave behind, for the confirmation box (BR-12). */
  public record CloseCheck(int questions, int proposals, List<TicketGitService.LeftCode> uncommitted, String gate, boolean running,
      boolean pushed) {
  }

  public CloseCheck closeCheck(String project, String id) {
    TaskService.Detail d = tasks.detail(project, id);
    List<RepoView> code = dev.view(project, id).repos();
    return new CloseCheck(d.questions().size(), d.task().flags().openProposals(), code.stream().filter(r -> !r.uncommitted().isEmpty())
        .map(r -> new TicketGitService.LeftCode(r.repo(), r.branch(), List.of(id), r.uncommitted().size())).toList(),
        TicketGitService.worst(code), busy(project, id), !code.isEmpty() && code.stream().allMatch(r -> r.uncommitted().isEmpty()
            && (r.commits().isEmpty() || r.pushedHead() != null && r.pushedHead().equals(r.head()))));
  }

  /**
   * Group H "Tiếp tục": back where it was. IMPLEMENT: Dev pulls the base branch (prepare) and goes on from the code on disk; ANALYSIS:
   * SA goes on; VERIFY: SA verifies again. Other states wait for the PMO or the queue as before.
   */
  public Task resume(String project, String id) {
    tasks.resume(project, id, Actor.PMO);
    Task t = recheck(project, id);
    if (tasks.questions(project, id).isEmpty() && afterAnswers(project, id) == null) { // else the PMO answers first (SYNC-48)
      restart(project, id, t, RESUME_DEV, RESUME_SA);
    }
    return t;
  }

  /** BR-11 "Kiểm tra lại": flags whose cause is gone, or that only the next run can tell, clear; that run raises them again if not. */
  private Task recheck(String project, String id) {
    dev.recheckBlocks(project, id);
    return tasks.flags(project, id, f -> f.withAgentError(null).withEnvUnavailable(null), Actor.DEVMAP,
        "Kiểm tra lại cờ chặn khi ticket chạy tiếp");
  }

  /** Group H "Khôi phục": CANCELLED → ANALYSIS and SA picks the ticket up again from its documents. */
  public Task restore(String project, String id) {
    Task t = tasks.restoreCancelled(project, id, Actor.PMO);
    submit(project, id, Role.SA, Mode.ASK, RESUME_SA, false, null, false);
    return t;
  }

  /**
   * Group B / FR-106: "Không chốt" or "Không đồng ý" with the PMO's feedback; DevMap routes it and the right agent starts with the
   * feedback as its question: SA analyses again, or Dev fixes the code.
   */
  public Task reject(String project, String id, String feedback) {
    requireIdle(project, id);
    Task t = tasks.reject(project, id, feedback, Actor.PMO);
    startOnFeedback(project, id, t);
    return t;
  }

  /** FR-106 "Đổi": the other agent gets the feedback; the one that started on the wrong route stops safely first. */
  public Task reroute(String project, String id) {
    halt(project, id, "PMO đổi phân loại góp ý");
    Task t = tasks.reroute(project, id, Actor.PMO);
    startOnFeedback(project, id, t);
    return t;
  }

  /**
   * FR-248 "Code rườm rà": the result is right, the code is not plain enough. Back to IMPLEMENT and the simplify step runs on the PMO's
   * reason; when it cannot make the code smaller, Dev gets the same feedback.
   */
  public Task verbose(String project, String id, List<String> reasons, String location, String note) {
    requireIdle(project, id);
    Task t = tasks.rejectVerbose(project, id, reasons, location, note, Actor.PMO);
    if (projects.get(project).config().cleanCode().enabled()) {
      submit(project, id, Role.DEV, Mode.SIMPLIFY, t.feedback().text(), false, null, false);
    } else {
      startOnFeedback(project, id, t);
    }
    return t;
  }

  private void startOnFeedback(String project, String id, Task t) {
    Task.Feedback f = t.feedback();
    String head = (f.from() == TaskStatus.WAIT_APPROVAL ? "PMO không chốt giải pháp" : "PMO không đồng ý kết quả") + ". Góp ý: "
        + f.text() + "\n\n";
    if (t.assist()) {
      submit(project, id, Role.SA, Mode.ASK, head + ASSIST_FEEDBACK, false, null, false);
    } else if (t.status() == TaskStatus.IMPLEMENT) {
      submit(project, id, Role.DEV, Mode.ASK, head + FIX_ON_FEEDBACK, false, null, false);
    } else {
      submit(project, id, Role.SA, Mode.ASK, head + (f.from() == TaskStatus.WAIT_APPROVAL ? REVISE : REANALYZE), false, null, false);
    }
  }

  static final String ASSIST_FEEDBACK = "Sửa tài liệu theo góp ý bằng write_output (ghi lại cùng tên file), giữ phần PMO không nhắc tới.";

  /**
   * FR-102 / group H "Đổi mức rủi ro" by the PMO. Raising a LIGHT ticket that skipped the solution gate while READY or IMPLEMENT
   * sends it to WAIT_APPROVAL; Dev stops safely and its work stays uncommitted.
   */
  public Task setRisk(String project, String id, String level) {
    Task t = tasks.detail(project, id).task();
    RiskLevel to = RiskLevel.parse(level == null ? "" : level);
    if (t.riskLevel() == RiskLevel.LIGHT && to != RiskLevel.LIGHT && t.approvalRound() == 0 && t.status() == TaskStatus.IMPLEMENT) {
      halt(project, id, "PMO nâng mức rủi ro, phải chốt giải pháp");
    }
    return tasks.setRisk(project, id, level, null, Actor.PMO);
  }


  /** D-72: no agent is started; the PMO resumes with the usual buttons (chat, Dev triển khai) once the status is right. */
  public Task forceStatus(String project, String id, String to, String reason) {
    return forceStatus(project, id, to, reason, null);
  }

  /** keepQuestions: what the PMO chose for the open questions, null = not asked yet (refused while there are any). */
  public Task forceStatus(String project, String id, String to, String reason, Boolean keepQuestions) {
    TaskStatus target = TaskStatus.parse(to);
    if (reason == null || reason.isBlank()) {
      throw new IllegalArgumentException("Chưa ghi lý do đổi trạng thái");
    }
    if (target.isClosed()) {
      refuseSame(project, id, target);
      return close(project, id, "PMO đổi trạng thái bằng tay", target, reason);
    }
    refusePushing(project, id);
    refuseSame(project, id, target);
    int open = tasks.questions(project, id).size();
    if (open > 0 && keepQuestions == null) {
      throw new IllegalArgumentException("Còn " + open + " câu hỏi chờ bạn: chọn giữ hay đóng trước khi đổi trạng thái");
    }
    return remembered(project, new RuntimeStore.Closing(id, target.code(), reason, keepQuestions), () -> {
      halt(project, id, "PMO đổi trạng thái bằng tay");
      dropSchedules(project, id);
      return move(project, id, target, reason, keepQuestions);
    });
  }

  private Task move(String project, String id, TaskStatus to, String reason, Boolean keepQuestions) {
    tasks.forceStatus(project, id, to.code(), reason, keepQuestions, Actor.PMO);
    return recheck(project, id);
  }

  /** The rest of a change of status that DevMap was stopped in; the sessions it would have stopped are gone already. */
  private void finishMove(String project, RuntimeStore.Closing c) {
    TaskStatus to = TaskStatus.parse(c.to());
    TaskStatus at = tasks.detail(project, c.ticket()).task().status();
    if (at.isClosed() || at == to) {
      return;
    }
    tasks.note(project, c.ticket(), Actor.DEVMAP, to.isClosed() ? "DevMap tắt giữa lúc đóng ticket: đóng nốt"
        : "DevMap tắt giữa lúc đổi trạng thái sang " + to.code() + ": làm nốt");
    if (to.isClosed()) {
      finishClosing(project, c.ticket(), to, c.reason());
    } else if (c.reason() == null) {
      tasks.pause(project, c.ticket(), Actor.PMO);
    } else {
      move(project, c.ticket(), to, c.reason(), c.keepQuestions());
    }
  }

  private void refuseSame(String project, String id, TaskStatus target) {
    if (tasks.detail(project, id).task().status() == target) {
      throw new IllegalArgumentException("Ticket đã ở " + target.code());
    }
  }

  /**
   * PMO moves a ticket by hand. Any move back to SA analysis starts SA right away, so the ticket never sits in "SA phân tích" with no
   * session; after approval (D-68) SA writes a new plan. It must not pull the plan from under a running Dev or SA.
   */
  public Task transition(String project, String id, String to) {
    TaskStatus from = tasks.detail(project, id).task().status();
    boolean toSa = from != TaskStatus.NEW && TaskStatus.parse(to) == TaskStatus.ANALYSIS;
    if (toSa) {
      requireIdle(project, id);
    }
    Task moved = tasks.transition(project, id, to, Actor.PMO);
    if (toSa) {
      submit(project, id, Role.SA, Mode.ASK, from.isReanalysis(TaskStatus.ANALYSIS) ? REANALYZE : REVISE, false, null, true);
    }
    return moved;
  }

  public void requireIdle(String project, String id) {
    if (busy(project, id)) {
      throw new IllegalArgumentException("Agent đang chạy cho " + id + "; dừng hoặc chờ phiên này xong");
    }
  }

  private final Map<String, Integer> retries = new java.util.concurrent.ConcurrentHashMap<>();

  // ---------------------------------------------------------------- what survives a restart (BR-06)

  /** Mirrors this project's queue run, schedules, retry counts and closings to disk. */
  private void save(String project) {
    String prefix = project + "/";
    synchronized (runtime) {
      Map<String, Integer> counts = new java.util.TreeMap<>();
      retries.forEach((k, n) -> {
        if (k.startsWith(prefix)) {
          counts.put(k.substring(prefix.length()), n);
        }
      });
      String current = queueRuns.get(project);
      runtime.write(project, new RuntimeStore.State(new RuntimeStore.QueueRun(current != null, autoQueue.contains(project),
          current == null ? "" : current, current == null ? List.of() : queueSkipped.getOrDefault(project, Set.of()).stream().sorted()
              .toList()),
          waits.entrySet().stream().filter(e -> e.getKey().startsWith(prefix)).map(Map.Entry::getValue)
              .sorted(java.util.Comparator.comparingLong(RuntimeStore.Wait::at)).toList(), counts,
          closings.entrySet().stream().filter(e -> e.getKey().startsWith(prefix)).map(Map.Entry::getValue).toList()));
    }
    events.publishEvent(new QueueChanged(project));
  }

  /**
   * After a restart, before anything else starts: finishes the changes of status it cut (SYNC-44), marks the sessions it cut as ended
   * (SYNC-42), takes the schedules and the queue back. Nothing starts yet: {@link #goOn} does that.
   */
  public void restore(String project) {
    RuntimeStore.State st = runtime.read(project);
    for (RuntimeStore.Closing c : st.closing()) {
      try {
        finishMove(project, c);
      } catch (RuntimeException e) {
        // ticket gone
      }
    }
    interrupted(project);
    Set<String> moved = st.closing().stream().map(RuntimeStore.Closing::ticket).collect(java.util.stream.Collectors.toSet());
    st.retries().forEach((k, n) -> {
      if (!moved.contains(k.substring(0, k.lastIndexOf('/')))) {
        retries.put(project + "/" + k, n);
      }
    });
    List<RuntimeStore.Wait> alive = st.waits().stream().filter(w -> !moved.contains(w.ticket())).filter(w -> {
      try {
        TaskStatus s = tasks.detail(project, w.ticket()).task().status();
        return !s.isClosed() && s != TaskStatus.PAUSED;
      } catch (RuntimeException e) {
        return false;
      }
    }).toList();
    alive.forEach(w -> waits.putIfAbsent(w.key(project), w));
    if (st.queue().on()) {
      queueRuns.put(project, st.queue().current());
      queueSkipped.computeIfAbsent(project, k -> ConcurrentHashMap.newKeySet()).addAll(st.queue().skipped());
      if (st.queue().auto()) {
        autoQueue.add(project);
      }
    }
    save(project);
  }

  /** Second half of {@link #restore}: schedules keep their times, one that has passed runs once (SYNC-43); the queue goes on. */
  public void goOn(String project) {
    List.copyOf(waits.entrySet()).stream().filter(e -> e.getKey().startsWith(project + "/")).forEach(e -> arm(project, e.getValue()));
    if (queueRuns.containsKey(project)) {
      resumeQueue(project, queueRuns.get(project));
    }
  }

  /** The ticket was closed elsewhere: sessions end, schedules go. */
  public void letGo(String project, String id) {
    dropSchedules(project, id);
    if (busy(project, id)) {
      halt(project, id, "Ticket đã đóng ở máy khác");
    }
  }

  /** The ticket the queue was working on goes on where it stopped; without one the queue just takes the next. */
  private void resumeQueue(String project, String current) {
    try {
      boolean cut = !current.isEmpty() && !busy(project, current) && scheduled(project, current) == null
          && tasks.questions(project, current).isEmpty();
      Task t = cut ? tasks.detail(project, current).task() : null;
      if (cut && t.status() == TaskStatus.IMPLEMENT && t.flags().blocking().isEmpty()) {
        tasks.note(project, current, Actor.DEVMAP, "DevMap khởi động lại: Dev làm tiếp ticket đang dở trong hàng đợi");
        submit(project, current, Role.DEV, Mode.ASK, RESTARTED_DEV, false, null, false);
      } else if (cut && t.status() == TaskStatus.VERIFY) {
        startVerify(project, current);
      }
    } catch (RuntimeException e) {
      // it shows as standing still (INV-6); the queue goes on
    }
    nextInQueue(project);
  }

  /** Room messages still "running" have no session behind them any more. */
  private void interrupted(String project) {
    for (TaskRepository.Stored s : tasks.stored(project)) {
      if (s.task().dormant() || busy(project, s.task().id())) {
        continue;
      }
      synchronized (this) {
        List<ChatMessage> all = new ArrayList<>(chats.read(s.folder()));
        List<Integer> cut = all.stream().filter(m -> "running".equals(m.state())).map(ChatMessage::id).toList();
        if (cut.isEmpty()) {
          continue;
        }
        all.replaceAll(m -> cut.contains(m.id()) ? cut(m) : m);
        chats.write(s.folder(), all);
        tasks.note(project, s.task().id(), Actor.DEVMAP, "DevMap khởi động lại: phiên #" + cut + " đã bị ngắt");
      }
    }
  }

  private static ChatMessage cut(ChatMessage m) {
    return m.with(m.text().isBlank() ? "Phiên agent bị ngắt (DevMap đã khởi động lại)" : m.text(), m.steps(), m.usage(), "error",
        m.heads());
  }

  /** BR-11: nothing of the ticket runs again by itself. */
  public void dropSchedules(String project, String id) {
    boolean changed = false;
    for (Role r : Role.values()) {
      String key = key(project, id, r);
      changed |= retries.remove(key) != null | waits.remove(key) != null;
    }
    if (changed) {
      save(project);
    }
  }

  /**
   * Section 9: a DEEP ticket's verification runs on room.verify_model when the project set one. Otherwise FR-153: docs.models by role
   * · step or sync.KIND (null = Claude Code's default, the strong model).
   */
  private String model(String project, String id, Mode mode, String step) {
    String m = projects.get(project).config().room().verifyModel();
    if (mode == Mode.VERIFY && !m.isBlank() && tasks.detail(project, id).task().riskLevel() == RiskLevel.DEEP) {
      return m;
    }
    return projects.get(project).config().docs().model(step);
  }

  /** FR-149: hash of each static system-prompt part of the last call per project and role. */
  private final Map<String, Map<String, String>> lastStatic = new java.util.concurrent.ConcurrentHashMap<>();

  /** FR-149: a static part that differs from the previous call is why the prompt cache missed; the token log names it. */
  private void staticChanges(String project, Role role, ContextBuilder.Context ctx) {
    Map<String, String> now = new java.util.TreeMap<>();
    ctx.sent().forEach((k, v) -> {
      if (k.startsWith("system:")) {
        now.put(k, v);
      }
    });
    Map<String, String> before = lastStatic.put(project + "/" + role, now);
    if (before != null) {
      now.forEach((k, v) -> {
        if (!v.equals(before.get(k))) {
          ctx.parts().put("static-changed:" + k, 0);
        }
      });
    }
  }

  private static String key(String project, String id, Role role) {
    return project + "/" + id + "/" + role.name();
  }

  private ChatMessage submit(String project, String id, Role role, Mode mode, String question, boolean fullScan, Trigger trigger,
      boolean withPmo) {
    return submit(project, id, role, mode, question, fullScan, trigger, withPmo, Access.WRITE);
  }

  /**
   * WRITE: refused while another session holds the ticket; BESIDE: a message of the PMO that is still worth answering then (INV-3: it only
   * reads); ANSWER: only reads and answers in any case (BR-40).
   */
  private enum Access { WRITE, BESIDE, ANSWER }

  private ChatMessage submit(String project, String id, Role role, Mode mode, String question, boolean fullScan, Trigger trigger,
      boolean withPmo, Access access) {
    refuseOverBudget(project, id);
    if (held) { // SD-23: kept like a schedule, so it starts after the update (or when the PMO calls it off)
      if (access != Access.ANSWER && trigger == null) {
        RuntimeStore.Wait w = new RuntimeStore.Wait(UUID.randomUUID().toString(), id, role, RuntimeStore.RETRY, inSeconds(0), mode,
            question, fullScan, false);
        waits.put(w.key(project), w);
        save(project);
      }
      throw new IllegalArgumentException("devmap đang chờ rảnh để cập nhật, chưa mở phiên mới"
          + (access == Access.ANSWER ? "" : "; phiên này tự chạy sau khi cập nhật"));
    }
    if (access != Access.ANSWER && environment != null && role == Role.DEV && mode == Mode.ASK) { // BR-29: not at the gate
      TaskStatus st = tasks.detail(project, id).task().status();
      String missing = st == TaskStatus.READY || st == TaskStatus.IMPLEMENT ? environment.before(project, id) : null;
      if (missing != null) {
        throw new IllegalArgumentException(missing + ". Xem thẻ Việc cần bạn trên ticket");
      }
    }
    String key = key(project, id, role);
    if (!busy.add(key)) {
      throw new IllegalArgumentException("Agent " + role + " đang chạy cho " + id + "; chờ phiên này xong");
    }
    if (closing.contains(project + "/" + id)) { // checked after busy.add: close() sees the slot or this sees close()
      busy.remove(key);
      throw new IllegalArgumentException("Ticket " + id + " đang được đóng, không mở phiên mới");
    }
    boolean answerOnly = access == Access.ANSWER;
    Role holder = answerOnly ? null : writers.putIfAbsent(project + "/" + id, role);
    boolean reader = holder != null || answerOnly;
    if (reader && access == Access.WRITE) {
      busy.remove(key);
      throw new IllegalArgumentException("Agent " + holder + " đang chạy cho " + id + "; chờ phiên này xong");
    }
    if (!answerOnly && waits.remove(key) != null) { // any new session (PMO "Chạy tiếp"/"Thử lại", a sync event) replaces a scheduled one
      save(project);
    }
    working.put(project + "/" + id, mode == Mode.VERIFY ? "VERIFY" : role.name());
    since.putIfAbsent(project + "/" + id, now());
    doing.put(key, trigger != null ? trigger.label() : mode == Mode.VERIFY ? "SA đang kiểm chứng diff với yêu cầu"
        : mode == Mode.SIMPLIFY ? "Đang rút gọn code"
        : mode == Mode.REVIEW ? "SA đang rà code sau khi xong"
        : role == Role.SA ? "SA đang trả lời PMO" : "Dev đang làm việc");
    ChatMessage msg;
    TaskStatus startStatus;
    Map<String, Integer> startVersions = new LinkedHashMap<>();
    List<String> startRepos;
    boolean assist;
    String asked = question;
    try {
      Task t = tasks.detail(project, id).task();
      assist = t.assist();
      if (assist && (role == Role.DEV || mode == Mode.VERIFY)) {
        throw new IllegalArgumentException("Ticket này không ra code: chỉ SA trả lời và viết tài liệu");
      }
      asked = assist && CODE_STEPS.contains(question) ? ASSIST_START.get(com.devmap.ticket.Level.of(t)) : question;
      startStatus = t.status();
      startRepos = t.repos();
      for (String doc : List.of(tasks.requirement(project, id), "plan.md")) {
        try {
          startVersions.put(doc, tasks.readDoc(project, id, doc).versions());
        } catch (NoSuchElementException e) {
          startVersions.put(doc, 0);
        }
      }
      String modeName = mode.name().toLowerCase(Locale.ROOT);
      String shownAs = asked;
      synchronized (this) {
        if (withPmo && mode == Mode.ASK) {
          append(project, id, no -> new ChatMessage(no, now(), "PMO", "ask", shownAs, List.of(), List.of(), null, "done", null));
        }
        msg = append(project, id, no -> new ChatMessage(no, now(), role.name(), modeName, "", List.of(),
            List.of(new Step("note", trigger != null ? "Tự kích hoạt: " + trigger.label()
                : "Đang chờ lượt (tối đa số agent chạy cùng lúc)")),
            null, "running", null, null, trigger == null ? null : trigger.eventId()));
      }
      if (trigger != null) {
        tasks.note(project, id, Actor.DEVMAP, "Tự mở phiên " + role + " do sự kiện " + trigger.kind() + " (#" + msg.id() + ")");
      } else if (mode == Mode.SIMPLIFY) {
        tasks.note(project, id, Actor.DEVMAP, "Mở phiên Rút gọn (#" + msg.id() + ")" + (question.isBlank() ? "" : " theo góp ý của PMO"));
      } else if (mode == Mode.REVIEW) {
        tasks.note(project, id, Actor.DEVMAP, "Tự mở phiên SA rà code sau khi xong (#" + msg.id() + "), chỉ đọc");
      } else if (mode == Mode.ASK) {
        tasks.note(project, id, Actor.PMO, "Hỏi " + role + " (câu #" + msg.id() + ")");
      } else {
        tasks.note(project, id, Actor.DEVMAP, "Dev đã xong, tự mở phiên SA kiểm chứng (#" + msg.id() + ")");
      }
    } catch (RuntimeException e) {
      release(project, id, role);
      throw e;
    }
    int no = msg.id();
    String text = asked;
    progress(project, id, no, "running");
    runner.execute(() -> {
      boolean ok = false;
      boolean crashed = false;
      boolean stopped = false;
      try {
        ok = run(project, id, role, mode, text, fullScan, no, trigger, reader, answerOnly);
      } catch (RuntimeException e) {
        crashed = true; // DevMap's own preparation refused (repo, overlap, dependency): not an agent error, nothing to retry
        finish(project, id, no, "Lỗi: " + masker.mask(String.valueOf(e.getMessage())).text(), Usage.ZERO, "error", null);
      } finally {
        settling.merge(project + "/" + id, 1, Integer::sum);
        stopped = stopRequests.containsKey(key);
        release(project, id, role);
      }
      try {
        if (answerOnly) { // a question changes nothing, so nothing follows it; an error shows in its message
          afterSession(project, id, role, mode, stopped);
        } else {
          after(project, id, role, mode, text, fullScan, no, trigger, ok, crashed, stopped, startStatus, startVersions, startRepos);
          if (ok && !stopped) {
            afterAssist(project, id, assist);
          }
        }
      } finally {
        settling.compute(project + "/" + id, (k, n) -> n == null || n <= 1 ? null : n - 1);
        progress(project, id, no, "settled");
      }
    });
    return msg;
  }

  private static final String COST = "Chi phí ticket đã tới mức cảnh báo";

  /**
   * SD-29: a DevMap ticket that reached its cost limit opens no session, whoever asks for it, until the PMO clears the flag; that
   * raises the limit by one more step.
   */
  // ponytail: looked at between sessions; one running session may pass the limit, its cost is only known when it ends
  private void refuseOverBudget(String project, String id) {
    String why = overBudget(project, id);
    if (why == null) {
      return;
    }
    Task t = tasks.detail(project, id).task();
    if (!t.status().isClosed() && t.flags().needsPmo() == null) {
      tasks.flags(project, id, f -> f.withNeedsPmo(why), Actor.DEVMAP, "SD-29 " + why);
    }
    throw new IllegalArgumentException(why);
  }

  /** What to tell the PMO when the ticket reached its limit, else null. */
  private String overBudget(String project, String id) {
    com.devmap.config.SelfConfig self = projects.self(project);
    if (self == null) {
      return null;
    }
    String raised = tasks.detail(project, id).task().checks().get(Task.COST_LIMIT);
    double limit = raised == null ? self.costLimitUsd() : Math.max(Double.parseDouble(raised), self.costLimitUsd());
    double spent = tokens(project, id, null).total().costUsd();
    return spent < limit ? null : String.format(Locale.ROOT, "%s: %.2f / %.2f USD quy đổi. Cho chạy tiếp thì mức tăng thêm %.2f USD", COST,
        spent, limit, self.costLimitUsd());
  }

  /** SD-09: the PMO starts a ticket again that was stuck on a DevMap bug this DevMap has the fix of. */
  private void unblock(String project, String id) {
    Task t = tasks.detail(project, id).task();
    if (t.checks().getOrDefault(Task.DEVMAP_BUG, "").endsWith(" fixed")) {
      tasks.check(project, id, Task.DEVMAP_BUG, null, Actor.PMO);
    }
  }

  /** SD-05: the whole check failed after Dev handed over: Dev fixes it, or the PMO decides when that happened too often. */
  public void fullCheckFailed(String project, String id, String text) {
    halt(project, id, "bộ kiểm đầy đủ không đạt");
    TaskStatus at = tasks.detail(project, id).task().status();
    if (at != TaskStatus.VERIFY && at != TaskStatus.WAIT_CONFIRM) {
      return; // SA or the PMO sent it back meanwhile
    }
    tasks.transition(project, id, TaskStatus.IMPLEMENT.code(), Actor.DEVMAP);
    card(project, id, ChatMessage.Card.notice("important", "Bộ kiểm đầy đủ (mvn verify) không đạt, trả về Dev sửa."));
    int n = 1 + Integer.parseInt(tasks.detail(project, id).task().checks().getOrDefault(FULL_FAILS, "0"));
    tasks.check(project, id, FULL_FAILS, String.valueOf(n), Actor.DEVMAP);
    if (n > projects.get(project).config().room().maxSelfFix()) {
      tasks.flags(project, id, f -> f.withNeedsPmo("Bộ kiểm đầy đủ (mvn verify) không đạt " + n + " lần"), Actor.DEVMAP,
          "SD-05 bộ kiểm đầy đủ không đạt " + n + " lần: chờ PMO");
      return;
    }
    submit(project, id, Role.DEV, Mode.ASK, "Quality gate đạt nhưng bộ kiểm đầy đủ (mvn verify) không đạt. Sửa rồi bàn giao lại.\n\n"
        + text, false, null, false);
  }

  private static final String FULL_FAILS = "self_full_fails";

  /** Sessions DevMap starts by itself on a code ticket; a ticket without code gets its own words instead (BR-41). */
  private static final Set<String> CODE_STEPS = Set.of(AUTO_ANALYZE, REANALYZE, REVISE, RESUME_SA, STALLED_SA, RETRY_SA);
  static final Map<com.devmap.ticket.Level, String> ASSIST_START = Map.of(
      com.devmap.ticket.Level.ASK, "Trả lời câu hỏi của PMO trong spec.json, ngay trong câu trả lời cuối. Không ghi tài liệu.",
      com.devmap.ticket.Level.DOC, "Viết tài liệu PMO yêu cầu trong spec.json bằng write_output. Đã có bản đang dở thì viết "
          + "tiếp từ bản đó.",
      com.devmap.ticket.Level.SCAN, "Quét dự án theo yêu cầu trong spec.json và ghi kết quả bằng write_output. Đã có phần đang dở thì làm "
          + "tiếp phần chưa đọc.");

  /** BR-41: what a finished session means for work without code. wasAssist: the flow when the session started. */
  private void afterAssist(String project, String id, boolean wasAssist) {
    try {
      Task t = tasks.detail(project, id).task();
      if (t.status() != TaskStatus.ANALYSIS || busy(project, id) || !tasks.questions(project, id).isEmpty()) {
        return;
      }
      if (!t.assist()) {
        if (wasAssist) { // SA found out that it needs code
          submit(project, id, Role.SA, Mode.ASK, AUTO_ANALYZE, false, null, false);
        }
      } else if (com.devmap.ticket.Level.of(t) == com.devmap.ticket.Level.ASK) {
        tasks.transition(project, id, TaskStatus.DONE.code(), Actor.DEVMAP);
      } else if (scanned(project, t) || t.checks().containsKey(TaskService.OUTPUT_NEW)) {
        tasks.transition(project, id, TaskStatus.WAIT_CONFIRM.code(), Actor.DEVMAP);
      } else if (!wasAssist) {
        submit(project, id, Role.SA, Mode.ASK, AUTO_ANALYZE, false, null, false);
      }
    } catch (RuntimeException e) {
      tasks.note(project, id, Actor.DEVMAP, "Không tự chuyển tiếp ticket không code: " + e.getMessage());
    }
  }

  /** BR-43: a scan always leaves the page saying what was read and what was not, written by DevMap from the files really opened. */
  private boolean scanned(String project, Task t) {
    if (knowledge == null || com.devmap.ticket.Level.of(t) != com.devmap.ticket.Level.SCAN
        || !knowledge.scans().touched(project, t.id())) {
      return false;
    }
    outputs.write(project, t.id(), "pham-vi-quet.md", knowledge.scans().report(project), Actor.DEVMAP);
    return tasks.detail(project, t.id()).task().checks().containsKey(TaskService.OUTPUT_NEW);
  }

  private com.devmap.knowledge.KnowledgeService knowledge;
  private com.devmap.ticket.OutputService outputs;

  @Autowired(required = false)
  void knowledge(com.devmap.knowledge.KnowledgeService service, com.devmap.ticket.OutputService out) {
    this.knowledge = service;
    this.outputs = out;
  }

  /** BR-36: the PMO changes the level: between code levels as before, to or from work without code the right session starts again. */
  public Task setLevel(String project, String id, String level) {
    Task t = tasks.detail(project, id).task();
    com.devmap.ticket.Level to = com.devmap.ticket.Level.parse(level);
    if (!to.assist() && !t.assist()) {
      setRisk(project, id, level);
      return tasks.setLevel(project, id, level, null, Actor.PMO);
    }
    if (to == com.devmap.ticket.Level.of(t)) {
      return t;
    }
    Task moved = tasks.setLevel(project, id, level, null, Actor.PMO); // refused before any session is stopped
    if (busy(project, id)) {
      halt(project, id, "PMO đổi mức sang " + to.label());
    }
    if (moved.status() == TaskStatus.ANALYSIS) {
      submit(project, id, Role.SA, Mode.ASK, AUTO_ANALYZE, false, null, false);
    }
    return tasks.detail(project, id).task();
  }

  /**
   * After Dev handed over: SA verifies, except a small change DevMap can judge itself (BRD §9.1). The gate must have run for real: a waived
   * gate or a skipped step always gets the SA session (BR-39), and so does a change with an open lesson.
   */
  private void startVerify(String project, String id) {
    Task t = tasks.detail(project, id).task();
    boolean sa = t.riskLevel() != RiskLevel.LIGHT || env.getProperty("devmap.agent.verify-small-fix", Boolean.class, false)
        || t.checks().containsKey(Task.GATE_UNCHECKED) || t.checks().containsKey("lesson_needed") || !t.flags().skippedSteps().isEmpty()
        || !dev.gatePassed(project, id);
    if (!sa) {
      List<String> doubts;
      try {
        doubts = tools.autoVerify(project, id);
      } catch (RuntimeException e) {
        doubts = List.of(String.valueOf(e.getMessage()));
      }
      if (doubts.isEmpty()) {
        tasks.note(project, id, Actor.DEVMAP, "Sửa nhỏ: DevMap kiểm tự động đạt, không mở phiên SA");
        tasks.transition(project, id, TaskStatus.WAIT_CONFIRM.code(), Actor.DEVMAP);
        return;
      }
      tasks.note(project, id, Actor.DEVMAP, "Sửa nhỏ nhưng DevMap không tự kết luận được, SA kiểm chứng: "
          + clip(String.join("; ", doubts), 300));
    }
    submit(project, id, Role.SA, Mode.VERIFY, "", false, null, false);
  }

  private void release(String project, String id, Role role) {
    String key = key(project, id, role);
    writers.remove(project + "/" + id, role);
    busy.remove(key);
    doing.remove(key);
    stopRequests.remove(key);
    if (!busy(project, id)) {
      working.remove(project + "/" + id);
      since.remove(project + "/" + id);
    }
  }

  /** What follows a session, in this order: the sync lane, the simplify step, verification, answers, the queue, a retry. */
  private void after(String project, String id, Role role, Mode mode, String question, boolean fullScan, int no, Trigger trigger,
      boolean ok, boolean crashed, boolean stopped, TaskStatus startStatus, Map<String, Integer> startVersions, List<String> startRepos) {
    {
      // before SessionEnded: the sync lane must already see the wait, or it starts the next session on the empty account
      boolean waiting = !ok && !crashed && !stopped && waitForQuota(project, id, role, mode, question, fullScan, no, trigger);
      events.publishEvent(new SessionEnded(project, id, role.name(), mode.name(), trigger == null ? null : trigger.eventId(), no, ok,
          waiting, startStatus, Map.copyOf(startVersions), startRepos));
      if (mode == Mode.SIMPLIFY && !waiting && !stopped) {
        afterSimplify(project, id, question, crashed);
      }
      afterSession(project, id, role, mode, stopped);
      if (mode != Mode.SIMPLIFY && trigger == null && !crashed && !stopped && !waiting) {
        retryOrBlock(project, id, role, mode, question, fullScan, ok, no);
      }
    }
  }

  /**
   * AC-57 / FR-108 agent_error: a session the agent itself failed (error, lost connection; quota: waitForQuota) runs again after
   * room.agent_retry_seconds (default 1 and 5 minutes); only when those are spent the ticket gets the blocking flag (FR-110).
   * A session that works again clears the flag. Sessions of sync events are retried by their event, not here.
   */
  private void retryOrBlock(String project, String id, Role role, Mode mode, String question, boolean fullScan, boolean ok, int no) {
    String key = key(project, id, role);
    try {
      if (tasks.detail(project, id).task().status().isClosed()) {
        return; // BR-11: nothing runs again by itself on a closed ticket, and nothing reminds the PMO of it
      }
      if (ok) {
        if (retries.remove(key) != null | waits.remove(key) != null) {
          save(project);
        }
        if (tasks.detail(project, id).task().flags().agentError() != null) {
          tasks.clearFlag(project, id, "agent_error", Actor.DEVMAP);
        }
        return;
      }
      String last = messageText(project, id, no);
      List<Integer> delays = projects.get(project).config().room().agentRetrySeconds();
      int n = retries.merge(key, 1, Integer::sum);
      if (n <= delays.size()) {
        int seconds = delays.get(n - 1);
        tasks.note(project, id, Actor.DEVMAP, (role == Role.DEV ? "Dev" : "SA") + " lỗi (#" + no + "), tự thử lại lần " + n + "/"
            + delays.size() + " sau " + seconds + " giây");
        schedule(project, new RuntimeStore.Wait(UUID.randomUUID().toString(), id, role, RuntimeStore.RETRY, inSeconds(seconds), mode,
            question, fullScan, false));
        return;
      }
      retries.remove(key);
      save(project);
      String why = (role == Role.DEV ? "Dev" : "SA") + " lỗi sau " + delays.size() + " lần tự thử lại: " + clip(last, 300);
      tasks.block(project, id, "agent_error", why);
      card(project, id, ChatMessage.Card.notice("important", why + "\n\nChọn \"Thử lại\" hoặc \"Tạm dừng task\"."));
    } catch (RuntimeException e) {
      // ticket gone or unreadable: nothing to retry
    }
  }

  /** Scheduled runs by session key: a retry, or the reset of the account's usage window. One per role; a new session replaces it. */
  private final Map<String, RuntimeStore.Wait> waits = new ConcurrentHashMap<>();

  private static long inSeconds(long seconds) {
    return java.time.Instant.now().getEpochSecond() + seconds;
  }

  private void schedule(String project, RuntimeStore.Wait w) {
    waits.put(w.key(project), w);
    save(project);
    arm(project, w);
  }

  private void arm(String project, RuntimeStore.Wait w) {
    long seconds = w.at() - java.time.Instant.now().getEpochSecond();
    if (seconds <= 0) {
      fire(project, w);
    } else {
      java.util.concurrent.CompletableFuture.delayedExecutor(seconds, java.util.concurrent.TimeUnit.SECONDS)
          .execute(() -> fire(project, w));
    }
  }

  /** Its time has come. Dropped or replaced meanwhile (closed, paused, a newer session): nothing happens. */
  private void fire(String project, RuntimeStore.Wait w) {
    if (held || !waits.remove(w.key(project), w)) {
      return;
    }
    save(project);
    boolean quotaWait = w.kind().equals(RuntimeStore.QUOTA);
    try {
      TaskStatus st = tasks.detail(project, w.ticket()).task().status();
      if (!w.sync() && !st.isClosed() && st != TaskStatus.PAUSED && (st.isRunning() || w.mode() == Mode.ASK)) {
        if (quotaWait) {
          tasks.note(project, w.ticket(), Actor.DEVMAP, "Hạn mức token đã làm mới, " + (w.role() == Role.DEV ? "Dev" : "SA")
              + " tự tiếp tục");
        }
        submit(project, w.ticket(), w.role(), w.mode(), w.question(), w.fullScan(), null, false);
      }
    } catch (RuntimeException e) {
      tasks.note(project, w.ticket(), Actor.DEVMAP, (quotaWait ? "Không tự tiếp tục được sau khi hết token: "
          : "Không tự thử lại được: ") + e.getMessage());
    }
    if (quotaWait) {
      events.publishEvent(new QuotaReset(project, w.ticket()));
    }
  }

  static final long QUOTA_MARGIN_SECONDS = 60;
  static final long QUOTA_FALLBACK_SECONDS = 1800;
  private static final Pattern QUOTA_TEXT = Pattern.compile(
      "(?i)usage limit|limit reached|hit your (\\S+ ){0,3}limit|rate[ _]?limit|out of (extra )?usage|\\b429\\b");
  private static final Pattern QUOTA_EPOCH = Pattern.compile("\\|(\\d{10})\\b");

  /**
   * Seconds to wait before the agent can run again when the session failed because the account ran out of tokens, -1 when it
   * failed for another reason. Reset time: the epoch Claude Code puts after "|" in the message, else the latest rejected
   * rate-limit window, else QUOTA_FALLBACK_SECONDS; plus a margin so the window has really reset.
   */
  static long quotaWait(String text, java.util.Collection<Quota> windows, long nowEpoch) {
    Long reset = windows.stream().filter(q -> "rejected".equals(q.status()) && q.resetsAt() != null && q.resetsAt() > nowEpoch)
        .map(Quota::resetsAt).max(Long::compare).orElse(null);
    if (text == null || !QUOTA_TEXT.matcher(text).find()) {
      if (reset == null) {
        return -1;
      }
    }
    Matcher m = text == null ? null : QUOTA_EPOCH.matcher(text);
    if (m != null && m.find()) {
      reset = Long.parseLong(m.group(1));
    }
    return reset == null ? QUOTA_FALLBACK_SECONDS : Math.max(0, reset - nowEpoch) + QUOTA_MARGIN_SECONDS;
  }

  private String messageText(String project, String id, int no) {
    return chat(project, id).messages().stream().filter(m -> m.id() == no).map(ChatMessage::text).findFirst().orElse("");
  }

  /** The failed session ran out of tokens: schedules its resume and returns true. False: it failed for another reason. */
  private boolean waitForQuota(String project, String id, Role role, Mode mode, String question, boolean fullScan, int no,
      Trigger trigger) {
    try {
      long wait = quotaWait(messageText(project, id, no), quota.values(), java.time.Instant.now().getEpochSecond());
      if (wait < 0 || tasks.detail(project, id).task().status().isClosed()) {
        return false;
      }
      resumeAfterQuota(project, id, role, mode, question, fullScan, no, wait, trigger != null);
      return true;
    } catch (RuntimeException e) {
      return false; // ticket gone or unreadable
    }
  }

  /**
   * Out of tokens: no retry budget spent and no blocking flag; the same session starts again by itself once the usage window has
   * reset (sync: the session of a sync event, its event is pending again and the lane starts it on QuotaReset).
   * A newer wait, a session that works in between (PMO "Thử lại") or a closed/paused ticket cancels this one.
   */
  private void resumeAfterQuota(String project, String id, Role role, Mode mode, String question, boolean fullScan, int no,
      long seconds, boolean sync) {
    String key = key(project, id, role);
    retries.remove(key);
    String at = LocalDateTime.now().plusSeconds(seconds).format(TIME);
    String who = role == Role.DEV ? "Dev" : "SA";
    tasks.note(project, id, Actor.DEVMAP, who + " hết token (#" + no + "), hẹn tự tiếp tục lúc " + at);
    card(project, id, ChatMessage.Card.notice("info", who + " hết token của tài khoản agent. DevMap hẹn tự tiếp tục lúc " + at
        + " khi hạn mức được làm mới; không cần làm gì thêm."));
    schedule(project, new RuntimeStore.Wait(UUID.randomUUID().toString(), id, role, RuntimeStore.QUOTA, inSeconds(seconds), mode, question,
        fullScan, sync));
  }

  /**
   * FR-108 "Thử lại" / "Bỏ phụ thuộc" / "để Dev thử lại": the PMO clears a blocking flag and the ticket goes on where it stopped
   * (FR-109): the agent of its current step starts again.
   */
  public Task clearFlag(String project, String id, String flag) {
    unblock(project, id);
    String why = tasks.detail(project, id).task().flags().needsPmo();
    if (flag.equals("needs_pmo") && why != null && why.startsWith(COST)) { // SD-29: the PMO allows one more step
      tasks.check(project, id, Task.COST_LIMIT, String.format(Locale.ROOT, "%.2f",
          tokens(project, id, null).total().costUsd() + projects.self(project).costLimitUsd()), Actor.PMO);
    }
    Task t = tasks.clearFlag(project, id, flag, Actor.PMO);
    if (!flag.equals("depends_on") && !busy(project, id)) {
      restart(project, id, t, RETRY_DEV, RETRY_SA);
    }
    return t;
  }

  /** FR-32: the PMO approved scope files on the card; the agent of the current step goes on (gate) unless one already runs. */
  public void continueAfterApproval(String project, String id, String repo, List<String> files) {
    if (!busy(project, id)) {
      restart(project, id, tasks.detail(project, id).task(), "PMO đã duyệt " + repo + ": " + files
          + " trên thẻ duyệt của DevMap. Chạy quality gate rồi làm tiếp từ code hiện có.", RETRY_SA);
    }
  }

  /** FR-32: the PMO approves every waiting file of the ticket at once; Dev goes on when the ticket is still in the Dev step. */
  public Task approveScope(String project, String id) {
    Task t = tasks.detail(project, id).task();
    List<String> all = new ArrayList<>();
    for (String repo : t.repos()) {
      TicketGitService.ScopeCheck check;
      try {
        check = dev.checkScope(project, id, repo);
      } catch (java.util.NoSuchElementException e) {
        continue; // no branch in this repo
      }
      if (!check.needApproval().isEmpty()) {
        dev.approve(project, id, repo, check.needApproval(), Actor.PMO);
        check.needApproval().forEach(f -> all.add(repo + "/" + f));
      }
    }
    if (all.isEmpty()) {
      throw new IllegalArgumentException("Không còn file nào chờ duyệt");
    }
    if (t.status() == TaskStatus.IMPLEMENT) {
      continueAfterApproval(project, id, String.join(", ", t.repos()), all);
    }
    return tasks.detail(project, id).task();
  }

  /** AC-58 "Bỏ qua bước này": the step no longer counts, verify.md lists it, Dev runs the gate again. */
  public Task skipStep(String project, String id, String step) {
    Task t = tasks.skipStep(project, id, step, Actor.PMO);
    if (!busy(project, id)) {
      restart(project, id, t, RETRY_DEV, RETRY_SA);
    }
    return t;
  }

  /**
   * FR-211 "Chạy tiếp" for a stalled ticket (AI step, no session, nothing queued): the agent of its current step starts again from
   * the documents and the code on disk.
   */
  public Task continueWork(String project, String id) {
    requireIdle(project, id);
    unblock(project, id);
    Task t = tasks.detail(project, id).task();
    restart(project, id, t, STALLED_DEV, STALLED_SA);
    return t;
  }

  /** The agent of the ticket's current step starts again; gates and the queue wait as they are. */
  private void restart(String project, String id, Task t, String devQuestion, String saQuestion) {
    switch (t.status()) {
      case IMPLEMENT -> submit(project, id, Role.DEV, Mode.ASK, devQuestion, false, null, false);
      case NEW, ANALYSIS -> submit(project, id, Role.SA, Mode.ASK, saQuestion, false, null, false);
      case VERIFY -> startVerify(project, id);
      default -> {
        // waits for the PMO (gates) or for its turn in the queue
      }
    }
  }

  /** FR-131: the step of a call, e.g. "ask/analysis", "verify/verify", "sync/proposal" (mode, then status at start or event kind). */
  static String step(Mode mode, Trigger trigger, TaskStatus status) {
    return mode.name().toLowerCase(java.util.Locale.ROOT) + "/" + (trigger != null ? trigger.kind() : status.code());
  }

  private boolean run(String project, String id, Role role, Mode mode, String question, boolean fullScan, int no, Trigger trigger,
      boolean reader, boolean answerOnly) {
    TaskStatus statusAtStart = tasks.detail(project, id).task().status();
    if (role == Role.DEV && !reader) {
      step(project, id, no, new Step("note", "Đang chuẩn bị repo (nếu quality gate đang chạy thì chờ gate xong)"));
    }
    // the automatic simplify step works on exactly the code the gate passed; the PMO's own request comes later, on a newer base
    List<String> notes = answerOnly ? List.of("PMO chỉ hỏi: trả lời ngắn gọn, đúng câu hỏi. Phiên này chỉ đọc, không ghi tài liệu, không "
        + "sửa code, không đổi trạng thái")
        : reader ? List.of("Một phiên khác đang làm việc trên ticket này: phiên này chỉ đọc và trả lời, không ghi tài "
        + "liệu, không sửa code, không đổi trạng thái")
        : mode == Mode.SIMPLIFY && question.isBlank() ? List.of() : prepare(project, id, role, fullScan);
    if (mode == Mode.SIMPLIFY && !dev.gatePassed(project, id)) {
      dev.gate(project, id, Actor.DEVMAP);
      if (!dev.gatePassed(project, id)) {
        throw new IllegalStateException("Quality gate không đạt trên code hiện tại, chưa rút gọn được; Dev sửa trước");
      }
    }
    notes.forEach(n -> step(project, id, no, new Step("note", n)));
    ContextBuilder.Context ctx = mode == Mode.SIMPLIFY ? context.buildSimplify(project, id, question, notes, no)
        : trigger == null && tasks.detail(project, id).task().assist() ? context.buildAssist(project, id, mode, question, notes, no)
        : trigger == null ? context.build(project, id, role, mode, question, notes, no)
        : context.buildSync(project, id, role, trigger, notes, no);
    Path dir = sessions.resolve(project).resolve(id);
    AgentSession s = new AgentSession(UUID.randomUUID().toString(), project, id, role, mode, no, dir.resolve(String.valueOf(no)),
        dir.resolve(no + ".log"), trigger == null ? null : trigger.eventId());
    s.reader = reader;
    s.answerOnly = answerOnly;
    s.stop = stopRequests.get(key(project, id, role));
    s.sent.putAll(ctx.sent());
    staticChanges(project, role, ctx);
    chats.log(s.log, "# Đầu vào phiên #" + no + " (" + role + ", " + mode + ") – " + now() + "\n\n## System prompt (tĩnh, cache)\n\n"
        + ctx.system() + "\n\n## Prompt\n\n" + ctx.prompt() + "\n\n## Kết quả công cụ\n\n");
    update(project, id, no, m -> new ChatMessage(m.id(), m.at(), m.from(), m.mode(), m.text(), ctx.files(), m.steps(), m.usage(),
        m.state(), m.heads()));
    live.put(s.token, s);
    AgentProvider.Result result;
    try {
      Files.createDirectories(s.workDir);
      result = s.stop != null ? new AgentProvider.Result(false, "DevMap đã dừng phiên trước khi bắt đầu: " + s.stop, Usage.ZERO)
          : provider.run(new AgentProvider.Call(ctx.system(), ctx.prompt(),
              s.workDir, mcpUrl(), s.token, model(project, id, mode, ctx.step())),
          e -> {
            if (e.kind().equals("quota")) {
              quota(e.text());
            } else {
              step(project, id, no, new Step(e.kind(), e.text()));
            }
          });
    } catch (java.io.IOException e) {
      result = new AgentProvider.Result(false, "Không tạo được thư mục phiên: " + e.getMessage(), Usage.ZERO);
    } finally {
      live.remove(s.token);
      over.put(s.token, s);
      tools.forget(s);
      if (!chats.deleteTree(s.workDir)) {
        step(project, id, no, new Step("note", "Chưa xoá được thư mục tạm " + s.workDir + " (file đang bị khoá); sẽ dọn khi ticket xong"));
      }
    }
    String answer = masker.mask(result.text(), projects.get(project).config().secrets()).text();
    if (mode == Mode.SIMPLIFY) {
      answer = simplified(project, id, no, s.stop != null ? "phiên bị dừng: " + s.stop : result.ok() ? null : "phiên lỗi", answer);
    } else if (mode == Mode.REVIEW) {
      if (result.ok()) {
        suggestions(project, id, answer);
      }
    } else if (!reader && !s.written.contains("summary.md") && !tasks.detail(project, id).task().assist()) {
      fallbackSummary(project, id, no, question, answer);
    }
    finish(project, id, no, answer, result.usage(), result.ok() ? "done" : "error", role == Role.DEV ? heads(project, id) : null);
    Usage u = result.usage();
    tokenLog.record(Path.of(projects.get(project).dataDir()), id, role.name(), step(mode, trigger, statusAtStart), result,
        ctx.parts(), s.toolTokens);
    tasks.note(project, id, role.actor, (mode == Mode.VERIFY ? "Kiểm chứng"
        : mode == Mode.REVIEW ? "Rà code sau khi xong #" + no : mode == Mode.SIMPLIFY ? "Rút gọn #" + no
        : trigger != null ? "Phiên tự kích hoạt #" + no + " ("
        + trigger.kind() + ")" : "Trả lời câu #" + no) + (result.ok() ? "" : " (lỗi)")
        + ", token vào " + (u.input() + u.cacheRead() + u.cacheWrite()) + " (cache đọc " + u.cacheRead() + "), ra " + u.output());
    return result.ok();
  }

  /** FR-243: DevMap runs the gate again and keeps or undoes the session's work; the room shows which. */
  private String simplified(String project, String id, int no, String failure, String answer) {
    step(project, id, no, new Step("note", "Chạy lại test và cổng gọn trên bản rút gọn"));
    CleanReport.Simplified r = dev.finishSimplify(project, id, failure);
    String result = switch (r.status()) {
      case "accepted" -> "DevMap nhận bản rút gọn: +" + r.before().added() + " → +" + r.after().added() + " dòng, độ phức tạp thêm "
          + r.before().complexity() + " → " + r.after().complexity() + ", test và cổng gọn đạt.";
      case "rejected" -> "DevMap huỷ toàn bộ bản rút gọn, giữ code trước đó: " + r.note() + ".";
      default -> "Không có gì để rút gọn; code giữ nguyên.";
    };
    step(project, id, no, new Step("note", result));
    return answer.isBlank() ? result : answer + "\n\n" + result;
  }

  /**
   * The simplify step is over: SA verifies next. When the PMO asked for it and nothing got smaller, or the gate did not pass before it
   * could start, Dev takes over instead.
   */
  private void afterSimplify(String project, String id, String reason, boolean crashed) {
    try {
      if (tasks.detail(project, id).task().status() != TaskStatus.IMPLEMENT) {
        return;
      }
      CleanReport r = tasks.clean(project, id);
      boolean smaller = !crashed && r != null && r.simplified() != null && r.simplified().status().equals("accepted");
      tasks.check(project, id, TicketGitService.SIMPLIFY, crashed ? null : dev.simplified(project, id), Actor.DEVMAP);
      if (smaller || reason.isBlank() && dev.gatePassed(project, id)) {
        tasks.transition(project, id, TaskStatus.VERIFY.code(), Actor.DEV);
      } else {
        submit(project, id, Role.DEV, Mode.ASK, reason.isBlank() ? RETRY_DEV : "PMO không đồng ý kết quả. Góp ý: " + reason
            + "\n\nPhiên Rút gọn chưa làm code nhỏ hơn được. " + SIMPLER, false, null, false);
      }
    } catch (RuntimeException e) {
      tasks.note(project, id, Actor.DEVMAP, "Không tự chuyển tiếp sau bước rút gọn: " + e.getMessage());
    }
  }

  static final String SIMPLER = "Sửa đúng chỗ PMO nêu cho gọn hơn (dùng lại code có sẵn, bỏ thứ thừa, kể cả test của thứ bị bỏ), hành vi "
      + "không đổi; không bỏ được thì nói rõ vì sao. Chạy quality gate rồi set_status verify.";

  /** AIR-04 / FR-24 / FR-28 / AC-09: what DevMap does before the agent starts. Failures become notes, never silent. */
  private List<String> prepare(String project, String id, Role role, boolean fullScan) {
    List<String> notes = new ArrayList<>();
    Task t = tasks.detail(project, id).task();
    if (role == Role.SA && t.status() == TaskStatus.NEW) {
      tasks.transition(project, id, TaskStatus.ANALYSIS.code(), Actor.SA);
    }
    if (fullScan) {
      GraphService.Report r = graphs.update(project, true);
      notes.add("PMO bật quét toàn bộ cho câu này: đọc " + r.repos().stream().mapToInt(GraphService.RepoReport::parsed).sum()
          + " file, chỉ cập nhật chỉ mục chữ ký trên máy; tự tắt sau câu này");
    } else if (role == Role.SA) {
      try {
        // only the ticket's repos (every repo while SA has picked none): a follow-up question must not refetch the whole project
        GraphService.Report r = graphs.update(project, false, t.repos());
        List<String> moved = r.repos().stream().filter(x -> x.parsed() > 0 || x.removed() > 0 || !x.note().endsWith("đã mới nhất"))
            .map(x -> x.repo() + " " + (x.parsed() > 0 ? "đọc " + x.parsed() + " file" : x.note())).toList();
        notes.add(moved.isEmpty() ? "Chỉ mục " + r.repos().size() + " repo của ticket đã mới nhất theo nhánh nền"
            : "Cập nhật chỉ mục theo git diff: " + moved);
      } catch (IllegalArgumentException e) {
        notes.add(e.getMessage());
      }
    }
    if (role == Role.DEV && !(t.status() == TaskStatus.READY || t.status() == TaskStatus.IMPLEMENT)) {
      notes.add("PMO chưa chốt giải pháp (" + t.status().code() + "): Dev chỉ trả lời và ghi đề xuất, không sửa code (FR-73)");
    } else if (role == Role.DEV) {
      notes.addAll(pmoChanges(project, id));
      Map<String, String> seen = baseSeen(project, id);
      try {
        dev.start(project, id, Actor.DEV);
        List<RepoView> repos = dev.view(project, id).repos();
        notes.add("Pull nhánh nền mới nhất vào repo của service: " + repos.stream()
            .map(r -> r.repo() + "@" + (r.baseCommit() == null ? "-" : r.baseCommit().substring(0, 8))).toList());
        notes.addAll(baseUpdates(repos, seen));
      } catch (IllegalArgumentException | IllegalStateException e) {
        Task now = tasks.detail(project, id).task();
        if (now.status() == TaskStatus.READY && !now.flags().fileOverlap().isEmpty()) {
          List<String> options = new ArrayList<>(List.of("priority:" + id));
          now.flags().fileOverlap().forEach(o -> options.add("priority:" + o));
          card(project, id, ChatMessage.Card.choice(e.getMessage() + ". Làm task nào trước? Task còn lại chờ (AC-59).", options));
        }
        if (now.status() == TaskStatus.READY) {
          // still Ready: every edit would be refused, so do not spend a Dev session on it
          throw new IllegalStateException("Chưa bắt đầu triển khai được (ticket vẫn Sẵn sàng): " + e.getMessage()
              + ". PMO xử lý repo rồi bấm Triển khai lại");
        }
        notes.add("Không pull được nhánh nền: " + e.getMessage());
      }
    }
    return notes;
  }

  /** Base commit each repo was last seen at: the previous pull of this ticket, else the index SA analysed against. */
  private Map<String, String> baseSeen(String project, String id) {
    Map<String, String> out = new LinkedHashMap<>();
    try {
      graphs.status(project).repos().stream().filter(r -> r.indexedCommit() != null).forEach(r -> out.put(r.repo(), r.indexedCommit()));
    } catch (RuntimeException e) {
      // no index yet: only the previous pull counts
    }
    dev.view(project, id).repos().stream().filter(r -> r.baseCommit() != null).forEach(r -> out.put(r.repo(), r.baseCommit()));
    return out;
  }

  /** Base-branch commits that landed since then: Dev reviews them against plan.md before coding and records it in summary.md. */
  private List<String> baseUpdates(List<RepoView> repos, Map<String, String> seen) {
    List<String> out = new ArrayList<>();
    for (RepoView r : repos) {
      String before = seen.get(r.repo());
      if (before == null || r.baseCommit() == null || before.equals(r.baseCommit())) {
        continue;
      }
      try {
        Path dir = Path.of(r.worktree());
        List<String> commits = git.log(dir, before, r.baseCommit());
        if (!commits.isEmpty()) {
          out.add("Nhánh nền có commit mới ở " + r.repo() + " từ lúc SA phân tích/lần pull trước: " + clip(commits.toString(), 600)
              + "; file: " + clip(git.changedFiles(dir, before, r.baseCommit()).toString(), 800)
              + ". Rà soát với plan.md trước khi code, ghi vào summary.md mục \"Rà soát nhánh nền\".");
        }
      } catch (IllegalStateException e) {
        out.add(r.repo() + ": không so được nhánh nền với " + before.substring(0, 8) + " (" + clip(e.getMessage(), 200) + ")");
      }
    }
    return out;
  }

  /** FR-28: what the PMO committed by hand since the last Dev session, for the Dev session that starts now. */
  private List<String> pmoChanges(String project, String id) {
    List<String> out = handWork(project, id).stream()
        .map(h -> "Commit PMO tự làm ở " + h.repo() + ": " + h.commits() + ". Đọc lại trước khi sửa tiếp.").toList();
    if (!out.isEmpty()) {
      dev.writeChanges(project, id);
      tasks.note(project, id, Actor.DEVMAP,
          "Phát hiện commit PMO tự làm, đã ghi changes.md");
    }
    return out;
  }

  /** FR-77: the same for the scan that runs while no session does; null when there are none. */
  public PmoChange pmoCodeChange(String project, String id) {
    StringBuilder text = new StringBuilder();
    StringBuilder print = new StringBuilder();
    for (TicketGitService.HandWork h : handWork(project, id)) {
      text.append("- ").append(h.repo()).append(": ").append(clip(h.commits().toString(), 600)).append(", file: ")
          .append(clip(h.files().toString(), 600)).append('\n');
      print.append(h.repo()).append('@').append(h.head()).append(';');
    }
    return print.isEmpty() ? null : new PmoChange(print.toString(), text.toString());
  }

  private List<TicketGitService.HandWork> handWork(String project, String id) {
    return dev.handWork(project, id, chats.read(tasks.folder(project, id)).stream()
        .filter(m -> m.from().equals("DEV") && !m.heads().isEmpty()).reduce((a, b) -> b).map(ChatMessage::heads).orElse(Map.of()));
  }

  /** AIR-03: Dev handed over → SA verifies before anything reaches the PMO. */
  private void afterSession(String project, String id, Role role, Mode mode, boolean stopped) {
    try {
      if (role == Role.DEV && mode != Mode.SIMPLIFY && !stopped && !busy(project, id, "DEV")) { // FR-241: Dev handed over
        Task t = tasks.detail(project, id).task();
        if (t.status() == TaskStatus.IMPLEMENT && TicketGitService.PENDING.equals(t.checks().get(TicketGitService.SIMPLIFY))) {
          submit(project, id, Role.DEV, Mode.SIMPLIFY, "", false, null, false);
          return;
        }
      }
      // also after an SA session that is not the verification: Dev may have handed over while that session ran, and was skipped
      if ((role == Role.DEV || mode != Mode.VERIFY) && tasks.detail(project, id).task().status() == TaskStatus.VERIFY
          && !busy(project, id)) {
        startVerify(project, id);
      }
      afterAnswers(project, id); // the PMO answered while the session was still running
    } catch (RuntimeException e) {
      // the PMO can start verification by asking SA
    }
    nextInQueue(project);
  }

  /**
   * AC-04 / FR-07: Dev works the Ready tickets one by one in the order the PMO set. The next one starts only when the previous
   * left development (SA verification passed → waits for push, or Done). CR-05: a failed or returned ticket no longer stops the
   * line: it is passed over and waits for the PMO, the next one starts; a run DevMap started by itself
   * passes over tickets the PMO starts by hand (manualStart).
   */
  public Activity runQueue(String project, boolean on) {
    projects.get(project);
    if (!on) {
      stopQueue(project);
      return activity(project);
    }
    boolean wasAuto = autoQueue.remove(project); // the PMO's own run also takes the tickets the PMO starts by hand
    if (wasAuto || !queueRuns.containsKey(project)) {
      tasks.note(project, firstQueued(project), Actor.PMO, "Dev triển khai hàng đợi: làm lần lượt theo thứ tự PMO xếp");
      queueRuns.putIfAbsent(project, "");
      save(project);
      nextInQueue(project);
    }
    return activity(project);
  }

  private String firstQueued(String project) {
    List<Task> q = tasks.queue(project);
    if (q.isEmpty()) {
      throw new IllegalArgumentException("Hàng đợi trống: chưa có ticket nào Sẵn sàng");
    }
    return q.get(0).id();
  }

  private volatile boolean held;

  /** SD-23: on = no new session, the queue and the schedules wait as they are; off = they go on. */
  public void hold(boolean on) {
    held = on;
    if (!on) {
      waits.forEach((k, w) -> {
        if (w.at() <= inSeconds(0)) {
          arm(k.substring(0, k.indexOf('/')), w);
        }
      });
      List.copyOf(queueRuns.keySet()).forEach(this::nextInQueue);
    }
  }

  private synchronized void nextInQueue(String project) {
    String current = held ? null : queueRuns.get(project);
    if (current == null) {
      return;
    }
    try {
      if (!current.isEmpty() && (busy(project, current) || inDevelopment(project, current))) {
        return;
      }
      // still In dev (failed) or still Ready (could not start): passed over for the PMO, never retried in this run
      TaskStatus st = current.isEmpty() ? null : tasks.detail(project, current).task().status();
      Set<String> skipped = queueSkipped.computeIfAbsent(project, k -> ConcurrentHashMap.newKeySet());
      if (st == TaskStatus.IMPLEMENT || st == TaskStatus.READY) {
        skipped.add(current);
      }
      List<Task> q = tasks.queue(project).stream()
          .filter(x -> !skipped.contains(x.id()) && !held(x)
              && !(autoQueue.contains(project) && tasks.options(project, x.id()).manualStart())).toList();
      if (q.isEmpty()) {
        stopQueue(project);
        return;
      }
      String next = q.get(0).id();
      if (busy(project, next)) { // SA still answers there: its end calls this again (INV-3)
        queueRuns.put(project, "");
        save(project);
        return;
      }
      queueRuns.put(project, next);
      save(project);
      try {
        submit(project, next, Role.DEV, Mode.ASK, IMPLEMENT + " (hàng đợi, ticket kế tiếp)", false, null, true);
      } catch (RuntimeException e) {
        skipped.add(next); // could not start (repo, overlap, dependency): the PMO sees why on the ticket; try the next one
        nextInQueue(project);
      }
    } catch (RuntimeException e) {
      stopQueue(project);
    }
  }

  private void stopQueue(String project) {
    queueRuns.remove(project);
    queueSkipped.remove(project);
    autoQueue.remove(project);
    save(project);
  }

  /**
   * CR-05: a ticket that just became Ready starts Dev by itself (through the queue, so one Dev at a time per project) unless the
   * PMO chose to start it by hand. Removes the "PMO presses Triển khai" wait between approval and implementation.
   */
  private void autoStart(String project, Task t, TaskStatus before) {
    if (held(t)) {
      return; // starts by itself once nothing holds it (onTaskChanged)
    }
    // before == null: first sight since start, not a move seen here; a restart does not start every Ready ticket at once
    if (t.status() != TaskStatus.READY || before == null || before == TaskStatus.READY || !t.flags().blocking().isEmpty()
        || tasks.options(project, t.id()).manualStart()) {
      return;
    }
    if (queueRuns.putIfAbsent(project, "") == null) {
      autoQueue.add(project);
      save(project);
      nextInQueue(project);
    }
  }

  /** Ready, but another ticket goes first or a block waits for the PMO. */
  private static boolean held(Task t) {
    return !t.flags().dependsOn().isEmpty() || !t.flags().blocking().isEmpty();
  }

  /** Ready tickets last seen held back; when nothing holds them any more they start like ones that just became ready. */
  private final Set<String> heldBack = ConcurrentHashMap.newKeySet();

  private boolean inDevelopment(String project, String id) {
    TaskStatus st = tasks.detail(project, id).task().status();
    return st == TaskStatus.VERIFY || st == TaskStatus.IMPLEMENT && busy(project, id);
  }

  public Activity activity(String project) {
    List<String> running = new ArrayList<>();
    Map<String, String> what = new LinkedHashMap<>();
    List<String> failed = new ArrayList<>();
    Map<String, Integer> questions = new LinkedHashMap<>();
    Map<String, String> now = new LinkedHashMap<>();
    for (TaskRepository.Stored stored : tasks.stored(project)) {
      Task t = stored.task();
      String key = project + "/" + t.id();
      if (busy(project, t.id())) {
        running.add(t.id());
        what.put(t.id(), working.getOrDefault(key, "SA"));
        now.put(t.id(), activityLine(project, t.id()));
        continue;
      }
      if (t.status().isClosed()) {
        continue; // BR-11: a closed ticket neither asks nor failed
      }
      chats.readUsage(stored.folder()).stream().filter(m -> !m.from().equals("PMO")).reduce((a, b) -> b)
          .filter(m -> m.state().equals("error")).ifPresent(m -> failed.add(t.id()));
      int n = t.status() == TaskStatus.PAUSED ? 0 : tasks.questions(project, t.id()).size(); // BR-11: a paused ticket does not remind
      if (n > 0) {
        questions.put(t.id(), n);
      }
    }
    String q = queueRuns.get(project);
    return new Activity(running, what, failed, questions, q == null || q.isEmpty() ? null : q, q != null, now);
  }

  /** Sessions running or waiting for a slot on this machine; `devmap serve` warns before stopping while this is above 0. */
  public int runningCount() {
    return busy.size();
  }

  private String summary(String project, String id) {
    try {
      return tasks.readDoc(project, id, "summary.md").content();
    } catch (NoSuchElementException e) {
      return "";
    }
  }

  /** BR-14: the review's list replaces the section of an earlier review; its headings are flattened, so it opens no question. */
  private void suggestions(String project, String id, String answer) {
    String head = "## " + SUGGESTIONS;
    String old = summary(project, id);
    int at = old.indexOf(head);
    int next = at < 0 ? -1 : old.indexOf("\n## ", at + head.length());
    String rest = at < 0 ? old : old.substring(0, at) + (next < 0 ? "" : old.substring(next + 1));
    tasks.writeDoc(project, id, "summary.md", (rest.isBlank() ? "# Tóm tắt – " + id : rest.stripTrailing()) + "\n\n" + head + "\n\n"
        + PmoQuestions.flat(clip(answer, 6000)) + "\n", Actor.DEVMAP);
  }

  /** FR-38: the next session must find this one in summary.md even if the agent forgot to write it. */
  private void fallbackSummary(String project, String id, int no, String question, String answer) {
    String old = summary(project, id);
    if (tasks.detail(project, id).task().status().isClosed()) {
      answer = PmoQuestions.flat(answer); // a late answer must not open a question on a closed ticket
    }
    String add = "\n## Phiên #" + no + " (" + now() + ", DevMap ghi vì agent chưa cập nhật)\n\n- Câu hỏi: " + clip(question, 400)
        + "\n- Trả lời: " + clip(answer, 1200) + "\n";
    tasks.writeDoc(project, id, "summary.md", (old.isBlank() ? "# Tóm tắt – " + id + "\n" : old) + add, Actor.DEVMAP);
  }

  private Map<String, String> heads(String project, String id) {
    Map<String, String> out = new LinkedHashMap<>();
    dev.view(project, id).repos().stream().filter(r -> r.head() != null).forEach(r -> out.put(r.repo(), r.head()));
    return out;
  }

  AgentSession session(String token) {
    AgentSession s = token == null ? null : live.get(token);
    if (s == null) {
      AgentSession late = token == null ? null : over.get(token);
      if (late != null) { // BR-04 / SYNC-26
        events.publishEvent(new AuditLog.Event(Path.of(projects.get(late.project).dataDir()), late.role.name(), late.taskId, null, null,
            "BR-04", "Từ chối lời gọi đến muộn của phiên #" + late.messageId + " (phiên đã kết thúc)"));
      }
      throw new NoSuchElementException("Phiên agent không tồn tại hoặc đã kết thúc");
    }
    return s;
  }

  void logTool(AgentSession s, String name, JsonNode args, String result, boolean error) {
    SecretsConfig secrets = projects.get(s.project).config().secrets();
    chats.log(s.log, "### " + name + " " + masker.mask(String.valueOf(args), secrets).text() + "\n\n```\n" + result + "\n```\n\n");
    s.toolTokens.merge("tool:" + name, TokenLog.estimate(result), Integer::sum);
    JsonNode brief = args.isObject() ? ((ObjectNode) args.deepCopy()).without(List.of("content", "old", "new")) : args;
    String[] f = tools.auditFields(s, name, args);
    events.publishEvent(new AuditLog.Event(Path.of(projects.get(s.project).dataDir()), s.role.name(), s.taskId, f[0], f[1], f[2],
        "Công cụ " + name + " " + clip(masker.mask(String.valueOf(brief), secrets).text(), 300)
            + (error ? " → lỗi: " + clip(result, 200) : "")));
  }

  public ChatView chat(String project, String id) {
    List<String> roles = java.util.stream.Stream.of(Role.SA, Role.DEV).filter(r -> busy.contains(key(project, id, r)))
        .map(Role::name).toList();
    // a session cut by a DevMap restart left its message "running" in chat.json: no session behind it, show it as ended
    // ponytail: read-time only, chat.json keeps "running"; a session running on another synced machine also reads as ended here
    List<ChatMessage> messages = chats.read(tasks.folder(project, id)).stream()
        .map(m -> "running".equals(m.state()) && !roles.contains(m.from()) ? cut(m) : m).toList();
    return new ChatView(messages, sum(messages), sum(projectMessages(project)), !roles.isEmpty(), roles);
  }

  /** FR-132: the token report of the project's agent calls (logs/tokens.jsonl). */
  public TokenLog.Report tokens(String project, String ticket, String since) {
    return tokenLog.report(Path.of(projects.get(project).dataDir()), ticket, since);
  }

  /** sync: tokens of the sessions started by events, so the PMO sees what the automatic sync costs (PROMPT_ROOM §3). */
  public UsageView usage(String project) {
    List<ChatMessage> all = projectMessages(project);
    String today = now().substring(0, 10);
    List<ChatMessage> sync = all.stream().filter(m -> "sync".equals(m.mode())).toList();
    return new UsageView(sum(all), sum(all.stream().filter(m -> m.at().startsWith(today)).toList()), busy.size(),
        quota.values().stream().sorted(java.util.Comparator.comparing(Quota::type)).toList(), sum(sync), sync.size());
  }

  private List<ChatMessage> projectMessages(String project) {
    return tasks.stored(project).stream()
        .flatMap(s -> chats.readUsage(s.folder()).stream()).toList();
  }

  private void quota(String json) {
    try {
      JsonNode n = JSON.readTree(json);
      String type = n.path("rateLimitType").asText("unknown");
      quota.put(type, new Quota(type, n.path("status").asText(), n.hasNonNull("resetsAt") ? n.get("resetsAt").asLong() : null,
          n.hasNonNull("utilization") ? n.get("utilization").asDouble() : null, now()));
    } catch (java.io.IOException e) {
      // a malformed quota line only means the box keeps its previous value
    }
  }

  /** The input log of one session (AC-10, AC-12: proof of what the LLM received). Gone once the ticket is Done (FR-45). */
  public String inputLog(String project, String id, int no) {
    tasks.folder(project, id);
    Path f = sessions.resolve(project).resolve(id).resolve(no + ".log");
    try {
      return Files.readString(f);
    } catch (java.io.IOException e) {
      throw new NoSuchElementException("Không còn nhật ký đầu vào của phiên #" + no + " (ticket đã đóng hoặc phiên chưa chạy)");
    }
  }

  private EnvService environment;

  @Autowired(required = false)
  public void environment(EnvService env) {
    this.environment = env;
  }

  /** SYNC-36: the machine has what the ticket waited for (or the PMO goes on without it), so Dev starts with no further click. */
  @EventListener
  public void onEnvironmentReady(EnvService.Ready e) {
    try {
      Task t = tasks.detail(e.project(), e.taskId()).task();
      // clearing the flag may have started Dev already (queue, autoStart)
      if (busy(e.project(), e.taskId()) || t.status() != e.status() || !t.flags().blocking().isEmpty()) {
        return;
      }
      if (t.status() == TaskStatus.IMPLEMENT) {
        restart(e.project(), e.taskId(), t, "Môi trường trên máy đã được xử lý. Chạy quality gate rồi làm tiếp từ code hiện có.", RETRY_SA);
      } else if (t.status() == TaskStatus.READY && !queueRuns.containsKey(e.project())) { // else its turn comes in the queue
        implement(e.project(), e.taskId());
      }
    } catch (IllegalArgumentException | NoSuchElementException ex) {
      // it cannot start for another reason, which the ticket shows
    }
  }

  /** FR-45 / AC-12: once the ticket is Done or Cancelled, drop the session context of the ticket; only its documents remain. */
  @EventListener
  public void onTaskChanged(TaskChanged e) {
    if (e.taskId() == null) {
      return;
    }
    try {
      Task t = tasks.detail(e.project(), e.taskId()).task();
      TaskStatus before = lastStatus.put(e.project() + "/" + e.taskId(), t.status());
      if (t.status().isClosed() || t.status() == TaskStatus.PAUSED) { // BR-11, whatever way it got there
        dropSchedules(e.project(), e.taskId());
      }
      String key = e.project() + "/" + e.taskId();
      boolean waits = t.status() == TaskStatus.READY && held(t);
      if (waits) {
        heldBack.add(key);
      } else if (heldBack.remove(key) && t.status() == TaskStatus.READY) { // SYNC-33: the cause is gone, the ticket goes on
        before = TaskStatus.ANALYSIS;
        queueSkipped.computeIfAbsent(e.project(), k -> ConcurrentHashMap.newKeySet()).remove(e.taskId());
      }
      if (queueRuns.containsKey(e.project())) {
        nextInQueue(e.project());
      } else {
        autoStart(e.project(), t, before);
      }
      if (t.status().isClosed() && !busy(e.project(), e.taskId())) {
        live.values().removeIf(s -> s.project.equals(e.project()) && s.taskId.equals(e.taskId()));
        chats.deleteTree(sessions.resolve(e.project()).resolve(e.taskId()));
      }
    } catch (NoSuchElementException | IllegalStateException ex) {
      // ticket or project gone
    }
  }

  /** prompt for `devmap prompt`: exactly what a session would receive now, without running it. */
  public String preview(String project, String id, String role, String question) {
    Task t = tasks.detail(project, id).task();
    Role r = role(role, t.status(), projects.get(project).config().room().devCanProposeBeforeApproval());
    ContextBuilder.Context c = context.build(project, id, r, t.status() == TaskStatus.VERIFY && r == Role.SA ? Mode.VERIFY : Mode.ASK,
        question == null ? "" : masker.mask(question, projects.get(project).config().secrets()).text(), List.of(), 0);
    return "# System prompt (tĩnh, cache)\n\n" + c.system() + "\n\n# Prompt\n\n" + c.prompt() + "\n\n# Công cụ\n\n"
        + tools.list(r).stream().map(x -> "- " + x.name() + ": " + x.description()).reduce("", (a, b) -> a + b + "\n");
  }

  /**
   * FR-73: before the PMO approves, Dev may still answer and write proposals (room.dev_can_propose_before_approval); its tools
   * refuse any code change until the ticket is in IMPLEMENT, whatever the prompt says.
   */
  private static Role role(String role, TaskStatus status, boolean devCanPropose) {
    if (status == TaskStatus.CANCELLED) {
      throw new IllegalArgumentException("Ticket đã huỷ, không mở phiên agent");
    }
    boolean devTime = status == TaskStatus.READY || status == TaskStatus.IMPLEMENT;
    if (role == null || role.isBlank()) {
      return devTime ? Role.DEV : Role.SA;
    }
    Role r = Role.valueOf(role.toUpperCase(Locale.ROOT));
    if (r == Role.DEV && !devTime && (!devCanPropose || status.isClosed())) {
      throw new PmoOnlyException("Agent Dev chỉ làm khi PMO đã chốt giải pháp (Sẵn sàng / Đang triển khai)");
    }
    return r;
  }

  /** Every step goes through the masker here: notes carry git output and error messages, not only agent events. */
  private void step(String project, String id, int no, Step step) {
    String text = clip(masker.mask(step.text(), projects.get(project).config().secrets()).text(), 4000);
    update(project, id, no, m -> {
      List<Step> steps = new ArrayList<>(m.steps());
      steps.add(new Step(step.kind(), text));
      return m.with(m.text(), steps, m.usage(), m.state(), m.heads());
    });
    progress(project, id, no, "running");
  }

  private void finish(String project, String id, int no, String text, Usage usage, String state, Map<String, String> heads) {
    update(project, id, no, m -> m.with(text, m.steps(), usage, state, heads));
    progress(project, id, no, state);
  }

  private synchronized void update(String project, String id, int no, java.util.function.UnaryOperator<ChatMessage> change) {
    Path folder = tasks.folder(project, id);
    List<ChatMessage> all = new ArrayList<>(chats.read(folder));
    all.replaceAll(m -> m.id() == no ? change.apply(m) : m);
    chats.write(folder, all);
  }

  private void progress(String project, String id, int no, String state) {
    events.publishEvent(new AgentProgress(project, id, no, state));
  }

  private String mcpUrl() {
    return "http://127.0.0.1:" + env.getProperty("local.server.port", env.getProperty("server.port", "7070")) + "/mcp";
  }

  private static Usage sum(List<ChatMessage> messages) {
    return messages.stream().map(ChatMessage::usage).filter(u -> u != null).reduce(Usage.ZERO, Usage::plus);
  }

  private static String clip(String s, int max) {
    String t = s == null ? "" : s.strip();
    return t.length() <= max ? t : t.substring(0, max) + "…";
  }

  private static String now() {
    return LocalDateTime.now().format(TIME);
  }
}
