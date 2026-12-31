package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.ticket.Question;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import com.devmap.view.TicketGuard;
import com.devmap.view.TicketView;
import com.devmap.view.TicketView.PmoItem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * BRD phase 2, one source of state: the cases of BRD §6 marked phase 2 that the server decides, on the harness of {@link RoomFlowTest}
 * (real git, real MCP handler, scripted agent, everything in a temp folder). Restarts: {@link RestartTest}; browser: store.test.js.
 */
class StateFlowTest {

  @TempDir
  Path tmp;

  final RoomFlowTest f = new RoomFlowTest();

  @BeforeEach
  void setUp() throws Exception {
    f.tmp = tmp;
    f.setUp();
  }

  TicketView view(String id) {
    return f.views.get("shop", id);
  }

  List<String> kinds(String id) {
    return view(id).pmoItems().stream().map(PmoItem::kind).toList();
  }

  void holds() {
    assertThat(f.views.violations("shop")).isEmpty();
  }

  String asking(String code, String... questions) {
    String id = f.implementing(code);
    f.tasks.ask("shop", id, Actor.DEV, 1, List.of(questions));
    return id;
  }

  /** A ticket whose solution waits for the PMO. */
  String proposed(String code) {
    String id = f.tasks.create("shop", "FEAT", code, "Hoàn tiền", "Hoàn tiền khi huỷ đơn", false, AgentServiceTest.MANUAL).task().id();
    f.tasks.setRepos("shop", id, List.of("order-service"), Actor.PMO);
    f.tasks.transition("shop", id, "analysis", Actor.SA);
    f.tasks.writeDoc("shop", id, "analysis.md", RoomFlowTest.ANALYSIS, Actor.SA);
    f.tasks.writeDoc("shop", id, "plan.md", RoomFlowTest.PLAN, Actor.SA);
    f.tasks.transition("shop", id, "wait_approval", Actor.SA);
    return id;
  }

  /** Code written, gate passed for it, waiting for the PMO's approval of the result. */
  String toConfirm(String code) throws Exception {
    String id = f.implementing(code);
    f.devWrote(id, Map.of(RoomFlowTest.CODE + code.replace("-", "") + ".java", "package com.shop.order.service;\n\nclass "
        + code.replace("-", "") + " {\n}\n"), false);
    f.dev.gate("shop", id, Actor.DEV);
    f.put(id, "wait_confirm");
    f.tasks.changed("shop", id);
    assertThat(view(id).gateResult()).isEqualTo("pass");
    return id;
  }

  // ---------------------------------------------------------------- closing

  @Test
  @DisplayName("SYNC-09 a push is under way: finish, cancel and pause are refused, nothing half done")
  void nothingClosesDuringAPush() throws Exception {
    String id = toConfirm("S-09");
    CountDownLatch pushing = new CountDownLatch(1);
    CountDownLatch go = new CountDownLatch(1);
    Path origin = tmp.resolve("origin.git");
    f.git.run(tmp, "init", "--bare", origin.toString());
    f.git.run(f.repos.resolve("order-service"), "remote", "add", "origin", origin.toString());
    com.devmap.ticket.TicketGitService slow = f.dev;
    Thread holder = new Thread(() -> {
      synchronized (slow) { // git work of another ticket: the push waits for the lock, already announced
        pushing.countDown();
        await(go);
      }
    });
    holder.start();
    assertThat(pushing.await(10, TimeUnit.SECONDS)).isTrue();
    AtomicReference<RuntimeException> failed = new AtomicReference<>();
    Thread push = new Thread(() -> {
      try {
        f.dev.confirmPush("shop", id, Actor.PMO);
      } catch (RuntimeException e) {
        failed.set(e);
      }
    });
    push.start();
    for (int i = 0; i < 200 && !f.dev.pushing("shop", id); i++) {
      Thread.sleep(10);
    }
    assertThatThrownBy(() -> f.agents.finish("shop", id, "xong")).hasMessageContaining("đang push, chờ xong");
    assertThatThrownBy(() -> f.agents.cancel("shop", id, null)).hasMessageContaining("đang push, chờ xong");
    assertThatThrownBy(() -> f.agents.pause("shop", id)).hasMessageContaining("đang push, chờ xong");
    assertThat(f.status(id)).isEqualTo(TaskStatus.WAIT_CONFIRM);
    assertThat(view(id).allowedActions()).isEmpty();
    go.countDown();
    push.join(30_000);
    assertThat(failed.get()).isNull();
    assertThat(f.status(id)).isEqualTo(TaskStatus.DONE);
    holds();
  }

