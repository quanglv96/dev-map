package com.devmap.ticket;

import com.devmap.config.Project;
import com.devmap.config.RepoConfig;
import com.devmap.git.GitService;
import com.devmap.rule.QualityGate;
import com.devmap.rule.RuleService;
import com.devmap.rule.RuleService.ScopeReport;
import com.devmap.secret.SecretFiles;
import com.devmap.ticket.DevState.RepoWork;
import com.devmap.ticket.TaskRepository.Stored;
import com.devmap.ticket.TaskService.Actor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * Dev side of a ticket (FR-24, FR-26, FR-27, FR-30 → FR-32): the ticket branch checked out in each service repo itself (PMO
 * decision, no worktree copies), base branch pulled first, commits carrying the ticket code within the allowed scope, the
 * quality gate, and the push only the PMO can confirm. Works the same whether the PMO clicks (Phase 4) or the Dev agent calls it
 * (Phase 5).
 */
@Service
public class TicketGitService {

  /** One repo of the ticket as shown before commit and push. */
  public record RepoView(String repo, String branch, String baseBranch, String baseCommit, String head, List<String> commits,
      List<String> files, List<String> uncommitted, boolean gatePassed, String pushedHead, String worktree) {
  }

  public record View(List<RepoView> repos, List<String> protectedBranches, boolean direct) {
  }

  /** Files of an uncommitted change that need the PMO (FR-32) or can never be committed (FR-34). */
  public record ScopeCheck(String repo, List<String> files, ScopeReport scope, List<String> secrets, List<String> needApproval) {
  }

  /** Published after base branches were pulled: the graph updates by git diff (FR-21, D-21). */
  public record BasePulled(String project) {
  }

  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

  private final TaskService tasks;
  private final TaskRepository repo;
  private final GitService git;
  private final RuleService rules;
  private final ApplicationEventPublisher events;

  public TicketGitService(TaskService tasks, TaskRepository repo, GitService git, RuleService rules, ApplicationEventPublisher events) {
    this.tasks = tasks;
    this.repo = repo;
    this.git = git;
    this.rules = rules;
    this.events = events;
  }

  /**
   * FR-24: fetch, check out and fast-forward the base branch, check out the ticket branch in every service repo and merge the
   * newest base branch into it, then
   * Ready → In dev. Refuses a protected ticket branch and a repo with uncommitted changes.
   */
  // ponytail: one lock for all git work; per-ticket locks when parallel agents (NFR-12) make it a bottleneck
  public synchronized View start(String project, String id, Actor actor) {
    Stored s = tasks.stored(project, id);
    Task t = s.task();
    if (t.status() != TaskStatus.READY && t.status() != TaskStatus.IMPLEMENT && t.status() != TaskStatus.VERIFY) {
      throw new IllegalArgumentException("Chỉ bắt đầu triển khai được khi ticket Sẵn sàng hoặc đang triển khai");
    }
    if (t.repos().isEmpty()) {
      throw new IllegalArgumentException("Ticket chưa có repo nào; chọn repo ở cột phải");
    }
    if (t.status() == TaskStatus.READY) {
      requireFreeToStart(project, s);
    }
    DevState dev = tasks.devState(project, s);
    if (!dev.direct() && rules.isProtected(project, t.branch())) {
      throw new IllegalArgumentException("Branch " + t.branch() + " là branch được bảo vệ, không làm trên đó được");
    }
    Project p = tasks.project(project);
    for (String name : t.repos()) {
      RepoConfig rc = repoConfig(p, name);
      Path main = rc.dir();
      String fetchError = git.fetch(main);
      String base = git.resolveBranch(main, rc.baseBranch());
      if (base == null) {
        throw new IllegalStateException(name + ": không có nhánh nền " + rc.baseBranch());
      }
      String target = dev.direct() ? rc.baseBranch() : t.branch();
      RepoWork w = dev.repo(name);
      String moved = dropOldWorktree(id, name, main, w);
      // always from the main branch: check it out and pull it first, then (create and) switch to the ticket branch
      checkoutInRepo(project, id, name, main, rc.baseBranch(), base);
      git.fastForward(main, base);
      checkoutInRepo(project, id, name, main, target, base);
      git.merge(main, base); // no-op for a new branch; brings an existing ticket branch up to date
      String path = main.toString().replace('\\', '/');
      w = w == null ? new RepoWork(name, path, target, rc.baseBranch(), null, null, null, null)
          : new RepoWork(name, path, w.branch(), w.baseBranch(), w.baseCommit(), w.gateHead(), w.pushedHead(), w.pulledAt());
      dev = dev.with(w.withBase(base, now()));
      repo.writeDevState(s.folder(), dev); // per repo: a later repo failing must not leave this one pointing at a removed worktree
      if (moved != null) {
        git.applyStash(main, moved);
        tasks.history(s, actor, name, null, name + ": chuyển thay đổi chưa commit từ worktree cũ " + w.worktree()
            + " vào repo service (stash " + moved.substring(0, 8) + ")");
      }
      tasks.history(s, actor, name, "pull nhánh nền trước khi làm (AIR-04)",
          name + ": checkout và pull nhánh nền " + rc.baseBranch() + " @" + base.substring(0, 8) + ", rồi chuyển sang " + target
          + (fetchError == null ? "" : " (fetch lỗi, dùng dữ liệu đã có: " + fetchError + ")"));
    }
    repo.writeDevState(s.folder(), dev);
    if (t.status() == TaskStatus.READY) {
      tasks.transition(project, id, TaskStatus.IMPLEMENT.code(), actor);
    }
    writeChanges(project, id);
    events.publishEvent(new BasePulled(project));
    tasks.changed(project, id);
    return view(project, id);
  }

