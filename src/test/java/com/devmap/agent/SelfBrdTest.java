package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.config.SelfConfig;
import com.devmap.self.BrdRepository;
import com.devmap.self.BrdService;
import com.devmap.self.TestEvidence;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskChanged;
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

/** BRD "devmap tự phát triển", S3: the project shop plays DevMap, with a small BRD and tests of its own. */
class SelfBrdTest {

  private static final String DOC = "docs/BRD_X.md";
  private static final String TESTS = "src/test/java/x/NeedTest.java";
  private static final String NAMES = "src/main/java/x/Need.java";

  @TempDir
  Path tmp;

  private final RoomFlowTest f = new RoomFlowTest();
  private Path order;
  private TestEvidence evidence;
  private BrdService brd;

  @BeforeEach
  void setUp() throws Exception {
    f.tmp = tmp;
    f.setUp();
    order = f.repos.resolve("order-service");
    f.projects.saveSelf("shop", new SelfConfig(null, "git --version", 2));
    f.git.run(order, "checkout", "-q", "test");
    commit(Map.of(DOC, """
        # X

        **SD-01.** Có test.

        **SD-02.** Test bị tắt.

        **SD-03.** Có code nhắc tới.

        **SD-04.** Không ai nhắc tới.

        | SELF-01 | Test đang lỗi |
        """, TESTS, """
        package x;
        class NeedTest {
          @Test
          @DisplayName("SD-01: "
              + "ghép chuỗi")
          void one() { }
          @Test
          @Disabled("sau")
          @DisplayName("SD-02: tắt")
          void two() { }
          @Test
          void self01Fails() { }
          /** SD-04 in a comment proves nothing. */
          @Test
          void other() { }
        }
        """, NAMES, "package x;\n/** SD-02 → SD-03. */\nclass Need { }\n"));
    evidence = new TestEvidence(f.home);
    brd = new BrdService(f.projects, f.tasks, f.outputs, f.git, f.otherMachine, new BrdRepository(), evidence);
  }

  private void commit(Map<String, String> files) throws Exception {
    for (var e : files.entrySet()) {
      Path p = order.resolve(e.getKey());
      Files.createDirectories(p.getParent());
      Files.writeString(p, e.getValue());
    }
    f.git.run(order, "add", "-A");
    f.git.run(order, "commit", "-q", "-m", "x");
  }

  /** The whole check ran on the code as it is now. */
  private void tested() throws Exception {
    Path dir = tmp.resolve("verify");
    Files.createDirectories(dir.resolve("target/surefire-reports"));
    Files.writeString(dir.resolve("target/surefire-reports/TEST-x.NeedTest.xml"), """
        <?xml version="1.0" encoding="UTF-8"?>
        <testsuite name="x.NeedTest">
          <testcase name="one" classname="x.NeedTest"/>
          <testcase name="two" classname="x.NeedTest"><skipped message="sau"/></testcase>
          <testcase name="self01Fails(Path)[1]" classname="x.NeedTest"><failure message="sai"/></testcase>
        </testsuite>
        """);
    evidence.record(f.git.tree(order, "HEAD"), dir);
  }

  private BrdService.Row row(String code) {
    return brd.overview(false).rows().stream().filter(r -> r.code().equals(code)).findFirst().orElseThrow();
  }

  @Test
  @DisplayName("SELF-20 SELF-23 SD-11 SD-30: only a test that ran and passed here makes Đạt; failed is Lỗi, off is Chưa kiểm; no agent")
  void states() throws Exception {
    assertThat(row("SD-01").state()).as("nothing ran yet").isEqualTo("UNCHECKED");
    tested();
    assertThat(row("SD-01").state()).isEqualTo("PASS");
    assertThat(row("SD-01").tests()).singleElement().satisfies(t -> {
      assertThat(t.name()).isEqualTo("x.NeedTest#one");
      assertThat(t.file() + ":" + t.line()).isEqualTo(TESTS + ":6");
      assertThat(t.result()).isEqualTo("passed");
    });
    assertThat(row("SD-02").state()).isEqualTo("UNCHECKED");
    assertThat(row("SD-02").tests().get(0).result()).isEqualTo("off");
    assertThat(row("SD-03").state()).isEqualTo("UNCHECKED");
    assertThat(row("SD-03").evidence()).containsExactly(NAMES + ":2");
    assertThat(row("SD-04").state()).isEqualTo("MISSING");
    assertThat(row("SELF-01").state()).isEqualTo("FAIL");
    assertThat(f.fake.calls).isEmpty();
  }

