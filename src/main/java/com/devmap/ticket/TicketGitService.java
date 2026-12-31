package com.devmap.ticket;

import com.devmap.config.CleanCodeConfig;
import com.devmap.config.Project;
import com.devmap.config.RepoConfig;
import com.devmap.env.EnvService;
import com.devmap.git.GitService;
import com.devmap.rule.QualityGate;
import com.devmap.rule.RuleService;
import com.devmap.rule.RuleService.ScopeReport;
import com.devmap.rule.Brd;
import com.devmap.rule.SelfRules;
import com.devmap.secret.SecretFiles;
import com.devmap.secret.SecretsConfig;
import com.devmap.ticket.DevState.RepoWork;
import com.devmap.ticket.TaskRepository.Stored;
import com.devmap.ticket.TaskService.Actor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

/**
 * Dev side of a ticket (FR-24, FR-26, FR-27, FR-30 → FR-32): code on the branch the ticket uses in each service repo itself (the
 * ticket branch, or with "direct" the branch the repo is on; no worktree copies), base branch pulled first, the quality gate on
 * the uncommitted code, and one commit carrying the ticket code made and pushed only when the PMO confirms. Works the same
 * whether the PMO clicks (Phase 4) or the Dev agent calls it (Phase 5).
 */
@Service
public class TicketGitService {

  /**
   * One repo of the ticket as shown before commit and push. gatePassed: the code now on the branch may go on (gate passed or skipped);
   * gate: what the PMO is told, one of {@link #GATE} (SYNC-35: skipped is "unchecked", never "pass").
   */
  public record RepoView(String repo, String branch, String baseBranch, String baseCommit, String head, List<String> commits,
      List<String> files, List<String> uncommitted, boolean gatePassed, String gate, String pushedHead, String worktree) {
  }

  /** gate_result of BRD §4, worst first. */
  public static final List<String> GATE = List.of("fail", "not_run", "unchecked", "pass");

  /** The gate of a whole ticket is that of its worst repo; "not_run" without any code. */
  public static String worst(List<RepoView> repos) {
    return repos.stream().map(RepoView::gate).min(java.util.Comparator.comparingInt(GATE::indexOf)).orElse("not_run");
  }

  /** BR-13: code not committed that closed tickets left in a repo, on disk or set aside; tickets: who left it, newest first. */
  public record LeftCode(String repo, String branch, List<String> tickets, int files) {
  }

  /** BR-28: why the PMO skips the gate. */
  public static final java.util.Map<String, String> WAIVE = new java.util.TreeMap<>(java.util.Map.of("env", "thiếu môi trường",
      "no_tests", "repo không có test", "known_failures", "test lỗi sẵn", "urgent", "gấp", "other", "khác"));

  public record View(List<RepoView> repos, List<String> protectedBranches, boolean direct) {
  }

  /** Files of an uncommitted change that need the PMO (FR-32) or can never be committed (FR-34). */
  public record ScopeCheck(String repo, List<String> files, ScopeReport scope, List<String> secrets, List<String> needApproval) {
  }

  /** Published after base branches were pulled: the graph updates by git diff (FR-21, D-21). */
  /** The PMO confirmed a push and this repo's branch reached origin (PROMPT_JIRA FR-184 links it to the Jira issue). */
  public record Pushed(String project, String id, String repo, String branch, String remote) {
  }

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

  private EnvService environment;

