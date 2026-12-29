package com.devmap.jira;

import com.devmap.agent.AgentProvider;
import com.devmap.audit.AuditLog;
import com.devmap.config.JiraConfig;
import com.devmap.config.Project;
import com.devmap.config.ProjectService;
import com.devmap.jira.JiraClient.JiraException;
import com.devmap.jira.JiraConfigService.Meta;
import com.devmap.jira.JiraDraftBuilder.Draft;
import com.devmap.jira.JiraDraftBuilder.Item;
import com.devmap.jira.JiraStore.Entry;
import com.devmap.jira.JiraStore.Failure;
import com.devmap.jira.JiraStore.Pending;
import com.devmap.secret.SecretMasker;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskRepository;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import com.devmap.ticket.TicketGitService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * PROMPT_JIRA FR-170 → FR-184: the cards "Đẩy lên Jira" and "Cập nhật Jira" of a ticket room and what happens when the PMO approves
 * them. Nothing reaches Jira without the PMO's click (or `devmap jira push` answered yes), except the PR link of FR-184 when the PMO
 * turned it on. DevMap creates and edits content only: no status change, no deletion (JiraClient has no such call).
 * <p>The cards are derived from the ticket, its documents and jira.json each time they are asked for, so they follow the ticket on
 * any machine without an event to miss: "Đẩy lên Jira" once SA has finished (push_after analysis) or the PMO approved (approval) and
 * nothing was pushed yet; "Cập nhật Jira" when the draft built now differs from what was pushed.
 */
@Service
public class JiraPushService {

  /** One line of "Cập nhật Jira": op create (new T-n), edit (T-n changed), parent (description of the top issue), comment (T-n gone). */
  public record Update(String ref, String op, String key, String title, String description) {
  }

  /** FR-181: the issue was edited on Jira since DevMap sent it; the PMO picks jira, devmap or skip. */
  public record Conflict(String ref, String key, String jira, String devmap) {
  }

  /**
   * state: off | none | push | pending | skipped | pushed | update. keys: ref → issue key already on Jira; week: the label the push
   * adds today (FR-186); token: this machine has a token (FR-169); project: the Jira project the issues go to; parent: the existing
   * issue they go under as sub-tasks (null = DevMap makes the top issue).
   */
  public record Card(String state, String mode, List<String> reasons, List<Item> items, String week, List<Update> updates,
      List<Failure> errors, Map<String, String> keys, String top, String url, boolean token, String pending, int planVersion,
      String project, String parent) {
  }

  public record Result(List<String> created, List<Failure> errors, List<Conflict> conflicts, boolean queued, Card card) {
  }

  private static final Logger LOG = LoggerFactory.getLogger(JiraPushService.class);
  private static final String TITLE_PROMPT = """
      Mỗi dòng dưới đây là một task: tiêu đề hiện tại, sau dấu ⟫ là mô tả (có thể trống).
      Viết lại tiêu đề thành tên issue Jira tiếng Việt mà người khác đọc riêng vẫn hiểu sẽ làm gì: hành động cụ thể, ở đâu
      (service/class/API), để đạt điều gì; khoảng 8–20 từ. Không viết cụt kiểu "Xử lý body null", không dẫn số dòng
      ("Dòng 96 …"), không ghi mã test case (TC-n). Giữ nguyên tên kỹ thuật (class, API, bảng), chỉ dùng thông tin có trong dòng.
      Chỉ trả về đúng số dòng như đầu vào, mỗi dòng một tiêu đề, cùng thứ tự, không đánh số, không giải thích.
      """;

  private final ProjectService projects;
  private final TaskService tasks;
  private final TaskRepository repo;
  private final SecretMasker masker;
  private final JiraConfigService configs;
  private final JiraSecrets secrets;
  private final AuditLog audit;
  private final AgentProvider provider;
  private final Path scratch;
  Clock clock = Clock.systemDefaultZone();

  public JiraPushService(ProjectService projects, TaskService tasks, TaskRepository repo, SecretMasker masker,
      JiraConfigService configs, JiraSecrets secrets, AuditLog audit, AgentProvider provider,
      @Value("${devmap.home:${user.home}/.devmap}") Path home) {
    this.projects = projects;
    this.tasks = tasks;
    this.repo = repo;
    this.masker = masker;
    this.configs = configs;
    this.secrets = secrets;
    this.audit = audit;
    this.provider = provider;
    this.scratch = home.resolve("sessions").resolve("jira-titles");
  }

  // ------------------------------------------------------------------ card

  public synchronized Card card(String project, String id) {
    JiraConfig cfg = configs.config(project);
    if (!cfg.enabled()) {
      return new Card("off", null, List.of(), List.of(), null, List.of(), List.of(), Map.of(), null, cfg.url(), false, null, 0, null,
          null);
    }
    Task task = task(project, id);
    Path folder = tasks.folder(project, id);
    JiraStore store = JiraStore.load(folder);
    cfg = target(cfg, store);
    boolean token = secrets.load(project).isPresent();
    String plan = doc(project, id, "plan.md");
    Draft draft = plan.isBlank() ? new Draft("single", List.of(), List.of()) : build(project, task, cfg, plan, store.parent());
    List<Item> items = plan.isBlank() ? List.of() : titled(project, cfg, folder, draft.items());
    String week = cfg.weekLabel().enabled() ? cfg.weekLabel().label(LocalDate.now(clock)) : null;
    Map<String, String> keys = new LinkedHashMap<>();
    store.items().forEach((ref, e) -> keys.put(ref, e.key()));
    if (store.parent() != null) {
      keys.putIfAbsent("main", store.parent());
    }
    int v = repo.versionCount(folder, "plan.md");
    String state;
    List<Update> updates = List.of();
    boolean requested = !store.skipped() && (store.asked() || Files.isRegularFile(JiraStore.file(folder)) && store.project() == null
        && store.parent() == null); // a jira.json made by an older DevMap's menu ⋯ → Đẩy lên Jira has no asked
    if (store.pending() != null) {
      state = "pending";
    } else if (store.top() == null || !store.errors().isEmpty()) {
      state = !store.items().isEmpty() || !store.errors().isEmpty() ? "push"
          : store.skipped() ? "skipped" : (due(cfg, task) || requested) && !plan.isBlank() ? "push" : "none";
    } else {
      updates = plan.isBlank() ? List.of() : diff(store, draft.items(), items, v);
      state = !updates.isEmpty() && !fingerprint(updates).equals(store.muted()) && task.status() != TaskStatus.ANALYSIS
          && task.status() != TaskStatus.CANCELLED ? "update" : "pushed";
    }
    return new Card(state, draft.mode(), draft.reasons(), items, week, updates, store.errors(), keys, store.top(), cfg.url(), token,
        store.pending() == null ? null : store.pending().reason(), v, cfg.projectKey(), store.parent());
  }

