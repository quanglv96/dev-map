package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.proposal.Proposal;
import com.devmap.proposal.ProposalService;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * BRD phase 1, closing a ticket: every case of BRD §6 marked phase 1 that the server decides, on the harness of {@link RoomFlowTest}
 * (real git, real MCP handler, scripted agent, everything in a temp folder).
 */
class ClosingFlowTest {

  static final String SUMMARY = "# Tóm tắt\n\n## Đã chốt\n\n- hoàn đủ tiền\n\n### Câu hỏi chờ PMO\n\n1. Hoàn tiền có tính phí\n   không?\n"
      + "2. Giới hạn số lần hoàn?\n\n## Việc đã làm\n\n- phân tích\n";

  @TempDir
  Path tmp;

  final RoomFlowTest f = new RoomFlowTest();

  @BeforeEach
  void setUp() throws Exception {
    f.tmp = tmp;
    f.setUp();
  }

  /** An implementing ticket whose agent asked the PMO two questions; the document holds text of its own. */
  String asking(String code) {
    String id = f.implementing(code);
    f.tasks.writeDoc("shop", id, "summary.md", SUMMARY, Actor.SA);
    f.tasks.ask("shop", id, Actor.SA, null, List.of("Hoàn tiền có tính phí không?", "Giới hạn số lần hoàn?"));
    assertThat(f.agents.activity("shop").questions()).containsEntry(id, 2);
    return id;
  }

  String summary(String id) {
    return f.tasks.readDoc("shop", id, "summary.md").content();
  }

  /** INV-1 as far as phase 1 goes: nothing of a closed ticket waits for the PMO or for a session. */
  void nothingWaits(String id) {
    Task t = f.tasks.detail("shop", id).task();
    assertThat(t.status().isClosed()).isTrue();
    assertThat(t.needsYou()).isFalse();
    assertThat(t.flags().blocking()).isEmpty();
    assertThat(t.flags().openProposals()).isZero();
    assertThat(f.tasks.detail("shop", id).blocking()).isEmpty();
    assertThat(f.tasks.questions("shop", id)).isEmpty();
    assertThat(f.views.overview().get(0).pending()).noneMatch(x -> x.id().equals(id));
    AgentService.Activity a = f.agents.activity("shop");
    assertThat(a.questions()).doesNotContainKey(id);
    assertThat(a.failed()).doesNotContain(id);
    assertThat(a.running()).doesNotContain(id);
    assertThat(f.proposals.list("shop", id)).noneMatch(Proposal::open);
    assertThat(f.tasks.queue("shop")).noneMatch(x -> x.id().equals(id));
    assertThat(f.sync.list("shop", id)).noneMatch(e -> e.status().equals("PENDING") || e.status().equals("RUNNING"));
    assertThat(f.agents.waitingQuota("shop", id)).isFalse();
    assertThat(f.views.get("shop", id).pmoItems()).isEmpty();
    assertThat(f.views.violations("shop")).isEmpty();
  }

  void keepsOldText(String id) {
    assertThat(summary(id)).contains("- hoàn đủ tiền", "### Câu hỏi chờ PMO", "Hoàn tiền có tính phí\n   không?",
        "Giới hạn số lần hoàn?", "- phân tích").doesNotContain("Câu hỏi đã đóng");
    assertThat(f.tasks.allQuestions("shop", id)).isNotEmpty().noneMatch(com.devmap.ticket.Question::open);
  }

  @Test
  @DisplayName("SYNC-01 finish with open questions: done, no channel shows them, the text stays in the document")
  void finishClosesQuestions() throws Exception {
    String id = asking("S-01");
    f.agents.finish("shop", id, "đã push tay");
    assertThat(f.status(id)).isEqualTo(TaskStatus.DONE);
    nothingWaits(id);
    keepsOldText(id);
    assertThat(f.history(id)).contains("đóng 2 câu hỏi", "không cần trả lời");
  }

  @Test
  @DisplayName("SYNC-02 cancel with open questions: same as SYNC-01")
  void cancelClosesQuestions() throws Exception {
    String id = asking("S-02");
    f.agents.cancel("shop", id, "khách bỏ yêu cầu");
    assertThat(f.status(id)).isEqualTo(TaskStatus.CANCELLED);
    nothingWaits(id);
    keepsOldText(id);
    assertThat(f.history(id)).contains("đóng 2 câu hỏi", "ticket bị huỷ");
  }