  /** BR-29: what this machine misses for the gate; absent in tests that need none. */
  @Autowired(required = false)
  public void environment(@Lazy EnvService env) {
    this.environment = env;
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
    Map<String, String> fetchErrors = new HashMap<>();
    Set<String> merged = new HashSet<>();
    if (t.reopened() > 0 && !dev.direct()) {
      for (String name : t.repos()) {
        Path main = repoConfig(p, name).dir();
        fetchErrors.put(name, git.fetch(main));
        RepoWork w = dev.repo(name);
        String base = git.resolveBranch(main, repoConfig(p, name).baseBranch());
        // ponytail: ancestor check misses squash merges (D-102); compare trees with git merge-tree if teams squash
        if (w != null && w.branch().equals(t.branch()) && w.pushedHead() != null && base != null
            && git.run(main, "merge-base", "--is-ancestor", w.pushedHead(), base).ok()) {
          merged.add(name);
        }
      }
      if (!merged.isEmpty()) { // reopened after its branch was merged: the extra code goes on a fresh branch
        String old = t.branch();
        String stem = old.replaceFirst("-r\\d+$", "");
        int n = t.reopened();
        while (branchUsed(p, t.repos(), stem + "-r" + n)) {
          n++;
        }
        t = t.withBranch(stem + "-r" + n, now());
        repo.writeTask(s.folder(), t, repo.readTaskBody(s.folder()));
        tasks.history(s, actor, null, null, "Branch " + old + " đã merge vào nhánh nền ở " + new java.util.TreeSet<>(merged)
            + ", code bổ sung làm trên branch mới " + t.branch());
      }
    }
    List<String> failed = new ArrayList<>();
    for (String name : t.repos()) {
      RepoConfig rc = repoConfig(p, name);
      String fetchError = fetchErrors.containsKey(name) ? fetchErrors.get(name) : git.fetch(rc.dir());
      try {
        dev = pullRepo(project, s, t, dev, rc, fetchError, merged.contains(name), actor);
      } catch (IllegalStateException e) {
        if (t.status() == TaskStatus.READY) {
          throw e; // the ticket does not start: leave the other repos alone
        }
        dev = tasks.devState(project, s); // it may have failed after its own state was written
        failed.add(e.getMessage().startsWith(name + ":") ? e.getMessage() : name + ": " + e.getMessage());
      }
    }
    if (!failed.isEmpty()) { // D-133: the repos after a broken one are open all the same (a repo added when the ticket was reopened)
      writeChanges(project, id);
      tasks.changed(project, id);
      throw new IllegalStateException(String.join("; ", failed));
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

  /** One repo of {@link #start}: base branch pulled, ticket branch checked out, dev.json written. Returns the new state. */
  private DevState pullRepo(String project, Stored s, Task t, DevState dev, RepoConfig rc, String fetchError, boolean merged,
      Actor actor) {
    String id = t.id();
    String name = rc.name();
    Path main = rc.dir();
    String base = git.resolveBranch(main, rc.baseBranch());
    if (base == null) {
      throw new IllegalStateException(name + ": không có nhánh nền " + rc.baseBranch());
    }
    RepoWork w = dev.repo(name);
    // new branch: from the base where the old one was merged, else from the old one so its unmerged commits stay
    String from = base;
    String prev = w == null ? null : w.branch();
    if (w != null && !dev.direct() && !prev.equals(t.branch())) {
      from = merged || !git.branchExists(main, prev) ? base : git.tip(main, prev);
      // nothing pushed from the new branch yet
      w = new RepoWork(name, w.worktree(), t.branch(), w.baseBranch(), w.baseCommit(), null, null, w.pulledAt());
    }
    String current = git.currentBranch(main);
    // direct: no checkout, code on the branch the repo is on (the one this ticket started on, once started)
    String target = !dev.direct() ? t.branch() : w != null ? w.branch() : current;
    if (target == null) {
      throw new IllegalStateException(name + ": repo đang ở detached HEAD; checkout một nhánh trước");
    }
    String moved = dropOldWorktree(id, name, main, w);
    // code is committed once, when the PMO confirms: this ticket's uncommitted code rides along the pull in a stash
    boolean ours = target.equals(current) || current != null && current.equals(prev);
    String kept = w != null && ours && !git.uncommitted(main).isEmpty()
        ? git.stash(main, "devmap " + id + " " + name + ": code chưa commit") : null;
    try {
      if (!dev.direct()) { // from the main branch: check it out and pull it first, then (create and) switch to the ticket branch
        checkoutInRepo(project, id, name, main, rc.baseBranch(), base);
        git.fastForward(main, base);
      }
      checkoutInRepo(project, id, name, main, target, from);
      if (kept == null && !git.uncommitted(main).isEmpty()) { // code parked while another ticket had the repo, just put back
        kept = git.stash(main, "devmap " + id + " " + name + ": code chưa commit");
      }
      if (target.equals(rc.baseBranch())) {
        git.fastForward(main, base);
      } else {
        git.merge(main, base); // a fast-forward while the branch holds no commit of its own
      }
    } catch (RuntimeException e) {
      throw restoreKept(main, target, base, kept, e);
    }
    if (kept != null) {
      git.applyStash(main, kept);
    }
    String path = main.toString().replace('\\', '/');
    w = w == null ? new RepoWork(name, path, target, rc.baseBranch(), null, null, null, null) : w.withWorktree(path);
    DevState out = dev.with(w.withBase(base, now()));
    repo.writeDevState(s.folder(), out); // per repo: a later repo failing must not leave this one pointing at a removed worktree
    if (moved != null) {
      git.applyStash(main, moved);
      tasks.history(s, actor, name, null, name + ": chuyển thay đổi chưa commit từ worktree cũ " + w.worktree()
          + " vào repo service (stash " + moved.substring(0, 8) + ")");
    }
    tasks.history(s, actor, name, "pull nhánh nền trước khi làm (AIR-04)",
        name + (dev.direct() ? ": pull nhánh nền " + rc.baseBranch() + " @" + base.substring(0, 8) + " vào nhánh hiện tại " + target
        : ": checkout và pull nhánh nền " + rc.baseBranch() + " @" + base.substring(0, 8) + ", rồi chuyển sang " + target)
        + (kept == null ? "" : ", giữ nguyên code chưa commit")
        + (fetchError == null ? "" : " (fetch lỗi, dùng dữ liệu đã có: " + fetchError + ")"));
    return out;
  }

  /** In the background: a gate may hold the git lock for minutes, the Jira push must not wait for it. */
  @EventListener
  public void onJiraKeyed(TaskService.JiraKeyed e) {
    Thread worker = new Thread(() -> {
      try {
        useJiraKey(e.project(), e.id(), e.key());
      } catch (RuntimeException ex) {
        tasks.note(e.project(), e.id(), Actor.DEVMAP, "Chưa đổi được branch theo mã Jira " + e.key() + ": " + ex.getMessage());
      }
    }, "devmap-jira-branch");
    worker.setDaemon(true);
    worker.start();
  }

  /**
   * The ticket got its Jira key after its branch was created: the branch takes the key in place of the ticket code in every repo.
   * Not pushed yet = renamed; already on origin = a new branch from its tip is checked out and the old one stays (never deleted on
   * the remote). Uncommitted and parked code moves along. A closed, handed-over or direct ticket keeps its branch.
   */
  public synchronized void useJiraKey(String project, String id, String key) {
    Stored s = tasks.stored(project, id);
    Task t = s.task();
    DevState dev = tasks.devState(project, s);
    String old = t.branch();
    if (old == null || !old.contains(id) || dev.direct() || dev.repos().isEmpty() || t.status().isClosed() || t.handoff() != null) {
      return;
    }
    String to = old.replace(id, key);
    Project p = tasks.project(project);
    List<RepoWork> move = dev.repos().stream().filter(w -> t.repos().contains(w.repo()) && w.branch().equals(old)
        && git.branchExists(repoConfig(p, w.repo()).dir(), old)).toList();
    // checked in every repo before the first one changes
    if (rules.isProtected(project, to)) {
      throw new IllegalStateException("branch " + to + " là branch được bảo vệ");
    }
    for (RepoWork w : move) {
      Path main = repoConfig(p, w.repo()).dir();
      if (git.resolveBranch(main, to) != null) {
        throw new IllegalStateException(w.repo() + ": đã có branch " + to);
      }
    }
    for (RepoWork w : move) {
      Path main = repoConfig(p, w.repo()).dir();
      boolean pushed = w.pushedHead() != null || git.run(main, "rev-parse", "--verify", "--quiet", "refs/remotes/origin/" + old).ok();
      git.moveBranch(main, old, to, pushed);
      dev = dev.with(w.movedTo(to));
      repo.writeDevState(s.folder(), dev);
      tasks.history(s, Actor.DEVMAP, w.repo(), "branch theo mã Jira", w.repo() + ": " + (pushed
          ? "tạo branch " + to + " từ " + old + " (branch cũ đã push nên giữ lại)" : "đổi tên branch " + old + " → " + to));
    }
    Stored now = tasks.stored(project, id);
    repo.writeTask(now.folder(), now.task().withBranch(to, now()), repo.readTaskBody(now.folder()));
    writeChanges(project, id);
    tasks.changed(project, id);
  }

  /**
   * FR-108 depends_on / file_overlap (AC-59): a READY ticket does not enter IMPLEMENT while a ticket it depends on is not Done, or
   * while it touches the same files as an open ticket in implement/verify/wait_confirm until the PMO chose which goes first.
   */
  private boolean branchUsed(Project p, List<String> repos, String branch) {
    return repos.stream().anyMatch(r -> git.branchExists(repoConfig(p, r).dir(), branch));
  }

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

  /** SYNC-33: drops the blocks whose cause is gone; true when one was. What still blocks stays as it is. */
  public synchronized boolean recheckBlocks(String project, String id) {
    Task.Flags f = tasks.stored(project, id).task().flags();
    List<String> gone = new ArrayList<>();
    List<String> overlap = f.fileOverlap();
    if (!overlap.isEmpty()) {
      Set<String> mine = touched(project, id);
      List<String> open = tasks.list(project).stream().filter(t -> !t.status().isClosed()).map(Task::id).toList();
      overlap = overlap.stream().filter(o -> open.contains(o) && touched(project, o).stream().anyMatch(mine::contains)).toList();
      if (overlap.isEmpty()) {
        gone.add("file_overlap");
      }
    }
    boolean conflict = f.baseConflict() != null;
    if (conflict && baseMoved(project, id, false).isEmpty()) { // the base is merged into the ticket branch by now
      conflict = false;
      gone.add("base_conflict");
    }
    if (gone.isEmpty() && overlap.equals(f.fileOverlap())) {
      return false;
    }
    List<String> left = overlap;
    boolean still = conflict;
    tasks.flags(project, id, x -> {
      Task.Flags out = x.withFileOverlap(left);
      return still ? out : out.withBaseConflict(null);
    }, Actor.DEVMAP, gone.isEmpty() ? "Còn chạm cùng file với " + left : "Tự gỡ cờ " + String.join(", ", gone) + ": nguyên nhân đã hết");
    return !gone.isEmpty();
  }

  /** SYNC-31: the ticket that holds a repo this one needs now, as repo → ticket; its branch is checked out there while Dev or SA works. */
  public Map<String, String> holders(String project, String id) {
    Map<String, String> out = new java.util.TreeMap<>();
    Task t = tasks.stored(project, id).task();
    Project p = tasks.project(project);
    List<Task> working = tasks.list(project).stream().filter(x -> !x.id().equals(id) && x.branch() != null
        && (x.status() == TaskStatus.IMPLEMENT || x.status() == TaskStatus.VERIFY)).toList();
    for (String name : working.isEmpty() ? List.<String>of() : t.repos()) {
      try {
        String at = git.currentBranch(repoConfig(p, name).dir());
        working.stream().filter(x -> x.repos().contains(name) && x.branch().equals(at) && !x.branch().equals(t.branch())).findFirst()
            .ifPresent(x -> out.put(name, x.id()));
      } catch (RuntimeException e) {
        // a repo that cannot be read says so when Dev starts
      }
    }
    return out;
  }

  /** AC-60: the base branch of some repo has commits the ticket was not verified against (fetch first). */
  public List<String> baseMoved(String project, String id) {
    return baseMoved(project, id, true);
  }

  private List<String> baseMoved(String project, String id, boolean fetch) {
    Stored s = tasks.stored(project, id);
    Project p = tasks.project(project);
    List<String> out = new ArrayList<>();
    for (RepoWork w : tasks.devState(project, s).repos()) {
      if (!s.task().repos().contains(w.repo()) || w.baseCommit() == null) {
        continue;
      }
      Path main = repoConfig(p, w.repo()).dir();
      if (fetch) {
        git.fetch(main);
      }
      String base = git.resolveBranch(main, w.baseBranch());
      if (base != null && !base.equals(w.baseCommit()) && !base.equals(git.mergeBase(main, base, git.tip(main, w.branch())))) {
        out.add(w.repo());
      }
    }
    return out;
  }

  /** Commits somebody made by hand in a ticket's repo ("short-sha subject"), the files they changed, and the tip they were read at. */
  public record HandWork(String repo, String head, List<String> commits, List<String> files) {
  }

  /**
   * FR-28 / FR-77: commits on the ticket's branches after the given heads (repo → sha) that are the PMO's: not made by DevMap for this
   * or another ticket (the commit of "Đồng ý push" is Dev's code), and not pulled with the base branch. Synchronized: never reads
   * between a commit of DevMap and its record in dev.json.
   */
  public synchronized List<HandWork> handWork(String project, String id, Map<String, String> since) {
    List<HandWork> out = new ArrayList<>();
    Set<String> ours = null;
    for (RepoWork w : tasks.devState(project, tasks.stored(project, id)).repos()) {
      Path wt = Path.of(w.worktree());
      String before = since.get(w.repo());
      if (before == null || !Files.exists(wt)) {
        continue;
      }
      String head = git.tip(wt, w.branch());
      if (before.equals(head) || !git.hasCommit(wt, before)) { // gone after a history rewrite: nothing to compare against
        continue;
      }
      if (ours == null) {
        ours = new java.util.HashSet<>();
        for (Stored s : tasks.stored(project)) {
          DevState d = tasks.devState(project, s);
          ours.addAll(d.commits());
          d.repos().stream().map(RepoWork::pushedHead).filter(java.util.Objects::nonNull).forEach(ours::add); // older dev.json
        }
      }
      Set<String> known = ours;
      List<String> by = git.logExcept(wt, head, w.baseCommit() == null ? List.of(before) : List.of(before, w.baseCommit())).stream()
          .filter(c -> !known.contains(c.split(" ", 2)[0])).toList();
      if (!by.isEmpty()) {
        out.add(new HandWork(w.repo(), head, by.stream().map(c -> c.substring(0, 7) + c.substring(c.indexOf(' '))).toList(),
            git.filesOf(wt, by.stream().map(c -> c.split(" ", 2)[0]).toList())));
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
            gate(s, w, false), w.pushedHead(), w.worktree()));
        continue;
      }
      // the ticket's own branch, not HEAD: once it waits for push another ticket may have the repo checked out
      String head = git.tip(wt, w.branch());
      List<String> dirty = pending(w);
      boolean passed = gatePassed(w);
      out.add(new RepoView(w.repo(), w.branch(), w.baseBranch(), w.baseCommit(), head, git.log(wt, w.baseCommit(), head),
          files(w, head, dirty), dirty, passed, gate(s, w, passed), w.pushedHead(), w.worktree()));
    }
    return new View(out, rules.protectedBranches(project), tasks.devState(project, s).direct());
  }

