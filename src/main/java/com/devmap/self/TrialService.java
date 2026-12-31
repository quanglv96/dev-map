package com.devmap.self;

import com.devmap.config.CleanCodeConfig;
import com.devmap.config.Project;
import com.devmap.config.ProjectRepository;
import com.devmap.config.ProjectService;
import com.devmap.config.ProjectService.RepoInput;
import com.devmap.config.WorkspaceRepository;
import com.devmap.git.GitService;
import com.devmap.config.ServiceDetector;
import com.devmap.secret.SecretMasker;
import com.devmap.ticket.DevState;
import com.devmap.ticket.RequestCleaner;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskRepository;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

/**
 * SD-19 → SD-21: runs a stored build beside this DevMap: another port, a home and sample projects made here from samples/shop. Its data
 * is written and read back by the DevMap that runs, which is how it learns whether going back would still work (SD-26).
 */
@Service
public class TrialService {

  /** port: where it answers. */
  public record Running(String version, int port, boolean realAgent, String since) {
  }

  /** data: null = this DevMap can still read what the build wrote, else what it cannot read. */
  public record Result(String at, String data) {
  }

  private static final List<String> SAMPLES = List.of("order-service", "payment-service", "notification-service");
  private static final int FIRST_PORT = 7071;

  private final VersionStore versions;
  private final SelfRepository repo;
  private final GitService git;
  private Process process;
  private Running running;
  private volatile String error;

  public TrialService(VersionStore versions, SelfRepository repo, GitService git) {
    this.versions = versions;
    this.repo = repo;
    this.git = git;
  }

  private Path home() {
    return repo.folder().resolve("trial");
  }

  public synchronized Running running() {
    return process != null && process.isAlive() ? running : null;
  }

  public Result result(String version) {
    return repo.read().trials().get(version);
  }

  /** samples: samples/shop of the build's code. The browser page is opened by the build itself, with its own login. */
  public synchronized Running open(String version, Path samples, boolean realAgent) {
    if (versions.get(version) == null) {
      throw new IllegalArgumentException("Không có bản " + version);
    }
    stop();
    try {
      VersionStore.delete(home());
      sampleData(home(), samples);
      int port = freePort(FIRST_PORT);
      Process p = command(version, port, realAgent).start();
      Running now = new Running(version, port, realAgent, now());
      process = p;
      running = now;
      error = null;
      p.onExit().thenRun(() -> finished(p));
      return now;
    } catch (IOException e) {
      throw new UncheckedIOException("Không mở được bản thử: " + e.getMessage(), e);
    }
  }

