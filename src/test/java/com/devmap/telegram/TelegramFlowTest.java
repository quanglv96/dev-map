package com.devmap.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.agent.ChatMessage;
import com.devmap.agent.TestStack;
import com.devmap.config.WorkspaceRepository;
import com.devmap.git.GitService;
import com.devmap.secret.OsKeyStore;
import com.devmap.sync.DataRepo;
import com.devmap.sync.SyncService;
import com.devmap.telegram.AwayModeService.AwayChanged;
import com.devmap.telegram.AwayModeService.Mode;
import com.devmap.telegram.FakeTelegram.Call;
import com.devmap.telegram.TelegramClient.TelegramException;
import com.devmap.ticket.TaskChanged;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * PROMPT_TELEGRAM AC-99 → AC-113 against a Telegram Bot API in memory ({@link FakeTelegram}) and the real ticket, room, agent and
 * orchestration services (scripted agent). Updates go straight to the router, ticks straight to the notifier; time is a test clock.
 */
class TelegramFlowTest {

  static final long ADMIN = 4242;
  static final String PIN = "246810";
  static final String TOKEN = "123456:ABCDEFGHIJKLMNOPQRSTUVWXYZ_abc";

  @TempDir
  Path tmp;

  TestStack s;
  FakeTelegram tg;
  TestClock clock;
  TelegramRepository repo;
  TelegramClient client;
  AwayModeService away;
  TelegramNotifier notifier;
  TelegramCommandRouter router;
  PendingItems pending;
  StallWatchdog stalls;
  boolean synced;
  boolean readOnly;
  final AtomicInteger updateIds = new AtomicInteger(1);
  final AtomicInteger inMessages = new AtomicInteger(500);

  static final class TestClock extends Clock {
    Instant now = Instant.now();

    @Override
    public ZoneId getZone() {
      return ZoneId.systemDefault();
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }

    void plus(Duration d) {
      now = now.plus(d);
    }
  }

  static final class MemKeys extends OsKeyStore {
    final Map<String, Cred> store = new HashMap<>();

    @Override
    public Optional<Cred> load(String host) {
      return Optional.ofNullable(store.get(host));
    }

    @Override
    public void save(String host, String user, String secret) {
      store.put(host, new Cred(user, secret));
    }

    @Override
    public void remove(String host) {
      store.remove(host);
    }
  }

  @BeforeEach
  void setUp() throws Exception {
    s = new TestStack(tmp);
    tg = new FakeTelegram();
    clock = new TestClock();
    repo = new TelegramRepository(s.home, new MemKeys());
    repo.saveToken(TOKEN);
    repo.write(TelegramSettings.defaults().withChat(ADMIN, "@pmo").withPin(Pin.hash(PIN), true));
    SyncService sync = new SyncService(new WorkspaceRepository(s.home), s.projects, s.masker, new DataRepo(new GitService()), e -> { }) {
      @Override
      public boolean enabled(String project) {
        return synced;
      }

      @Override
      public boolean readOnly(String project) {
        return readOnly;
      }

      @Override
      public String machine() {
        return "may-van-phong";
      }
    };
    client = new TelegramClient(tg.url());
    SleepBlocker sleep = new SleepBlocker() {
      boolean held;

      @Override
      public synchronized void hold(boolean on) {
        held = on;
      }

      @Override
      public synchronized boolean holding() {
        return held;
      }
    };
    away = new AwayModeService(repo, client, s.projects, sync, sleep, e -> s.extra.forEach(x -> x.accept(e)));
    away.clock(clock);
    s.connect(sync);
    stalls = new StallWatchdog(s.projects, s.tasks, s.agents, s.orchestrator, s.views, repo);
    pending = new PendingItems(s.tasks, s.projects, sync, s.proposals, s.views, s.masker, stalls, repo);
    notifier = new TelegramNotifier(away, repo, client, pending, stalls, s.tasks, s.projects, sync);
    notifier.clock(clock);
    router = new TelegramCommandRouter(away, notifier, repo, client, pending, stalls, s.tasks, s.agents, s.orchestrator, s.room,
        null, s.projects, sync, s.views, s.guard);
    router.clock(clock);
    s.extra.add(e -> {
      if (e instanceof AwayChanged a) {
        notifier.onAwayChanged(a);
      }
      if (e instanceof TaskChanged tc) {
        notifier.onTaskChanged(tc);
      }
    });
    notifier.tick(); // primes: what is pending at start is not "new"
  }

  @AfterEach
  void tearDown() {
    tg.stop();
  }