  /**
   * FR-108 depends_on / file_overlap (AC-59): a READY ticket does not enter IMPLEMENT while a ticket it depends on is not Done, or
   * while it touches the same files as an open ticket in implement/verify/wait_confirm until the PMO chose which goes first.
   */
  private void requireFreeToStart(String project, Stored s) {
    Task t = s.task();
    if (!t.flags().dependsOn().isEmpty()) {
      throw new IllegalStateException("Chờ " + t.flags().dependsOn() + " xong trước (phụ thuộc)");
    }
    if (!t.flags().fileOverlap().isEmpty()) {
      throw new IllegalStateException("Chạm cùng file với " + t.flags().fileOverlap() + ": chờ PMO chọn task làm trước");
    }
    Set<String> mine = touched(project, t.id());
    List<String> others = new ArrayList<>();
    Set<String> shared = new java.util.TreeSet<>();
    for (Task o : tasks.list(project)) {
      if (o.id().equals(t.id()) || !(o.status() == TaskStatus.IMPLEMENT || o.status() == TaskStatus.VERIFY
          || o.status() == TaskStatus.WAIT_CONFIRM) || o.repos().stream().noneMatch(t.repos()::contains)) {
        continue;
      }
      Set<String> theirs = touched(project, o.id());
      theirs.retainAll(mine);
      if (!theirs.isEmpty()) {
        others.add(o.id());
        shared.addAll(theirs);
      }
    }
    if (!others.isEmpty()) {
      tasks.flags(project, t.id(), f -> f.withFileOverlap(others), Actor.DEVMAP, "Chạm cùng file với " + others + ": " + shared
          + "; chờ PMO chọn task làm trước (AC-59)");
      throw new IllegalStateException("Chạm cùng file với " + others + " (" + shared + "): chờ PMO chọn task làm trước");
    }
  }

  private static final java.util.regex.Pattern FILE = java.util.regex.Pattern.compile(
      "[\\w./-]*?([\\w-]+\\.(java|kt|ts|tsx|js|jsx|py|go|cs|rb|php|vue|sql|xml|ya?ml|proto|properties))\\b");

  /** File names a ticket plans to touch (plan.md) or touched (changes.md); compared by file name, the way plan.md names them. */
  Set<String> touched(String project, String id) {
    Set<String> out = new java.util.TreeSet<>();
    for (String doc : List.of("plan.md", "changes.md")) {
      String text;
      try {
        text = tasks.readDoc(project, id, doc).content();
      } catch (NoSuchElementException e) {
        continue;
      }
      var m = FILE.matcher(text);
      while (m.find()) {
        out.add(m.group(1));
      }
    }
    return out;
  }

  /** AC-60: the base branch of some repo has commits the ticket was not verified against (fetch first). */
  public List<String> baseMoved(String project, String id) {
    Stored s = tasks.stored(project, id);
    Project p = tasks.project(project);
    List<String> out = new ArrayList<>();
    for (RepoWork w : tasks.devState(project, s).repos()) {
      if (!s.task().repos().contains(w.repo()) || w.baseCommit() == null) {
        continue;
      }
      Path main = repoConfig(p, w.repo()).dir();
      git.fetch(main);
      String base = git.resolveBranch(main, w.baseBranch());
      if (base != null && !base.equals(w.baseCommit()) && !base.equals(git.mergeBase(main, base, git.tip(main, w.branch())))) {
        out.add(w.repo());
      }
    }
    return out;
  }

  public View view(String project, String id) {
    Stored s = tasks.stored(project, id);
    List<RepoView> out = new ArrayList<>();
    for (RepoWork w : tasks.devState(project, s).repos()) {
      Path wt = Path.of(w.worktree());
      if (!Files.exists(wt)) {
        out.add(new RepoView(w.repo(), w.branch(), w.baseBranch(), w.baseCommit(), null, List.of(), List.of(), List.of(), false,
            w.pushedHead(), w.worktree()));
        continue;
      }
      // the ticket's own branch, not HEAD: once it waits for push another ticket may have the repo checked out
      String head = git.tip(wt, w.branch());
      List<String> dirty = checkedOut(w) ? git.uncommitted(wt) : List.of();
      out.add(new RepoView(w.repo(), w.branch(), w.baseBranch(), w.baseCommit(), head, git.log(wt, w.baseCommit(), head),
          git.changedFiles(wt, w.baseCommit(), head), dirty, head.equals(w.gateHead()), w.pushedHead(), w.worktree()));
    }
    return new View(out, rules.protectedBranches(project), tasks.devState(project, s).direct());
  }

  /**
   * PMO option: code on the base branch itself and push straight to it, no ticket branch. Only the PMO, only before the first
   * worktree exists; the push still waits for the gate, SA verification and the PMO's confirmation, and is never forced.
   */
  public synchronized View setDirect(String project, String id, boolean direct, Actor actor) {
    if (actor != Actor.PMO) {
      throw new PmoOnlyException("Chỉ PMO được chọn đẩy thẳng vào nhánh nền");
    }
    Stored s = tasks.stored(project, id);
    DevState dev = tasks.devState(project, s);
    if (!dev.repos().isEmpty()) {
      throw new IllegalArgumentException("Đã tạo worktree, không đổi cách làm branch được nữa");
    }
    repo.writeDevState(s.folder(), dev.withDirect(direct));
    tasks.history(s, actor, null, direct ? "PMO cho phép bỏ qua git.protected_branches cho nhánh nền" : null,
        direct ? "Code và push thẳng vào nhánh nền, không tạo branch ticket" : "Dùng branch ticket " + s.task().branch());
    tasks.changed(project, id);
    return view(project, id);
  }

  /** Committed changes since the base plus uncommitted ones, for the PMO to read before commit and push. */
  public String diff(String project, String id, String repoName) {
    RepoWork w = work(project, tasks.stored(project, id), repoName);
    Path wt = Path.of(w.worktree());
    return git.diffText(wt, w.baseCommit(), git.tip(wt, w.branch()), checkedOut(w));
  }

