package com.devmap.self;

import com.devmap.agent.AgentService;
import com.devmap.config.Project;
import com.devmap.config.ProjectService;
import com.devmap.config.RepoConfig;
import com.devmap.config.Trial;
import com.devmap.env.EnvService;
import com.devmap.git.GitService;
import com.devmap.graph.GraphService;
import com.devmap.launcher.Launcher;
import com.devmap.orchestration.Orchestrator;
import com.devmap.rule.RuleService;
import com.devmap.rule.SelfRules;
import com.devmap.secret.SecretMasker;
import com.devmap.sync.SyncService;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import com.devmap.ticket.TicketGitService;
import com.devmap.tray.StartupShortcut;
import com.devmap.view.TicketViews;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * SD-23 → SD-28: the PMO's "Cập nhật" and "Quay lại". This DevMap checks that nothing runs, saves the data and says what the next build
 * must be able to read; the launcher does the switch and judges it. Also the other side of that: what a build being switched to answers.
 */
@Service
public class UpdateService {

  /** needsTrial: why the PMO has to open it as a trial first (SD, §9.2); dataProblem: SD-26, null = going back keeps everything. */
  public record Candidate(String id, String commit, String ticket, String added, boolean current, boolean previous, List<String> changes,
      String needsTrial, String triedAt, String dataProblem) {
  }

  /** launcher: false = started without it, only setup.cmd changes that. waiting: "Cập nhật khi rảnh" towards this version. */
  public record Overview(boolean launcher, String running, List<Candidate> versions, List<String> busy, String waiting,
      TrialService.Running trial, String trialError, VersionStore.State state, FullCheck.Progress preparing, String prepareError) {
  }

  /** busy: not empty = nothing was done, these are still running. */
  public record Started(boolean started, List<String> busy) {
  }

  private static final Logger LOG = LoggerFactory.getLogger(UpdateService.class);
  private static final int BACKUPS = 3;
  private static final int CHANGES = 50;
  private static final Set<String> NOT_SAVED = Set.of("tools", "self", "versions", "logs", "sessions", "jdtls", "backups", "worktrees",
      "serve.lock", "serve.url", "launcher");

  private final ProjectService projects;
  private final TaskService tasks;
  private final TicketGitService dev;
  private final AgentService agents;
  private final Orchestrator lane;
  private final RuleService rules;
  private final GraphService graphs;
  private final SyncService sync;
  private final TicketViews views;
  private final GitService git;
  private final VersionStore versions;
  private final TrialService trials;
  private final FullCheck full;
  private final RunningVersion running;
  private final SelfRepository repo;
  private final SecretMasker masker;
  private volatile String waiting;
  private volatile Runnable work;
  private volatile Runnable leave = () -> System.exit(Launcher.SWITCH);

  public UpdateService(ProjectService projects, TaskService tasks, TicketGitService dev, AgentService agents, Orchestrator lane,
      RuleService rules, GraphService graphs, SyncService sync, TicketViews views, GitService git, VersionStore versions,
      TrialService trials, FullCheck full, RunningVersion running, SelfRepository repo, SecretMasker masker) {
    this.projects = projects;
    this.tasks = tasks;
    this.dev = dev;
    this.agents = agents;
    this.lane = lane;
    this.rules = rules;
    this.graphs = graphs;
    this.sync = sync;
    this.views = views;
    this.git = git;
    this.versions = versions;
    this.trials = trials;
    this.full = full;
    this.running = running;
    this.repo = repo;
    this.masker = masker;
  }

  @Autowired(required = false)
  private EnvService env;

  /** devmap serve: how this process ends for a switch (the tray icon goes first). */
  public void onLeave(Runnable leave) {
    this.leave = leave;
  }

  static boolean launched() {
    return System.getProperty("devmap.launcher") != null;
  }

  // ---------------------------------------------------------------- the tab

  public Overview overview() {
    VersionStore.State s = versions.state();
    return new Overview(launched() || Trial.on(), System.getProperty("devmap.version"),
        versions.list().stream().map(v -> candidate(v, s)).toList(), busy(), waiting, trials.running(),
        trials.error(), s, full.preparing(), full.prepareError());
  }

