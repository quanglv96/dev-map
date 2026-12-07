package com.devmap.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** FR-151 / AC-80: the agent gets the totals and the failing tests, not the whole log. */
class ToolOutputTest {

  @Test
  void twoHundredLinesWithTwoFailuresGiveOnlyTheTwoFailures() {
    List<String> log = new ArrayList<>();
    IntStream.range(0, 80).forEach(i -> log.add("[INFO] Download dependency-" + i + ".jar"));
    log.add("[INFO] Running com.shop.order.OrderServiceTest");
    log.add("[ERROR] Tests run: 12, Failures: 2, Errors: 0, Skipped: 0, Time elapsed: 0.4 s <<< FAILURE!"
        + " -- in com.shop.order.OrderServiceTest");
    for (String test : List.of("refundCapped", "feeDeducted")) {
      log.add("[ERROR] com.shop.order.OrderServiceTest." + test + " -- Time elapsed: 0.01 s <<< FAILURE!");
      log.add("org.opentest4j.AssertionFailedError: expected: <290000> but was: <300000>");
      IntStream.range(0, 30).forEach(i -> log.add("\tat com.shop.Frame" + i + ".call(Frame" + i + ".java:" + i + ")"));
      log.add("");
    }
    while (log.size() < 198) {
      log.add("[INFO] noise " + log.size());
    }
    log.add("[ERROR] Tests run: 12, Failures: 2, Errors: 0, Skipped: 0");
    log.add("[INFO] BUILD FAILURE");
    assertThat(log).hasSize(200);

    String d = ToolOutput.digest(String.join("\n", log));
    assertThat(d).startsWith("Tổng: Tests run: 12, Failures: 2, Errors: 0, Skipped: 0")
        .contains("2 test fail:", "OrderServiceTest.refundCapped", "OrderServiceTest.feeDeducted", "expected: <290000>", "Frame9.call")
        .doesNotContain("Frame10.call", "Download dependency", "noise", " -- in ");
    assertThat(d.lines().count()).isLessThan(30);
  }

  @Test
  void otherOutputKeepsHeadAndTail() {
    String out = String.join("\n", IntStream.range(0, 500).mapToObj(i -> "line " + i).toList());
    String d = ToolOutput.digest(out);
    assertThat(d).contains("line 0", "line 99", "đã lược 300 dòng", "line 400", "line 499").doesNotContain("line 100\n", "line 399\n");
    assertThat(ToolOutput.digest("ok\ndone")).isEqualTo("ok\ndone");
  }
}
