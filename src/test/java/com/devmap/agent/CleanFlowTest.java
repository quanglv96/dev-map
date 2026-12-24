package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.devmap.agent.AgentProvider.Call;
import com.devmap.config.CleanCodeConfig;
import com.devmap.rule.QualityGate;
import com.devmap.rule.RuleRepository;
import com.devmap.rule.RuleService;
import com.devmap.rule.Rules;
import com.devmap.ticket.CleanReport;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The plain-code flow end to end with a scripted agent (AC-115, 116, 120, 123 → 126): same stack as AgentServiceTest, checks on. */
class CleanFlowTest {

  private static final String SERVICE = "src/main/java/com/shop/order/service/OrderService.java";
  private static final String HELPER = "  private BigDecimal roundAmount(BigDecimal amount, String locale) {\n"
      + "    if (amount == null) {\n      return null;\n    }\n    return amount.setScale(2, java.math.RoundingMode.HALF_UP);\n  }\n\n";
  private static final String SAVE = "    Order order = orders.save(new Order(customerId, amount));";

  @TempDir
  Path tmp;
  private final AgentServiceTest t = new AgentServiceTest();
  private String id;

  @BeforeEach
  void setUp() throws Exception {
    t.tmp = tmp;
    t.setUp();
    t.projects.update("shop", t.projects.get("shop").config().withCleanCode(CleanCodeConfig.DEFAULT));
    // the "test" of this repo: the order must still be saved
    RuleService rules = new RuleService(t.projects, new RuleRepository(), new QualityGate());
    Rules def = rules.projectDefault("shop");
    rules.saveDefault("shop", new Rules("maven", def.git(), new Rules.Quality(false, false, List.of(), true,
        "git grep -q orders.save -- " + SERVICE, false, "", 2), def.scope()));
    t.graphs.update("shop", true);
    id = t.ticket("NYX-9", "Làm tròn số tiền khi tạo đơn ở order-service");
    script(c -> {
      assertThat(tool(c, "find_similar", Map.of("name", "roundAmount", "signature", "BigDecimal roundAmount(BigDecimal amount)")))
          .contains("MoneyUtils.round");
      tool(c, "write_ticket_doc", Map.of("name", "analysis.md", "content", "# Làm tròn\n\n## Tiêu chí nghiệm thu {#ac}\n"
          + "- AC-1: Khi tạo đơn Thì số tiền được làm tròn 2 số lẻ\n\n## Ca kiểm thử\n| TC-1 | AC-1 | 0.005 | biên |\n"));
      tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", "## Việc theo repo {#t}\n"
          + "| Mã | Repo | File | Mô tả | AC | Phụ thuộc | Ước lượng | Dùng lại | Được tạo mới | Ước lượng diff |\n"
          + "|---|---|---|---|---|---|---|---|---|---|\n"
          + "| T-1 | order-service | OrderService.java | Làm tròn số tiền trước khi lưu | AC-1 | Không | 2h | MoneyUtils.round | Không "
          + "| 1 file, +3/-1 |\n"));
      tool(c, "set_repos", Map.of("repos", List.of("order-service")));
      assertThat(tool(c, "set_status", Map.of("to", "wait_approval"))).contains("wait_approval");
      return "Đã gửi";
    });
    t.agents.ask("shop", id, "", "Phân tích", false);
    t.tasks.transition("shop", id, "ready", Actor.PMO);
  }

  private void script(Function<Call, String> s) {
    t.fake.scripts.add(s);
  }

  private String tool(Call c, String name, Map<String, ?> args) {
    return t.tool(c, name, args);
  }

  private String edit(Call c, String old, String now) {
    return tool(c, "edit_file", Map.of("repo", "order-service", "path", SERVICE, "old", old, "new", now));
  }

  private String code() throws Exception {
    return Files.readString(Path.of(t.dev.view("shop", id).repos().get(0).worktree()).resolve(SERVICE)).replace("\r\n", "\n");
  }

  private TaskStatus status() {
    return t.tasks.detail("shop", id).task().status();
  }

  /** Dev writes a needless helper, explains it and hands over. */
  private String wordyDev(Call c) {
    assertThat(c.systemPrompt()).contains("Tiện ích dùng chung", "MoneyUtils.round", "Rounds an amount");
    assertThat(edit(c, "  @Transactional\n", HELPER + "  @Transactional\n"))
        .contains("Đã có `", "MoneyUtils.round", "explain_change"); // AC-115
    edit(c, SAVE, "    Order order = orders.save(new Order(customerId, roundAmount(amount, null)));");
    assertThat(tool(c, "run_quality_gate", Map.of())).contains("KHÔNG ĐẠT", "clean_code", "[unplanned]", "roundAmount");
    assertThat(tool(c, "explain_change", Map.of("item", "OrderService.roundAmount", "reason", "ngắn"))).startsWith("ERR");
    assertThat(tool(c, "explain_change", Map.of("item", "roundAmount", "reason", "Cần xử lý số tiền null trước khi làm tròn")))
        .contains("changes.md");
    assertThat(tool(c, "run_quality_gate", Map.of())).contains("order-service: ĐẠT", "có lý do");
    assertThat(tool(c, "set_status", Map.of("to", "verify"))).contains("Rút gọn");
    tool(c, "write_ticket_doc", Map.of("name", "summary.md", "content", "LOI-GIAI-THICH-CUA-DEV"));
    return "Xong";
  }

  private String plainer(Call c) {
    edit(c, HELPER, "");
    edit(c, "roundAmount(amount, null)", "com.shop.order.common.MoneyUtils.round(amount)");
    return "Dùng lại MoneyUtils.round";
  }

  @Test
  void simplifyMakesTheDiffSmallerThenSaChecksItIsMinimal() throws Exception {
    script(this::wordyDev);
    script(c -> { // FR-241: started by DevMap, with the diff and without Dev's own account
      assertThat(c.systemPrompt()).contains("phiên Rút gọn", "MoneyUtils.round");
      assertThat(c.prompt()).contains("+  private BigDecimal roundAmount", "AC-1", "vượt ước lượng").doesNotContain("LOI-GIAI-THICH");
      assertThat(tool(c, "get_ticket_docs", Map.of("names", List.of("summary.md")))).startsWith("ERR");
      assertThat(tool(c, "set_status", Map.of("to", "verify"))).startsWith("ERR");
      assertThat(tool(c, "edit_file", Map.of("repo", "order-service", "path", "src/main/java/com/shop/order/domain/Order.java",
          "old", "package", "new", "package"))).startsWith("ERR").contains("nằm ngoài");
      assertThat(tool(c, "write_file", Map.of("repo", "order-service", "path", "src/main/java/com/shop/order/New.java", "content", "x")))
          .startsWith("ERR");
      assertThat(edit(c, "create(String customerId, BigDecimal amount)", "create(String customerId, BigDecimal amount, int x)"))
          .startsWith("ERR").contains("file ngoài diff đang gọi");
      return plainer(c);
    });
    script(c -> {
      String facts = tool(c, "verify_facts", Map.of());
      assertThat(facts).contains("Hàm/class mới", "(không có)", "Rút gọn: đạt");
      String gate = t.tasks.detail("shop", id).docs().stream().filter(d -> d.endsWith("-gate.md")).max(String::compareTo).orElseThrow();
      String verify = "## Tóm tắt\nKết luận: ĐẠT. `OrderService.create`\n\n## AC → test → kết quả {#ac-test}\n| AC-1 | " + gate
          + " |\n\n## Thay đổi ngoài AC {#ngoai-ac}\nKhông có\n\n## Chỗ gọi bị ảnh hưởng {#cho-goi}\nKhông có\n\n"
          + "## Tối thiểu {#toi-thieu}\nKhông có hàm mới.\n";
      tool(c, "write_ticket_doc", Map.of("name", "verify.md", "content", verify));
      assertThat(tool(c, "set_status", Map.of("to", "wait_confirm"))).contains("wait_confirm");
      return "Đạt";
    });
    t.agents.ask("shop", id, "", "Triển khai", false);

    assertThat(t.fake.calls).hasSize(4);
    assertThat(status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
    assertThat(code()).contains("MoneyUtils.round(amount)").doesNotContain("roundAmount");
    CleanReport r = t.tasks.clean("shop", id);
    assertThat(r.simplified().status()).isEqualTo("accepted");
    assertThat(r.simplified().after().added()).isLessThan(r.simplified().before().added()).isEqualTo(1);
    assertThat(t.tasks.readDoc("shop", id, "verify.md").content())
        .contains("Trước rút gọn", "Sau rút gọn", "evidence/clean-gate.json"); // AC-123

    verbose();
  }

  /** AC-126: the PMO presses the button; the simplify step runs on that reason and SA owes a clean-code lesson. */
  private void verbose() throws Exception {
    script(c -> {
      assertThat(c.prompt()).contains("PMO yêu cầu sửa", "trừu tượng thừa", "OrderService");
      edit(c, "com.shop.order.common.MoneyUtils.round(amount)", "amount");
      return "Bỏ luôn";
    });
    script(c -> {
      assertThat(tool(c, "add_lesson", Map.of("text", "Không bọc repository trong service chỉ để gọi lại một hàm"))).contains("clean-code");
      return "Đã ghi bài học";
    });
    t.agents.verbose("shop", id, List.of("abstraction"), "OrderService", null);
    assertThat(status()).isEqualTo(TaskStatus.VERIFY);
    assertThat(t.tasks.lessons("shop")).contains("[clean-code] Không bọc repository");
    assertThat(t.agents.inputLog("shop", id, t.agents.chat("shop", id).messages().stream().mapToInt(ChatMessage::id).max().orElseThrow()))
        .isNotBlank();
    script(c -> {
      assertThat(c.systemPrompt()).contains("Không bọc repository"); // the next session has it in the cached part
      return "ok";
    });
    t.agents.ask("shop", id, "sa", "Còn gì không?", false);
    var q = t.tasks.quality("shop", java.time.YearMonth.now().toString());
    assertThat(q.clean().verbose()).isEqualTo(1);
    assertThat(q.clean().simplifiedPct()).isPositive();
    assertThat(q.clean().unusedBlocked()).isZero();
  }

  @Test
  void simplifyThatBreaksATestIsUndoneCompletely() throws Exception { // AC-124, NFR-19
    String[] kept = new String[1];
    script(this::wordyDev);
    script(c -> {
      kept[0] = uncheckedCode();
      plainer(c);
      edit(c, "orders.save(", "(");
      return "Bỏ cả lời gọi lưu";
    });
    script(c -> { // AC-125: the helper is tied to nothing real
      String gate = t.tasks.detail("shop", id).docs().stream().filter(d -> d.endsWith("-gate.md")).max(String::compareTo).orElseThrow();
      assertThat(tool(c, "get_ticket_docs", Map.of("names", List.of(gate)))).contains("ĐẠT").doesNotContain("KHÔNG ĐẠT");
      assertThat(tool(c, "verify_facts", Map.of())).contains("`OrderService.roundAmount`", "đã huỷ toàn bộ");
      tool(c, "write_ticket_doc", Map.of("name", "verify.md", "content", "Kết luận: KHÔNG ĐẠT, roundAmount thừa"));
      assertThat(tool(c, "set_status", Map.of("to", "implement"))).contains("implement");
      return "Trả về Dev";
    });
    t.agents.ask("shop", id, "", "Triển khai", false);
    assertThat(code()).isEqualTo(kept[0]).contains("roundAmount", "orders.save(");
    assertThat(status()).isEqualTo(TaskStatus.IMPLEMENT);
    CleanReport r = t.tasks.clean("shop", id);
    assertThat(r.simplified().status()).isEqualTo("rejected");
    assertThat(r.simplified().note()).contains("unit_test");
    assertThat(t.dev.gatePassed("shop", id)).isTrue();
    assertThat(Files.readString(t.tasks.folder("shop", id).resolve("history.md"))).contains("Tự kiểm thất bại lần 1/")
        .as("the undone try is not Dev's").doesNotContain("Tự kiểm thất bại lần 2/");
    // AC-125: tied by an existing id, not by an invented one; a written reason also counts
    assertThat(r.untied("## Tối thiểu {#toi-thieu}\n- roundAmount: T-9\n", java.util.Set.of("T-1", "AC-1"), Map.of()))
        .containsExactly("OrderService.roundAmount");
    assertThat(r.untied("## Tối thiểu {#toi-thieu}\n- roundAmount: T-1\n", java.util.Set.of("T-1", "AC-1"), Map.of())).isEmpty();
    assertThat(r.untied("", java.util.Set.of("T-1"), Map.of("roundAmount", "vì sao"))).isEmpty();
  }

  private String uncheckedCode() {
    try {
      return code();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
