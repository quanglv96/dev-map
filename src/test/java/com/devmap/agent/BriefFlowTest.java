package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.devmap.ticket.Brief;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** BRD phase 3: brief.md through the whole flow (BR-21 → BR-25), on the harness of {@link RoomFlowTest}. */
class BriefFlowTest {

  private static final String CASES = RoomFlowTest.brief("Hoàn tiền", "Bấm hai lần | Chỉ hoàn một lần | Hoàn đôi",
      "Đơn chưa trả | Không hoàn | Mất tiền");

  @TempDir
  Path tmp;

  private final RoomFlowTest f = new RoomFlowTest();

  @BeforeEach
  void setUp() throws Exception {
    f.tmp = tmp;
    f.setUp();
  }

  private String created(String code) {
    String id = f.tasks.create("shop", "FEAT", code, "Hoàn tiền", "Hoàn tiền khi huỷ đơn", false, AgentServiceTest.MANUAL).task().id();
    f.tasks.setRepos("shop", id, List.of("order-service"), Actor.PMO);
    return id;
  }

  private String brief(String id) {
    return f.tasks.readDoc("shop", id, Brief.DOC).content();
  }

  private List<String> results(String id) {
    return Brief.cases(brief(id)).stream().map(Brief.Case::test).toList();
  }

  private Task task(String id) {
    return f.tasks.detail("shop", id).task();
  }

  /** SA's analysis with brief.md, approved by the PMO, Dev's branch checked out. */
  private String implementing(String code) {
    String id = created(code);
    f.tasks.transition("shop", id, "analysis", Actor.SA);
    f.tasks.writeDoc("shop", id, Brief.DOC, CASES, Actor.SA);
    f.tasks.writeDoc("shop", id, "plan.md", RoomFlowTest.PLAN, Actor.SA);
    f.tasks.transition("shop", id, "wait_approval", Actor.SA);
    f.tasks.transition("shop", id, "ready", Actor.PMO);
    f.dev.start("shop", id, Actor.DEV);
    return id;
  }

  @Test
  @DisplayName("BR-21 BR-24 a new ticket is analysed in brief.md; an incomplete one does not reach the PMO")
  void newTicketsUseTheBrief() {
    String id = created("B-21");
    f.fake.scripts.add(c -> {
      assertThat(c.systemPrompt()).contains("write_ticket_doc brief.md");
      assertThat(f.tool(c, "write_ticket_doc", Map.of("name", "analysis.md", "content", "x"))).startsWith("ERR").contains("brief.md");
      f.tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", RoomFlowTest.PLAN));
      f.tool(c, "write_ticket_doc", Map.of("name", "brief.md", "content", CASES.replace("Hoàn đôi", "")));
      assertThat(f.tool(c, "set_status", Map.of("to", "wait_approval"))).startsWith("ERR").contains("AC-1", "Nếu bỏ sót");
      f.tool(c, "write_ticket_doc", Map.of("name", "brief.md", "section", "ac", "content",
          CASES.substring(CASES.indexOf("| Mã |"), CASES.indexOf("## 4.")).replace("Mất tiền | Chờ", "Mất tiền | Đạt")));
      assertThat(f.tool(c, "set_status", Map.of("to", "wait_approval"))).contains("wait_approval");
      return "ok";
    });
    f.agents.ask("shop", id, "sa", "Phân tích", false);
    assertThat(f.status(id)).isEqualTo(TaskStatus.WAIT_APPROVAL);
    assertThat(results(id)).as("BR-23: an agent's result does not count").containsExactly("Chờ", "Chờ");
    assertThat(f.views.get("shop", id).docs()).containsKey("brief.md");
  }