  @Test
  @DisplayName("SYNC-10 a question on a done ticket: answered, still done, nothing waits for the PMO")
  void doneTicketAnswersQuestions() {
    String id = f.implementing("S-10");
    f.agents.finish("shop", id, "đã push tay");
    f.fake.scripts.add(c -> {
      assertThat(f.tool(c, "ask_pmo", Map.of("questions", List.of("Còn gì không?")))).startsWith("ERR").contains("chỉ đọc");
      assertThat(f.tool(c, "write_ticket_doc", Map.of("name", "summary.md", "content", "x"))).startsWith("ERR");
      return "RefundService hoàn đủ tiền";
    });
    f.room.send("shop", id, "@SA hoàn tiền tính thế nào?", "", null);
    assertThat(f.agents.chat("shop", id).messages()).extracting(ChatMessage::text).contains("RefundService hoàn đủ tiền");
    assertThat(f.status(id)).isEqualTo(TaskStatus.DONE);
    assertThat(view(id).pmoItems()).isEmpty();
    holds();
  }

  // ---------------------------------------------------------------- questions

  @Test
  @DisplayName("SYNC-11 one open question answered: gone from the summary, the agent goes on exactly once")
  void oneAnswerOneSession() {
    String id = asking("S-11", "Hoàn tiền có tính phí không?");
    assertThat(view(id).waitingOn()).isEqualTo("pmo");
    assertThat(view(id).waitingReason()).contains("1 câu hỏi");
    f.fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("PQ-1. Hoàn tiền có tính phí không?", "→ không tính phí");
      return "Đã rõ";
    });
    AgentService.Answered a = f.agents.answerQuestions("shop", id, Map.of("PQ-1", "không tính phí"), false);
    assertThat(a.left()).isZero();
    assertThat(f.fake.calls).hasSize(1);
    assertThat(kinds(id)).doesNotContain("question");
    assertThat(f.tasks.allQuestions("shop", id)).singleElement().satisfies(q -> {
      assertThat(q.status()).isEqualTo(Question.ANSWERED);
      assertThat(q.sent()).isTrue();
    });
    holds();
  }

  @Test
  @DisplayName("SYNC-12, SYNC-13, BR-10 one of three answered: two left, no session; going on with that closes the two and starts one")
  void partOfTheAnswers() {
    String id = asking("S-12", "Câu 1?", "Câu 2?", "Câu 3?");
    assertThat(f.agents.answerQuestions("shop", id, Map.of("PQ-2", "có"), false).left()).isEqualTo(2);
    assertThat(f.fake.calls).isEmpty();
    assertThat(view(id).waitingReason()).contains("2 câu hỏi");
    holds();

    f.fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("Câu 2?", "→ có");
      return "ok";
    });
    assertThat(f.agents.answerQuestions("shop", id, Map.of(), true).left()).isZero();
    assertThat(f.fake.calls).hasSize(1);
    assertThat(f.tasks.allQuestions("shop", id)).extracting(Question::status).containsExactly("closed", "answered", "closed");
    holds();
  }

  @Test
  @DisplayName("SYNC-14 answered already: a second answer is refused and starts nothing")
  void answeredTwice() {
    String id = asking("S-14", "Câu 1?");
    f.agents.answerQuestions("shop", id, Map.of("PQ-1", "có"), false);
    assertThatThrownBy(() -> f.agents.answerQuestions("shop", id, Map.of("PQ-1", "không"), false)).hasMessageContaining("đã");
    assertThat(f.fake.calls).hasSize(1);
    assertThat(f.tasks.allQuestions("shop", id).get(0).answer()).isEqualTo("có");
  }

  @Test
  @DisplayName("BR-07 BR-08 ask_pmo makes a question of its own with role, session, round and time in questions.json; no document is read")
  void aQuestionIsData() throws Exception {
    String id = f.implementing("S-07Q");
    f.fake.scripts.add(c -> {
      assertThat(f.tool(c, "ask_pmo", Map.of("questions", List.of("Hoàn tối đa mấy lần?")))).doesNotStartWith("ERR");
      return "### Câu hỏi chờ PMO\n\n1. Câu chỉ nằm trong lời văn?";
    });
    f.agents.answer("shop", id, "dev", "Làm tiếp", false, true);
    Question q = f.tasks.allQuestions("shop", id).get(0);
    assertThat(f.tasks.allQuestions("shop", id)).hasSize(1);
    assertThat(q.id()).isEqualTo("PQ-1");
    assertThat(q.role()).isEqualTo("DEV");
    assertThat(f.agents.chat("shop", id).messages()).anyMatch(m -> q.session() != null && m.id() == q.session() && m.from().equals("DEV"));
    assertThat(q.round()).isEqualTo(f.tasks.detail("shop", id).task().approvalRound());
    assertThat(q.asked()).isNotBlank();
    String file = Files.readString(f.tasks.folder("shop", id).resolve("questions.json"));
    assertThat(file).contains("PQ-1", "Hoàn tối đa mấy lần?", "open").doesNotContain("lời văn");
    f.agents.answerQuestions("shop", id, Map.of("PQ-1", "hai lần"), false);
    Question a = f.tasks.allQuestions("shop", id).get(0);
    assertThat(a.status()).isEqualTo(Question.ANSWERED);
    assertThat(a.answer()).isEqualTo("hai lần");
    assertThat(a.closed()).isNotBlank();
  }

  @Test
  @DisplayName("BR-37 changed code is pushed only after a gate and the PMO's approval, at every level; a skipped gate stays Chưa kiểm")
  void theFloorIsHeldByCode() throws Exception {
    Path origin = tmp.resolve("origin.git");
    f.git.run(tmp, "init", "--bare", "-q", origin.toString());
    f.git.run(f.repos.resolve("order-service"), "remote", "add", "origin", origin.toString());
    for (String level : List.of("LIGHT", "STANDARD", "DEEP")) {
      String id = f.implementing("S-37" + level.charAt(0));
      f.tasks.setRisk("shop", id, level, "thử", Actor.PMO);
      f.devWrote(id, Map.of(RoomFlowTest.CODE + "F" + level + ".java", "package com.shop.order.service;\n\nclass F" + level + " {\n}\n"),
          false);
      assertThatThrownBy(() -> f.tasks.transition("shop", id, "verify", Actor.DEV)).as("no gate yet").isInstanceOf(RuntimeException.class);
      f.put(id, "wait_confirm");
      assertThatThrownBy(() -> f.dev.confirmPush("shop", id, Actor.PMO)).hasMessageContaining("chưa qua quality gate");
      f.put(id, "implement");
      if (level.equals("STANDARD")) {
        f.dev.waiveGate("shop", id, "other", "máy thiếu Docker", Actor.PMO);
      } else {
        f.dev.gate("shop", id, Actor.DEV);
      }
      f.put(id, "wait_confirm");
      for (Actor agent : List.of(Actor.DEV, Actor.SA, Actor.DEVMAP)) {
        assertThatThrownBy(() -> f.dev.confirmPush("shop", id, agent)).hasMessageContaining("Chỉ PMO");
      }
      assertThat(f.git.run(origin, "for-each-ref", "--format=%(refname)").output()).doesNotContain("S-37" + level.charAt(0));
      f.dev.confirmPush("shop", id, Actor.PMO);
      assertThat(f.status(id)).isEqualTo(TaskStatus.DONE);
      assertThat(f.git.run(origin, "for-each-ref", "--format=%(refname)").output()).contains("S-37" + level.charAt(0));
      f.tasks.changed("shop", id);
      assertThat(view(id).gateResult()).isEqualTo(level.equals("STANDARD") ? "unchecked" : "pass");
    }
  }

  @Test
  @DisplayName("SYNC-15 BR-08 the heading \"Câu hỏi chờ PMO\" in summary.md asks nothing")
  void aHeadingIsNoQuestion() {
    String id = f.implementing("S-15");
    f.tasks.writeDoc("shop", id, "summary.md", "# Tóm tắt\n\n### Câu hỏi chờ PMO\n\n1. Có tính phí không?\n", Actor.SA);
    assertThat(f.tasks.questions("shop", id)).isEmpty();
    assertThat(kinds(id)).doesNotContain("question");
  }

  @Test
  @DisplayName("SYNC-16 BR-09 tickets of an older DevMap: open ones import their questions as open, closed ones as closed, once")
  void oldQuestionsAreImportedOnce() throws Exception {
    String text = "# Tóm tắt\n\n### Câu hỏi chờ PMO\n\n1. Có tính phí\n   không?\n2. Mấy lần?\n";
    String open = f.implementing("S-16");
    f.tasks.writeDoc("shop", open, "summary.md", text, Actor.SA);
    f.agents.pause("shop", open);
    String closed = f.implementing("S-16B");
    f.tasks.writeDoc("shop", closed, "summary.md", text, Actor.SA);
    f.put(closed, "done");
    for (String id : List.of(open, closed)) {
      Files.delete(f.tasks.folder("shop", id).resolve("questions.json"));
    }
    String before = Files.readString(f.tasks.folder("shop", open).resolve("summary.md"));

    for (int i = 0; i < 2; i++) {
      f.tasks.migrateQuestions("shop");
      assertThat(f.tasks.allQuestions("shop", open)).extracting(Question::text).containsExactly("Có tính phí không?", "Mấy lần?");
      assertThat(f.tasks.allQuestions("shop", open)).allMatch(Question::open);
      assertThat(f.tasks.allQuestions("shop", closed)).hasSize(2).allMatch(q -> q.status().equals(Question.CLOSED));
    }
    assertThat(Files.readString(f.tasks.folder("shop", open).resolve("summary.md"))).isEqualTo(before);
  }

  @Test
  @DisplayName("SYNC-48 paused with an open question: quiet while paused, shown again on resume, no session before the answer")
  void pausedQuestionsComeBack() {
    String id = asking("S-48", "Câu 1?");
    f.agents.pause("shop", id);
    assertThat(view(id).pmoItems()).isEmpty();
    assertThat(view(id).waitingOn()).isEqualTo("none");
    assertThat(f.views.overview().get(0).pending()).noneMatch(x -> x.id().equals(id));
    holds();
    f.agents.resume("shop", id);
    assertThat(kinds(id)).containsExactly("question");
    assertThat(f.fake.calls).isEmpty();
    holds();
  }

  // ---------------------------------------------------------------- approval and outdated screens

  @Test
  @DisplayName("SYNC-18 SA rewrote the solution while the PMO read the old one: approving is refused with the new summary")
  void approvingAnUnreadVersion() {
    String id = proposed("S-18");
    TicketView read = view(id);
    f.tasks.writeDoc("shop", id, "plan.md", RoomFlowTest.PLAN + "- Bước 10: thêm mới\n", Actor.SA);
    assertThatThrownBy(() -> f.guard.run("shop", id, read.revision(), () -> f.sync.transition("shop", id, "ready")))
        .isInstanceOfSatisfying(TicketGuard.Refused.class, e -> {
          assertThat(e.view().revision()).isGreaterThan(read.revision());
          assertThat(e.view().docs().get("plan.md")).isEqualTo(read.docs().get("plan.md") + 1);
        });
    assertThat(f.status(id)).isEqualTo(TaskStatus.WAIT_APPROVAL);
  }

  @Test
  @DisplayName("SYNC-19, SYNC-21, SYNC-22, BR-03 approved elsewhere: the other screen's decision does nothing and gets the new state")
  void theFirstDecisionCounts() {
    String id = proposed("S-19");
    long seen = view(id).revision();
    f.guard.run("shop", id, seen, () -> f.sync.transition("shop", id, "ready"));
    assertThat(f.status(id)).isEqualTo(TaskStatus.READY);
    assertThatThrownBy(() -> f.guard.run("shop", id, seen, () -> f.sync.transition("shop", id, "ready")))
        .isInstanceOf(TicketGuard.Refused.class).hasMessageContaining("vừa thay đổi");
    assertThatThrownBy(() -> f.guard.run("shop", id, seen, () -> f.agents.reject("shop", id, "chưa đủ chi tiết")))
        .isInstanceOfSatisfying(TicketGuard.Refused.class, e -> assertThat(e.view().status()).isEqualTo("ready"));
    assertThat(f.status(id)).isEqualTo(TaskStatus.READY);
    assertThat(kinds(id)).doesNotContain("approve");
  }

  @Test
  @DisplayName("SYNC-20 BR-03 a double click carries the same action code: one move, one result")
  void aDoubleClickRunsOnce() throws Exception {
    String id = proposed("S-20");
    List<Task> results = java.util.Collections.synchronizedList(new ArrayList<>());
    long seen = view(id).revision();
    Runnable click = () -> results.add(f.guard.once("op-1", () -> f.guard.run("shop", id, seen, () -> f.sync.transition("shop", id,
        "ready"))));
    Thread a = new Thread(click);
    Thread b = new Thread(click);
    a.start();
    b.start();
    a.join(20_000);
    b.join(20_000);
    assertThat(results).hasSize(2);
    assertThat(results.get(0)).isSameAs(results.get(1));
    assertThat(f.history(id).split("wait_approval → ready", -1)).hasSize(2);
  }

  @Test
  @DisplayName("SYNC-21 two channels at the same moment: one runs, the other is told and gets the summary")
  void oneActionAtATime() throws Exception {
    String id = proposed("S-21");
    CountDownLatch inside = new CountDownLatch(1);
    CountDownLatch go = new CountDownLatch(1);
    Thread web = new Thread(() -> f.guard.run("shop", id, null, () -> {
      inside.countDown();
      await(go);
      return f.sync.transition("shop", id, "ready");
    }));
    web.start();
    assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();
    assertThatThrownBy(() -> f.guard.run("shop", id, null, () -> f.agents.reject("shop", id, "chưa đủ chi tiết")))
        .isInstanceOf(TicketGuard.Refused.class).hasMessageContaining("đang được xử lý");
    go.countDown();
    web.join(20_000);
    assertThat(f.status(id)).isEqualTo(TaskStatus.READY);
  }

  @Test
  @DisplayName("SYNC-23 waiting for approval, code edited by hand: not pushed, gate not_run, the reason is said")
  void handEditedCodeIsNotPushed() throws Exception {
    String id = toConfirm("S-23");
    Files.writeString(f.repos.resolve("order-service/README.md"), "sửa tay\n");
    assertThat(view(id).gateResult()).isEqualTo("not_run");
    assertThatThrownBy(() -> f.dev.confirmPush("shop", id, Actor.PMO)).hasMessageContaining("chưa qua quality gate");
    assertThat(f.status(id)).isEqualTo(TaskStatus.WAIT_CONFIRM);
    holds();
  }

  @Test
  @DisplayName("SYNC-24 waiting for approval, the base branch moved: verified again, the approval card is gone meanwhile")
  void aNewBaseTakesTheCardAway() throws Exception {
    String id = toConfirm("S-24");
    f.baseMoved("BASE24.md");
    List<String> during = new ArrayList<>();
    f.fake.scripts.add(c -> {
      during.addAll(kinds(id));
      during.add(view(id).status());
      return "đang kiểm";
    });
    f.sync.scanBases();
    assertThat(during).containsExactly("verify");
    assertThat(f.cards(id)).anyMatch(c -> c.text().contains("Nhánh nền có thay đổi mới"));
    holds();
  }

  @Test
  @DisplayName("SYNC-25 two repos, one push refused: not done, the result per repo is kept, trying again only pushes the other")
  void onePushOfTwoFails() throws Exception {
    String id = toConfirm("S-25");
    f.tasks.pushState("shop", id, Map.of("order-service", "PUSHED", "payment-service", "FAILED"));
    TicketView v = view(id);
    assertThat(v.status()).isEqualTo("wait_confirm");
    assertThat(v.pmoItems()).singleElement().satisfies(i -> assertThat(i.detail()).contains("order-service đã push",
        "payment-service chưa push được"));
    // the pushes themselves, repo by repo: TicketGitServiceTest (AC-61)
  }

  // ---------------------------------------------------------------- sessions and the queue

  @Test
  @DisplayName("SYNC-26 BR-04 a session that ended calls a tool: refused, audited, nothing changes")
  void lateCallsAreRefused() throws Exception {
    String id = f.implementing("S-26");
    f.agents.answer("shop", id, "dev", "Làm tiếp", false, true);
    AgentProvider.Call old = f.fake.calls.get(0);
    assertThatThrownBy(() -> f.tool(old, "set_status", Map.of("to", "verify"))).hasMessageContaining("đã kết thúc");
    assertThat(f.status(id)).isEqualTo(TaskStatus.IMPLEMENT);
    StringBuilder audit = new StringBuilder();
    try (var files = Files.walk(tmp.resolve("data"))) {
      for (Path p : files.filter(x -> x.toString().contains("logs") && Files.isRegularFile(x)).toList()) {
        audit.append(Files.readString(p));
      }
    }
    assertThat(audit).contains("Từ chối lời gọi đến muộn");
  }

  @Test
  @DisplayName("SYNC-27 a session ends without a move or a question: not \"working\", the ticket says it stands still")
  void aSilentEndIsNoticed() {
    String id = f.implementing("S-27");
    f.agents.answer("shop", id, "dev", "Làm tiếp", false, true);
    assertThat(view(id).activity()).isNull();
    assertThat(view(id).pmoItems()).singleElement().satisfies(i -> assertThat(i.title()).contains("Ticket đang đứng, cần chạy lại"));
    assertThat(view(id).allowedActions()).contains("continue");
    holds();
  }

  @Test
  @DisplayName("SYNC-28 a session killed by the time limit: not \"working\", the time of the retry shows")
  void aTimedOutSessionShowsItsRetry() {
    String id = f.implementing("S-28");
    f.config(f.projects.get("shop").config().room().withSelfFix(3, List.of(300)));
    f.fake.failures = 1;
    f.fake.failure = "Quá 30 phút, DevMap dừng phiên";
    f.agents.answer("shop", id, "dev", "Làm tiếp", false, true);
    TicketView v = view(id);
    assertThat(v.activity()).isNull();
    assertThat(v.waitingOn()).isEqualTo("ai");
    assertThat(v.waitingUntil()).isNotNull();
    assertThat(v.waitingReason()).contains("tự thử lại lúc " + v.waitingUntil());
    holds();
  }

  @Test
  @DisplayName("SYNC-29 out of quota: says when it goes on, no error")
  void quotaShowsWhenItGoesOn() {
    String id = f.implementing("S-29");
    f.fake.failures = 1;
    f.fake.failure = "Claude AI usage limit reached|9999999999";
    f.agents.answer("shop", id, "dev", "Làm tiếp", false, true);
    TicketView v = view(id);
    assertThat(v.waitingOn()).isEqualTo("quota");
    assertThat(v.waitingReason()).contains("Chờ hạn mức", v.waitingUntil());
    assertThat(v.pmoItems()).isEmpty();
    holds();
  }

  @Test
  @DisplayName("SYNC-30 the first of the queue is done: the second moves up and starts; one Dev at a time")
  void theQueueMovesUp() throws Exception {
    String a = proposed("S-30A");
    String b = proposed("S-30B");
    f.tasks.setRepos("shop", b, List.of("payment-service"), Actor.PMO); // the same repo would hold it until a is pushed
    f.tasks.writeDoc("shop", b, "plan.md", "# Plan\n\n- Bước 1: sửa Khac.java\n", Actor.SA);
    f.tasks.transition("shop", a, "ready", Actor.PMO);
    f.tasks.transition("shop", b, "ready", Actor.PMO);
    List<String> devs = new ArrayList<>();
    List<TicketView> second = new ArrayList<>();
    f.fake.scripts.add(c -> {
      devs.add(a);
      second.add(view(b));
      f.put(a, "verify");
      f.tasks.changed("shop", a);
      return "ok";
    });
    f.fake.scripts.add(c -> { // SA verifies a
      f.tasks.writeDoc("shop", a, "verify.md", "x", Actor.SA);
      f.put(a, "wait_confirm");
      f.tasks.changed("shop", a);
      return "ok";
    });
    f.fake.scripts.add(c -> {
      devs.add(b);
      assertThat(f.agents.activity("shop").working()).containsOnlyKeys(b);
      return "ok";
    });
    f.agents.runQueue("shop", true);
    assertThat(devs).containsExactly(a, b);
    assertThat(second).singleElement().satisfies(v -> {
      assertThat(v.waitingOn()).isEqualTo("queue");
      assertThat(v.queuePosition()).isEqualTo(1);
      assertThat(v.waitingReason()).contains(a);
    });
    assertThat(view(b).status()).isEqualTo("implement");
    f.agents.runQueue("shop", false);
    holds();
  }

  @Test
  @DisplayName("SYNC-31 ready, the repo is held by another ticket: that ticket is named")
  void theHolderIsNamed() {
    String holder = f.implementing("S-31A");
    String id = proposed("S-31B");
    f.tasks.transition("shop", id, "ready", Actor.PMO);
    assertThat(view(id).blockers()).anySatisfy(b -> assertThat(b.text()).isEqualTo("order-service đang do " + holder + " giữ"));
    holds();
  }

  @Test
  @DisplayName("SYNC-32 BR-04 pause and resume at once: one new session, the old one can write nothing")
  void pauseThenResume() throws Exception {
    String id = f.implementing("S-32");
    f.config(f.projects.get("shop").config().room().withSafeStopSeconds(1));
    List<AgentProvider.Call> calls = java.util.Collections.synchronizedList(new ArrayList<>());
    CountDownLatch first = new CountDownLatch(1);
    CountDownLatch cancelled = new CountDownLatch(1);
    AgentService threaded = f.threaded(new AgentProvider() {
      @Override
      public Result run(Call call, java.util.function.Consumer<Event> sink) {
        calls.add(call);
        if (calls.size() == 1) {
          first.countDown();
          await(cancelled);
        }
        return new Result(true, "ok", Usage.ZERO);
      }

      @Override
      public void cancel(String token) {
        cancelled.countDown();
      }
    });
    f.agents = threaded;
    threaded.answer("shop", id, "dev", "Làm tiếp", false, true);
    assertThat(first.await(20, TimeUnit.SECONDS)).isTrue();
    threaded.pause("shop", id);
    assertThat(f.status(id)).isEqualTo(TaskStatus.PAUSED);
    threaded.resume("shop", id);
    idle(threaded, id);
    assertThat(calls).hasSize(2);
    McpServer mcp = new McpServer(threaded, f.tools);
    assertThatThrownBy(() -> mcp.handle(calls.get(0).sessionToken(), RoomFlowTest.JSON.valueToTree(Map.of("jsonrpc", "2.0", "id", 1,
        "method", "tools/call", "params", Map.of("name", "set_status", "arguments", Map.of("to", "verify"))))))
        .hasMessageContaining("đã kết thúc");
  }

  @Test
  @DisplayName("INV-3 a second session beside a working one only reads")
  void oneWriterPerTicket() throws Exception {
    String id = f.implementing("S-INV3");
    CountDownLatch inside = new CountDownLatch(1);
    CountDownLatch go = new CountDownLatch(1);
    AtomicReference<List<String>> tools = new AtomicReference<>();
    AgentService[] agent = new AgentService[1];
    agent[0] = f.threaded((call, sink) -> {
      if (call.prompt().contains("· DEV ·")) {
        inside.countDown();
        await(go);
      } else {
        tools.set(f.tools.list(agent[0].session(call.sessionToken())).stream().map(AgentTools.Tool::name).toList());
        go.countDown();
      }
      return new AgentProvider.Result(true, "ok", AgentProvider.Usage.ZERO);
    });
    f.agents = agent[0];
    f.connect();
    agent[0].answer("shop", id, "dev", "Làm tiếp", false, true);
    assertThat(inside.await(20, TimeUnit.SECONDS)).isTrue();
    assertThatThrownBy(() -> agent[0].verify("shop", id)).hasMessageContaining("đang chạy");
    agent[0].answer("shop", id, "sa", "Hoàn tiền tính sao?", false, true);
    idle(agent[0], id);
    assertThat(tools.get()).contains("get_spec", "write_proposal", "ask_pmo")
        .doesNotContain("write_ticket_doc", "set_status", "write_file");
  }

  // ---------------------------------------------------------------- flags and the gate

  @Test
  @DisplayName("SYNC-33 the cause of a block is gone: the flag clears by itself, the ticket goes on or says what is next")
  void blocksClearThemselves() {
    String holder = f.implementing("S-33A");
    String id = proposed("S-33B");
    for (String t : List.of(holder, id)) {
      f.tasks.writeDoc("shop", t, "plan.md", "# Plan\n\n- Bước 1: sửa RefundService.java\n", Actor.SA);
    }
    f.tasks.transition("shop", id, "ready", Actor.PMO);
    assertThatThrownBy(() -> f.dev.start("shop", id, Actor.PMO)).hasMessageContaining("Chạm cùng file");
    assertThat(kinds(id)).contains("overlap");
    f.agents.cancel("shop", holder, null);
    f.sync.recheck();
    assertThat(f.flags(id).fileOverlap()).isEmpty();
    assertThat(kinds(id)).containsExactly("start_dev");

    String env = f.implementing("S-33C");
    f.tasks.block("shop", env, "env_unavailable", "Môi trường test không chạy được ở bước [mvn test]: JAVA_HOME");
    assertThat(view(env).waitingOn()).isEqualTo("env");
    f.dev.gate("shop", env, Actor.PMO);
    assertThat(f.flags(env).envUnavailable()).isNull();
    holds();
  }

  @Test
  @DisplayName("SYNC-34 the gate passed, then Dev changes a line: not_run in the summary of every channel")
  void theGateBelongsToTheCodeItRanOn() throws Exception {
    String id = f.implementing("S-34");
    f.devWrote(id, Map.of(RoomFlowTest.CODE + "G.java", "class G {\n}\n"), false);
    f.dev.gate("shop", id, Actor.DEV);
    assertThat(view(id).gateResult()).isEqualTo("pass");
    f.devWrote(id, Map.of(RoomFlowTest.CODE + "G.java", "class G {\n  int x;\n}\n"), false);
    assertThat(view(id).gateResult()).isEqualTo("not_run");
    holds();
  }

  @Test
  @DisplayName("BR-11 a manual move with open questions asks first: keep or close; a running agent is stopped, not a reason to refuse")
  void aManualMoveAsksAboutTheQuestions() {
    String id = asking("S-FS", "Câu 1?");
    assertThatThrownBy(() -> f.agents.forceStatus("shop", id, "analysis", "làm lại", null)).hasMessageContaining("giữ hay đóng");
    f.agents.forceStatus("shop", id, "analysis", "làm lại", true);
    assertThat(kinds(id)).containsExactly("question");
    f.agents.forceStatus("shop", id, "implement", "quay lại", false);
    assertThat(f.tasks.questions("shop", id)).isEmpty();
    assertThat(f.tasks.allQuestions("shop", id).get(0).status()).isEqualTo(Question.CLOSED);
    holds();
  }

  @Test
  @DisplayName("BR-02 every change announces itself with the revision before it, so a gap can be seen")
  void changesAreNumbered() {
    String id = proposed("S-REV");
    f.shown.clear();
    long start = view(id).revision();
    f.shown.clear();
    f.sync.transition("shop", id, "ready");
    view(id);
    f.agents.pause("shop", id);
    view(id);
    long prev = start;
    assertThat(f.shown).isNotEmpty();
    for (var c : f.shown.stream().filter(x -> x.view().ticketId().equals(id)).toList()) {
      assertThat(c.prev()).isEqualTo(prev);
      assertThat(c.revision()).isGreaterThan(prev);
      prev = c.revision();
    }
    assertThat(view(id).revision()).isEqualTo(prev);
  }

  @Test
  @DisplayName("BR-01 allowed_actions is the one list of buttons: what it holds at every status, and pause works where it is listed")
  void theButtonsOfEveryStatus() throws Exception {
    String id = f.implementing("S-01B");
    Map<String, List<String>> own = new java.util.LinkedHashMap<>();
    own.put("analysis", List.of("continue", "pause"));
    own.put("wait_approval", List.of("approve", "reject", "pause"));
    own.put("ready", List.of("implement", "pause"));
    own.put("implement", List.of("continue", "pull_base", "implement", "run_gate", "waive_gate", "pause"));
    own.put("verify", List.of("continue", "pause"));
    own.put("wait_confirm", List.of("push", "reject", "verbose", "pause"));
    for (var e : own.entrySet()) {
      f.put(id, e.getKey());
      f.tasks.changed("shop", id);
      List<String> want = new ArrayList<>(e.getValue());
      want.addAll(List.of("finish", "cancel", "level", "sync_pause", "handoff", "force_status"));
      assertThat(view(id).allowedActions()).as(e.getKey()).containsExactlyInAnyOrderElementsOf(want);
      f.agents.pause("shop", id);
      assertThat(view(id).allowedActions()).contains("resume").doesNotContain("pause");
    }
    f.put(id, "done");
    f.tasks.changed("shop", id);
    assertThat(view(id).allowedActions()).containsExactly("report_bug", "add_logic", "force_status");
    f.put(id, "cancelled");
    f.tasks.changed("shop", id);
    assertThat(view(id).allowedActions()).containsExactly("restore", "force_status");

    String running = f.implementing("S-01C");
    f.fake.scripts.add(c -> {
      assertThat(view(running).allowedActions()).contains("pause", "pull_base")
          .doesNotContain("implement", "run_gate", "waive_gate", "handoff", "continue");
      return "ok";
    });
    f.agents.answer("shop", running, "dev", "Làm tiếp", false, true);
    assertThat(f.fake.calls).isNotEmpty();
  }

  @Test
  @DisplayName("SYNC-45 another machine holds the project: only shown, with that machine and the time of the data")
  void theOtherMachineIsNamed() {
    String id = proposed("S-45");
    f.lockedBy = "may-a";
    TicketView v = view(id);
    assertThat(v.readOnly().machine()).isEqualTo("may-a");
    assertThat(v.readOnly().at()).isEqualTo("2026-12-01 09:05");
    assertThat(v.allowedActions()).isEmpty();
  }

  static void idle(AgentService agents, String id) throws InterruptedException {
    for (int i = 0; i < 400 && (agents.busy("shop", id) || agents.settling("shop", id)); i++) {
      Thread.sleep(50);
    }
    assertThat(agents.busy("shop", id)).isFalse();
  }

  static void await(CountDownLatch latch) {
    try {
      latch.await(30, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