  // ------------------------------------------------------------------ helpers

  JsonNode message(long chat, String text, Integer replyTo) {
    ObjectNode m = FakeTelegram.JSON.createObjectNode();
    m.put("message_id", inMessages.incrementAndGet());
    m.putObject("chat").put("id", chat).put("type", "private");
    m.putObject("from").put("username", "pmo");
    m.put("text", text);
    if (replyTo != null) {
      m.putObject("reply_to_message").put("message_id", replyTo);
    }
    ObjectNode u = FakeTelegram.JSON.createObjectNode();
    u.put("update_id", updateIds.incrementAndGet());
    u.set("message", m);
    return u;
  }

  void say(String text) {
    router.handle(message(ADMIN, text, null));
  }

  /** The newest message (sent or edited) that has a button with this label. */
  Call withButton(String label) {
    List<Call> all = new ArrayList<>(tg.calls);
    for (int i = all.size() - 1; i >= 0; i--) {
      Call c = all.get(i);
      if (data(c, label) != null) {
        return c;
      }
    }
    throw new AssertionError("Không có nút " + label + " trong " + tg.calls);
  }

  static String data(Call c, String label) {
    for (JsonNode row : c.body().path("reply_markup").path("inline_keyboard")) {
      for (JsonNode b : row) {
        if (b.path("text").asText().equals(label)) {
          return b.path("callback_data").asText();
        }
      }
    }
    return null;
  }

  static List<String> labels(Call c) {
    List<String> out = new ArrayList<>();
    c.body().path("reply_markup").path("inline_keyboard").forEach(r -> r.forEach(b -> out.add(b.path("text").asText())));
    return out;
  }

  void press(Call c, String label) {
    int id = c.id() != 0 ? c.id() : c.body().path("message_id").asInt();
    ObjectNode cb = FakeTelegram.JSON.createObjectNode();
    cb.put("id", "cb" + updateIds.get());
    cb.put("data", data(c, label));
    ObjectNode m = cb.putObject("message");
    m.put("message_id", id);
    m.putObject("chat").put("id", ADMIN).put("type", "private");
    m.put("text", c.text());
    ObjectNode u = FakeTelegram.JSON.createObjectNode();
    u.put("update_id", updateIds.incrementAndGet());
    u.set("callback_query", cb);
    router.handle(u);
  }

  void press(String label) {
    press(withButton(label), label);
  }

  String lastAnswer() {
    List<Call> a = tg.calls("answerCallbackQuery");
    return a.isEmpty() ? null : a.get(a.size() - 1).body().path("text").asText(null);
  }

  void turnOn() {
    say("/" + PIN); // "/away " + PIN, the old form, is covered by the remote-PIN tests
    assertThat(away.mode()).isEqualTo(Mode.ON);
  }

  String ticket(String title) {
    return s.tasks.create("shop", "FEAT", "", title, title).task().id();
  }

  void question(String id, String... questions) {
    s.tasks.ask("shop", id, Actor.SA, null, List.of(questions));
  }

  /** A solution waiting for the PMO, with the plan "Chốt" needs. */
  void gate(String id) {
    s.tasks.writeDoc("shop", id, "plan.md", "# Plan\n\n## Tóm tắt\n\nHoàn tiền khi huỷ đơn\n", Actor.SA);
    status(id, "wait_approval");
  }

  void status(String id, String to) {
    s.tasks.forceStatus("shop", id, to, "test", true, Actor.PMO);
  }

  String history(String id) throws Exception {
    return Files.readString(s.tasks.folder("shop", id).resolve("history.md"), StandardCharsets.UTF_8);
  }

  void later(Duration d) {
    clock.plus(d);
    notifier.tick();
  }

  // ------------------------------------------------------------------ AC-99 → AC-113

  @Test
  void ac99ConfigurationKeepsTokenAndPinOutOfFilesAndExplainsErrors() throws Exception {
    String yml = Files.readString(s.home.resolve("telegram.yml"));
    assertThat(yml).doesNotContain(TOKEN).doesNotContain(PIN).contains("pbkdf2$");
    assertThat(Pin.matches(PIN, repo.read().pinHash())).isTrue();
    TelegramService service = new TelegramService(repo, client, away, notifier, router);
    service.test();
    assertThat(tg.sent().get(tg.sent().size() - 1).text()).contains("may-van-phong");

    router.discover();
    router.handle(message(777, "hi", null));
    assertThat(router.discovered().chatId()).isEqualTo(777);

    tg.badToken = true;
    assertThatThrownBy(service::test).isInstanceOf(TelegramException.class).hasMessageContaining("token");
    assertThatThrownBy(() -> service.saveToken("999:" + "x".repeat(30))).hasMessageContaining("token");
    tg.badToken = false;
    say("/away 999999");
    assertThat(String.join("\n", repo.securityTail(50))).doesNotContain(PIN).doesNotContain("999999").doesNotContain(TOKEN);
  }

