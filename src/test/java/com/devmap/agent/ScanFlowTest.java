package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.knowledge.ScanService.Module;
import com.devmap.ticket.Brief;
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

/** BRD phase 6: scan a sample project, write its documents, turn a proposal into a code ticket (BR-42 → BR-45). */
class ScanFlowTest {

  private static final String DIR = "src/main/java/com/shop/order/service";
  private static final String FILE = DIR + "/OrderService.java";
  private static final String REF = "order-service/" + FILE + ":5";

  @TempDir
  Path tmp;

  private final RoomFlowTest f = new RoomFlowTest();

  @BeforeEach
  void setUp() throws Exception {
    f.tmp = tmp;
    f.setUp();
  }

  private String assist(String code, Level level, String request) {
    return f.tasks.create("shop", "MAINT", code, "", request, false, DevState.Options.NONE, level).task().id();
  }

  private Task task(String id) {
    return f.tasks.detail("shop", id).task();
  }

  private Module module(String dir) {
    return f.knowledge.scans().coverage("shop").stream().filter(r -> r.repo().equals("order-service")).findFirst().orElseThrow()
        .modules().stream().filter(m -> m.dir().equals(dir)).findFirst().orElseThrow();
  }

  private String open(AgentProvider.Call c, String file) {
    return f.tool(c, "get_snippet", Map.of("repo", "order-service", "file", file, "from", 1, "to", 20));
  }

  private String done(AgentProvider.Call c, String dir) {
    return f.tool(c, "scan_module_done", Map.of("repo", "order-service", "module", dir, "summary", "Tạo và đọc đơn"));
  }

