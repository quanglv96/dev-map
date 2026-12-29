package com.devmap.knowledge;

import com.devmap.config.ProjectService;
import com.devmap.config.RepoConfig;
import com.devmap.git.GitService;
import com.devmap.knowledge.KnowledgeRepository.DocEntry;
import com.devmap.knowledge.KnowledgeRepository.Suggestion;
import com.devmap.secret.SecretMasker;
import com.devmap.ticket.Brief;
import com.devmap.ticket.DevState;
import com.devmap.ticket.Level;
import com.devmap.ticket.OutputService;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskChanged;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import com.devmap.ticket.TicketGitService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * BR-44 / BR-45: the project's documents (one overview, one file per feature, taken from the tickets the PMO accepted) and the list of
 * proposed changes. Nothing here changes code: "Làm" makes a ticket, and exporting a document is a click of the PMO.
 */
@Service
public class KnowledgeService {

  private static final Pattern PROJECT_DOC = Pattern.compile("tong-quan\\.md|tinh-nang-[a-z0-9-]+\\.md");
  private static final Pattern EVIDENCE = Pattern.compile("[\\w.-]+/[\\w@./-]+\\.\\w+:\\d+(\\s*[-–]\\s*\\d+)?");
  private static final Set<String> SIZES = Set.of("nhỏ", "vừa", "lớn");
  /** Checks key: what a closed ticket means for the documents was settled. */
  static final String SETTLED = "knowledge";

  /** files: what of a finished code ticket this document talks about is in the suggestions, not here. */
  public record ProjectDoc(String name, String title, String ticket, int version, String at) {
  }

  public record Overview(List<ScanService.RepoScan> repos, List<ProjectDoc> docs, List<Suggestion> suggestions) {
  }

  /** task: the ticket made from the suggestion; fresh: false when it existed already. */
  public record Taken(Suggestion suggestion, Task task, boolean fresh) {
  }

  public record Exported(String repo, String file, String branch) {
  }

  private final TaskService tasks;
  private final ProjectService projects;
  private final TicketGitService dev;
  private final GitService git;
  private final OutputService outputs;
  private final ScanService scans;
  private final KnowledgeRepository repo;
  private final SecretMasker masker;
  private final Executor lane;

  @Autowired
  public KnowledgeService(TaskService tasks, ProjectService projects, TicketGitService dev, GitService git, OutputService outputs,
      ScanService scans, KnowledgeRepository repo, SecretMasker masker) {
    this(tasks, projects, dev, git, outputs, scans, repo, masker, Executors.newSingleThreadExecutor(r -> {
      Thread t = new Thread(r, "devmap-knowledge");
      t.setDaemon(true);
      return t;
    }));
  }

  /** lane: settles closed tickets away from the thread that closed them, which holds the ticket lock. */
  public KnowledgeService(TaskService tasks, ProjectService projects, TicketGitService dev, GitService git, OutputService outputs,
      ScanService scans, KnowledgeRepository repo, SecretMasker masker, Executor lane) {
    this.tasks = tasks;
    this.projects = projects;
    this.dev = dev;
    this.git = git;
    this.outputs = outputs;
    this.scans = scans;
    this.repo = repo;
    this.masker = masker;
    this.lane = lane;
  }

  public ScanService scans() {
    return scans;
  }

  public Overview overview(String project) {
    return new Overview(scans.coverage(project), docs(project), suggestions(project));
  }

  public List<ProjectDoc> docs(String project) {
    return repo.docs(data(project)).entrySet().stream().map(e -> new ProjectDoc(e.getKey(), e.getValue().title(), e.getValue().ticket(),
        e.getValue().version(), e.getValue().at())).toList();
  }

  public String doc(String project, String name) {
    if (!repo.docs(data(project)).containsKey(name)) {
      throw new NoSuchElementException("Dự án chưa có tài liệu " + name);
    }
    return repo.doc(data(project), name);
  }

  public List<Suggestion> suggestions(String project) {
    return repo.suggestions(data(project));
  }