  @Test
  void ac100OffSendsNothingAndOnlyListensForAway() {
    String q = ticket("Hoàn tiền");
    question(q, "Hoàn tiền thế nào? a) Hoàn toàn bộ b) Hoàn một phần");
    String g = ticket("Huỷ đơn");
    status(g, "wait_approval");
    String w = ticket("Đứng");
    status(w, "implement");
    later(Duration.ofMinutes(40));
    later(Duration.ofMinutes(40));
    assertThat(tg.sent()).isEmpty();

    say("xin chào");
    assertThat(tg.sent()).hasSize(1);
    assertThat(tg.sent().get(0).text()).contains("đang tắt").contains("/&lt;PIN&gt;");
    router.handle(message(9999, "/away " + PIN, null)); // not the admin
    assertThat(away.mode()).isEqualTo(Mode.OFF);
  }

  @Test
  void ac101CodeShownOnTheMachine() {
    AwayModeService.View v = away.startPairing();
    String code = v.code();
    Call request = tg.sent().get(0);
    assertThat(request.text()).contains("may-van-phong").contains("Nhập mã").doesNotContain(code);
    assertThat(request.body().path("reply_markup").path("force_reply").asBoolean()).isTrue();
    String wrong = code.equals("111111") ? "222222" : "111111";
    say(wrong);
    say(wrong);
    assertThat(away.mode()).isEqualTo(Mode.PAIRING);
    say(wrong);
    assertThat(away.mode()).isEqualTo(Mode.OFF);
    assertThat(away.view().failure()).contains("3");

    String id = ticket("Hoàn tiền");
    status(id, "wait_approval");
    code = away.startPairing().code();
    tg.clear();
    say(code);
    assertThat(away.mode()).isEqualTo(Mode.ON);
    assertThat(tg.calls("deleteMessage")).hasSize(1); // the message holding the code
    assertThat(tg.calls("editMessageText").get(0).text()).contains("Đã bật");
    assertThat(tg.sent()).anyMatch(c -> c.text().contains(id) && c.text().contains("chốt giải pháp"));

    away.off(AwayModeService.OffReason.BUTTON);
    away.startPairing();
    clock.plus(Duration.ofMinutes(6));
    away.tick();
    assertThat(away.mode()).isEqualTo(Mode.OFF);
    assertThat(away.view().failure()).contains("hết hạn");
  }

  @Test
  void ac102PinFromTelegram() {
    say("/away " + PIN);
    assertThat(away.mode()).isEqualTo(Mode.ON);
    assertThat(tg.calls("deleteMessage")).hasSize(1);
    assertThat(away.view().remoteSince()).isNotNull();
    away.off(AwayModeService.OffReason.BUTTON);

    for (int i = 0; i < 4; i++) {
      say("/away 000000");
    }
    assertThat(tg.sent().get(tg.sent().size() - 1).text()).contains("PIN không đúng");
    say("/away 000000");
    assertThat(away.view().lockedUntil()).isNotNull();
    say("/away " + PIN);
    assertThat(away.mode()).isEqualTo(Mode.OFF);
    assertThat(tg.sent().get(tg.sent().size() - 1).text()).contains("khoá");
    say("/away");
    assertThat(tg.sent().get(tg.sent().size() - 1).text()).contains("Cú pháp");

    clock.plus(Duration.ofMinutes(31));
    repo.write(repo.read().withPin(repo.read().pinHash(), false));
    tg.clear();
    say("/away " + PIN);
    assertThat(away.mode()).isEqualTo(Mode.OFF);
    assertThat(tg.sent()).isEmpty();
  }

  @Test
  void ac103MessagesSentWhileDevMapWasDownAreDropped() {
    for (int i = 5; i <= 7; i++) {
      ObjectNode u = (ObjectNode) message(ADMIN, "/away " + PIN, null);
      u.put("update_id", i);
      tg.updates.add(u);
    }
    assertThat(client.dropPending(TOKEN)).isEqualTo(8);
    assertThat(client.getUpdates(TOKEN, 8, 0)).isEmpty();
  }

