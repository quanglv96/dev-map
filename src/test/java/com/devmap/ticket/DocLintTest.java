package com.devmap.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import com.devmap.ticket.DocLint.Issue;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** FR-134 → FR-142 / AC-78: the document format, index.json entries and what the lint catches. */
public class DocLintTest {

  public static final String ANALYSIS = DocFormat.normalize("analysis.md", """
      ## Tóm tắt {#tom-tat}
      Cho phép hoàn tiền một phần, tối đa 50% giá trị đơn.

      ## Phạm vi {#pham-vi}
      - Trong: order-service, payment-service.

      ## Business rule {#br}
      | Mã | Quy tắc |
      |---|---|
      | BR-1 | Tổng tiền hoàn không vượt quá 50% giá trị đơn |
      | BR-2 | Mỗi lần hoàn trừ phí 10.000đ |

      ## Tiêu chí nghiệm thu {#ac}
      | Mã | Khi | Thì | BR |
      |---|---|---|---|
      | AC-1 | Hoàn 30% đơn 1.000.000đ | Hoàn 290.000đ | BR-2 |
      | AC-2 | Yêu cầu hoàn > 50% | Từ chối, REFUND_LIMIT | BR-1 |

      ## Ca kiểm thử {#case-bien}
      | TC-1 | AC-2 | Hoàn đúng 50% | biên |

      ## Câu hỏi đã chốt {#q}
      - Q-1: Phí cố định, không theo phần trăm.
      """);

  public static final String PLAN = DocFormat.normalize("plan.md", """
      ## Tóm tắt {#tom-tat}
      Thêm API hoàn tiền ở order-service, gọi payment-service.

      ## Ảnh hưởng {#anh-huong}
      | service | vì sao | mức |
      |---|---|---|
      | order-service | POST /api/orders/{id}/refund | sửa |

      ## Giải pháp {#giai-phap}
      - RefundService kiểm BR-1, BR-2 rồi gọi PaymentClient.refund.

      ## Quyết định {#d}
      - D-1: Lưu tổng đã hoàn trên Order.

      ## Việc theo repo {#t}
      | Mã | Repo | File | Mô tả | AC | Phụ thuộc | Ước lượng | Dùng lại | Được tạo mới | Ước lượng diff |
      |---|---|---|---|---|---|---|---|---|---|
      | T-1 | order-service | RefundService | Chặn hoàn vượt giá đơn | AC-1, AC-2 | Không | 4h | MoneyUtils.round | Không | 1 file, +20/-3 |

      ## Rủi ro {#r}
      - R-1: Hoàn đồng thời hai lần; khoá theo đơn.
      """);

  static List<Issue> lint(Map<String, String> docs) {
    return DocLint.lint(docs, Map.of(), t -> t.contains("ghp_") ? 1 : 0);
  }

  @Test
  void frontMatterIsCanonicalAndIdempotent() {
    String once = DocFormat.normalize("analysis.md", "---\ndoc: x\nfoo: 1\n---\n\n## Tóm tắt {#tom-tat}\nA\n");
    assertThat(once).startsWith("---\ndoc: analysis.md\nformat: 2\n---\n\n## Tóm tắt").doesNotContain("foo");
    assertThat(DocFormat.normalize("analysis.md", once)).isEqualTo(once);
    assertThat(DocFormat.format(once)).isEqualTo(2);
    assertThat(DocFormat.body(once)).startsWith("## Tóm tắt");
    assertThat(DocFormat.normalize("history.md", "- x")).isEqualTo("- x");
    assertThat(DocFormat.normalize("plan.md", "  ")).isEqualTo("  ");
  }