  public ScopeCheck checkScope(String project, String id, String repoName) {
    Stored s = tasks.stored(project, id);
    RepoWork w = work(project, s, repoName);
    List<String> files = git.uncommitted(Path.of(w.worktree()));
    ScopeReport scope = rules.scope(project, repoName, files);
    List<String> approved = tasks.devState(project, s).approved();
    Set<String> need = new LinkedHashSet<>();
    for (List<String> l : List.of(scope.forbidden(), scope.schema(), scope.dependency())) {
      l.stream().filter(f -> !approved.contains(repoName + ":" + f)).forEach(need::add);
    }
    return new ScopeCheck(repoName, files, scope, files.stream().filter(SecretFiles::isSecret).toList(), List.copyOf(need));
  }

  /** FR-32 / NFR-03: only the PMO approves editing a forbidden folder, a DB schema or a dependency file; for one commit. */
  public synchronized ScopeCheck approve(String project, String id, String repoName, List<String> files, Actor actor) {
    if (actor != Actor.PMO) {
      throw new PmoOnlyException("Chỉ PMO được duyệt đổi DB schema, dependency hoặc thư mục cấm");
    }
    Stored s = tasks.stored(project, id);
    work(project, s, repoName);
    DevState dev = tasks.devState(project, s);
    Set<String> all = new LinkedHashSet<>(dev.approved());
    files.forEach(f -> all.add(repoName + ":" + f));
    repo.writeDevState(s.folder(), dev.withApproved(List.copyOf(all)));
    tasks.history(s, actor, repoName, "scope: thư mục cấm, DB schema, dependency", repoName + ": PMO duyệt sửa " + files);
    return checkScope(project, id, repoName);
  }

  /** FR-26: commit everything in the worktree with the ticket code; refuses secret files and unapproved scope. */
  public synchronized View commit(String project, String id, String repoName, String message, Actor actor) {
    Stored s = tasks.stored(project, id);
    if (s.task().status() != TaskStatus.IMPLEMENT) {
      throw new IllegalArgumentException("Chỉ commit khi ticket đang triển khai");
    }
    if (message == null || message.isBlank()) {
      throw new IllegalArgumentException("Chưa nhập nội dung commit");
    }
    ScopeCheck check = checkScope(project, id, repoName);
    if (check.files().isEmpty()) {
      throw new IllegalArgumentException(repoName + ": không có thay đổi để commit");
    }
    if (!check.secrets().isEmpty()) {
      throw new IllegalArgumentException("Không commit file bí mật: " + check.secrets());
    }
    if (!check.needApproval().isEmpty()) {
      throw new PmoOnlyException("Cần PMO duyệt trước khi commit: " + check.needApproval());
    }
    RepoWork w = work(project, s, repoName);
    requireCheckedOut(w);
    String text = rules.commitMessage(project, s.task().id(), message);
    git.commitAll(Path.of(w.worktree()), text);
    DevState dev = tasks.devState(project, s);
    repo.writeDevState(s.folder(), dev.withApproved(dev.approved().stream().filter(a -> !a.startsWith(repoName + ":")).toList()));
    tasks.history(s, actor, repoName, "git.commit_template, scope",
        repoName + ": commit \"" + text + "\" (" + check.files().size() + " file)");
    writeChanges(project, id);
    tasks.changed(project, id);
    return view(project, id);
  }

  /**
   * FR-94: what a safely stopped Dev session left on disk becomes a local commit {@code WIP(<id>): tạm dừng do <reason>} in every
   * repo of the ticket, never pushed; Dev continues from it. A repo with secret files or files waiting for PMO approval is left
   * uncommitted (the approval card must still show them). Returns "repo@hash" per commit; the hashes land in changes.md.
   */
  public synchronized List<String> wipCommit(String project, String id, String reason, Actor actor) {
    Stored s = tasks.stored(project, id);
    List<String> out = new ArrayList<>();
    for (RepoWork w : tasks.devState(project, s).repos()) {
      Path wt = Path.of(w.worktree());
      if (!Files.exists(wt) || !checkedOut(w) || git.uncommitted(wt).isEmpty()) {
        continue;
      }
      ScopeCheck check = checkScope(project, id, w.repo());
      if (!check.secrets().isEmpty() || !check.needApproval().isEmpty()) {
        tasks.history(s, actor, w.repo(), "FR-94", w.repo() + ": không commit WIP vì có file bí mật hoặc file chờ PMO duyệt, giữ nguyên "
            + check.files().size() + " file chưa commit");
        continue;
      }
      String clean = reason.replaceAll("\\s+", " ").strip();
      git.commitAll(wt, "WIP(" + id + "): tạm dừng do " + (clean.length() > 120 ? clean.substring(0, 120) + "…" : clean));
      String head = git.head(wt);
      out.add(w.repo() + "@" + head.substring(0, 8));
      tasks.history(s, actor, w.repo(), "FR-94 dừng Dev an toàn", w.repo() + ": commit WIP cục bộ " + head.substring(0, 8)
          + " (" + check.files().size() + " file), không push");
    }
    if (!out.isEmpty()) {
      writeChanges(project, id);
      tasks.changed(project, id);
    }
    return out;
  }

