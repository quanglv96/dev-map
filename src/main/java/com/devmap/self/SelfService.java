package com.devmap.self;

import com.devmap.agent.AgentService;
import com.devmap.agent.ChatMessage;
import com.devmap.agent.TokenLog;
import com.devmap.config.Project;
import com.devmap.config.ProjectConfig;
import com.devmap.config.ProjectService;
import com.devmap.config.ProjectService.RepoInput;
import com.devmap.config.RepoConfig;
import com.devmap.config.SelfConfig;
import com.devmap.config.ServiceInfo;
import com.devmap.git.GitService;
import com.devmap.rule.RuleService;
import com.devmap.rule.Rules;
import com.devmap.secret.SecretMasker;
import com.devmap.self.SelfRepository.ErrorEntry;
import com.devmap.self.SelfRepository.State;
import com.devmap.sync.SyncService;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import com.devmap.ticket.TicketGitService;
import com.devmap.tray.StartupShortcut;
import com.devmap.view.TicketView;
import com.devmap.view.TicketViews;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * BRD "devmap tự phát triển", stage S1: DevMap as one of its own projects (SD-01), what went wrong in it (SD-06 → SD-08) and tickets of
 * other projects stuck on its bugs (SD-09). Nothing here starts an agent or updates DevMap by itself.
 */
@Service
public class SelfService {

  /** kind: error | stalled | repeated | cost. project, ticket: where it happened, null for an error of DevMap as a whole. */
  public record Health(String key, String kind, String title, String detail, int count, String last, String project, String ticket) {
  }

  /** codeDone and running are two separate milestones; running null = this DevMap cannot tell. watch: SD-18 "Cần theo dõi". */
  public record Ticket(String id, String title, String status, boolean codeDone, Boolean running, double costUsd, String watch) {
  }

  public record Overview(String project, RunningVersion.Version version, String suggestedSource, String suggestedData, SelfConfig config,
      List<Health> health, List<Ticket> tickets) {
  }

  /** What the page knows about the moment: at is "yyyy-MM-dd HH:mm:ss", errorKey a health item the PMO starts from. */
  public record ReportRequest(String project, String ticket, String action, String error, String at, String errorKey) {
  }

  /** Masked already; masked: how many values were hidden. */
  public record Draft(String title, String text, String attachment, int masked) {
  }

  public record CreateRequest(String title, String text, String attachment, String project, String ticket, boolean blocks,
      String errorKey) {
  }

