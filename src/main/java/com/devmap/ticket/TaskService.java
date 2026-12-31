package com.devmap.ticket;

import com.devmap.audit.ActionSource;
import com.devmap.audit.AuditLog;
import com.devmap.config.Project;
import com.devmap.config.ProjectConfig;
import com.devmap.config.ProjectService;
import com.devmap.config.RepoConfig;
import com.devmap.config.Yaml;
import com.devmap.config.ServiceInfo;
import com.devmap.git.GitService;
import com.devmap.proposal.Proposal;
import com.devmap.proposal.ProposalRepository;
import com.devmap.rule.Brd;
import com.devmap.rule.SelfRules;
import com.devmap.secret.SecretMasker;
import com.devmap.ticket.TaskRepository.Stored;
import com.github.difflib.DiffUtils;
import com.github.difflib.UnifiedDiffUtils;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * FR-05 → FR-10, FR-44: tickets of a project. Every text written to the data folder passes the secret masker first
 * (FR-36), and the two PMO gates are enforced here, not in the UI (NFR-03).
 */
@Service
public class TaskService {

  /** Who asks for an action. Only the PMO passes the gates. DEVMAP: documents the tool itself writes (tests.md, changes.md). */
  public enum Actor { PMO, SA, DEV, DEVMAP }

  /** to: target status; pmoGate: one of the two gates; feedback: "Không chốt / Không đồng ý", feedback required (FR-124). */
  public record Action(String to, boolean pmoGate, boolean feedback) {

    public Action(String to, boolean pmoGate) {
      this(to, pmoGate, false);
    }
  }

  /**
   * reapproval: plan.md version when the ticket waits for "chốt lại · v<n>" (FR-87), null for the first approval.
   * FR-122 progress bar: rounds = times the ticket entered each status since the last reopen ("Triển khai ×2"); since = time of
   * the last status change (how long the PMO has been waited on). blocking: FR-100 flags that need the PMO now;
   * questions: what the agents wait for the PMO to answer (none once closed); answered: answers no agent has seen yet.
   */
  public record Detail(Task task, List<String> docs, List<Action> actions, Integer queuePosition, Integer reapproval,
      java.util.Map<String, Integer> rounds, String since, List<String> blocking, List<Question> questions, int answered) {
  }

  /** The ticket got its own Jira key after its branch was created in some repo. */
  public record JiraKeyed(String project, String id, String key) {
  }

  public record Created(Task task, int maskedCount) {
  }

  public record Doc(String name, String content, int versions, boolean editable, int maskedCount) {
  }

  public record ProjectOverview(String project, String color, List<Task> running, List<Task> pending) {
  }

