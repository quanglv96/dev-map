package com.devmap.self;

import com.devmap.config.ProjectService;
import com.devmap.config.RepoConfig;
import com.devmap.config.SelfConfig;
import com.devmap.git.GitService;
import com.devmap.rule.Brd;
import com.devmap.self.BrdRepository.Data;
import com.devmap.self.BrdRepository.Said;
import com.devmap.sync.SyncService;
import com.devmap.ticket.DevState;
import com.devmap.ticket.DocFormat;
import com.devmap.ticket.Level;
import com.devmap.ticket.OutputService;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskChanged;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * SD-10 → SD-13: every requirement of docs/BRD*.md against the code on the base branch. Reading, linking tests and deciding PASS / FAIL is
 * code; an agent only tells UNCHECKED, MISSING and DRIFT apart, in a ticket the PMO starts, and nothing it says can become PASS.
 */
@Service
public class BrdService {

  /** result: passed | failed | skipped | off (disabled in the source) | none (did not run on this code). */
  public record TestRef(String name, String title, String file, int line, String result) {
  }

  /** state: PASS, FAIL, UNCHECKED, MISSING, DRIFT. code: "path:line" that names the requirement, or where it differs (DRIFT). */
  public record Row(String code, String file, int line, String text, String state, String why, List<TestRef> tests, List<String> evidence,
      Said confirmed) {
  }

  /** testedAt: when the tests that count ran, null = not on this code. toReview: rows an agent could tell more about. */
  public record Overview(String commit, String testedAt, List<Row> rows, int toReview, String reviewTicket) {
  }

  private static final Logger LOG = LoggerFactory.getLogger(BrdService.class);
  private static final int PER_REVIEW = 40;
  private static final int SHOWN = 8;
  /** Checks keys of the review ticket: its codes, then that its answer was read. */
  private static final String REVIEW = "brd_review";
  private static final String READ = "brd_read";
  private static final String OUTPUT = "doi-chieu-brd.md";
  private static final Pattern PLACE = Pattern.compile("[\\w./-]+\\.\\w+:\\d+");
  private static final Map<String, String> STATES = Map.of("chua kiem", "UNCHECKED", "thieu", "MISSING", "lech", "DRIFT");

  /** Everything read from one commit. blobs: path → content hash; named: code → places in src/main. */
  private record Code(String commit, String tree, List<Brd.Item> items, Map<String, List<BrdTests.Test>> tests,
      Map<String, List<String>> named, Map<String, String> blobs) {
  }

  private final ProjectService projects;
  private final TaskService tasks;
  private final OutputService outputs;
  private final GitService git;
  private final SyncService sync;
  private final BrdRepository repo;
  private final TestEvidence evidence;
  private volatile Code read;

  public BrdService(ProjectService projects, TaskService tasks, OutputService outputs, GitService git, SyncService sync, BrdRepository repo,
      TestEvidence evidence) {
    this.projects = projects;
    this.tasks = tasks;
    this.outputs = outputs;
    this.git = git;
    this.sync = sync;
    this.repo = repo;
    this.evidence = evidence;
  }

  // ---------------------------------------------------------------- the table

  /** fetch: "Chạy lại đối chiếu". No agent, no test run. */
  public Overview overview(boolean fetch) {
    String self = required();
    RepoConfig r = repo(self);
    if (fetch) {
      String error = git.fetch(r.dir());
      if (error != null) {
        throw new IllegalArgumentException("Không lấy được code mới: " + error);
      }
    }
    Code c = code(self);
    TestEvidence.Run run = evidence.of(git, r.dir(), c.tree());
    Data said = repo.read(data(self));
    List<Row> rows = c.items().stream().map(i -> row(i, c, run, said)).toList();
    return new Overview(c.commit(), run == null ? null : run.at(), rows, toReview(rows, c, said).size(), openReview(self));
  }

