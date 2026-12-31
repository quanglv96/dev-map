package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.config.RoomConfig;
import com.devmap.ticket.DevState;
import com.devmap.ticket.Level;
import com.devmap.ticket.RiskLevel;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** BRD phase 5: the levels of a ticket (BR-36 → BR-41), each from start to end, on the harness of {@link RoomFlowTest}. */
class LevelFlowTest {

  @TempDir
  Path tmp;

  private final RoomFlowTest f = new RoomFlowTest();

  @BeforeEach
  void setUp() throws Exception {
    f.tmp = tmp;
    f.setUp();
    Path origin = tmp.resolve("origin.git");
    f.git.run(tmp, "init", "--bare", "-q", origin.toString());
    f.git.run(f.repos.resolve("order-service"), "remote", "add", "origin", origin.toString());
    f.git.run(f.repos.resolve("order-service"), "push", "-q", "origin", "--all");
  }

  private String assist(String code, Level level, String request) {
    return f.tasks.create("shop", "FEAT", code, "", request, false, DevState.Options.NONE, level).task().id();
  }

  /** A code ticket at the level the PMO or SA gave it, approved where its level asks for it, Dev started. */
  private String coding(String code, RiskLevel level) {
    String id = f.tasks.create("shop", "MAINT", code, "Đổi nhãn", "Đổi nhãn ở order-service", false, AgentServiceTest.MANUAL).task().id();
    f.tasks.setRepos("shop", id, List.of("order-service"), Actor.PMO);
    f.tasks.transition("shop", id, "analysis", Actor.SA);
    f.tasks.writeDoc("shop", id, "brief.md", RoomFlowTest.brief("Nhãn", "Nhãn rỗng | Hiện gạch ngang | Màn hình trống"), Actor.SA);
    f.tasks.writeDoc("shop", id, "plan.md", "# Plan\n\n- T-1: thêm Label.java ở order-service\n", Actor.SA);
    f.tasks.setRisk("shop", id, level.name(), "theo test", Actor.SA);
    if (f.tasks.transition("shop", id, "wait_approval", Actor.SA).status() == TaskStatus.WAIT_APPROVAL) {
      f.tasks.transition("shop", id, "ready", Actor.PMO);
    }
    return id;
  }

  /** The next Dev session writes these files, runs the gate and hands over. */
  private void devWrites(String file, String text) {
    f.fake.scripts.add(c -> {
      assertThat(f.tool(c, "write_file", Map.of("repo", "order-service", "path", file, "content", text))).doesNotStartWith("ERR");
      assertThat(f.tool(c, "run_quality_gate", Map.of())).doesNotStartWith("ERR");
      return f.tool(c, "set_status", Map.of("to", "verify"));
    });
  }

  private static final String LABEL = RoomFlowTest.CODE + "Label.java";
  private static final String LABEL_CODE = "package com.shop.order.service;\n\nclass Label {\n}\n";

