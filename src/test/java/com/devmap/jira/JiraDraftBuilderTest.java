package com.devmap.jira;

import static org.assertj.core.api.Assertions.assertThat;

import com.devmap.config.JiraConfig;
import com.devmap.secret.SecretMasker;
import com.devmap.secret.SecretsConfig;
import com.devmap.ticket.DocLint;
import com.devmap.ticket.PlanItems;
import com.devmap.ticket.RiskLevel;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskStatus;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** PROMPT_JIRA FR-170 → FR-173, FR-186 without any Jira: the draft, the T-n table, the week label, the lint. */
class JiraDraftBuilderTest {

  static final String ANALYSIS = """
      ---
      doc: analysis.md
      format: 2
      ---

      ## Tóm tắt {#tom-tat}
      Hoàn tiền một phần cho đơn hàng.

      ## Phạm vi {#pham-vi}
      - Trong: order-service, payment-service

      ## Business rule {#br}
      | Mã | Quy tắc |
      |---|---|
      | BR-1 | Hoàn tối đa 100% giá trị đơn |

      ## Tiêu chí nghiệm thu {#ac}
      | Mã | Khi | Thì | BR |
      |---|---|---|---|
      | AC-1 | Hoàn 30% đơn 1.000.000đ | Hoàn 300.000đ | BR-1 |
      | AC-2 | Hoàn quá 100% | Từ chối | BR-1 |

      ## Ca kiểm thử {#case-bien}
      Không có

      ## Câu hỏi đã chốt {#q}
      Không có
      """;

  static String plan(String rows) {
    return """
        ---
        doc: plan.md
        format: 2
        ---

        ## Tóm tắt {#tom-tat}
        Thêm API hoàn tiền.

        ## Ảnh hưởng {#anh-huong}
        Không có

        ## Giải pháp {#giai-phap}
        Không có

        ## Quyết định {#d}
        Không có

        ## Việc theo repo {#t}
        | Mã | Repo | File/class | Việc | AC | Phụ thuộc | Ước lượng |
        |---|---|---|---|---|---|---|
        """ + rows + """

        ## Rủi ro {#r}
        Không có
        """;
  }

  static final String FIVE = """
      | T-1 | payment-service | RefundApi | Thêm API hoàn tiền | AC-1 | Không | 4h |
      | T-2 | payment-service | RefundService | Kiểm tra giới hạn hoàn | AC-2 | T-1 | 4h |
      | T-3 | order-service | OrderRefundClient | Gọi API hoàn tiền | AC-1 | T-1 | 1d |
      | T-4 | order-service | OrderController | Nút hoàn một phần | AC-1, AC-2 | T-3 | 4h |
      | T-5 | order-service | RefundTest | Test tích hợp | AC-1..AC-2 | T-3, T-4 | 4 giờ |
      """;

  static Task task(RiskLevel risk) {
    return new Task("NYX-1", "FEAT", "Hoàn tiền một phần", TaskStatus.WAIT_APPROVAL, null, risk, 0, 0, Map.of(), Map.of(),
        List.of("order-service", "payment-service"), "feature/NYX-1-refund", 1, 0, "2026-12-07 09:00", "2026-12-07 09:00", null, null,
        null, null);
  }

  static JiraConfig cfg() {
    return new JiraConfig(true, "cloud", "https://x.atlassian.net", "LB", null, Map.of("order-service", "Order",
        "payment-service", "Payment"), null, null, null, null, null, null, null, null, null, null, null);
  }

  static JiraDraftBuilder.Draft build(Task t, String plan, JiraConfig c) {
    return JiraDraftBuilder.build(t, ANALYSIS, plan, c, new SecretMasker(), SecretsConfig.EMPTY);
  }