  private Row row(Brd.Item i, Code c, TestEvidence.Run run, Data said) {
    List<TestRef> tests = c.tests().getOrDefault(i.code(), List.of()).stream().map(t -> new TestRef(t.key(), t.title(), t.file(), t.line(),
        t.off() ? "off" : run == null ? "none" : run.results().getOrDefault(t.key(), "none"))).toList();
    List<String> named = c.named().getOrDefault(i.code(), List.of());
    Said judged = said.judged().get(i.code());
    boolean current = judged != null && judged.mark().equals(mark(i, c, judged.code()));
    Said confirmed = said.confirmed().get(i.code());
    String state;
    String why;
    List<String> places = named;
    if (tests.stream().anyMatch(t -> t.result().equals("failed"))) {
      state = "FAIL";
      why = "Có test không đạt";
    } else if (current && judged.state().equals("DRIFT")) {
      state = "DRIFT";
      why = judged.note();
      places = judged.code();
    } else if (!tests.isEmpty() && tests.stream().allMatch(t -> t.result().equals("passed"))) {
      state = "PASS";
      why = tests.size() + " test đạt lúc " + run.at();
    } else if (confirmed != null && confirmed.mark().equals(mark(i, c, List.of()))) {
      state = "PASS";
      why = "PMO xác nhận " + confirmed.at() + " ở " + confirmed.commit().substring(0, 8) + ": " + confirmed.note();
    } else if (!tests.isEmpty()) {
      state = "UNCHECKED";
      why = tests.stream().anyMatch(t -> t.result().equals("off") || t.result().equals("skipped")) ? "Có test bị tắt hoặc bị bỏ qua"
          : run == null ? "Code đã đổi sau lần chạy test cuối, hoặc chưa chạy lần nào" : "Test chưa chạy ở lần kiểm cuối";
    } else if (current) {
      state = judged.state();
      why = judged.note();
      places = judged.code().isEmpty() ? named : judged.code();
    } else {
      state = named.isEmpty() ? "MISSING" : "UNCHECKED";
      why = named.isEmpty() ? "Không test hay code nào nhắc mã này (chưa chắc: AI chưa xem)" : "Có code nhắc mã này nhưng không có test";
    }
    if (state.equals("UNCHECKED") && confirmed != null) {
      why += ". PMO từng xác nhận " + confirmed.at() + " ở " + confirmed.commit().substring(0, 8) + ", code liên quan đã đổi";
    }
    return new Row(i.code(), i.file(), i.line(), i.text(), state, why, tests, places.stream().limit(SHOWN).toList(), confirmed);
  }

  /** What a statement about the requirement rests on: its words and the files that name it, else all of src/main. */
  private static String mark(Brd.Item i, Code c, List<String> also) {
    Set<String> files = new TreeSet<>();
    c.named().getOrDefault(i.code(), List.of()).forEach(p -> files.add(path(p)));
    if (also != null) {
      also.forEach(p -> files.add(path(p)));
    }
    c.tests().getOrDefault(i.code(), List.of()).forEach(t -> files.add(t.file()));
    Collection<String> on = files.stream().anyMatch(f -> f.startsWith("src/main/")) ? files
        : c.blobs().keySet().stream().filter(f -> f.startsWith("src/main/")).toList();
    StringBuilder text = new StringBuilder(i.text());
    on.forEach(f -> text.append('\n').append(f).append(' ').append(c.blobs().get(f)));
    return DocFormat.hash(text.toString());
  }

  private static String path(String place) {
    return place.substring(0, place.lastIndexOf(':'));
  }

  private synchronized Code code(String self) {
    RepoConfig r = repo(self);
    String commit = git.resolveBranch(r.dir(), r.baseBranch());
    if (commit == null) {
      throw new IllegalArgumentException("Không thấy nhánh " + r.baseBranch());
    }
    Code known = read;
    if (known != null && known.commit().equals(commit)) {
      return known;
    }
    Map<String, String> blobs = git.blobs(r.dir(), commit);
    Map<String, String> docs = docs(r.dir(), commit, blobs.keySet());
    List<Brd.Item> items = docs.entrySet().stream().flatMap(d -> Brd.items(d.getKey(), d.getValue()).stream()).toList();
    Set<String> codes = new TreeSet<>(items.stream().map(Brd.Item::code).toList());
    Map<String, List<String>> named = new TreeMap<>();
    Set<String> testFiles = new TreeSet<>();
    for (String hit : git.grep(r.dir(), commit, "(BR|SYNC|SD|SELF)[-_]?[0-9][0-9]", "src")) { // path:line:text
      String[] p = hit.split(":", 3);
      if (p.length < 3) {
        continue;
      }
      if (p[0].startsWith("src/test/")) {
        testFiles.add(p[0]);
      } else {
        Brd.mentions(p[2]).stream().filter(codes::contains).forEach(x -> named.computeIfAbsent(x, k -> new ArrayList<>())
            .add(p[0] + ":" + p[1]));
      }
    }
    Map<String, List<BrdTests.Test>> tests = new TreeMap<>();
    for (String f : testFiles) {
      if (f.matches(".*(\\.java|\\.test\\.m?js)")) {
        BrdTests.of(f, git.show(r.dir(), commit, f)).forEach(t -> t.codes().stream().filter(codes::contains)
            .forEach(x -> tests.computeIfAbsent(x, k -> new ArrayList<>()).add(t)));
      }
    }
    if (!sync.readOnly(self)) { // SD-14: a code taken out of the BRD later stays used
      SelfConfig cfg = projects.self(self);
      Map<String, Integer> top = Brd.top(docs, cfg.issued());
      if (!top.equals(cfg.issued())) {
        projects.saveSelf(self, cfg.withIssued(top));
      }
    }
    read = new Code(commit, git.tree(r.dir(), commit), items, tests, named, blobs);
    return read;
  }