  /** FR-31 / AIR-13: runs the quality gate of every repo of the ticket, writes tests.md, remembers which commit passed. */
  public synchronized List<QualityGate.Result> gate(String project, String id, Actor actor) {
    Stored s = tasks.stored(project, id);
    DevState dev = tasks.devState(project, s);
    // dev.json also keeps repos of earlier rounds (a reopened ticket may touch fewer): only the ticket's repos now need the gate
    List<String> names = s.task().repos();
    List<RepoWork> current = dev.repos().stream().filter(w -> names.contains(w.repo())).toList();
    if (current.isEmpty()) {
      throw new IllegalArgumentException("Chưa có worktree; bấm Bắt đầu triển khai trước");
    }
    current.forEach(this::requireCheckedOut); // before any step runs: gates take minutes, fail now rather than after the first repo
    List<QualityGate.Result> all = new ArrayList<>();
    List<String> skipped = s.task().flags().skippedSteps();
    StringBuilder md = new StringBuilder("# Test và quality gate – " + id + "\n\n_Chạy lúc " + now() + "_\n"
        + (skipped.isEmpty() ? "" : "\n_PMO bỏ qua (môi trường test không chạy được): " + skipped + "_\n"));
    for (RepoWork w : current) {
      Path wt = Path.of(w.worktree());
      List<QualityGate.Result> results = new ArrayList<>(rules.runGate(project, w.repo(), wt, git.changedLines(wt, w.baseCommit())));
      List<String> dirty = git.uncommitted(wt);
      if (!dirty.isEmpty()) { // a step, not a note in tests.md: the agent and the UI read the steps, so they see which files block the gate
        results.add(new QualityGate.Result(w.repo(), List.of(new QualityGate.Step("uncommitted", "git status", false, 1, 0,
            "Còn " + dirty.size() + " file chưa commit, gate chỉ tính khi đã commit hết:\n" + String.join("\n", dirty)))));
      }
      boolean passed = results.stream().allMatch(r -> r.steps().stream().allMatch(st -> st.passed() || skipped.contains(st.name())));
      dev = dev.with(w.withGate(passed ? git.head(wt) : null));
      all.addAll(results);
      md.append("\n## ").append(w.repo()).append(" – ").append(passed ? "ĐẠT" : "KHÔNG ĐẠT").append("\n\n");
      for (QualityGate.Result r : results) {
        md.append("### ").append(r.service()).append("\n\n| Bước | Lệnh | Kết quả | Thời gian |\n| --- | --- | --- | --- |\n");
        r.steps().forEach(st -> md.append("| ").append(st.name()).append(" | `").append(st.command()).append("` | ")
            .append(st.passed() ? "đạt" : "không đạt (" + st.exitCode() + ")").append(" | ").append(st.millis()).append(" ms |\n"));
        r.steps().stream().filter(st -> (!st.passed() || st.name().equals("layering")) && !st.output().isBlank())
            .forEach(st -> md.append("\n<details><summary>").append(st.name()).append("</summary>\n\n```\n").append(st.output())
                .append("\n```\n\n</details>\n"));
        md.append('\n');
      }
    }
    repo.writeDevState(s.folder(), dev);
    if (s.task().riskLevel() != RiskLevel.LIGHT) {
      md.append(contract(project, s, current));
      if (!s.task().flags().skippedSteps().contains(SMOKE_MISSING) && all.stream().flatMap(r -> r.steps().stream())
          .noneMatch(st -> st.name().contains("integration"))) {
        tasks.flags(project, id, f -> f.withSkippedSteps(java.util.stream.Stream.concat(f.skippedSteps().stream(),
            java.util.stream.Stream.of(SMOKE_MISSING)).toList()), Actor.DEVMAP, "Mục 9: chưa có lệnh smoke/integration test, ghi bỏ qua");
      }
    }
    tasks.writeDoc(project, id, "tests.md", md.toString(), Actor.DEVMAP);
    StringBuilder heads = new StringBuilder();
    current.forEach(w -> heads.append(w.repo()).append('@').append(git.head(Path.of(w.worktree()))).append(' '));
    tasks.evidence(project, id, "gate", "Commit: " + heads.toString().strip() + "\n\n" + md);
    boolean passed = dev.repos().stream().filter(w -> names.contains(w.repo())).allMatch(w -> w.gateHead() != null);
    tasks.history(s, actor, null, "quality: tách lớp, phân tích tĩnh, unit test", "Chạy quality gate: " + (passed ? "đạt" : "không đạt"));
    tasks.changed(project, id);
    if (!passed) {
      failed(project, id, all, skipped); // CR-04 FR-128: Dev fixes it by itself, no pop-up; past the limit it becomes a blocking flag
    }
    return all;
  }

  /** Section 9 smoke test: no integration/smoke command configured for a STANDARD/DEEP ticket → listed as skipped in verify.md. */
  static final String SMOKE_MISSING = "smoke test: chưa cấu hình lệnh integration/smoke test trong Quy tắc";

  private static final java.util.regex.Pattern CONTRACT_FILE = java.util.regex.Pattern.compile(
      "(?i)(openapi|swagger)[^/]*\\.(ya?ml|json)$|\\.proto$");

  /**
   * Section 9 "So contract OpenAPI/proto trước–sau": the diff of every contract file the ticket changed; removed lines may break
   * callers and are listed. ponytail: textual diff, not a semantic OpenAPI comparison.
   */
  private String contract(String project, Stored s, List<RepoWork> current) {
    StringBuilder out = new StringBuilder("\n## Contract OpenAPI/proto\n\n");
    boolean any = false;
    for (RepoWork w : current) {
      Path wt = Path.of(w.worktree());
      for (String f : git.changedFiles(wt, w.baseCommit(), git.tip(wt, w.branch()))) {
        if (!CONTRACT_FILE.matcher(f).find()) {
          continue;
        }
        any = true;
        String diff = git.run(wt, "diff", w.baseCommit() + ".." + git.tip(wt, w.branch()), "--", f).output();
        long removed = diff.lines().filter(l -> l.startsWith("-") && !l.startsWith("---")).count();
        out.append("- ").append(w.repo()).append(':').append(f).append(removed > 0 ? " — **" + removed
            + " dòng bị xoá/sửa, kiểm nơi gọi**" : " — chỉ thêm").append('\n');
        tasks.evidence(project, s.task().id(), "contract", "Contract " + w.repo() + ":" + f + "\n\n```diff\n" + diff + "\n```\n");
      }
    }
    return any ? out.toString() : out.append("Không đổi file contract.\n").toString();
  }