  @Test
  void sectionsAndObjectsParse() {
    assertThat(DocFormat.sections("analysis.md", ANALYSIS)).extracting(DocFormat.Section::id)
        .containsExactly("tom-tat", "pham-vi", "br", "ac", "case-bien", "q");
    assertThat(DocFormat.sections("verify.md", "## Bước đã bỏ qua\n- x\n")).extracting(DocFormat.Section::id).containsExactly("bo-qua");
    assertThat(DocFormat.objects("analysis.md", ANALYSIS)).extracting(DocFormat.Obj::id).containsExactly("BR-1", "BR-2", "AC-1", "AC-2",
        "Q-1");
    assertThat(DocFormat.objects("plan.md", PLAN)).extracting(DocFormat.Obj::id).containsExactly("D-1", "T-1", "R-1");
    assertThat(DocFormat.index(Map.of("analysis.md", ANALYSIS, "plan.md", PLAN))).extracting(DocFormat.Entry::id)
        .contains("analysis.md#tom-tat", "AC-1", "plan.md#giai-phap", "T-1")
        .allSatisfy(id -> assertThat(id).isNotBlank());
    DocFormat.Entry ac1 = DocFormat.index(Map.of("analysis.md", ANALYSIS)).stream().filter(e -> e.id().equals("AC-1")).findFirst()
        .orElseThrow();
    assertThat(ac1.summary()).isEqualTo("AC-1 · Hoàn 30% đơn 1.000.000đ · Hoàn 290.000đ · BR-2");
    assertThat(ac1.tokens()).isPositive();
    assertThat(ac1.hash()).hasSize(12);
  }

  @Test
  void cleanDocumentsPass() {
    assertThat(lint(Map.of("analysis.md", ANALYSIS, "plan.md", PLAN))).isEmpty();
  }

  /** AC-78: missing section, dangling id, the same content in analysis.md and plan.md, over the length limit. */
  @Test
  void catchesWhatAc78Lists() {
    String analysis = ANALYSIS.replace("## Phạm vi {#pham-vi}\n- Trong: order-service, payment-service.\n\n", "")
        .replace("| AC-2 | Yêu cầu hoàn > 50% | Từ chối, REFUND_LIMIT | BR-1 |",
            "| AC-2 | Yêu cầu hoàn > 50% | Từ chối, REFUND_LIMIT | BR-1 |\n| AC-3 | " + "rất dài ".repeat(40) + " | x | BR-9 |");
    String plan = PLAN.replace("- RefundService kiểm BR-1, BR-2 rồi gọi PaymentClient.refund.",
        "- Tổng tiền hoàn không vượt quá 50% giá trị đơn, mỗi lần hoàn trừ phí 10.000đ theo quy tắc nghiệp vụ.\n"
            + "- Xem AC-7.");
    String analysis2 = analysis.replace("| BR-2 | Mỗi lần hoàn trừ phí 10.000đ |",
        "| BR-2 | Tổng tiền hoàn không vượt quá 50% giá trị đơn, mỗi lần hoàn trừ phí 10.000đ theo quy tắc nghiệp vụ |");
    List<Issue> issues = lint(Map.of("analysis.md", analysis2, "plan.md", plan));
    assertThat(issues).extracting(Issue::code).contains("MISSING", "MISSING_REF", "DUP_TEXT", "TOO_LONG");
    assertThat(issues).filteredOn(i -> i.code().equals("MISSING")).extracting(Issue::message)
        .containsExactly("thiếu mục \"Phạm vi {#pham-vi}\"");
    assertThat(issues).filteredOn(i -> i.code().equals("MISSING_REF")).extracting(Issue::message)
        .containsExactlyInAnyOrder("BR-9 được nhắc tới nhưng không có trong analysis.md",
            "AC-7 được nhắc tới nhưng không có trong analysis.md");
    assertThat(issues).filteredOn(i -> i.code().equals("TOO_LONG")).extracting(Issue::message).anyMatch(m -> m.startsWith("AC-3"));
    assertThat(issues).filteredOn(i -> i.code().equals("DUP_TEXT")).extracting(Issue::file).containsExactly("plan.md");
  }

