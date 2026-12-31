package com.devmap.env;

import com.devmap.config.Project;
import com.devmap.config.ProjectService;
import com.devmap.config.RepoConfig;
import com.devmap.rule.RuleService;
import com.devmap.secret.SecretMasker;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * BR-29 → BR-35 for a ticket: checks the machine before Dev starts and before a gate, asks the PMO once with a card, installs what
 * the PMO approved, then lets every ticket that waited for it go on. Only the PMO gets here (web, Telegram); no agent tool does.
 */
@Service
public class EnvService {

  /** Everything the ticket waited for is there, or the PMO goes on without it: its Dev may start. status: what it was held up in. */
  public record Ready(String project, String taskId, TaskStatus status) {
  }

  /** The card. installing: what is being installed now; error: why the last install failed and how to do it by hand. */
  public record Card(List<Need> needs, String installing, String error) {
  }

  /** keys: the needs the PMO saw and approves; versions: "place:tool" → version; values: need key of a variable → its value. */
  public record Approval(List<String> keys, Map<String, String> versions, Map<String, String> values) {
    public Approval {
      keys = keys == null ? List.of() : keys;
      versions = versions == null ? Map.of() : versions;
      values = values == null ? Map.of() : values;
    }

    /** No value of a variable in a log line. */
    @Override
    public String toString() {
      return "Approval" + keys + versions + values.keySet();
    }
  }

  /** Task.checks key: what the PMO chose to do without (BR-31 "Bỏ qua gate"). */
  public static final String SKIP = "env_skip";
  private static final String MISSING = "Máy này thiếu: ";

  private final TaskService tasks;
  private final RuleService rules;
  private final ProjectService projects;
  private final RepoEnvironment env;
  private final SecretMasker masker;
  private final ApplicationEventPublisher events;
  private final boolean on;
  private final Executor runner;
  private final Map<String, String> installing = new ConcurrentHashMap<>();
  private final Map<String, String> errors = new ConcurrentHashMap<>();
  private final Set<String> queued = ConcurrentHashMap.newKeySet();

  @Autowired
  public EnvService(TaskService tasks, RuleService rules, ProjectService projects, RepoEnvironment env, SecretMasker masker,
      ApplicationEventPublisher events, @Value("${devmap.env.check:true}") boolean on) {
    // one at a time: a second ticket that approved the same tool finds it installed when its turn comes (SYNC-38)
    this(tasks, rules, projects, env, masker, events, on, Executors.newSingleThreadExecutor(r -> {
      Thread t = new Thread(r, "devmap-env");
      t.setDaemon(true);
      return t;
    }));
  }

  public EnvService(TaskService tasks, RuleService rules, ProjectService projects, RepoEnvironment env, SecretMasker masker,
      ApplicationEventPublisher events, boolean on, Executor runner) {
    this.tasks = tasks;
    this.rules = rules;
    this.projects = projects;
    this.env = env;
    this.masker = masker;
    this.events = events;
    this.on = on;
    this.runner = runner;
  }

  /** What the gate of this ticket needs and this machine does not have. */
  public List<Need> missing(String project, String id) {
    if (!on) {
      return List.of();
    }
    Task t = tasks.detail(project, id).task();
    Map<String, Need> out = new LinkedHashMap<>();
    for (String repo : t.repos()) {
      Path root = root(project, repo);
      if (root == null) {
        continue;
      }
      for (RuleService.Unit u : units(project, id, repo)) {
        env.missing(project, repo, root, u.path(), rules.effective(project, u.service()).quality(), t.flags().skippedSteps())
            .forEach(n -> out.merge(n.tool() && n.version() != null ? n.kind() : n.key(), n, EnvService::higher));
      }
    }
    return out.values().stream().sorted(java.util.Comparator.comparingInt(n -> n.tool() ? 0 : n.kind().equals("libs") ? 1 : 2)).toList();
  }

  /** Two services of the ticket want different releases: the newer one serves both. */
  private static Need higher(Need a, Need b) {
    return a.version() != null && b.version() != null && ProjectTools.compare(b.version(), a.version()) > 0 ? b : a;
  }