  @Test
  @DisplayName("SELF-21: code changed after the last test run: Chưa kiểm again; a document alone changes nothing")
  void codeChanged() throws Exception {
    tested();
    commit(Map.of("docs/USER_GUIDE.md", "x\n"));
    assertThat(row("SD-01").state()).isEqualTo("PASS");
    commit(Map.of("src/main/java/x/Other.java", "package x;\nclass Other { }\n"));
    assertThat(row("SD-01").state()).isEqualTo("UNCHECKED");
    assertThat(brd.overview(false).testedAt()).isNull();
  }

  @Test
  @DisplayName("SD-11: the PMO's own check counts with its date and commit until the code it is about changes")
  void byHand() throws Exception {
    brd.confirm("SD-03", "mở tab và nhìn");
    assertThat(row("SD-03").state()).isEqualTo("PASS");
    assertThat(row("SD-03").why()).contains("PMO xác nhận", f.git.run(order, "rev-parse", "HEAD").output().substring(0, 8), "mở tab");
    commit(Map.of("src/main/java/x/Other.java", "package x;\nclass Other { }\n"));
    assertThat(row("SD-03").state()).as("not its code").isEqualTo("PASS");
    commit(Map.of(NAMES, "package x;\n/** SD-03 khác. */\nclass Need { }\n"));
    assertThat(row("SD-03").state()).isEqualTo("UNCHECKED");
    assertThat(row("SD-03").why()).contains("PMO từng xác nhận");
    assertThatThrownBy(() -> brd.confirm("SD-04", " ")).hasMessageContaining("bằng cách nào");
  }

  @Test
  @DisplayName("SELF-22 SD-12: the agent runs on the PMO's click only, may say Lệch with a place in the code, never Đạt")
  void review() throws Exception {
    assertThat(f.fake.calls).isEmpty();
    assertThat(brd.overview(false).toReview()).isEqualTo(2);
    Task t = brd.review();
    assertThat(request(t)).contains("SD-03", "SD-04", "Không ai nhắc tới").doesNotContain("Có test.");
    assertThatThrownBy(() -> brd.review()).hasMessageContaining(t.id());
    f.put(t.id(), "analysis");
    f.outputs.write("shop", t.id(), "doi-chieu-brd.md", "# Đối chiếu\n\n| Mã | Kết luận | Code | Vì sao |\n|---|---|---|---|\n"
        + "| SD-03 | Lệch | order-service/" + NAMES + ":3 | BRD ghi A, code làm B |\n| SD-04 | Đạt | – | xong |\n"
        + "| SD-01 | Thiếu | – | không ai hỏi |\n", Actor.SA);
    assertThat(row("SD-03").state()).as("not approved yet").isEqualTo("UNCHECKED");
    f.put(t.id(), "done");
    brd.onTaskChanged(new TaskChanged("shop", t.id()));
    assertThat(row("SD-03").state()).isEqualTo("DRIFT");
    assertThat(row("SD-03").evidence()).containsExactly(NAMES + ":3");
    assertThat(row("SD-03").file() + ":" + row("SD-03").line()).isEqualTo(DOC + ":7");
    assertThat(row("SD-04").state()).isEqualTo("MISSING");
    assertThat(brd.overview(false).toReview()).as("SD-04 got no usable answer").isEqualTo(1);
    commit(Map.of(NAMES, "package x;\n/** SD-03 sửa. */\nclass Need { }\n"));
    assertThat(row("SD-03").state()).as("its code changed").isEqualTo("UNCHECKED");

    assertThat(brd.ticket("SD-03", "code").type()).isEqualTo("BUG");
    assertThat(request(brd.ticket("SD-03", "brd"))).contains("```brd", "Không sửa code");
  }

