package com.devmap.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BrdTest {

  private static final String FILE = "docs/BRD_X.md";
  private static final String DOC = """
      # X

      **SD-01.** Một.

      - chi tiết

      **SD-02.** Hai, xem SD-01.

      ## Case

      | Mã | Kết quả |
      |---|---|
      | SELF-01 | Đạt |
      | SELF-02 | Lỗi |

      Hết.
      """;

  @Test
  @DisplayName("SD-10: every code both BRD files name is read with its place")
  void ownFiles() throws Exception {
    int n = 0;
    for (String f : List.of("docs/BRD_DEVMAP_OPTIMIZATION.md", "docs/BRD_DEVMAP_SELF_DEV.md")) {
      String text = Files.readString(Path.of(f));
      List<Brd.Item> items = Brd.items(f, text);
      assertThat(items).allSatisfy(i -> assertThat(text.lines().toList().get(i.line() - 1)).contains(i.code()));
      assertThat(items.stream().map(Brd.Item::code)).as(f).containsAll(text.lines()
          .filter(l -> l.matches("(\\*\\*|\\| )(BR|SYNC|SD|SELF)-.*"))
          .map(l -> l.replaceFirst("^\\W+", "").replaceFirst("^([A-Z]+-\\d+).*", "$1")).toList());
      n += items.size();
    }
    assertThat(n).isGreaterThanOrEqualTo(140);
    assertThat(Brd.items(FILE, DOC).get(0).text()).isEqualTo("**SD-01.** Một.\n\n- chi tiết");
    assertThat(Brd.mentions("SD-19 → SD-21, SYNC-42 → 43")).containsExactly("SD-19", "SD-20", "SD-21", "SYNC-42", "SYNC-43");
  }

  @Test
  @DisplayName("SD-13 SD-14: an approved entry replaces its own text or follows the last of its kind; nothing else moves")
  void applies() {
    List<Brd.Change> all = Brd.changes("# B\n\n```brd BRD_X.md SD-01\n**SD-01.** Mới.\n```\n\n"
        + "```brd docs/BRD_X.md SELF-03\n| SELF-03 | Ba |\n```\n"
        + "```brd BRD_X.md SD-03\n**SD-03.** Ba.\n```\n");
    assertThat(all).hasSize(3);
    assertThat(Brd.problem(all, Map.of(FILE, DOC), Map.of(), Set.of())).isNull();
    assertThat(Brd.apply(FILE, DOC, all)).isEqualTo(DOC.replace("**SD-01.** Một.\n\n- chi tiết", "**SD-01.** Mới.")
        .replace("xem SD-01.\n", "xem SD-01.\n\n**SD-03.** Ba.\n").replace("| SELF-02 | Lỗi |\n", "| SELF-02 | Lỗi |\n| SELF-03 | Ba |\n"));
    assertThat(Brd.apply("docs/BRD_Y.md", DOC, all)).isEqualTo(DOC);
  }

  @Test
  @DisplayName("SD-14: a code once given is not given again, also after it left the file; the next one is named")
  void neverTwice() {
    Map<String, String> docs = Map.of(FILE, DOC);
    assertThat(Brd.problem(change("SD-05", "**SD-05.** Năm."), docs, Map.of("SD", 7), Set.of())).contains("SD-08");
    assertThat(Brd.problem(change("SD-05", "**SD-05.** Năm."), docs, Map.of("SD", 7), Set.of("SD-05"))).as("its own").isNull();
    assertThat(Brd.problem(change("SD-08", "**SD-08.** Tám."), docs, Map.of("SD", 7), Set.of())).isNull();
    assertThat(Brd.problem(change("SD-08", "**SD-08.** Tám.\n\n**SD-01.** Lén."), docs, Map.of(), Set.of())).contains("đúng một mục");
    assertThat(Brd.problem(change("SELF-03", "**SELF-03.** Ba."), docs, Map.of(), Set.of())).contains("dòng bảng");
    assertThat(Brd.problem(List.of(new Brd.Change("docs/SRS.md", "SD-08", "**SD-08.** x")), docs, Map.of(), Set.of()))
        .contains("không phải");
  }

  private static List<Brd.Change> change(String code, String text) {
    return List.of(new Brd.Change(FILE, code, text));
  }
}