  @Test
  @DisplayName("BR-43: a scan reads module by module, writes down commit, read and unread; the next one reads only the change")
  void scanKeepsWhatWasRead() throws Exception {
    String id = assist("K-SCAN", Level.SCAN, "Quét dự án");
    f.fake.scripts.add(c -> {
      assertThat(f.tool(c, "scan_plan", Map.of())).contains("order-service", DIR, "chưa đọc", "OrderService.java")
          .doesNotContain("src/test");
      assertThat(done(c, DIR)).startsWith("ERR").contains("chưa mở file nào"); // the agent's word is not enough
      open(c, FILE);
      assertThat(done(c, DIR)).contains("Đã ghi");
      assertThat(done(c, "khong/co")).startsWith("ERR");
      return "Đã đọc một module, còn lại chưa đọc";
    });
    f.agents.analyzeNew("shop", id);
    assertThat(task(id).status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
    String head = f.git.resolveBranch(f.repos.resolve("order-service"), "test");
    assertThat(f.outputs.read("shop", id, "pham-vi-quet.md", 0).content()).contains(head.substring(0, 10))
        .containsSubsequence("## Phần đã đọc", DIR, "Tạo và đọc đơn", "## Phần chưa đọc", "OrderController.java");
    assertThat(module(DIR).state()).isIn("read", "partial");
    assertThat(module(DIR).unread()).doesNotContain(FILE);
    f.agents.transition("shop", id, "done");

    Path repo = f.repos.resolve("order-service");
    String branch = f.git.currentBranch(repo);
    f.git.run(repo, "checkout", "-q", "test");
    Files.writeString(repo.resolve(FILE), Files.readString(repo.resolve(FILE)) + "\n// đổi\n");
    f.git.run(repo, "commit", "-qam", "change");
    f.git.run(repo, "checkout", "-q", branch);
    String next = assist("K-SCAN2", Level.SCAN, "Quét tiếp");
    f.fake.scripts.add(c -> {
      assertThat(f.tool(c, "scan_plan", Map.of())).contains(DIR + " · đã đổi từ lần đọc trước");
      assertThat(module(DIR).unread()).contains(FILE);
      open(c, FILE);
      done(c, DIR);
      assertThat(f.tool(c, "scan_plan", Map.of())).doesNotContain(DIR + " · đã đổi");
      return "ok";
    });
    f.agents.analyzeNew("shop", next);
    assertThat(module(DIR).unread()).doesNotContain(FILE);
  }

  private static String feature(String line) {
    return "# Đơn hàng\n\n## 1. Tính năng này làm gì\n\n- Tạo đơn và gọi thanh toán ngay sau đó (" + line + ")\n"
        + "- Đơn được giữ lại khi dịch vụ thanh toán lỗi (chưa chắc)\n";
  }

  private String document(String code) {
    String id = assist(code, Level.DOC, "Viết tài liệu dự án");
    f.fake.scripts.add(c -> {
      f.tool(c, "write_output", Map.of("name", "tong-quan.md", "content", "# Tổng quan\n\n- Đơn hàng: tinh-nang-don-hang.md"));
      assertThat(f.tool(c, "write_output", Map.of("name", "tinh-nang-don-hang.md", "content",
          feature("order-service/" + DIR + "/Missing.java:3")))).startsWith("ERR").contains("không có file này");
      assertThat(f.tool(c, "write_output", Map.of("name", "tinh-nang-don-hang.md", "content",
          feature("order-service/" + FILE + ":99999")))).startsWith("ERR").contains("dòng");
      assertThat(f.tool(c, "write_output", Map.of("name", "tinh-nang-don-hang.md", "content", feature("không có dẫn chứng"))))
          .contains("1 dòng chưa dẫn");
      assertThat(f.tool(c, "write_output", Map.of("name", "tinh-nang-don-hang.md", "content", feature(REF))))
          .contains("Đã ghi").doesNotContain("chưa dẫn");
      return "Đã viết";
    });
    f.agents.analyzeNew("shop", id);
    assertThat(f.knowledge.docs("shop")).isEmpty(); // nothing before the PMO accepts
    f.agents.transition("shop", id, "done");
    return id;
  }

  @Test
  @DisplayName("BR-44: references are checked, accepted documents become the project's, a finished code ticket proposes an update")
  void documentsFollowTheCode() throws Exception {
    String id = document("K-DOC");
    assertThat(f.knowledge.docs("shop")).extracting(d -> d.name()).containsExactly("tinh-nang-don-hang.md", "tong-quan.md");
    assertThat(f.knowledge.doc("shop", "tinh-nang-don-hang.md")).contains(REF);
    assertThat(f.history(id)).contains("thành tài liệu dự án");

    String code = f.implementing("K-CODE");
    f.fake.scripts.add(c -> {
      assertThat(f.tool(c, "get_project_doc", Map.of("name", "tinh-nang-don-hang.md"))).contains(REF);
      String text;
      try {
        text = Files.readString(f.repos.resolve("order-service").resolve(FILE)).replace("\r\n", "\n");
      } catch (java.io.IOException e) {
        throw new java.io.UncheckedIOException(e);
      }
      return f.tool(c, "write_file", Map.of("repo", "order-service", "path", FILE, "content", text + "\n// phí\n"));
    });
    f.agents.implement("shop", code);
    f.tasks.forceStatus("shop", code, "done", "đã xong ngoài DevMap", Actor.PMO);
    assertThat(f.knowledge.suggestions("shop")).singleElement().satisfies(s -> {
      assertThat(s.kind()).isEqualTo("doc");
      assertThat(s.title()).contains("tinh-nang-don-hang.md", code);
      assertThat(s.evidence()).containsExactly("order-service/" + FILE);
    });
    f.tasks.changed("shop", code);
    assertThat(f.knowledge.suggestions("shop")).hasSize(1);
    var taken = f.knowledge.decide("shop", "DX-001", "do");
    assertThat(taken.task().assist()).isTrue();
    assertThat(Level.of(taken.task())).isEqualTo(Level.DOC);
  }

  private static Map<String, Object> proposal(String title, String evidence) {
    return Map.of("title", title, "problem", "Hai người gửi cùng lúc thì tạo hai đơn", "evidence", List.of(evidence), "benefit",
        "Không còn đơn trùng", "risk", "Khách bấm lại phải đợi", "size", "nhỏ");
  }

  @Test
  @DisplayName("BR-45: a proposal needs real evidence, is listed once; Làm makes one code ticket with a draft brief, no code is touched")
  void proposalBecomesATicket() throws Exception {
    String id = assist("K-SUG", Level.SCAN, "Quét dự án");
    f.fake.scripts.add(c -> {
      assertThat(f.tool(c, "suggest_change", proposal("Chặn đơn trùng", "OrderService"))).startsWith("ERR");
      assertThat(f.tool(c, "suggest_change", proposal("Chặn đơn trùng", "order-service/a/Khong.java:1"))).startsWith("ERR");
      assertThat(f.tool(c, "suggest_change", proposal("Chặn đơn trùng", REF))).contains("DX-001");
      assertThat(f.tool(c, "suggest_change", proposal("chặn đơn trùng", REF))).contains("Đã có DX-001");
      assertThat(f.tool(c, "suggest_change", proposal("Tách hàm dài", "order-service/" + FILE + ":7"))).contains("DX-002");
      f.tool(c, "write_output", Map.of("name", "tong-quan.md", "content", "# Tổng quan\n\nBa service."));
      return "ok";
    });
    f.agents.analyzeNew("shop", id);
    String before = f.git.run(f.repos.resolve("order-service"), "status", "--porcelain").output();

    assertThat(f.knowledge.decide("shop", "DX-002", "later").suggestion().status()).isEqualTo("later");
    assertThat(f.knowledge.decide("shop", "DX-002", "drop").suggestion().status()).isEqualTo("dropped");
    var taken = f.knowledge.decide("shop", "DX-001", "do");
    var again = f.knowledge.decide("shop", "DX-001", "do");
    assertThat(taken.fresh()).isTrue();
    assertThat(again.fresh()).isFalse();
    assertThat(again.task().id()).isEqualTo(taken.task().id());
    String made = taken.task().id();
    assertThat(task(made).assist()).isFalse();
    assertThat(task(made).status()).isEqualTo(TaskStatus.NEW);
    String brief = f.tasks.readDoc("shop", made, Brief.DOC).content();
    assertThat(brief).contains("Bản nháp từ đề xuất DX-001", REF, "AC-1");
    assertThat(Brief.incomplete(brief)).contains("AC-1"); // a draft cannot go to the PMO as it is
    assertThat(f.git.run(f.repos.resolve("order-service"), "status", "--porcelain").output()).isEqualTo(before);

    f.fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("Bản nháp từ đề xuất DX-001");
      assertThat(f.tool(c, "suggest_change", proposal("Khác", REF))).startsWith("ERR").contains("ticket Tài liệu hoặc Quét");
      return "SA phân tích";
    });
    f.agents.analyzeNew("shop", made);
    assertThat(task(made).status()).isEqualTo(TaskStatus.ANALYSIS);
  }

  @Test
  @DisplayName("BR-42 / Q2: a document goes to the repo only on the PMO's click, never over another text or under a ticket's code")
  void exportToTheRepo() throws Exception {
    String id = document("K-EXP");
    Path file = f.repos.resolve("order-service/docs/tong-quan.md");
    assertThat(file).doesNotExist();
    f.knowledge.export("shop", id, "tong-quan.md", "order-service");
    f.knowledge.export("shop", id, "tong-quan.md", "order-service"); // the same text again is fine
    assertThat(Files.readString(file)).startsWith("# Tổng quan");
    assertThat(f.history(id)).contains("order-service/docs/ (chưa commit)");
    Files.writeString(file, "# Của người khác\n");
    assertThatThrownBy(() -> f.knowledge.export("shop", id, "tong-quan.md", "order-service")).hasMessageContaining("không ghi đè");
    assertThat(Files.readString(file)).isEqualTo("# Của người khác\n");
    Files.delete(file);
    String code = f.implementing("K-BUSY");
    assertThat(task(code).riskLevel()).isNotNull().isInstanceOf(RiskLevel.class);
    f.dev.start("shop", code, Actor.DEV);
    assertThatThrownBy(() -> f.knowledge.export("shop", id, "tong-quan.md", "order-service")).hasMessageContaining(code);
  }
}