  @Test
  @DisplayName("SYNC-03 finish while Dev runs: the session stops, nothing shows as working, late results are refused")
  void finishStopsTheRunningSession() throws Exception {
    String id = f.implementing("S-03");
    f.config(f.projects.get("shop").config().room().withSafeStopSeconds(1));
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch cancelled = new CountDownLatch(1);
    java.util.concurrent.atomic.AtomicReference<String> late = new java.util.concurrent.atomic.AtomicReference<>();
    AgentService threaded = f.threaded(new AgentProvider() {
      @Override
      public Result run(Call call, java.util.function.Consumer<Event> sink) {
        if (started.getCount() == 0) {
          return new Result(true, "rà xong", Usage.ZERO); // the review after the finish
        }
        started.countDown();
        try {
          cancelled.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        McpServer mcp = new McpServer(f.agents, f.tools);
        late.set(String.valueOf(mcp.handle(call.sessionToken(), RoomFlowTest.JSON.valueToTree(Map.of("jsonrpc", "2.0", "id", 7,
            "method", "tools/call", "params", Map.of("name", "write_ticket_doc", "arguments",
                Map.of("name", "summary.md", "content", "### Câu hỏi chờ PMO\n\n1. Đến muộn?\n")))))));
        return new Result(true, "Xong\n\n### Câu hỏi chờ PMO\n\n1. Trả lời muộn?", Usage.ZERO);
      }

      @Override
      public void cancel(String token) {
        cancelled.countDown();
      }
    });
    f.agents = threaded; // the listener of the harness and the MCP handler use the threaded service
    threaded.answer("shop", id, "dev", "Làm tiếp", false, true);
    assertThat(started.await(20, TimeUnit.SECONDS)).isTrue();

    threaded.finish("shop", id, "không cần làm tiếp");

    assertThat(f.status(id)).isEqualTo(TaskStatus.DONE);
    for (int i = 0; i < 200 && threaded.busy("shop", id); i++) {
      Thread.sleep(50);
    }
    assertThat(late.get()).contains("DevMap yêu cầu dừng phiên");
    assertThat(f.tasks.allQuestions("shop", id)).isEmpty();
    nothingWaits(id);
  }

  @Test
  @DisplayName("SYNC-04 finish with needs_pmo and agent_error up: flags cleared, nothing reminds the PMO")
  void finishClearsFlags() throws Exception {
    String id = f.implementing("S-04");
    f.tasks.flags("shop", id, x -> x.withNeedsPmo("Dev tự sửa thất bại 4 lần"), Actor.DEVMAP, null);
    f.tasks.block("shop", id, "agent_error", "Dev lỗi sau 2 lần tự thử lại");
    f.agents.finish("shop", id, "đã push tay");
    nothingWaits(id);
    assertThat(f.history(id)).contains("needs_pmo", "agent_error");

    f.tasks.block("shop", id, "agent_error", "đến muộn"); // a late report must not bring it back
    nothingWaits(id);
  }

  @Test
  @DisplayName("SYNC-05 finish with a proposal waiting for the PMO: closed, can not be agreed any more")
  void finishClosesProposals() {
    String id = f.implementing("S-05");
    Proposal p = f.proposals.create("shop", id, new ProposalService.Input("SA", "SCOPE_CHANGE", "Thêm hoàn một phần", null,
        "hoàn theo dòng", "SCOPE", List.of(), null));
    f.proposals.resolve("shop", id, p.id(), "NEEDS_PMO", "SCOPE", null, null, null, Actor.DEVMAP);
    f.agents.finish("shop", id, "đủ dùng");
    nothingWaits(id);
    assertThat(f.proposals.get("shop", id, p.id()).note()).contains("không cần trả lời");
    assertThatThrownBy(() -> f.room.decide("shop", id, p.id(), "APPLIED", null)).hasMessageContaining("đã đóng");
    assertThat(f.proposals.get("shop", id, p.id()).status()).isEqualTo("CLOSED");
  }

  @Test
  @DisplayName("SYNC-06 a retry or a quota wait is scheduled, then finish: no session starts by itself")
  void scheduledRunsDieWithTheTicket() throws Exception {
    String retry = f.implementing("S-06A");
    f.config(f.projects.get("shop").config().room().withSelfFix(3, List.of(1)));
    f.fake.failures = 1;
    f.agents.answer("shop", retry, "dev", "Làm tiếp", false, true);
    assertThat(f.history(retry)).contains("tự thử lại lần 1/1");
    f.agents.finish("shop", retry, "xong tay");
    int calls = f.fake.calls.size();
    Thread.sleep(2500);
    assertThat(f.fake.calls).hasSize(calls);
    nothingWaits(retry);

    String quota = f.implementing("S-06B");
    f.fake.failures = 1;
    f.fake.failure = "Claude AI usage limit reached|9999999999";
    f.agents.answer("shop", quota, "dev", "Làm tiếp", false, true);
    assertThat(f.agents.waitingQuota("shop", quota)).isTrue();
    f.agents.finish("shop", quota, "xong tay");
    nothingWaits(quota);
  }

  @Test
  @DisplayName("SYNC-07 the review after the finish finds a problem: still done, only \"Gợi ý sau khi xong\", no question")
  void reviewOnlySuggests() {
    String id = f.implementing("S-07");
    f.fake.scripts.add(c -> {
      assertThat(f.status(id)).isEqualTo(TaskStatus.DONE);
      assertThat(f.tool(c, "get_spec", Map.of())).doesNotStartWith("ERR");
      assertThat(f.tool(c, "ask_pmo", Map.of("questions", List.of("Có cần sửa số âm không?")))).startsWith("ERR").contains("chỉ đọc");
      assertThat(f.tool(c, "write_ticket_doc", Map.of("name", "summary.md", "content", "x"))).startsWith("ERR").contains("chỉ đọc");
      assertThat(f.tool(c, "set_status", Map.of("to", "implement"))).startsWith("ERR");
      return "- RefundService nhận cả số âm\n\n### Câu hỏi chờ PMO\n\n1. Có sửa không?";
    });
    f.agents.finish("shop", id, "đã push tay");
    assertThat(f.status(id)).isEqualTo(TaskStatus.DONE);
    assertThat(summary(id)).contains("## Gợi ý sau khi xong", "RefundService nhận cả số âm");
    nothingWaits(id);
  }

  @Test
  @DisplayName("SYNC-17 an open ticket with a real question still shows it everywhere")
  void openTicketKeepsItsQuestions() {
    String id = asking("S-17");
    assertThat(f.tasks.questions("shop", id)).extracting(com.devmap.ticket.Question::text)
        .containsExactly("Hoàn tiền có tính phí không?", "Giới hạn số lần hoàn?");
    assertThat(summary(id)).contains("### Câu hỏi chờ PMO");
    assertThat(f.views.overview().get(0).pending()).anyMatch(x -> x.id().equals(id));
    assertThat(f.views.get("shop", id).pmoItems()).extracting(i -> i.kind()).containsExactly("question", "question");
  }

  @Test
  @DisplayName("SYNC-47 bug after done: analysis, the closed questions do not come back")
  void reopenDoesNotReviveQuestions() {
    String id = asking("S-47");
    f.agents.finish("shop", id, "đã push tay");
    f.sync.reportAfterDeploy("shop", id, "bug", "Hoàn tiền hai lần khi bấm nhanh");
    assertThat(f.status(id)).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(f.tasks.questions("shop", id)).isEmpty();
    assertThat(f.agents.activity("shop").questions()).doesNotContainKey(id);
    assertThat(f.flags(id).blocking()).isEmpty();
  }

  @Test
  @DisplayName("SYNC-47 a ticket closed by an older DevMap (question still in summary.md): hidden while done, closed on reopen")
  void oldClosedTicketIsCleanedOnReopen() throws Exception {
    String id = asking("S-47B");
    f.put(id, "done"); // closed before this version: nothing was tidied, and there was no questions.json
    java.nio.file.Files.delete(f.tasks.folder("shop", id).resolve("questions.json"));
    assertThat(f.tasks.questions("shop", id)).isEmpty();
    f.sync.reportAfterDeploy("shop", id, "logic", "Thêm hoàn một phần");
    assertThat(f.tasks.questions("shop", id)).isEmpty();
    keepsOldText(id);
  }

  @Test
  @DisplayName("SYNC-49 manual move implement → done tidies up like the finish")
  void forcedDoneTidiesUp() {
    String id = asking("S-49");
    f.tasks.flags("shop", id, x -> x.withNeedsPmo("Câu hỏi chờ PMO: phí"), Actor.DEVMAP, null);
    f.agents.forceStatus("shop", id, "done", "đã push tay");
    assertThat(f.status(id)).isEqualTo(TaskStatus.DONE);
    nothingWaits(id);
    keepsOldText(id);
    assertThat(f.fake.calls).isEmpty(); // D-72: a manual move starts no agent
  }

  @Test
  @DisplayName("SYNC-08 finish with 3 uncommitted files: the check names them, they stay as they are, the project shows a warning")
  void finishKeepsUncommittedFiles() throws Exception {
    String id = f.implementing("S-08");
    f.devWrote(id, Map.of(RoomFlowTest.CODE + "A.java", "class A {\n}\n", RoomFlowTest.CODE + "B.java", "class B {\n}\n", "NOTE.md", "x\n"),
        false);
    Path repo = f.repos.resolve("order-service");
    String head = f.git.head(repo);
    AgentService.CloseCheck check = f.agents.closeCheck("shop", id);
    assertThat(check.uncommitted()).singleElement().satisfies(l -> {
      assertThat(l.repo()).isEqualTo("order-service");
      assertThat(l.files()).isEqualTo(3);
    });
    assertThat(check.gate()).isEqualTo("not_run");
    assertThat(check.pushed()).isFalse();
    assertThat(f.dev.leftCode("shop")).isEmpty(); // still the ticket's own work

    f.agents.finish("shop", id, "đủ dùng");

    assertThat(f.git.head(repo)).isEqualTo(head); // nothing committed
    assertThat(f.git.uncommitted(repo)).hasSize(3);
    assertThat(f.dev.leftCode("shop")).singleElement().satisfies(l -> {
      assertThat(l.tickets()).containsExactly(id);
      assertThat(l.files()).isEqualTo(3);
    });
    String next = f.implementing("S-08B"); // another ticket takes the repo: set aside, still not lost, still reported
    assertThat(f.git.uncommitted(repo)).isEmpty();
    assertThat(f.dev.leftCode("shop")).singleElement().satisfies(l -> assertThat(l.tickets()).containsExactly(id));
    f.agents.cancel("shop", next, null);
    assertThat(f.dev.leftCode("shop")).hasSize(1); // that one left nothing
  }

  @Test
  @DisplayName("SYNC-35 a skipped gate reads unchecked, never pass, also after done and a reopen")
  void skippedGateStaysUnchecked() {
    String id = f.implementing("S-35");
    assertThatThrownBy(() -> f.dev.waiveGate("shop", id, null, "vội", Actor.PMO)).hasMessageContaining("Chọn lý do");
    f.dev.waiveGate("shop", id, "env", "máy không có JDK", Actor.PMO);
    assertThat(f.dev.view("shop", id).repos()).allSatisfy(r -> assertThat(r.gate()).isEqualTo("unchecked"));
    f.agents.finish("shop", id, "đã push tay");
    assertThat(f.dev.view("shop", id).repos()).allSatisfy(r -> assertThat(r.gate()).isEqualTo("unchecked"));
    assertThat(f.tasks.detail("shop", id).task().checks()).containsEntry(Task.GATE_UNCHECKED, "thiếu môi trường: máy không có JDK");
    f.sync.reportAfterDeploy("shop", id, "bug", "Hoàn tiền sai số lẻ");
    assertThat(f.dev.view("shop", id).repos()).allSatisfy(r -> assertThat(r.gate()).isEqualTo("unchecked"));

    f.tasks.forceStatus("shop", id, "implement", "sửa", Actor.PMO);
    assertThat(f.dev.gate("shop", id, Actor.DEV)).allMatch(com.devmap.rule.QualityGate.Result::passed);
    assertThat(f.dev.view("shop", id).repos()).allSatisfy(r -> assertThat(r.gate()).isEqualTo("pass")); // a real pass clears it
  }
}