  private static final Pattern CODE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,39}");
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
  private static final String REQUEST_HEAD = "## Yêu cầu gốc của PMO\n\n";

  private final ProjectService projects;
  private final TaskRepository repo;
  private final SecretMasker masker;
  private final RequestCleaner cleaner;
  private final ApplicationEventPublisher events;
  private final GitService git;
  private final ProposalRepository proposals = new ProposalRepository(); // stateless file access; ProposalService needs this class
  private final QuestionRepository questions = new QuestionRepository();

  public TaskService(ProjectService projects, TaskRepository repo, SecretMasker masker, RequestCleaner cleaner,
      ApplicationEventPublisher events, GitService git) {
    this.projects = projects;
    this.repo = repo;
    this.masker = masker;
    this.cleaner = cleaner;
    this.events = events;
    this.git = git;
  }

  public List<Task> list(String project) {
    return repo.list(dir(project)).stream().map(Stored::task)
        .sorted(Comparator.comparing(Task::created).reversed()).toList();
  }

  /** Every ticket with its folder, in one pass: folder(project, id) in a loop would list the project once per ticket. */
  public List<Stored> stored(String project) {
    return repo.list(dir(project));
  }

  public Detail detail(String project, String id) {
    Stored s = stored(project, id);
    TaskStatus from = s.task().status();
    boolean before = implementedBefore(s);
    int pos = repo.readQueue(dir(project)).indexOf(id);
    Integer re = from == TaskStatus.WAIT_APPROVAL && before ? repo.versionCount(s.folder(), "plan.md") : null;
    List<String> history = repo.readDoc(s.folder(), "history.md").orElse("").lines().toList();
    java.util.Map<String, Integer> rounds = new java.util.LinkedHashMap<>();
    String since = s.task().updated();
    for (String line : history) {
      if (line.contains(", mở lại lần ")) {
        rounds.clear();
      }
      Matcher m = MOVE.matcher(line);
      if (m.find()) {
        rounds.merge(m.group(2), 1, Integer::sum);
        since = m.group(1);
      }
    }
    return new Detail(s.task(), repo.docs(s.folder()), s.task().assist() && from == TaskStatus.WAIT_CONFIRM
        ? List.of(new Action(TaskStatus.DONE.code(), true), new Action(TaskStatus.ANALYSIS.code(), false, true))
        : actions(from, before), pos < 0 ? null : pos + 1, re, rounds, since,
        s.task().status().isClosed() ? List.of() : s.task().flags().blocking(), questions(s),
        (int) allQuestions(s).stream().filter(Question::unsent).count());
  }

  // ---------------------------------------------------------------- questions to the PMO (BR-07 → BR-10)

  /** Published when an agent asked: the room shows a card. */
  public record Asked(String project, String taskId, String role, List<Question> questions) {
  }

  /** What the agents still wait for the PMO to answer: nothing once the ticket is closed. Every channel asks here (BR-11). */
  public List<Question> questions(String project, String id) {
    return questions(stored(project, id));
  }

  private List<Question> questions(Stored s) {
    return s.task().status().isClosed() ? List.of() : allQuestions(s).stream().filter(Question::open).toList();
  }

  /** Open, answered and closed ones, in the order they were asked. */
  public List<Question> allQuestions(String project, String id) {
    return allQuestions(stored(project, id));
  }

  private List<Question> allQuestions(Stored s) {
    List<Question> all = questions.read(s.folder());
    return all == null ? imported(s) : all;
  }

  /**
   * BR-09: a ticket from before questions.json: the items under "Câu hỏi chờ PMO" of summary.md and its open QUESTION proposals, open
   * when the ticket is open, closed otherwise. The same every time until the first write puts it in the file; no document changes.
   */
  private List<Question> imported(Stored s) {
    List<String> texts = new ArrayList<>(repo.readDoc(s.folder(), "summary.md").map(PmoQuestions::list).orElse(List.of()));
    proposals.list(s.folder()).stream().filter(p -> p.open() && p.type().equals("QUESTION")).map(Proposal::summary)
        .filter(q -> !texts.contains(q)).forEach(texts::add);
    boolean closed = s.task().status().isClosed();
    List<Question> out = new ArrayList<>();
    for (String text : texts) {
      out.add(new Question("PQ-" + (out.size() + 1), text, "SA", null, s.task().approvalRound(), closed ? Question.CLOSED : Question.OPEN,
          null, closed ? "ticket đã đóng trước khi nâng cấp" : null, false, s.task().updated(), closed ? s.task().updated() : null));
    }
    return out;
  }

  /** Writes the questions; the first write of an older ticket also retires its QUESTION proposals, which are questions now. */
  private void writeQuestions(Stored s, List<Question> all) {
    if (questions.read(s.folder()) == null) {
      proposals.list(s.folder()).stream().filter(p -> p.open() && p.type().equals("QUESTION"))
          .forEach(p -> proposals.write(s.folder(), p.closed("chuyển thành câu hỏi trong questions.json", now())));
    }
    questions.write(s.folder(), all);
  }

  /**
   * BR-09, once per ticket: writes questions.json. Closed tickets only get a file when they had questions. Returns how many tickets
   * were written; a second run finds nothing to do.
   */
  public int migrateQuestions(String project) {
    int n = 0;
    for (Stored s : repo.list(dir(project))) {
      synchronized (this) {
        List<Question> old = questions.read(s.folder()) == null ? imported(s) : null;
        if (old == null || old.isEmpty() && s.task().status().isClosed()) {
          continue;
        }
        writeQuestions(s, old);
        Task t = s.task();
        int open = (int) proposals.list(s.folder()).stream().filter(Proposal::open).count();
        Task.Flags f = t.flags().withOpenProposals(t.status().isClosed() ? 0 : open);
        f = f.needsPmo() != null && f.needsPmo().startsWith("Câu hỏi chờ PMO") ? f.withNeedsPmo(null) : f;
        if (!f.equals(t.flags())) {
          repo.writeTask(s.folder(), t.withFlags(f, t.updated()), repo.readTaskBody(s.folder()));
        }
        if (!old.isEmpty()) {
          history(s, Actor.DEVMAP, null, "BR-09", "Nhập " + old.size() + " câu hỏi cũ vào questions.json ("
              + (t.status().isClosed() ? "đã đóng" : "còn mở") + "); tài liệu giữ nguyên");
          n++;
        }
      }
    }
    return n;
  }

  /** BR-08: an agent asks. A question already open is not asked twice. Returns the open ones this call is about. */
  public synchronized List<Question> ask(String project, String id, Actor role, Integer session, List<String> texts) {
    Stored s = stored(project, id);
    if (s.task().status().isClosed()) {
      throw new IllegalArgumentException("Ticket đã " + s.task().status().code() + ": không hỏi PMO nữa");
    }
    List<Question> all = new ArrayList<>(allQuestions(s));
    List<Question> asked = new ArrayList<>();
    int fresh = 0;
    for (String raw : texts) {
      String text = masker.mask(raw.strip().replaceAll("\\s+", " "), project(project).config().secrets()).text();
      if (text.isEmpty()) {
        continue;
      }
      Question same = all.stream().filter(q -> q.open() && q.text().equals(text)).findFirst().orElse(null);
      if (same == null) {
        int max = all.stream().mapToInt(q -> Integer.parseInt(q.id().substring(3))).max().orElse(0);
        same = new Question("PQ-" + (max + 1), text, role.name(), session, s.task().approvalRound(), Question.OPEN, null, null, false,
            now(), null);
        all.add(same);
        fresh++;
      }
      asked.add(same);
    }
    if (asked.isEmpty()) {
      throw new IllegalArgumentException("Chưa có câu hỏi nào");
    }
    if (fresh > 0) {
      writeQuestions(s, all);
      history(s, role, null, "BR-08", "Hỏi PMO: "
          + String.join(", ", asked.stream().map(q -> q.id() + " " + clip(q.text(), 120)).toList()));
      events.publishEvent(new Asked(project, id, role.name(), asked));
      changed(project, id);
    }
    return asked;
  }

  /**
   * The PMO's answers by question id. Refused as a whole when one is not open any more (answered elsewhere, closed): the late one
   * must hear about it instead of starting a second session (SYNC-14). delivered: the text already goes to an agent.
   */
  public synchronized List<Question> answer(String project, String id, Map<String, String> answers, boolean delivered, Actor actor) {
    requirePmo(actor, "trả lời câu hỏi của agent");
    Stored s = stored(project, id);
    if (s.task().status().isClosed()) {
      throw new IllegalArgumentException("Ticket đã đóng, câu hỏi không cần trả lời nữa");
    }
    List<Question> all = new ArrayList<>(allQuestions(s));
    for (Map.Entry<String, String> e : answers.entrySet()) {
      Question q = all.stream().filter(x -> x.id().equals(e.getKey())).findFirst()
          .orElseThrow(() -> new NoSuchElementException("Không có câu hỏi " + e.getKey()));
      if (!q.open()) {
        throw new IllegalArgumentException(q.id() + (q.status().equals(Question.ANSWERED) ? " đã được trả lời lúc " : " đã đóng lúc ")
            + q.closed());
      }
      if (e.getValue() == null || e.getValue().isBlank()) {
        throw new IllegalArgumentException("Chưa nhập câu trả lời cho " + q.id());
      }
    }
    if (answers.isEmpty()) {
      return List.of();
    }
    List<Question> done = new ArrayList<>();
    all.replaceAll(q -> {
      if (!answers.containsKey(q.id())) {
        return q;
      }
      Question a = q.answered(masker.mask(answers.get(q.id()).strip(), project(project).config().secrets()).text(), delivered, now());
      done.add(a);
      return a;
    });
    writeQuestions(s, all);
    long left = all.stream().filter(Question::open).count();
    history(s, actor, null, "BR-07", "Trả lời " + String.join(", ", done.stream().map(Question::id).toList())
        + (left > 0 ? ", còn " + left + " câu" : ""));
    changed(project, id);
    return done;
  }

  /** Closes every open question of the ticket; returns how many. */
  public synchronized int closeQuestions(String project, String id, String why, Actor actor) {
    Stored s = stored(project, id);
    int n = closeOpen(s, why);
    if (n > 0) {
      history(s, actor, null, "BR-10", "Đóng " + n + " câu hỏi: " + why);
      changed(project, id);
    }
    return n;
  }

  private int closeOpen(Stored s, String why) {
    List<Question> all = new ArrayList<>(allQuestions(s));
    int n = (int) all.stream().filter(Question::open).count();
    if (n > 0 || !all.isEmpty() && questions.read(s.folder()) == null) { // old ones are fixed as closed before the ticket opens again
      all.replaceAll(q -> q.open() ? q.closed(why, now()) : q);
      writeQuestions(s, all);
    }
    return n;
  }

  /** The answers no session has seen yet, marked as sent in the same step: two callers never start two sessions with them. */
  public synchronized List<Question> takeAnswers(String project, String id) {
    Stored s = stored(project, id);
    List<Question> all = new ArrayList<>(allQuestions(s));
    List<Question> out = all.stream().filter(Question::unsent).toList();
    if (!out.isEmpty()) {
      all.replaceAll(q -> q.unsent() ? q.withSent(true) : q);
      writeQuestions(s, all);
    }
    return out;
  }

  /** The session that was to carry these answers did not start: they wait for the next one. */
  public synchronized void putBack(String project, String id, List<Question> taken) {
    Stored s = stored(project, id);
    List<String> ids = taken.stream().map(Question::id).toList();
    List<Question> all = new ArrayList<>(allQuestions(s));
    all.replaceAll(q -> ids.contains(q.id()) ? q.withSent(false) : q);
    writeQuestions(s, all);
  }

  // a manual move (forceStatus) also starts the time in the new state
  private static final Pattern MOVE = Pattern.compile("^- (\\S+ \\S+) · .*?(?:Chuyển trạng thái|Đổi trạng thái bằng tay) \\w+ → (\\w+)");

  /**
   * FR-127: only the moves the PMO can make now. Gates: approve (READY the first time, IMPLEMENT after) or reject with feedback;
   * pause, resume and restore have their own calls and show here as pseudo-targets (paused, resume, analysis from cancelled).
   * Cancel (menu "⋯") and "Báo bug / Bổ sung logic" (DONE) are not listed.
   */
  /** Where a decision leads ("Chốt" → ready or implement). Which buttons show is TicketView.allowedActions (BR-01). */
  static List<Action> actions(TaskStatus from, boolean before) {
    return switch (from) {
      case WAIT_APPROVAL -> List.of(new Action(before ? TaskStatus.IMPLEMENT.code() : TaskStatus.READY.code(), true),
          new Action(TaskStatus.ANALYSIS.code(), false, true));
      case WAIT_CONFIRM -> List.of(new Action(TaskStatus.DONE.code(), true), new Action(TaskStatus.IMPLEMENT.code(), false, true));
      case PAUSED -> List.of(new Action("resume", false));
      case CANCELLED -> List.of(new Action(TaskStatus.ANALYSIS.code(), false));
      case DONE -> List.of();
      default -> List.of(new Action(TaskStatus.PAUSED.code(), false));
    };
  }

  /**
   * The ticket went through IMPLEMENT before (worktrees exist, or it was sent back to analysis from implement/verify): approving
   * again returns straight to IMPLEMENT (group D) and a LIGHT ticket must still be approved again (FR-104).
   */
  public boolean implementedBefore(String project, String id) {
    return implementedBefore(stored(project, id));
  }

  boolean implementedBefore(Stored s) {
    return s.task().flags().midChange() || !repo.readDevState(s.folder()).repos().isEmpty();
  }

  // ponytail: one lock for all ticket writes; per-project locks if parallel agents ever contend
  public synchronized Created create(String project, String type, String code, String title, String request) {
    return create(project, type, code, title, request, false, DevState.Options.NONE);
  }

  /** CR-05: the PMO's choices on the create form: direct (code on the base branch) and {@link DevState.Options}. */
  public synchronized Created create(String project, String type, String code, String title, String request, boolean direct,
      DevState.Options options) {
    return create(project, type, code, title, request, direct, options, null);
  }

  /** work: ASK, DOC or SCAN picked on the form (BR-41), null for a code ticket. */
  public synchronized Created create(String project, String type, String code, String title, String request, boolean direct,
      DevState.Options options, Level work) {
    Project p = project(project);
    ProjectConfig cfg = p.config();
    Path dir = Path.of(p.dataDir());
    if (!Task.TYPES.contains(type)) {
      throw new IllegalArgumentException("Loại ticket phải là một trong " + Task.TYPES);
    }
    if (request == null || request.isBlank()) {
      throw new IllegalArgumentException("Chưa nhập yêu cầu");
    }
    SecretMasker.Result req = masker.mask(request.strip(), cfg.secrets());
    SecretMasker.Result head = masker.mask(title == null ? "" : title.strip(), cfg.secrets());
    String id = ticketId(dir, cfg, type, code == null ? "" : code.strip());

    RequestCleaner.Cleaned cleaned = cleaner.clean(req.text());
    String name = head.text().isBlank() ? fallbackTitle(req.text()) : head.text();
    String slug = RequestCleaner.slug(name);
    List<String> modules = cleaner.mentioned(name + "\n" + req.text(), moduleNames(cfg));
    String now = now();
    Task task = Task.fresh(id, type, name, reposOf(cfg, modules),
        cfg.branchPatterns().get(type).replace("{code}", id).replace("{slug}", slug), now);
    if (options.risk() != null) {
      task = task.withRisk(options.risk(), now);
    }
    if (work != null && work.assist()) {
      task = task.withCheck(Task.FLOW, "assist").withCheck(Task.WORK, work.name()).withCheck(LEVEL_BY, "pmo");
    }
    if (options.pmoTest()) { // the PMO tests by hand: no smoke/integration step, so no env_unavailable block for it (AC-58)
      task = task.withFlags(task.flags().withSkippedSteps(List.of(PMO_TESTS)), now);
    }

    Path folder = dir.resolve("tasks").resolve(id + "-" + slug);
    String brief = cleaned.summary().isBlank() ? name : cleaned.summary();
    repo.writeTask(folder, task, "# " + name + "\n\n## Tóm tắt\n\n" + brief + "\n\n" + REQUEST_HEAD + req.text() + "\n");
    repo.writeSpec(folder, new Spec(id, project, type, modules,
        cleaned.summary().isBlank() ? name : cleaned.summary(), cleaned.constraints(), "task.md"));
    int masked = req.count() + head.count();
    repo.writeDoc(folder, "history.md", "# Nhật ký – " + id + "\n\n");
    questions.write(folder, List.of());
    if (direct || !options.equals(DevState.Options.NONE)) {
      repo.writeDevState(folder, DevState.EMPTY.withDirect(direct).withOptions(options));
    }
    history(new Stored(folder, task), Actor.PMO,
        "Tạo ticket " + type + (masked > 0 ? ", đã che " + masked + " giá trị giống bí mật" : "") + describe(direct, options));
    changed(project, id);
    return new Created(task, masked);
  }

  /** CR-05: integration_test is the gate step name (QualityGate); skipping it by the PMO's choice keeps the gate from blocking. */
  static final String PMO_TESTS = "integration_test";

  private static String describe(boolean direct, DevState.Options o) {
    List<String> out = new ArrayList<>();
    if (direct) {
      out.add("code thẳng trên nhánh nền");
    }
    if (o.risk() != null) {
      out.add("PMO đặt mức " + o.risk());
    }
    if (o.manualStart()) {
      out.add("PMO tự bấm triển khai");
    }
    if (o.pmoTest()) {
      out.add("PMO tự test");
    }
    if (o.apiTest()) {
      out.add("Dev viết test API curl/Postman");
    }
    return out.isEmpty() ? "" : " · tuỳ chọn: " + String.join(", ", out);
  }

  /** CR-05: the create-form options of a ticket. */
  public DevState.Options options(String project, String id) {
    return repo.readDevState(stored(project, id).folder()).options();
  }

  /**
   * FR-105: a move of the table in CR-04 §7, checked here whatever the caller (NFR-03, FR-130). Side states and gate refusals have
   * their own calls: pause/resume, cancel/restore, reject (feedback), setRisk, reopen. Leaving ANALYSIS, the risk level routes the
   * ticket: LIGHT and never implemented → READY (no solution gate) even when WAIT_APPROVAL was asked; anything else → WAIT_APPROVAL,
   * and asking READY for it is refused.
   */
  public synchronized Task transition(String project, String id, String toCode, Actor actor) {
    Stored s = stored(project, id);
    TaskStatus from = s.task().status();
    TaskStatus to = TaskStatus.parse(toCode);
    refuseOutsideTable(s, from, to, actor);
    if (s.task().assist() && to.next(true).size() > 0 && from != TaskStatus.PAUSED && from != TaskStatus.CANCELLED
        && to != TaskStatus.PAUSED && to != TaskStatus.CANCELLED && from != TaskStatus.DONE) {
      return assistMove(project, s, from, to, actor);
    }
    if (to == TaskStatus.PAUSED || to == TaskStatus.CANCELLED || from == TaskStatus.PAUSED || from == TaskStatus.CANCELLED) {
      throw new IllegalArgumentException("Dùng Tạm dừng / Tiếp tục / Huỷ / Khôi phục cho " + from.code() + " → " + to.code());
    }
    if (from == TaskStatus.DONE) {
      throw new IllegalArgumentException("Ticket đã Done: dùng \"Báo bug\" hoặc \"Bổ sung logic\" để mở lại");
    }
    if ((from == TaskStatus.READY || from == TaskStatus.IMPLEMENT) && to == TaskStatus.WAIT_APPROVAL) {
      throw new IllegalArgumentException("Về Chờ chốt giải pháp từ " + from.code() + " chỉ qua \"Đổi mức rủi ro\" (nhóm H)");
    }
    if (from.isPmoGate(to) && actor != Actor.PMO) {
      throw new PmoOnlyException("Chỉ PMO được " + (from == TaskStatus.WAIT_APPROVAL ? "chốt giải pháp" : "đồng ý push"));
    }
    boolean pushRejected = actor == Actor.DEVMAP && from == TaskStatus.WAIT_CONFIRM && to == TaskStatus.IMPLEMENT;
    boolean changedWhileWaiting = actor == Actor.DEVMAP && from == TaskStatus.WAIT_CONFIRM && to == TaskStatus.ANALYSIS;
    if (from.isRejection(to) && !pushRejected && !changedWhileWaiting) {
      if (actor != Actor.PMO) {
        throw new PmoOnlyException("Chỉ PMO được " + (from == TaskStatus.WAIT_APPROVAL ? "không chốt giải pháp" : "không đồng ý kết quả"));
      }
      throw new IllegalArgumentException((from == TaskStatus.WAIT_APPROVAL ? "Không chốt" : "Không đồng ý")
          + " cần góp ý: dùng nút trên thẻ quyết định (FR-124)");
    }
    if (from.isReanalysis(to) && actor != Actor.PMO && actor != Actor.DEVMAP) {
      throw new PmoOnlyException("Chỉ PMO (yêu cầu phân tích lại) hoặc DevMap (thay đổi ảnh hưởng AC, business rule, phạm vi) "
          + "đưa ticket về phân tích");
    }
    if (from == TaskStatus.WAIT_CONFIRM && to == TaskStatus.VERIFY && actor != Actor.DEVMAP) {
      throw new PmoOnlyException("Chỉ DevMap đưa ticket từ chờ duyệt về kiểm chứng lại (nhánh nền đổi, PMO tự sửa code)");
    }
    String rule = from.isPmoGate(to) ? "cổng duyệt PMO (NFR-03)" : pushRejected ? "push bị từ chối (nhóm G)"
        : changedWhileWaiting ? "AC/BR/phạm vi đổi khi chờ duyệt kết quả (nhóm D)" : "bảng CR-04 §7";
    Task task = s.task();
    if (from == TaskStatus.ANALYSIS) {
      task = raiseToFloor(project, s);
      requireBrdProposal(project, s);
      boolean skip = task.riskLevel() == RiskLevel.LIGHT && !implementedBefore(s) && brdChanges(project, s).isEmpty(); // SD-14: approved
      if (to == TaskStatus.READY && !skip) {
        throw new IllegalArgumentException("Mức " + task.riskLevel() + (implementedBefore(s) ? ", ticket đã từng triển khai" : "")
            + ": phải qua Chờ chốt giải pháp (FR-102, FR-104)");
      }
      to = skip ? TaskStatus.READY : TaskStatus.WAIT_APPROVAL;
      if (skip && docBlank(s, "plan.md")) {
        throw new IllegalArgumentException("Chưa có plan.md, chưa sẵn sàng triển khai được");
      }
      rule = skip ? "mức Nhẹ: bỏ qua chốt giải pháp (FR-102)" : "mức " + task.riskLevel() + ": chờ PMO chốt (FR-102)";
    }
    boolean approve = from == TaskStatus.WAIT_APPROVAL && from.isPmoGate(to);
    if (approve) {
      if (docBlank(s, "plan.md")) {
        throw new IllegalArgumentException("Chưa có plan.md, chưa chốt được giải pháp");
      }
      boolean before = implementedBefore(s);
      if (to == TaskStatus.READY && before) {
        throw new IllegalArgumentException("Ticket đã từng triển khai: chốt lại đưa thẳng về implement, không xếp lại hàng đợi");
      }
      if (to == TaskStatus.IMPLEMENT && !before) {
        throw new IllegalArgumentException("Chốt lần đầu: ticket vào hàng đợi (ready)");
      }
      task = withBrdCodes(project, s, task);
    }
    if (from == TaskStatus.IMPLEMENT && to == TaskStatus.VERIFY) {
      requireGatePassed(project, s);
      if (s.task().checks().containsKey(Task.GATE_UNCHECKED)) {
        requireMaySkipGate(project, id); // skipped while the ticket did not touch a protected zone yet
      }
      List<String> silent = actor == Actor.PMO ? List.of() : weakenedTests(project, s).stream().filter(w -> w.reason() == null)
          .map(TestNote::file).toList();
      if (!silent.isEmpty()) {
        throw new IllegalArgumentException("SD-17: test bị xoá, tắt hoặc nới điều kiện phải có lý do cho PMO đọc ở cổng 2. Gọi "
            + "explain_change với item là tên file test: " + String.join(", ", silent));
      }
      RiskLevel.Floor f = floor(project, s);
      if (raises(task, f, !protectedFiles(project, id).isEmpty())) { // BR-38, SD-16
        task = raised(task, f);
        if (actor != Actor.PMO) {
          return move(project, s, task.withCheck(Task.LEVEL_RAISED, s.task().riskLevel().name())
              .withStatus(TaskStatus.WAIT_APPROVAL, now()).withFlags(task.flags().withMidChange(true), now()), Actor.DEVMAP,
              "BR-38 nâng mức theo diff", levelText(s.task().riskLevel()) + " → " + levelText(f.level()) + ": " + f.reason());
        }
        history(s, Actor.DEVMAP, null, "BR-38 nâng mức theo diff", levelText(s.task().riskLevel()) + " → " + levelText(f.level()) + ": "
            + f.reason() + "; không dừng vì PMO tự đưa ticket đi tiếp");
      }
    }
    if (to == TaskStatus.DONE) {
      requirePushed(project, s);
    }
    Task updated = task.withStatus(to, now());
    if (approve) {
      updated = updated.withApprovalRound(updated.approvalRound() + 1).withFlags(updated.flags()
          .withApprovedPlan(repo.versionCount(s.folder(), "plan.md")).withMidChange(false).withNeedsPmo(null), now());
      int read = repo.versionCount(s.folder(), requirement(s));
      updated = read == 0 ? updated : updated.withCheck(Task.APPROVED_BRIEF, String.valueOf(read)); // BR-25
    } else if (from.isReanalysis(to)) {
      updated = updated.withFlags(updated.flags().withMidChange(true), now()); // FR-104: approve again, even when LIGHT
    }
    if (from == TaskStatus.IMPLEMENT && to == TaskStatus.VERIFY) {
      updated = updated.withSelfFix(0); // FR-107: reset once the self-checks passed
    }
    if (to == TaskStatus.IMPLEMENT) {
      updated = updated.withPushState(java.util.Map.of()); // a new commit: the next push round starts over
    }
    return move(project, s, updated, actor, rule, null);
  }

  /**
   * BR-38: the diff asks for more than the ticket has, and the PMO was not told about that level yet. zone: a protected zone of DevMap,
   * raised whatever the PMO decided about an earlier raise; {@link #setRisk} does not let that one be lowered (SD-16).
   */
  private static boolean raises(Task t, RiskLevel.Floor f, boolean zone) {
    String told = t.checks().get(Task.LEVEL_TOLD);
    return f.level().ordinal() > t.riskLevel().ordinal() && (zone || told == null || f.level().ordinal() > RiskLevel.parse(told).ordinal());
  }

  private static Task raised(Task t, RiskLevel.Floor f) {
    return t.withRisk(f.level(), now()).withCheck(Task.LEVEL_TOLD, f.level().name())
        .withCheck(Task.LEVEL_REASON, "devmap nâng theo diff: " + f.reason());
  }

  private static String levelText(RiskLevel r) {
    return Level.valueOf(r.name()).label();
  }

  /** BR-41: a question ends by itself once answered; a document or a scan ends when the PMO approved it. */
  private Task assistMove(String project, Stored s, TaskStatus from, TaskStatus to, Actor actor) {
    boolean ask = Level.of(s.task()) == Level.ASK;
    if (from == TaskStatus.WAIT_CONFIRM && to == TaskStatus.DONE && actor != Actor.PMO) {
      throw new PmoOnlyException("Chỉ PMO được duyệt tài liệu");
    }
    if (from == TaskStatus.WAIT_CONFIRM && to == TaskStatus.ANALYSIS) {
      throw new IllegalArgumentException("Không đồng ý cần góp ý: dùng nút trên thẻ quyết định (FR-124)");
    }
    if (from == TaskStatus.ANALYSIS && ask != (to == TaskStatus.DONE)) {
      throw new IllegalArgumentException(ask ? "Câu hỏi xong khi đã trả lời, không cần PMO duyệt"
          : "Tài liệu phải được PMO duyệt trước khi xong");
    }
    return move(project, s, s.task().withStatus(to, now()), actor, from == TaskStatus.ANALYSIS && ask ? "BR-41 đã trả lời"
        : "BR-41 luồng không code", null);
  }

  /**
   * BR-36 / BR-41: the level of a ticket, between the kinds that need no code and the code levels too. SA proposes it with a reason while
   * nothing is coded; the PMO's choice wins from then on. A ticket that already has code stays a code ticket.
   */
  public synchronized Task setLevel(String project, String id, String code, String reason, Actor actor) {
    Stored s = stored(project, id);
    Task t = s.task();
    Level to = Level.parse(code);
    if (t.status().isClosed()) {
      throw new IllegalArgumentException("Ticket đã " + t.status().code());
    }
    String why = reason == null || reason.isBlank() ? null : masker.mask(reason.strip(), project(project).config().secrets()).text();
    if (actor != Actor.PMO && pmoSetLevel(s)) {
      history(s, actor, null, "BR-36", "Giữ mức " + Level.of(t).label() + " PMO đã chọn; " + actor + " đề xuất " + to.label()
          + (why == null ? "" : ": " + why));
      return t;
    }
    if (to == Level.of(t)) {
      return remember(s, actor, why);
    }
    if (!to.assist() && !t.assist()) {
      setRisk(project, id, to.name(), reason, actor);
      return remember(stored(project, id), actor, why);
    }
    TaskStatus at = t.status() == TaskStatus.PAUSED && t.previousStatus() != null ? t.previousStatus() : t.status();
    if (to.assist() && !t.assist() && (implementedBefore(s) || at != TaskStatus.NEW && at != TaskStatus.ANALYSIS
        && at != TaskStatus.WAIT_APPROVAL)) {
      throw new IllegalArgumentException("Ticket đã vào bước code, không đổi sang " + to.label() + " được: tạo ticket mới");
    }
    Task updated = t.withCheck(Task.FLOW, to.assist() ? "assist" : null).withCheck(Task.WORK, to.assist() ? to.name() : null)
        .withCheck(Task.LEVEL_REASON, why).withCheck(LEVEL_BY, actor == Actor.PMO ? "pmo" : null);
    updated = to.assist() ? updated : updated.withRisk(to.risk(), now());
    String text = "Đổi mức " + Level.of(t).label() + " → " + to.label() + (why == null ? "" : ": " + why);
    history(s, actor, null, "BR-36", text);
    if (at == TaskStatus.WAIT_APPROVAL || at == TaskStatus.WAIT_CONFIRM) {
      updated = t.status() == TaskStatus.PAUSED ? updated.withPrevious(TaskStatus.ANALYSIS)
          : updated.withStatus(TaskStatus.ANALYSIS, now());
    }
    if (updated.status() != t.status()) {
      return move(project, s, updated, actor, "BR-36 đổi mức", null);
    }
    repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
    changed(project, id);
    return updated;
  }

  /** Checks key: the PMO chose the level by hand, an agent does not change it any more. */
  private static final String LEVEL_BY = "level_by";

  private boolean pmoSetLevel(Stored s) {
    return s.task().checks().containsKey(LEVEL_BY) || repo.readDevState(s.folder()).options().risk() != null;
  }

  private Task remember(Stored s, Actor actor, String why) {
    Task updated = s.task().withCheck(Task.LEVEL_REASON, why != null ? why : actor == Actor.PMO ? null
        : s.task().checks().get(Task.LEVEL_REASON));
    updated = actor == Actor.PMO ? updated.withCheck(LEVEL_BY, "pmo") : updated;
    if (!updated.equals(s.task())) {
      repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
      changed(repo.readSpec(s.folder()).project(), s.task().id());
    }
    return updated;
  }

  /** BR-42: output/ has a new version: the ticket counts it like a new version of a document. */
  synchronized void outputWritten(String project, String id, String name, int version, Actor actor) {
    Stored s = stored(project, id);
    repo.writeTask(s.folder(), s.task().withVersion(s.task().version() + 1, now()).withCheck(OUTPUT_NEW, name),
        repo.readTaskBody(s.folder()));
    history(s, actor, null, "BR-42", "Ghi output/" + name + " → v" + version);
    changed(project, id);
  }

  /** Records a check of DevMap on the ticket, whatever its status; history is the caller's. */
  public synchronized void check(String project, String id, String key, String value) {
    Stored s = stored(project, id);
    repo.writeTask(s.folder(), s.task().withCheck(key, value), repo.readTaskBody(s.folder()));
  }

  /** Checks key: a document was written since the ticket came to its status: there is something to approve. */
  public static final String OUTPUT_NEW = "output_new";

  /** FR-105 / FR-130 (6): a pair outside the table is refused and logged. */
  private void refuseOutsideTable(Stored s, TaskStatus from, TaskStatus to, Actor actor) {
    if (!from.next(s.task().assist()).contains(to)) {
      history(s, actor, null, "FR-105", "Từ chối chuyển " + from.code() + " → " + to.code() + " (ngoài bảng CR-04 §7)");
      throw new IllegalArgumentException("Không chuyển được từ " + from.code() + " sang " + to.code() + " (ngoài bảng CR-04 §7)");
    }
  }

  /** Writes the moved ticket, keeps the queue, logs one line "from → to" with its source (FR-130 (5)). */
  private Task move(String project, Stored s, Task updated, Actor actor, String rule, String why) {
    TaskStatus from = s.task().status();
    TaskStatus to = updated.status();
    updated = settle(s, updated).withCheck(OUTPUT_NEW, null);
    updated = to == TaskStatus.WAIT_APPROVAL ? updated : updated.withCheck(Task.LEVEL_RAISED, null);
    repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
    updateQueue(dir(project), s.task().id(), to);
    history(s, actor, null, rule, "Chuyển trạng thái " + from.code() + " → " + to.code() + " · " + rule + (why == null ? "" : " · " + why));
    changed(project, s.task().id());
    if (to == TaskStatus.DONE) {
      releaseDependents(project, s.task().id());
    }
    return updated;
  }

  /**
   * BR-11: whatever way a ticket is closed (push, finish, cancel, manual move), and again when it leaves the closed state (it may have
   * been closed by an older DevMap): open questions and proposals are closed, flags cleared, one line in history.md. questions.json and
   * proposals are written before task.md, so a stop in between leaves an open ticket that can be closed again.
   */
  private Task settle(Stored s, Task next) {
    if (!next.status().isClosed() && !s.task().status().isClosed()) {
      return next;
    }
    String why = next.status() == TaskStatus.CANCELLED ? "ticket bị huỷ" : "không cần trả lời";
    List<String> did = new ArrayList<>();
    int asked = closeOpen(s, why);
    if (asked > 0) {
      did.add("đóng " + asked + " câu hỏi");
    }
    List<Proposal> open = proposals.list(s.folder()).stream().filter(Proposal::open).toList();
    open.forEach(p -> proposals.write(s.folder(), p.closed(why, now())));
    if (!open.isEmpty()) {
      did.add("đóng " + open.size() + " đề xuất");
    }
    if (!s.task().flags().blocking().isEmpty()) {
      did.add("gỡ cờ " + String.join(", ", s.task().flags().blocking()));
    }
    if (!did.isEmpty()) {
      history(s, Actor.DEVMAP, null, "BR-11", "Dọn khi " + (next.status().isClosed() ? "đóng" : "mở lại") + " ticket: "
          + String.join("; ", did) + " (" + why + ")");
    }
    return next.withFlags(next.flags().settled(), now()).withSelfFix(0);
  }

  /** BR-24: brief.md, or analysis.md for a ticket that has one from before. */
  public String requirement(String project, String id) {
    return requirement(stored(project, id));
  }

  String requirement(Stored s) {
    return Brief.of(n -> repo.readDoc(s.folder(), n).orElse(""));
  }

  /** BR-23: the results of the gate in the "Test" column of brief.md. No new version: what the PMO approved did not change. */
  synchronized void caseTests(String project, String id,
      java.util.function.Function<List<Brief.Case>, java.util.Map<String, String>> cells) {
    Stored s = stored(project, id);
    String text = repo.readDoc(s.folder(), Brief.DOC).orElse("");
    String next = text.isBlank() ? text : Brief.withTests(text, cells.apply(Brief.cases(text)));
    if (!next.equals(text)) {
      repo.writeDoc(s.folder(), Brief.DOC, next);
      history(s, Actor.DEVMAP, null, "BR-23", "Điền cột Test của brief.md từ kết quả quality gate");
    }
  }

  private boolean docBlank(Stored s, String doc) {
    return repo.readDoc(s.folder(), doc).map(String::isBlank).orElse(true);
  }

  // ---------------------------------------------------------------- risk level (FR-102 → FR-104)

  /** FR-103 / BR-38: the hard-rule floor of a ticket from its repos and its code so far, committed or not. */
  public RiskLevel.Floor floor(String project, String id) {
    return floor(project, stored(project, id));
  }

  RiskLevel.Floor floor(String project, Stored s) {
    String diff = diffText(project, s);
    RiskLevel.Floor f = RiskLevel.floor(s.task().repos(), diff, project(project).config().room().sensitiveModules());
    List<SelfRules.Protected> zones = projects.self(project) == null ? List.of() : SelfRules.protectedFiles(diff);
    return zones.isEmpty() ? f : new RiskLevel.Floor(RiskLevel.DEEP, "chạm vùng bảo vệ của devmap: " + zones.get(0).zone() + " ("
        + zones.get(0).file() + (zones.size() > 1 ? " và " + (zones.size() - 1) + " file khác" : "") + ")");
  }

  /** What Dev has per repo: worktree, branch, commits. */
  public DevState devState(String project, String id) {
    return devState(project, stored(project, id));
  }

  /** Settings of the project that is DevMap itself, null for every other one. */
  public com.devmap.config.SelfConfig selfConfig(String project) {
    return projects.self(project);
  }

  // ---------------------------------------------------------------- the BRD of DevMap (SD-13, SD-14)

  /** Every docs/BRD*.md of DevMap on its base branch. */
  private java.util.Map<String, String> brdDocs(String project) {
    java.util.Map<String, String> out = new java.util.TreeMap<>();
    com.devmap.config.RepoConfig r = project(project).config().repos().get(0);
    String commit = git.resolveBranch(r.dir(), r.baseBranch());
    if (commit != null) {
      git.listFiles(r.dir(), commit).stream().filter(f -> Brd.FILE.matcher(f).matches())
          .forEach(f -> out.put(f, git.show(r.dir(), commit, f)));
    }
    return out;
  }

  private List<Brd.Change> brdChanges(String project, Stored s) {
    return projects.self(project) == null ? List.of() : Brd.changes(repo.readDoc(s.folder(), Brief.DOC).orElse(""));
  }

  private String brdProblem(String project, Stored s, List<Brd.Change> changes) {
    return changes.isEmpty() || projects.self(project) == null ? null : Brd.problem(changes, brdDocs(project),
        projects.self(project).issued(), java.util.Set.of(s.task().checks().getOrDefault(Task.BRD_CODES, "").split(" ")));
  }

  /** SD-14: a new feature of DevMap names the requirement it belongs to, or proposes one. */
  private void requireBrdProposal(String project, Stored s) {
    if (projects.self(project) == null || !s.task().type().equals("FEAT") || docBlank(s, Brief.DOC)) {
      return;
    }
    java.util.Set<String> known = new java.util.HashSet<>();
    brdDocs(project).forEach((f, t) -> Brd.items(f, t).forEach(i -> known.add(i.code())));
    String brief = repo.readDoc(s.folder(), Brief.DOC).orElse("");
    if (!known.isEmpty() && Brd.changes(brief).isEmpty() && Brd.mentions(brief).stream().noneMatch(known::contains)) {
      throw new IllegalArgumentException("SD-14: brief.md chưa nêu mã BRD nào. Dẫn mã đã có, hoặc đề xuất mục mới bằng khối ```brd "
          + "ở mục 5");
    }
  }

  /** The PMO approves the brief, so its BRD entries too: checked again (another ticket may have taken the number), then given for good. */
  private Task withBrdCodes(String project, Stored s, Task task) {
    List<Brd.Change> changes = brdChanges(project, s);
    String problem = brdProblem(project, s, changes);
    if (problem != null) {
      throw new IllegalArgumentException("Chưa chốt được: " + problem);
    }
    List<String> fresh = changes.isEmpty() ? List.of() : Brd.fresh(changes, brdDocs(project));
    if (fresh.isEmpty()) {
      return task;
    }
    java.util.Map<String, Integer> top = new java.util.TreeMap<>(projects.self(project).issued());
    fresh.forEach(c -> top.merge(c.substring(0, c.indexOf('-')), Integer.parseInt(c.substring(c.indexOf('-') + 1)), Math::max));
    projects.saveSelf(project, projects.self(project).withIssued(top));
    return task.withCheck(Task.BRD_CODES, String.join(" ", fresh));
  }

  /** The BRD entries in the brief as the PMO approved it; what was written into the brief afterwards does not count. */
  List<Brd.Change> approvedBrd(Stored s) {
    String v = s.task().checks().get(Task.APPROVED_BRIEF);
    return v == null ? List.of() : Brd.changes(repo.readVersion(s.folder(), Brief.DOC, Integer.parseInt(v)).orElse(""));
  }

  /** SD-16: files of a DevMap ticket inside a protected zone, by the list of the DevMap that is running; empty for other projects. */
  public List<SelfRules.Protected> protectedFiles(String project, String id) {
    return projects.self(project) == null ? List.of() : SelfRules.protectedFiles(diffText(project, stored(project, id)));
  }

  /** SD-16 / SELF-10: no way around the gate for a protected zone. */
  public void requireMaySkipGate(String project, String id) {
    List<SelfRules.Protected> zones = protectedFiles(project, id);
    if (!zones.isEmpty()) {
      throw new IllegalArgumentException("Không bỏ qua gate được: ticket sửa vùng bảo vệ của devmap (" + zones.get(0).zone() + ": "
          + zones.get(0).file() + "). Xử lý cho gate chạy đạt, hoặc bỏ phần sửa này khỏi ticket");
    }
  }

  /** SD-17: a test that checks less now, with the reason Dev wrote for it in changes.md (null = none yet). */
  public record TestNote(String file, List<String> what, String reason) {
  }

  public List<TestNote> weakenedTests(String project, String id) {
    return weakenedTests(project, stored(project, id));
  }

  private List<TestNote> weakenedTests(String project, Stored s) {
    if (projects.self(project) == null) {
      return List.of();
    }
    java.util.Map<String, String> reasons = CleanReport.reasons(repo.readDoc(s.folder(), "changes.md").orElse(null));
    return SelfRules.weakened(diffText(project, s)).stream().map(w -> {
      String name = w.file().substring(w.file().lastIndexOf('/') + 1).replaceFirst("\\.\\w+$", "");
      return new TestNote(w.file(), w.what(), reasons.entrySet().stream().filter(e -> e.getKey().contains(name)).findFirst()
          .map(java.util.Map.Entry::getValue).orElse(null));
    }).toList();
  }

  String diffText(String project, Stored s) {
    StringBuilder text = new StringBuilder();
    for (DevState.RepoWork w : devState(project, s).repos()) {
      Path wt = Path.of(w.worktree());
      if (w.baseCommit() != null && Files.exists(wt)) {
        try {
          text.append(git.diffText(wt, w.baseCommit(), w.branch())).append('\n');
        } catch (RuntimeException e) {
          // a repo that cannot be read now is checked again on the next move
        }
      }
    }
    return text.toString();
  }

  /** Leaving ANALYSIS: the level never stays below the hard rule (FR-103); the PMO may lower it again at the gate. */
  private Task raiseToFloor(String project, Stored s) {
    Task t = s.task();
    if (repo.readDevState(s.folder()).options().risk() != null) {
      return t; // CR-05: the PMO fixed the level on creation; only the PMO goes below the hard rule (FR-103)
    }
    RiskLevel.Floor f = floor(project, s);
    if (f.level().ordinal() <= t.riskLevel().ordinal()) {
      return t;
    }
    Task raised = t.withRisk(f.level(), now());
    repo.writeTask(s.folder(), raised, repo.readTaskBody(s.folder()));
    history(s, Actor.DEVMAP, null, "FR-103 luật cứng", "Nâng mức rủi ro " + t.riskLevel() + " → " + f.level() + ": " + f.reason());
    return raised;
  }

  /**
   * FR-102: SA proposes the level while analysing, the PMO changes it at any time. An agent never goes below the hard rule (FR-130
   * (7)). LIGHT raised while READY/IMPLEMENT before any approval → WAIT_APPROVAL; the caller stopped Dev safely first (group H).
   */
  public synchronized Task setRisk(String project, String id, String level, String reason, Actor actor) {
    Stored s = stored(project, id);
    Task t = s.task();
    if (t.status().isClosed()) {
      throw new IllegalArgumentException("Ticket đã " + t.status().code());
    }
    RiskLevel want = RiskLevel.parse(level == null ? "" : level);
    if (actor != Actor.PMO && pmoSetLevel(s)) {
      history(s, actor, null, "CR-05", "Giữ mức rủi ro " + t.riskLevel() + " PMO đặt khi tạo ticket; " + actor + " đề xuất " + want);
      return t;
    }
    RiskLevel.Floor f = floor(project, s);
    if (want.ordinal() < f.level().ordinal() && !protectedFiles(project, id).isEmpty()) { // SD-16: not even the PMO
      throw new IllegalArgumentException("Không hạ mức được: " + f.reason());
    }
    RiskLevel to = actor == Actor.PMO ? want : want.max(f.level());
    String why = (reason == null || reason.isBlank() ? "" : ", " + masker.mask(reason.strip()).text())
        + (to != want ? " (luật cứng: " + f.reason() + ")" : "");
    if (to == t.riskLevel()) {
      if (to != want) {
        history(s, actor, null, "FR-103 luật cứng", "Giữ mức rủi ro " + to + ", không hạ xuống " + want + why);
      }
      return t;
    }
    Task updated = t.withRisk(to, now());
    history(s, actor, null, "FR-102", "Đổi mức rủi ro " + t.riskLevel() + " → " + to + why);
    boolean gate = t.riskLevel() == RiskLevel.LIGHT && to != RiskLevel.LIGHT && t.approvalRound() == 0
        && (t.status() == TaskStatus.READY || t.status() == TaskStatus.IMPLEMENT);
    if (!gate) {
      repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
      changed(project, id);
      return updated;
    }
    updated = updated.withStatus(TaskStatus.WAIT_APPROVAL, now());
    if (t.status() == TaskStatus.IMPLEMENT) {
      updated = updated.withFlags(updated.flags().withMidChange(true), now()); // approval returns straight to IMPLEMENT
    }
    return move(project, s, updated, actor, "nhóm H: nâng mức từ Nhẹ, phải chốt giải pháp", null);
  }

  // ---------------------------------------------------------------- the PMO says no (group B, FR-106)

  // ponytail: keyword guess, the PMO corrects it with "Đổi"; an SA classification session if the guess is often wrong
  private static final Pattern REQUIREMENT = Pattern.compile("(?iu)(hiểu sai|hiểu nhầm|sai yêu cầu|không phải ý|sai ý|không đúng ý"
      + "|yêu cầu|nghiệp vụ|business|\\bac-?\\d|tiêu chí|phạm vi|scope|quy tắc|chính sách|thiếu chức năng)");

  /** FR-106: what a "Không đồng ý" points at: misunderstood requirement → ANALYSIS, otherwise a code fault → IMPLEMENT. */
  static TaskStatus route(String feedback) {
    return REQUIREMENT.matcher(feedback).find() ? TaskStatus.ANALYSIS : TaskStatus.IMPLEMENT;
  }

  /**
   * "Không chốt" (WAIT_APPROVAL → ANALYSIS) or "Không đồng ý" (WAIT_CONFIRM → IMPLEMENT | ANALYSIS). Feedback is required; the PMO
   * does not pick where it goes: DevMap routes it and the PMO may change the route afterwards ({@link #reroute}).
   */
  public synchronized Task reject(String project, String id, String feedback, Actor actor) {
    return reject(project, id, feedback, null, actor);
  }

  /** FR-248: what the PMO picks on "Code rườm rà". */
  public static final Map<String, String> VERBOSE = new java.util.TreeMap<>(Map.of("extra_function", "thừa hàm", "duplicate",
      "trùng code có sẵn", "abstraction", "trừu tượng thừa", "complex", "quá phức tạp", "other", "khác"));
  /** Marks the feedback, the owed lesson and the history line of a "Code rườm rà". */
  public static final String VERBOSE_MARK = "Code rườm rà";

  /** FR-248: the result is right but the code is not plain enough: back to IMPLEMENT, whatever the words would route to. */
  public synchronized Task rejectVerbose(String project, String id, List<String> reasons, String location, String note, Actor actor) {
    if (stored(project, id).task().status() != TaskStatus.WAIT_CONFIRM) {
      throw new IllegalArgumentException("Chỉ báo code rườm rà khi ticket đang chờ PMO duyệt kết quả");
    }
    if (reasons == null || reasons.isEmpty() || !VERBOSE.keySet().containsAll(reasons)) {
      throw new IllegalArgumentException("Chọn ít nhất một lý do: " + VERBOSE.values());
    }
    String more = note == null ? "" : note.strip();
    if (reasons.equals(List.of("other")) && more.isEmpty()) {
      throw new IllegalArgumentException("Lý do \"khác\" cần ghi chú");
    }
    String text = VERBOSE_MARK + ": " + String.join(", ", reasons.stream().distinct().map(VERBOSE::get).toList())
        + (location == null || location.isBlank() ? "" : " · vị trí: " + location.strip()) + (more.isEmpty() ? "" : " · " + more);
    return reject(project, id, text, TaskStatus.IMPLEMENT, actor);
  }

  /** BR-40: the PMO's remark on a result, with where it goes already known. */
  public synchronized Task rejectTo(String project, String id, String feedback, TaskStatus route, Actor actor) {
    return reject(project, id, feedback, route, actor);
  }

  /** to: where a result the PMO refused goes, null = DevMap guesses from the words. */
  private Task reject(String project, String id, String feedback, TaskStatus route, Actor actor) {
    requirePmo(actor, "không chốt / không đồng ý");
    Stored s = stored(project, id);
    TaskStatus from = s.task().status();
    if (!from.waitsForPmo()) {
      throw new IllegalArgumentException("Chỉ không chốt / không đồng ý khi ticket đang chờ PMO quyết (" + from.code() + ")");
    }
    if (feedback == null || feedback.strip().length() < 3) {
      throw new IllegalArgumentException("Ghi góp ý (ít nhất một câu) để SA và Dev biết phải sửa gì");
    }
    String text = masker.mask(feedback.strip(), project(project).config().secrets()).text();
    boolean assist = s.task().assist(); // BR-41: no code to send back
    TaskStatus to = from == TaskStatus.WAIT_APPROVAL || assist ? TaskStatus.ANALYSIS : route != null ? route : route(text);
    closeQuestions(project, id, "của vòng trước, PMO đã góp ý", Actor.DEVMAP); // BR-11
    Task updated = s.task().withStatus(to, now())
        .withFeedback(new Task.Feedback(now(), from, to, text, from == TaskStatus.WAIT_CONFIRM && !assist));
    if (from == TaskStatus.WAIT_CONFIRM && !assist) {
      // FR-114, also after "Đổi"
      updated = updated.withCheck("lesson_needed", (route != null ? "" : "PMO không đồng ý: ") + clip(text, 200));
    }
    if (from == TaskStatus.WAIT_CONFIRM && to == TaskStatus.ANALYSIS && !assist) {
      updated = updated.withFlags(updated.flags().withMidChange(true), now());
    }
    return move(project, s, updated, actor, assist ? "PMO không đồng ý tài liệu"
        : from == TaskStatus.WAIT_APPROVAL ? "PMO không chốt (nhóm B)"
        : route != null ? "PMO báo code rườm rà" : "PMO không đồng ý, phân loại: " + routeLabel(to), "góp ý: " + text);
  }

  /** FR-106 "Đổi": the PMO corrects the route of the last "Không đồng ý", as long as the ticket has not moved since. */
  public synchronized Task reroute(String project, String id, Actor actor) {
    requirePmo(actor, "đổi phân loại góp ý");
    Stored s = stored(project, id);
    Task.Feedback f = s.task().feedback();
    if (f == null || f.from() != TaskStatus.WAIT_CONFIRM || f.route() != s.task().status()) {
      throw new IllegalArgumentException("Không có góp ý \"Không đồng ý\" nào để đổi phân loại (ticket đã chuyển bước)");
    }
    TaskStatus to = f.route() == TaskStatus.IMPLEMENT ? TaskStatus.ANALYSIS : TaskStatus.IMPLEMENT;
    Task updated = s.task().withStatus(to, now()).withFeedback(new Task.Feedback(f.at(), f.from(), to, f.text(), false));
    updated = updated.withFlags(updated.flags().withMidChange(to == TaskStatus.ANALYSIS), now());
    return move(project, s, updated, actor, "PMO đổi phân loại góp ý: " + routeLabel(to), null);
  }

  private static String routeLabel(TaskStatus to) {
    return to == TaskStatus.IMPLEMENT ? "lỗi code → Dev" : "hiểu sai yêu cầu → SA";
  }

  // ---------------------------------------------------------------- blocking flags (FR-107 → FR-110)

  /** Flags the PMO clears by hand (FR-108 "hành động gỡ"); file_overlap goes through the overlap choice, sync_conflict through sync. */
  public static final List<String> CLEARABLE = List.of("needs_pmo", "agent_error", "env_unavailable", "depends_on", "base_conflict");

  /**
   * FR-107: one more failed self-check (test, gate, contract) in IMPLEMENT. Above room.max_self_fix attempts the ticket waits for the
   * PMO with a summary; it keeps its status (FR-109). Returns true when the limit was crossed now.
   */
  public synchronized boolean selfFixFailed(String project, String id, String summary) {
    Stored s = stored(project, id);
    Task t = s.task();
    if (t.status() != TaskStatus.IMPLEMENT) {
      return false;
    }
    int max = project(project).config().room().maxSelfFix();
    int n = t.selfFixAttempts() + 1;
    boolean crossed = n > max && t.flags().needsPmo() == null;
    Task updated = t.withSelfFix(n);
    if (crossed) {
      updated = updated.withFlags(updated.flags().withNeedsPmo("Dev tự sửa thất bại " + n + " lần: " + clip(summary, 300)), now());
    }
    repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
    history(s, Actor.DEVMAP, null, "FR-107", "Tự kiểm thất bại lần " + n + "/" + max + (crossed ? ": chờ PMO" : ", Dev tự sửa"));
    changed(project, id);
    return crossed;
  }

  /** FR-108: raises agent_error, env_unavailable or base_conflict with its reason and time; the status does not change (FR-109). */
  public Task block(String project, String id, String flag, String reason) {
    Task.Block b = new Task.Block(clip(masker.mask(reason).text(), 500), now());
    UnaryOperator<Task.Flags> op = switch (flag) {
      case "agent_error" -> f -> f.withAgentError(b);
      case "env_unavailable" -> f -> f.withEnvUnavailable(b);
      case "base_conflict" -> f -> f.withBaseConflict(b);
      default -> throw new IllegalArgumentException("Không có cờ " + flag);
    };
    return flags(project, id, op, Actor.DEVMAP, "Bật cờ " + flag + ": " + b.reason());
  }

  /** FR-108 "gỡ": the PMO (or DevMap once the cause is gone) clears a flag; needs_pmo also restarts the self-fix count. */
  public synchronized Task clearFlag(String project, String id, String flag, Actor actor) {
    if (!CLEARABLE.contains(flag)) {
      throw new IllegalArgumentException("Cờ gỡ được: " + CLEARABLE);
    }
    if (actor == Actor.SA || actor == Actor.DEV) {
      throw new PmoOnlyException("Agent không tự gỡ cờ chặn");
    }
    Stored s = stored(project, id);
    Task t = s.task();
    Task.Flags f = t.flags();
    Task.Flags next = switch (flag) {
      case "needs_pmo" -> f.withNeedsPmo(null);
      case "agent_error" -> f.withAgentError(null);
      case "env_unavailable" -> f.withEnvUnavailable(null);
      case "depends_on" -> f.withDependsOn(List.of());
      default -> f.withBaseConflict(null);
    };
    Task updated = (flag.equals("needs_pmo") ? t.withSelfFix(0) : t).withFlags(next, now());
    repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
    history(s, actor, null, "FR-108", "Gỡ cờ " + flag);
    changed(project, id);
    return updated;
  }

  /**
   * AC-58: the test environment is down and the PMO skips that step. The gate stops counting it, env_unavailable clears, and
   * verify.md always lists it under "Bước đã bỏ qua" ({@link #writeDoc}).
   */
  public synchronized Task skipStep(String project, String id, String step, Actor actor) {
    requirePmo(actor, "bỏ qua bước kiểm");
    if (step == null || step.isBlank()) {
      throw new IllegalArgumentException("Chưa chọn bước bỏ qua");
    }
    requireMaySkipGate(project, id);
    Stored s = stored(project, id);
    List<String> steps = new ArrayList<>(s.task().flags().skippedSteps());
    if (!steps.contains(step.strip())) {
      steps.add(step.strip());
    }
    Task updated = s.task().withFlags(s.task().flags().withSkippedSteps(steps).withEnvUnavailable(null), now());
    repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
    history(s, actor, null, "AC-58", "PMO bỏ qua bước " + step.strip() + " (môi trường test không chạy được)");
    repo.readDoc(s.folder(), "verify.md").ifPresent(v -> repo.writeDoc(s.folder(), "verify.md", withSkipped(v, steps)));
    changed(project, id);
    return updated;
  }

  /** FR-244 / FR-245: verify.md always carries DevMap's own numbers of the clean gate and the simplify step. */
  private String withClean(Stored s, String verify) {
    CleanReport r = repo.readClean(s.folder());
    return r == null || verify.isBlank() ? verify
        : r.into(verify, CleanReport.reasons(repo.readDoc(s.folder(), "changes.md").orElse(null)));
  }

  /** The last clean gate of the ticket, null when it never ran (or is turned off). */
  public CleanReport clean(String project, String id) {
    return repo.readClean(stored(project, id).folder());
  }

  String masked(String text, com.devmap.secret.SecretsConfig secrets) {
    return masker.mask(text, secrets).text();
  }

  /** FR-112: verify.md always carries the section of skipped steps once the PMO skipped any. */
  static String withSkipped(String verify, List<String> steps) {
    if (steps.isEmpty()) {
      return verify;
    }
    String head = "## Bước đã bỏ qua";
    int at = verify.indexOf(head);
    String rest = at < 0 ? "" : verify.substring(at + head.length());
    int next = rest.indexOf("\n## ");
    String before = at < 0 ? verify.stripTrailing() : verify.substring(0, at).stripTrailing();
    String after = at < 0 || next < 0 ? "" : rest.substring(next);
    StringBuilder sb = new StringBuilder(before).append("\n\n").append(head).append(" {#bo-qua}\n\n");
    steps.forEach(st -> sb.append("- ").append(st).append(st.contains(":") ? "" : ": PMO bỏ qua vì môi trường test không chạy được (AC-58)")
        .append('\n'));
    return sb.append(after).toString();
  }

  /** depends_on: SA names tickets that must be Done first; they block READY → IMPLEMENT and clear themselves on DONE. */
  public synchronized Task dependsOn(String project, String id, List<String> others, Actor actor) {
    Stored s = stored(project, id);
    List<String> known = list(project).stream().map(Task::id).toList();
    List<String> wanted = others == null ? List.of() : others.stream().map(String::strip).distinct().toList();
    if (wanted.contains(id) || !known.containsAll(wanted)) {
      throw new IllegalArgumentException("Phụ thuộc phải là mã task khác trong dự án: " + wanted);
    }
    List<String> open = wanted.stream().filter(o -> list(project).stream()
        .anyMatch(t -> t.id().equals(o) && t.status() != TaskStatus.DONE)).toList();
    Task updated = s.task().withFlags(s.task().flags().withDependsOn(open), now());
    repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
    history(s, actor, null, "FR-108", open.isEmpty() ? "Không còn phụ thuộc" : "Cần " + open + " xong trước");
    changed(project, id);
    return updated;
  }

  /** Group G: what the last push round did per repo (PUSHED / FAILED). */
  public synchronized Task pushState(String project, String id, java.util.Map<String, String> state) {
    Stored s = stored(project, id);
    Task updated = s.task().withPushState(state);
    repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
    changed(project, id);
    return updated;
  }

  /** depends_on clears by itself once the other ticket is Done (FR-108). */
  private void releaseDependents(String project, String doneId) {
    for (Stored o : repo.list(dir(project))) {
      if (o.task().flags().dependsOn().contains(doneId)) {
        List<String> left = o.task().flags().dependsOn().stream().filter(x -> !x.equals(doneId)).toList();
        repo.writeTask(o.folder(), o.task().withFlags(o.task().flags().withDependsOn(left), now()), repo.readTaskBody(o.folder()));
        history(o, Actor.DEVMAP, null, "FR-108", doneId + " đã Done: gỡ phụ thuộc" + (left.isEmpty() ? "" : ", còn chờ " + left));
        changed(project, o.task().id());
      }
    }
  }

  private static String clip(String text, int max) {
    String t = text == null ? "" : text.strip();
    return t.length() <= max ? t : t.substring(0, max) + "…";
  }

  // ---------------------------------------------------------------- self-verification by risk level (section 9, FR-111 → FR-115)

  private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

  /** Records (or with value null removes) a self-check of the ticket; one line in history.md. */
  public synchronized Task check(String project, String id, String key, String value, Actor actor) {
    Stored s = stored(project, id);
    Task updated = s.task().withCheck(key, value);
    if (updated.checks().equals(s.task().checks())) {
      return s.task();
    }
    repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
    history(s, actor, null, "mục 9", value == null ? "Bỏ ghi nhận " + key : "Ghi nhận " + key + ": " + clip(value, 200));
    changed(project, id);
    return updated;
  }

  /**
   * FR-111: one piece of evidence: what ran, the (masked) output, when, on which commit. Stored as evidence/&lt;time&gt;-&lt;name&gt;.md
   * in the ticket folder; returns that relative path for verify.md to link.
   */
  public synchronized String evidence(String project, String id, String name, String content) {
    Stored s = stored(project, id);
    String file = "evidence/" + LocalDateTime.now().format(STAMP) + "-" + name.replaceAll("[^A-Za-z0-9_-]", "-") + ".md";
    repo.writeDoc(s.folder(), file, masker.mask(content, project(project).config().secrets()).text());
    history(s, Actor.DEVMAP, null, "FR-111", "Bằng chứng " + file);
    return file;
  }

  /**
   * FR-150: the newest limit lessons, for the cached system prompt (stable until a lesson is added), and the older ones whose tags
   * appear in text (the ticket's request or the PMO's question), for the session prompt.
   */
  public record Lessons(String recent, List<String> older) {
  }

  public Lessons lessons(String project, int limit, String text) {
    List<String> lines = lessons(project).lines().filter(l -> l.startsWith("- ")).toList();
    int from = Math.max(0, lines.size() - limit);
    String recent = lines.isEmpty() ? "" : String.join("\n", lines.subList(from, lines.size())) + "\n";
    String folded = DocFormat.fold(text == null ? "" : text);
    List<String> older = lines.subList(0, from).stream().filter(l -> {
      Matcher m = LESSON.matcher(l);
      return m.matches() && m.group(1) != null && java.util.Arrays.stream(m.group(1).split(","))
          .map(DocFormat::fold).anyMatch(t -> !t.isBlank() && folded.contains(t));
    }).toList();
    return new Lessons(recent, older);
  }

  /** FR-114: the project's lessons.md, part of every agent's cached system prompt. */
  public String lessons(String project) {
    Path f = dir(project).resolve("lessons.md");
    try {
      return Files.exists(f) ? Files.readString(f) : "";
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  /** FR-150: a lesson line "- date · ticket · [tag, tag] text"; group 1 = tags (may be null), group 2 = text. */
  private static final Pattern LESSON = Pattern.compile("^- [^·]*·[^·]*· (?:\\[([^\\]]*)] )?(.*)$");

  public synchronized String addLesson(String project, String id, String text, Actor actor) {
    return addLesson(project, id, text, List.of(), actor);
  }

  /**
   * FR-114: SA adds one line to lessons.md for a bug after deploy or a code fault the PMO refused; it settles lesson_needed. FR-150:
   * tags (tiền, phân quyền…) let a long list load only what concerns a ticket; a lesson already there is not added twice.
   */
  public synchronized String addLesson(String project, String id, String text, List<String> tags, Actor actor) {
    if (text == null || text.strip().length() < 10) {
      throw new IllegalArgumentException("Bài học cần một câu cụ thể: lỗi gì, vì sao lọt, lần sau kiểm gì");
    }
    Stored s = stored(project, id);
    String clean = masker.mask(text.strip().replaceAll("\\s+", " "), project(project).config().secrets()).text();
    String old = lessons(project);
    // FR-249: owed for a "Code rườm rà": tagged clean-code whatever SA passed, and merged with a lesson that says nearly the same
    boolean cleanCode = s.task().checks().getOrDefault("lesson_needed", "").startsWith(VERBOSE_MARK);
    List<String> all = new ArrayList<>(tags == null ? List.of() : tags);
    if (cleanCode) {
      all.add(CLEAN_TAG);
    }
    String same = old.lines().filter(l -> {
      Matcher m = LESSON.matcher(l);
      return m.matches() && (DocFormat.fold(m.group(2)).equals(DocFormat.fold(clean))
          || cleanCode && m.group(1) != null && m.group(1).contains(CLEAN_TAG) && alike(m.group(2), clean));
    }).findFirst().orElse(null);
    String tagged = all.isEmpty() ? "" : "[" + String.join(", ", all.stream().map(String::strip)
        .filter(t -> !t.isEmpty()).map(t -> t.toLowerCase(java.util.Locale.ROOT)).distinct().toList()) + "] ";
    String line = same != null ? same + "\n" : "- " + now().substring(0, 10) + " · " + id + " · " + tagged + clean + "\n";
    if (same == null) {
      Yaml.writeText(dir(project).resolve("lessons.md"), (old.isBlank() ? "# Bài học của dự án\n\n" : old) + line);
    }
    check(project, id, "lesson_needed", null, actor);
    check(project, id, "lesson", line.strip(), actor);
    history(s, actor, null, "FR-114", "Thêm bài học vào lessons.md");
    return line.strip();
  }

  private static final String CLEAN_TAG = "clean-code";

  /** Two lessons sharing most of their words say the same thing. */
  private static boolean alike(String a, String b) {
    Set<String> x = new LinkedHashSet<>(List.of(DocFormat.fold(a).split("[^a-z0-9]+")));
    Set<String> y = new LinkedHashSet<>(List.of(DocFormat.fold(b).split("[^a-z0-9]+")));
    long both = x.stream().filter(y::contains).count();
    return both * 10 >= Math.min(x.size(), y.size()) * 7L;
  }

  /**
   * FR-250: how plain the code got in a month: unused functions and duplicates the clean gate blocked, average cognitive complexity of a
   * new function, share of added lines the simplify step removed, and how often the PMO pressed "Code rườm rà".
   */
  public record CleanStats(int unusedBlocked, int duplicatesBlocked, double avgNewComplexity, int simplifiedPct, int verbose) {
  }

  private static final Pattern COUNT = Pattern.compile("(\\w+) (\\d+)");

  private static CleanStats cleanStats(List<List<String>> tickets) {
    Map<String, Integer> blocked = new java.util.TreeMap<>();
    int verbose = 0;
    long functions = 0;
    long complexity = 0;
    long before = 0;
    long after = 0;
    for (List<String> lines : tickets) {
      Matcher last = null;
      for (String l : lines) {
        verbose += l.contains("PMO báo code rườm rà") ? 1 : 0;
        Matcher found = CleanReport.FOUND.matcher(l);
        if (found.find()) {
          COUNT.matcher(found.group(1)).results().forEach(r -> blocked.merge(r.group(1), Integer.parseInt(r.group(2)), Integer::sum));
        }
        Matcher fresh = CleanReport.NEW_CODE.matcher(l);
        last = fresh.find() ? fresh : last; // every gate run repeats it: only the final code counts
        Matcher smaller = CleanReport.SMALLER.matcher(l);
        if (smaller.find()) {
          before += Long.parseLong(smaller.group(1));
          after += Long.parseLong(smaller.group(2));
        }
      }
      if (last != null) {
        functions += Long.parseLong(last.group(1));
        complexity += Long.parseLong(last.group(2));
      }
    }
    return new CleanStats(blocked.getOrDefault("unused", 0), blocked.getOrDefault("duplicate", 0),
        functions == 0 ? 0 : Math.round(10.0 * complexity / functions) / 10.0, before == 0 ? 0 : (int) (100 * (before - after) / before),
        verbose);
  }

  /** FR-115: quality of a project in a month (yyyy-MM), counted from the history.md lines DevMap writes. */
  public record Quality(String month, int tickets, int verified, int firstPass, int pmoRejected, int reopenedForBug,
      double avgSelfFix, java.util.Map<String, Long> avgTokensByRisk, CleanStats clean, List<LevelStats> byLevel) {
  }

  /**
   * BRD §2 / Q1, over the tickets that were done in the month, by the level they had then: how many the PMO reported a bug on later (up
   * to today), and the median cost of one ticket over its whole life.
   */
  public record LevelStats(Level level, int done, int bugAfter, double medianUsd) {
  }

  private static final String LEVEL_NAME = "(" + String.join("|", Arrays.stream(Level.values())
      .flatMap(l -> java.util.stream.Stream.of(l.label(), l.name())).toList()) + ")";
  private static final Pattern LEVEL_CHANGE = Pattern.compile(LEVEL_NAME + " → " + LEVEL_NAME);
  private static final Pattern DONE_LINE = Pattern.compile("(Chuyển trạng thái|Đổi trạng thái bằng tay) \\w+ → done\\b");

  private List<LevelStats> byLevel(String project, String month) {
    Map<String, Double> usd = new java.util.HashMap<>();
    new com.devmap.agent.TokenLog().read(dir(project)).forEach(e -> usd.merge(e.ticket(), e.costUsd(), Double::sum));
    Map<Level, List<Double>> costs = new java.util.EnumMap<>(Level.class);
    Map<Level, Integer> bugs = new java.util.EnumMap<>(Level.class);
    for (Stored s : repo.list(dir(project))) {
      List<String> lines = repo.readDoc(s.folder(), "history.md").orElse("").lines().toList();
      int at = 0;
      while (at < lines.size() && !(lines.get(at).startsWith("- " + month) && DONE_LINE.matcher(lines.get(at)).find())) {
        at++;
      }
      if (at == lines.size()) {
        continue;
      }
      List<String> after = lines.subList(at + 1, lines.size());
      Level level = after.stream().map(LEVEL_CHANGE::matcher).filter(Matcher::find).findFirst().map(m -> levelNamed(m.group(1)))
          .orElse(Level.of(s.task())); // raised since: the level it had when it was done is the first one changed from
      costs.computeIfAbsent(level, k -> new ArrayList<>()).add(usd.getOrDefault(s.task().id(), 0.0));
      bugs.merge(level, after.stream().anyMatch(l -> l.contains("Báo bug bugs/")) ? 1 : 0, Integer::sum);
    }
    return costs.entrySet().stream().map(e -> new LevelStats(e.getKey(), e.getValue().size(), bugs.get(e.getKey()), median(e.getValue())))
        .toList();
  }

  private static Level levelNamed(String text) {
    return Arrays.stream(Level.values()).filter(l -> l.label().equals(text) || l.name().equals(text)).findFirst().orElseThrow();
  }

  private static double median(List<Double> values) {
    List<Double> v = values.stream().sorted().toList();
    int mid = v.size() / 2;
    return v.size() % 2 == 1 ? v.get(mid) : (v.get(mid - 1) + v.get(mid)) / 2;
  }

  private static final Pattern TOKENS = Pattern.compile("token vào (\\d+) \\(cache đọc \\d+\\), ra (\\d+)");

  public Quality quality(String project, String month) {
    int tickets = 0;
    int verified = 0;
    int firstPass = 0;
    int rejected = 0;
    int bugs = 0;
    int selfFix = 0;
    java.util.Map<String, long[]> tokens = new java.util.TreeMap<>();
    List<List<String>> histories = new ArrayList<>();
    for (Stored s : repo.list(dir(project))) {
      List<String> lines = repo.readDoc(s.folder(), "history.md").orElse("").lines()
          .filter(l -> l.startsWith("- " + month)).toList();
      if (lines.isEmpty()) {
        continue;
      }
      tickets++;
      histories.add(lines);
      String firstExit = lines.stream().filter(l -> l.contains("Chuyển trạng thái verify → ")).findFirst().orElse(null);
      if (firstExit != null) {
        verified++;
        firstPass += firstExit.contains("verify → wait_confirm") ? 1 : 0;
      }
      rejected += (int) lines.stream().filter(l -> l.contains("PMO không đồng ý")).count();
      bugs += (int) lines.stream().filter(l -> l.contains("Báo bug bugs/")).count();
      selfFix += (int) lines.stream().filter(l -> l.contains("Tự kiểm thất bại lần")).count();
      long sum = 0;
      for (String l : lines) {
        Matcher m = TOKENS.matcher(l);
        if (m.find()) {
          sum += Long.parseLong(m.group(1)) + Long.parseLong(m.group(2));
        }
      }
      long[] acc = tokens.computeIfAbsent(s.task().riskLevel().name(), k -> new long[2]);
      acc[0] += sum;
      acc[1]++;
    }
    java.util.Map<String, Long> avg = new java.util.TreeMap<>();
    tokens.forEach((k, v) -> avg.put(k, v[1] == 0 ? 0 : v[0] / v[1]));
    return new Quality(month, tickets, verified, firstPass, rejected, bugs, tickets == 0 ? 0 : (double) selfFix / tickets, avg,
        cleanStats(histories), byLevel(project, month));
  }

  // ---------------------------------------------------------------- pause, resume, cancel, restore (group H)

  /** Group H: the caller stopped the agents safely; code stays uncommitted. previous_status remembers where to resume. */
  public synchronized Task pause(String project, String id, Actor actor) {
    requirePmo(actor, "tạm dừng ticket");
    Stored s = stored(project, id);
    TaskStatus from = s.task().status();
    refuseOutsideTable(s, from, TaskStatus.PAUSED, actor);
    return move(project, s, s.task().withStatus(TaskStatus.PAUSED, now()).withPrevious(from), actor, "PMO tạm dừng (nhóm H)", null);
  }

  /** Group H: back to previous_status; the caller pulls the base branch before Dev goes on when that is IMPLEMENT. */
  public synchronized Task resume(String project, String id, Actor actor) {
    requirePmo(actor, "tiếp tục ticket");
    Stored s = stored(project, id);
    if (s.task().status() != TaskStatus.PAUSED) {
      throw new IllegalArgumentException("Ticket không ở trạng thái tạm dừng");
    }
    TaskStatus to = s.task().previousStatus() == null ? TaskStatus.ANALYSIS : s.task().previousStatus();
    refuseOutsideTable(s, TaskStatus.PAUSED, to, actor);
    return move(project, s, s.task().withStatus(to, now()).withPrevious(null), actor, "PMO tiếp tục (nhóm H)", null);
  }

  /** Group H / D-66: from any state but DONE; documents, branch and local WIP stay, so "Khôi phục" can bring it back. */
  public synchronized Task cancel(String project, String id, String reason, Actor actor) {
    requirePmo(actor, "huỷ ticket");
    Stored s = stored(project, id);
    TaskStatus from = s.task().status();
    if (from.isClosed()) {
      throw new IllegalArgumentException("Ticket đã " + from.code());
    }
    refuseOutsideTable(s, from, TaskStatus.CANCELLED, actor);
    String why = reason == null || reason.isBlank() ? null : masker.mask(reason.strip(), project(project).config().secrets()).text();
    history(s, actor, "Huỷ ticket từ " + from.code() + (why == null ? "" : ", lý do: " + why));
    return move(project, s, s.task().withStatus(TaskStatus.CANCELLED, now()).withPrevious(null), actor, "PMO huỷ (nhóm H)", null);
  }

  /** Group H "Khôi phục": CANCELLED → ANALYSIS; everything kept at cancel time is still there. */
  public synchronized Task restoreCancelled(String project, String id, Actor actor) {
    requirePmo(actor, "khôi phục ticket đã huỷ");
    Stored s = stored(project, id);
    if (s.task().status() != TaskStatus.CANCELLED) {
      throw new IllegalArgumentException("Chỉ khôi phục được ticket đã huỷ");
    }
    return move(project, s, s.task().withStatus(TaskStatus.ANALYSIS, now()), actor, "PMO khôi phục (nhóm H)", null);
  }

  private static void requirePmo(Actor actor, String what) {
    if (actor != Actor.PMO) {
      throw new PmoOnlyException("Chỉ PMO được " + what);
    }
  }

  public Doc readDoc(String project, String id, String name) {
    Stored s = stored(project, id);
    if (!TaskRepository.isDocName(name)) {
      throw new IllegalArgumentException("Tài liệu không hợp lệ: " + name);
    }
    String content = repo.readDoc(s.folder(), name).orElseThrow(() -> new NoSuchElementException("Chưa có " + name));
    return new Doc(name, content, repo.versionCount(s.folder(), name), TaskDocs.PMO_EDITABLE.contains(name), 0);
  }

  public synchronized Doc writeDoc(String project, String id, String name, String content, Actor actor) {
    Stored s = stored(project, id);
    if (!TaskRepository.isDocName(name) || name.equals("task.md") || name.equals("spec.json")) {
      throw new IllegalArgumentException("Không ghi được tài liệu: " + name);
    }
    if (actor == Actor.PMO && !TaskDocs.PMO_EDITABLE.contains(name)) {
      throw new IllegalArgumentException("PMO chỉ sửa tay được " + TaskDocs.PMO_EDITABLE);
    }
    SecretMasker.Result masked = masker.mask(content == null ? "" : content, project(project).config().secrets());
    String text = DocFormat.normalize(name, name.equals("verify.md") ? withSkipped(withClean(s, masked.text()),
        s.task().flags().skippedSteps()) : masked.text());
    if (name.equals(Brief.DOC) && !text.isBlank()) {
      String brd = brdProblem(project, s, Brd.changes(text));
      if (brd != null) {
        throw new IllegalArgumentException("brief.md chưa ghi được: " + brd);
      }
      text = Brief.keepTests(text, repo.readDoc(s.folder(), name).orElse(""));
    }
    if (text.equals(repo.readDoc(s.folder(), name).orElse(null))) {
      return new Doc(name, text, repo.versionCount(s.folder(), name), true, masked.count());
    }
    repo.writeDoc(s.folder(), name, text);
    String note = "Sửa " + name;
    if (TaskDocs.VERSIONED.contains(name)) {
      int v = repo.saveVersion(s.folder(), name, text);
      repo.writeTask(s.folder(), s.task().withVersion(s.task().version() + 1, now()), repo.readTaskBody(s.folder()));
      note += " → v" + v;
    }
    history(s, actor, note + (masked.count() > 0 ? ", đã che " + masked.count() + " giá trị" : ""));
    changed(project, id);
    return new Doc(name, text, repo.versionCount(s.folder(), name), true, masked.count());
  }

  /** FR-143: a task.md from before FR-134 gets its "Tóm tắt" section (the cleaned request of spec.json); true when it changed. */
  public synchronized boolean addTaskSummary(String project, String id) {
    Stored s = stored(project, id);
    String body = repo.readTaskBody(s.folder());
    int at = body.indexOf(REQUEST_HEAD);
    if (at < 0 || DocFormat.section("task.md", body, "tom-tat") != null) {
      return false;
    }
    String brief = repo.readSpec(s.folder()).summary();
    repo.writeTask(s.folder(), s.task(), body.substring(0, at) + "## Tóm tắt\n\n" + (brief == null || brief.isBlank()
        ? s.task().title() : brief) + "\n\n" + body.substring(at));
    return true;
  }

  /** FR-142: lint of the ticket's documents; index.json is refreshed on the way (FR-141). */
  public List<DocLint.Issue> lint(String project, String id) {
    Stored s = stored(project, id);
    Map<String, String> docs = new java.util.TreeMap<>();
    TaskDocs.ALL.forEach(n -> repo.readDoc(s.folder(), n).ifPresent(c -> docs.put(n, c)));
    repo.writeIndex(s.folder());
    var cfg = project(project).config();
    return DocLint.lint(docs, cfg.docs().limits(), t -> masker.mask(t, cfg.secrets()).count());
  }

  public String version(String project, String id, String doc, int n) {
    if (!TaskDocs.VERSIONED.contains(doc)) {
      throw new IllegalArgumentException("Không có version cho " + doc);
    }
    Stored s = stored(project, id);
    return repo.readVersion(s.folder(), doc, n).orElseThrow(() -> new NoSuchElementException(doc + " không có v" + n));
  }

  /**
   * FR-80 / AC-38 "Hoàn tác": version n of the document becomes the newest version again (a new version, so the undo itself can be
   * undone and the diff stays readable).
   */
  public synchronized Doc restore(String project, String id, String doc, int n, Actor actor) {
    String content = version(project, id, doc, n);
    Doc d = writeDoc(project, id, doc, content, Actor.DEVMAP);
    note(project, id, actor, "Hoàn tác " + doc + " về nội dung v" + n + " (→ v" + d.versions() + ")");
    return d;
  }

  /** FR-88: changes the flags of a ticket; note (may be null) goes to history.md. */
  public synchronized Task flags(String project, String id, UnaryOperator<Task.Flags> change, Actor actor, String note) {
    Stored s = stored(project, id);
    Task.Flags wanted = change.apply(s.task().flags());
    Task.Flags next = s.task().status().isClosed() ? wanted.settled() : wanted; // nothing raises a flag on a closed ticket
    if (next.equals(s.task().flags())) {
      return s.task();
    }
    Task updated = s.task().withFlags(next, now());
    repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
    if (note != null) {
      history(s, actor, note);
    }
    changed(project, id);
    return updated;
  }

  /**
   * FR-85 / AC-41 / CR-04 §12: rewrites task.md files that still carry an old status code or no risk_level, once, with a log line.
   * The old file is kept as task.md.bak; a ticket without a level gets STANDARD, raised by the hard rule (FR-103); a ticket past the
   * solution gate gets approval_round 1. The body and every other document stay byte for byte.
   */
  public int migrate() {
    int n = 0;
    for (Project p : projects.list()) {
      if (p.error() != null || !Files.isDirectory(Path.of(p.dataDir()))) {
        continue;
      }
      for (Stored s : repo.list(Path.of(p.dataDir()))) {
        synchronized (this) {
          Task t = s.task();
          boolean approved = t.flags().approvedPlan() != null;
          if (!repo.needsMigration(s.folder())) {
            if (t.approvalRound() == 0 && approved) { // migrated by the first CR-04 build, which left approval_round at 0
              repo.writeTask(s.folder(), t.withApprovalRound(1), repo.readTaskBody(s.folder()));
              history(s, Actor.DEVMAP, "Migration luồng CR-04: đã được PMO chốt (plan.md v" + t.flags().approvedPlan()
                  + "), approval_round = 1");
              n++;
            }
            continue;
          }
          repo.backupTask(s.folder());
          RiskLevel.Floor f = floor(p.name(), s);
          RiskLevel level = t.riskLevel().max(f.level());
          // every pre-CR-04 ticket past the gate went through the PMO's approval (no LIGHT skip existed)
          TaskStatus at = t.status() == TaskStatus.PAUSED && t.previousStatus() != null ? t.previousStatus() : t.status();
          int round = Math.max(t.approvalRound(), approved || at.isApproved() || at == TaskStatus.DONE ? 1 : 0);
          repo.writeTask(s.folder(), t.withRisk(level, t.updated()).withApprovalRound(round), repo.readTaskBody(s.folder()));
          history(s, Actor.DEVMAP, "Migration luồng CR-04: trạng thái " + t.status().code() + ", mức rủi ro " + level
              + (f.level() == level && level != RiskLevel.STANDARD ? " (luật cứng: " + f.reason() + ")" : "")
              + (round > 0 ? ", đã được PMO chốt" : "")
              + (t.reopened() > 0 ? ", mở lại " + t.reopened() + " lần" : "") + "; bản cũ ở task.md.bak");
          n++;
        }
      }
    }
    return n;
  }

  @EventListener(ApplicationReadyEvent.class)
  public void migrateOnStart() {
    try {
      migrate();
    } catch (RuntimeException e) {
      // a broken project must not stop DevMap; its tickets still read through TaskStatus.parse
    }
  }

  /** Unified diff between two versions of brief.md, analysis.md or plan.md (FR-09); test results are no change of the text. */
  public String diff(String project, String id, String doc, int from, int to) {
    UnaryOperator<String> plain = doc.equals(Brief.DOC) ? Brief::withoutTests : t -> t;
    List<String> a = plain.apply(version(project, id, doc, from)).lines().toList();
    List<String> b = plain.apply(version(project, id, doc, to)).lines().toList();
    return String.join("\n", UnifiedDiffUtils.generateUnifiedDiff(doc + " v" + from, doc + " v" + to, a, DiffUtils.diff(a, b), 3));
  }

  /** FR-10: "Báo bug" / "Bổ sung logic" on a Done ticket; same code, entry in bugs/, back to SA analysis. */
  public synchronized Task reopen(String project, String id, String kind, String description, Actor actor) {
    if (actor != Actor.PMO) {
      throw new PmoOnlyException("Chỉ PMO được mở lại ticket");
    }
    boolean bug = "bug".equals(kind);
    if (!bug && !"logic".equals(kind)) {
      throw new IllegalArgumentException("kind phải là bug hoặc logic");
    }
    if (description == null || description.isBlank()) {
      throw new IllegalArgumentException("Chưa mô tả bug/logic cần bổ sung");
    }
    Stored s = stored(project, id);
    if (s.task().status() != TaskStatus.DONE) {
      throw new IllegalArgumentException("Chỉ mở lại được ticket đã Done");
    }
    ProjectConfig cfg = project(project).config();
    SecretMasker.Result desc = masker.mask(description.strip(), cfg.secrets());
    String prefix = bug ? "BUG" : "LOGIC";
    long n = repo.docs(s.folder()).stream().filter(d -> d.startsWith("bugs/" + prefix + "-")).count() + 1;
    String entry = String.format("bugs/%s-%02d.md", prefix, n);
    String now = now();
    repo.writeDoc(s.folder(), entry, "# " + entry.substring(5, entry.length() - 3) + " – " + now + "\n\n" + desc.text() + "\n");

    Task updated = settle(s, s.task().reopen(now));
    if (bug) {
      updated = updated.withCheck("lesson_needed", "bug sau deploy " + entry); // FR-114: regression test + a line in lessons.md
    }
    repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
    RequestCleaner.Cleaned cleaned = cleaner.clean(desc.text());
    List<String> modules = cleaner.mentioned(desc.text(), moduleNames(cfg));
    repo.writeSpec(s.folder(), new Spec(id, project, bug ? "REOPEN_BUG" : "ADD_LOGIC",
        modules.isEmpty() ? repo.readSpec(s.folder()).targetModules() : modules,
        cleaned.summary().isBlank() ? s.task().title() : cleaned.summary(), cleaned.constraints(), entry));
    history(s, actor, (bug ? "Báo bug " : "Bổ sung logic ") + entry + ", mở lại lần " + updated.reopened());
    changed(project, id);
    return updated;
  }

  /**
   * D-72 / D-92: the PMO moves a ticket by hand to any other state, with a reason (like Jira "change status"). Skips the table of
   * CR-04 §7 and the gate/push checks on purpose: it is the PMO's way out, not a step of the flow. Into PAUSED keeps the state to
   * resume to.
   */
  public synchronized Task forceStatus(String project, String id, String toCode, String reason, Actor actor) {
    return forceStatus(project, id, toCode, reason, null, actor);
  }

  /** keepQuestions: what the PMO chose for the open questions (BR-11); null is refused while there are any and the ticket stays open. */
  public synchronized Task forceStatus(String project, String id, String toCode, String reason, Boolean keepQuestions, Actor actor) {
    if (actor != Actor.PMO) {
      throw new PmoOnlyException("Chỉ PMO được đổi trạng thái bằng tay");
    }
    if (reason == null || reason.isBlank()) {
      throw new IllegalArgumentException("Chưa ghi lý do đổi trạng thái");
    }
    Stored s = stored(project, id);
    TaskStatus from = s.task().status();
    TaskStatus to = TaskStatus.parse(toCode);
    if (from == to) {
      throw new IllegalArgumentException("Ticket đã ở " + to.code());
    }
    if (s.task().assist() && to.next(true).isEmpty()) {
      throw new IllegalArgumentException("Ticket " + Level.of(s.task()).label() + " không có bước " + to.code());
    }
    int asked = questions(s).size();
    if (asked > 0 && !to.isClosed()) {
      if (keepQuestions == null) {
        throw new IllegalArgumentException("Còn " + asked + " câu hỏi chờ bạn: chọn giữ hay đóng trước khi đổi trạng thái");
      }
      if (!keepQuestions) {
        closeQuestions(project, id, "PMO đổi trạng thái bằng tay", actor);
      }
    }
    SecretMasker.Result why = masker.mask(reason.strip(), project(project).config().secrets());
    Task updated = settle(s, s.task().withStatus(to, now()).withPrevious(to == TaskStatus.PAUSED ? from : null));
    repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
    updateQueue(dir(project), id, to);
    history(s, actor, "Đổi trạng thái bằng tay " + from.code() + " → " + to.code() + ", lý do: " + why.text());
    changed(project, id);
    if (to == TaskStatus.DONE) {
      releaseDependents(project, id);
    }
    return updated;
  }

  /** Repos the ticket touches; they get a worktree each when Dev starts. Fixed once the ticket is Done. */
  public synchronized Task setRepos(String project, String id, List<String> names, Actor actor) {
    Stored s = stored(project, id);
    if (s.task().status().isClosed()) {
      throw new IllegalArgumentException("Ticket đã " + s.task().status().code());
    }
    List<String> known = project(project).config().repos().stream().map(RepoConfig::name).toList();
    List<String> wanted = names == null ? List.of() : names.stream().distinct().toList();
    if (!known.containsAll(wanted)) {
      throw new IllegalArgumentException("Repo phải thuộc dự án: " + known);
    }
    Task t = s.task();
    Task updated = t.withRepos(wanted, now());
    repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
    history(s, actor, "Repo của ticket: " + wanted);
    changed(project, id);
    return updated;
  }

  /**
   * SA names the branch in short English ("order-cancel-refund") once it understands the ticket: the default slug comes from the
   * Vietnamese title. Only before the branch exists in any repo, so a renamed branch never orphans commits.
   */
  public synchronized Task setBranch(String project, String id, String english, Actor actor) {
    Stored s = stored(project, id);
    if (!devState(project, s).repos().isEmpty()) {
      throw new IllegalArgumentException("Branch " + s.task().branch() + " đã được tạo, không đổi tên được nữa");
    }
    String words = String.join("-", Arrays.stream(RequestCleaner.slug(english).split("-")).limit(4).toList());
    String key = s.task().externalRef();
    String code = key != null && s.task().branch().contains(key) ? key : id; // the branch already carries the Jira key: keep it
    String branch = project(project).config().branchPatterns().get(s.task().type()).replace("{code}", code).replace("{slug}", words);
    if (branch.equals(s.task().branch())) {
      return s.task();
    }
    Task updated = s.task().withBranch(branch, now());
    repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
    history(s, actor, "Branch của ticket: " + branch);
    changed(project, id);
    return updated;
  }

  /** PROMPT_JIRA FR-176: Jira keys into the T-n table of plan.md; DevMap's bookkeeping, so no new plan version and no agent sync. */
  public synchronized void writePlanKeys(String project, String id, java.util.Map<String, String> keys) {
    Stored s = stored(project, id);
    String plan = repo.readDoc(s.folder(), "plan.md").orElse(null);
    String next = PlanItems.withJiraKeys(plan, keys);
    if (next != null && !next.equals(plan)) {
      repo.writeDoc(s.folder(), "plan.md", next);
      changed(project, id);
    }
  }

  /**
   * PROMPT_JIRA FR-176 / FR-177: records the key of the ticket's top issue on Jira. While no repo has the branch yet, the branch takes
   * the key in place of the ticket code (the project's pattern otherwise unchanged); a branch already created is moved to the key by
   * {@link TicketGitService#useJiraKey} ({@link JiraKeyed}).
   * renameBranch false: the key is a parent shared with other tickets, so the branch keeps the ticket code.
   */
  public synchronized Task setExternalRef(String project, String id, String key, boolean renameBranch, Actor actor) {
    Stored s = stored(project, id);
    if (key != null && renameBranch && s.task().branch() != null && s.task().branch().contains(id)
        && !devState(project, s).repos().isEmpty()) {
      events.publishEvent(new JiraKeyed(project, id, key)); // also when the key is not new: a move that failed is tried again
    }
    if (key == null || key.equals(s.task().externalRef())) {
      return s.task();
    }
    Task updated = s.task().withExternalRef(key, now());
    String note = "Jira: issue " + key;
    String branch = s.task().branch();
    if (renameBranch && branch != null && branch.contains(id) && devState(project, s).repos().isEmpty()) {
      updated = updated.withBranch(branch.replace(id, key), now());
      note += ", branch đổi thành " + updated.branch();
    }
    repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
    history(s, actor, note);
    changed(project, id);
    return updated;
  }

  /**
   * SA names the ticket in full English after the feature it changes, only when the PMO left the title blank (the title is still the
   * first sentence of the request). A title the PMO typed stays.
   */
  public synchronized Task setTitle(String project, String id, String english, Actor actor) {
    Stored s = stored(project, id);
    String title = masker.mask(english.strip().replaceAll("\\s+", " "), project(project).config().secrets()).text();
    if (title.isBlank() || !untitled(s)) {
      return s.task();
    }
    Task updated = s.task().withTitle(title, now());
    repo.writeTask(s.folder(), updated, repo.readTaskBody(s.folder()));
    history(s, actor, "Tiêu đề ticket: " + title);
    changed(project, id);
    return updated;
  }

  /** The title is still the first sentence of the request: neither the PMO nor the SA named the ticket. */
  public boolean untitled(String project, String id) {
    return untitled(stored(project, id));
  }

  private boolean untitled(Stored s) {
    return s.task().title().equals(fallbackTitle(originalRequest(repo.readTaskBody(s.folder()))));
  }

  /** AIR-13 / FR-31: SA verifies only code that passed the quality gate as it is now (committed or not: Dev never commits). */
  private void requireGatePassed(String project, Stored s) {
    DevState dev = devState(project, s);
    List<String> problems = new ArrayList<>();
    for (String name : s.task().repos()) {
      DevState.RepoWork w = dev.repo(name);
      if (w == null) {
        problems.add(name + ": chưa tạo worktree");
        continue;
      }
      Path wt = Path.of(w.worktree());
      if (w.gateHead() == null || !w.gateHead().equals(git.workTree(wt, w.branch()))) {
        problems.add(name + ": quality gate chưa đạt trên code hiện tại");
      }
    }
    if (!problems.isEmpty()) {
      throw new IllegalArgumentException("Chưa chuyển sang kiểm chứng được: " + String.join("; ", problems));
    }
  }

  /** FR-27: Done only after the verified commit of every changed repo was pushed through "Xác nhận push". */
  private void requirePushed(String project, Stored s) {
    List<String> missing = devState(project, s).repos().stream()
        // changed = new commits, or code not committed yet (on disk or parked): the push makes its one commit
        .filter(w -> !git.tip(Path.of(w.worktree()), w.branch()).equals(w.baseCommit())
            || !git.workTree(Path.of(w.worktree()), w.branch()).equals(git.tree(Path.of(w.worktree()), w.baseCommit())))
        .filter(w -> w.pushedHead() == null || !git.tree(Path.of(w.worktree()), w.pushedHead()).equals(w.gateHead()))
        .map(DevState.RepoWork::repo).toList();
    if (!missing.isEmpty()) {
      throw new IllegalArgumentException("Chưa push commit đã kiểm chứng ở " + missing + "; dùng \"Xác nhận push\"");
    }
  }

  /** queue.yml as it is, tickets that no longer belong there included (INV-1). */
  public List<String> queueIds(String project) {
    return repo.readQueue(dir(project));
  }

  /** Number of stored versions of a document. */
  public int versions(Stored s, String doc) {
    return repo.versionCount(s.folder(), doc);
  }

  /**
   * BR-06 / INV-1: closed tickets an older DevMap or a crash left with something waiting: closed like any other, one line in history.md
   * each. Returns how many were tidied; a second run finds none.
   */
  public int settleClosed(String project) {
    int n = 0;
    for (Stored s : repo.list(dir(project))) {
      if (!s.task().status().isClosed() || s.task().dormant() && s.task().flags().blocking().isEmpty()) {
        continue;
      }
      synchronized (this) {
        Task t = s.task();
        boolean waits = allQuestions(s).stream().anyMatch(Question::open) || proposals.list(s.folder()).stream().anyMatch(Proposal::open)
            || !t.flags().blocking().isEmpty();
        if (waits) {
          repo.writeTask(s.folder(), settle(s, t), repo.readTaskBody(s.folder()));
          changed(project, t.id());
          n++;
        }
        if (repo.readQueue(dir(project)).contains(t.id())) {
          updateQueue(dir(project), t.id(), t.status());
          history(s, Actor.DEVMAP, null, "INV-1", "Bỏ ticket đã đóng khỏi hàng đợi");
          n += waits ? 0 : 1;
        }
      }
    }
    return n;
  }

  /** Ready tickets in the order the PMO set (FR-07); no priorities. */
  public List<Task> queue(String project) {
    List<Task> tasks = list(project);
    return repo.readQueue(dir(project)).stream()
        .flatMap(id -> tasks.stream().filter(t -> t.id().equals(id) && t.status() == TaskStatus.READY)).toList();
  }

  public synchronized List<Task> reorderQueue(String project, List<String> order) {
    Set<String> ready = new LinkedHashSet<>(queue(project).stream().map(Task::id).toList());
    if (order == null || !new LinkedHashSet<>(order).equals(ready) || order.size() != ready.size()) {
      throw new IllegalArgumentException("Hàng đợi phải gồm đúng các ticket đang Sẵn sàng: " + ready);
    }
    repo.writeQueue(dir(project), order);
    changed(project, null);
    return queue(project);
  }

  /** FR-41: running tickets and decisions waiting for the PMO in every project. */
  public List<ProjectOverview> overview() {
    List<ProjectOverview> out = new ArrayList<>();
    for (Project p : projects.list()) {
      if (p.error() != null) {
        continue;
      }
      List<Task> tasks = list(p.name());
      out.add(new ProjectOverview(p.name(), p.config().color(),
          tasks.stream().filter(t -> t.status().isRunning() || t.status() == TaskStatus.READY).toList(),
          tasks.stream().filter(Task::needsYou).toList()));
    }
    return out;
  }

  private String ticketId(Path dir, ProjectConfig cfg, String type, String code) {
    if ("auto".equals(cfg.ticketCode()) || code.isEmpty()) {
      // folder names, not parsed tickets: a ticket skipped because its task.md is broken still holds its number
      Pattern own = Pattern.compile(Pattern.quote(type) + "-(\\d+)-.*");
      int max = repo.folders(dir).stream().map(f -> own.matcher(f.getFileName().toString()))
          .filter(Matcher::matches).mapToInt(m -> Integer.parseInt(m.group(1))).max().orElse(0);
      return String.format("%s-%03d", type, max + 1);
    }
    if (!CODE.matcher(code).matches()) {
      throw new IllegalArgumentException("Mã ticket chỉ gồm chữ, số, '.', '_', '-' (tối đa 40 ký tự): " + code);
    }
    if (cfg.ticketPattern() != null && !cfg.ticketPattern().isBlank() && !code.matches(cfg.ticketPattern())) {
      throw new IllegalArgumentException("Mã ticket không khớp mẫu của dự án " + cfg.ticketPattern() + ": " + code);
    }
    if (repo.find(dir, code).isPresent()) {
      throw new IllegalArgumentException("Mã ticket đã tồn tại: " + code);
    }
    return code;
  }

  private static List<String> moduleNames(ProjectConfig cfg) {
    Set<String> names = new LinkedHashSet<>();
    for (RepoConfig r : cfg.repos()) {
      r.services().forEach(s -> names.add(s.name()));
      names.add(r.name());
    }
    return List.copyOf(names);
  }

  private static List<String> reposOf(ProjectConfig cfg, List<String> modules) {
    return cfg.repos().stream()
        .filter(r -> modules.contains(r.name()) || r.services().stream().map(ServiceInfo::name).anyMatch(modules::contains))
        .map(RepoConfig::name).toList();
  }

  private void updateQueue(Path dir, String id, TaskStatus to) {
    List<String> q = new ArrayList<>(repo.readQueue(dir));
    boolean changed = to == TaskStatus.READY ? !q.contains(id) && q.add(id) : q.remove(id);
    if (changed) {
      repo.writeQueue(dir, q);
    }
  }

  /** NFR-10: a line in history.md for something done outside this service (agent sessions, Q&A). */
  public void note(String project, String id, Actor actor, String text) {
    history(stored(project, id), actor, text);
  }

  void history(Stored s, Actor actor, String text) {
    history(s, actor, null, null, text);
  }

  /** history.md of the ticket plus the project audit log (NFR-10); repoName and rule may be null. */
  void history(Stored s, Actor actor, String repoName, String rule, String text) {
    String clean = masker.mask(text).text();
    String source = ActionSource.current() == null ? "" : " · source: " + ActionSource.current(); // FR-221, data only
    repo.appendDoc(s.folder(), "history.md", "- " + now() + " · " + actor + " · " + clean + source + "\n");
    events.publishEvent(new AuditLog.Event(s.folder().getParent().getParent(), actor.name(), s.task().id(), repoName, null, rule, clean));
  }

  public void changed(String project, String id) {
    events.publishEvent(new TaskChanged(project, id));
  }

  /** First sentence of the cleaned request, whole: the title when the PMO leaves it blank, until the SA names it (set_repos title). */
  private String fallbackTitle(String request) {
    String summary = cleaner.clean(request).summary();
    String text = summary.isBlank() ? request : summary;
    return text.strip().split("(?<=[.!?;])\\s+|\\n", 2)[0].replaceAll("[.;]$", "");
  }

  /** The PMO's request as written into task.md at creation, up to the next section. */
  private static String originalRequest(String body) {
    int at = body.indexOf(REQUEST_HEAD);
    if (at < 0) {
      return "";
    }
    String rest = body.substring(at + REQUEST_HEAD.length());
    int next = rest.indexOf("\n## ");
    return (next < 0 ? rest : rest.substring(0, next)).strip();
  }

  private static String now() {
    return LocalDateTime.now().format(TIME);
  }

  Project project(String name) {
    Project p = projects.get(name);
    if (p.error() != null) {
      throw new IllegalStateException(p.error());
    }
    return p;
  }

  private Path dir(String project) {
    Path d = Path.of(project(project).dataDir());
    if (!Files.isDirectory(d)) {
      throw new IllegalStateException("Không có folder dữ liệu " + d);
    }
    return d;
  }

  /** The ticket folder in the data folder (chat.json lives there next to the documents). */
  public Path folder(String project, String id) {
    return stored(project, id).folder();
  }

  /**
   * dev.json syncs with the data folder, so a repo's path may be the other machine's. A path missing here means this machine's
   * copy of that repo (workspaces.yml); a path that exists, such as an old worktree of this machine, stays as it is.
   */
  DevState devState(String project, Stored s) {
    DevState dev = repo.readDevState(s.folder());
    List<RepoConfig> known = project(project).config().repos();
    return new DevState(dev.repos().stream().map(w -> Files.exists(Path.of(w.worktree())) ? w
        : known.stream().filter(r -> r.name().equals(w.repo()) && r.path() != null && !r.path().isBlank()).findFirst()
            .map(r -> w.withWorktree(r.dir().toString().replace('\\', '/'))).orElse(w)).map(this::healBase).toList(),
        dev.approved(), dev.direct(), dev.options(), dev.commits());
  }

  /**
   * The recorded base commit is gone when the repo's history was rewritten: fall back to where the ticket branch leaves the
   * base branch now (or the base tip), so log/diff/gate keep working instead of "Invalid revision range".
   */
  private DevState.RepoWork healBase(DevState.RepoWork w) {
    Path wt = Path.of(w.worktree());
    if (w.baseCommit() == null || !Files.exists(wt) || git.hasCommit(wt, w.baseCommit())) {
      return w;
    }
    String base = git.resolveBranch(wt, w.baseBranch());
    if (base == null) {
      return w;
    }
    String fork = git.mergeBase(wt, base, git.tip(wt, w.branch()));
    return new DevState.RepoWork(w.repo(), w.worktree(), w.branch(), w.baseBranch(), fork == null ? base : fork, w.gateHead(),
        w.pushedHead(), w.pulledAt(), w.gateFailures(), w.waived());
  }

  Stored stored(String project, String id) {
    return repo.find(dir(project), id).orElseThrow(() -> new NoSuchElementException("Không có ticket " + id));
  }
}