  @Test
  @DisplayName("SELF-22 SD-13 SD-14: an agent's edit of the BRD is undone at the gate; what the PMO approved in the brief is written")
  void onlyThePmo() throws Exception {
    String id = f.tasks.create("shop", "FEAT", "B-1", "Ý mới", "Ý mới ở order-service", false, AgentServiceTest.MANUAL).task().id();
    f.tasks.setRepos("shop", id, List.of("order-service"), Actor.PMO);
    f.tasks.transition("shop", id, "analysis", Actor.SA);
    f.tasks.writeDoc("shop", id, "plan.md", "# Plan\n\n- T-1: sửa ở order-service\n", Actor.SA);
    String brief = RoomFlowTest.brief("Ý mới", "Rỗng | Báo lỗi | Lỗi 500");
    f.tasks.writeDoc("shop", id, "brief.md", brief, Actor.SA);
    assertThatThrownBy(() -> f.tasks.transition("shop", id, "wait_approval", Actor.SA)).hasMessageContaining("SD-14");
    assertThatThrownBy(() -> f.tasks.writeDoc("shop", id, "brief.md", brief + block("SD-04", "**SD-05.** Lệch mã."), Actor.SA))
        .hasMessageContaining("đúng một mục");
    f.tasks.writeDoc("shop", id, "brief.md", brief + block("SD-05", "**SD-05.** Ý mới."), Actor.SA);
    f.tasks.transition("shop", id, "wait_approval", Actor.SA);
    f.tasks.transition("shop", id, "ready", Actor.PMO);
    assertThat(f.projects.self("shop").issued()).containsEntry("SD", 5);
    assertThat(f.tasks.lint("shop", id)).noneMatch(i -> i.toString().contains("brief.md"));

    f.dev.start("shop", id, Actor.DEV);
    // after the approval: another entry in the brief, and the BRD bent to fit the code
    f.tasks.writeDoc("shop", id, "brief.md", brief + block("SD-01", "**SD-01.** Thôi khỏi."), Actor.SA);
    Files.writeString(order.resolve(DOC), Files.readString(order.resolve(DOC)).replace("Không ai nhắc tới", "Bỏ"));
    f.devWrote(id, Map.of("src/main/java/x/Idea.java", "package x;\nclass Idea {\n}\n"), false);
    f.dev.gate("shop", id, Actor.DEV);
    assertThat(Files.readString(order.resolve(DOC))).contains("**SD-04.** Không ai nhắc tới.\n\n**SD-05.** Ý mới.\n", "**SD-01.** Có test.")
        .doesNotContain("Bỏ", "Thôi khỏi");
    assertThat(f.history(id)).contains("mục PMO đã chốt: SD-05");
    assertThat(f.status(id)).isEqualTo(TaskStatus.IMPLEMENT);

    Files.writeString(order.resolve("docs/BRD_Y.md"), "**SD-09.** Lén.\n");
    assertThatThrownBy(() -> f.dev.gate("shop", id, Actor.DEV)).hasMessageContaining("chỉ PMO tạo file BRD");

    // the number is taken for every other ticket, even before SD-05 is merged
    String other = f.tasks.create("shop", "FEAT", "B-2", "Khác", "Khác", false, AgentServiceTest.MANUAL).task().id();
    assertThatThrownBy(() -> f.tasks.writeDoc("shop", other, "brief.md", brief + block("SD-05", "**SD-05.** Khác."), Actor.SA))
        .hasMessageContaining("SD-06");
  }

  private String request(Task t) throws Exception {
    return Files.readString(f.tasks.folder("shop", t.id()).resolve("task.md"));
  }

  private static String block(String code, String text) {
    return "\n```brd BRD_X.md " + code + "\n" + text + "\n```\n";
  }
}