  private Map<String, String> docs(Path dir, String commit, Collection<String> files) {
    Map<String, String> out = new TreeMap<>();
    files.stream().filter(f -> Brd.FILE.matcher(f).matches()).forEach(f -> out.put(f, git.show(dir, commit, f)));
    return out;
  }

  // ---------------------------------------------------------------- the PMO's word

  public void confirm(String code, String note) {
    String self = writable();
    if (note == null || note.isBlank()) {
      throw new IllegalArgumentException("Ghi đã kiểm bằng cách nào");
    }
    Code c = code(self);
    Brd.Item i = item(c, code);
    change(self, d -> d.confirmed().put(code, new Said(LocalDate.now().toString(), c.commit(), mark(i, c, List.of()),
        note.strip(), null, null, null)));
  }

  public void unconfirm(String code) {
    change(writable(), d -> d.confirmed().remove(code));
  }

  /**
   * SD-13: how the PMO wants the row settled. code: the code follows the BRD; brd: the BRD follows the code (the ticket's brief proposes
   * the words, gate 1 approves them, DevMap writes them); test: only a test is missing.
   */
  public Task ticket(String code, String how) {
    String self = writable();
    Row r = overview(false).rows().stream().filter(x -> x.code().equals(code)).findFirst()
        .orElseThrow(() -> new IllegalArgumentException("BRD không có " + code));
    String facts = "\n\nYêu cầu (" + r.file() + ":" + r.line() + "):\n\n" + r.text() + "\n\nHiện tại: " + r.why()
        + (r.evidence().isEmpty() ? "" : "\nCode: " + String.join(", ", r.evidence()));
    return switch (how == null ? "" : how) {
      case "code" -> create(self, r.state().equals("MISSING") ? "FEAT" : "BUG", code + ": sửa code theo BRD",
          "Sửa code cho đúng " + code + ". Không sửa BRD." + facts);
      case "brd" -> create(self, "MAINT", code + ": sửa BRD theo code đang chạy", "Đề xuất sửa mục " + code + " trong " + r.file()
          + " cho đúng cách code đang làm. Không sửa code. brief.md phải có khối ```brd với nội dung mới của mục." + facts);
      case "test" -> create(self, "MAINT", code + ": viết test", "Viết test mang mã " + code
          + " trong tên hoặc @DisplayName, kiểm đúng yêu cầu. Code sai so với yêu cầu thì báo, không sửa BRD." + facts);
      default -> throw new IllegalArgumentException("Chọn code, brd hoặc test");
    };
  }

  private Task create(String self, String type, String title, String text) {
    return tasks.create(self, type, "", title, text, false, DevState.Options.NONE).task();
  }

  // ---------------------------------------------------------------- the agent's part (SD-12)

  /** No test, and nothing valid said about it yet. */
  private static List<Row> toReview(List<Row> rows, Code c, Data said) {
    Map<String, Brd.Item> items = new LinkedHashMap<>();
    c.items().forEach(i -> items.put(i.code(), i));
    return rows.stream().filter(r -> r.tests().isEmpty() && !r.state().equals("PASS")).filter(r -> {
      Said j = said.judged().get(r.code());
      return j == null || !j.mark().equals(mark(items.get(r.code()), c, j.code()));
    }).toList();
  }

  private String openReview(String self) {
    return tasks.list(self).stream().filter(t -> t.checks().containsKey(REVIEW) && !t.status().isClosed()).map(Task::id).findFirst()
        .orElse(null);
  }