  /** AC-86: a LIGHT ticket with one T-n is one issue, no sub-task. */
  @Test
  void oneItemIsOneIssue() {
    JiraDraftBuilder.Draft d = build(task(RiskLevel.LIGHT),
        plan("| T-1 | payment-service | RefundApi | Thêm API hoàn tiền | AC-1 | Không | 4h |\n"), cfg());

    assertThat(d.mode()).isEqualTo("single");
    assertThat(d.items()).hasSize(1);
    JiraDraftBuilder.Item i = d.items().get(0);
    assertThat(i.issueType()).isEqualTo("Story");
    assertThat(i.title()).isEqualTo("[BE] Hoàn tiền một phần");
    assertThat(new JiraConfig(true, "cloud", "u", "LB", null, null, null, null, null, null, null, null, null, null, null, null, "")
        .prefixed("A")).isEqualTo("A"); // "" = no prefix
    assertThat(cfg().prefixed("[BE] A")).isEqualTo("[BE] A"); // never twice
    assertThat(i.labels()).isEmpty(); // only configured labels: no risk label by default, the week label comes at push
    JiraConfig withRisk = new JiraConfig(true, "cloud", "https://x.atlassian.net", "LB", null, null, Map.of("LIGHT", "risk light"), null,
        null, null, null, null, null, null, null, null, null);
    assertThat(build(task(RiskLevel.LIGHT), plan("| T-1 | payment-service | RefundApi | Thêm API | AC-1 | Không | 4h |\n"), withRisk)
        .items().get(0).labels()).containsExactly("risk-light");
    assertThat(i.description()).contains("## Tóm tắt", "## Phạm vi", "| AC-1 | Hoàn 30% đơn 1.000.000đ");
  }

  /** AC-87 (draft part): 2 repos, 5 T-n with dependencies → parent + 5 sub-tasks, components, labels, blocks, AC lists. */
  @Test
  void splitsIntoSubtasks() {
    JiraDraftBuilder.Draft d = build(task(RiskLevel.STANDARD), plan(FIVE), cfg());

    assertThat(d.mode()).isEqualTo("split");
    assertThat(d.reasons()).anyMatch(r -> r.contains("2 repo")).anyMatch(r -> r.contains("5 việc"));
    assertThat(d.items()).extracting(JiraDraftBuilder.Item::ref).containsExactly("main", "T-1", "T-2", "T-3", "T-4", "T-5");
    JiraDraftBuilder.Item parent = d.items().get(0);
    assertThat(parent.components()).containsExactlyInAnyOrder("Order", "Payment");
    JiraDraftBuilder.Item t5 = d.items().get(5);
    assertThat(t5.kind()).isEqualTo(JiraDraftBuilder.SUBTASK);
    assertThat(t5.issueType()).isEqualTo("Sub-task");
    assertThat(t5.parent()).isEqualTo("main");
    assertThat(t5.components()).containsExactly("Order");
    assertThat(t5.dependsOn()).containsExactly("T-3", "T-4");
    assertThat(t5.acs()).containsExactly("AC-1", "AC-2");
    assertThat(t5.estimateDays()).isEqualTo(0.5);
    assertThat(t5.labels()).isEmpty();
    assertThat(t5.description()).contains("AC-1: Hoàn 30% đơn 1.000.000đ → Hoàn 300.000đ (BR-1)").doesNotContain("Phụ thuộc", "Ước lượng");
  }

  /** AC-87: the AC table becomes an ADF table on Cloud and a wiki table on Server. */
  @Test
  void descriptionInAdfAndWiki() {
    String desc = build(task(RiskLevel.STANDARD), plan(FIVE), cfg()).items().get(0).description();

    var adf = JiraFormat.adf(desc);
    assertThat(adf.path("type").asText()).isEqualTo("doc");
    assertThat(adf.toString()).contains("\"type\":\"table\"", "\"type\":\"tableHeader\"", "\"text\":\"AC-1\"",
        "\"type\":\"heading\"");
    String wiki = JiraFormat.wiki(desc);
    assertThat(wiki).contains("h3. Tiêu chí nghiệm thu", "||Mã||Khi||Thì||BR||", "|AC-2|Hoàn quá 100%|Từ chối|BR-1|");
    assertThat(JiraFormat.plain(adf).replaceAll("\\s", "")).contains("AC-1");
  }

  /** AC-88 (draft part): over the epic threshold, Epic → one Story per group (repo when no group) → sub-tasks. */
  @Test
  void largeTicketGetsAnEpic() {
    JiraConfig c = new JiraConfig(true, "cloud", "https://x.atlassian.net", "LB", null, null, null, null, null,
        new JiraConfig.Split(null, null, null, 2), null, null, null, null, null, null, null);
    JiraDraftBuilder.Draft d = build(task(RiskLevel.DEEP), plan(FIVE), c);

    assertThat(d.mode()).isEqualTo("epic");
    assertThat(d.items()).extracting(JiraDraftBuilder.Item::ref)
        .containsExactly("epic", "G:payment-service", "G:order-service", "T-1", "T-2", "T-3", "T-4", "T-5");
    assertThat(d.items().get(0).issueType()).isEqualTo("Epic");
    assertThat(d.items().get(1).kind()).isEqualTo(JiraDraftBuilder.STORY);
    assertThat(d.items().get(1).parent()).isEqualTo("epic");
    assertThat(d.items().get(3).parent()).isEqualTo("G:payment-service");
    assertThat(d.items().get(5).parent()).isEqualTo("G:order-service");
  }