  /**
   * AC-66 test-first: Dev wrote the tests of the AC → test table (trace.md) and committed only test files; the unit tests must fail
   * now, before any code. The run is the evidence; the orchestration then asks SA to approve the table.
   */
  public synchronized String testFirst(String project, String id, Actor actor) {
    Stored s = tasks.stored(project, id);
    if (s.task().status() != TaskStatus.IMPLEMENT) {
      throw new IllegalArgumentException("Test trước chỉ chạy khi đang triển khai");
    }
    if (repo.readDoc(s.folder(), "trace.md").map(String::isBlank).orElse(true)) {
      throw new IllegalArgumentException("Ghi trace.md (bảng AC → ca kiểm thử → test) trước khi chạy test trước");
    }
    List<RepoWork> current = tasks.devState(project, s).repos().stream().filter(w -> s.task().repos().contains(w.repo())).toList();
    StringBuilder md = new StringBuilder("# Test viết trước – " + id + "\n\n");
    boolean failed = false;
    for (RepoWork w : current) {
      requireCheckedOut(w);
      Path wt = Path.of(w.worktree());
      if (!git.uncommitted(wt).isEmpty()) {
        throw new IllegalArgumentException(w.repo() + ": commit test trước khi chạy");
      }
      List<String> code = git.changedFiles(wt, w.baseCommit(), git.head(wt)).stream().filter(f -> !isTestFile(f)).toList();
      if (!code.isEmpty()) {
        throw new IllegalArgumentException(w.repo() + ": đã có thay đổi ngoài test " + code + "; test phải viết trước code (AC-66)");
      }
      for (QualityGate.Result r : rules.runGate(project, w.repo(), wt)) {
        for (QualityGate.Step st : r.steps()) {
          if (st.name().equals("unit_test")) {
            failed |= !st.passed();
            md.append("## ").append(w.repo()).append(" @").append(git.head(wt), 0, 8).append(" – `").append(st.command()).append("`: ")
                .append(st.passed() ? "ĐẠT" : "FAIL (" + st.exitCode() + ")").append("\n\n```\n").append(st.output()).append("\n```\n");
          }
        }
      }
    }
    if (!failed) {
      throw new IllegalArgumentException("Test mới phải FAIL trước khi có code (chưa thấy unit test nào fail): test chưa kiểm đúng AC");
    }
    String file = tasks.evidence(project, id, "test-first", md.toString());
    tasks.check(project, id, "test_first", file, actor);
    return file;
  }

  /** Test sources by path convention (Java/Kotlin, JS/TS, Python, Go, C#). */
  public static boolean isTestFile(String path) {
    return path.matches("(?i)(.*/)?(src/test/|test/|tests/|__tests__/).*|.*Tests?\\.(java|kt|cs)$|.*\\.(spec|test)\\.[cm]?[jt]sx?$"
        + "|(.*/)?test_[^/]+\\.py$|.*_test\\.(go|py)$");
  }

  // ponytail: known messages of a missing Docker/DB/network; a per-step "environment" marker in rules.yml if this misses
  private static final java.util.regex.Pattern ENV = java.util.regex.Pattern.compile("(?i)(cannot connect to the docker daemon"
      + "|docker: command not found|docker daemon is not running|is the docker daemon running|could not find a valid docker environment"
      + "|connection refused|communications link failure|unknownhostexception|no route to host|could not connect to"
      + "|connection timed out|testcontainers)");

  /**
   * AC-58 / FR-107: failed steps that only show a missing environment raise env_unavailable (the PMO retries or skips the step);
   * any other failure is one more self-fix attempt of Dev.
   */
  private void failed(String project, String id, List<QualityGate.Result> all, List<String> skipped) {
    List<QualityGate.Step> bad = all.stream().flatMap(r -> r.steps().stream()).filter(st -> !st.passed() && !skipped.contains(st.name()))
        .toList();
    List<QualityGate.Step> env = bad.stream().filter(st -> ENV.matcher(st.output()).find()).toList();
    if (!bad.isEmpty() && env.size() == bad.size()) {
      tasks.block(project, id, "env_unavailable", "Môi trường test không chạy được ở bước " + env.stream().map(QualityGate.Step::name)
          .distinct().toList() + ": " + firstLine(env.get(0).output()));
      return;
    }
    tasks.selfFixFailed(project, id, "bước không đạt " + bad.stream().map(QualityGate.Step::name).distinct().toList()
        + (bad.isEmpty() ? "" : ": " + firstLine(bad.get(0).output())));
  }

  private static String firstLine(String text) {
    return text.strip().lines().filter(l -> !l.isBlank()).findFirst().orElse("");
  }

  /**
   * D-65: the gate fails for a reason outside the ticket (build environment, token) and the PMO checked it by hand. The PMO
   * vouches for the current commit of every repo instead of the gate, with a reason kept in tests.md and the audit log, and the
   * ticket goes to SA verification. Everything is still committed, so push later sends exactly what the PMO waived.
   */
  public synchronized void waiveGate(String project, String id, String reason, Actor actor) {
    if (actor != Actor.PMO) {
      throw new PmoOnlyException("Chỉ PMO được bỏ qua quality gate");
    }
    if (reason == null || reason.isBlank()) {
      throw new IllegalArgumentException("Ghi lý do bỏ qua quality gate");
    }
    Stored s = tasks.stored(project, id);
    if (s.task().status() != TaskStatus.IMPLEMENT) {
      throw new IllegalArgumentException("Chỉ bỏ qua gate khi ticket đang Dev triển khai");
    }
    DevState dev = tasks.devState(project, s);
    StringBuilder heads = new StringBuilder();
    for (String name : s.task().repos()) {
      RepoWork w = dev.repo(name);
      if (w == null) {
        throw new IllegalArgumentException(name + ": chưa tạo worktree");
      }
      requireCheckedOut(w);
      Path wt = Path.of(w.worktree());
      List<String> dirty = git.uncommitted(wt);
      if (!dirty.isEmpty()) { // name the files: build output missing from .gitignore looks "all committed" to the PMO
        throw new IllegalArgumentException(name + ": còn " + dirty.size() + " file chưa commit, commit hết (hoặc thêm vào"
            + " .gitignore) rồi mới bỏ qua gate:\n" + String.join("\n", dirty.subList(0, Math.min(dirty.size(), 20)))
            + (dirty.size() > 20 ? "\n…" : ""));
      }
      String head = git.head(wt);
      dev = dev.with(w.withGate(head));
      heads.append(heads.isEmpty() ? "" : ", ").append(name).append('@').append(head, 0, 8);
    }
    repo.writeDevState(s.folder(), dev);
    String note = "PMO bỏ qua quality gate (" + heads + "): " + reason.strip();
    String tests = repo.readDoc(s.folder(), "tests.md").orElse("# Test và quality gate – " + id + "\n");
    tasks.writeDoc(project, id, "tests.md", tests + "\n## PMO bỏ qua gate – " + now() + "\n\n" + note + "\n", Actor.DEVMAP);
    tasks.history(s, actor, null, "quality gate, PMO duyệt ngoại lệ", note);
    tasks.transition(project, id, TaskStatus.VERIFY.code(), actor);
  }