  private Candidate candidate(VersionStore.Version v, VersionStore.State s) {
    TrialService.Result tried = trials.result(v.id());
    Path clone = cloneDir();
    boolean now = v.id().equals(System.getProperty("devmap.version"));
    boolean before = v.id().equals(s.previous());
    return new Candidate(v.id(), v.commit(), v.ticket(), v.added(), now, before, clone == null || v.commit() == null || now ? List.of()
        : git.subjects(clone, running.get().commit(), v.commit(), CHANGES), now || before ? null : needsTrial(clone, v),
        tried == null ? null : tried.at(), tried == null ? null : tried.data());
  }

  private Path cloneDir() {
    String self = projects.selfProject();
    Path dir = self == null ? null : projects.get(self).config().repos().get(0).dir();
    return dir != null && git.isRepository(dir) ? dir : null;
  }

  /** BRD §9.2: a change of a protected zone or of the pages is tried out before it is used; not knowing counts as one. */
  private String needsTrial(Path clone, VersionStore.Version v) {
    if (trials.result(v.id()) != null || v.commit() == null) {
      return null;
    }
    String from = running.get().commit();
    if (clone == null || !git.hasCommit(clone, from) || !git.hasCommit(clone, v.commit())) {
      return "không so được với bản đang chạy";
    }
    List<String> files = git.differences(clone, from, v.commit());
    return SelfRules.anyProtected(files) ? "chạm vùng bảo vệ" : files.stream().anyMatch(f -> f.startsWith("src/main/resources/static/"))
        ? "sửa giao diện" : null;
  }

  /** "Chuẩn bị bản mới": the newest code of the base branch, checked whole and built in the background, unless that exists already. */
  public void prepare() {
    String self = projects.selfProject();
    if (self == null) {
      throw new IllegalArgumentException("Chưa đăng ký devmap làm dự án");
    }
    RepoConfig r = projects.get(self).config().repos().get(0);
    String error = git.fetch(r.dir());
    if (error != null) {
      throw new IllegalArgumentException("Không lấy được code mới: " + error);
    }
    String commit = git.resolveBranch(r.dir(), r.baseBranch());
    if (commit == null) {
      throw new IllegalArgumentException("Không thấy nhánh " + r.baseBranch());
    }
    full.prepare(self, r, commit, git.tree(r.dir(), commit));
  }

  public TrialService.Running openTrial(String id, boolean realAgent) {
    VersionStore.Version v = versions.get(id);
    if (v == null) {
      throw new IllegalArgumentException("Không có bản " + id);
    }
    return trials.open(id, samples(), realAgent);
  }

  public void stopTrial() {
    trials.stop();
  }

  /** samples/shop as committed on the base branch of the clone. */
  private Path samples() {
    Path clone = cloneDir();
    if (clone == null) {
      throw new IllegalArgumentException("Chưa đăng ký devmap làm dự án");
    }
    Path dir = clone.resolve("samples").resolve("shop");
    if (!Files.isDirectory(dir)) {
      throw new IllegalArgumentException("Không thấy dữ liệu mẫu " + dir);
    }
    return dir;
  }

  // ---------------------------------------------------------------- update (SD-23, SD-24)

  /** What must end before DevMap may stop. */
  public List<String> busy() {
    List<String> out = new ArrayList<>();
    for (Project p : projects.list()) {
      if (p.error() == null) {
        agents.activity(p.name()).working().forEach((id, role) -> out.add(p.name() + "/" + id + ": phiên " + role));
        if (sync.syncing(p.name())) {
          out.add(p.name() + ": đang đồng bộ");
        }
      }
    }
    dev.pushing().forEach(k -> out.add(k + ": đang push"));
    if (rules.runningCount() > 0) {
      out.add(rules.runningCount() + " lượt quality gate hoặc bộ kiểm");
    }
    if (env != null && env.installing()) {
      out.add("đang cài công cụ còn thiếu");
    }
    if (graphs.indexing()) {
      out.add("đang quét chỉ mục");
    }
    return out;
  }