  /** The section aimed at the ticket's own Jira project (picked at creation, or the parent's). */
  private static JiraConfig target(JiraConfig cfg, JiraStore store) {
    return cfg.withProjectKey(store.projectKey(cfg.projectKey()));
  }

  /**
   * At creation: the Jira project and the existing parent issue of the ticket, both optional (blank = the config's project, no
   * parent). Checked before the ticket is created so a typo never leaves a ticket behind.
   */
  public static String[] checkTarget(String jiraProject, String parent) {
    String p = jiraProject == null || jiraProject.isBlank() ? null : jiraProject.strip().toUpperCase(java.util.Locale.ROOT);
    String k = parent == null || parent.isBlank() ? null : parent.strip().toUpperCase(java.util.Locale.ROOT);
    if (p != null && !p.matches("[A-Z][A-Z0-9_]+")) {
      throw new IllegalArgumentException("Project key Jira không hợp lệ: " + p);
    }
    if (k != null && !k.matches("[A-Z][A-Z0-9_]+-\\d+")) {
      throw new IllegalArgumentException("Mã ticket cha Jira không hợp lệ (ví dụ LB-123): " + k);
    }
    return new String[] {p, k};
  }

  /**
   * Saves what checkTarget accepted into the new ticket's jira.json; nothing when Jira is off. create false = the PMO unticked
   * "Tạo task Jira": the ticket starts skipped (as after "Bỏ qua"), menu ⋯ → Đẩy lên Jira brings the card back.
   */
  public synchronized void setTarget(String project, String id, String[] target, boolean create) {
    if (!configs.config(project).enabled() || create && target[0] == null && target[1] == null) {
      return;
    }
    Path folder = tasks.folder(project, id);
    JiraStore store = JiraStore.load(folder).withTarget(target[0], target[1]);
    (create ? store : store.withSkipped(true)).save(folder);
    if (!create) {
      tasks.note(project, id, Actor.PMO, "Không tạo task Jira (chọn lúc tạo ticket; dựng lại ở menu ⋯ → Đẩy lên Jira)");
    }
  }

  /** push_after analysis: SA finished (the ticket left analysis); approval: the PMO approved the solution. */
  static boolean due(JiraConfig cfg, Task task) {
    TaskStatus s = task.status();
    if (s == TaskStatus.CANCELLED || s == TaskStatus.PAUSED && task.previousStatus() == null) {
      return false;
    }
    TaskStatus at = s == TaskStatus.PAUSED ? task.previousStatus() : s;
    return cfg.pushAfter().equals("approval") ? at.isApproved() || at == TaskStatus.DONE
        : at != TaskStatus.NEW && at != TaskStatus.ANALYSIS || task.approvalRound() > 0;
  }

  /** The draft as the CLI prints it (FR-185 `devmap jira draft`). */
  public Draft draft(String project, String id) {
    JiraConfig cfg = enabled(project);
    Task task = task(project, id);
    String plan = doc(project, id, "plan.md");
    if (plan.isBlank()) {
      throw new IllegalStateException(id + " chưa có plan.md");
    }
    JiraStore store = JiraStore.load(tasks.folder(project, id));
    cfg = target(cfg, store);
    Draft d = build(project, task, cfg, plan, store.parent());
    return new Draft(d.mode(), titled(project, cfg, tasks.folder(project, id), d.items()), d.reasons());
  }

  private Draft build(String project, Task task, JiraConfig cfg, String plan, String parent) {
    return JiraDraftBuilder.build(task, doc(project, task.id(), tasks.requirement(project, task.id())), plan, cfg, masker,
        projects.get(project).config().secrets(), parent);
  }

  // ------------------------------------------------------------------ skip / rebuild (FR-179)

  public synchronized void skip(String project, String id, Actor actor) {
    enabled(project);
    Path folder = tasks.folder(project, id);
    JiraStore.load(folder).withSkipped(true).save(folder);
    tasks.note(project, id, actor, "Bỏ qua đẩy lên Jira (dựng lại thẻ ở menu ⋯ → Đẩy lên Jira)");
    tasks.changed(project, id);
  }

  /** "Không cập nhật": hides the update card for this list of changes; a later change to plan.md brings it back. */
  public synchronized void mute(String project, String id, Actor actor) {
    Card card = card(project, id);
    if (!card.state().equals("update")) {
      return;
    }
    Path folder = tasks.folder(project, id);
    JiraStore.load(folder).withMuted(fingerprint(card.updates())).save(folder);
    tasks.note(project, id, actor, "Không cập nhật Jira cho thay đổi kế hoạch lần này");
    tasks.changed(project, id);
  }