  /**
   * FR-27 / FR-30 / AC-05: the PMO's confirmation is this call. Pushes the commit that passed the gate and SA verification to the
   * ticket branch of every changed repo (never a protected branch, never forced), then marks the ticket Done.
   */
  public synchronized View confirmPush(String project, String id, Actor actor) {
    if (actor != Actor.PMO) {
      throw new PmoOnlyException("Chỉ PMO được xác nhận push");
    }
    Stored s = tasks.stored(project, id);
    if (s.task().status() != TaskStatus.WAIT_CONFIRM) {
      throw new IllegalArgumentException("Chỉ push khi ticket đang chờ PMO xác nhận");
    }
    DevState dev = tasks.devState(project, s);
    java.util.Map<String, String> state = new java.util.LinkedHashMap<>();
    List<String> errors = new ArrayList<>();
    boolean pushTests = tasks.project(project).config().room().pushTests();
    for (RepoWork w : dev.repos()) {
      Path wt = Path.of(w.worktree());
      String head = git.tip(wt, w.branch());
      String note = "";
      if (head.equals(w.baseCommit()) || head.equals(w.pushedHead())) {
        continue; // nothing to push, or already pushed
      }
      if (w.pushedHead() != null && !s.task().repos().contains(w.repo())) {
        continue; // pushed in an earlier round and no longer part of the ticket: new commits on its branch are not this ticket's
      }
      if (!head.equals(w.gateHead())) {
        throw new IllegalArgumentException(w.repo() + ": commit hiện tại chưa qua quality gate và SA kiểm chứng; trả về Dev");
      }
      if (!dev.direct() && rules.isProtected(project, w.branch())) {
        throw new IllegalArgumentException(w.repo() + ": không push vào branch được bảo vệ " + w.branch());
      }
      try {
        if (!git.hasOrigin(wt)) {
          throw new IllegalStateException("repo không có remote origin");
        }
        String pushed = pushTests ? head : withoutTests(project, s, w, wt, head);
        git.push(wt, pushed, w.branch());
        if (!pushTests) {
          git.run(wt, "update-ref", PUSHED_REF + w.branch(), pushed);
          note = " (không kèm test, commit " + pushed.substring(0, 8) + ")";
        }
      } catch (RuntimeException e) {
        String why = String.valueOf(e.getMessage());
        boolean rejected = REJECTED.matcher(why).find();
        state.put(w.repo(), rejected ? "REJECTED" : "FAILED");
        errors.add(w.repo() + ": " + firstLine(why));
        tasks.history(s, actor, w.repo(), "nhóm G", w.repo() + (rejected ? ": push bị từ chối (" : ": push lỗi (") + firstLine(why) + ")");
        continue;
      }
      state.put(w.repo(), "PUSHED");
      dev = dev.with(w.withPushed(head));
      repo.writeDevState(s.folder(), dev);
      tasks.history(s, actor, w.repo(), "git.protected_branches, PMO xác nhận push",
          w.repo() + ": PMO xác nhận push " + head.substring(0, 8) + " → origin/" + w.branch() + note);
    }
    dev.repos().stream().filter(w -> w.pushedHead() != null && w.pushedHead().equals(w.gateHead()) && !state.containsKey(w.repo()))
        .forEach(w -> state.put(w.repo(), "PUSHED"));
    tasks.pushState(project, id, state);
    writeChanges(project, id);
    if (!errors.isEmpty()) {
      throw new PushFailed(state.containsValue("REJECTED"), "Chưa push được " + errors.size() + " repo, ticket vẫn chờ duyệt: "
          + String.join("; ", errors));
    }
    tasks.transition(project, id, TaskStatus.DONE.code(), actor);
    return view(project, id);
  }

  /** Local ref of the last test-free commit pushed to a ticket branch: the parent of the next one, so pushes stay fast-forward. */
  private static final String PUSHED_REF = "refs/devmap/pushed/";

  /**
   * room.push_tests false: the verified code of head with every test file as on the base branch, on top of the previous test-free
   * push (and of the base again when it moved), so no commit with the ticket's tests reaches the remote.
   */
  // ponytail: the previous push lives in a local ref; another machine (FR-55 handoff) without it gets a rejected push, fetch it then
  private String withoutTests(String project, Stored s, RepoWork w, Path wt, String head) {
    GitService.Out mb = git.run(wt, "merge-base", head, "refs/heads/" + w.baseBranch());
    String base = mb.ok() ? mb.output().strip() : w.baseCommit();
    GitService.Out prev = git.run(wt, "rev-parse", "--verify", "--quiet", PUSHED_REF + w.branch());
    List<String> parents = new ArrayList<>();
    if (prev.ok()) {
      parents.add(prev.output().strip());
    }
    if (!prev.ok() || !git.run(wt, "merge-base", "--is-ancestor", base, parents.get(0)).ok()) {
      parents.add(base);
    }
    String message = rules.commitMessage(project, s.task().id(), s.task().title()) + "\n\n"
        + String.join("\n", git.log(wt, base, head));
    return git.commitWithout(wt, head, base, parents, TicketGitService::isTestFile, message);
  }

