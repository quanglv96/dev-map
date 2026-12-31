package com.devmap.self;

import com.devmap.agent.AgentService;
import com.devmap.config.ProjectService;
import com.devmap.config.RepoConfig;
import com.devmap.config.SelfConfig;
import com.devmap.git.GitService;
import com.devmap.rule.QualityGate;
import com.devmap.rule.RuleService;
import com.devmap.rule.ToolOutput;
import com.devmap.ticket.DevState.RepoWork;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskChanged;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskStatus;
import com.devmap.ticket.TicketGitService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * SD-05: the whole `mvn verify` of a DevMap ticket, once per code, in the background from the moment Dev hands over. It runs in a copy of
 * exactly that code under ~/.devmap/self/verify: the repo Dev works in, and the DevMap that is running, are not touched (SD-03).
 */
@Component
public class FullCheck {

  /** tests: how many test classes wrote their report; of: how many there are. */
  public record Progress(String since, int tests, int of) {
  }

  private record Run(String fingerprint, String since, Path dir, java.util.concurrent.atomic.AtomicBoolean cancelled) {
  }

  private static final Logger LOG = LoggerFactory.getLogger(FullCheck.class);
  private static final int TOLD = 6000;

  private final ProjectService projects;
  private final TaskService tasks;
  private final TicketGitService dev;
  private final GitService git;
  private final RuleService rules;
  private final AgentService agents;
  private final SelfRepository repo;
  private final VersionStore versions;
  private final TestEvidence evidence;
  private final Executor runner;
  private final Map<String, Run> running = new ConcurrentHashMap<>();

  @Autowired
  public FullCheck(ProjectService projects, TaskService tasks, TicketGitService dev, GitService git, RuleService rules,
      AgentService agents, SelfRepository repo, VersionStore versions, TestEvidence evidence) {
    this(projects, tasks, dev, git, rules, agents, repo, versions, evidence, Executors.newSingleThreadExecutor(r -> {
      Thread t = new Thread(r, "devmap-full-check");
      t.setDaemon(true);
      return t;
    }));
  }

  /** runner: Runnable::run in tests. */
  public FullCheck(ProjectService projects, TaskService tasks, TicketGitService dev, GitService git, RuleService rules, AgentService agents,
      SelfRepository repo, VersionStore versions, TestEvidence evidence, Executor runner) {
    this.projects = projects;
    this.tasks = tasks;
    this.dev = dev;
    this.git = git;
    this.rules = rules;
    this.agents = agents;
    this.repo = repo;
    this.versions = versions;
    this.evidence = evidence;
    this.runner = runner;
  }

  public Progress progress(String project, String id) {
    return progress(running.get(project + "/" + id));
  }

  private static Progress progress(Run r) {
    return r == null ? null : new Progress(r.since(), count(r.dir().resolve("target/surefire-reports"), "TEST-.*\\.xml"),
        count(r.dir().resolve("src/test/java"), ".*Test\\.java"));
  }

  private static int count(Path dir, String name) {
    try (Stream<Path> files = Files.walk(dir)) {
      return (int) files.filter(f -> f.getFileName().toString().matches(name)).count();
    } catch (IOException | UncheckedIOException e) {
      return 0;
    }
  }

  @EventListener
  public void onTaskChanged(TaskChanged e) {
    if (e.taskId() != null && projects.self(e.project()) != null) {
      try {
        look(e.project(), e.taskId());
      } catch (NoSuchElementException | IllegalStateException ex) {
        LOG.debug("{} {}: {}", e.project(), e.taskId(), ex.toString()); // ticket gone, or its repo cannot be read now
      }
    }
  }

  /** Starts the check when the ticket has code to check and none runs for it, stops one whose code is not what counts any more. */
  public synchronized void look(String project, String id) {
    Task t = tasks.detail(project, id).task();
    String key = project + "/" + id;
    Run now = running.get(key);
    boolean due = !t.assist() && (t.status() == TaskStatus.VERIFY || t.status() == TaskStatus.WAIT_CONFIRM)
        && !t.checks().containsKey(Task.GATE_UNCHECKED); // the PMO went on without a gate: this one could only fail the same way
    String code = due ? dev.fingerprint(project, id) : null;
    if (now != null && now.fingerprint().equals(code)) {
      return;
    }
    if (now != null) {
      now.cancelled().set(true);
      running.remove(key);
    }
    if (!due || code.isEmpty() || dev.selfReview(project, id).fullCheckAt() != null) {
      return;
    }
    Run run = new Run(code, now(), repo.folder().resolve("verify"),
        new java.util.concurrent.atomic.AtomicBoolean());
    running.put(key, run);
    runner.execute(() -> run(project, id, key, run));
  }

  private volatile Run preparing;
  private volatile String prepareError;

  public Progress preparing() {
    return progress(preparing);
  }

  /** Why the last "Chuẩn bị bản mới" gave no version. */
  public String prepareError() {
    return prepareError;
  }

  /** SD-22: the code of a commit on the base branch as a version. The same code as a build made before is that build. */
  public synchronized void prepare(String project, RepoConfig r, String commit, String tree) {
    if (preparing != null) {
      throw new IllegalArgumentException("Đang chuẩn bị một bản, chờ xong");
    }
    prepareError = null;
    String id = VersionStore.id(tree);
    if (versions.get(id) != null && evidence.has(tree)) {
      versions.add(id, null, commit, null);
      return;
    }
    Run run = new Run(tree, now(), repo.folder().resolve("verify"), new java.util.concurrent.atomic.AtomicBoolean());
    preparing = run;
    runner.execute(() -> {
      try {
        QualityGate.Step st = check(project, r.name(), r.dir(), tree, run);
        if (!st.passed()) {
          String out = ToolOutput.digest(st.output());
          prepareError = "Bộ kiểm đầy đủ không đạt trên nhánh nền:\n" + out.substring(Math.max(0, out.length() - TOLD));
        } else if (!keep(tree, commit, null)) {
          prepareError = "Lệnh kiểm đầy đủ không tạo ra target/devmap.jar";
        }
      } catch (RuntimeException e) {
        LOG.error("Không chuẩn bị được bản mới", e);
        prepareError = String.valueOf(e.getMessage());
      } finally {
        preparing = null;
      }
    });
  }