  /**
   * whenIdle: opens no new session from now on and switches when the running ones have ended; else a busy DevMap only answers what
   * runs. dataLossSeen: the PMO read that going back would lose changes (SD-26).
   */
  public synchronized Started update(String id, boolean whenIdle, boolean dataLossSeen) {
    if (!launched()) {
      throw new IllegalArgumentException("devmap chưa chạy qua bộ khởi động. Chạy setup.cmd một lần rồi mở lại devmap bằng DevMap.cmd");
    }
    VersionStore.Version v = versions.get(id);
    if (v == null) {
      throw new IllegalArgumentException("Không có bản " + id);
    }
    Candidate c = candidate(v, versions.state());
    if (c.current()) {
      throw new IllegalArgumentException("Bản này đang chạy");
    }
    if (v.commit() == null && !c.previous()) {
      throw new IllegalArgumentException("Code của bản này chưa có trên nhánh nền: push và merge trước, rồi bấm Chuẩn bị bản mới");
    }
    if (c.needsTrial() != null) {
      throw new IllegalArgumentException("Phải mở bản thử trước khi cập nhật: " + c.needsTrial());
    }
    if (c.dataProblem() != null && !dataLossSeen) {
      throw new IllegalArgumentException("Bản này ghi dữ liệu mà bản đang chạy không đọc được (" + c.dataProblem()
          + "): quay lại sẽ mất thay đổi phát sinh sau khi cập nhật. Xác nhận riêng điều này trước");
    }
    hold(true); // first, or a session could start between the look and the stop
    List<String> busy = busy();
    if (busy.isEmpty()) {
      go(id);
      return new Started(true, List.of());
    }
    if (!whenIdle) {
      hold(false);
      return new Started(false, busy);
    }
    boolean asked = waiting != null;
    waiting = id;
    if (!asked) {
      waitUntilIdle();
    }
    return new Started(false, busy);
  }

  public synchronized void cancel() {
    if (waiting != null) {
      waiting = null;
      hold(false);
    }
  }

  private void hold(boolean on) {
    if (on || waiting == null) {
      agents.hold(on);
      lane.hold(on);
    }
  }

  private void waitUntilIdle() {
    var timer = Executors.newSingleThreadScheduledExecutor(r -> {
      Thread t = new Thread(r, "devmap-update-wait");
      t.setDaemon(true);
      return t;
    });
    timer.scheduleWithFixedDelay(() -> {
      try {
        if (whenIdle()) {
          timer.shutdown();
        }
      } catch (RuntimeException e) {
        LOG.error("Không cập nhật được", e);
      }
    }, 2, 2, TimeUnit.SECONDS);
  }

  /** True once there is nothing more to wait for: switched, or cancelled. */
  public synchronized boolean whenIdle() {
    if (waiting == null) {
      return true;
    }
    if (!busy().isEmpty()) {
      return false;
    }
    try {
      go(waiting);
      return true;
    } catch (RuntimeException e) {
      cancel(); // the backup failed: DevMap goes on as it is
      throw e;
    }
  }

  private void go(String id) {
    try {
      String from = keepRunning();
      backup();
      Properties r = expected();
      if (from != null) {
        r.setProperty("from", from);
      }
      r.setProperty("to", id);
      versions.request(r);
    } catch (RuntimeException e) {
      hold(false);
      throw e;
    }
    trials.stop();
    leave.run();
  }