  private static String fingerprint(List<Update> updates) {
    return Integer.toHexString(updates.stream().map(u -> u.ref() + "|" + u.op() + "|" + u.title() + "|" + u.description())
        .toList().hashCode());
  }

  /** Menu ⋯ "Đẩy lên Jira": shows the push card again, whatever the step of the ticket. */
  public synchronized void reopen(String project, String id, Actor actor) {
    enabled(project);
    Path folder = tasks.folder(project, id);
    JiraStore.load(folder).withSkipped(false).save(folder);
    tasks.changed(project, id);
  }

  /** "Đề xuất lại": forgets the AI titles so the next card rebuilds the list from plan.md; nothing goes to Jira. */
  public synchronized void redraft(String project, String id) {
    enabled(project);
    Path folder = tasks.folder(project, id);
    JiraStore store = JiraStore.load(folder);
    store.titles().clear();
    store.save(folder);
  }

  // ------------------------------------------------------------------ push (FR-174 → FR-178)

  /** edited: the tree as the PMO left it on the card (renamed, merged, split, dropped items); null = the draft as built. */
  public synchronized Result push(String project, String id, List<Item> edited, Actor actor) {
    Task task = task(project, id);
    Path folder = tasks.folder(project, id);
    JiraStore store = JiraStore.load(folder);
    JiraConfig cfg = target(enabled(project), store);
    JiraClient client = configs.client(cfg, project);
    String plan = doc(project, id, "plan.md");
    if (plan.isBlank()) {
      throw new IllegalStateException("Chưa có plan.md, chưa đẩy lên Jira được");
    }
    Draft draft = build(project, task, cfg, plan, store.parent());
    List<Item> items = edited == null || edited.isEmpty() ? titled(project, cfg, folder, draft.items())
        : approved(project, task, cfg, edited, draft, store);
    return send(project, task, folder, store.withSkipped(false), cfg, client, items, draft, actor);
  }

  /** The PMO's tree, made safe again: texts re-filtered, system labels and issue types put back, a missing parent → the top issue. */
  private List<Item> approved(String project, Task task, JiraConfig cfg, List<Item> edited, Draft draft, JiraStore store) {
    Map<String, Item> built = new LinkedHashMap<>();
    draft.items().forEach(i -> built.put(i.ref(), i));
    Item topBuilt = draft.items().get(0);
    var secretsCfg = projects.get(project).config().secrets();
    JiraDraftBuilder.Text text = new JiraDraftBuilder.Text(masker, secretsCfg);
    Set<String> refs = new LinkedHashSet<>();
    edited.forEach(i -> refs.add(i.ref()));
    if (edited.stream().noneMatch(i -> i.ref().equals(topBuilt.ref()))) {
      throw new IllegalArgumentException("Không bỏ được issue cha \"" + topBuilt.title() + "\"");
    }
    List<Item> out = new ArrayList<>();
    for (Item i : edited) {
      Item b = built.get(i.ref());
      String kind = b != null ? b.kind() : JiraDraftBuilder.SUBTASK;
      String type = b != null ? b.issueType() : cfg.issueTypes().get("TASK_ITEM");
      String parent = kind.equals(JiraDraftBuilder.SUBTASK) || kind.equals(JiraDraftBuilder.STORY)
          ? (i.parent() != null && refs.contains(i.parent()) ? i.parent() : b != null ? b.parent() : topBuilt.ref()) : null;
      Set<String> labels = new LinkedHashSet<>(JiraDraftBuilder.baseLabels(task, cfg));
      i.labels().stream().map(JiraDraftBuilder::label).filter(l -> !l.isBlank()).forEach(labels::add);
      String title = text.of(cfg.prefixed(i.title().isBlank() ? b == null ? i.ref() : b.title() : i.title().replaceAll("\\s+", " ")));
      out.add(new Item(i.ref(), i.refs(), kind, parent, title.length() > 250 ? title.substring(0, 249) + "…" : title, type,
          text.of(i.description()), i.components(), List.copyOf(labels), i.acs(), i.estimateDays(),
          i.dependsOn(), b != null ? b.repo() : i.repo(), b == null ? null : b.src()));
    }
    Set<String> covered = new LinkedHashSet<>();
    out.forEach(i -> covered.addAll(i.refs()));
    built.keySet().stream().filter(r -> !covered.contains(r) && !store.dropped().contains(r)).forEach(store.dropped()::add);
    return out;
  }