  /** The PMO's click: a document ticket with the rows still open, so its cost, its stop and its approval are those of any ticket. */
  public Task review() {
    String self = writable();
    if (openReview(self) != null) {
      throw new IllegalArgumentException("Đang có ticket đối chiếu " + openReview(self));
    }
    Code c = code(self);
    List<Row> rows = toReview(overview(false).rows(), c, repo.read(data(self))).stream().limit(PER_REVIEW).toList();
    if (rows.isEmpty()) {
      throw new IllegalArgumentException("Không còn mục nào cần AI xem");
    }
    StringBuilder text = new StringBuilder("Với từng yêu cầu dưới đây, tìm trong code của devmap xem nó đã được làm chưa và ghi `" + OUTPUT
        + "` gồm đúng một bảng:\n\n| Mã | Kết luận | Code | Vì sao |\n|---|---|---|---|\n\n"
        + "Kết luận chỉ nhận ba giá trị:\n- Chưa kiểm: có code làm việc này, chỉ thiếu test.\n- Thiếu: không tìm thấy code làm việc này.\n"
        + "- Lệch: code làm khác yêu cầu; cột Code bắt buộc có `repo/đường-dẫn:dòng`, cột Vì sao nói yêu cầu ghi gì và code làm gì.\n\n"
        + "Không dùng kết luận Đạt: chỉ test hoặc PMO quyết định điều đó. Không sửa BRD, không đề xuất sửa ở đây. Mỗi mã một dòng.\n");
    rows.forEach(r -> text.append("\n### ").append(r.code()).append(" (").append(r.file()).append(':').append(r.line()).append(")\n")
        .append(r.text()).append('\n').append(r.evidence().isEmpty() ? "" : "Code nhắc mã này: " + String.join(", ", r.evidence()) + "\n"));
    Task t = tasks.create(self, "MAINT", "", "Đối chiếu BRD: " + rows.size() + " mục", text.toString(), false, DevState.Options.NONE,
        Level.DOC).task();
    return tasks.check(self, t.id(), REVIEW, String.join(" ", rows.stream().map(Row::code).toList()), Actor.PMO);
  }

  /** The PMO approved the document of a review ticket: its table is read, once. */
  @EventListener
  public void onTaskChanged(TaskChanged e) {
    if (e.taskId() == null || projects.self(e.project()) == null) {
      return;
    }
    try {
      Task t = tasks.detail(e.project(), e.taskId()).task();
      if (t.status() == TaskStatus.DONE && t.checks().containsKey(REVIEW) && !t.checks().containsKey(READ)) {
        int n = take(e.project(), t);
        tasks.check(e.project(), t.id(), READ, n + " mục", Actor.DEVMAP);
      }
    } catch (RuntimeException ex) {
      LOG.warn("Không đọc được kết quả đối chiếu {}: {}", e.taskId(), ex.toString());
    }
  }

  private int take(String self, Task t) {
    Set<String> asked = Set.of(t.checks().get(REVIEW).split(" "));
    Code c = code(self);
    String repoName = repo(self).name() + "/";
    Map<String, Said> found = new TreeMap<>();
    for (String line : outputs.read(self, t.id(), OUTPUT, 0).content().lines().filter(l -> l.startsWith("|")).toList()) {
      String[] w = line.replace("\\|", "¦").split("\\|");
      String code = w.length < 5 ? "" : w[1].replaceAll("[*`\\s]", "");
      String state = w.length < 5 ? null : STATES.get(DocFormat.fold(w[2].replaceAll("[*`]", "")));
      if (state == null || !asked.contains(code)) { // heading, a code nobody asked about, or "Đạt"
        continue;
      }
      List<String> places = new ArrayList<>();
      Matcher m = PLACE.matcher(w[3]);
      while (m.find()) {
        String p = m.group().startsWith(repoName) ? m.group().substring(repoName.length()) : m.group();
        if (c.blobs().containsKey(path(p))) {
          places.add(p);
        }
      }
      String note = w[4].replace("¦", "|").strip();
      if (state.equals("DRIFT") && places.isEmpty()) {
        state = "UNCHECKED"; // SD-11: a difference nobody can look at is none
        note = "AI nói lệch nhưng không chỉ ra được chỗ trong code: " + note;
      }
      Brd.Item i = c.items().stream().filter(x -> x.code().equals(code)).findFirst().orElse(null);
      if (i != null) {
        found.put(code, new Said(LocalDate.now().toString(), c.commit(), mark(i, c, places), note, state, places, t.id()));
      }
    }
    if (!found.isEmpty()) {
      change(self, d -> d.judged().putAll(found));
    }
    return found.size();
  }

  // ---------------------------------------------------------------- helpers

  private synchronized void change(String self, java.util.function.Consumer<Data> by) {
    Data d = repo.read(data(self));
    by.accept(d);
    repo.write(data(self), d);
  }

  private static Brd.Item item(Code c, String code) {
    return c.items().stream().filter(i -> i.code().equals(code)).findFirst()
        .orElseThrow(() -> new IllegalArgumentException("BRD không có " + code));
  }

  private String required() {
    String self = projects.selfProject();
    if (self == null) {
      throw new IllegalArgumentException("Chưa đăng ký devmap làm dự án");
    }
    return self;
  }

  private String writable() {
    String self = required();
    if (sync.readOnly(self)) {
      throw new IllegalArgumentException(sync.whyReadOnly(self));
    }
    return self;
  }

  private RepoConfig repo(String self) {
    return projects.get(self).config().repos().get(0);
  }

  private Path data(String self) {
    return Path.of(projects.get(self).dataDir());
  }
}