  /** P3: before the first update the build that runs is no stored version yet; it becomes one, so there is something to go back to. */
  private String keepRunning() {
    if (System.getProperty("devmap.version") == null) {
      Path jar = Path.of(System.getProperty("java.class.path").split(java.io.File.pathSeparator)[0]);
      if (Files.isRegularFile(jar)) {
        try {
          return versions.add("goc-" + Launcher.sha256(jar).substring(0, 8), jar, running.get().commit(), null).id();
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
      }
    }
    return null;
  }

  /** What the next build is measured by: tickets per project, and rules (INV) broken already where this machine may write. */
  Properties expected() {
    Properties p = new Properties();
    for (Project x : projects.list()) {
      if (x.error() == null) {
        p.setProperty("tickets." + x.name(), String.valueOf(tasks.list(x.name()).size()));
        if (!sync.readOnly(x.name())) {
          p.setProperty("inv." + x.name(), String.valueOf(views.violations(x.name()).size()));
        }
      }
    }
    return p;
  }

  /** ~/.devmap/backups/&lt;time&gt;: every project's data folder and DevMap's own settings. For the PMO; nothing restores it by itself. */
  void backup() {
    Path all = repo.folder().resolveSibling("backups");
    try {
      Path to = Files.createDirectories(all.resolve(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"))));
      for (Project p : projects.list()) {
        if (p.error() == null) {
          try (OutputStream out = Files.newOutputStream(to.resolve(p.name() + ".zip"))) {
            sync.export(p.name(), out);
          }
        }
      }
      try (Stream<Path> own = Files.list(all.getParent())) {
        for (Path f : own.filter(x -> !NOT_SAVED.contains(x.getFileName().toString())).toList()) {
          copy(f, to.resolve("home").resolve(f.getFileName().toString()));
        }
      }
      try (Stream<Path> old = Files.list(all)) {
        for (Path f : old.sorted(Comparator.reverseOrder()).skip(BACKUPS).toList()) {
          VersionStore.delete(f);
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Không sao lưu được dữ liệu, chưa cập nhật: " + e.getMessage(), e);
    }
  }

  private static void copy(Path from, Path to) throws IOException {
    try (Stream<Path> files = Files.walk(from)) {
      for (Path f : files.toList()) {
        Path dest = to.resolve(from.relativize(f).toString());
        if (Files.isDirectory(f)) {
          Files.createDirectories(dest);
        } else {
          Files.createDirectories(dest.getParent());
          Files.copy(f, dest);
        }
      }
    }
  }

  // ---------------------------------------------------------------- the build being switched to (SD-24, SD-25)

  /** serve: starts working now, or, while the launcher still judges this build, only once it was accepted. */
  public void work(Runnable work) {
    if (Boolean.getBoolean("devmap.trying")) {
      this.work = work;
    } else {
      work.run();
    }
  }

  public synchronized void accept() {
    Runnable w = work;
    work = null;
    if (w != null) {
      w.run();
    }
  }

  /** "project tickets broken" per project, "! project reason" for one that cannot be read. inv: projects whose rules are to be checked. */
  public String check(String inv) {
    StringBuilder out = new StringBuilder();
    List<String> rulesOf = Arrays.asList(inv == null ? new String[0] : inv.split(","));
    for (Project p : projects.list()) {
      try {
        if (p.error() != null) {
          throw new IllegalStateException(p.error());
        }
        List<Task> all = tasks.list(p.name());
        all.forEach(t -> tasks.detail(p.name(), t.id()));
        int broken = 0;
        if (rulesOf.contains(p.name())) {
          if (work != null) {
            agents.restore(p.name()); // queue and schedules first, or every ticket in them looks forgotten
          }
          broken = views.violations(p.name()).size();
        }
        out.append(p.name()).append(' ').append(all.size()).append(' ').append(broken).append('\n');
      } catch (RuntimeException e) {
        out.append("! ").append(p.name()).append(' ').append(String.valueOf(e.getMessage()).replaceAll("\\s+", " ")).append('\n');
      }
    }
    return out.toString();
  }

  /**
   * SELF-14: a build was taken back. Its DevMap tickets were done but do not work: they open again with the reason and the log. No agent
   * starts; the PMO decides. False = not known yet whether this machine may write there, ask again.
   */
  public boolean afterFailure() {
    VersionStore.State s = versions.state();
    String mark = s.failed() + " " + s.failedAt();
    String self = projects.selfProject();
    if (s.failed() == null || mark.equals(repo.read().seenFailure()) || self == null) {
      return true;
    }
    if (!sync.opened(self)) {
      return false;
    }
    if (sync.readOnly(self)) {
      return true;
    }
    VersionStore.Version bad = versions.get(s.failed());
    Path clone = cloneDir();
    String now = running.get().commit();
    if (bad != null && bad.commit() != null && clone != null && !s.failedWhy().startsWith("Máy tắt")) {
      String text = masker.mask("Bản devmap " + bad.id() + " có ticket này không chạy được, đã quay lại bản trước.\n\nLý do: "
          + s.failedWhy() + "\n\nLog:\n```\n" + (s.failedLog() == null ? "" : s.failedLog().strip()) + "\n```").text();
      for (Task t : tasks.list(self)) {
        List<String> commits = tasks.devState(self, t.id()).commits();
        if (t.status() == TaskStatus.DONE && !commits.isEmpty()) {
          String last = commits.get(commits.size() - 1);
          if (Boolean.TRUE.equals(git.contains(clone, bad.commit(), t.id(), last))
              && !Boolean.TRUE.equals(git.contains(clone, now, t.id(), last))) {
            tasks.reopen(self, t.id(), "bug", text, Actor.PMO); // the update the PMO pressed brought it back
          }
        }
      }
    }
    repo.update(x -> new SelfRepository.State(x.errors(), x.ignored(), x.trials(), mark));
    return true;
  }

  /** Windows: "chạy cùng máy" made before the launcher starts the old build; it is written again to start the launcher. */
  public void keepShortcut(StartupShortcut shortcut, int port) {
    if (launched() && shortcut.enabled()) {
      try {
        shortcut.set(true, port);
      } catch (IOException e) {
        LOG.warn("Không cập nhật được shortcut khởi động cùng máy: {}", e.toString());
      }
    }
  }
}