  private Result send(String project, Task task, Path folder, JiraStore start, JiraConfig cfg, JiraClient client, List<Item> items,
      Draft draft, Actor actor) {
    String week = cfg.weekLabel().enabled() ? cfg.weekLabel().label(LocalDate.now(clock)) : null;
    Map<String, String> src = new LinkedHashMap<>();
    draft.items().forEach(i -> src.put(i.ref(), i.src()));
    JiraStore store = start;
    store.errors().clear();
    List<String> created = new ArrayList<>();
    List<Failure> errors = new ArrayList<>();
    try {
      Meta meta = meta(project, cfg, items);
      Ctx ctx = new Ctx(project, task, cfg, client, meta, folder);
      if (store.parent() != null && store.key("main") == null) {
        checkParent(ctx, store.parent());
        store.items().put("main", new Entry(store.parent(), JiraDraftBuilder.EXISTING, "", null, null, now()));
        store.save(folder);
      }
      List<Item> ordered = new ArrayList<>(items);
      ordered.sort(Comparator.comparingInt(i -> rank(i.kind())));
      List<Item> subtasks = new ArrayList<>();
      for (Item item : ordered) {
        if (item.kind().equals(JiraDraftBuilder.SUBTASK)) {
          subtasks.add(item);
          continue;
        }
        if (store.key(item.ref()) != null) {
          continue;
        }
        String parentKey = item.parent() == null ? null : store.key(item.parent());
        if (item.parent() != null && parentKey == null) {
          errors.add(new Failure(item.ref(), "chưa tạo được issue cha, sẽ tạo khi Thử lại"));
          continue;
        }
        try {
          String key = createOne(ctx, item, parentKey, labels(cfg, item, week));
          record(store, item, key, src, ctx);
          store.save(folder);
          created.add(key);
        } catch (JiraException e) {
          if (e.offline()) {
            throw e;
          }
          errors.add(new Failure(item.ref(), e.getMessage()));
          log(ctx, "tạo " + item.issueType() + " " + item.ref(), "lỗi: " + e.getMessage());
        }
      }
      created.addAll(subtasks(ctx, store, subtasks, week, src, errors));
      links(ctx, store, items, errors);
      store = store.withPending(null);
      if (store.top() == null && store.key(items.get(0).ref()) != null) {
        store = store.withTop(store.key(items.get(0).ref()), now());
      }
      store.errors().addAll(errors);
      store.save(folder);
    } catch (JiraException e) { // offline: everything approved waits in jira.json, the timer sends it when Jira answers again
      if (!e.offline()) {
        throw e;
      }
      store = store.withPending(new Pending("push", items, null, null, now(), "Có thay đổi chưa gửi Jira (" + e.getMessage() + ")"));
      store.save(folder);
      tasks.note(project, task.id(), actor, "Jira: mất kết nối, " + items.size() + " mục chờ gửi khi có mạng");
      tasks.changed(project, task.id());
      return new Result(created, errors, List.of(), true, card(project, task.id()));
    }
    writeBack(project, task, store);
    tasks.note(project, task.id(), actor, "Đẩy lên Jira: tạo " + created.size() + " issue" + (created.isEmpty() ? ""
        : " (" + String.join(", ", created) + ")") + (errors.isEmpty() ? "" : ", " + errors.size() + " mục lỗi (bấm Thử lại)"));
    tasks.changed(project, task.id());
    return new Result(created, errors, List.of(), false, card(project, task.id()));
  }

  private record Ctx(String project, Task task, JiraConfig cfg, JiraClient client, Meta meta, Path folder) {
  }

  /** Metadata of the ticket's Jira project; for a project other than the config's, checked for the issue types this push makes. */
  private Meta meta(String project, JiraConfig cfg, List<Item> items) {
    Meta meta = configs.meta(project, cfg);
    if (meta != null && !cfg.projectKey().equals(configs.config(project).projectKey())) {
      Set<String> used = new LinkedHashSet<>();
      items.stream().filter(i -> !JiraDraftBuilder.EXISTING.equals(i.kind())).forEach(i -> used.add(i.issueType()));
      List<String> problems = configs.problems(cfg, meta, used);
      if (!problems.isEmpty()) {
        throw new IllegalStateException(String.join("; ", problems));
      }
    }
    return meta;
  }

  /** The parent the PMO typed must exist and take sub-tasks (a sub-task cannot have sub-tasks). */
  private void checkParent(Ctx ctx, String key) {
    JsonNode type;
    try {
      type = ctx.client().issue(key, "issuetype").path("fields").path("issuetype");
    } catch (JiraException e) {
      if (e.offline()) {
        throw e;
      }
      throw new IllegalStateException("Không đọc được issue cha " + key + " trên Jira: " + e.getMessage(), e);
    }
    log(ctx, "đọc issue cha " + key, type.path("name").asText());
    if (type.path("subtask").asBoolean()) {
      throw new IllegalStateException(key + " là sub-task, không làm issue cha được");
    }
  }

  private static int rank(String kind) {
    return switch (kind) {
      case JiraDraftBuilder.EPIC -> 0;
      case JiraDraftBuilder.PARENT, JiraDraftBuilder.EXISTING -> 1;
      case JiraDraftBuilder.STORY -> 2;
      default -> 3;
    };
  }

  /** FR-186: the week label goes on every item, or only on the top issue (apply_to parent_only). */
  private static List<String> labels(JiraConfig cfg, Item item, String week) {
    List<String> out = new ArrayList<>(item.labels());
    if (week != null && (cfg.weekLabel().applyTo().equals("all") || item.top()) && !out.contains(week)) {
      out.add(week);
    }
    return out;
  }

  private String createOne(Ctx ctx, Item item, String parentKey, List<String> labels) {
    JsonNode r = ctx.client().create(fields(ctx, item, parentKey, labels));
    log(ctx, "tạo " + item.issueType() + " " + item.ref(), r.path("key").asText());
    return r.path("key").asText();
  }