  /** In a repo of several services only the ones the plan names count; none named = all. */
  private List<RuleService.Unit> units(String project, String id, String repo) {
    List<RuleService.Unit> all = rules.units(project).stream().filter(u -> u.repo().equals(repo)).toList();
    String plan = all.size() < 2 ? "" : plan(project, id);
    List<RuleService.Unit> named = all.stream()
        .filter(u -> !u.path().isEmpty() && plan.contains(u.path()) || plan.contains(u.service())).toList();
    return named.isEmpty() ? all : named;
  }

  private String plan(String project, String id) {
    try {
      return tasks.readDoc(project, id, "plan.md").content();
    } catch (NoSuchElementException e) {
      return "";
    }
  }

  private Path root(String project, String repo) {
    return projects.get(project).config().repos().stream().filter(r -> r.name().equals(repo) && r.path() != null).map(RepoConfig::dir)
        .filter(Files::isDirectory).findFirst().orElse(null);
  }

  /**
   * BR-29: called before a Dev session and before a gate. null = go on. Otherwise the ticket gets its env_unavailable flag (the card)
   * and the text says what is missing.
   */
  public String before(String project, String id) {
    Task t = tasks.detail(project, id).task();
    if (!on || t.checks().containsKey(SKIP)) {
      return null;
    }
    List<Need> needs = missing(project, id);
    if (needs.isEmpty()) {
      return null;
    }
    String text = text(needs);
    if (t.flags().envUnavailable() == null || !t.flags().envUnavailable().reason().equals(text)) {
      tasks.block(project, id, "env_unavailable", text);
    }
    return text;
  }

  private static String label(Need n) {
    return n.name() + (n.version() == null ? "" : " " + n.version());
  }

  private static String text(List<Need> needs) {
    return MISSING + String.join("; ", needs.stream().map(Need::text).toList());
  }

  /** The PMO went on without the environment and it is still not there: gate commands would only fail. */
  public boolean without(String project, String id) {
    return on && tasks.detail(project, id).task().checks().containsKey(SKIP) && !missing(project, id).isEmpty();
  }

  public Card card(String project, String id) {
    String key = project + "/" + id;
    return new Card(missing(project, id), installing.get(key), errors.get(key));
  }

  /** "JDK 21" while an install the PMO approved on this ticket runs or waits its turn, else null. */
  /** Anything, for any ticket. */
  public boolean installing() {
    return !installing.isEmpty();
  }

  public String installing(String project, String id) {
    return installing.get(project + "/" + id);
  }

  /** BR-31 "Cài": keeps the answers, then installs in the background. The PMO sees the result on the card, or the ticket going on. */
  public Card install(String project, String id, Approval ok) {
    String key = project + "/" + id;
    Task t = tasks.detail(project, id).task();
    if (t.status().isClosed()) {
      throw new IllegalArgumentException("Ticket đã " + t.status().code());
    }
    List<Need> before = missing(project, id);
    ok.versions().forEach((place, version) -> env.answer(project, place.substring(0, place.lastIndexOf(':')),
        place.substring(place.lastIndexOf(':') + 1), version));
    for (Need n : before) {
      String value = ok.values().get(n.key());
      if (n.kind().equals("var") && value != null && !value.isBlank()) {
        env.vars().save(project, n.repo(), n.name(), value);
        tasks.note(project, id, Actor.PMO, "Lưu giá trị biến môi trường " + n.name() + " vào kho khoá của máy này");
      }
    }
    // approved: seen on the card, or a tool whose version the PMO has just given
    List<Need> todo = missing(project, id).stream().filter(Need::ready).filter(n -> ok.keys().contains(n.key())
        || n.tool() && ok.versions().containsValue(n.version())).toList();
    if (todo.isEmpty()) {
      settle();
      return card(project, id);
    }
    if (!queued.add(key)) {
      throw new IllegalArgumentException("Đang cài cho ticket này, chờ xong đã");
    }
    errors.remove(key);
    installing.put(key, label(todo.get(0)));
    tasks.changed(project, id);
    runner.execute(() -> run(project, id, todo));
    return card(project, id);
  }