  /** What is wrong with a document before it is stored: wrong references are refused, claims without one are only pointed out. */
  public String check(String project, String name, String content) {
    List<String> bad = scans.brokenRefs(project, content);
    if (!bad.isEmpty()) {
      throw new IllegalArgumentException("Dẫn chứng không đúng, sửa rồi ghi lại: " + String.join("; ", bad));
    }
    if (!PROJECT_DOC.matcher(name).matches()) {
      return "";
    }
    List<String> bare = content.lines().map(String::strip).filter(l -> l.matches("([-*]|\\d+\\.) .*|\\|.*\\|"))
        .filter(l -> !l.matches("\\|[\\s:|-]+\\|") && l.length() > 40 && !EVIDENCE.matcher(l).find()
            && !l.toLowerCase(Locale.ROOT).contains("chưa chắc")).toList();
    return bare.isEmpty() ? "" : "\n" + bare.size() + " dòng chưa dẫn repo/file:dòng và chưa gắn nhãn (chưa chắc), ví dụ: "
        + String.join(" / ", bare.stream().limit(3).map(l -> l.substring(0, Math.min(90, l.length()))).toList());
  }

  /** An agent proposes a change (BR-45); the same point is listed once, also when the PMO dropped it before. */
  public synchronized String suggest(String project, String source, String title, String problem, List<String> evidence, String benefit,
      String risk, String size) {
    if (List.of(title, problem, benefit, risk).stream().anyMatch(String::isBlank)) {
      throw new IllegalArgumentException("Đề xuất phải có tiêu đề, vấn đề, lợi ích và rủi ro");
    }
    if (!SIZES.contains(size)) {
      throw new IllegalArgumentException("Độ lớn là một trong nhỏ, vừa, lớn");
    }
    if (evidence.isEmpty() || !evidence.stream().allMatch(e -> EVIDENCE.matcher(e.strip()).matches())) {
      throw new IllegalArgumentException("Bằng chứng phải là một hay nhiều repo/đường-dẫn/File:dòng");
    }
    List<String> bad = scans.brokenRefs(project, String.join("\n", evidence));
    Set<String> known = scans.refs(project, String.join("\n", evidence));
    if (!bad.isEmpty() || known.isEmpty()) {
      throw new IllegalArgumentException("Bằng chứng không đúng: "
          + (bad.isEmpty() ? "không thuộc repo nào của dự án" : String.join("; ", bad)));
    }
    return add(project, new Suggestion(null, "code", mask(project, title), mask(project, problem),
        evidence.stream().map(String::strip).toList(), mask(project, benefit), mask(project, risk), size, "new", source, null, now()));
  }

  private String add(String project, Suggestion s) {
    List<Suggestion> all = new ArrayList<>(suggestions(project));
    for (Suggestion x : all) {
      boolean same = x.kind().equals(s.kind()) && (x.title().equalsIgnoreCase(s.title()) || s.kind().equals("code")
          && x.evidence().get(0).equals(s.evidence().get(0)));
      if (same && !x.status().equals("done")) {
        return "Đã có " + x.id() + " \"" + x.title() + "\" (" + STATUS.get(x.status()) + "), không thêm lại";
      }
    }
    String id = String.format("DX-%03d", all.stream().mapToInt(x -> Integer.parseInt(x.id().substring(3))).max().orElse(0) + 1);
    all.add(new Suggestion(id, s.kind(), s.title(), s.problem(), s.evidence(), s.benefit(), s.risk(), s.size(), s.status(),
        s.source(), null, s.at()));
    repo.saveSuggestions(data(project), all);
    tasks.changed(project, s.source());
    return "Đã thêm đề xuất " + id;
  }

  private static final Map<String, String> STATUS = Map.of("new", "đang chờ PMO", "later", "PMO để sau", "dropped", "PMO đã bỏ", "done",
      "đã thành ticket");