  ProcessBuilder command(String version, int port, boolean realAgent) throws IOException {
    Path log = Files.createDirectories(home().resolve("logs")).resolve("trial.log");
    ProcessBuilder pb = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx512m",
        "-Ddevmap.home=" + home(), "-Ddevmap.trial=true", "-Ddevmap.version=" + version,
        "-Ddevmap.trial.agent=" + (realAgent ? "real" : "fake"), "-Dstdout.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8",
        "-jar", versions.jar(version).toString(), "serve", "--no-tray", "--port", String.valueOf(port));
    pb.environment().remove("DEVMAP_OPTS");
    pb.environment().remove("JAVA_TOOL_OPTIONS");
    return pb.redirectErrorStream(true).redirectOutput(log.toFile());
  }

  public synchronized void stop() {
    if (process != null && process.isAlive()) {
      process.descendants().forEach(ProcessHandle::destroy);
      process.destroy();
      try {
        process.waitFor();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      finished(process);
    }
  }

  /** Why the last trial did not even open; null = it did. */
  public String error() {
    return error;
  }

  private synchronized void finished(Process p) {
    if (process == p) { // once, and never over the data of the next trial
      process = null;
      read(running.version());
    }
  }

  /** After the trial: the test of SD-26. Only a build that got as far as writing its address counts as tried. */
  private void read(String version) {
    String log;
    try {
      log = Files.readString(home().resolve("logs").resolve("trial.log"), StandardCharsets.UTF_8);
    } catch (IOException e) {
      log = "";
    }
    if (log.contains("DevMap: http://")) {
      Result r = new Result(now(), problem(home()));
      repo.update(s -> {
        TreeMap<String, Result> all = new TreeMap<>(s.trials());
        all.put(version, r);
        return new SelfRepository.State(s.errors(), s.ignored(), all, s.seenFailure());
      });
    } else {
      error = "Bản " + version + " không mở được:\n" + log.substring(Math.max(0, log.length() - 3000));
    }
  }

  /** What this DevMap cannot read of the projects in a home; null = everything. */
  String problem(Path home) {
    try {
      ProjectService projects = projects(home);
      TaskService tasks = tasks(projects);
      for (Project p : projects.list()) {
        if (p.error() != null) {
          return p.name() + ": " + p.error();
        }
        try (Stream<Path> folders = Files.list(Path.of(p.dataDir()).resolve("tasks"))) {
          long there = folders.filter(Files::isDirectory).count();
          List<Task> read = tasks.list(p.name());
          if (read.size() < there) {
            return p.name() + ": chỉ đọc được " + read.size() + "/" + there + " ticket";
          }
          read.forEach(t -> tasks.detail(p.name(), t.id()));
          read.forEach(t -> tasks.devState(p.name(), t.id()));
        }
      }
      return null;
    } catch (IOException | RuntimeException e) {
      return String.valueOf(e.getMessage());
    }
  }

  private ProjectService projects(Path home) {
    return new ProjectService(new WorkspaceRepository(home), new ProjectRepository(), new ServiceDetector(), git);
  }

  private TaskService tasks(ProjectService projects) {
    return new TaskService(projects, new TaskRepository(), new SecretMasker(), new RequestCleaner(), e -> { }, git);
  }

  /** Three repos without a remote (nothing to push to) and one ticket in each place a PMO looks at. */
  void sampleData(Path home, Path samples) throws IOException {
    List<RepoInput> inputs = new ArrayList<>();
    for (String name : SAMPLES) {
      Path to = home.resolve("repos").resolve(name);
      copy(samples.resolve(name), to);
      git.initSample(to);
      inputs.add(new RepoInput(to.toString(), "main"));
    }
    ProjectService projects = projects(home);
    projects.create("shop", home.resolve("data"), "#d97706", inputs);
    projects.update("shop", projects.get("shop").config().withCleanCode(CleanCodeConfig.OFF));
    TaskService tasks = tasks(projects);
    ticket(tasks, "MAU-1", "Hoàn tiền khi huỷ đơn", 0);
    ticket(tasks, "MAU-2", "Gửi email khi thanh toán xong", 1);
    ticket(tasks, "MAU-3", "Thêm mã giảm giá cho đơn hàng", 2);
  }

  private static void ticket(TaskService tasks, String code, String title, int steps) {
    String id = tasks.create("shop", "FEAT", code, title, title + " ở order-service", false, new DevState.Options(true, false, false, null))
        .task().id();
    tasks.setRepos("shop", id, List.of("order-service"), Actor.PMO);
    if (steps == 0) {
      return;
    }
    tasks.transition("shop", id, "analysis", Actor.SA);
    tasks.writeDoc("shop", id, "brief.md", """
        # %s

        ## 1. Tính năng này làm gì
        - Hiện tại: chưa có
        - Sau khi sửa: có
        - Luồng chính: đặt đơn

        ## 2. Cần sửa gì
        | Chỗ sửa | Hiện tại | Sẽ thành | Vì sao |
        |---|---|---|---|
        | Đơn hàng | chưa có | có | yêu cầu |

        ## 3. Case cần lưu ý khi code
        | Mã | Case | Phải xử lý thế nào | Nếu bỏ sót | Test |
        |---|---|---|---|---|
        | AC-1 | Đơn rỗng | Báo lỗi | Lỗi 500 | Chờ |

        ## 4. Không làm và phần bị ảnh hưởng
        Không có

        ## 5. Cần bạn quyết
        Không có
        """.formatted(title), Actor.SA);
    tasks.writeDoc("shop", id, "plan.md", "# Plan\n\n- T-1: sửa OrderService ở order-service\n", Actor.SA);
    tasks.transition("shop", id, "wait_approval", Actor.SA);
    if (steps == 2) {
      tasks.transition("shop", id, "ready", Actor.PMO);
    }
  }

  private static void copy(Path from, Path to) throws IOException {
    try (Stream<Path> files = Files.walk(from)) {
      for (Path f : files.toList()) {
        Path dest = to.resolve(from.relativize(f).toString());
        if (Files.isDirectory(f)) {
          Files.createDirectories(dest);
        } else {
          Files.copy(f, dest);
        }
      }
    }
  }

  static int freePort(int first) throws IOException {
    for (int port = first; port < first + 50; port++) {
      try (ServerSocket s = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
        return s.getLocalPort();
      } catch (IOException e) {
        // taken
      }
    }
    throw new IOException("Không còn cổng trống cho bản thử");
  }

  private static String now() {
    return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
  }
}