  private void saVerifies(String id, String more) {
    f.fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("SA");
      if (!more.isEmpty()) {
        assertThat(f.tool(c, "run_mutation", Map.of())).contains("đạt ngưỡng");
      }
      String ev = f.gateEvidence(id);
      f.tool(c, "write_ticket_doc", Map.of("name", "verify.md", "content", "# Kiểm chứng\n\n## AC → test → kết quả {#ac-test}\n\n"
          + "| AC | test | kết quả | dòng code | bằng chứng |\n|---|---|---|---|---|\n| AC-1 | LabelTest | đạt | Label.java:3 | " + ev
          + " |\n\n## Thay đổi ngoài AC\n\nKhông có\n\n## Chỗ gọi bị ảnh hưởng\n\nLabel: không có\n\n" + more));
      return f.tool(c, "set_status", Map.of("to", "wait_confirm"));
    });
  }

  private Task task(String id) {
    return f.tasks.detail("shop", id).task();
  }

  @Test
  @DisplayName("BR-41 Hỏi: answered in one session, closed by itself without the PMO, no branch, no code workflow, still answers later")
  void aQuestionClosesItself() throws Exception {
    String id = assist("L-ASK", Level.ASK, "Hoàn tiền chạy thế nào");
    f.fake.scripts.add(c -> {
      assertThat(c.systemPrompt()).contains("không làm code").doesNotContain("quality gate DevMap runs", "brief.md`: trang duy nhất");
      assertThat(f.tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", "x"))).startsWith("ERR").contains("BR-41");
      assertThat(f.tool(c, "set_status", Map.of("to", "wait_approval"))).startsWith("ERR");
      return "Hoàn tiền gọi sang payment-service.";
    });
    f.agents.analyzeNew("shop", id);
    assertThat(task(id).status()).isEqualTo(TaskStatus.DONE);
    assertThat(f.fake.calls).hasSize(1);
    assertThat(f.dev.view("shop", id).repos()).isEmpty();
    assertThat(f.history(id)).contains("analysis → done · BR-41 đã trả lời");

    f.fake.scripts.add(c -> {
      assertThat(f.tool(c, "write_output", Map.of("name", "x.md", "content", "# x"))).startsWith("ERR");
      return "Trong OrderService.";
    });
    f.room.send("shop", id, "nằm ở file nào", "", null);
    assertThat(task(id).status()).isEqualTo(TaskStatus.DONE); // BRD Q3: answered without opening the ticket again
    assertThat(task(id).reopened()).isZero();
    assertThat(f.fake.calls).hasSize(2);
    assertThat(f.views.violations("shop")).isEmpty();
  }

  private void writes(String text) {
    f.fake.scripts.add(c -> {
      assertThat(f.tool(c, "write_output", Map.of("name", "huong-dan.md", "content", text))).contains("Đã ghi output/huong-dan.md");
      return "Đã viết huong-dan.md";
    });
  }

  @Test
  @DisplayName("BR-41 BR-42 Tài liệu: written to output/, one approval, a refusal makes a new version and keeps the old one")
  void aDocumentNeedsOneApproval() throws Exception {
    String id = assist("L-DOC", Level.DOC, "Viết hướng dẫn hoàn tiền");
    writes("# Hướng dẫn\n\nBản một.");
    f.agents.analyzeNew("shop", id);
    assertThat(task(id).status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
    var v = f.views.get("shop", id);
    assertThat(v.pmoItems()).singleElement().satisfies(i -> assertThat(i.title()).isEqualTo("Chờ bạn đọc và duyệt tài liệu"));
    assertThat(v.allowedActions()).contains("accept", "reject").doesNotContain("push", "verbose");
    assertThat(v.level()).isEqualTo(Level.DOC);
    assertThat(v.docs()).containsEntry("output/huong-dan.md", 1);
    assertThatThrownBy(() -> f.tasks.transition("shop", id, "done", Actor.SA)).hasMessageContaining("Chỉ PMO");

    f.fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("Thiếu phần phí", "Bản một.");
      f.tool(c, "write_output", Map.of("name", "huong-dan.md", "content", "# Hướng dẫn\n\nBản hai, có phí."));
      return "Đã thêm phần phí";
    });
    f.agents.reject("shop", id, "Thiếu phần phí");
    assertThat(task(id).status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
    assertThat(task(id).checks()).doesNotContainKey("lesson_needed");
    assertThat(f.outputs.read("shop", id, "huong-dan.md", 1).content()).contains("Bản một.");
    assertThat(f.outputs.read("shop", id, "huong-dan.md", 0).content()).contains("Bản hai");

    f.agents.transition("shop", id, "done");
    assertThat(task(id).status()).isEqualTo(TaskStatus.DONE);
    assertThat(f.dev.view("shop", id).repos()).isEmpty();
    assertThat(f.fake.calls).hasSize(2);
    assertThat(f.views.violations("shop")).isEmpty();
  }

  @Test
  @DisplayName("BR-41 Quét: a session that wrote nothing leaves the ticket for the PMO, the next one finishes it")
  void aScanGoesOnWhereItStopped() {
    String id = assist("L-SCAN", Level.SCAN, "Quét dự án");
    f.fake.scripts.add(c -> "Chưa ghi gì");
    f.agents.analyzeNew("shop", id);
    assertThat(task(id).status()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(f.views.get("shop", id).pmoItems()).extracting(i -> i.kind()).containsExactly("stalled");
    writes("# Quét\n\nXong.");
    f.agents.continueWork("shop", id);
    assertThat(task(id).status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
    f.agents.transition("shop", id, "done");
    assertThat(task(id).status()).isEqualTo(TaskStatus.DONE);
  }

  @Test
  @DisplayName("Sửa nhỏ: no solution gate, no SA verification, DevMap checks the code itself, one approval")
  void aSmallChangeIsApprovedOnce() throws Exception {
    String id = coding("L-SMALL", RiskLevel.LIGHT);
    assertThat(task(id).status()).isEqualTo(TaskStatus.READY);
    devWrites(LABEL, LABEL_CODE);
    f.agents.implement("shop", id);
    assertThat(task(id).status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
    assertThat(f.fake.calls).hasSize(1);
    assertThat(f.tasks.readDoc("shop", id, "verify.md").content()).contains("DevMap kiểm tự động", "| AC-1 |");
    assertThat(f.history(id)).contains("Sửa nhỏ: DevMap kiểm tự động đạt");
    assertThat(f.dev.gatePassed("shop", id)).isTrue(); // BR-37
    f.dev.confirmPush("shop", id, Actor.PMO);
    assertThat(task(id).status()).isEqualTo(TaskStatus.DONE);
  }

  @Test
  @DisplayName("Sửa nhỏ: a file no document names is not DevMap's to judge, SA verifies")
  void aSurpriseInASmallChangeGoesToSa() {
    String id = coding("L-ODD", RiskLevel.LIGHT);
    devWrites(RoomFlowTest.CODE + "Surprise.java", LABEL_CODE.replace("Label", "Surprise"));
    f.fake.scripts.add(c -> "SA xem");
    f.agents.implement("shop", id);
    assertThat(task(id).status()).isEqualTo(TaskStatus.VERIFY);
    assertThat(f.agents.chat("shop", id).messages()).last().satisfies(m -> assertThat(m.mode()).isEqualTo("verify"));
  }

  @Test
  @DisplayName("BR-39: a small change whose gate was waived always gets the SA verification session")
  void waivedGateNeedsSa() {
    String id = coding("L-39", RiskLevel.LIGHT);
    f.fake.scripts.add(c -> {
      f.tool(c, "write_file", Map.of("repo", "order-service", "path", LABEL, "content", LABEL_CODE));
      return "Gate không chạy được";
    });
    f.agents.implement("shop", id);
    f.dev.waiveGate("shop", id, "other", "máy này không có Docker", Actor.PMO);
    f.fake.scripts.add(c -> "SA đang kiểm chứng");
    f.agents.continueWork("shop", id);
    assertThat(f.agents.chat("shop", id).messages()).last().satisfies(m -> assertThat(m.mode()).isEqualTo("verify"));
    assertThat(task(id).status()).isEqualTo(TaskStatus.VERIFY);
    assertThat(f.views.get("shop", id).gateResult()).isEqualTo("unchecked");
  }

  @Test
  @DisplayName("SELF-00: after the PMO skipped the gate SA can finish the verification, Sửa rủi ro too (looped back to Dev on 30/12/2026)")
  void waivedGateGoesOnToThePmo() {
    String id = coding("L-40", RiskLevel.DEEP);
    f.fake.scripts.add(c -> {
      f.tool(c, "write_file", Map.of("repo", "order-service", "path", LABEL, "content", LABEL_CODE));
      return "Gate không chạy được"; // no gate at all: no evidence of it to link
    });
    f.agents.implement("shop", id);
    f.dev.waiveGate("shop", id, "env", "máy không có JDK", Actor.PMO);
    f.fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("PMO đã cho đi tiếp khi chưa có kết quả gate", "máy không có JDK");
      String proof = f.tasks.detail("shop", id).docs().stream().filter(d -> d.endsWith("-gate-waived.md")).findFirst().orElseThrow();
      f.tool(c, "write_ticket_doc", Map.of("name", "verify.md", "content", "# Verify\n\n- AC-1: Chưa kiểm " + proof
          + "\n- AC-2: Chưa kiểm " + proof + "\n\n## Thay đổi ngoài AC\nkhông có\n\n## Chỗ gọi đã kiểm\nkhông có\n\n"
          + "## Kịch bản xuyên service\nkhông có service khác\n"));
      assertThat(f.tool(c, "set_status", Map.of("to", "wait_confirm"))).contains("wait_confirm");
      return "ok";
    });
    f.agents.continueWork("shop", id);
    assertThat(task(id).status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
  }

  @Test
  @DisplayName("Sửa thường: approved twice, SA verifies")
  void aUsualChangeIsApprovedTwice() {
    String id = coding("L-STD", RiskLevel.STANDARD);
    assertThat(task(id).approvalRound()).isEqualTo(1);
    devWrites(LABEL, LABEL_CODE);
    saVerifies(id, "");
    f.agents.implement("shop", id);
    assertThat(task(id).status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
    assertThat(f.fake.calls).hasSize(2);
    f.dev.confirmPush("shop", id, Actor.PMO);
    assertThat(task(id).status()).isEqualTo(TaskStatus.DONE);
  }

  @Test
  @DisplayName("Sửa rủi ro: approved twice, SA verifies with mutation testing")
  void aRiskyChangeRunsMutation() {
    f.config(RoomConfig.DEFAULT.withDeep("echo Mutation score: 85", 60, ""));
    String id = coding("L-DEEP", RiskLevel.DEEP);
    devWrites(LABEL, LABEL_CODE);
    saVerifies(id, "## Kịch bản xuyên service\n\nkhông có service khác\n");
    f.agents.implement("shop", id);
    assertThat(task(id).status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
    assertThat(task(id).checks().get("mutation")).startsWith("85");
    f.dev.confirmPush("shop", id, Actor.PMO);
    assertThat(task(id).status()).isEqualTo(TaskStatus.DONE);
  }

  @Test
  @DisplayName("BR-38: the real diff raises the level, stops and tells the PMO; words in a document do not; it is never lowered by itself")
  void theDiffRaisesTheLevel() throws Exception {
    String id = coding("L-38", RiskLevel.LIGHT);
    f.tasks.writeDoc("shop", id, "summary.md", "ALTER TABLE orders, migration, openapi.yaml", Actor.SA);
    assertThat(f.tasks.floor("shop", id).level()).isEqualTo(RiskLevel.LIGHT);
    devWrites("src/main/java/com/shop/order/Note.java",
        "package com.shop.order;\n\nimport jakarta.persistence.Entity;\n\n@Entity\nclass Note {\n}\n");
    f.agents.implement("shop", id);

    Task t = task(id);
    assertThat(t.status()).isEqualTo(TaskStatus.WAIT_APPROVAL);
    assertThat(t.riskLevel()).isEqualTo(RiskLevel.DEEP);
    assertThat(f.fake.calls).hasSize(1); // stopped: no verification
    assertThat(f.views.get("shop", id).pmoItems()).singleElement().satisfies(i -> {
      assertThat(i.title()).contains("Mức xử lý đã được nâng");
      assertThat(i.detail()).contains("schema", "Note.java");
    });
    assertThat(f.history(id)).contains("BR-38 nâng mức theo diff · Sửa nhỏ → Sửa rủi ro");

    f.sync.transition("shop", id, "implement"); // the PMO agrees; a level taken down again by the PMO is not raised a second time
    f.agents.setLevel("shop", id, "LIGHT");
    f.dev.gate("shop", id, Actor.DEV);
    assertThat(f.tasks.transition("shop", id, "verify", Actor.DEV).status()).isEqualTo(TaskStatus.VERIFY);
    assertThat(task(id).riskLevel()).isEqualTo(RiskLevel.LIGHT);
  }

  @Test
  @DisplayName("BR-36: SA proposes with a reason, the PMO changes it with one call and an agent does not change it back")
  void theLevelIsProposedAndChanged() throws Exception {
    String id = f.tasks.create("shop", "FEAT", "L-36", "", "Đơn huỷ có hoàn tiền không").task().id();
    f.fake.scripts.add(c -> {
      assertThat(f.tool(c, "set_risk", Map.of("level", "ASK", "reason", ""))).startsWith("ERR").contains("lý do");
      assertThat(f.tool(c, "set_risk", Map.of("level", "ASK", "reason", "chỉ cần câu trả lời"))).contains("Hỏi");
      return "Có, hoàn đủ.";
    });
    f.agents.analyzeNew("shop", id);
    assertThat(task(id).status()).isEqualTo(TaskStatus.DONE);
    assertThat(task(id).checks()).containsEntry("level_reason", "chỉ cần câu trả lời").containsEntry("flow", "assist");

    String code = coding("L-36B", RiskLevel.STANDARD);
    f.dev.start("shop", code, Actor.DEV);
    assertThatThrownBy(() -> f.agents.setLevel("shop", code, "DOC")).hasMessageContaining("Ticket đã vào bước code");

    String doc = assist("L-36C", Level.DOC, "Viết tài liệu hoàn tiền");
    writes("# Bản nháp\n\nx");
    f.agents.analyzeNew("shop", doc);
    f.fake.scripts.add(c -> {
      assertThat(c.systemPrompt()).contains("brief.md"); // the code workflow again
      assertThat(f.tool(c, "set_risk", Map.of("level", "ASK", "reason", "thôi"))).doesNotContain("Hỏi");
      return "Phân tích";
    });
    f.agents.setLevel("shop", doc, "STANDARD");
    assertThat(task(doc).assist()).isFalse();
    assertThat(task(doc).status()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(f.history(doc)).contains("Đổi mức Tài liệu → Sửa thường", "Giữ mức Sửa thường PMO đã chọn");
    assertThat(f.outputs.list("shop", doc)).hasSize(1); // nothing lost
  }

  @Test
  @DisplayName("BR-40: a question only gets an answer: no document, no status, no code, whatever the ticket is doing")
  void aQuestionChangesNothing() throws Exception {
    String id = f.implementing("L-40Q");
    String plan = Files.readString(f.tasks.folder("shop", id).resolve("plan.md"));
    f.fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("PMO chỉ hỏi");
      assertThat(f.tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", "khác"))).startsWith("ERR").contains("BR-40");
      assertThat(f.tool(c, "set_status", Map.of("to", "verify"))).startsWith("ERR");
      return "Vì đơn chưa trả thì không có gì để hoàn.";
    });
    f.room.send("shop", id, "Vì sao đơn chưa trả thì không hoàn?", "", null);
    assertThat(f.fake.calls).hasSize(1);
    assertThat(task(id).status()).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(Files.readString(f.tasks.folder("shop", id).resolve("plan.md"))).isEqualTo(plan);
    assertThat(f.proposals.list("shop", id)).isEmpty();
  }

  @Test
  @DisplayName("BR-40: a small remark goes to Dev, a change of scope to SA and gate 1, an unclear one is asked with buttons")
  void remarksAndScopeGoDifferentWays() throws Exception {
    String id = f.implementing("L-40T");
    f.fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("· DEV ·", "góp ý nhỏ", "chính tả");
      return "Đã sửa";
    });
    f.room.send("shop", id, "sửa chính tả dòng thông báo", "", null);
    assertThat(f.fake.calls).hasSize(1);
    assertThat(task(id).status()).isEqualTo(TaskStatus.IMPLEMENT);

    var sent = f.room.send("shop", id, "xem giúp cái này với", "", null);
    assertThat(sent.ask()).isEqualTo("intent");
    assertThat(sent.options()).containsExactly("question", "tweak", "scope");
    assertThat(f.fake.calls).hasSize(1);

    f.fake.scripts.add(c -> "SA phân tích lại");
    f.room.send("shop", id, "hoàn cả phí ship", "scope", null);
    assertThat(task(id).status()).isIn(TaskStatus.ANALYSIS, TaskStatus.WAIT_APPROVAL);
    assertThat(task(id).flags().midChange()).isTrue(); // gate 1 again
    assertThat(f.history(id)).contains("PMO đổi phạm vi hoặc AC: hoàn cả phí ship");
  }

  @Test
  @DisplayName("BR-40: while the result waits, a small remark sends it to Dev; the PMO is asked when it is not clear")
  void remarkOnAResult() {
    String id = coding("L-40R", RiskLevel.LIGHT);
    devWrites(LABEL, LABEL_CODE);
    f.agents.implement("shop", id);
    assertThat(task(id).status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
    assertThat(f.room.send("shop", id, "chưa ổn lắm", "", null).ask()).isEqualTo("intent");
    assertThat(task(id).status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
    f.fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("đổi màu nhãn");
      return "Dev làm";
    });
    f.room.send("shop", id, "đổi màu nhãn cho rõ", "", null);
    assertThat(task(id).status()).isEqualTo(TaskStatus.IMPLEMENT);
  }
}