  /**
   * Sub-tasks not yet in jira.json, created in bulk (50 a request); jira.json is saved after every request.
   * ponytail: no label lookup any more (the PMO wants only configured labels), so an attempt that dies between Jira's answer and the
   * save can leave a duplicate the PMO deletes by hand; add a lookup by an issue property if that ever matters.
   */
  private List<String> subtasks(Ctx ctx, JiraStore store, List<Item> subtasks, String week, Map<String, String> src,
      List<Failure> errors) {
    List<String> created = new ArrayList<>();
    List<Item> missing = new ArrayList<>(subtasks.stream().filter(i -> store.key(i.ref()) == null).toList());
    if (missing.isEmpty()) {
      return created;
    }
    List<Item> toCreate = new ArrayList<>();
    for (Item i : missing) {
      if (store.key(i.parent()) == null) {
        errors.add(new Failure(i.ref(), "chưa tạo được issue cha, sẽ tạo khi Thử lại"));
      } else {
        toCreate.add(i);
      }
    }
    for (int from = 0; from < toCreate.size(); from += 50) {
      List<Item> chunk = toCreate.subList(from, Math.min(toCreate.size(), from + 50));
      List<ObjectNode> bodies = chunk.stream().map(i -> fields(ctx, i, store.key(i.parent()), labels(ctx.cfg(), i, week))).toList();
      try {
        if (chunk.size() == 1) {
          String key = ctx.client().create(bodies.get(0)).path("key").asText();
          record(store, chunk.get(0), key, src, ctx);
          created.add(key);
          log(ctx, "tạo sub-task " + chunk.get(0).ref(), key);
        } else {
          JsonNode r = ctx.client().createBulk(bodies);
          Map<Integer, String> failed = new LinkedHashMap<>();
          r.path("errors").forEach(e -> failed.put(e.path("failedElementNumber").asInt(), JiraClient.explain(e.path("status").asInt(400),
              e.path("elementErrors").toString())));
          List<JsonNode> ok = new ArrayList<>();
          r.path("issues").forEach(ok::add);
          int next = 0;
          for (int k = 0; k < chunk.size(); k++) {
            if (failed.containsKey(k) || next >= ok.size()) {
              errors.add(new Failure(chunk.get(k).ref(), failed.getOrDefault(k, "Jira không trả về issue")));
              continue;
            }
            String key = ok.get(next++).path("key").asText();
            record(store, chunk.get(k), key, src, ctx);
            created.add(key);
          }
          log(ctx, "tạo hàng loạt " + chunk.size() + " sub-task", ok.size() + " ok, " + failed.size() + " lỗi");
        }
      } catch (JiraException e) {
        if (e.offline()) {
          store.save(ctx.folder());
          throw e;
        }
        chunk.forEach(i -> errors.add(new Failure(i.ref(), e.getMessage())));
        log(ctx, "tạo sub-task", "lỗi: " + e.getMessage());
      }
      store.save(ctx.folder());
    }
    return created;
  }

  /** T-n dependencies → "blocks" links between their issues, each made once (jira.json links). */
  private void links(Ctx ctx, JiraStore store, List<Item> items, List<Failure> errors) {
    for (Item i : items) {
      String blocked = store.key(i.ref());
      for (String dep : i.dependsOn()) {
        String blocker = store.key(dep);
        String pair = blocker + ">" + blocked;
        if (blocked == null || blocker == null || blocker.equals(blocked) || store.links().contains(pair)) {
          continue;
        }
        try {
          ctx.client().linkBlocks(blocker, blocked);
          store.links().add(pair);
          store.save(ctx.folder());
          log(ctx, "liên kết " + blocker + " blocks " + blocked, "ok");
        } catch (JiraException e) {
          if (e.offline()) {
            throw e;
          }
          errors.add(new Failure(i.ref(), "liên kết với " + dep + ": " + e.getMessage()));
        }
      }
    }
  }

  private void record(JiraStore store, Item item, String key, Map<String, String> src, Ctx ctx) {
    String fp = JiraFormat.fingerprint(item.title(), JiraFormat.description(item.description(), ctx.cfg().cloud()));
    for (String ref : item.refs()) {
      store.items().put(ref, new Entry(key, item.kind(), item.repo(), src.containsKey(ref) ? src.get(ref) : item.src(), fp, now()));
    }
    if (!item.refs().contains(item.ref())) {
      store.items().put(item.ref(), new Entry(key, item.kind(), item.repo(), src.get(item.ref()), fp, now()));
    }
  }

  /** The create body of an item: project, summary, description, type, labels, components, assignee, parent or epic, estimate. */
  private ObjectNode fields(Ctx ctx, Item item, String parentKey, List<String> labels) {
    JiraConfig cfg = ctx.cfg();
    Meta meta = ctx.meta();
    ObjectNode f = JiraClient.JSON.createObjectNode();
    f.putObject("project").put("key", cfg.projectKey());
    f.put("summary", item.title());
    f.set("description", JiraFormat.description(item.description(), cfg.cloud()));
    f.putObject("issuetype").put("name", item.issueType());
    ArrayNode l = f.putArray("labels");
    labels.forEach(l::add);
    List<String> comps = item.components().stream().filter(c -> meta == null || meta.components().contains(c)).toList();
    if (!comps.isEmpty()) {
      ArrayNode c = f.putArray("components");
      comps.forEach(name -> c.addObject().put("name", name));
    }
    String assignee = cfg.assignee().equals("me") ? me(ctx) : cfg.assignee();
    if (assignee != null && !assignee.isBlank()) {
      f.putObject("assignee").put(cfg.cloud() ? "accountId" : "name", assignee);
    }
    boolean underEpic = item.kind().equals(JiraDraftBuilder.STORY);
    if (parentKey != null && (item.kind().equals(JiraDraftBuilder.SUBTASK) || underEpic && cfg.cloud())) {
      f.putObject("parent").put("key", parentKey);
    } else if (parentKey != null && underEpic) {
      String epicLink = JiraConfigService.epicLink(cfg, meta);
      if (epicLink != null) {
        f.put(epicLink, parentKey); // Server/DC: a story joins its epic through the Epic Link custom field
      }
    }
    if (item.kind().equals(JiraDraftBuilder.EPIC) && !cfg.cloud() && meta != null && meta.epicNameField() != null) {
      f.put(meta.epicNameField(), item.title());
    }
    if (item.estimateDays() != null && !cfg.estimateField().isBlank() && onScreen(meta, item.issueType(), cfg.estimateField())) {
      if (cfg.estimateField().equals("timetracking")) {
        f.putObject("timetracking").put("originalEstimate", Math.max(1, Math.round(item.estimateDays() * 8)) + "h");
      } else {
        f.put(cfg.estimateField(), item.estimateDays());
      }
    }
    JiraConfigService.requiredDefaults(f, cfg, meta, item.issueType(), cfg.cloud());
    return f;
  }

