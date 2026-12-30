package com.devmap.env;

import com.devmap.rule.QualityGate;
import com.devmap.rule.Rules;
import com.devmap.ticket.Task;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** What the gate of one service needs on this machine: what is missing (BR-29 → BR-31) and what its commands run with (BR-33). */
@Component
public class RepoEnvironment {

  private static final Map<String, String> LABEL = Map.of("jdk", "JDK", "node", "Node.js", "maven", "Maven", "python", "Python");
  private static final Pattern NO_VALUE = Pattern.compile("Could not resolve placeholder '([A-Za-z_][A-Za-z0-9_]*)'");
  private static final Pattern NO_SERVICE = Pattern.compile("(?i)connection refused|communications link failure|could not connect to"
      + "|unable to connect to redis");

  private final Toolbox toolbox;
  private final EnvRepository repo;
  private final EnvVars vars;

  public RepoEnvironment(Toolbox toolbox, EnvRepository repo, EnvVars vars) {
    this.toolbox = toolbox;
    this.repo = repo;
    this.vars = vars;
  }

  public Toolbox toolbox() {
    return toolbox;
  }

  public EnvVars vars() {
    return vars;
  }

  /** The commands the gate runs for a service, the install of its libraries included. */
  private static List<String> commands(Rules.Quality q, Path dir, List<String> skipped) {
    List<String> out = new ArrayList<>();
    if (q.staticAnalysis() && !Task.Flags.skips(skipped, "static")) {
      q.staticCommands().stream().filter(c -> QualityGate.runs(c, dir)).forEach(out::add);
    }
    if (q.unitTest() && !Task.Flags.skips(skipped, "unit_test")) {
      out.add(q.unitTestCommand());
    }
    if (q.integrationTest() && !Task.Flags.skips(skipped, "integration_test")) {
      out.add(q.integrationTestCommand());
    }
    out.removeIf(c -> c == null || c.isBlank());
    String install = out.isEmpty() ? null : QualityGate.installCommand(dir);
    if (install != null) {
      out.add(install);
    }
    return out;
  }

  private ProjectTools.Version version(String project, String repoName, String tool, Path root, Path dir) {
    ProjectTools.Version v = ProjectTools.version(tool, root, dir);
    String own = v.value() != null ? null : repo.read(project).versions().get(place(repoName, root, dir) + ":" + tool);
    return own == null ? v : new ProjectTools.Version(own, "bạn chọn cho " + place(repoName, root, dir));
  }

  /** "order-service", "shop/web": the service as the PMO sees it. */
  private static String place(String repoName, Path root, Path dir) {
    String at = root.relativize(dir).toString().replace('\\', '/');
    return at.isEmpty() ? repoName : repoName + "/" + at;
  }

  public void answer(String project, String place, String tool, String version) {
    if (!Need.TOOLS.contains(tool) || version == null || !version.strip().matches("\\d+(\\.\\d+){0,2}")) {
      throw new IllegalArgumentException("Phiên bản " + LABEL.getOrDefault(tool, tool) + " phải là số, ví dụ 20 hoặc 3.9.9");
    }
    repo.update(project, s -> {
      s.versions().put(place + ":" + tool, version.strip());
      return s;
    });
  }

  /** BR-29: everything the gate of this service would miss, tools first, then what needs them. */
  public List<Need> missing(String project, String repoName, Path root, String path, Rules.Quality q, List<String> skipped) {
    Path dir = path.isEmpty() ? root : root.resolve(path);
    String at = place(repoName, root, dir);
    List<String> commands = commands(q, dir, skipped);
    List<Need> out = new ArrayList<>();
    for (String tool : ProjectTools.of(commands, dir)) {
      if (!Need.TOOLS.contains(tool)) {
        if (!toolbox.has(tool)) {
          out.add(new Need("other:" + tool, "other", tool, null, at + ": lệnh gate", null, null, "Cài " + tool
              + " rồi mở lại devmap để nhận PATH mới, sau đó bấm Kiểm tra lại", repoName, path, null));
        }
        continue;
      }
      ProjectTools.Version v = version(project, repoName, tool, root, dir);
      if (toolbox.fitting(tool, v.value()) == null) {
        String source = ToolSources.name(tool);
        String label = LABEL.get(tool);
        String wanted = label + (v.value() == null ? "" : " " + v.value());
        out.add(new Need(tool + ":" + (v.value() == null ? "?" + at : v.value()), source == null ? "other" : tool, label, v.value(),
            v.value() == null ? null : v.basis().startsWith("bạn") ? v.basis() : repoName + "/" + v.basis(), source,
            source == null ? null : toolbox.folder().toString(), "Cài " + wanted
                + " bằng bộ cài của nhà phát hành rồi mở lại devmap để nhận PATH mới, sau đó bấm Kiểm tra lại",
                repoName, path, List.of(at)));
      }
    }
    if (commands.stream().anyMatch(c -> c.equals(QualityGate.installCommand(dir)))) {
      String command = QualityGate.installCommand(dir);
      out.add(new Need("libs:" + at, "libs", "Thư viện của " + at, null, command + ", đúng theo lockfile", "registry cấu hình trong dự án",
          dir.resolve("node_modules").toString(), "Chạy " + command + " trong " + dir + " rồi bấm Kiểm tra lại", repoName, path, null));
    }
    if (!commands.isEmpty()) {
      out.addAll(variables(project, repoName, dir, at));
      services(project, repoName, root, dir, at, q.integrationTest() && !Task.Flags.skips(skipped, "integration_test")).ifPresent(out::add);
    }
    return out;
  }