  private static final java.util.regex.Pattern REJECTED = java.util.regex.Pattern.compile("(?i)(\\[rejected\\]|non-fast-forward"
      + "|fetch first|failed to push some refs.*rejected|updates were rejected)");

  /** Group G: some repos were not pushed; rejected: the remote branch moved (conflict), else network / permission. */
  public static class PushFailed extends IllegalStateException {
    private final boolean rejected;

    public PushFailed(boolean rejected, String message) {
      super(message);
      this.rejected = rejected;
    }

    public boolean rejected() {
      return rejected;
    }
  }

  /** What "Chuyển sang máy khác" will do per repo, shown before the PMO confirms: branch, head, files the WIP commit takes. */
  public record HandoffRepo(String repo, String branch, String head, List<String> uncommitted) {
  }

  /** FR-55 step 1, nothing changes: the repos, branches and uncommitted files of a ticket being developed. */
  public List<HandoffRepo> handoffPlan(String project, String id) {
    Stored s = tasks.stored(project, id);
    DevState dev = requireHandoffable(project, s);
    List<HandoffRepo> out = new ArrayList<>();
    for (RepoWork w : dev.repos()) {
      requireCheckedOut(w);
      Path wt = Path.of(w.worktree());
      out.add(new HandoffRepo(w.repo(), w.branch(), git.tip(wt, w.branch()), git.uncommitted(wt)));
    }
    return out;
  }

  /**
   * FR-55 step 2 = the PMO's push confirmation: unfinished code becomes a WIP commit carrying the ticket code (same scope and
   * secret checks as any commit), the ticket branch of every repo is pushed (never forced, never protected), and task.md records
   * the handoff so the other machine can continue from exactly these commits.
   */
  public synchronized List<Task.Handoff.Repo> handoff(String project, String id, String machine, Actor actor) {
    if (actor != Actor.PMO) {
      throw new PmoOnlyException("Chỉ PMO được xác nhận push để chuyển ticket sang máy khác");
    }
    Stored s = tasks.stored(project, id);
    DevState dev = requireHandoffable(project, s);
    for (RepoWork w : dev.repos()) {
      requireCheckedOut(w);
      if (!git.uncommitted(Path.of(w.worktree())).isEmpty()) {
        commit(project, id, w.repo(), "WIP: hand off to another machine", actor);
      }
    }
    List<Task.Handoff.Repo> pushed = new ArrayList<>();
    for (RepoWork w : dev.repos()) {
      Path wt = Path.of(w.worktree());
      if (rules.isProtected(project, w.branch())) {
        throw new IllegalArgumentException(w.repo() + ": không push vào branch được bảo vệ " + w.branch());
      }
      if (!git.hasOrigin(wt)) {
        throw new IllegalStateException(w.repo() + ": repo không có remote origin");
      }
      String head = git.tip(wt, w.branch());
      git.push(wt, head, w.branch());
      pushed.add(new Task.Handoff.Repo(w.repo(), w.branch(), head));
      tasks.history(s, actor, w.repo(), "PMO xác nhận push (chuyển máy)",
          w.repo() + ": push " + head.substring(0, 8) + " → origin/" + w.branch() + " để làm tiếp ở máy khác");
    }
    Stored now = tasks.stored(project, id);
    repo.writeTask(now.folder(), now.task().withHandoff(new Task.Handoff(machine, now(), pushed), now()), repo.readTaskBody(now.folder()));
    tasks.history(now, actor, null, null, "Chuyển ticket từ máy " + machine + " (FR-55)");
    writeChanges(project, id);
    tasks.changed(project, id);
    return pushed;
  }

  /** FR-55 on the other machine: fetch, check out the ticket branch at the handed-over commit in each service repo, go on. */
  public synchronized View resume(String project, String id, String machine, Actor actor) {
    Stored s = tasks.stored(project, id);
    Task.Handoff h = s.task().handoff();
    if (h == null) {
      throw new IllegalArgumentException("Ticket không có handoff để làm tiếp");
    }
    Project p = tasks.project(project);
    DevState dev = tasks.devState(project, s);
    for (Task.Handoff.Repo hr : h.repos()) {
      RepoConfig rc = repoConfig(p, hr.repo());
      Path main = rc.dir();
      String fetchError = git.fetch(main);
      if (!git.run(main, "cat-file", "-e", hr.commit() + "^{commit}").ok()) {
        throw new IllegalStateException(hr.repo() + ": chưa có commit " + hr.commit().substring(0, 8) + " của máy " + h.machine()
            + (fetchError == null ? "" : " (fetch lỗi: " + fetchError + ")"));
      }
      checkoutInRepo(project, id, hr.repo(), main, hr.branch(), hr.commit());
      git.merge(main, hr.commit()); // a branch this machine had already: fast-forward to the handed-over commit
      RepoWork w = dev.repo(hr.repo());
      String path = main.toString().replace('\\', '/');
      dev = dev.with(w == null ? new RepoWork(hr.repo(), path, hr.branch(), rc.baseBranch(), null, null, null, null)
          : new RepoWork(w.repo(), path, hr.branch(), w.baseBranch(), w.baseCommit(), w.gateHead(), w.pushedHead(), w.pulledAt()));
      repo.writeDevState(s.folder(), dev);
      tasks.history(s, actor, hr.repo(), null, hr.repo() + ": làm tiếp trên máy " + machine + " từ " + hr.branch() + " @"
          + hr.commit().substring(0, 8));
    }
    Stored now = tasks.stored(project, id);
    repo.writeTask(now.folder(), now.task().withHandoff(null, now()), repo.readTaskBody(now.folder()));
    writeChanges(project, id);
    tasks.changed(project, id);
    return view(project, id);
  }