  /** action: do | later | drop. "do" makes one ticket however often it is pressed. */
  public synchronized Taken decide(String project, String id, String action) {
    List<Suggestion> all = new ArrayList<>(suggestions(project));
    int at = -1;
    for (int i = 0; i < all.size(); i++) {
      at = all.get(i).id().equals(id) ? i : at;
    }
    if (at < 0) {
      throw new NoSuchElementException("Không có đề xuất " + id);
    }
    Suggestion s = all.get(at);
    if (s.ticket() != null) {
      return new Taken(s, tasks.detail(project, s.ticket()).task(), false);
    }
    Suggestion next = switch (action == null ? "" : action) {
      case "later" -> s.with("later", null);
      case "drop" -> s.with("dropped", null);
      case "do" -> s.with("done", ticket(project, s).id());
      default -> throw new IllegalArgumentException("Chọn do, later hoặc drop");
    };
    all.set(at, next);
    repo.saveSuggestions(data(project), all);
    tasks.changed(project, s.source());
    return new Taken(next, next.ticket() == null ? null : tasks.detail(project, next.ticket()).task(), next.ticket() != null);
  }

  private Task ticket(String project, Suggestion s) {
    if (s.kind().equals("doc")) {
      return tasks.create(project, "MAINT", "", s.title(), s.problem() + "\n\nFile đã đổi: " + String.join(", ", s.evidence())
          + "\nĐọc bản đang có bằng get_project_doc, chỉ sửa phần bị ảnh hưởng và ghi lại đúng tên file.", false, DevState.Options.NONE,
          Level.DOC).task();
    }
    Task t = tasks.create(project, "MAINT", "", s.title(), s.problem() + "\n\nBằng chứng: " + String.join(", ", s.evidence())
        + "\nLợi ích: " + s.benefit() + "\nRủi ro: " + s.risk() + "\nĐộ lớn: " + s.size() + "\nTừ đề xuất " + s.id() + " của "
        + s.source() + ". brief.md là bản nháp: kiểm lại với code rồi viết đủ.", false, DevState.Options.NONE).task();
    tasks.writeDoc(project, t.id(), Brief.DOC, draft(s), Actor.DEVMAP);
    return t;
  }

  static String draft(Suggestion s) {
    String cell = " | ";
    return "# " + s.title() + "\n\n## 1. Tính năng này làm gì\n\n- Bản nháp từ đề xuất " + s.id() + " (" + s.source()
        + "), SA chưa kiểm lại\n- Hiện tại: " + s.problem() + "\n- Sau khi sửa: " + s.benefit() + "\n\n"
        + "## 2. Cần sửa gì\n\n| Chỗ sửa | Hiện tại | Sẽ thành | Vì sao |\n|---|---|---|---|\n| " + String.join(", ", s.evidence()) + cell
        + line(s.problem()) + cell + "SA điền" + cell + line(s.benefit()) + " |\n\n"
        + "## 3. Case cần lưu ý khi code\n\n| Mã | Case | Phải xử lý thế nào | Nếu bỏ sót | Test |\n|---|---|---|---|---|\n"
        + "| AC-1 | " + line(s.problem()) + " | | " + line(s.risk()) + " | Chờ |\n\n"
        + "## 4. Không làm và phần bị ảnh hưởng\n\nRủi ro đã nêu: " + s.risk() + "\n\n## 5. Cần bạn quyết\n\nKhông có\n";
  }

  private static String line(String text) {
    return text.replaceAll("\\s+", " ").replace("|", "\\|").strip();
  }

