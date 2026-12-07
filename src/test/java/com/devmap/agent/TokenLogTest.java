package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.devmap.agent.TokenLog.Entry;
import com.devmap.agent.TokenLog.Report;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** FR-131 / FR-132 / AC-73 (report part): totals per ticket, step, role, model, top components and cache hit rate. */
class TokenLogTest {

  @TempDir
  Path tmp;

  @Test
  void estimateCountsVietnameseHeavierThanAscii() {
    assertThat(TokenLog.estimate("abcdefgh")).isEqualTo(2);
    assertThat(TokenLog.estimate("hoàn tiền")).isEqualTo(2 + 2); // 7 ASCII → 2, 2 accented → 2
    assertThat(TokenLog.estimate(null)).isZero();
  }

  @Test
  void reportGroupsAndRanks() {
    TokenLog log = new TokenLog();
    log.append(tmp, new Entry("2026-12-01 10:00:00", "A-1", "SA", "ask/analysis", "opus", 5, 10, 100, 900, 90, 0.5,
        Map.of("system:prompt", 5000, "doc:analysis.md", 800)));
    log.append(tmp, new Entry("2026-12-02 10:00:00", "A-1", "DEV", "ask/implement", "opus", 20, 10, 400, 5000, 100, 1.5,
        Map.of("system:prompt", 5000, "tool:get_snippet", 3000)));
    log.append(tmp, new Entry("2026-12-03 10:00:00", "B-2", "SA", "sync/proposal", "haiku", 2, 5, 50, 100, 400, 0.1,
        Map.of("change", 200)));

    Report all = log.report(tmp, null, null);
    assertThat(all.total().calls()).isEqualTo(3);
    assertThat(all.total().total()).isEqualTo(10 + 100 + 900 + 90 + 10 + 400 + 5000 + 100 + 5 + 50 + 100 + 400);
    assertThat(all.total().cacheHit()).isEqualTo(6000.0 / (25 + 6000 + 590));
    assertThat(all.byRole().get(0).priced()).isEqualTo(10 + 500 + 125 + 2000); // DEV: in + 0.1 read + 1.25 write + 5 out
    assertThat(all.byTicket()).extracting(TokenLog.Row::key).containsExactly("A-1", "B-2");
    assertThat(all.byRole()).extracting(TokenLog.Row::key).containsExactly("DEV", "SA");
    assertThat(all.byModel()).extracting(TokenLog.Row::key).containsExactly("opus", "haiku");
    assertThat(all.topParts().get(0)).isEqualTo(new TokenLog.Part("system:prompt", 10000, 2));
    assertThat(all.topParts()).extracting(TokenLog.Part::name).containsExactly("system:prompt", "tool:get_snippet",
        "doc:analysis.md", "change");

    assertThat(log.report(tmp, "B-2", null).total().calls()).isEqualTo(1);
    assertThat(log.report(tmp, null, "2026-12-02").total().calls()).isEqualTo(2);
    assertThat(log.report(tmp.resolve("none"), null, null).total().calls()).isZero();
  }
}