  private DevState requireHandoffable(String project, Stored s) {
    if (s.task().status() != TaskStatus.IMPLEMENT) {
      throw new IllegalArgumentException("Chỉ chuyển máy được khi ticket đang Dev triển khai");
    }
    DevState dev = tasks.devState(project, s);
    if (dev.repos().isEmpty()) {
      throw new IllegalArgumentException("Ticket chưa có repo nào được checkout; chưa có gì để chuyển");
    }
    if (dev.direct()) {
      throw new IllegalArgumentException("Ticket code thẳng trên nhánh nền: không push WIP vào nhánh nền được, commit xong rồi chuyển");
    }
    return dev;
  }

  /** FR-26: changes.md = branch, commits and files per repo, regenerated from git after every step. */
  public void writeChanges(String project, String id) {
    StringBuilder md = new StringBuilder("# Thay đổi – " + id + "\n");
    for (RepoView r : view(project, id).repos()) {
      md.append("\n## ").append(r.repo()).append("\n\n- Branch: `").append(r.branch()).append("` (nhánh nền `").append(r.baseBranch())
          .append("` @ ").append(r.baseCommit() == null ? "-" : r.baseCommit().substring(0, 8)).append(")\n");
      md.append("- Push: ").append(r.pushedHead() == null ? "chưa" : "đã push " + r.pushedHead().substring(0, 8)).append('\n');
      md.append("- Commit:\n");
      r.commits().forEach(c -> md.append("  - ").append(c).append('\n'));
      md.append("- File sửa:\n");
      r.files().forEach(f -> md.append("  - ").append(f).append('\n'));
      if (!r.uncommitted().isEmpty()) {
        md.append("- Chưa commit: ").append(String.join(", ", r.uncommitted())).append('\n');
      }
    }
    tasks.writeDoc(project, id, "changes.md", md.toString(), Actor.DEVMAP);
  }

  /**
   * PMO: code is edited in the service repo itself, not a copy. Switches the repo to the ticket branch only when nothing would be
   * lost: refuses uncommitted changes and a branch another ticket is still developing.
   */
  // ponytail: one ticket per repo at a time (one checkout); back to worktrees if parallel tickets on one repo matter (NFR-07)
  private void checkoutInRepo(String project, String id, String name, Path main, String target, String base) {
    String current = git.currentBranch(main);
    List<String> dirty = git.uncommitted(main);
    if (target.equals(current)) {
      if (!dirty.isEmpty()) {
        throw new IllegalStateException(name + ": còn thay đổi chưa commit, commit trước khi pull nhánh nền");
      }
      return;
    }
    if (!dirty.isEmpty()) {
      throw new IllegalStateException(name + ": repo đang ở nhánh " + current + " với " + dirty.size()
          + " file chưa commit; commit hoặc stash trước khi DevMap chuyển sang " + target);
    }
    tasks.list(project).stream()
        // waiting for push needs only its branch ref, not the checkout
        .filter(x -> !x.id().equals(id) && x.repos().contains(name) && x.branch().equals(current)
            && (x.status() == TaskStatus.IMPLEMENT || x.status() == TaskStatus.VERIFY))
        .findFirst().ifPresent(x -> {
          throw new IllegalStateException(name + ": repo đang dùng cho " + x.id() + " (nhánh " + current + "); xong ticket đó trước");
        });
    git.checkout(main, target, base);
  }

  private boolean checkedOut(RepoWork w) {
    return w.branch().equals(git.currentBranch(Path.of(w.worktree())));
  }

  /** Commit and gate work on the files on disk: they must be this ticket's branch, never another ticket's checkout. */
  private void requireCheckedOut(RepoWork w) {
    if (!checkedOut(w)) {
      throw new IllegalStateException(w.repo() + ": repo đang ở nhánh " + git.currentBranch(Path.of(w.worktree())) + ", không phải "
          + w.branch() + "; bấm \"Pull nhánh nền\" để chuyển về ticket này");
    }
  }

  /**
   * Tickets started before code moved into the service repo: the branch cannot be checked out while its old worktree holds it.
   * Uncommitted work there is stashed (returned) and applied to the service repo after checkout, never dropped.
   */
  private String dropOldWorktree(String id, String name, Path main, RepoWork w) {
    if (w == null || Path.of(w.worktree()).toAbsolutePath().normalize().equals(main.toAbsolutePath().normalize())
        || !Files.exists(Path.of(w.worktree()))) {
      return null;
    }
    Path old = Path.of(w.worktree());
    String stash = null;
    if (!git.uncommitted(old).isEmpty()) {
      List<String> dirty = git.uncommitted(main);
      if (!dirty.isEmpty()) {
        throw new IllegalStateException(name + ": worktree cũ " + w.worktree() + " và repo service đều còn thay đổi chưa commit ("
            + dirty.size() + " file ở repo service); commit hoặc stash repo service trước");
      }
      stash = git.stash(old, "devmap " + id + " " + name + ": worktree cũ");
    }
    git.removeWorktree(main, old);
    return stash;
  }

  private RepoWork work(String project, Stored s, String repoName) {
    RepoWork w = tasks.devState(project, s).repo(repoName);
    if (w == null) {
      throw new NoSuchElementException(repoName + ": chưa có worktree");
    }
    return w;
  }

  private static RepoConfig repoConfig(Project p, String name) {
    return p.config().repos().stream().filter(r -> r.name().equals(name)).findFirst()
        .orElseThrow(() -> new NoSuchElementException("Dự án không có repo " + name));
  }

  private static String now() {
    return LocalDateTime.now().format(TIME);
  }
}