  /** A skipped gate stays "unchecked" once the ticket is closed, whatever the branch looks like by then (SYNC-35). */
  private static String gate(Stored s, RepoWork w, boolean passed) {
    if (s.task().checks().containsKey(Task.GATE_UNCHECKED) && (passed || s.task().status().isClosed())) {
      return "unchecked";
    }
    return passed ? "pass" : w.gateHead() == null && !w.gateFailures().isEmpty() ? "fail" : "not_run";
  }

  private static final String LEFT_CODE = "left_code";

  /** BR-13: remembers on the ticket just closed that it leaves code behind; needed for a branch several tickets share ("direct"). */
  public void recordLeftCode(String project, String id) {
    Stored s = tasks.stored(project, id);
    List<String> left = tasks.devState(project, s).repos().stream().filter(w -> Files.exists(Path.of(w.worktree())))
        .filter(w -> !pending(w).isEmpty()).map(w -> w.repo() + ": " + pending(w).size() + " file").toList();
    tasks.check(project, id, LEFT_CODE, left.isEmpty() ? null : String.join(", ", left), Actor.DEVMAP);
  }

  /**
   * BR-13: per repo and branch, the code closed tickets left uncommitted. DevMap never deletes it. A branch an open ticket works on is
   * that ticket's; one git status per repo in use, so the project page can ask often.
   */
  public List<LeftCode> leftCode(String project) {
    java.util.Map<String, List<Stored>> closed = new java.util.LinkedHashMap<>();
    java.util.Map<String, RepoWork> work = new java.util.LinkedHashMap<>();
    Set<String> open = new java.util.HashSet<>();
    List<Stored> all = tasks.stored(project).stream()
        .sorted(java.util.Comparator.comparing((Stored s) -> String.valueOf(s.task().updated())).reversed()).toList();
    for (Stored s : all) {
      DevState state = tasks.devState(project, s);
      for (RepoWork w : state.repos()) {
        String key = w.repo() + "\n" + w.branch();
        if (!s.task().status().isClosed()) {
          open.add(key);
        } else if (!state.direct() || s.task().checks().containsKey(LEFT_CODE)) {
          closed.computeIfAbsent(key, k -> new ArrayList<>()).add(s);
          work.putIfAbsent(key, w);
        }
      }
    }
    List<LeftCode> out = new ArrayList<>();
    java.util.Map<String, String> current = new java.util.HashMap<>();
    work.forEach((key, w) -> {
      Path dir = Path.of(w.worktree());
      if (open.contains(key) || !Files.exists(dir)) {
        return;
      }
      try {
        String at = current.computeIfAbsent(w.worktree(), d -> git.currentBranch(dir));
        if (!w.branch().equals(at) && git.parked(dir, w.branch()) == null) {
          return;
        }
        int n = pending(w).size();
        if (n > 0) {
          out.add(new LeftCode(w.repo(), w.branch(), closed.get(key).stream().map(s -> s.task().id()).toList(), n));
        }
      } catch (RuntimeException e) {
        // a repo that cannot be read now (moved, no git): nothing to say about it
      }
    });
    return out;
  }

  /** Files the ticket changed since its base: committed ones plus what is still only on disk. */
  private List<String> files(RepoWork w, String head, List<String> dirty) {
    Set<String> all = new LinkedHashSet<>(git.changedFiles(Path.of(w.worktree()), w.baseCommit(), head));
    all.addAll(dirty);
    return List.copyOf(all);
  }

  /** The ticket's code not committed yet: on disk while its branch is checked out, else set aside (parked) for another ticket. */
  private List<String> pending(RepoWork w) {
    Path wt = Path.of(w.worktree());
    if (checkedOut(w)) {
      return git.uncommitted(wt);
    }
    String parked = git.parked(wt, w.branch());
    return parked == null ? List.of() : git.parkedFiles(wt, w.branch(), parked);
  }

  /** The last passing gate ran on exactly this code (gateHead is the tree of the code, committed or not). */
  private boolean gatePassed(RepoWork w) {
    return w.gateHead() != null && w.gateHead().equals(git.workTree(Path.of(w.worktree()), w.branch()));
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
    return git.diffText(wt, w.baseCommit(), w.branch());
  }

  public ScopeCheck checkScope(String project, String id, String repoName) {
    Stored s = tasks.stored(project, id);
    RepoWork w = work(project, s, repoName);
    List<String> files = pending(w);
    ScopeReport scope = rules.scope(project, repoName, files);
    List<String> approved = tasks.devState(project, s).approved();
    Set<String> need = new LinkedHashSet<>();
    for (List<String> l : List.of(scope.forbidden(), scope.schema(), scope.dependency())) {
      l.stream().filter(f -> !approved.contains(repoName + ":" + f)).forEach(need::add);
    }
    return new ScopeCheck(repoName, files, scope, files.stream().filter(SecretFiles::isSecret).toList(), List.copyOf(need));
  }