  /** BRD Q2: a document goes into a repo only when the PMO clicks; written to disk, not committed. */
  public synchronized Exported export(String project, String id, String name, String repoName) {
    RepoConfig rc = projects.get(project).config().repos().stream().filter(r -> r.name().equals(repoName)).findFirst()
        .orElseThrow(() -> new IllegalArgumentException("Dự án không có repo " + repoName));
    OutputService.Text text = outputs.read(project, id, name, 0);
    List<String> busy = tasks.list(project).stream().filter(t -> !t.status().isClosed() && !t.assist() && t.repos().contains(repoName)
        && dev.view(project, t.id()).repos().stream().anyMatch(r -> r.repo().equals(repoName))).map(Task::id).toList();
    if (!busy.isEmpty()) {
      throw new IllegalStateException("Repo " + repoName + " đang có code của " + busy + "; xuất sau khi ticket đó xong");
    }
    Path file = rc.dir().resolve("docs").resolve(name);
    try {
      if (Files.exists(file)) {
        String there = Files.readString(file).replace("\r\n", "\n");
        boolean ours = there.equals(text.content());
        for (int v = 1; v <= text.versions() && !ours; v++) {
          ours = there.equals(outputs.read(project, id, name, v).content());
        }
        boolean published = repo.docs(data(project)).containsKey(name) && there.equals(repo.doc(data(project), name));
        if (!ours && !published) {
          throw new IllegalStateException(repoName + "/docs/" + name + " đã có nội dung khác, DevMap không ghi đè");
        }
      }
      Files.createDirectories(file.getParent());
      Files.writeString(file, text.content());
    } catch (IOException e) {
      throw new UncheckedIOException("Không ghi được " + file, e);
    }
    tasks.note(project, id, Actor.PMO, "Xuất output/" + name + " v" + text.version() + " vào " + repoName + "/docs/ (chưa commit)");
    return new Exported(repoName, "docs/" + name, git.currentBranch(rc.dir()));
  }

  /** A ticket was closed as done: its accepted documents become the project's, its code may make some of them outdated. */
  @EventListener
  public void onTaskChanged(TaskChanged e) {
    lane.execute(() -> {
      try {
        settle(e.project(), e.taskId());
      } catch (RuntimeException ex) {
        // the ticket is closed all the same; the next change of it tries again
      }
    });
  }

  private synchronized void settle(String project, String id) {
    Task t = tasks.detail(project, id).task();
    Path data = data(project);
    if (t.status() != TaskStatus.DONE || t.checks().containsKey(SETTLED)) {
      return;
    }
    List<String> names = t.assist() ? outputs.list(project, id).stream().map(OutputService.Output::name)
        .filter(n -> PROJECT_DOC.matcher(n).matches()).toList() : affected(project, t, data);
    if (names.isEmpty()) {
      return;
    }
    tasks.check(project, id, SETTLED, "đã xử lý " + String.join(", ", names));
    for (String n : names) {
      if (t.assist()) {
        OutputService.Text text = outputs.read(project, id, n, 0);
        String title = outputs.list(project, id).stream().filter(o -> o.name().equals(n)).findFirst().orElseThrow().title();
        repo.saveDoc(data, n, new DocEntry(title, id, text.version(), now()), text.content());
        tasks.note(project, id, Actor.DEVMAP, "BR-44 " + n + " v" + text.version() + " thành tài liệu dự án");
      } else {
        Set<String> files = new TreeSet<>(changed(project, id));
        files.retainAll(scans.refs(project, repo.doc(data, n)));
        String note = add(project, new Suggestion(null, "doc", "Cập nhật " + n + " sau " + id, "Ticket " + id + " \"" + t.title()
            + "\" đã xong và đổi file mà " + n + " đang mô tả.", List.copyOf(files), "Tài liệu khớp với code đang chạy",
            "Không sửa code", "nhỏ", "new", id, null, now()));
        tasks.note(project, id, Actor.DEVMAP, "BR-44 " + n + " có thể đã cũ · " + note);
      }
    }
  }

  private List<String> affected(String project, Task t, Path data) {
    Map<String, DocEntry> docs = repo.docs(data);
    Set<String> changed = docs.isEmpty() ? Set.of() : changed(project, t.id());
    return changed.isEmpty() ? List.of() : docs.keySet().stream().filter(n -> scans.refs(project, repo.doc(data, n)).stream()
        .anyMatch(changed::contains)).toList();
  }

  private Set<String> changed(String project, String id) {
    Set<String> out = new TreeSet<>();
    dev.view(project, id).repos().forEach(r -> r.files().forEach(f -> out.add(r.repo() + "/" + f)));
    return out;
  }

  private String mask(String project, String text) {
    return masker.mask(text.strip(), projects.get(project).config().secrets()).text();
  }

  private static String now() {
    return LocalDateTime.now().format(ScanService.TIME);
  }

  private Path data(String project) {
    return Path.of(projects.get(project).dataDir());
  }
}