  private static boolean onScreen(Meta meta, String type, String field) {
    return meta == null || meta.types().stream().filter(t -> t.name().equals(type))
        .anyMatch(t -> t.fields().stream().anyMatch(x -> x.id().equals(field)));
  }

  private String me(Ctx ctx) {
    Meta meta = ctx.meta();
    String cached = meta == null ? null : ctx.cfg().cloud() ? meta.accountId() : meta.accountName();
    if (cached != null && !cached.isBlank()) {
      return cached;
    }
    JsonNode me = ctx.client().myself();
    return ctx.cfg().cloud() ? me.path("accountId").asText(null) : me.path("name").asText(null);
  }

  /**
   * FR-168 "Đẩy thử": one sample issue built by the same code as a real push (issue type, labels with risk and week, component,
   * assignee, estimate, required defaults); the PMO checks it and deletes it on Jira (DevMap never deletes).
   */
  public JiraConfigService.TestIssue testPush(String project) {
    JiraConfig cfg = enabled(project);
    Ctx ctx = new Ctx(project, null, cfg, configs.client(cfg, project), configs.meta(project), null);
    List<String> base = new ArrayList<>();
    String risk = cfg.riskLabels().get("STANDARD");
    if (risk != null && !risk.isBlank()) {
      base.add(JiraDraftBuilder.label(risk));
    }
    List<String> comps = cfg.components().values().stream().filter(c -> !c.isBlank()).sorted().limit(1).toList();
    Item item = new Item("main", null, JiraDraftBuilder.PARENT, null, cfg.prefixed("[DevMap] Issue thử – kiểm tra rồi xoá"),
        cfg.issueTypes().get("FEAT"), "Issue mẫu do DevMap tạo khi PMO bấm **Đẩy thử**, dựng giống hệt khi đẩy ticket thật.\n\n"
        + "- Kiểm tra loại issue, người nhận, label (gồm nhãn tuần), component, ước lượng, mô tả.\n"
        + "- Xoá issue này trên Jira sau khi kiểm tra.", comps, base, List.of(), 1.0, List.of(), "", null);
    String week = cfg.weekLabel().enabled() ? cfg.weekLabel().label(LocalDate.now(clock)) : null;
    String key = createOne(ctx, item, null, labels(cfg, item, week));
    return new JiraConfigService.TestIssue(key, cfg.browse(key));
  }

  /** FR-176: the top key into task.md (and the branch, FR-177), each T-n's key into plan.md. */
  private void writeBack(String project, Task task, JiraStore store) {
    String own = store.key(JiraDraftBuilder.TICKET);
    if (own != null) { // under an existing parent, the ticket's own sub-task is its issue (and names the branch)
      tasks.setExternalRef(project, task.id(), own, true, Actor.DEVMAP);
    } else if (store.top() != null) { // a parent shared with other tickets must not rename the branch: they would collide
      tasks.setExternalRef(project, task.id(), store.top(), store.parent() == null, Actor.DEVMAP);
    }
    Map<String, String> keys = new LinkedHashMap<>();
    store.items().forEach((ref, e) -> {
      if (ref.startsWith("T-")) {
        keys.put(ref, e.key());
      }
    });
    tasks.writePlanKeys(project, task.id(), keys);
  }

  // ------------------------------------------------------------------ update (FR-180, FR-181)

  /** Draft now vs jira.json: new T-n, changed T-n or top description, T-n no longer planned. */
  static List<Update> diff(JiraStore store, List<Item> built, List<Item> shown, int planVersion) {
    List<Update> out = new ArrayList<>();
    Set<String> refs = new LinkedHashSet<>();
    for (int k = 0; k < built.size(); k++) {
      Item b = built.get(k);
      Item s = k < shown.size() ? shown.get(k) : b;
      refs.add(b.ref());
      Entry e = store.items().get(b.ref());
      if (e == null) {
        if (!store.dropped().contains(b.ref())) {
          out.add(new Update(b.ref(), "create", null, s.title(), s.description()));
        }
      } else if (e.src() != null && !e.src().equals(b.src())) {
        out.add(new Update(b.ref(), b.top() ? "parent" : "edit", e.key(), s.title(), s.description()));
      }
    }
    store.items().forEach((ref, e) -> {
      if (e.src() != null && !refs.contains(ref) && !store.outOfScope().contains(ref) && !store.dropped().contains(ref)) {
        out.add(new Update(ref, "comment", e.key(), ref, "Không còn trong phạm vi (plan v" + planVersion + ")"));
      }
    });
    return out;
  }