  @Test
  void catchesOrderDuplicatesOutsideHomeSecretsAndOldFormat() {
    String swapped = ANALYSIS.replace("## Tóm tắt {#tom-tat}\nCho phép hoàn tiền một phần, tối đa 50% giá trị đơn.\n\n", "")
        .replace("## Câu hỏi đã chốt {#q}", "## Tóm tắt {#tom-tat}\nx\n\n## Câu hỏi đã chốt {#q}")
        .replace("| AC-2 | Yêu", "| AC-1 | Yêu");
    String summary = DocFormat.normalize("summary.md", "## Trạng thái {#trang-thai}\nghp_x\n## Đã chốt {#da-chot}\n| AC-1 | chép lại |\n"
        + "## Đang làm {#dang-lam}\n-\n## Còn mở {#con-mo}\n-\n");
    List<Issue> issues = lint(Map.of("analysis.md", swapped, "summary.md", summary, "verify.md", "# Kiểm chứng cũ\n"));
    assertThat(issues).extracting(Issue::code).contains("ORDER", "DUP_ID", "OUTSIDE_HOME", "SECRET", "FORMAT");
    assertThat(issues).filteredOn(i -> i.code().equals("FORMAT")).extracting(Issue::file).containsExactly("verify.md");
  }

  /** FR-144: writing one section keeps every other one; a missing section goes to its place in the fixed order. */
  /** AC-116: a T-n without "Dùng lại", "Được tạo mới" or a line count is a warning, never an error. */
  @Test
  void workItemsNameWhatTheyReuseAndCreate() {
    assertThat(PlanItems.parse(PLAN).get(0)).satisfies(i -> {
      assertThat(i.reuse()).isEqualTo("MoneyUtils.round");
      assertThat(i.create()).isEqualTo("Không");
      assertThat(PlanItems.diffSize(i.diff())).isEqualTo(new PlanItems.DiffSize(1, 20, 3));
      assertThat(i.estimateDays()).isEqualTo(0.5);
    });
    String noColumn = PLAN.replace(" Được tạo mới |", " Khác |");
    String noLines = PLAN.replace("1 file, +20/-3", "nhỏ");
    for (String plan : List.of(noColumn, noLines)) {
      assertThat(lint(Map.of("analysis.md", ANALYSIS, "plan.md", plan))).singleElement().satisfies(i -> {
        assertThat(i.code()).isEqualTo("T_CLEAN");
        assertThat(i.error()).isFalse();
      });
    }
  }

  @Test
  void replaceSectionKeepsTheRest() {
    String plan = DocFormat.replaceSection("plan.md", PLAN, "giai-phap", "## Giải pháp {#giai-phap}\n- Mới: khoá theo đơn.");
    assertThat(plan).contains("- Mới: khoá theo đơn.", "| T-1 | order-service", "R-1: Hoàn đồng thời", "doc: plan.md")
        .doesNotContain("RefundService kiểm BR-1");
    assertThat(DocFormat.sections("plan.md", plan)).extracting(DocFormat.Section::id)
        .containsExactly("tom-tat", "anh-huong", "giai-phap", "d", "t", "r");
    String noRisk = PLAN.replace("## Quyết định {#d}\n- D-1: Lưu tổng đã hoàn trên Order.\n\n", "");
    assertThat(DocFormat.sections("plan.md", DocFormat.replaceSection("plan.md", noRisk, "d", "- D-2: x")))
        .extracting(DocFormat.Section::id).containsExactly("tom-tat", "anh-huong", "giai-phap", "d", "t", "r");
    assertThat(lint(Map.of("plan.md", plan, "analysis.md", ANALYSIS))).isEmpty();
  }

  @Test
  void limitsComeFromConfig() {
    assertThat(DocLint.lint(Map.of("analysis.md", ANALYSIS, "plan.md", PLAN), Map.of("tom-tat", 3), t -> 0))
        .extracting(Issue::code).containsOnly("TOO_LONG");
  }
}