  /** "repo:path" of files the PMO approved through an approval card (FR-32). */
  public List<String> approved(String project, String id) {
    return tasks.devState(project, tasks.stored(project, id)).approved();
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

  /**
   * FR-26: commit everything in the repo with the ticket code; refuses secret files and unapproved scope. Only the PMO: Dev never
   * commits, the ticket's code is committed once when the PMO confirms ({@link #confirmPush}), or for a handoff (FR-55).
   */
  public synchronized View commit(String project, String id, String repoName, String message, Actor actor) {
    if (actor != Actor.PMO) {
      throw new PmoOnlyException("Dev không commit: code chỉ được commit một lần khi PMO xác nhận push");
    }
    Stored s = tasks.stored(project, id);
    if (s.task().status() != TaskStatus.IMPLEMENT) {
      throw new IllegalArgumentException("Chỉ commit khi ticket đang triển khai");
    }
    return commitRepo(project, s, repoName, message, actor);
  }

  private View commitRepo(String project, Stored s, String repoName, String message, Actor actor) {
    String id = s.task().id();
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
    String text = withJiraRefs(project, s, repoName, rules.commitMessage(project, s.task().id(), message));
    if (checkedOut(w)) {
      git.commitAll(Path.of(w.worktree()), text);
    } else { // parked while another ticket has the repo: committed on the branch without checking it out
      git.commitParked(Path.of(w.worktree()), w.branch(), text);
    }
    DevState dev = tasks.devState(project, s);
    repo.writeDevState(s.folder(), dev.withApproved(dev.approved().stream().filter(a -> !a.startsWith(repoName + ":")).toList())
        .withCommit(git.tip(Path.of(w.worktree()), w.branch())));
    tasks.history(s, actor, repoName, "git.commit_template, scope",
        repoName + ": commit \"" + text + "\" (" + check.files().size() + " file)");
    writeChanges(project, id);
    tasks.changed(project, id);
    return view(project, id);
  }

  /**
   * FR-94: what a safely stopped Dev session left on disk stays there uncommitted (code is committed only once, when the PMO
   * confirms); Dev continues from it. Returns "repo: n file" per repo with work left; changes.md lists the files.
   */
  public synchronized List<String> wip(String project, String id, Actor actor) {
    Stored s = tasks.stored(project, id);
    List<String> out = new ArrayList<>();
    for (RepoWork w : tasks.devState(project, s).repos()) {
      Path wt = Path.of(w.worktree());
      if (!Files.exists(wt) || !checkedOut(w)) {
        continue;
      }
      int n = git.uncommitted(wt).size();
      if (n > 0) {
        out.add(w.repo() + ": " + n + " file");
        tasks.history(s, actor, w.repo(), "FR-94 dừng Dev an toàn", w.repo() + ": giữ nguyên " + n
            + " file chưa commit trên nhánh " + w.branch() + ", không commit, không push");
      }
    }
    if (!out.isEmpty()) {
      writeChanges(project, id);
      tasks.changed(project, id);
    }
    return out;
  }

  private static final String OUT = "\u0000OUT";

  /** Puts each step output back where its marker is: the FR-151 digest (tests.md) or the full log (evidence/). */
  private static String outputs(String md, List<String> outputs, boolean digest) {
    String out = md;
    for (int i = 0; i < outputs.size(); i++) {
      out = out.replace(OUT + i + OUT, digest ? com.devmap.rule.ToolOutput.digest(outputs.get(i)) : outputs.get(i));
    }
    return out;
  }

  /** FR-31 / AIR-13: runs the quality gate of every repo of the ticket, writes tests.md, remembers which commit passed. */
  public synchronized List<QualityGate.Result> gate(String project, String id, Actor actor) {
    return gate(project, id, actor, false);
  }

  /** trial: DevMap tries the simplified code (FR-243); a failure is rolled back by the caller, so it is no self-fix attempt of Dev. */
  private List<QualityGate.Result> gate(String project, String id, Actor actor, boolean trial) {
    QualityGate.checkCancelled(); // the session may have ended while this call waited for the lock
    boolean guarded = !tasks.protectedFiles(project, id).isEmpty(); // SD-16: what the PMO skipped before does not count here
    if (guarded && environment != null) {
      tasks.check(project, id, EnvService.SKIP, null, Actor.DEVMAP);
    }
    String missing = environment == null ? null : environment.before(project, id);
    if (missing != null) { // BR-29: no command could run; the card asks the PMO
      return List.of(new QualityGate.Result("Môi trường", List.of(new QualityGate.Step("environment", "", false, -1, 0, missing))));
    }
    Stored s = tasks.stored(project, id);
    String goWithout = environment == null ? null : s.task().checks().get(EnvService.SKIP);
    boolean commands = goWithout == null || !environment.without(project, id);
    boolean unchecked = !commands;
    DevState dev = tasks.devState(project, s);
    // dev.json also keeps repos of earlier rounds (a reopened ticket may touch fewer): only the ticket's repos now need the gate
    List<String> names = s.task().repos();
    List<RepoWork> current = dev.repos().stream().filter(w -> names.contains(w.repo())).toList();
    if (current.isEmpty()) {
      throw new IllegalArgumentException("Ticket chưa mở branch; bấm Bắt đầu triển khai trước");
    }
    current.forEach(this::requireCheckedOut); // before any step runs: gates take minutes, fail now rather than after the first repo
    List<QualityGate.Result> all = new ArrayList<>();
    List<String> skipped = guarded ? List.of() : s.task().flags().skippedSteps();
    List<String> outputs = new ArrayList<>();
    StringBuilder md = new StringBuilder("# Test và quality gate – " + id + "\n\n_Chạy lúc " + now() + "_\n"
        + (skipped.isEmpty() ? "" : "\n_PMO bỏ qua (môi trường test không chạy được): " + skipped + "_\n"));
    CleanCodeConfig clean = tasks.project(project).config().cleanCode();
    List<CleanReport.Part> parts = new ArrayList<>();
    Map<String, String> proved = new java.util.HashMap<>(); // BR-23
    for (RepoWork w : current) {
      Path wt = Path.of(w.worktree());
      writeBrd(project, s, w);
      String code = git.workTree(wt, w.branch()); // before the run: an edit made while the gate runs is not what passed
      List<QualityGate.Result> results = new ArrayList<>(rules.runGate(project, w.repo(), wt, git.changedLines(wt, w.baseCommit()),
          commands));
      if (goWithout != null) {
        List<QualityGate.Result> tolerated = results.stream().map(TicketGitService::withoutEnvironment).toList();
        unchecked |= !tolerated.equals(results);
        results = new ArrayList<>(tolerated);
      }
      if (clean.enabled() && passes(results, skipped, w)) { // FR-231: only once the tests pass
        parts.add(cleanGate(project, s, w, code, clean, results));
      }
      List<String> failures = results.stream().flatMap(r -> r.steps().stream())
          .filter(st -> !st.passed() && !Task.Flags.skips(skipped, st.name())).flatMap(st -> errors(st).stream()).distinct().toList();
      if (environment != null) {
        results.stream().flatMap(r -> r.steps().stream()).filter(st -> !st.passed())
            .forEach(st -> environment.learn(project, w.repo(), st.output()));
      }
      boolean passed = passes(results, skipped, w);
      CaseTests.add(proved, tests(wt, w), results);
      dev = dev.with(w.withGate(passed ? code : null, failures));
      all.addAll(results);
      md.append("\n## ").append(w.repo()).append(" – ").append(passed ? "ĐẠT" : "KHÔNG ĐẠT").append("\n\n");
      for (QualityGate.Result r : results) {
        md.append("### ").append(r.service()).append("\n\n| Bước | Lệnh | Kết quả | Thời gian |\n| --- | --- | --- | --- |\n");
        r.steps().forEach(st -> md.append("| ").append(st.name()).append(" | `").append(st.command()).append("` | ")
            .append(st.passed() ? "đạt" : "không đạt (" + st.exitCode() + ")" + (waived(st, w.waived()) ? ", chỉ lỗi PMO đã bỏ qua" : ""))
            .append(" | ").append(st.millis()).append(" ms |\n"));
        r.steps().stream().filter(st -> (!st.passed() || List.of("layering", CleanCheck.STEP).contains(st.name()))
                && !st.output().isBlank()).forEach(st -> {
              outputs.add(st.output()); // FR-151: tests.md gets the digest, evidence/ the full log
              md.append("\n<details><summary>").append(st.name()).append("</summary>\n\n```\n").append(OUT).append(outputs.size() - 1)
                  .append(OUT).append("\n```\n\n</details>\n");
            });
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
    tasks.writeDoc(project, id, "tests.md", outputs(md.toString(), outputs, true), Actor.DEVMAP);
    StringBuilder heads = new StringBuilder();
    current.forEach(w -> heads.append(w.repo()).append('@').append(git.head(Path.of(w.worktree()))).append(" tree ")
        .append(git.workTree(Path.of(w.worktree()), w.branch()), 0, 8).append(' '));
    String evidence = tasks.evidence(project, id, "gate", "Code (commit nền + cây file chưa commit): " + heads.toString().strip() + "\n\n"
        + outputs(md.toString(), outputs, false));
    if (!trial) {
      tasks.caseTests(project, id, cases -> CaseTests.cells(cases, proved, evidence));
    }
    boolean passed = dev.repos().stream().filter(w -> names.contains(w.repo())).allMatch(w -> w.gateHead() != null);
    List<String> notPassed = all.stream().flatMap(r -> r.steps().stream()).filter(st -> !st.passed()).map(QualityGate.Step::name)
        .distinct().toList();
    List<String> without = notPassed.stream().filter(n -> Task.Flags.skips(skipped, n)).toList();
    if (passed && !trial && unchecked) { // BR-31: the PMO chose to go on without the environment
      tasks.check(project, id, Task.GATE_UNCHECKED, WAIVE.get("env") + ": " + goWithout, Actor.DEVMAP);
    } else if (passed && !trial && !without.isEmpty()) { // SYNC-35: a step the PMO skipped is not a step that passed
      tasks.check(project, id, Task.GATE_UNCHECKED, WAIVE.get("env") + ": bỏ qua " + String.join(", ", without), Actor.DEVMAP);
    } else if (passed && !trial && notPassed.isEmpty()) {
      tasks.check(project, id, Task.GATE_UNCHECKED, null, Actor.DEVMAP); // passed for real, not only on errors the PMO waived
    }
    if (passed && !trial) { // SYNC-33: the environment works and the self-fix is over
      tasks.flags(project, id, f -> (f.needsPmo() != null && f.needsPmo().startsWith("Dev tự sửa thất bại") ? f.withNeedsPmo(null) : f)
          .withEnvUnavailable(null), Actor.DEVMAP, "Quality gate đạt: tự gỡ cờ môi trường và tự sửa thất bại");
    }
    recordClean(s, clean, parts, passed, trial);
    tasks.history(s, actor, null, "quality: tách lớp, phân tích tĩnh, unit test", "Chạy quality gate: " + (passed ? "đạt" : "không đạt"));
    writeChanges(project, id); // the code is not committed: changes.md is the record of what the gate ran on
    tasks.changed(project, id);
    if (!passed && !trial) {
      failed(project, id, all, skipped); // CR-04 FR-128: Dev fixes it by itself, no pop-up; past the limit it becomes a blocking flag
    }
    return all;
  }

  /** The test files this ticket touched, with the lines that are its own. */
  private List<CaseTests.TestFile> tests(Path wt, RepoWork w) {
    List<CaseTests.TestFile> out = new ArrayList<>();
    git.changedLines(wt, w.baseCommit()).forEach((file, lines) -> {
      if (isTestFile(file) && Files.isRegularFile(wt.resolve(file))) {
        try {
          out.add(new CaseTests.TestFile(file, CaseTests.pick(Files.readString(wt.resolve(file)), lines)));
        } catch (java.io.IOException e) {
          // not text or gone meanwhile: its cases stay "Chưa kiểm"
        }
      }
    });
    return out;
  }

  private static boolean passes(List<QualityGate.Result> results, List<String> skipped, RepoWork w) {
    return results.stream().allMatch(r -> r.steps().stream().allMatch(st -> st.passed() || Task.Flags.skips(skipped, st.name())
        || waived(st, w.waived())));
  }

  /** FR-231: runs the clean gate of one repo and adds its step to the results. */
  private CleanReport.Part cleanGate(String project, Stored s, RepoWork w, String code, CleanCodeConfig clean,
      List<QualityGate.Result> results) {
    long t0 = System.currentTimeMillis();
    SecretsConfig secrets = tasks.project(project).config().secrets();
    PlanItems.Table plan = PlanItems.table(repo.readDoc(s.folder(), "plan.md").orElse(""));
    CleanReport.Part part;
    try {
      part = CleanCheck.run(git, w, code, plan.items(), plan.columns().contains("create"), clean, s.task().riskLevel(),
          t -> tasks.masked(t, secrets));
    } catch (RuntimeException | StackOverflowError e) { // odd source text must not take the whole gate down (HTTP 500)
      part = CleanCheck.broken(w, e);
    }
    results.add(CleanCheck.step(part, reasons(s), System.currentTimeMillis() - t0));
    return part;
  }

  /** FR-239 / FR-250: evidence/clean-gate.json and the history lines the monthly numbers come from. */
  private void recordClean(Stored s, CleanCodeConfig clean, List<CleanReport.Part> parts, boolean passed, boolean trial) {
    if (!clean.enabled()) {
      repo.writeClean(s.folder(), null); // turned off: an old result must not reach verify.md
      return;
    }
    if (parts.isEmpty()) {
      return; // the tests failed first
    }
    CleanReport report = new CleanReport(now(), parts, null);
    String found = report.newErrors(repo.readClean(s.folder()));
    repo.writeClean(s.folder(), report);
    if (!trial && !found.isEmpty()) {
      tasks.history(s, Actor.DEVMAP, "Cổng gọn chặn: " + found);
    }
    if (passed) {
      tasks.history(s, Actor.DEVMAP, "Cổng gọn đạt. " + report.newCode());
    }
  }

  /** What Dev explained in changes.md, thing → reason (FR-230, FR-235). */
  public Map<String, String> reasons(String project, String id) {
    return reasons(tasks.stored(project, id));
  }

  private Map<String, String> reasons(Stored s) {
    return CleanReport.reasons(repo.readDoc(s.folder(), "changes.md").orElse(null));
  }

  /** FR-230: one line in changes.md on why something new was created or why a warning stays. */
  public synchronized void explain(String project, String id, String item, String reason, Actor actor) {
    String what = item == null ? "" : item.strip().replace("`", "");
    String why = reason == null ? "" : reason.strip().replaceAll("\\s+", " ");
    if (what.isEmpty() || why.length() < 10) {
      throw new IllegalArgumentException("Cần tên hàm/class/cấu hình và lý do cụ thể một dòng (ít nhất 10 ký tự)");
    }
    Stored s = tasks.stored(project, id);
    if (s.task().status() != TaskStatus.IMPLEMENT) {
      throw new IllegalArgumentException("Chỉ ghi lý do khi ticket đang triển khai");
    }
    Map<String, String> all = new java.util.LinkedHashMap<>(reasons(s));
    all.put(what, why);
    writeChanges(project, id, all);
    tasks.history(s, actor, "Lý do cho " + what + ": " + why);
  }

  /** The gate passed on exactly the code every repo of the ticket has now. */
  public boolean gatePassed(String project, String id) {
    Stored s = tasks.stored(project, id);
    List<RepoWork> mine = tasks.devState(project, s).repos().stream().filter(w -> s.task().repos().contains(w.repo())).toList();
    return !mine.isEmpty() && mine.stream().allMatch(this::gatePassed);
  }

  /** Self-check key of the simplify step: PENDING while it waits to run, then "done @hash" of the code it left. */
  public static final String SIMPLIFY = "simplify";
  public static final String PENDING = "pending";

  /** FR-240: warnings of the last clean gate that Dev neither fixed nor explained; none for lines the PMO waived. */
  public List<String> openWarnings(String project, String id) {
    Stored s = tasks.stored(project, id);
    CleanReport r = tasks.project(project).config().cleanCode().enabled() ? repo.readClean(s.folder()) : null;
    return r == null ? List.of() : r.unexplained(reasons(s)).stream().filter(v -> v.level().equals("warn")).map(Object::toString).toList();
  }

  /**
   * FR-236 / FR-241: the code passed the gate and was not simplified yet, and the ticket's level always runs the step or the gate had
   * something to say. False when the gate has not passed: the move to VERIFY then refuses as usual.
   */
  public boolean needsSimplify(String project, String id) {
    Stored s = tasks.stored(project, id);
    CleanCodeConfig cfg = tasks.project(project).config().cleanCode();
    CleanReport r = cfg.enabled() ? repo.readClean(s.folder()) : null;
    return r != null && r.numbers().added() > 0 && gatePassed(project, id)
        && !simplified(project, id).equals(s.task().checks().get(SIMPLIFY))
        && (cfg.simplify().runOn().contains(s.task().riskLevel().name()) || r.over() || !r.violations().isEmpty());
  }

  /** Value of the SIMPLIFY check for the code on disk. */
  public String simplified(String project, String id) {
    return "done @" + DocFormat.hash(fingerprint(project, id));
  }

  /** The code of the ticket as one string; equal strings = equal code. */
  public String fingerprint(String project, String id) {
    Stored s = tasks.stored(project, id);
    return String.join(",", tasks.devState(project, s).repos().stream().filter(w -> s.task().repos().contains(w.repo()))
        .map(w -> w.repo() + "@" + git.workTree(Path.of(w.worktree()), w.branch())).sorted().toList());
  }

  /**
   * FR-243 / NFR-19: judges what the simplify session left. All of it is kept only when the whole gate passes again and the diff is
   * smaller (fewer added lines or less complexity); otherwise every file goes back to the code of the last passing gate. failure: the
   * session itself broke, null when it ended well.
   */
  public synchronized CleanReport.Simplified finishSimplify(String project, String id, String failure) {
    Stored s = tasks.stored(project, id);
    DevState before = tasks.devState(project, s);
    CleanReport old = repo.readClean(s.folder());
    CleanReport.Numbers was = old == null ? new CleanReport.Numbers(0, 0, 0, 0) : old.numbers();
    CleanReport.Simplified out;
    if (gatePassed(project, id)) {
      out = new CleanReport.Simplified("unchanged", was, was, "");
    } else {
      String tests = repo.readDoc(s.folder(), "tests.md").orElse(null);
      String why;
      CleanReport.Numbers now = was;
      try {
        if (failure != null) {
          throw new IllegalStateException(failure);
        }
        List<QualityGate.Result> results = gate(project, id, Actor.DEVMAP, true);
        CleanReport after = repo.readClean(s.folder());
        now = after == null ? was : after.numbers();
        why = !gatePassed(project, id) ? "không đạt lại " + results.stream().flatMap(r -> r.steps().stream())
            .filter(st -> !st.passed()).map(QualityGate.Step::name).distinct().toList()
            : now.added() < was.added() || now.complexity() < was.complexity() ? null : "diff không nhỏ hơn (+" + was.added() + " → +"
                + now.added() + " dòng, độ phức tạp " + was.complexity() + " → " + now.complexity() + ")";
        old = why == null ? after : old;
      } catch (RuntimeException e) {
        why = "không kiểm lại được: " + firstLine(String.valueOf(e.getMessage()));
      }
      if (why != null) {
        for (RepoWork w : before.repos()) {
          if (s.task().repos().contains(w.repo()) && w.gateHead() != null) {
            git.restoreTree(Path.of(w.worktree()), w.branch(), w.gateHead());
          }
        }
        repo.writeDevState(s.folder(), before);
        if (tests != null) {
          tasks.writeDoc(project, id, "tests.md", tests, Actor.DEVMAP);
          tasks.evidence(project, id, "gate", tests); // the newest evidence is about the code that stayed, not the one undone
        }
        writeChanges(project, id);
      }
      out = new CleanReport.Simplified(why == null ? "accepted" : "rejected", was, now, why == null ? "" : why);
    }
    if (old != null) {
      repo.writeClean(s.folder(), old.withSimplified(out));
    }
    tasks.history(tasks.stored(project, id), Actor.DEVMAP, switch (out.status()) {
      case "accepted" -> "Rút gọn đạt: +" + out.before().added() + " → +" + out.after().added() + " dòng, độ phức tạp "
          + out.before().complexity() + " → " + out.after().complexity();
      case "rejected" -> "Rút gọn bị huỷ, giữ bản trước: " + out.note();
      default -> "Rút gọn: không có gì để bỏ";
    });
    return out;
  }

  /** The step's error lines, keyed by step so the same line under another step is not waived. */
  private static List<String> errors(QualityGate.Step st) {
    return com.devmap.rule.ToolOutput.errors(st.output()).stream().map(e -> st.name() + ": " + e).toList();
  }

  /** D-65: a failed step whose every error line the PMO already waived; a step with no recognisable error line never is. */
  private static boolean waived(QualityGate.Step st, List<String> waived) {
    List<String> e = errors(st);
    return !st.passed() && !e.isEmpty() && waived.containsAll(e);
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
      for (String f : files(w, git.tip(wt, w.branch()), git.uncommitted(wt))) {
        if (!CONTRACT_FILE.matcher(f).find()) {
          continue;
        }
        any = true;
        String diff = git.run(wt, "diff", w.baseCommit(), "--", f).output(); // checked out (gate): base → files on disk
        long removed = diff.lines().filter(l -> l.startsWith("-") && !l.startsWith("---")).count();
        out.append("- ").append(w.repo()).append(':').append(f).append(removed > 0 ? " — **" + removed
            + " dòng bị xoá/sửa, kiểm nơi gọi**" : " — chỉ thêm").append('\n');
        tasks.evidence(project, s.task().id(), "contract", "Contract " + w.repo() + ":" + f + "\n\n```diff\n" + diff + "\n```\n");
      }
    }
    return any ? out.toString() : out.append("Không đổi file contract.\n").toString();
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
      + "|connection timed out|testcontainers|could not resolve placeholder|không tìm thấy lệnh trên máy chạy devmap"
      + "|java_home (environment variable )?is (not|set to an invalid)|release version \\d+ not supported|invalid target release)");

  /** BR-31 "Bỏ qua gate": a step that only fails for want of the environment does not hold the ticket; it proves nothing either. */
  private static QualityGate.Result withoutEnvironment(QualityGate.Result r) {
    return new QualityGate.Result(r.service(), r.steps().stream().map(st -> st.passed() || !ENV.matcher(st.output()).find() ? st
        : new QualityGate.Step(st.name(), st.command(), true, st.exitCode(), st.millis(),
            "Bỏ qua vì thiếu môi trường (PMO chọn): " + firstLine(st.output()))).toList());
  }

  /**
   * AC-58 / FR-107: failed steps that only show a missing environment raise env_unavailable (the PMO retries or skips the step);
   * any other failure is one more self-fix attempt of Dev.
   */
  private void failed(String project, String id, List<QualityGate.Result> all, List<String> skipped) {
    List<QualityGate.Step> bad = all.stream().flatMap(r -> r.steps().stream())
        .filter(st -> !st.passed() && !Task.Flags.skips(skipped, st.name()))
        .toList();
    List<QualityGate.Step> env = bad.stream().filter(st -> ENV.matcher(st.output()).find()).toList();
    if (!bad.isEmpty() && env.size() == bad.size()) {
      if (environment != null && environment.before(project, id) != null) {
        return; // the card names what to install or fill in
      }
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
   * vouches for the current code of every repo instead of the gate, with a reason kept in tests.md and the audit log, and the
   * ticket goes to SA verification. The code is remembered by its tree, so push later commits and sends exactly what was waived.
   * kind: a key of {@link #WAIVE}; reason: more words, required for "other". Returns the reason as recorded.
   * The error lines of the last gate stay waived: a later gate of this ticket failing only on them passes, a new error still fails.
   */
  public synchronized String waiveGate(String project, String id, String kind, String reason, Actor actor) {
    if (actor != Actor.PMO) {
      throw new PmoOnlyException("Chỉ PMO được bỏ qua quality gate");
    }
    if (kind == null || !WAIVE.containsKey(kind)) {
      throw new IllegalArgumentException("Chọn lý do bỏ qua quality gate: " + String.join(" / ", WAIVE.values()));
    }
    String more = reason == null ? "" : reason.strip();
    if (more.isEmpty() && kind.equals("other")) {
      throw new IllegalArgumentException("Lý do \"khác\" cần ghi rõ");
    }
    String why = WAIVE.get(kind) + (more.isEmpty() ? "" : ": " + more);
    Stored s = tasks.stored(project, id);
    if (s.task().status() != TaskStatus.IMPLEMENT) {
      throw new IllegalArgumentException("Chỉ bỏ qua gate khi ticket đang Dev triển khai");
    }
    tasks.requireMaySkipGate(project, id);
    DevState dev = tasks.devState(project, s);
    StringBuilder heads = new StringBuilder();
    for (String name : s.task().repos()) {
      RepoWork w = dev.repo(name);
      if (w == null) {
        throw new IllegalArgumentException(name + ": chưa tạo worktree");
      }
      requireCheckedOut(w);
      String head = git.workTree(Path.of(w.worktree()), w.branch());
      dev = dev.with(w.waive(head));
      heads.append(heads.isEmpty() ? "" : ", ").append(name).append('@').append(head, 0, 8);
    }
    repo.writeDevState(s.folder(), dev);
    String note = "PMO bỏ qua quality gate (" + heads + "): " + why;
    String tests = repo.readDoc(s.folder(), "tests.md").orElse("# Test và quality gate – " + id + "\n");
    tasks.writeDoc(project, id, "tests.md", tests + "\n## PMO bỏ qua gate – " + now() + "\n\n" + note + "\n", Actor.DEVMAP);
    // without a file to link, no AC could be tied to anything and SA could only send the ticket back to Dev (AC-67)
    tasks.evidence(project, id, "gate-waived", note + "\n\nGate không chạy trên code này. AC dẫn tới file này là \"" + Brief.UNCHECKED
        + "\", không phải \"Đạt\".");
    tasks.history(s, actor, null, "quality gate, PMO duyệt ngoại lệ", note);
    tasks.caseTests(project, id, cases -> cases.stream().filter(c -> c.test().equals(Brief.WAITING))
        .collect(java.util.stream.Collectors.toMap(Brief.Case::id, c -> Brief.UNCHECKED, (a, b) -> a)));
    tasks.check(project, id, Task.GATE_UNCHECKED, why, actor); // SYNC-35: "Chưa kiểm" from now on, past DONE
    tasks.transition(project, id, TaskStatus.VERIFY.code(), actor);
    return why;
  }

  /**
   * FR-27 / FR-30 / AC-05: the PMO's confirmation is this call. The code that passed the gate and SA verification becomes the
   * ticket's one commit in every changed repo, on the branch it was coded on, and is pushed there (never a protected branch,
   * never forced); then the ticket is Done. A retry after a failed push only pushes: the commit is already there.
   */
  public View confirmPush(String project, String id, Actor actor) {
    return confirmPush(project, id, actor, false);
  }

  /** zonesSeen: the PMO confirmed the protected zones of a DevMap ticket on their own (SD-16). */
  public View confirmPush(String project, String id, Actor actor, boolean zonesSeen) {
    pushing.add(project + "/" + id); // before the lock: a close that comes now already waits its turn
    try {
      return push(project, id, actor, zonesSeen);
    } finally {
      pushing.remove(project + "/" + id);
    }
  }

  /**
   * Gate 2 of a DevMap ticket: protected zones (SD-16), tests that check less (SD-17), changed prompts (SD-18), and when the whole
   * check passed on exactly this code (SD-05; null = not yet).
   */
  public record SelfReview(List<SelfRules.Protected> protectedFiles, List<TaskService.TestNote> tests, List<String> prompts,
      String fullCheckAt) {
  }

  /**
   * SD-13 / SELF-22: the BRD of DevMap in the worktree is what the base branch has plus the entries the PMO approved, whatever an agent
   * wrote there. Before the gate, so nothing else can reach a push.
   */
  private void writeBrd(String project, Stored s, RepoWork w) {
    if (tasks.selfConfig(project) == null) {
      return;
    }
    Path wt = Path.of(w.worktree());
    List<Brd.Change> approved = tasks.approvedBrd(s);
    List<String> written = new ArrayList<>();
    try {
      java.util.Set<String> base = new java.util.TreeSet<>(git.listFiles(wt, w.baseCommit()).stream()
          .filter(f -> Brd.FILE.matcher(f).matches()).toList());
      for (String f : base) {
        String want = Brd.apply(f, git.show(wt, w.baseCommit(), f), approved);
        Path at = wt.resolve(f);
        String now = Files.exists(at) ? Files.readString(at) : "";
        if (!now.replace("\r\n", "\n").strip().equals(want.replace("\r\n", "\n").strip())) {
          Files.createDirectories(at.getParent());
          Files.writeString(at, now.contains("\r\n") ? want.replace("\r\n", "\n").replace("\n", "\r\n") : want);
          written.add(f);
        }
      }
      if (Files.isDirectory(wt.resolve("docs"))) {
        try (var files = Files.list(wt.resolve("docs"))) {
          files.map(p -> "docs/" + p.getFileName()).filter(f -> Brd.FILE.matcher(f).matches() && !base.contains(f)).findFirst()
              .ifPresent(f -> {
                throw new IllegalArgumentException(f + " là file BRD mới: chỉ PMO tạo file BRD. Bỏ file này khỏi ticket");
              });
        }
      }
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException("Không ghi được BRD: " + e.getMessage(), e);
    }
    if (!written.isEmpty()) {
      tasks.history(s, Actor.DEVMAP, null, "SD-13", "Ghi " + String.join(", ", written) + " theo nhánh nền"
          + (approved.isEmpty() ? "; agent không được sửa BRD" : " và mục PMO đã chốt: "
          + String.join(", ", approved.stream().map(Brd.Change::code).toList())));
    }
  }

  /** null for a project that is not DevMap itself. */
  public SelfReview selfReview(String project, String id) {
    if (tasks.selfConfig(project) == null) {
      return null;
    }
    Stored s = tasks.stored(project, id);
    String[] full = s.task().checks().getOrDefault(Task.FULL_CHECK, "").split(" ", 2);
    return new SelfReview(tasks.protectedFiles(project, id), tasks.weakenedTests(project, id),
        SelfRules.prompts(tasks.diffText(project, s)), full.length == 2 && full[0].equals(DocFormat.hash(fingerprint(project, id)))
            ? full[1] : null);
  }

  /** SD-05: the whole check passed on the code with this fingerprint. */
  public void fullCheckPassed(String project, String id, String fingerprint) {
    tasks.check(project, id, Task.FULL_CHECK, DocFormat.hash(fingerprint) + " " + now(), Actor.DEVMAP);
  }

  private void requireSelfReady(String project, Stored s, SelfReview self, boolean zonesSeen, Actor actor) {
    boolean waived = s.task().checks().containsKey(Task.GATE_UNCHECKED); // BRD §9.1: allowed for ordinary parts only
    if (waived) {
      tasks.requireMaySkipGate(project, s.task().id());
    } else if (self.fullCheckAt() == null) {
      throw new IllegalArgumentException("Chưa push được: bộ kiểm đầy đủ (mvn verify) chưa đạt trên code hiện tại. Xem tiến độ trên thẻ "
          + "duyệt kết quả");
    }
    if (!self.protectedFiles().isEmpty()) {
      if (!zonesSeen) {
        throw new IllegalArgumentException("Ticket sửa vùng bảo vệ của devmap: xác nhận riêng phần này trên trang ticket trước khi push");
      }
      tasks.history(s, actor, null, "SD-16 vùng bảo vệ", "PMO xác nhận riêng phần chạm vùng bảo vệ: "
          + String.join(", ", self.protectedFiles().stream().map(SelfRules.Protected::file).toList()));
    }
    if (!self.prompts().isEmpty()) {
      tasks.check(project, s.task().id(), Task.PROMPTS, String.join(", ", self.prompts()), Actor.DEVMAP);
    }
  }

  private final Set<String> pushing = java.util.concurrent.ConcurrentHashMap.newKeySet();

  /** Tickets ("project/id") being pushed right now. */
  public Set<String> pushing() {
    return Set.copyOf(pushing);
  }

  /** SYNC-09: commits are leaving the machine right now; nothing may change the ticket's status meanwhile. */
  public boolean pushing(String project, String id) {
    return pushing.contains(project + "/" + id);
  }

  private synchronized View push(String project, String id, Actor actor, boolean zonesSeen) {
    if (actor != Actor.PMO) {
      throw new PmoOnlyException("Chỉ PMO được xác nhận push");
    }
    Stored s = tasks.stored(project, id);
    if (s.task().status() != TaskStatus.WAIT_CONFIRM) {
      throw new IllegalArgumentException("Chỉ push khi ticket đang chờ PMO xác nhận");
    }
    SelfReview self = selfReview(project, id);
    if (self != null) {
      requireSelfReady(project, s, self, zonesSeen, actor);
    }
    DevState dev = tasks.devState(project, s);
    java.util.Map<String, String> state = new java.util.LinkedHashMap<>();
    List<String> errors = new ArrayList<>();
    boolean pushTests = tasks.project(project).config().room().pushTests();
    for (RepoWork w : dev.repos()) {
      Path wt = Path.of(w.worktree());
      String head = git.tip(wt, w.branch());
      String note = "";
      boolean dirty = !pending(w).isEmpty();
      if (!dirty && (head.equals(w.baseCommit()) || head.equals(w.pushedHead()))) {
        continue; // nothing to push, or already pushed
      }
      if (w.pushedHead() != null && !s.task().repos().contains(w.repo())) {
        continue; // pushed in an earlier round and no longer part of the ticket: new commits on its branch are not this ticket's
      }
      if (!gatePassed(w)) {
        throw new IllegalArgumentException(w.repo() + ": code hiện tại chưa qua quality gate và SA kiểm chứng; trả về Dev");
      }
      if (!dev.direct() && rules.isProtected(project, w.branch())) {
        throw new IllegalArgumentException(w.repo() + ": không push vào branch được bảo vệ " + w.branch());
      }
      if (dirty) { // the ticket's one commit; the tree is the one the gate passed, so the gate holds for it
        commitRepo(project, s, w.repo(), s.task().title(), actor);
        head = git.tip(wt, w.branch());
        dev = tasks.devState(project, tasks.stored(project, id)); // commitRepo cleared the scope approvals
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
      events.publishEvent(new Pushed(project, id, w.repo(), w.branch(), git.remoteUrl(wt)));
      dev = dev.with(w.withPushed(head));
      repo.writeDevState(s.folder(), dev);
      tasks.history(s, actor, w.repo(), "git.protected_branches, PMO xác nhận push",
          w.repo() + ": PMO xác nhận push " + head.substring(0, 8) + " → origin/" + w.branch() + note);
    }
    dev.repos().stream().filter(w -> w.pushedHead() != null && !state.containsKey(w.repo())
            && git.tree(Path.of(w.worktree()), w.pushedHead()).equals(w.gateHead()))
        .forEach(w -> state.put(w.repo(), "PUSHED"));
    tasks.pushState(project, id, state);
    writeChanges(project, id);
    if (!errors.isEmpty()) {
      List<String> sent = state.entrySet().stream().filter(e -> e.getValue().equals("PUSHED")).map(Map.Entry::getKey).toList();
      throw new PushFailed(state.containsValue("REJECTED"), "Chưa push được " + errors.size() + " repo, ticket chưa xong: "
          + String.join("; ", errors) + (sent.isEmpty() ? "" : ". Đã push: " + String.join(", ", sent)));
    }
    tasks.transition(project, id, TaskStatus.DONE.code(), actor);
    return view(project, id);
  }

  /**
   * PROMPT_JIRA FR-177: a last line "Refs: LB-124" naming the Jira sub-tasks of this repo (the top issue when the ticket has none),
   * while the project's Jira integration is on and the ticket is on Jira.
   */
  private String withJiraRefs(String project, TaskRepository.Stored s, String repoName, String text) {
    if (!tasks.project(project).config().jira().enabled() || text.contains("\nRefs: ")) {
      return text;
    }
    List<String> keys = com.devmap.jira.JiraStore.refs(s.folder(), repoName);
    return keys.isEmpty() ? text : text + "\n\nRefs: " + String.join(", ", keys);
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
    String message = withJiraRefs(project, s, w.repo(), rules.commitMessage(project, s.task().id(), s.task().title()) + "\n\n"
        + String.join("\n", git.log(wt, base, head)));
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
          : w.withBranch(path, hr.branch()));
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
    writeChanges(project, id, reasons(project, id));
  }

  private void writeChanges(String project, String id, Map<String, String> reasons) {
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
    tasks.writeDoc(project, id, "changes.md", md + CleanReport.reasonsSection(reasons), Actor.DEVMAP);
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
    List<Task> owners = tasks.list(project).stream()
        .filter(x -> !x.id().equals(id) && x.repos().contains(name) && x.branch().equals(current)).toList();
    owners.stream().filter(x -> x.status() == TaskStatus.IMPLEMENT || x.status() == TaskStatus.VERIFY)
        .findFirst().ifPresent(x -> {
          throw new IllegalStateException(name + ": repo đang dùng cho " + x.id() + " (nhánh " + current + "); xong ticket đó trước");
        });
    if (!dirty.isEmpty()) {
      if (owners.isEmpty()) {
        throw new IllegalStateException(name + ": repo đang ở nhánh " + current + " với " + dirty.size()
            + " file chưa commit; commit hoặc stash trước khi DevMap chuyển sang " + target);
      }
      // a ticket waiting for the PMO (push, approval, pause) needs only its code, not the checkout: set aside, still uncommitted
      git.park(main, current);
      tasks.history(tasks.stored(project, owners.get(0).id()), Actor.DEVMAP, name, null, name + ": cất " + dirty.size()
          + " file chưa commit của nhánh " + current + " (refs/devmap/parked) để " + id + " dùng repo; không commit");
    }
    git.checkout(main, target, base);
    git.unpark(main, target); // this ticket's code set aside earlier comes back on disk, uncommitted
  }

  /** A failed pull must not strand the ticket's uncommitted code in a stash: back on its branch, applied again. */
  private RuntimeException restoreKept(Path main, String target, String base, String kept, RuntimeException failure) {
    if (kept == null) {
      return failure;
    }
    try {
      if (!target.equals(git.currentBranch(main))) {
        git.checkout(main, target, base);
      }
      git.applyStash(main, kept);
      return failure;
    } catch (RuntimeException e) {
      return new IllegalStateException(failure.getMessage() + "; code chưa commit vẫn giữ trong git stash " + kept.substring(0, 8)
          + " (" + e.getMessage() + ")", failure);
    }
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
      throw new NoSuchElementException(repoName + ": ticket chưa mở branch ở repo này");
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