  /** The T-n "Mô tả" column becomes the sub-task's description, apart from the "Việc" title. */
  @Test
  void subtaskCarriesTheItemDescription() {
    String p = plan("""
        | T-1 | payment-service | RefundService.limit() | Kiểm tra giới hạn | Chặn hoàn vượt giá đơn (BR-1) | AC-2 | Không | 2h |
        | T-2 | order-service | OrderController.refund() | Nút hoàn | Gọi API hoàn, báo lỗi | AC-1 | T-1 | 2h |
        """).replace("| Việc | AC |", "| Việc | Mô tả | AC |")
        .replace("|---|---|---|---|---|---|---|", "|---|---|---|---|---|---|---|---|");
    JiraDraftBuilder.Draft d = build(task(RiskLevel.STANDARD), p, cfg());

    JiraDraftBuilder.Item t1 = d.items().get(1);
    assertThat(t1.title()).isEqualTo("[BE] Kiểm tra giới hạn");
    assertThat(t1.description()).startsWith("## Mô tả\n\nChặn hoàn vượt giá đơn (BR-1)")
        .contains("File/class/hàm: RefundService.limit()");
  }

  /** AC-96: a token and a machine path in a T-n, a code block in the analysis: masked or dropped in the draft. */
  @Test
  void draftHasNoSecretsCodeOrPaths() {
    String rows = "| T-1 | payment-service | D:\\work\\shop\\Refund.java | Dùng token ghp_abcdefghijklmnopqrstuvwxyz0123456789 gọi API"
        + " | AC-1 | Không | 4h |\n| T-2 | order-service | /home/dev/app.yml | Gọi | AC-1 | T-1 | 4h |\n";
    String analysis = ANALYSIS.replace("Hoàn tiền một phần cho đơn hàng.", "Hoàn tiền.\n\n```sql\nselect * from users\n```");
    JiraDraftBuilder.Draft d = JiraDraftBuilder.build(task(RiskLevel.STANDARD), analysis, plan(rows), cfg(), new SecretMasker(),
        SecretsConfig.EMPTY);

    String all = d.items().toString();
    assertThat(all).doesNotContain("ghp_abcdefghijklmnopqrstuvwxyz0123456789", "D:\\work", "/home/dev", "select * from users")
        .contains("[đường dẫn máy]", "đoạn code đã lược bỏ");
  }

  @Test
  void readsTheWorkItemTable() {
    List<PlanItems.Item> items = PlanItems.parse(plan(FIVE));

    assertThat(items).hasSize(5);
    assertThat(items.get(4).acs()).containsExactly("AC-1", "AC-2");
    assertThat(items.get(4).estimateDays()).isEqualTo(0.5);
    assertThat(items.get(2).estimateDays()).isEqualTo(1.0);
    assertThat(items.get(1).dependsOn()).containsExactly("T-1");
    assertThat(items.get(0).dependsOn()).isEmpty();
    assertThat(PlanItems.days("1,5 ngày")).isEqualTo(1.5);

    String keyed = PlanItems.withJiraKeys(plan(FIVE), Map.of("T-1", "LB-7", "T-5", "LB-11"));
    assertThat(keyed).contains("| Ước lượng | Jira |",
        "| T-1 | payment-service | RefundApi | Thêm API hoàn tiền | AC-1 | Không | 4h | LB-7 |",
        "| T-2 | payment-service | RefundService | Kiểm tra giới hạn hoàn | AC-2 | T-1 | 4h |  |", "## Rủi ro {#r}");
    assertThat(PlanItems.parse(keyed).get(4).jira()).isEqualTo("LB-11");
    assertThat(PlanItems.withJiraKeys(keyed, Map.of("T-2", "LB-8"))).contains("| 4h | LB-8 |").contains("| 4h | LB-7 |");
  }