  private void run(String project, String id, List<Need> todo) {
    String key = project + "/" + id;
    try {
      for (Need n : todo) {
        if (tasks.detail(project, id).task().status().isClosed()) { // SYNC-37: what runs finishes, the rest does not start
          break;
        }
        if (missing(project, id).stream().noneMatch(m -> m.key().equals(n.key()))) {
          continue; // another ticket brought it meanwhile
        }
        installing.put(key, label(n));
        tasks.changed(project, id);
        int minutes = rules.units(project).stream().filter(u -> u.repo().equals(n.repo())).findFirst()
            .map(u -> rules.effective(project, u.service()).quality().timeoutMinutes()).orElse(15);
        String done;
        try {
          done = env.provide(project, n, root(project, n.repo()), minutes);
        } catch (IOException | RuntimeException e) {
          String why = masker.mask(e.getMessage() == null ? e.toString() : e.getMessage()).text();
          errors.put(key, "Không cài được " + n.name() + ": " + why + ". Tự làm: " + n.guide());
          tasks.note(project, id, Actor.DEVMAP, "Cài " + n.name() + " không thành công, đã xoá phần dở: " + why);
          break; // what comes next may need it (libraries need Node)
        }
        tasks.note(project, id, Actor.DEVMAP, "Đã cài " + done + " (PMO duyệt)");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (NoSuchElementException e) {
      // the ticket is gone; the tool stays for the others
    } finally {
      installing.remove(key);
      queued.remove(key);
      settle();
    }
  }

  /** SYNC-36, SYNC-38: every open ticket this machine held up looks again; the ones that have it all now go on by themselves. */
  private void settle() {
    for (Project w : projects.list()) {
      List<Task> waiting;
      try {
        waiting = tasks.list(w.name()).stream().filter(t -> !t.status().isClosed() && t.flags().envUnavailable() != null).toList();
      } catch (RuntimeException e) {
        continue; // project not reachable now
      }
      waiting.forEach(t -> settle(w.name(), t.id()));
    }
  }

  /** true when nothing is missing any more. A flag raised by a failing test run is left to the PMO unless this ticket was asked for. */
  private boolean settle(String project, String id) {
    Task.Block flag = tasks.detail(project, id).task().flags().envUnavailable();
    List<Need> needs = missing(project, id);
    if (!needs.isEmpty()) {
      if (flag != null && !flag.reason().equals(text(needs))) {
        tasks.block(project, id, "env_unavailable", text(needs));
      } else {
        tasks.changed(project, id);
      }
      return false;
    }
    errors.remove(project + "/" + id);
    if (flag != null) {
      TaskStatus held = tasks.detail(project, id).task().status();
      tasks.clearFlag(project, id, "env_unavailable", Actor.DEVMAP);
      events.publishEvent(new Ready(project, id, held));
    }
    return true;
  }

  /** BR-31 "Tôi tự cài" → "Kiểm tra lại". */
  public Card recheck(String project, String id) {
    env.toolbox().forget();
    settle(project, id);
    return card(project, id);
  }

  /** BR-31 "Bỏ qua gate": Dev works without the environment, the result carries "Chưa kiểm" (BR-28). */
  public Task skip(String project, String id) {
    tasks.requireMaySkipGate(project, id);
    List<String> names = new ArrayList<>(missing(project, id).stream().map(EnvService::label).toList());
    if (names.isEmpty()) {
      names.add("môi trường test");
    }
    tasks.check(project, id, SKIP, String.join(", ", names), Actor.PMO);
    Task t = tasks.detail(project, id).task();
    if (t.flags().envUnavailable() != null) {
      tasks.clearFlag(project, id, "env_unavailable", Actor.PMO);
      events.publishEvent(new Ready(project, id, t.status()));
    }
    return tasks.detail(project, id).task();
  }

  /** What a failed gate step tells about the environment (a variable with no value, a database that does not answer). */
  public void learn(String project, String repo, String output) {
    if (on) {
      env.learn(project, repo, output);
    }
  }
}