  @Test
  @DisplayName("BR-23 the gate fills the Test column with its evidence, without a new version of what the PMO approved")
  void gateFillsTheColumn() throws Exception {
    String id = implementing("B-23");
    f.devWrote(id, Map.of(RoomFlowTest.CODE + "Refund.java", "package com.shop.order.service;\n\nclass Refund {\n}\n",
        "src/test/java/com/shop/order/service/RefundTest.java",
        "package com.shop.order.service;\n\nclass RefundTest {\n  // AC-1 hoàn một lần\n  void once() {\n  }\n}\n"), false);
    int before = f.tasks.readDoc("shop", id, Brief.DOC).versions();
    f.dev.gate("shop", id, Actor.DEV);
    assertThat(results(id).get(0)).startsWith("[Đạt](evidence/").endsWith("-gate.md)");
    assertThat(results(id).get(1)).startsWith("[Chưa kiểm](evidence/");
    assertThat(f.tasks.readDoc("shop", id, Brief.DOC).versions()).isEqualTo(before);
    assertThat(f.history(id)).contains("Điền cột Test của brief.md");
    f.fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("Chỉ hoàn một lần"); // the cases are in Dev's context
      return "ok";
    });
    f.agents.ask("shop", id, "dev", "Làm tiếp", false);
  }

  @Test
  @DisplayName("BR-23 SYNC-35 the gate is skipped: the cases read Chưa kiểm")
  void skippedGateIsNoResult() {
    String id = implementing("B-23B");
    f.dev.waiveGate("shop", id, "env", "", Actor.PMO);
    assertThat(results(id)).containsExactly("Chưa kiểm", "Chưa kiểm");
  }

  @Test
  @DisplayName("BR-24 a ticket with analysis.md goes on with it")
  void oldTicketsKeepTheirDocument() {
    String id = f.implementing("B-24");
    f.fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("định dạng cũ");
      assertThat(f.tool(c, "write_ticket_doc", Map.of("name", "brief.md", "content", CASES))).startsWith("ERR").contains("analysis.md");
      return "ok";
    });
    f.agents.ask("shop", id, "sa", "Còn gì không?", false);
    assertThat(f.fake.calls).hasSize(1);
    assertThat(f.tasks.requirement("shop", id)).isEqualTo("analysis.md");
    assertThat(task(id).checks()).containsEntry(Task.APPROVED_BRIEF, "1");
  }

  @Test
  @DisplayName("BR-25 the version the PMO approved is kept until the next approval, also over a reopen")
  void approvedVersionIsRemembered() {
    String id = implementing("B-25");
    assertThat(task(id).checks()).containsEntry(Task.APPROVED_BRIEF, "1");
    f.put(id, "done");
    f.tasks.reopen("shop", id, "logic", "Thêm hoàn một phần", Actor.PMO);
    f.tasks.writeDoc("shop", id, Brief.DOC, CASES.replace("Chỉ hoàn một lần", "Báo Đã hoàn"), Actor.SA);
    assertThat(f.tasks.readDoc("shop", id, Brief.DOC).versions()).isEqualTo(2);
    assertThat(task(id).checks()).containsEntry(Task.APPROVED_BRIEF, "1");
    assertThat(f.tasks.diff("shop", id, Brief.DOC, 1, 2)).contains("+| AC-1 | Bấm hai lần | Báo Đã hoàn").doesNotContain("-| AC-2");
    f.tasks.transition("shop", id, "wait_approval", Actor.SA);
    f.tasks.transition("shop", id, "implement", Actor.PMO);
    assertThat(task(id).checks()).containsEntry(Task.APPROVED_BRIEF, "2");
  }

  @Test
  @DisplayName("BR-16 FR-32 a dependency file waits on the card; one click approves it and Dev goes on")
  void sensitiveFilesAreOneItemOnTheCard() throws Exception {
    String id = implementing("B-16");
    Path pom = f.repos.resolve("order-service/pom.xml");
    f.devWrote(id, Map.of("pom.xml", java.nio.file.Files.readString(pom) + "<!-- refund -->\n"), false);
    assertThat(f.views.get("shop", id).pmoItems()).anySatisfy(i -> {
      assertThat(i.kind()).isEqualTo("scope");
      assertThat(i.detail()).isEqualTo("order-service/pom.xml");
    });
    f.fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("PMO đã duyệt order-service").contains("order-service/pom.xml");
      return "ok";
    });
    f.agents.approveScope("shop", id);
    assertThat(f.fake.calls).hasSize(1);
    assertThat(f.views.get("shop", id).pmoItems()).noneMatch(i -> i.kind().equals("scope"));
    assertThat(f.views.violations("shop")).isEmpty();
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> f.agents.approveScope("shop", id)).hasMessageContaining("Không còn file");
  }

  @Test
  @DisplayName("BR-17 BR-18 Phân tích on a new ticket opens SA, Chạy tiếp opens the agent of the current step")
  void buttonsOfTheCardOpenTheRightAgent() {
    String fresh = created("B-17");
    f.agents.analyzeNew("shop", fresh);
    String id = implementing("B-18");
    f.agents.continueWork("shop", id);
    assertThat(f.fake.calls).hasSize(2);
    assertThat(f.agents.chat("shop", fresh).messages()).anyMatch(m -> m.from().equals("SA"));
    assertThat(f.agents.chat("shop", id).messages()).anyMatch(m -> m.from().equals("DEV"));
  }
}