  @Test
  void ac104ActingOnTheMachineTurnsAwayModeOff() {
    String id = ticket("Hoàn tiền");
    question(id, "Hoàn tiền thế nào? a) Hoàn toàn bộ b) Hoàn một phần");
    turnOn();
    Call item = withButton("Hoàn toàn bộ");
    tg.clear();
    away.machineActivity();
    assertThat(away.mode()).isEqualTo(Mode.OFF);
    List<Call> edits = tg.calls("editMessageText");
    assertThat(edits).anyMatch(e -> e.body().path("message_id").asInt() == item.id() && e.text().contains("Đã chuyển về máy tính")
        && e.body().path("reply_markup").path("inline_keyboard").isEmpty());
    assertThat(tg.sent()).hasSize(1);
    assertThat(tg.sent().get(0).text()).isEqualTo("Đã tắt chế độ ra ngoài vì bạn thao tác trên máy.");
    away.machineActivity(); // already off: nothing more
    assertThat(tg.sent()).hasSize(1);
  }

  @Test
  void ac105TelegramActsLikeTheMachine() throws Exception {
    String q = ticket("Hoàn tiền");
    question(q, "Hoàn tiền thế nào? a) Hoàn toàn bộ b) Hoàn một phần");
    String g = ticket("Huỷ đơn");
    status(g, "wait_approval");
    turnOn();
    int before = s.calls.size();
    press("Hoàn toàn bộ");
    assertThat(s.tasks.questions("shop", q)).isEmpty();
    assertThat(s.calls.size()).isGreaterThan(before);
    List<ChatMessage> chat = s.agents.chat("shop", q).messages();
    ChatMessage pmo = chat.stream().filter(m -> m.from().equals("PMO")).findFirst().orElseThrow();
    assertThat(pmo.text()).contains("Hoàn toàn bộ").doesNotContainIgnoringCase("telegram");
    assertThat(history(q)).contains("source: telegram");

    press("✏️ Không chốt");
    assertThat(tg.sent().get(tg.sent().size() - 1).body().path("reply_markup").path("force_reply").asBoolean()).isTrue();
    say("ngắn");
    assertThat(tg.sent().get(tg.sent().size() - 1).text()).contains("ít nhất 5 ký tự");
    say("Thiếu luồng hoàn tiền một phần");
    assertThat(tg.sent().get(tg.sent().size() - 1).text()).contains("Xem lại");
    press("Gửi");
    assertThat(s.tasks.detail("shop", g).task().status()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(s.tasks.detail("shop", g).task().feedback().text()).isEqualTo("Thiếu luồng hoàn tiền một phần");
    assertThat(history(g)).contains("source: telegram");
    String audit = Files.readString(Path.of(s.projects.get("shop").dataDir()).resolve("logs/audit.jsonl"));
    assertThat(audit).contains("\"source\":\"telegram\"");
  }

  @Test
  void ac106RepliesAndCommandsReachTheRightRoom() {
    String a = ticket("Hoàn tiền");
    status(a, "wait_approval");
    String b = ticket("Thông báo");
    turnOn();
    Call itemOfA = withButton("✅ Chốt");
    router.handle(message(ADMIN, "@SA giải thích lại AC-1 giúp", itemOfA.id()));
    assertThat(s.agents.chat("shop", a).messages()).anyMatch(m -> m.from().equals("PMO") && m.text().contains("AC-1"));
    assertThat(s.agents.chat("shop", b).messages()).noneMatch(m -> m.from().equals("PMO"));

    say("/ask " + b + " @Dev xem giúp log gửi mail");
    assertThat(s.agents.chat("shop", b).messages()).anyMatch(m -> m.from().equals("PMO") && m.text().contains("log gửi mail"));

    say("/task");
    Call list = tg.sent().get(tg.sent().size() - 1);
    assertThat(labels(list)).anyMatch(l -> l.startsWith("❗ " + a));
    press(list, labels(list).stream().filter(l -> l.contains(b)).findFirst().orElseThrow());
    Call actions = tg.calls("editMessageText").get(tg.calls("editMessageText").size() - 1);
    assertThat(labels(actions)).contains("💬 Hỏi SA", "💬 Hỏi Dev", "📄 Xem tóm tắt");
  }

  @Test
  void newGivesATaskFromTheRequestTextAlone() throws Exception {
    turnOn();
    say("/new");
    assertThat(tg.sent().get(tg.sent().size() - 1).text()).contains("Cú pháp");
    say("/new lỗi không gửi mail khi huỷ đơn");
    var t = s.tasks.list("shop").stream().filter(x -> x.type().equals("BUG")).findFirst().orElseThrow();
    assertThat(t.title()).isNotBlank();
    assertThat(history(t.id())).contains("source: telegram");
    assertThat(tg.sent().get(tg.sent().size() - 1).text()).contains(t.id(), "SA đang phân tích");
    assertThat(TelegramCommandRouter.typed("maint: nâng Spring")).containsExactly("MAINT", "nâng Spring");
    assertThat(TelegramCommandRouter.typed("thêm nút xuất Excel")).containsExactly("FEAT", "thêm nút xuất Excel");
    assertThat(TelegramCommandRouter.typed("bug")).containsExactly("FEAT", "bug");
  }

  @Test
  void ac107PagedChoicesAndForms() {
    turnOn();
    List<PendingItems.Option> nine = new ArrayList<>();
    for (int i = 1; i <= 9; i++) {
      nine.add(new PendingItems.Option("Lựa chọn " + i, "noop", null));
    }
    notifier.send("chọn", notifier.keyboard("shop", null, null, nine, List.of(new PendingItems.Option("Tóm tắt task", "noop", null)), 0),
        null);
    Call page1 = tg.sent().get(tg.sent().size() - 1);
    assertThat(labels(page1)).contains("Lựa chọn 6", "1/2", "›", "Tóm tắt task").doesNotContain("Lựa chọn 7");
    press(page1, "›");
    JsonNode markup = tg.calls("editMessageReplyMarkup").get(0).body().path("reply_markup");
    assertThat(markup.toString()).contains("Lựa chọn 9", "2/2").doesNotContain("Lựa chọn 1\"");
    assertThat(tg.calls("answerCallbackQuery")).isNotEmpty();

    String g = ticket("Huỷ đơn");
    status(g, "wait_approval");
    say("/pending");
    press("✏️ Không chốt");
    assertThat(router.form()).isNotNull();
    clock.plus(Duration.ofMinutes(31));
    router.expireForms();
    assertThat(router.form()).isNull();
    assertThat(tg.sent().get(tg.sent().size() - 1).text()).contains("30 phút");
    assertThat(s.tasks.detail("shop", g).task().status()).isEqualTo(TaskStatus.WAIT_APPROVAL);
  }

  @Test
  void ac108OldButtonsDoNothing() {
    String g = ticket("Huỷ đơn");
    gate(g);
    turnOn();
    Call card = withButton("✅ Chốt");
    s.orchestrator.transition("shop", g, "ready"); // decided on the machine first (no HTTP here, so the mode stays ON)
    later(Duration.ofSeconds(5));
    List<Call> edits = tg.calls("editMessageText");
    assertThat(edits.get(edits.size() - 1).body().path("message_id").asInt()).isEqualTo(card.id());
    assertThat(edits.get(edits.size() - 1).text()).contains("Đã được xử lý"); // the old card drops its buttons by itself
    press(card, "✅ Chốt");
    assertThat(lastAnswer()).isEqualTo("Đã được xử lý");
    assertThat(s.tasks.detail("shop", g).task().status()).isEqualTo(TaskStatus.READY);

    String g2 = ticket("Đổi địa chỉ");
    gate(g2);
    say("/pending");
    Call old = withButton("✅ Chốt");
    away.off(AwayModeService.OffReason.BUTTON);
    turnOn();
    press(old, "✅ Chốt");
    assertThat(lastAnswer()).isEqualTo("Đã thay đổi, xem lại");
    clock.plus(Duration.ofHours(25));
    press("✅ Chốt"); // sent again when ON, now expired
    assertThat(lastAnswer()).isEqualTo("Đã thay đổi, xem lại");
    assertThat(s.tasks.detail("shop", g2).task().status()).isEqualTo(TaskStatus.WAIT_APPROVAL);
  }

  @Test
  void ac109StalledTask() {
    String id = ticket("Đứng");
    status(id, "analysis");
    turnOn();
    clock.plus(Duration.ofMinutes(20));
    stalls.check(LocalDateTime.now(clock));
    later(Duration.ofSeconds(5));
    later(Duration.ofSeconds(61));
    Call msg = withButton("▶️ Chạy tiếp");
    assertThat(msg.text()).contains("Ticket đang đứng, cần chạy lại").contains("Chẩn đoán").contains("Agent dừng không báo lỗi");
    assertThat(s.agents.chat("shop", id).messages()).anyMatch(m -> m.card() != null && m.card().text().contains("Task đứng"));
    int before = s.calls.size();
    press(msg, "▶️ Chạy tiếp");
    assertThat(s.calls.size()).isGreaterThan(before);

    String other = ticket("Đứng nữa");
    status(other, "analysis");
    clock.plus(Duration.ofMinutes(20));
    stalls.check(LocalDateTime.now(clock));
    say("/pending");
    press("🔕 Bỏ qua 1 giờ");
    assertThat(stalls.stall("shop", other)).isEmpty();
    clock.plus(Duration.ofMinutes(30));
    stalls.check(LocalDateTime.now(clock));
    assertThat(stalls.stall("shop", other)).isEmpty();
    clock.plus(Duration.ofMinutes(31));
    stalls.check(LocalDateTime.now(clock));
    assertThat(stalls.stall("shop", other)).isPresent();
  }

  @Test
  void ac110PushFromTelegramOnlyBehindThePin() {
    String id = ticket("Hoàn tiền");
    TelegramSettings on = repo.read();
    repo.write(on.withOptions(new TelegramSettings(null, null, null, on.pinEnabled(), null, null, null, null, null, null, null, null,
        null, null, false, null)));
    status(id, "wait_confirm");
    turnOn();
    Call card = withButton("🕓 Duyệt khi tôi quay lại");
    assertThat(labels(card)).noneMatch(l -> l.toLowerCase().contains("push")); // switched off on the machine: no button
    press(card, "🕓 Duyệt khi tôi quay lại");
    assertThat(away.view().remindLater()).contains("shop/" + id);
    assertThat(s.tasks.detail("shop", id).task().status()).isEqualTo(TaskStatus.WAIT_CONFIRM);

    repo.write(on.withOptions(new TelegramSettings(null, null, null, on.pinEnabled(), null, null, null, null, null, null, null, null,
        null, null, null, null))); // default: the "Chốt push" button is there, the PIN still guards it
    say("/pending");
    press("✅ Chốt push (cần PIN)");
    tg.clear();
    say("000000");
    assertThat(tg.calls("deleteMessage")).hasSize(1);
    assertThat(tg.sent().get(0).text()).contains("PIN không đúng");
    assertThat(s.tasks.detail("shop", id).task().status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
  }

  /** SYNC-52: a button in an old message of a ticket that was closed since says so and changes nothing. */
  @Test
  void sync52ButtonsOfAClosedTicketDoNothing() throws Exception {
    String id = ticket("Hoàn tiền");
    status(id, "wait_approval");
    turnOn();
    Call old = withButton("✅ Chốt");
    s.agents.finish("shop", id, "làm tay rồi");
    String before = history(id);
    int calls = s.calls.size();
    press(old, "✅ Chốt");
    assertThat(s.tasks.detail("shop", id).task().status()).isEqualTo(TaskStatus.DONE);
    assertThat(history(id)).isEqualTo(before);
    assertThat(s.calls).hasSize(calls);
    assertThat(tg.calls).anyMatch(c -> c.body().toString().contains("Ticket đã đóng"));
  }

  /** AC-126 on Telegram: "Code rườm rà" → reason → optional place; the ticket is back in Implement with that feedback. */
  @Test
  void verboseCodeFromTelegram() {
    String id = ticket("Hoàn tiền");
    status(id, "wait_confirm");
    turnOn();
    press("🧹 Code rườm rà");
    press("trừu tượng thừa");
    press("Gửi luôn");
    assertThat(s.tasks.detail("shop", id).task().status()).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(s.tasks.detail("shop", id).task().feedback().text()).isEqualTo("Code rườm rà: trừu tượng thừa");
    assertThat(s.tasks.detail("shop", id).task().checks().get("lesson_needed")).startsWith("Code rườm rà");

    status(id, "wait_confirm");
    say("/pending");
    press("🧹 Code rườm rà");
    press("thừa hàm");
    press("Nhập vị trí");
    say("OrderService.helper");
    press("Gửi");
    assertThat(s.tasks.detail("shop", id).task().feedback().text()).isEqualTo("Code rườm rà: thừa hàm · vị trí: OrderService.helper");
  }

  @Test
  void ac111WhatLeavesForTelegramIsCleaned() {
    String token = "ghp_" + "a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6q7R8";
    String dirty = "Lỗi với token " + token + " ở D:\\code\\order\\A.java và /home/dev/app/src/B.java\n```java\nint x = 1;\n```\n"
        + "  int y = compute(); \nKết luận: thiếu kiểm tra";
    String clean = pending.clean(dirty, null);
    assertThat(clean).doesNotContain(token).doesNotContain("D:\\code").doesNotContain("/home/dev").doesNotContain("int x")
        .doesNotContain("compute()").contains("Kết luận: thiếu kiểm tra");

    String id = ticket("Hoàn tiền");
    question(id, "Gọi " + token + " hay dùng D:\\secret\\key.pem? a) Có b) Không");
    turnOn();
    String all = String.join("\n", tg.sent().stream().map(Call::text).toList());
    assertThat(all).contains("Có").doesNotContain(token).doesNotContain("D:\\secret");
  }

  @Test
  void ac112OnlyTheLockHolderSpeaks() {
    synced = true;
    readOnly = true;
    say("/away " + PIN);
    assertThat(away.mode()).isEqualTo(Mode.OFF);
    assertThat(tg.sent()).isEmpty();
    assertThatThrownBy(away::startPairing).hasMessageContaining("Máy khác");

    readOnly = false;
    say("/away " + PIN);
    assertThat(away.mode()).isEqualTo(Mode.ON);
    assertThat(tg.sent()).anyMatch(c -> c.text().contains("may-van-phong"));
  }

  /** BR-41: the PMO approves a document from the phone: one press, closed, nothing pushed. */
  @Test
  void br41DocumentIsApprovedFromTelegram() {
    turnOn();
    String id = s.tasks.create("shop", "FEAT", "", "Hướng dẫn hoàn tiền", "Viết hướng dẫn hoàn tiền", false,
        com.devmap.ticket.DevState.Options.NONE, com.devmap.ticket.Level.DOC).task().id();
    status(id, "analysis");
    s.tasks.transition("shop", id, "wait_confirm", com.devmap.ticket.TaskService.Actor.DEVMAP);
    later(Duration.ofSeconds(61));
    Call card = tg.sent().stream().filter(c -> c.text().contains("Tài liệu đã viết xong")).findFirst().orElseThrow();
    assertThat(labels(card)).noneMatch(l -> l.contains("push"));
    press(card, "✅ Duyệt");
    assertThat(s.tasks.detail("shop", id).task().status()).isEqualTo(com.devmap.ticket.TaskStatus.DONE);
  }

  @Test
  void ac113GroupedDigestAndQuietHours() {
    turnOn();
    String id = ticket("Hoàn tiền");
    String other = ticket("Thông báo");
    notifier.tick();
    tg.clear();
    question(id, "Câu 1?", "Câu 2?", "Câu 3?");
    status(id, "wait_approval");
    status(other, "analysis");
    later(Duration.ofSeconds(5));
    // the ticket waits on its questions and on the gate: they go out at once, each its own full card with its buttons
    assertThat(tg.sent()).hasSize(4);
    List<Call> asked = tg.sent().stream().filter(c -> c.text().contains("Agent hỏi bạn")).toList();
    assertThat(asked).hasSize(3);
    assertThat(asked.get(0).text()).contains("câu 1/3").contains("Câu 1?");
    assertThat(labels(asked.get(0))).contains("Trả lời khác ✏️").noneMatch(l -> l.startsWith("Mở:"));
    Call gate = tg.sent().stream().filter(c -> c.text().contains("Chờ bạn chốt giải pháp")).findFirst().orElseThrow();
    assertThat(gate.text()).contains("Mức: Sửa");
    assertThat(labels(gate)).contains("✅ Chốt").noneMatch(l -> l.startsWith("Mở:"));
    later(Duration.ofSeconds(61));
    List<Call> forTicket = tg.sent().stream().filter(c -> c.text().contains(id)).toList();
    assertThat(forTicket).hasSize(4); // nothing again after the minute

    later(Duration.ofMinutes(30));
    Call digest = tg.sent().get(tg.sent().size() - 1);
    assertThat(digest.text()).contains("Bản tin").contains(other).contains("Mới → Phân tích");

    TelegramSettings now = repo.read();
    repo.write(now.withOptions(new TelegramSettings(null, null, null, now.pinEnabled(), null, null, null, null, true, "00:00", "23:59",
        null, null, null, null, null)));
    say("/pending");
    assertThat(tg.sent().get(tg.sent().size() - 1).body().path("disable_notification").asBoolean()).isTrue();
  }

  @Test
  void floodControlWaitsRetryAfter() {
    tg.rateLimitOnce = true;
    long start = System.currentTimeMillis();
    client.send(TOKEN, ADMIN, "x", null, false, null);
    assertThat(System.currentTimeMillis() - start).isGreaterThanOrEqualTo(900);
    assertThat(tg.sent()).hasSize(1);
  }

  @Test
  void answersGoToTheAgentInOneSessionOnceEveryQuestionIsAnswered() {
    String q = ticket("Hoàn tiền");
    question(q, "Hoàn tiền thế nào? a) Hoàn toàn bộ b) Hoàn một phần", "Gửi mail cho khách? a) Gửi ngay b) Không gửi");
    turnOn();
    int before = s.calls.size();
    press("Hoàn toàn bộ");
    assertThat(s.calls).hasSize(before); // nothing reaches the agent yet
    assertThat(s.tasks.questions("shop", q)).hasSize(1);
    Call edited = tg.calls("editMessageText").get(tg.calls("editMessageText").size() - 1);
    assertThat(edited.text()).contains("Hoàn toàn bộ").contains("Còn 1 câu");

    press("Gửi ngay");
    assertThat(s.calls).hasSize(before + 1);
    List<ChatMessage> pmo = s.agents.chat("shop", q).messages().stream().filter(m -> m.from().equals("PMO")).toList();
    assertThat(pmo).hasSize(1);
    assertThat(pmo.get(0).text()).contains("PQ-1. Hoàn tiền thế nào?").contains("→ Hoàn toàn bộ").contains("PQ-2. Gửi mail")
        .contains("→ Gửi ngay");
    assertThat(s.tasks.questions("shop", q)).isEmpty();
  }

  @Test
  void anAnswerCountsAtOnceAndAwayModeEndingLosesNothing() {
    String q = ticket("Hoàn tiền");
    question(q, "Hoàn tiền thế nào? a) Hoàn toàn bộ b) Hoàn một phần", "Gửi mail cho khách? a) Gửi ngay b) Không gửi");
    turnOn();
    press("Hoàn một phần");
    away.off(AwayModeService.OffReason.BACK);
    assertThat(s.tasks.questions("shop", q)).singleElement().satisfies(x -> assertThat(x.text()).startsWith("Gửi mail"));
    assertThat(s.tasks.allQuestions("shop", q).get(0).answer()).isEqualTo("Hoàn một phần");
  }

  @Test
  @org.junit.jupiter.api.DisplayName("BR-01 INV-8 the page, the overview, Telegram and the file of the CLI say the same about every ticket")
  void everyChannelSaysTheSame() {
    ticket("Mới");
    String asks = ticket("Hỏi");
    question(asks, "Câu 1?", "Câu 2?");
    String waits = ticket("Chờ chốt");
    gate(waits);
    String closed = ticket("Đã đóng");
    question(closed, "Câu 3?");
    status(closed, "done");
    com.devmap.view.ViewFile file = new com.devmap.view.ViewFile(s.views, s.projects, s.home);
    file.write("shop");
    List<com.devmap.view.TicketView> page = s.views.list("shop");
    assertThat(page).hasSize(4).allSatisfy(v -> { // the table of BR-01; null = nothing to say
      assertThat(v.revision()).isPositive();
      assertThat(List.of(v.updatedAt(), v.status(), v.level(), v.allowedActions(), v.blockers(), v.nextSteps())).doesNotContainNull();
      assertThat(v.waitingOn()).isIn("ai", "pmo", "env", "queue", "quota", "none");
      assertThat(v.gateResult()).isIn("pass", "fail", "unchecked", "not_run");
    });
    assertThat(file.read("shop").orElseThrow().views()).isEqualTo(page);
    page.forEach(v -> assertThat(pending.of("shop", v.ticketId()).stream().map(PendingItems.Item::key).toList()).as(v.ticketId())
        .isEqualTo(v.pmoItems().stream().filter(i -> !i.kind().equals("start")).map(i -> i.key()).toList()));
    assertThat(s.views.overview().get(0).pending()).extracting(com.devmap.ticket.Task::id).containsExactlyInAnyOrder(asks, waits);
    assertThat(s.views.violations("shop")).isEmpty();
  }

  @Test
  void questionOptionsAreParsed() {
    assertThat(PendingItems.choices("Hoàn tiền thế nào? a) Hoàn toàn bộ b) Hoàn một phần c) Không hoàn"))
        .containsExactly("Hoàn toàn bộ", "Hoàn một phần", "Không hoàn");
    assertThat(PendingItems.choices("Có cần log không?")).isEmpty();
  }
}