  /** selected: refs the PMO kept ticked (null = all); choices: ref → jira | devmap | skip for issues edited on Jira (FR-181). */
  public synchronized Result update(String project, String id, List<String> selected, Map<String, String> choices, Actor actor) {
    Task task = task(project, id);
    Path folder = tasks.folder(project, id);
    JiraStore store = JiraStore.load(folder);
    JiraConfig cfg = target(enabled(project), store);
    JiraClient client = configs.client(cfg, project);
    if (store.top() == null) {
      throw new IllegalStateException(id + " chưa có issue trên Jira: dùng Đẩy lên Jira");
    }
    String plan = doc(project, id, "plan.md");
    Draft draft = build(project, task, cfg, plan, store.parent());
    List<Item> shown = titled(project, cfg, folder, draft.items());
    int v = repo.versionCount(folder, "plan.md");
    Map<String, Item> byRef = new LinkedHashMap<>();
    shown.forEach(i -> byRef.put(i.ref(), i));
    Map<String, String> src = new LinkedHashMap<>();
    draft.items().forEach(i -> src.put(i.ref(), i.src()));
    Map<String, String> pick = choices == null ? Map.of() : choices;
    List<Update> todo = diff(store, draft.items(), shown, v).stream().filter(u -> selected == null || selected.contains(u.ref())).toList();
    String week = cfg.weekLabel().enabled() ? cfg.weekLabel().label(LocalDate.now(clock)) : null;
    List<String> addWeek = week != null && cfg.weekLabel().onUpdate().equals("add_current") ? List.of(week) : List.of();
    Ctx ctx = new Ctx(project, task, cfg, client, configs.meta(project, cfg), folder);
    List<String> done = new ArrayList<>();
    List<Failure> errors = new ArrayList<>();
    List<Conflict> conflicts = new ArrayList<>();
    try {
      for (Update u : todo) {
        Item item = byRef.get(u.ref());
        try {
          switch (u.op()) {
            case "create" -> {
              String parentKey = item.parent() == null ? null : store.key(item.parent()) != null ? store.key(item.parent()) : store.top();
              String key = createOne(ctx, item, parentKey, labels(cfg, item, week));
              record(store, item, key, src, ctx);
              done.add("tạo " + key);
            }
            case "comment" -> {
              client.comment(u.key(), JiraFormat.description(u.description(), cfg.cloud()));
              store.outOfScope().add(u.ref());
              log(ctx, "comment " + u.key(), u.description());
              done.add("comment " + u.key());
            }
            default -> {
              Entry e = store.items().get(u.ref());
              JsonNode cur = client.issue(u.key(), "summary,description").path("fields");
              String fp = JiraFormat.fingerprint(cur.path("summary").asText(), cur.path("description"));
              String choice = pick.get(u.ref());
              if (!fp.equals(e.sent()) && !"devmap".equals(choice)) {
                if ("jira".equals(choice)) { // keep Jira's text: DevMap stops proposing this change
                  store.items().put(u.ref(), new Entry(e.key(), e.kind(), e.repo(), src.get(u.ref()), fp, now()));
                } else if (choice == null) {
                  conflicts.add(new Conflict(u.ref(), u.key(), cur.path("summary").asText() + "\n\n"
                      + JiraFormat.plain(cur.path("description")), item.title() + "\n\n" + item.description()));
                }
                continue;
              }
              ObjectNode f = JiraClient.JSON.createObjectNode();
              f.put("summary", item.title());
              f.set("description", JiraFormat.description(item.description(), cfg.cloud()));
              client.edit(u.key(), f, item.top() || cfg.weekLabel().applyTo().equals("all") ? addWeek : List.of());
              store.items().put(u.ref(), new Entry(e.key(), e.kind(), item.repo(), src.get(u.ref()),
                  JiraFormat.fingerprint(item.title(), f.get("description")), now()));
              log(ctx, "sửa " + u.key(), "ok");
              done.add("sửa " + u.key());
            }
          }
          store.save(folder);
        } catch (JiraException e) {
          if (e.offline()) {
            throw e;
          }
          errors.add(new Failure(u.ref(), e.getMessage()));
          log(ctx, u.op() + " " + u.ref(), "lỗi: " + e.getMessage());
        }
      }
      links(ctx, store, shown, errors);
      store = store.withPending(null);
      store.save(folder);
    } catch (JiraException e) {
      store = store.withPending(new Pending("update", null, selected, pick, now(), "Có thay đổi chưa gửi Jira (" + e.getMessage() + ")"));
      store.save(folder);
      tasks.changed(project, id);
      return new Result(done, errors, conflicts, true, card(project, id));
    }
    writeBack(project, task, store);
    if (!done.isEmpty() || !errors.isEmpty()) {
      tasks.note(project, id, actor, "Cập nhật Jira: " + (done.isEmpty() ? "không có thay đổi" : String.join(", ", done))
          + (errors.isEmpty() ? "" : "; " + errors.size() + " mục lỗi"));
    }
    tasks.changed(project, id);
    return new Result(done, errors, conflicts, false, card(project, id));
  }

  // ------------------------------------------------------------------ queue (FR-178)

  /** Sends what waits for the network; true when it went through (or failed for good: the card then shows the errors). */
  public synchronized boolean retry(String project, String id) {
    Path folder = tasks.folder(project, id);
    JiraStore store = JiraStore.load(folder);
    Pending p = store.pending();
    if (p == null) {
      return true;
    }
    JiraConfig cfg = target(enabled(project), store);
    Result r;
    if (p.kind().equals("push")) {
      Task task = task(project, id);
      Draft draft = build(project, task, cfg, doc(project, id, "plan.md"), store.parent());
      r = send(project, task, folder, store, cfg, configs.client(cfg, project), p.items(), draft, Actor.DEVMAP);
    } else {
      r = update(project, id, p.selected(), p.choices(), Actor.DEVMAP);
    }
    return !r.queued();
  }

  /** Every minute while DevMap serves: tickets whose Jira work waits for the network. */
  @EventListener(ApplicationReadyEvent.class)
  public void startRetryTimer() {
    var timer = Executors.newSingleThreadScheduledExecutor(r -> {
      Thread t = new Thread(r, "jira-retry");
      t.setDaemon(true);
      return t;
    });
    timer.scheduleWithFixedDelay(this::retryAll, 1, 1, TimeUnit.MINUTES);
  }

  void retryAll() {
    for (Project p : projects.list()) {
      if (p.config() == null || !p.config().jira().enabled() || secrets.load(p.name()).isEmpty()) {
        continue;
      }
      for (Task t : tasks.list(p.name())) {
        try {
          if (JiraStore.load(tasks.folder(p.name(), t.id())).pending() != null) {
            retry(p.name(), t.id());
          }
        } catch (RuntimeException e) {
          LOG.warn("Jira: gửi lại {} {} lỗi: {}", p.name(), t.id(), e.getMessage());
        }
      }
    }
  }

