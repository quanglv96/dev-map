package com.devmap.telegram;

import com.devmap.agent.AgentService;
import com.devmap.audit.ActionSource;
import com.devmap.config.Project;
import com.devmap.config.ProjectService;
import com.devmap.jira.JiraPushService;
import com.devmap.orchestration.Orchestrator;
import com.devmap.proposal.ProposalService;
import com.devmap.room.RoomService;
import com.devmap.sync.SyncService;
import com.devmap.telegram.AwayModeService.AwayChanged;
import com.devmap.telegram.AwayModeService.Mode;
import com.devmap.telegram.PendingItems.Item;
import com.devmap.telegram.PendingItems.Option;
import com.devmap.telegram.TelegramClient.TelegramException;
import com.devmap.telegram.TelegramNotifier.Ref;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * FR-195, FR-215 → FR-220: everything the admin sends. Only the admin's private chat counts; anything else is dropped and logged
 * without its content (§4). Every action calls the very service the browser calls, inside {@link ActionSource#run} so history.md and
 * the audit log get source: telegram (FR-220, FR-221). A button acts only while its session is alive, before it expires and while its
 * item still waits (AC-108, FR-222). Long polling getUpdates (§2): DevMap runs on localhost, so no webhook.
 */
@Service
public class TelegramCommandRouter {

  enum FormKind { REJECT, VERBOSE, ANSWER, SKIP, ASK_SA, ASK_DEV, REPLY, PUSH_PIN }

  /** One open form (FR-216): input → review (Gửi / Sửa / Huỷ) → done; 30 minutes. origin: the item message it came from. */
  record Form(FormKind kind, String project, String ticket, String itemKey, String subject, String text, boolean review,
      Instant expires, Integer origin, Integer reviewMessage) {

    Form withText(String t, Integer review) {
      return new Form(kind, project, ticket, itemKey, subject, t, review != null, expires, origin, review);
    }

    Form editing() {
      return new Form(kind, project, ticket, itemKey, subject, text, false, expires, origin, null);
    }
  }

  /** "Lấy chat ID" (FR-188): the first private message within 2 minutes. */
  public record Discovered(long chatId, String name) {
  }

  static final long FORM_MINUTES = 30;
  static final long DISCOVER_SECONDS = 120;
  static final String ANSWERS_INTRO = "PMO trả lời các câu hỏi chờ PMO (cập nhật summary.md, xoá câu đã được trả lời):";
  static final String OFF_LINE = "Chế độ ra ngoài đang tắt. Gửi /&lt;PIN&gt; (vd /123456) để bật.";
  static final Map<String, String> COMMANDS = command();
  private static final Logger LOG = LoggerFactory.getLogger(TelegramCommandRouter.class);

  private final AwayModeService away;
  private final TelegramNotifier notifier;
  private final TelegramRepository repo;
  private final TelegramClient client;
  private final PendingItems pending;
  private final StallWatchdog stalls;
  private final TaskService tasks;
  private final AgentService agents;
  private final Orchestrator orchestrator;
  private final RoomService room;
  private final ProposalService proposals;
  private final JiraPushService jira;
  private final ProjectService projects;
  private final SyncService sync;
  private Clock clock = Clock.systemDefaultZone();

  private Form form;
  private Form waitingForm;
  /** ticket key → question → answer picked on Telegram, not yet sent (see {@link #answered}). */
  private final Map<String, Map<String, String>> answers = new LinkedHashMap<>();
  private Instant discoverUntil;
  private Discovered discovered;
  private volatile boolean running;
  private Thread poller;

  public TelegramCommandRouter(AwayModeService away, TelegramNotifier notifier, TelegramRepository repo, TelegramClient client,
      PendingItems pending, StallWatchdog stalls, TaskService tasks, AgentService agents, Orchestrator orchestrator, RoomService room,
      ProposalService proposals, JiraPushService jira, ProjectService projects, SyncService sync) {
    this.away = away;
    this.notifier = notifier;
    this.repo = repo;
    this.client = client;
    this.pending = pending;
    this.stalls = stalls;
    this.tasks = tasks;
    this.agents = agents;
    this.orchestrator = orchestrator;
    this.room = room;
    this.proposals = proposals;
    this.jira = jira;
    this.projects = projects;
    this.sync = sync;
  }

  void clock(Clock c) {
    this.clock = c;
  }

  private static Map<String, String> command() {
    Map<String, String> m = new LinkedHashMap<>();
    m.put("pending", "Gửi lại danh sách việc đang chờ");
    m.put("new", "Giao task mới: /new nội dung yêu cầu");
    m.put("task", "Chọn dự án, ticket và hành động");
    m.put("ask", "Hỏi vào room: /ask MÃ-TICKET nội dung");
    m.put("back", "Tắt chế độ ra ngoài");
    m.put("help", "Các lệnh");
    return m;
  }

  // ------------------------------------------------------------------ long polling

  /** `devmap serve`. FR-195: listens only while needed (ON, PAIRING, PIN switch on, or "Lấy chat ID"). */
  public synchronized void start() {
    if (running) {
      return;
    }
    running = true;
    poller = new Thread(this::loop, "devmap-telegram-poll");
    poller.setDaemon(true);
    poller.start();
  }

  @PreDestroy
  public synchronized void stop() {
    running = false;
    if (poller != null) {
      poller.interrupt();
    }
  }

  private void loop() {
    long offset = 0;
    boolean listening = false;
    boolean commandsSet = false;
    while (running) {
      try {
        expireForms();
        Optional<String> token = repo.token();
        TelegramSettings s = repo.read();
        boolean listen = token.isPresent() && (discovering() || s.chatId() != null && away.holder()
            && (away.mode() != Mode.OFF || s.remoteOn()));
        if (!listen) {
          listening = false;
          pause(2);
          continue;
        }
        if (!listening) {
          offset = client.dropPending(token.get()); // FR-197: what came while nobody listened is never acted on
          listening = true;
          if (!commandsSet) {
            client.setCommands(token.get(), COMMANDS);
            commandsSet = true;
          }
        }
        JsonNode updates = client.getUpdates(token.get(), offset, 20);
        for (JsonNode u : updates) {
          offset = Math.max(offset, u.path("update_id").asLong() + 1);
          try {
            handle(u);
          } catch (RuntimeException e) {
            LOG.warn("Telegram: không xử lý được một tin: {}", e.toString());
          }
        }
      } catch (TelegramException e) {
        listening = false;
        pause(e.kind().equals("TOKEN") ? 60 : 5);
      } catch (RuntimeException e) {
        LOG.warn("Telegram: {}", e.toString());
        pause(5);
      }
    }
  }

  private static void pause(int seconds) {
    try {
      Thread.sleep(seconds * 1000L);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  // ------------------------------------------------------------------ chat ID discovery (FR-188)

  public synchronized void discover() {
    if (repo.token().isEmpty()) {
      throw new IllegalStateException("Lưu bot token trước");
    }
    discoverUntil = clock.instant().plusSeconds(DISCOVER_SECONDS);
    discovered = null;
  }

  public synchronized Discovered discovered() {
    return discovered;
  }

  public synchronized boolean discovering() {
    return discoverUntil != null && clock.instant().isBefore(discoverUntil) && discovered == null;
  }

  // ------------------------------------------------------------------ one update

  public void handle(JsonNode u) {
    JsonNode msg = u.path("message");
    JsonNode cb = u.path("callback_query");
    JsonNode chat = cb.isMissingNode() ? msg.path("chat") : cb.path("message").path("chat");
    if (msg.isMissingNode() && cb.isMissingNode()) {
      return;
    }
    if (!msg.isMissingNode() && discoveredNow(msg)) {
      return;
    }
    TelegramSettings s = repo.read();
    if (!"private".equals(chat.path("type").asText()) || s.chatId() == null || chat.path("id").asLong() != s.chatId()) {
      repo.security("Bỏ qua tin từ chat không phải admin (chat " + chat.path("id").asText("?") + ")");
      return;
    }
    if (!cb.isMissingNode()) {
      callback(cb);
      return;
    }
    String text = msg.path("text").asText("").strip();
    int id = msg.path("message_id").asInt();
    Mode mode = away.mode();
    String cmd = command(text);
    String pin = arg(text);
    if (cmd.matches("\\d+")) { // "/<PIN>" turns away mode on; "/away <PIN>" still works
      pin = cmd;
      cmd = "away";
    }
    if (mode != Mode.ON) {
      if (cmd.equals("away")) {
        away.away(pin, id);
      } else if (mode == Mode.PAIRING && text.matches("\\d{4,8}")) {
        away.codeEntered(text, id);
      } else if (s.remoteOn() || mode == Mode.PAIRING) {
        away.say(OFF_LINE);
      }
      return;
    }
    switch (cmd) {
      case "back" -> away.off(AwayModeService.OffReason.BACK);
      case "away" -> away.away(pin, id);
      case "pending" -> notifier.sendPending();
      case "help", "start" -> help();
      case "task" -> taskMenu();
      case "ask" -> ask(arg(text));
      case "new" -> newTask(null, arg(text));
      case "" -> text(text, id, msg.path("reply_to_message").path("message_id").asInt(0));
      default -> away.say("Không có lệnh này. Gửi /help để xem các lệnh.");
    }
  }

  private synchronized boolean discoveredNow(JsonNode msg) {
    if (!discovering() || !"private".equals(msg.path("chat").path("type").asText())) {
      return false;
    }
    JsonNode from = msg.path("from");
    String name = from.path("username").isMissingNode() ? (from.path("first_name").asText("") + " " + from.path("last_name").asText(""))
        .strip() : "@" + from.path("username").asText();
    discovered = new Discovered(msg.path("chat").path("id").asLong(), name);
    try {
      client.send(repo.token().orElseThrow(), discovered.chatId(), "DevMap đã thấy chat này. Xác nhận trên máy để lưu.", null, false,
          null);
    } catch (TelegramException e) {
      // the machine shows the chat ID anyway
    }
    return true;
  }

  private static String command(String text) {
    if (!text.startsWith("/")) {
      return "";
    }
    String c = text.substring(1).split("\\s+", 2)[0];
    return c.replaceAll("@.*", "").toLowerCase(Locale.ROOT);
  }

  private static String arg(String text) {
    String[] p = text.split("\\s+", 2);
    return p.length < 2 ? "" : p[1].strip();
  }

  private void help() {
    StringBuilder sb = new StringBuilder("<b>DevMap · ").append(TelegramClient.html(away.machine())).append("</b>");
    sb.append("\n/&lt;PIN&gt; – Bật chế độ ra ngoài (vd /123456)");
    COMMANDS.forEach((c, d) -> sb.append("\n/").append(c).append(" – ").append(TelegramClient.html(d)));
    sb.append("\n\nTrả lời (reply) vào một tin của task để gửi vào room của task đó. Push code: nút ✅ Chốt push trên thẻ chờ duyệt"
        + " kết quả (cần PIN).");
    away.say(sb.toString());
  }

  // ------------------------------------------------------------------ plain text: form input or a reply to a ticket message

  private void text(String text, int messageId, int replyTo) {
    Form f;
    synchronized (this) {
      f = form != null && !form.review() ? form : null;
    }
    if (f != null) {
      formInput(f, text, messageId);
      return;
    }
    String ticket = replyTo == 0 ? null : notifier.ticketOf(replyTo);
    if (ticket == null) {
      away.say("Để gửi vào room: trả lời (reply) vào một tin của task, hoặc /ask MÃ-TICKET nội dung. /help để xem lệnh.");
      return;
    }
    String[] pt = ticket.split("/", 2);
    roomSend(pt[0], pt[1], text, null, null);
  }

  /** FR-217, /ask: the room router decides SA or Dev exactly as on the machine; when unsure it asks here with buttons. */
  private void roomSend(String project, String id, String text, String to, String bugCase) {
    if (!guard(project)) {
      return;
    }
    try {
      RoomService.Sent sent = act(() -> room.send(project, id, text, to, bugCase));
      String head = TelegramNotifier.header(PendingItems.WHITE, project, id, title(project, id));
      if ("role".equals(sent.ask())) {
        List<Option> who = List.of(new Option("Gửi SA", "route", "sa"), new Option("Gửi Dev", "route", "dev"));
        sendChoices(head + "\nGửi cho SA hay Dev?", project, id, who, text);
      } else if ("case".equals(sent.ask())) {
        List<Option> cases = List.of(new Option("B1 · Bug ở code đang làm", "bug", "B1"),
            new Option("B2 · Bug code cũ cùng chỗ, sửa luôn", "bug", "B2"), new Option("B3 · Bug của task đã Done", "bug", "B3"),
            new Option("B4 · Bug riêng, tạo task mới", "bug", "B4"));
        sendChoices(head + "\nBug này thuộc trường hợp nào?", project, id, cases, text);
      } else {
        away.say("✅ Đã gửi vào room " + TelegramClient.html(id) + ".");
      }
    } catch (RuntimeException e) {
      refused(e);
    }
  }

  private void sendChoices(String html, String project, String id, List<Option> options, String text) {
    List<List<Map<String, String>>> rows = options.stream().map(o -> List.of(TelegramNotifier.button(o.label(),
        notifier.ref(project, id, o.action(), o.arg(), null, text, null, null)))).toList();
    int msg = notifier.send(html, Map.of("inline_keyboard", rows), project + "/" + id);
    notifier.track(msg, html, project + "/" + id);
  }

  private void ask(String rest) {
    String[] p = rest.split("\\s+", 2);
    if (p.length < 2 || p[1].isBlank()) {
      away.say("Cú pháp: /ask MÃ-TICKET nội dung");
      return;
    }
    List<String> found = new ArrayList<>();
    for (Project pr : projects.list()) {
      if (pr.error() == null && pr.config() != null && tasks.list(pr.name()).stream().anyMatch(t -> t.id().equalsIgnoreCase(p[0]))) {
        found.add(pr.name());
      }
    }
    if (found.size() != 1) {
      away.say(found.isEmpty() ? "Không có ticket " + TelegramClient.html(p[0]) + "." : "Nhiều dự án có " + TelegramClient.html(p[0])
          + ": dùng /task để chọn.");
      return;
    }
    String id = tasks.list(found.get(0)).stream().map(Task::id).filter(x -> x.equalsIgnoreCase(p[0])).findFirst().orElseThrow();
    roomSend(found.get(0), id, p[1], null, null);
  }

  // ------------------------------------------------------------------ /new: a task given from afar, request text only

  /**
   * Only the request is typed. Type from the first word (FEAT/MAINT/BUG, "lỗi" → BUG; FEAT otherwise), title from the request, project
   * picked by button only when there is more than one; then SA analyses, as the create form's defaults on the machine.
   */
  private void newTask(String project, String request) {
    if (request.isBlank()) {
      away.say("Cú pháp: /new nội dung yêu cầu (vd /new bug không gửi được mail khi huỷ đơn)");
      return;
    }
    if (project == null) {
      List<Option> list = projects.list().stream().filter(p -> p.error() == null && p.config() != null && !sync.readOnly(p.name()))
          .map(p -> new Option(p.name(), "new_in", p.name())).toList();
      if (list.isEmpty()) {
        away.say("Không có dự án nào trên máy này.");
        return;
      }
      if (list.size() > 1) {
        String html = "Giao task vào dự án nào?";
        List<List<Map<String, String>>> rows = list.stream().map(o -> List.of(TelegramNotifier.button(o.label(),
            notifier.ref(null, null, o.action(), o.arg(), null, request, null, null)))).toList();
        notifier.track(notifier.send(html, Map.of("inline_keyboard", rows), null), html, null);
        return;
      }
      project = list.get(0).arg();
    }
    if (!guard(project)) {
      return;
    }
    String[] typed = typed(request);
    String p = project;
    try {
      Task t = act(() -> {
        TaskService.Created c = tasks.create(p, typed[0], "", "", typed[1]);
        agents.analyzeNew(p, c.task().id());
        return c.task();
      });
      away.say(TelegramNotifier.header(PendingItems.WHITE, p, t.id(), title(p, t.id())) + "\n✅ Đã giao " + t.type()
          + ", SA đang phân tích.");
    } catch (RuntimeException e) {
      refused(e);
    }
  }

  /** {type, request without the type word}. */
  static String[] typed(String request) {
    String[] w = request.strip().split("\\s+", 2);
    String first = w[0].replaceAll("[:.,]$", "").toUpperCase(Locale.ROOT);
    String type = first.equals("LỖI") ? "BUG" : Task.TYPES.contains(first) ? first : null;
    return type == null || w.length < 2 ? new String[] {"FEAT", request.strip()} : new String[] {type, w[1].strip()};
  }

  // ------------------------------------------------------------------ /task (FR-218)

  private void taskMenu() {
    List<Option> list = projects.list().stream().filter(p -> p.error() == null && p.config() != null && !sync.readOnly(p.name()))
        .map(p -> new Option(p.name(), "proj", p.name())).toList();
    if (list.isEmpty()) {
      away.say("Không có dự án nào trên máy này.");
      return;
    }
    if (list.size() == 1) {
      showTickets(list.get(0).arg(), null);
      return;
    }
    String html = "Chọn dự án";
    int msg = notifier.send(html, notifier.keyboard(null, null, null, list, List.of(), 0), null);
    notifier.track(msg, html, null);
  }

  private void showTickets(String project, Integer edit) {
    List<Task> open = tasks.list(project).stream().filter(t -> !t.status().isClosed())
        .sorted(Comparator.comparing((Task t) -> !t.needsYou() && PendingItems.questions(summaryOf(project, t.id())).isEmpty()))
        .toList();
    List<Option> list = open.stream().map(t -> new Option((needs(project, t) ? "❗ " : "") + t.id() + " · "
        + PendingItems.clip(pending.clean(t.title(), projects.get(project).config().secrets()), 30), "tick", t.id())).toList();
    String html = "Chọn ticket của [" + TelegramClient.html(project) + "] (❗ = cần bạn)";
    if (list.isEmpty()) {
      away.say("[" + TelegramClient.html(project) + "] không có ticket đang mở.");
      return;
    }
    Map<String, Object> kb = notifier.keyboard(project, null, null, list, List.of(), 0);
    replaceOrSend(edit, html, kb, null);
  }

  private boolean needs(String project, Task t) {
    return t.needsYou() || !PendingItems.questions(summaryOf(project, t.id())).isEmpty();
  }

  private void showActions(String project, String id, Integer edit) {
    Task t = tasks.detail(project, id).task();
    List<Option> acts = new ArrayList<>(List.of(new Option("💬 Hỏi SA", "ask_sa", null), new Option("💬 Hỏi Dev", "ask_dev", null)));
    if (t.status().isPausable()) {
      acts.add(new Option("⏸ Tạm dừng", "pause", null));
    }
    if (t.status() == TaskStatus.PAUSED) {
      acts.add(new Option("▶️ Tiếp tục", "resume", null));
    }
    acts.add(new Option("📄 Xem tóm tắt", "summary", null));
    String html = TelegramNotifier.header(PendingItems.WHITE, project, id, title(project, id)) + "\n" + TelegramNotifier.statusName(
        t.status());
    replaceOrSend(edit, html, notifier.keyboard(project, id, null, acts, List.of(), 0), project + "/" + id);
  }

  private void replaceOrSend(Integer edit, String html, Map<String, Object> kb, String ticketKey) {
    if (edit != null) {
      try {
        client.edit(repo.token().orElseThrow(), repo.read().chatId(), edit, html, kb);
        notifier.track(edit, html, ticketKey);
        return;
      } catch (TelegramException e) {
        // send a fresh one below
      }
    }
    notifier.track(notifier.send(html, kb, ticketKey), html, ticketKey);
  }

  // ------------------------------------------------------------------ buttons

  private void callback(JsonNode cb) {
    String cbId = cb.path("id").asText();
    int msg = cb.path("message").path("message_id").asInt();
    String data = cb.path("data").asText("");
    Ref r = data.startsWith("r:") ? notifier.resolve(data.substring(2)) : null;
    String fallback = TelegramClient.html(cb.path("message").path("text").asText(""));
    if (away.mode() != Mode.ON || !notifier.valid(r)) {
      answer(cbId, "Đã thay đổi, xem lại");
      notifier.finish(msg, fallback, "<i>Nút đã hết hiệu lực.</i>");
      return;
    }
    if (r.itemKey() != null && !List.of("page", "noop", "summary", "open").contains(r.action())
        && pending.find(r.project(), r.ticket(), r.itemKey()).isEmpty()) {
      answer(cbId, "Đã được xử lý");
      notifier.finish(msg, fallback, "<i>Đã được xử lý.</i>");
      return;
    }
    answer(cbId, null);
    try {
      dispatch(r, msg, fallback);
    } catch (RuntimeException e) {
      refused(e);
    }
  }

  private void answer(String cbId, String text) {
    try {
      client.answer(repo.token().orElseThrow(), cbId, text);
    } catch (TelegramException | java.util.NoSuchElementException e) {
      // the spinner stops by itself after a while
    }
  }

  private void dispatch(Ref r, int msg, String fallback) {
    String p = r.project();
    String id = r.ticket();
    String chosen = "✅ <b>Đã chọn:</b> " + TelegramClient.html(r.text() == null ? r.action() : r.text());
    switch (r.action()) {
      case "noop" -> { }
      case "page" -> notifier.editMarkup(msg, notifier.keyboard(p, id, r.itemKey(), r.options(), r.extras(), Integer.parseInt(r.arg())));
      case "open" -> pending.find(p, id, r.itemKey()).ifPresent(notifier::sendItem);
      case "summary" -> summary(p, id);
      case "proj" -> showTickets(r.arg(), msg);
      case "new_in" -> {
        notifier.finish(msg, fallback, "✅ <b>Dự án:</b> " + TelegramClient.html(r.arg()));
        newTask(r.arg(), r.text());
      }
      case "tick" -> showActions(p, r.arg(), msg);
      case "approve" -> done(msg, fallback, chosen, p, () -> {
        TaskService.Action gate = tasks.detail(p, id).actions().stream().filter(a -> a.pmoGate() && !a.to().equals("done")).findFirst()
            .orElseThrow(() -> new IllegalStateException("Ticket không còn chờ chốt"));
        return orchestrator.transition(p, id, gate.to());
      });
      case "later" -> done(msg, fallback, "🕓 <b>Đã ghi nhắc:</b> duyệt khi bạn quay lại máy (thẻ duyệt hiện đầu tiên).", p, () -> {
        away.remindLater(p, id);
        tasks.note(p, id, Actor.PMO, "PMO hẹn duyệt kết quả khi quay lại máy");
        return null;
      });
      case "answer" -> answered(msg, fallback, chosen, p, id, item(r).subject(), r.arg());
      case "retry" -> done(msg, fallback, chosen, p, () -> agents.clearFlag(p, id, r.arg()));
      case "pause" -> done(msg, fallback, chosen, p, () -> agents.pause(p, id));
      case "resume" -> done(msg, fallback, chosen, p, () -> agents.resume(p, id));
      case "proposal" -> done(msg, fallback, chosen, p, () -> room.decide(p, id, item(r).subject(), r.arg(), null));
      case "priority" -> done(msg, fallback, chosen, p, () -> {
        room.priority(p, id, r.arg());
        return null;
      });
      case "jira_push" -> done(msg, fallback, chosen, p, () -> jira.push(p, id, null, Actor.PMO));
      case "jira_skip" -> done(msg, fallback, chosen, p, () -> {
        jira.skip(p, id, Actor.PMO);
        return null;
      });
      case "continue" -> done(msg, fallback, chosen, p, () -> agents.continueWork(p, id));
      case "sa_review" -> done(msg, fallback, chosen, p, () -> agents.ask(p, id, "sa", "Task đứng: không có phiên nào chạy và không có "
          + "hoạt động. Xem lại tình trạng ticket (tài liệu, code đã có), ghi vào summary.md bước tiếp theo, rồi làm tiếp hoặc hỏi PMO.",
          false));
      case "snooze" -> done(msg, fallback, "🔕 <b>Bỏ qua 1 giờ</b>", p, () -> {
        stalls.snooze(p, id, LocalDateTime.now(clock).plusHours(1));
        return null;
      });
      case "route" -> {
        notifier.finish(msg, fallback, chosen);
        roomSend(p, id, r.text(), r.arg(), null);
      }
      case "bug" -> {
        notifier.finish(msg, fallback, chosen);
        roomSend(p, id, r.text(), null, r.arg());
      }
      case "reject" -> open(new Form(FormKind.REJECT, p, id, r.itemKey(), null, null, false, expiry(), msg, null));
      case "verbose" -> choose(r, "🧹 Code rườm rà ở điểm nào?", TaskService.VERBOSE.entrySet().stream()
          .map(e -> new PendingItems.Option(e.getValue(), "verbose_pick", e.getKey())).toList());
      case "verbose_pick" -> {
        if (r.arg().equals("other")) {
          open(new Form(FormKind.VERBOSE, p, id, r.itemKey(), r.arg(), null, false, expiry(), msg, null));
        } else {
          choose(r, "🧹 " + TaskService.VERBOSE.get(r.arg()) + ". Chỉ rõ vị trí (tuỳ chọn)?", List.of(
              new PendingItems.Option("Gửi luôn", "verbose_send", r.arg()),
              new PendingItems.Option("Nhập vị trí", "verbose_where", r.arg())));
        }
      }
      case "verbose_where" -> open(new Form(FormKind.VERBOSE, p, id, r.itemKey(), r.arg(), null, false, expiry(), msg, null));
      case "verbose_send" -> done(msg, fallback, "🧹 <b>Code rườm rà:</b> " + TaskService.VERBOSE.get(r.arg()), p,
          () -> agents.verbose(p, id, List.of(r.arg()), null, null));
      case "answer_other" -> open(new Form(FormKind.ANSWER, p, id, r.itemKey(), item(r).subject(), null, false, expiry(), msg, null));
      case "skip" -> open(new Form(FormKind.SKIP, p, id, r.itemKey(), item(r).subject(), null, false, expiry(), msg, null));
      case "reply" -> open(new Form(FormKind.REPLY, p, id, r.itemKey(), null, null, false, expiry(), msg, null));
      case "push" -> open(new Form(FormKind.PUSH_PIN, p, id, r.itemKey(), null, null, false, expiry(), msg, null));
      case "ask_sa" -> open(new Form(FormKind.ASK_SA, p, id, null, null, null, false, expiry(), null, null));
      case "ask_dev" -> open(new Form(FormKind.ASK_DEV, p, id, null, null, null, false, expiry(), null, null));
      case "form_send" -> formSend(msg);
      case "form_edit" -> formEdit(msg);
      case "form_cancel" -> formCancel(msg, "Đã huỷ form.");
      case "form_drop" -> formDrop(msg, "yes".equals(r.arg()));
      default -> away.say("Nút không rõ.");
    }
  }

  /** A follow-up question about the same item, one button per option. */
  private void choose(Ref r, String question, List<PendingItems.Option> options) {
    String key = r.project() + "/" + r.ticket();
    String html = TelegramNotifier.header(PendingItems.YELLOW, r.project(), r.ticket(), title(r.project(), r.ticket())) + "\n"
        + TelegramClient.html(question);
    notifier.track(notifier.send(html, notifier.keyboard(r.project(), r.ticket(), r.itemKey(), options, List.of(), 0), key), html, key);
  }

  private Item item(Ref r) {
    return pending.find(r.project(), r.ticket(), r.itemKey()).orElseThrow(() -> new IllegalStateException("Đã được xử lý"));
  }

  private Instant expiry() {
    return clock.instant().plusSeconds(FORM_MINUTES * 60);
  }

  /** Runs the action as the PMO from Telegram, then shows the choice on the message and drops its buttons. */
  private void done(int msg, String fallback, String suffix, String project, Supplier<Object> work) {
    if (!guard(project)) {
      return;
    }
    act(work);
    notifier.finish(msg, fallback, suffix);
  }

  private <T> T act(Supplier<T> work) {
    return ActionSource.run(ActionSource.TELEGRAM, work);
  }

  /** FR-53: a project another machine holds is view-only here, from Telegram too. */
  private boolean guard(String project) {
    if (project != null && sync.readOnly(project)) {
      away.say("Dự án " + TelegramClient.html(project) + " đang mở ở máy khác: máy này chỉ xem.");
      return false;
    }
    return true;
  }

  private void refused(RuntimeException e) {
    String why = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    away.say("Không thực hiện được: " + TelegramClient.html(pending.clean(why, null)));
  }

  /**
   * One answer picked on Telegram. Kept here until every open question of the ticket has one, then all go to the agent in one session,
   * like the Questions tab's single send: answering 3 questions must not start 3 sessions. origin: the question's message.
   */
  private void answered(Integer origin, String fallback, String chosen, String project, String id, String question, String answer) {
    if (!guard(project)) {
      return;
    }
    List<String> open = PendingItems.questions(summaryOf(project, id));
    String key = project + "/" + id;
    Map<String, String> all;
    long left;
    synchronized (this) {
      Map<String, String> got = answers.computeIfAbsent(key, k -> new LinkedHashMap<>());
      got.keySet().retainAll(open); // questions the agent rewrote meanwhile are gone
      got.put(question, answer);
      left = open.stream().filter(q -> !got.containsKey(q)).count();
      all = left == 0 ? answers.remove(key) : null;
    }
    if (all == null) {
      finishQuietly(origin, fallback, chosen + "\n<i>Còn " + left + " câu chưa trả lời: trả lời đủ thì DevMap mới gửi cho agent.</i>");
      return;
    }
    try {
      act(() -> answerQuestions(project, id, all));
    } catch (RuntimeException e) {
      synchronized (this) {
        answers.putIfAbsent(key, all); // not sent: the PMO can retry by answering again
      }
      throw e;
    }
    finishQuietly(origin, fallback, chosen + "\n<i>Đã gửi " + all.size() + " câu trả lời cho agent.</i>");
  }

  private void finishQuietly(Integer msg, String fallback, String suffix) {
    if (msg != null) {
      notifier.finish(msg, fallback, suffix);
    }
  }

  /** Same text and calls as the ticket page's Questions tab (AgentController.ask). */
  private Object answerQuestions(String project, String id, Map<String, String> got) {
    StringBuilder text = new StringBuilder(ANSWERS_INTRO).append('\n');
    int n = 1;
    for (Map.Entry<String, String> e : got.entrySet()) {
      text.append('\n').append(n++).append(". ").append(e.getKey()).append("\n   → ").append(e.getValue());
    }
    proposals.pmoAnswered(project, id, text.toString(), List.copyOf(got.keySet()));
    return agents.ask(project, id, "", text.toString(), false);
  }

  /** Away mode ended with some questions answered on Telegram: they go to the agent now rather than being lost. */
  @EventListener
  public void onAwayChanged(AwayChanged e) {
    if (e.mode() != Mode.OFF || e.session() == null) {
      return;
    }
    Map<String, Map<String, String>> left;
    synchronized (this) {
      left = new LinkedHashMap<>(answers);
      answers.clear();
    }
    left.forEach((key, got) -> {
      String[] pt = key.split("/", 2);
      try {
        act(() -> answerQuestions(pt[0], pt[1], got));
      } catch (RuntimeException ex) {
        LOG.warn("Telegram: không gửi được câu trả lời của {}: {}", key, ex.toString());
      }
    });
  }

  private void summary(String project, String id) {
    StringBuilder html = new StringBuilder(TelegramNotifier.header(PendingItems.WHITE, project, id, title(project, id)));
    pending.summary(project, id).forEach(l -> html.append("\n").append(TelegramClient.html(l)));
    notifier.send(html.toString(), null, project + "/" + id);
  }

  // ------------------------------------------------------------------ forms (FR-216)

  private void open(Form f) {
    synchronized (this) {
      if (form != null && clock.instant().isBefore(form.expires())) {
        waitingForm = f;
        String html = "Đang có một form chưa xong (" + label(form.kind()) + " · " + TelegramClient.html(form.ticket()) + "). Bỏ form cũ?";
        List<List<Map<String, String>>> rows = List.of(List.of(
            TelegramNotifier.button("Bỏ form cũ", notifier.ref(f.project(), f.ticket(), "form_drop", "yes", null, null, null, null)),
            TelegramNotifier.button("Giữ form cũ", notifier.ref(f.project(), f.ticket(), "form_drop", "no", null, null, null, null))));
        notifier.track(notifier.send(html, Map.of("inline_keyboard", rows), null), html, null);
        return;
      }
      form = f;
    }
    prompt(f);
  }

  private void prompt(Form f) {
    if (f.kind() == FormKind.PUSH_PIN && !repo.read().allowPush()) {
      formCancel(null, "Push từ Telegram đang tắt (telegram.allow_push).");
      return;
    }
    String html = TelegramNotifier.header(PendingItems.YELLOW, f.project(), f.ticket(), title(f.project(), f.ticket())) + "\n"
        + switch (f.kind()) {
          case REJECT -> "Nhập góp ý (bắt buộc, ít nhất 5 ký tự). Trả lời tin này.";
          case VERBOSE -> f.subject().equals("other") ? "Code rườm rà ở điểm nào? Nhập lý do (bắt buộc)."
              : "Nhập vị trí (class, hàm hoặc file).";
          case ANSWER -> "Nhập câu trả lời cho: " + TelegramClient.html(PendingItems.clip(f.subject(), 300));
          case SKIP -> "Bỏ qua bước " + TelegramClient.html(f.subject()) + ". Nhập lý do (bắt buộc, ghi vào verify.md).";
          case ASK_SA -> "Nhập câu hỏi cho SA.";
          case ASK_DEV -> "Nhập câu hỏi cho Dev.";
          case REPLY -> "Nhập nội dung gửi vào room.";
          case PUSH_PIN -> "Nhập PIN để đồng ý push. Tin chứa PIN sẽ bị xoá.";
        } + "\n<i>Form hết hạn sau 30 phút.</i>";
    try {
      client.send(repo.token().orElseThrow(), repo.read().chatId(), html, Map.of("force_reply", true, "input_field_placeholder",
          f.kind() == FormKind.PUSH_PIN ? "PIN" : "Nội dung"), false, null);
    } catch (TelegramException e) {
      synchronized (this) {
        form = null;
      }
    }
  }

  private void formInput(Form f, String text, int messageId) {
    if (f.kind() == FormKind.PUSH_PIN) {
      deleteQuietly(messageId);
      synchronized (this) {
        form = null;
      }
      if (!away.checkPin(text, repo.read())) {
        away.say(away.pinLocked() ? "PIN sai quá nhiều lần: tạm khoá." : "PIN không đúng, chưa push.");
        return;
      }
      if (stillPending(f) && guard(f.project())) {
        try {
          act(() -> orchestrator.confirmPush(f.project(), f.ticket()));
          away.forget(f.project(), f.ticket());
          if (f.origin() != null) {
            notifier.finish(f.origin(), "", "✅ <b>Đã đồng ý push</b>");
          }
        } catch (RuntimeException e) {
          refused(e);
        }
      }
      return;
    }
    if (text.isBlank() || (f.kind() == FormKind.REJECT || f.kind() == FormKind.SKIP) && text.length() < 5) {
      away.say("Nội dung bắt buộc" + (f.kind() == FormKind.REJECT || f.kind() == FormKind.SKIP ? ", ít nhất 5 ký tự" : "")
          + ". Nhập lại.");
      return;
    }
    String html = "<b>Xem lại</b> (" + label(f.kind()) + " · " + TelegramClient.html(f.ticket()) + ")\n"
        + TelegramClient.html(pending.clean(text, null));
    List<List<Map<String, String>>> rows = List.of(List.of(
        TelegramNotifier.button("Gửi", notifier.ref(f.project(), f.ticket(), "form_send", null, null, null, null, null)),
        TelegramNotifier.button("Sửa", notifier.ref(f.project(), f.ticket(), "form_edit", null, null, null, null, null)),
        TelegramNotifier.button("Huỷ", notifier.ref(f.project(), f.ticket(), "form_cancel", null, null, null, null, null))));
    int msg = notifier.send(html, Map.of("inline_keyboard", rows), f.project() + "/" + f.ticket());
    notifier.track(msg, html, f.project() + "/" + f.ticket());
    synchronized (this) {
      if (form == f) {
        form = f.withText(text, msg);
      }
    }
  }

  private void formSend(int msg) {
    Form f;
    synchronized (this) {
      f = form;
      form = null;
    }
    if (f == null || f.text() == null) {
      notifier.finish(msg, "", "<i>Form đã đóng.</i>");
      return;
    }
    if (!stillPending(f)) {
      notifier.finish(msg, "", "<i>Đã được xử lý.</i>");
      return;
    }
    if (!guard(f.project())) {
      return;
    }
    try {
      switch (f.kind()) {
        case REJECT -> act(() -> agents.reject(f.project(), f.ticket(), f.text()));
        case VERBOSE -> act(() -> agents.verbose(f.project(), f.ticket(), List.of(f.subject()),
            f.subject().equals("other") ? null : f.text(), f.subject().equals("other") ? f.text() : null));
        case ANSWER -> {
          notifier.finish(msg, "", "✅ <b>Đã ghi</b>");
          answered(f.origin(), "", "✅ <b>Trả lời:</b> " + TelegramClient.html(PendingItems.clip(pending.clean(f.text(), null), 200)),
              f.project(), f.ticket(), f.subject(), f.text());
          return;
        }
        case SKIP -> act(() -> agents.skipStep(f.project(), f.ticket(), f.subject() + ": " + f.text()));
        case ASK_SA, ASK_DEV, REPLY -> {
          notifier.finish(msg, "", "✅ <b>Đã gửi</b>");
          roomSend(f.project(), f.ticket(), f.text(), f.kind() == FormKind.ASK_SA ? "sa" : f.kind() == FormKind.ASK_DEV ? "dev" : null,
              null);
          if (f.origin() != null) {
            notifier.finish(f.origin(), "", "✅ <b>Đã trả lời vào room</b>");
          }
          return;
        }
        default -> {
          return;
        }
      }
      notifier.finish(msg, "", "✅ <b>Đã gửi</b>");
      if (f.origin() != null) {
        notifier.finish(f.origin(), "", "✅ <b>Đã chọn:</b> " + label(f.kind()));
      }
    } catch (RuntimeException e) {
      refused(e);
    }
  }

  private boolean stillPending(Form f) {
    return f.itemKey() == null || pending.find(f.project(), f.ticket(), f.itemKey()).isPresent();
  }

  private void formEdit(int msg) {
    Form f;
    synchronized (this) {
      if (form == null) {
        return;
      }
      form = form.editing();
      f = form;
    }
    notifier.finish(msg, "", "<i>Sửa lại…</i>");
    prompt(f);
  }

  private void formCancel(Integer msg, String line) {
    synchronized (this) {
      form = null;
    }
    if (msg != null) {
      notifier.finish(msg, "", "<i>Đã huỷ.</i>");
    }
    away.say(TelegramClient.html(line));
  }

  private void formDrop(int msg, boolean drop) {
    Form next;
    synchronized (this) {
      next = waitingForm;
      waitingForm = null;
      if (drop) {
        form = next;
      }
    }
    notifier.finish(msg, "", drop ? "<i>Đã bỏ form cũ.</i>" : "<i>Giữ form cũ.</i>");
    if (drop && next != null) {
      prompt(next);
    }
  }

  /** FR-216: a form left 30 minutes is cancelled, and the admin told. */
  void expireForms() {
    Form f;
    synchronized (this) {
      f = form != null && !clock.instant().isBefore(form.expires()) ? form : null;
      if (f != null) {
        form = null;
      }
    }
    if (f != null) {
      if (f.reviewMessage() != null) {
        notifier.finish(f.reviewMessage(), "", "<i>Hết hạn.</i>");
      }
      away.say("Form " + label(f.kind()) + " của " + TelegramClient.html(f.ticket()) + " đã quá 30 phút: đã huỷ.");
    }
  }

  synchronized Form form() {
    return form;
  }

  private static String label(FormKind k) {
    return switch (k) {
      case REJECT -> "Không chốt / không đồng ý";
      case VERBOSE -> "Code rườm rà";
      case ANSWER -> "Trả lời khác";
      case SKIP -> "Bỏ qua bước";
      case ASK_SA -> "Hỏi SA";
      case ASK_DEV -> "Hỏi Dev";
      case REPLY -> "Trả lời vào room";
      case PUSH_PIN -> "Đồng ý push";
    };
  }

  private String title(String project, String id) {
    try {
      return pending.clean(tasks.detail(project, id).task().title(), projects.get(project).config().secrets());
    } catch (RuntimeException e) {
      return "";
    }
  }

  private String summaryOf(String project, String id) {
    try {
      return tasks.readDoc(project, id, "summary.md").content();
    } catch (RuntimeException e) {
      return "";
    }
  }

  private void deleteQuietly(int messageId) {
    try {
      client.delete(repo.token().orElseThrow(), repo.read().chatId(), messageId);
    } catch (TelegramException | java.util.NoSuchElementException e) {
      // best effort (§4)
    }
  }
}
