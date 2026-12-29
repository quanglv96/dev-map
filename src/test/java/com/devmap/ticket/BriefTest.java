package com.devmap.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import com.devmap.rule.QualityGate.Result;
import com.devmap.rule.QualityGate.Step;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** BR-21 → BR-25 on the text of brief.md alone; the flow around it: BriefFlowTest. */
class BriefTest {

  private static final String TEXT = """
      # Hoàn tiền

      ## 1. Tính năng này làm gì
      - Hiện tại: chưa hoàn được
      - Sau khi sửa: hoàn khi huỷ
      - Luồng chính: huỷ đơn → hoàn

      ## 2. Cần sửa gì
      | Chỗ sửa | Hiện tại | Sẽ thành | Vì sao |
      |---|---|---|---|
      | Huỷ đơn | chỉ đổi trạng thái | gọi hoàn tiền | yêu cầu |

      ## 3. Case cần lưu ý khi code
      | Mã | Case | Phải xử lý thế nào | Nếu bỏ sót | Test |
      |---|---|---|---|---|
      | AC-1 | Bấm hai lần | Chỉ hoàn một lần | Hoàn đôi | Chờ |
      | AC-2 | Đơn chưa trả | Không hoàn | Mất tiền | Chờ |

      ## 4. Không làm và phần bị ảnh hưởng
      Không có

      ## 5. Cần bạn quyết
      Không có
      """;

  private static List<DocLint.Issue> lint(String text) {
    return DocLint.lint(Map.of("brief.md", text), Map.of(), t -> 0);
  }

  @Test
  @DisplayName("BR-21 exactly five sections, in order; one more or one less is an error")
  void fiveSections() {
    String stored = DocFormat.normalize(Brief.DOC, TEXT);
    assertThat(stored).contains("# Hoàn tiền\n", "## 3. Case cần lưu ý khi code");
    assertThat(DocFormat.normalize(Brief.DOC, stored)).isEqualTo(stored);
    assertThat(DocFormat.sections(Brief.DOC, stored)).extracting(DocFormat.Section::id)
        .containsExactly("lam-gi", "can-sua", "ac", "khong-lam", "can-quyet");
    assertThat(lint(stored)).isEmpty();
    assertThat(lint(stored + "\n## Chi tiết kỹ thuật\nabc\n")).anyMatch(i -> i.level().equals("error") && i.message().contains("5 mục"));
    assertThat(lint(stored.replace("## 5. Cần bạn quyết", ""))).anyMatch(i -> i.level().equals("error"));
    assertThat(Brief.incomplete(stored)).isNull();
    assertThat(Brief.incomplete(stored.replace("| Hoàn đôi |", "| |"))).contains("AC-1", "Nếu bỏ sót");
    assertThat(Brief.incomplete(stored.replaceAll("\\| AC-.*\n", ""))).contains("chưa có case");
  }

  @Test
  @DisplayName("BR-23 the Test column is DevMap's: a writer never changes a result, a changed case starts again at Chờ")
  void testColumnBelongsToDevMap() {
    String done = Brief.withTests(TEXT, Map.of("AC-1", "[Đạt](evidence/x-gate.md)"));
    assertThat(Brief.cases(done)).extracting(Brief.Case::test).containsExactly("[Đạt](evidence/x-gate.md)", "Chờ");
    String claimed = TEXT.replace("Mất tiền | Chờ", "Mất tiền | Đạt").replace("Hoàn đôi | Chờ", "Hoàn đôi | Lỗi");
    assertThat(Brief.keepTests(claimed, done)).isEqualTo(done);
    assertThat(Brief.cases(Brief.keepTests(claimed.replace("Chỉ hoàn một lần", "Báo lỗi"), done))).extracting(Brief.Case::test)
        .containsExactly("Chờ", "Chờ");
    String without = TEXT.replace(" Test |", "").replace("|---|---|---|---|---|", "|---|---|---|---|").replace(" Chờ |", "");
    assertThat(Brief.keepTests(without, "")).isEqualTo(TEXT.replace("|---|---|---|---|---|", "|---|---|---|---|---|"));
    assertThat(Brief.withoutTests(done)).isEqualTo(TEXT);
  }

  @Test
  @DisplayName("BR-23 a case is proven by a test of the ticket that names it and by the step that ran it")
  void resultsComeFromTheGate() {
    var tests = List.of(new CaseTests.TestFile("src/test/java/RefundTest.java", List.of("void ac1_onceOnly() {", "// AC-3 rỗng")),
        new CaseTests.TestFile("src/test/java/RefundIT.java", List.of("@DisplayName(\"AC-2 chưa trả\")")));
    Map<String, String> out = new HashMap<>();
    CaseTests.add(out, tests, List.of(new Result("order", List.of(new Step("unit_test", "mvn", true, 0, 1, "ok")))));
    assertThat(out).containsOnly(Map.entry("AC-1", "Đạt"), Map.entry("AC-3", "Đạt")); // the integration step did not run
    assertThat(CaseTests.cells(Brief.cases(TEXT), out, "evidence/g.md"))
        .isEqualTo(Map.of("AC-1", "[Đạt](evidence/g.md)", "AC-2", "[Chưa kiểm](evidence/g.md)"));
    out.clear();
    CaseTests.add(out, tests, List.of(new Result("order", List.of(new Step("unit_test", "mvn", false, 1, 1,
        "[ERROR] com.shop.RefundTest.ac1_onceOnly -- Time elapsed: 0.01 s <<< FAILURE!\n")))));
    assertThat(out).containsEntry("AC-1", "Lỗi");
    out.clear();
    CaseTests.add(out, tests, List.of(new Result("order", List.of(new Step("unit_test", "mvn", false, 1, 1, "[ERROR] BUILD FAILURE")))));
    assertThat(out).isEmpty(); // it stopped on something else: not proven, not failed
    assertThat(CaseTests.pick("a\nb\nc", Set.of(2))).containsExactly("b");
  }

  @Test
  @DisplayName("BR-24 the same questions to an old and a new ticket")
  void bothLayouts() {
    assertThat(Brief.of(n -> n.equals("analysis.md") ? "x" : "")).isEqualTo("analysis.md");
    assertThat(Brief.of(n -> "")).isEqualTo("brief.md");
    assertThat(Brief.nameOf(TEXT)).isEqualTo("brief.md");
    assertThat(Brief.nameOf(DocLintTest.ANALYSIS)).isEqualTo("analysis.md");
    assertThat(Brief.summary(TEXT)).contains("hoàn khi huỷ");
    assertThat(Brief.summary(DocLintTest.ANALYSIS)).isNotBlank();
    assertThat(Brief.refs("analysis.md#case-bien", "analysis.md")).containsExactly("analysis.md#case-bien");
    assertThat(Brief.refs("analysis.md#pham-vi", "brief.md")).containsExactly("brief.md#khong-lam");
  }
}