  // ------------------------------------------------------------------ PR link (FR-184)

  /** The PMO confirmed a push: with add_pr_link on, the top issue links to the pushed branch (the one write outside a Jira card). */
  @EventListener
  public void onPushed(TicketGitService.Pushed e) {
    try {
      JiraConfig cfg = configs.config(e.project());
      Task task = task(e.project(), e.id());
      if (!cfg.enabled() || !cfg.options().addPrLink() || task.externalRef() == null || e.remote() == null
          || secrets.load(e.project()).isEmpty()) {
        return;
      }
      String web = "https://" + com.devmap.config.RepoConfig.normalize(e.remote());
      String url = web + (web.contains("gitlab") ? "/-/tree/" : "/tree/") + e.branch();
      configs.client(cfg, e.project()).remoteLink(task.externalRef(), "devmap:" + e.repo() + ":" + e.branch(), url,
          e.repo() + ": " + e.branch());
      tasks.note(e.project(), e.id(), Actor.DEVMAP, "Jira: thêm link branch " + e.branch() + " (" + e.repo() + ") vào "
          + task.externalRef());
      audit.add(dataDir(e.project()), "DEVMAP", e.id(), e.repo(), null, "jira", "remote link " + task.externalRef() + ": ok");
    } catch (RuntimeException ex) {
      LOG.warn("Jira: không thêm được link PR cho {}: {}", e.id(), ex.getMessage());
      try {
        tasks.note(e.project(), e.id(), Actor.DEVMAP, "Jira: không thêm được link branch (" + ex.getMessage() + ")");
      } catch (RuntimeException ignored) {
        // the ticket is gone: nothing to note
      }
    }
  }

  // ------------------------------------------------------------------ AI titles (FR-167)

  /** With ai_titles on, titles rewritten once by the cheap model and cached in jira.json; off, the template titles. */
  private List<Item> titled(String project, JiraConfig cfg, Path folder, List<Item> items) {
    if (!cfg.options().aiTitles() || items.isEmpty()) {
      return items;
    }
    JiraStore store = JiraStore.load(folder);
    List<String> missing = items.stream().map(Item::title).filter(t -> !store.titles().containsKey(t)).distinct().toList();
    if (!missing.isEmpty()) {
      String pre = cfg.titlePrefix().isEmpty() ? "" : cfg.titlePrefix() + " "; // the model rewrites the words, the prefix stays ours
      Map<String, String> descOf = new java.util.HashMap<>();
      items.forEach(i -> descOf.putIfAbsent(i.title(), i.description()));
      List<String> rewritten = rewrite(project, missing.stream().map(t -> (t.startsWith(pre) ? t.substring(pre.length()) : t) + " ⟫ "
          + JiraDraftBuilder.clip(descOf.getOrDefault(t, "").replaceAll("(?m)^#+.*$", "").replaceAll("\\s+", " ").strip(), 300)).toList());
      if (rewritten.size() == missing.size()) {
        for (int k = 0; k < missing.size(); k++) {
          store.titles().put(missing.get(k), rewritten.get(k));
        }
        store.save(folder);
      }
    }
    var sc = projects.get(project).config().secrets();
    return items.stream().map(i -> store.titles().containsKey(i.title())
        ? i.with(cfg.prefixed(masker.mask(store.titles().get(i.title()), sc).text()), i.description(), i.labels()) : i).toList();
  }

  private List<String> rewrite(String project, List<String> titles) {
    String token = UUID.randomUUID().toString();
    Path dir = scratch.resolve(token);
    try {
      Files.createDirectories(dir);
      String model = projects.get(project).config().docs().migrateModel();
      AgentProvider.Result r = provider.run(new AgentProvider.Call(TITLE_PROMPT, String.join("\n", titles), dir, null, token, model),
          e -> { });
      if (!r.ok()) {
        return List.of();
      }
      return r.text().strip().lines().map(String::strip).filter(l -> !l.isEmpty())
          .map(l -> l.replaceFirst("^\\d+[.)]\\s*", "").replaceFirst("^[-*]\\s*", "")).map(l -> l.length() > 250 ? l.substring(0, 249) : l)
          .toList();
    } catch (IOException | RuntimeException e) {
      LOG.warn("Jira: không viết lại được tiêu đề: {}", e.getMessage());
      return List.of();
    } finally {
      try (var walk = Files.walk(dir)) {
        walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
      } catch (IOException ignored) {
        // scratch folder of one session: harmless if it stays
      }
    }
  }

  // ------------------------------------------------------------------ helpers

  private JiraConfig enabled(String project) {
    JiraConfig cfg = configs.config(project);
    if (!cfg.enabled()) {
      throw new IllegalStateException("Dự án " + project + " chưa bật tích hợp Jira (Cấu hình → Jira)");
    }
    return cfg;
  }

  private Task task(String project, String id) {
    return tasks.list(project).stream().filter(t -> t.id().equals(id)).findFirst()
        .orElseThrow(() -> new NoSuchElementException("Không có ticket " + id));
  }

  private String doc(String project, String id, String name) {
    try {
      return tasks.readDoc(project, id, name).content();
    } catch (NoSuchElementException e) {
      return "";
    }
  }

  private Path dataDir(String project) {
    return Path.of(projects.get(project).dataDir());
  }

  /** NFR-10 / §4: time, ticket, operation, issue key, result; never a token nor the content sent. */
  private void log(Ctx ctx, String op, String result) {
    audit.add(dataDir(ctx.project()), "DEVMAP", ctx.task() == null ? null : ctx.task().id(), null, null, "jira", op + ": " + result);
  }

  private String now() {
    return LocalDateTime.now(clock).withNano(0).toString();
  }
}