  @Test
  void dropsTestNotesFromJiraText() {
    assertThat(JiraDraftBuilder.stripTestNote("Thêm advice lỗi chung; test TC-12, TC-15:")).isEqualTo("Thêm advice lỗi chung");
    assertThat(JiraDraftBuilder.stripTestNote("Ghi log khi lỗi test bằng MockMvc/advice thật + appender bắt log: TC-3..TC-11"))
        .isEqualTo("Ghi log khi lỗi");
    assertThat(JiraDraftBuilder.stripTestNote("Viết test cho RefundService")).isEqualTo("Viết test cho RefundService");
  }

  /** FR-173: one repo, an AC, about a day at most, dependencies written. */
  @Test
  void lintWarnsAboutLooseWorkItems() {
    String p = """
        ---
        doc: plan.md
        format: 2
        ---

        ## Tóm tắt {#tom-tat}
        x

        ## Ảnh hưởng {#anh-huong}
        x

        ## Giải pháp {#giai-phap}
        x

        ## Quyết định {#d}
        x

        ## Việc theo repo {#t}
        | Mã | Repo | Việc | AC |
        |---|---|---|---|
        | T-1 | order-service, payment-service | Làm hết | |
        | T-2 | order-service | Sửa | AC-1 |

        ## Rủi ro {#r}
        x
        """;
    List<String> codes = DocLint.lint(Map.of("plan.md", p), null, s -> 0).stream().map(i -> i.code() + ":" + i.message()).toList();

    assertThat(codes).anyMatch(c -> c.startsWith("T_REPO:T-1")).anyMatch(c -> c.startsWith("T_AC:T-1"))
        .anyMatch(c -> c.startsWith("T_DEPS")).anyMatch(c -> c.startsWith("T_ESTIMATE"))
        .noneMatch(c -> c.startsWith("T_REPO:T-2") || c.startsWith("T_AC:T-2"));
    List<String> big = DocLint.lint(Map.of("plan.md", plan("| T-1 | order-service | X.a(), X.b() | Lớn | AC-1 | Không | 3d |\n")), null,
        s -> 0).stream().map(DocLint.Issue::code).toList();
    assertThat(big).contains("T_ESTIMATE", "T_SPLIT", "T_DESC").doesNotContain("T_DEPS", "T_REPO", "T_AC");
    assertThat(codes).anyMatch(c -> c.startsWith("T_TITLE:T-2"));
    List<String> line = DocLint.lint(Map.of("plan.md", plan("| T-1 | order-service | X.a() | Dòng 96 đổi sang ClientException cho lỗi 4xx"
        + " | AC-1 | Không | 2h |\n")), null, s -> 0).stream().map(DocLint.Issue::code).toList();
    assertThat(line).contains("T_TITLE");
    List<String> ok = DocLint.lint(Map.of("plan.md", plan("| T-1 | order-service | X.a() | Trả lỗi 400 khi body yêu cầu hoàn tiền rỗng"
        + " | AC-1 | Không | 2h |\n")), null, s -> 0).stream().map(DocLint.Issue::code).toList();
    assertThat(ok).doesNotContain("T_TITLE");
  }

  /** AC-98: ISO 8601 weeks, {w} / {ww} / {yyyy}, a format with a space refused. */
  @Test
  void weekLabel() {
    JiraConfig.WeekLabel w = JiraConfig.WeekLabel.DEFAULT;
    assertThat(w.label(LocalDate.of(2026, 12, 7))).isEqualTo("Week_50");
    assertThat(w.label(LocalDate.of(2027, 1, 1))).isEqualTo("Week_53");
    assertThat(new JiraConfig.WeekLabel(true, "Week_{ww}", null, null).label(LocalDate.of(2026, 2, 2))).isEqualTo("Week_06");
    assertThat(new JiraConfig.WeekLabel(true, "W{w}-{yyyy}", null, null).label(LocalDate.of(2027, 1, 1))).isEqualTo("W53-2026");
    assertThat(new JiraConfig.WeekLabel(true, "Week {w}", null, null).problems()).anyMatch(p -> p.contains("khoảng trắng"));
    assertThat(new JiraConfig.WeekLabel(true, "Sprint", null, null).problems()).isNotEmpty();
    assertThat(w.problems()).isEmpty();
  }
}