  private List<Need> variables(String project, String repoName, Path dir, String at) {
    Set<String> names = ProjectTools.variables(dir);
    EnvRepository.State state = repo.read(project);
    names.addAll(state.found().getOrDefault(repoName, Set.of()));
    names.remove(EnvRepository.SERVICES);
    names.removeAll(state.variables().getOrDefault(repoName, Set.of()));
    names.removeIf(n -> toolbox.machine().containsKey(n));
    return names.stream().map(n -> new Need("var:" + repoName + ":" + n, "var", n, null, "cấu hình test của " + at, null,
        "kho khoá của hệ điều hành trên máy này", "Đặt biến " + n + " trong môi trường chạy devmap rồi mở lại devmap",
        repoName, "", null)).toList();
  }

  private java.util.Optional<Need> services(String project, String repoName, Path root, Path dir, String at, boolean integration) {
    boolean failed = repo.read(project).found().getOrDefault(repoName, Set.of()).contains(EnvRepository.SERVICES);
    ProjectTools.Compose c = integration || failed ? ProjectTools.compose(root, dir) : null;
    if (c == null || c.ports().isEmpty() && !failed || !c.ports().isEmpty() && c.ports().stream().allMatch(this::open)) {
      return java.util.Optional.empty();
    }
    String names = String.join(", ", c.services());
    String guide = "Chạy docker compose -f " + c.file() + " up -d " + String.join(" ", c.services()) + " trong " + root
        + " rồi bấm Kiểm tra lại";
    return java.util.Optional.of(docker()
        ? new Need("service:" + at, "service", names, null, repoName + "/" + c.file(), "image ghi trong file này",
            "Docker trên máy này, chạy tới "
            + "khi bạn tắt", guide, repoName, c.file(), c.services())
        : new Need("other:docker", "other", "Docker", null, repoName + "/" + c.file() + ": " + names, null, null,
            "Mở Docker Desktop (hoặc cài, cần quyền quản trị) rồi bấm Kiểm tra lại", repoName, path(root, dir), null));
  }

  private static String path(Path root, Path dir) {
    return root.relativize(dir).toString().replace('\\', '/');
  }

  protected boolean open(int port) {
    try (Socket s = new Socket()) {
      s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 500);
      return true;
    } catch (IOException e) {
      return false;
    }
  }

  protected boolean docker() {
    return QualityGate.command("docker", "docker version", toolbox.folder().getParent(), 1).passed();
  }

  /** What a failed gate step says about the environment, remembered so the card can ask for it. */
  public void learn(String project, String repoName, String output) {
    Matcher m = NO_VALUE.matcher(output);
    while (m.find()) {
      String name = m.group(1);
      repo.update(project, s -> {
        EnvRepository.add(s.found(), repoName, name);
        return s;
      });
    }
    if (NO_SERVICE.matcher(output).find()) {
      repo.update(project, s -> {
        EnvRepository.add(s.found(), repoName, EnvRepository.SERVICES);
        return s;
      });
    }
  }

  /** Installs or starts one approved need; returns what was done, for history.md. Throws with the reason; nothing half done stays. */
  String provide(String project, Need n, Path root, int minutes) throws IOException, InterruptedException {
    if (n.tool()) {
      toolbox.install(n.kind(), n.version());
      return n.name() + " " + n.version() + " vào " + toolbox.folder(); // a full JDK version reads like an IP to the masker
    }
    Path dir = root;
    String command;
    if (n.kind().equals("libs")) {
      dir = n.dir().isEmpty() ? root : root.resolve(n.dir());
      command = QualityGate.installCommand(dir);
    } else {
      command = "docker compose -f \"" + n.dir() + "\" up -d --wait " + String.join(" ", n.items());
    }
    Path at = dir;
    QualityGate.Step st = command == null ? null : QualityGate.within(runEnv(project, n.repo(), root, at, List.of(command)),
        () -> QualityGate.command("deps", command, at, minutes));
    if (st != null && !st.passed()) {
      if (n.kind().equals("libs")) {
        Toolbox.delete(dir.resolve("node_modules")); // BR-35: it did not exist before (that is why it was asked for)
      }
      List<String> lines = st.output().lines().filter(l -> !l.isBlank()).toList();
      throw new IOException(String.join(" / ", lines.subList(Math.max(0, lines.size() - 3), lines.size())));
    }
    if (n.kind().equals("service")) {
      repo.update(project, s -> {
        EnvRepository.drop(s.found(), n.repo(), EnvRepository.SERVICES);
        return s;
      });
    }
    return n.name() + (command == null ? "" : ": " + command);
  }

  /** BR-33: only for commands DevMap starts. A tool the machine already has in a fitting version is used as it is. */
  public RunEnv runEnv(String project, String repoName, Path root, Path dir, List<String> commands) {
    Map<String, String> values = vars.values(project, repoName);
    Map<String, String> env = new LinkedHashMap<>(values);
    List<Path> path = new ArrayList<>();
    for (String tool : ProjectTools.of(commands, dir)) {
      Toolbox.Tool t = Need.TOOLS.contains(tool) ? toolbox.fitting(tool, version(project, repoName, tool, root, dir).value()) : null;
      if (t != null && t.own()) {
        path.addAll(Toolbox.bin(tool, t.home()));
        if (tool.equals("jdk")) {
          env.put("JAVA_HOME", t.home().toString());
        }
      }
    }
    return new RunEnv(env, path, List.copyOf(values.values()));
  }

  public RunEnv runEnv(String project, String repoName, Path root, String path, Rules.Quality q) {
    Path dir = path.isEmpty() ? root : root.resolve(path);
    return Files.isDirectory(dir) ? runEnv(project, repoName, root, dir, commands(q, dir, List.of())) : RunEnv.NONE;
  }
}