  private static final Logger LOG = LoggerFactory.getLogger(SelfService.class);
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
  private static final Pattern LOG_TIME = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2})[T ](\\d{2}:\\d{2}:\\d{2})");
  private static final int LOG_LINES = 80;
  private static final String FIXED = " fixed";

  private final ProjectService projects;
  private final TaskService tasks;
  private final TicketGitService dev;
  private final RuleService rules;
  private final GitService git;
  private final AgentService agents;
  private final TicketViews views;
  private final SyncService sync;
  private final SecretMasker masker;
  private final SelfRepository repo;
  private final RunningVersion version;
  private final FullCheck full;

  public SelfService(ProjectService projects, TaskService tasks, TicketGitService dev, RuleService rules, GitService git,
      AgentService agents, TicketViews views, SyncService sync, SecretMasker masker, SelfRepository repo, RunningVersion version,
      FullCheck full) {
    this.projects = projects;
    this.tasks = tasks;
    this.dev = dev;
    this.rules = rules;
    this.git = git;
    this.agents = agents;
    this.views = views;
    this.sync = sync;
    this.masker = masker;
    this.repo = repo;
    this.version = version;
    this.full = full;
  }

  // ---------------------------------------------------------------- the project (SD-01 → SD-05)

  /**
   * Clones the source into ~/.devmap/self/devmap and registers it as an ordinary project. source: a git URL or a folder; a folder's own
   * origin becomes the origin of the clone, so a push goes where the PMO's pushes go and the source folder is never written.
   */
  public Project register(String dataRoot, String source, String baseBranch) {
    if (projects.selfProject() != null) {
      throw new IllegalArgumentException("devmap đã được đăng ký: dự án " + projects.selfProject());
    }
    if (dataRoot == null || dataRoot.isBlank() || source == null || source.isBlank()) {
      throw new IllegalArgumentException("Cần folder dữ liệu và nguồn code của devmap");
    }
    String from = source.strip();
    boolean url = from.matches("[\\w+.-]+://.*|[^/\\\\]+@[^/\\\\]+:.*");
    if (!url && !git.isRepository(Path.of(from))) {
      throw new IllegalArgumentException(from + " không phải git repo hay địa chỉ git");
    }
    Path local = url ? null : Path.of(from).toAbsolutePath().normalize();
    String origin = local == null ? from : git.remoteUrl(local) == null ? local.toString() : git.remoteUrl(local);
    refuseSharedRepo(origin);
    Path clone = repo.folder().resolve("devmap");
    if (!git.isRepository(clone)) {
      if (Files.exists(clone)) {
        throw new IllegalArgumentException(clone + " đã có nhưng không phải git repo; xem lại rồi xoá hoặc đổi tên thư mục này");
      }
      git.cloneRepo(local == null ? from : local.toString(), clone);
      git.setOrigin(clone, origin);
      if (local != null) {
        git.copyIdentity(local, clone);
      }
    }
    String base = baseBranch == null || baseBranch.isBlank() ? git.currentBranch(clone) : baseBranch.strip();
    Project p = projects.create("devmap", Path.of(dataRoot.strip()), "#0f766e", List.of(new RepoInput(clone.toString(), base)));
    // samples/ holds services of the test project; DevMap itself is the one at the root
    ProjectConfig cfg = p.config();
    RepoConfig only = cfg.repos().get(0).withServices(List.of(new ServiceInfo("devmap", "", "maven")));
    projects.update("devmap", cfg.withRepos(List.of(only)));
    projects.saveSelf("devmap", SelfConfig.DEFAULT);
    Rules def = rules.projectDefault("devmap");
    Rules.Quality q = def.quality();
    rules.saveDefault("devmap", new Rules("maven", def.git(), new Rules.Quality(q.layering(), true,
        List.of("mvn -q -DskipTests checkstyle:check"), true,
        "mvn -q test \"-Dtest=" + RuleService.RELATED + "\" -Dsurefire.failIfNoSpecifiedTests=false",
        false, "", 30), def.scope()));
    return projects.get("devmap");
  }

  /** One folder per remote on a machine (FR-51): another project with this repo would be moved to the clone. */
  private void refuseSharedRepo(String origin) {
    String key = RepoConfig.normalize(origin);
    projects.list().stream().filter(p -> p.config() != null).forEach(p -> p.config().repos().stream()
        .filter(r -> r.remote() != null && RepoConfig.normalize(r.remote()).equals(key)).findFirst().ifPresent(r -> {
          throw new IllegalArgumentException("Dự án " + p.name() + " đang dùng repo này (" + r.name() + "). Gỡ repo khỏi dự án đó trước, "
              + "vì devmap cần một bản sao riêng");
        }));
  }

  public SelfConfig setCostLimit(double usd) {
    String self = required();
    if (!(usd >= 1 && usd <= 1000)) {
      throw new IllegalArgumentException("Mức cảnh báo chi phí phải từ 1 đến 1000 USD");
    }
    SelfConfig c = projects.self(self);
    projects.saveSelf(self, new SelfConfig(usd, c.fullCommand(), c.fullMinutes(), c.issued()));
    return projects.self(self);
  }

  private String required() {
    String self = projects.selfProject();
    if (self == null) {
      throw new IllegalArgumentException("Chưa đăng ký devmap làm dự án: mở trang chính, tab \"devmap tự phát triển\"");
    }
    return self;
  }

  // ---------------------------------------------------------------- the tab

  public Overview overview() {
    String self = projects.selfProject();
    refreshBlocked();
    Path source = source();
    return new Overview(self, version.get(), source == null ? null : source.toString(), projects.list().stream()
        .filter(p -> p.error() == null).findFirst().map(p -> Path.of(p.dataDir()).getParent().toString()).orElse(null),
        self == null ? null : projects.self(self), health(), self == null ? List.of() : tickets(self));
  }

  /** The source folder the running jar was built in (…/target/devmap.jar), null when it lies somewhere else. */
  private Path source() {
    Path jar = StartupShortcut.jar();
    Path root = jar.getParent() == null ? null : jar.getParent().getParent();
    return root != null && Files.exists(root.resolve("pom.xml")) && git.isRepository(root) ? root : null;
  }

  private List<Ticket> tickets(String self) {
    Map<String, Double> cost = costs(self);
    return tasks.list(self).stream().map(t -> new Ticket(t.id(), t.title(), t.status().code(), t.status() == TaskStatus.DONE,
        t.status() == TaskStatus.DONE ? running(self, t.id()) : Boolean.FALSE, cost.getOrDefault(t.id(), 0.0),
        t.checks().get(Task.PROMPTS))).toList();
  }

  /** Whether the DevMap that runs now has the ticket's code. */
  public Boolean running(String self, String id) {
    List<String> commits = tasks.devState(self, id).commits();
    String now = version.get().commit();
    Path clone = projects.get(self).config().repos().get(0).dir();
    return now == null || commits.isEmpty() || !git.isRepository(clone) ? null
        : git.contains(clone, now, id, commits.get(commits.size() - 1));
  }

  private Map<String, Double> costs(String project) {
    Map<String, Double> out = new TreeMap<>();
    agents.tokens(project, null, null).byTicket().forEach((TokenLog.Row r) -> out.put(r.key(), r.costUsd()));
    return out;
  }

  /** SD-06 / SD-08 / SD-30: counted from what is on disk, no agent involved. */
  public List<Health> health() {
    State state = repo.read();
    String build = String.valueOf(version.get().commit());
    List<Health> out = new ArrayList<>();
    for (ErrorEntry e : state.errors()) {
      if (!e.version().equals(state.ignored().get(e.key()))) {
        out.add(new Health(e.key(), "error", e.type() + " ở " + e.place(), e.message(), e.count(), e.last(), null, null));
      }
    }
    for (Project p : projects.list()) {
      if (p.error() != null || p.config() == null) {
        continue;
      }
      try {
        of(p.name()).stream().filter(h -> !build.equals(state.ignored().get(h.key()))).forEach(out::add);
      } catch (RuntimeException e) {
        LOG.warn("Không tính được sức khoẻ của {}: {}", p.name(), e.toString());
      }
    }
    return out;
  }

  private List<Health> of(String project) {
    List<Health> out = new ArrayList<>();
    Map<String, Double> cost = costs(project);
    List<Task> all = tasks.list(project);
    double[] done = all.stream().filter(t -> t.status() == TaskStatus.DONE).mapToDouble(t -> cost.getOrDefault(t.id(), 0.0))
        .filter(c -> c > 0).sorted().toArray();
    double usual = done.length == 0 ? 0 : done[done.length / 2];
    for (TicketView v : views.list(project)) {
      if (v.status().equals("done") || v.status().equals("cancelled")) {
        continue;
      }
      String at = project + "/" + v.ticketId();
      v.pmoItems().stream().filter(i -> i.kind().equals("stalled")).findFirst().ifPresent(i -> out.add(new Health("stalled:" + at,
          "stalled", "Ticket đứng: " + at, i.detail(), 1, i.since(), project, v.ticketId())));
      List<ChatMessage> sessions = agents.chat(project, v.ticketId()).messages().stream()
          .filter(m -> m.from().equals("SA") || m.from().equals("DEV")).toList();
      int same = 0;
      for (int i = sessions.size() - 1; i >= 0 && sessions.get(i).state().equals("error")
          && sessions.get(i).text().equals(sessions.get(sessions.size() - 1).text()); i--) {
        same++;
      }
      if (same > 1) {
        ChatMessage last = sessions.get(sessions.size() - 1);
        out.add(new Health("repeated:" + at, "repeated", "Phiên lặp cùng lỗi: " + at, clip(last.text(), 300), same, last.at(), project,
            v.ticketId()));
      }
      double spent = cost.getOrDefault(v.ticketId(), 0.0);
      if (spent > SelfConfig.DEFAULT.costLimitUsd() && spent > 2 * usual) {
        out.add(new Health("cost:" + at, "cost", "Chi phí bất thường: " + at, String.format(java.util.Locale.ROOT,
            "%.2f USD quy đổi; trung vị ticket đã xong của dự án %.2f", spent, usual), 1, v.updatedAt(), project, v.ticketId()));
      }
    }
    return out;
  }

  /** Hidden while this build runs; an error that still happens on a later build comes back. */
  public void ignore(String key) {
    String build = String.valueOf(version.get().commit());
    repo.update(s -> {
      Map<String, String> all = new TreeMap<>(s.ignored());
      all.put(key, build);
      return new State(s.errors(), all, s.trials(), s.seenFailure());
    });
  }

  // ---------------------------------------------------------------- "Báo lỗi devmap" (SD-06, SD-07)

  /** The draft of a BUG ticket, for the PMO to read and edit. Creates nothing. */
  public Draft preview(ReportRequest r) {
    LocalDateTime seen = time(r.at());
    ErrorEntry known = repo.read().errors().stream().filter(e -> r.errorKey() != null ? e.key().equals(r.errorKey())
        : r.error() != null && !r.error().isBlank() && !time(e.last()).isBefore(seen.minusMinutes(2))).findFirst().orElse(null);
    LocalDateTime at = known != null && r.errorKey() != null ? time(known.last()) : seen;
    boolean origin = r.project() != null && !r.project().isBlank() && r.ticket() != null && !r.ticket().isBlank();
    StringBuilder text = new StringBuilder("(Mô tả thêm: đang làm gì, mong gì, thấy gì)\n\n");
    line(text, "Phiên bản devmap", version.get().toString());
    line(text, "Ticket gốc", origin ? r.project() + "/" + r.ticket() : null);
    line(text, "Thao tác vừa làm", r.action());
    line(text, "Lỗi hiện trên màn hình", r.error());
    line(text, "Lỗi devmap ghi nhận", known == null ? null : known.key() + ": " + known.message() + " (" + known.count() + " lần, từ "
        + known.first() + ")");
    StringBuilder more = new StringBuilder();
    if (origin) {
      TicketView view = views.get(r.project(), r.ticket());
      agents.chat(r.project(), r.ticket()).messages().stream().filter(m -> m.from().equals("SA") || m.from().equals("DEV"))
          .reduce((a, b) -> b).ifPresent(m -> line(text, "Phiên agent gần nhất", "#" + m.id() + " " + m.from() + " " + m.mode() + ", "
              + m.at() + ", " + m.state()));
      try {
        more.append("## TicketView lúc báo\n\n```json\n").append(JSON.writerWithDefaultPrettyPrinter().writeValueAsString(view))
            .append("\n```\n\n");
      } catch (JsonProcessingException e) {
        throw new IllegalStateException(e);
      }
    }
    if (known != null) {
      more.append("## Vị trí lỗi\n\n```\n").append(known.stack().strip()).append("\n```\n\n");
    }
    String log = around(repo.log(), at);
    more.append("## Log quanh ").append(at.format(TIME)).append("\n\n").append(log.isBlank() ? "(không có dòng nào trong devmap.log)"
        : "```\n" + log + "\n```").append('\n');
    String title = "devmap: " + (known != null ? known.type() + " ở " + known.place() : r.error() != null && !r.error().isBlank()
        ? clip(r.error().strip().lines().findFirst().orElse(""), 80) : origin ? "lỗi ở " + r.project() + "/" + r.ticket() : "lỗi");
    SecretMasker.Result a = mask(title, r.project());
    SecretMasker.Result b = mask(text.toString(), r.project());
    SecretMasker.Result c = mask(more.toString(), r.project());
    return new Draft(a.text(), b.text(), c.text(), a.count() + b.count() + c.count());
  }

  /** The PMO read the draft and asks for the ticket. No analysis starts (SD-08). blocks: the origin ticket cannot go on without it. */
  public Task create(CreateRequest r) {
    String self = required();
    boolean origin = r.project() != null && !r.project().isBlank() && r.ticket() != null && !r.ticket().isBlank();
    if (origin) {
      tasks.detail(r.project(), r.ticket()); // exists
    }
    Task t = tasks.create(self, "BUG", null, mask(r.title(), r.project()).text(), mask(r.text(), r.project()).text()).task();
    if (r.attachment() != null && !r.attachment().isBlank()) {
      tasks.evidence(self, t.id(), "bao-loi", mask(r.attachment(), r.project()).text());
    }
    if (origin) {
      tasks.note(self, t.id(), Actor.PMO, "Ticket gốc: " + r.project() + "/" + r.ticket());
      if (r.blocks()) {
        tasks.check(r.project(), r.ticket(), Task.DEVMAP_BUG, self + "/" + t.id(), Actor.PMO);
      }
    }
    if (r.errorKey() != null) {
      ignore(r.errorKey());
    }
    return tasks.detail(self, t.id()).task();
  }

  /** SD-09: the PMO says the ticket is not stuck on the DevMap bug (any more). */
  public Task unblock(String project, String id) {
    return tasks.check(project, id, Task.DEVMAP_BUG, null, Actor.PMO);
  }

  /** SD-09: tickets stuck on a bug whose fix this DevMap has now say so. */
  public void refreshBlocked() {
    for (Project p : projects.list()) {
      if (p.error() != null || p.config() == null || sync.readOnly(p.name())) {
        continue;
      }
      for (Task t : tasks.list(p.name())) {
        String bug = t.checks().get(Task.DEVMAP_BUG);
        if (bug == null || bug.endsWith(FIXED) || t.status().isClosed()) {
          continue;
        }
        try {
          String[] at = bug.split("/", 2);
          if (tasks.detail(at[0], at[1]).task().status() == TaskStatus.DONE && Boolean.TRUE.equals(running(at[0], at[1]))) {
            tasks.check(p.name(), t.id(), Task.DEVMAP_BUG, bug + FIXED, Actor.DEVMAP);
          }
        } catch (RuntimeException e) {
          LOG.warn("{} {}: không biết {} đã được sửa chưa: {}", p.name(), t.id(), bug, e.toString());
        }
      }
    }
  }

  /** After a start: what this build fixed, and whole checks the last stop cut off. */
  public void start() {
    try {
      refreshBlocked();
      String self = projects.selfProject();
      if (self != null && !sync.readOnly(self)) {
        tasks.list(self).forEach(t -> full.look(self, t.id()));
      }
    } catch (RuntimeException e) {
      LOG.warn("Không xem lại được dự án devmap: {}", e.toString()); // DevMap itself must start anyway
    }
  }

  /** Gate 2 of a DevMap ticket: the whole check, the build it made (null = none) and that build's trial. Null for other projects. */
  public record Review(TicketGitService.SelfReview review, FullCheck.Progress progress, String version, TrialService.Result trial) {
  }

  public Review review(String project, String id) {
    TicketGitService.SelfReview r = dev.selfReview(project, id);
    return r == null ? null : new Review(r, full.progress(project, id), full.version(project, id), full.trial(project, id));
  }

  // ---------------------------------------------------------------- text helpers

  private SecretMasker.Result mask(String text, String project) {
    ProjectConfig cfg = project == null || project.isBlank() ? null : projects.get(project).config();
    return cfg == null ? masker.mask(text == null ? "" : text) : masker.mask(text == null ? "" : text, cfg.secrets());
  }

  private static void line(StringBuilder sb, String name, String value) {
    if (value != null && !value.isBlank()) {
      sb.append("- ").append(name).append(": ").append(value.strip()).append('\n');
    }
  }

  private static LocalDateTime time(String at) {
    try {
      return at == null ? LocalDateTime.now() : LocalDateTime.parse(at, TIME);
    } catch (DateTimeParseException e) {
      return LocalDateTime.now();
    }
  }

  /** Lines from two minutes before to one after; of a stack trace only its head and DevMap's own frames. */
  static String around(String log, LocalDateTime at) {
    List<String> out = new ArrayList<>();
    boolean in = false;
    int frames = 0;
    for (String l : log.split("\\R")) {
      var m = LOG_TIME.matcher(l);
      if (m.find()) {
        LocalDateTime t = LocalDateTime.parse(m.group(1) + "T" + m.group(2));
        in = !t.isBefore(at.minusMinutes(2)) && !t.isAfter(at.plusMinutes(1));
        frames = 0;
      }
      if (in && (!l.startsWith("\tat ") || frames++ < 5 || l.contains("com.devmap."))) {
        out.add(clip(l, 400));
      }
    }
    return String.join("\n", out.subList(Math.max(0, out.size() - LOG_LINES), out.size()));
  }

  private static String clip(String s, int n) {
    return s == null || s.length() <= n ? s : s.substring(0, n - 1) + "…";
  }
}