  /** The stored build of exactly the ticket's code now, null when there is none. */
  public String version(String project, String id) {
    return tasks.devState(project, id).repos().stream().findFirst().map(w -> VersionStore.id(tree(dev.fingerprint(project, id), w.repo())))
        .filter(v -> versions.get(v) != null).orElse(null);
  }

  public TrialService.Result trial(String project, String id) {
    String v = version(project, id);
    return v == null ? null : repo.read().trials().get(v);
  }

  private static String tree(String fingerprint, String repoName) {
    return fingerprint.replaceFirst("^.*?" + java.util.regex.Pattern.quote(repoName) + "@(\\w+).*$", "$1");
  }

  private static String now() {
    return java.time.LocalDateTime.now().toString().substring(11, 16);
  }

  private QualityGate.Step check(String project, String repoName, Path from, String tree, Run run) {
    SelfConfig self = projects.self(project);
    unpack(from, tree, run);
    QualityGate.Step st = QualityGate.cancellable(run.cancelled()::get, () -> rules.runCommand(project, repoName, "full_check",
        self.fullCommand(), run.dir(), self.fullMinutes()));
    if (!run.cancelled().get()) {
      evidence.record(tree, run.dir()); // SD-11, also of a failed check
    }
    return st;
  }

  private boolean keep(String tree, String commit, String ticket) {
    Path jar = repo.folder().resolve("verify").resolve("target").resolve("devmap.jar");
    return Files.isRegularFile(jar) && versions.add(VersionStore.id(tree), jar, commit, ticket) != null;
  }

  private void run(String project, String id, String key, Run run) {
    String failed = null;
    try {
      SelfConfig self = projects.self(project);
      for (RepoWork w : tasks.devState(project, id).repos()) {
        String tree = tree(run.fingerprint(), w.repo());
        QualityGate.Step st = check(project, w.repo(), Path.of(w.worktree()), tree, run);
        if (run.cancelled().get()) {
          return;
        }
        String file = tasks.evidence(project, id, "full-check", "Bộ kiểm đầy đủ `" + self.fullCommand() + "`, cây file " + tree + ": "
            + (st.passed() ? "ĐẠT" : "KHÔNG ĐẠT") + ", " + st.millis() / 1000 + " giây\n\n```\n" + st.output() + "\n```\n");
        if (!st.passed()) {
          String out = ToolOutput.digest(st.output());
          failed = "Bằng chứng: " + file + "\n\n" + out.substring(Math.max(0, out.length() - TOLD));
        } else {
          keep(tree, null, id); // what "Mở bản thử" at gate 2 opens
        }
      }
    } catch (CancellationException e) {
      return;
    } catch (RuntimeException e) {
      LOG.error("Không chạy được bộ kiểm đầy đủ của {}", key, e);
      failed = "devmap không chạy được bộ kiểm: " + e.getMessage();
    } finally {
      running.remove(key, run);
    }
    try {
      if (failed == null) {
        dev.fullCheckPassed(project, id, run.fingerprint());
      } else if (!run.cancelled().get()) {
        agents.fullCheckFailed(project, id, failed);
      }
    } catch (RuntimeException e) {
      LOG.warn("Không ghi được kết quả bộ kiểm đầy đủ của {}: {}", key, e.toString());
    }
  }

  /** The code of tree in the check folder. Only what is slow to fetch and never part of the code is kept from the last time. */
  private void unpack(Path from, String tree, Run run) {
    Path dir = run.dir();
    try {
      Files.createDirectories(dir);
      try (Stream<Path> old = Files.list(dir)) {
        for (Path p : old.filter(x -> !x.getFileName().toString().matches("node_modules|target")).toList()) {
          delete(p);
        }
      }
      if (Files.isDirectory(dir.resolve("target"))) {
        try (Stream<Path> built = Files.list(dir.resolve("target"))) {
          for (Path p : built.filter(x -> !x.getFileName().toString().equals("node")).toList()) {
            delete(p);
          }
        }
      }
      Path zip = Files.createTempFile("devmap-code", ".zip");
      try {
        git.archive(from, tree, zip);
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
          copy(in, dir);
        }
      } finally {
        Files.deleteIfExists(zip);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Không chuẩn bị được " + dir + ": " + e.getMessage(), e);
    }
  }

  private static void copy(ZipInputStream in, Path dir) throws IOException {
    for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
      Path to = dir.resolve(e.getName()).normalize();
      if (!to.startsWith(dir)) {
        throw new IOException("Đường dẫn lạ trong cây file: " + e.getName());
      }
      if (e.isDirectory()) {
        Files.createDirectories(to);
      } else {
        Files.createDirectories(to.getParent());
        Files.copy(in, to);
        if (e.getName().equals("mvnw")) {
          to.toFile().setExecutable(true); // a zip read this way has no file modes
        }
      }
    }
  }

  private static void delete(Path root) throws IOException {
    try (Stream<Path> all = Files.walk(root)) {
      for (Path p : all.sorted(java.util.Comparator.reverseOrder()).toList()) {
        Files.delete(p);
      }
    }
  }
}
