package com.devmap.jira;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.SampleRepos;
import com.devmap.agent.AgentProvider;
import com.devmap.audit.AuditLog;
import com.devmap.config.JiraConfig;
import com.devmap.config.ProjectRepository;
import com.devmap.config.ProjectService;
import com.devmap.config.ProjectService.RepoInput;
import com.devmap.config.ServiceDetector;
import com.devmap.config.WorkspaceRepository;
import com.devmap.git.GitService;
import com.devmap.jira.JiraDraftBuilder.Item;
import com.devmap.secret.SecretMasker;
import com.devmap.ticket.RequestCleaner;
import com.devmap.ticket.TaskRepository;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TicketGitService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** PROMPT_JIRA AC-83 → AC-98 against an in-memory Jira (Cloud and Server/DC). */
class JiraPushServiceTest {

  static final String TOKEN = "jira-tok-SECRET-0123456789";
  static final Instant MONDAY_W50 = Instant.parse("2026-12-07T03:00:00Z");

  @TempDir
  Path tmp;

  ProjectService projects;
  TaskService tasks;
  JiraConfigService configs;
  JiraPushService push;
  MemSecrets secrets = new MemSecrets();
  FakeJira jira;
  final AtomicInteger agentCalls = new AtomicInteger();
  AgentProvider provider = (call, sink) -> {
    agentCalls.incrementAndGet();
    return new AgentProvider.Result(true, call.prompt().lines().map(l -> "AI: " + l.split(" ⟫")[0])
        .reduce((a, b) -> a + "\n" + b).orElse(""),
        AgentProvider.Usage.ZERO);
  };

  /** The OS key store, in memory. */
  static class MemSecrets extends JiraSecrets {
    final Map<String, Cred> store = new HashMap<>();

    @Override
    public Optional<Cred> load(String project) {
      return Optional.ofNullable(store.get(project));
    }

    @Override
    public void save(String project, String user, String token) {
      store.put(project, new Cred(user, token));
    }

    @Override
    public void remove(String project) {
      store.remove(project);
    }
  }

  void setUp(boolean cloud) throws Exception {
    Path repos = SampleRepos.create(tmp.resolve("repos"));
    projects = new ProjectService(new WorkspaceRepository(tmp.resolve("home")), new ProjectRepository(), new ServiceDetector(),
        new GitService());
    projects.create("shop", tmp.resolve("data"), "#ff8800", List.of(
        new RepoInput(repos.resolve("order-service").toString(), "test"),
        new RepoInput(repos.resolve("payment-service").toString(), "main")));
    AuditLog audit = new AuditLog(new SecretMasker());
    tasks = new TaskService(projects, new TaskRepository(), new SecretMasker(), new RequestCleaner(), e -> {
      if (e instanceof AuditLog.Event a) {
        audit.on(a);
      }
    }, new GitService());
    configs = new JiraConfigService(projects, secrets, tmp.resolve("home"));
    push = new JiraPushService(projects, tasks, new TaskRepository(), new SecretMasker(), configs, secrets, audit, provider,
        tmp.resolve("home"));
    push.clock = Clock.fixed(MONDAY_W50, ZoneId.of("Asia/Ho_Chi_Minh"));
    jira = new FakeJira(cloud, cloud ? "pmo@x.vn" : "", TOKEN);
    secrets.save("shop", cloud ? "pmo@x.vn" : "", TOKEN);
    enable(cfg(cloud, null, null, null));
  }

  JiraConfig cfg(boolean cloud, JiraConfig.Split split, JiraConfig.WeekLabel week, Map<String, String> required) {
    return new JiraConfig(true, cloud ? "cloud" : "server", jira.url(), "LB", null, Map.of("order-service", "Order",
        "payment-service", "Payment"), null, week, required, split, null, null, null, null, null, null, null);
  }

  void enable(JiraConfig c) {
    projects.update("shop", projects.get("shop").config().withJira(c));
  }

  String ticket(String code, String rows) {
    String id = tasks.create("shop", "FEAT", code, "Hoàn tiền một phần", "Hoàn tiền một phần cho order-service").task().id();
    tasks.writeDoc("shop", id, "analysis.md", JiraDraftBuilderTest.ANALYSIS, Actor.SA);
    tasks.writeDoc("shop", id, "plan.md", JiraDraftBuilderTest.plan(rows), Actor.SA);
    tasks.transition("shop", id, "analysis", Actor.SA);
    tasks.transition("shop", id, "wait_approval", Actor.SA);
    return id;
  }

  Path folder(String id) {
    return tasks.folder("shop", id);
  }

  JsonNode issue(String key) {
    return jira.issues.get(key);
  }

  List<String> labels(String key) {
    List<String> out = new ArrayList<>();
    issue(key).path("labels").forEach(l -> out.add(l.asText()));
    return out;
  }

  /** AC-95: whatever a test did, Jira never got a transition or a delete. */
  @AfterEach
  void noForbiddenRequest() {
    if (jira != null) {
      assertThat(jira.requests).noneMatch(r -> r.method().equals("DELETE") || r.path().contains("/transitions"));
      jira.stop();
    }
  }

  /** AC-87 / AC-90 (Cloud): Story + 5 sub-tasks + blocks links, components, labels, ADF; keys written back everywhere. */
  @Test
  void cloudPushSplitsLinksAndWritesKeysBack() throws Exception {
    setUp(true);
    String id = ticket("NYX-1", JiraDraftBuilderTest.FIVE);
    assertThat(push.card("shop", id).state()).isEqualTo("push");
    assertThat(push.card("shop", id).week()).isEqualTo("Week_50");

    JiraPushService.Result r = push.push("shop", id, null, Actor.PMO);

    assertThat(r.errors()).isEmpty();
    assertThat(r.created()).hasSize(6);
    JiraStore store = JiraStore.load(folder(id));
    String story = store.top();
    assertThat(issue(story).path("issuetype").path("name").asText()).isEqualTo("Story");
    assertThat(issue(story).path("description").path("type").asText()).isEqualTo("doc");
    assertThat(issue(story).path("description").toString()).contains("\"type\":\"table\"");
    assertThat(labels(story)).containsExactly("Week_50");
    String t1 = store.key("T-1");
    String t5 = store.key("T-5");
    assertThat(issue(t1).path("issuetype").path("name").asText()).isEqualTo("Sub-task");
    assertThat(issue(t1).path("parent").path("key").asText()).isEqualTo(story);
    assertThat(issue(t1).path("components").get(0).path("name").asText()).isEqualTo("Payment");
    assertThat(labels(t5)).containsExactly("Week_50");
    assertThat(issue(story).path("assignee").path("accountId").asText()).isEqualTo("acc-1");
    assertThat(jira.count("POST", "/issue/bulk")).isEqualTo(1);
    assertThat(jira.links).hasSize(5).anyMatch(l -> l[0].equals(t1) && l[1].equals(store.key("T-2")) && l[2].equals("Blocks"))
        .anyMatch(l -> l[0].equals(store.key("T-4")) && l[1].equals(t5));

    var task = tasks.list("shop").get(0);
    assertThat(task.externalRef()).isEqualTo(story);
    assertThat(task.branch()).isEqualTo("feature/" + story + "-hoan-tien-mot-phan");
    assertThat(Files.readString(folder(id).resolve("task.md"))).contains("external_ref: " + story);
    assertThat(tasks.readDoc("shop", id, "plan.md").content()).contains("| Jira |", "| 4h | " + t1 + " |");
    assertThat(JiraStore.refs(folder(id), "order-service")).containsExactly(store.key("T-3"), store.key("T-4"), t5);
    assertThat(JiraStore.refs(folder(id), "payment-service")).containsExactly(t1, store.key("T-2"));
    assertThat(push.card("shop", id).state()).isEqualTo("pushed");
  }

  ObjectNode existing(String json) throws Exception {
    return (ObjectNode) JiraClient.JSON.readTree(json);
  }

  /** Parent picked at creation: every T-n becomes a sub-task of the existing issue; nothing else made, the branch keeps the code. */
  @Test
  void parentIssueTakesEveryItemAsSubtask() throws Exception {
    setUp(true);
    jira.issues.put("LB-900", existing("{\"summary\":\"Epic cũ\",\"issuetype\":{\"name\":\"Story\",\"subtask\":false}}"));
    String id = ticket("NYX-7", JiraDraftBuilderTest.FIVE);
    push.setTarget("shop", id, JiraPushService.checkTarget("", " lb-900 "), true);
    JiraPushService.Card card = push.card("shop", id);
    assertThat(card.mode()).isEqualTo("subtask");
    assertThat(card.parent()).isEqualTo("LB-900");
    assertThat(card.project()).isEqualTo("LB");
    assertThat(card.keys()).containsEntry("main", "LB-900");

    JiraPushService.Result r = push.push("shop", id, card.items(), Actor.PMO);

    assertThat(r.errors()).isEmpty();
    assertThat(r.created()).hasSize(5);
    JiraStore store = JiraStore.load(folder(id));
    for (String t : List.of("T-1", "T-2", "T-3", "T-4", "T-5")) {
      assertThat(issue(store.key(t)).path("parent").path("key").asText()).isEqualTo("LB-900");
      assertThat(issue(store.key(t)).path("issuetype").path("name").asText()).isEqualTo("Sub-task");
    }
    assertThat(issue("LB-900").path("summary").asText()).isEqualTo("Epic cũ");
    var task = tasks.list("shop").get(0);
    assertThat(task.externalRef()).isEqualTo("LB-900");
    assertThat(task.branch()).contains("NYX-7");
    assertThat(push.card("shop", id).state()).isEqualTo("pushed");
  }

  /** A target alone (jira.json written at creation) is not a request to push: the card waits for SA as before. */
  @Test
  void targetAloneDoesNotOpenTheCard() throws Exception {
    setUp(true);
    String id = tasks.create("shop", "FEAT", "NYX-12", "Hoàn tiền", "Hoàn tiền cho order-service").task().id();
    tasks.writeDoc("shop", id, "plan.md", JiraDraftBuilderTest.plan(JiraDraftBuilderTest.FIVE), Actor.SA);
    push.setTarget("shop", id, JiraPushService.checkTarget("OPS", null), true);
    assertThat(push.card("shop", id).state()).isEqualTo("none");
    push.reopen("shop", id, Actor.PMO);
    assertThat(push.card("shop", id).state()).isEqualTo("push");
    assertThat(JiraStore.load(folder(id)).project()).isEqualTo("OPS");
  }

  /** "Tạo task Jira" unticked at creation: SA done, still no card; menu ⋯ → Đẩy lên Jira brings it back. */
  @Test
  void untickedAtCreationStartsSkipped() throws Exception {
    setUp(true);
    String id = ticket("NYX-13", JiraDraftBuilderTest.FIVE);
    assertThat(push.card("shop", id).state()).isEqualTo("push");
    push.setTarget("shop", id, JiraPushService.checkTarget(null, null), false);
    assertThat(push.card("shop", id).state()).isEqualTo("skipped");
    push.reopen("shop", id, Actor.PMO);
    assertThat(push.card("shop", id).state()).isEqualTo("push");
  }

  /** No T-n under a parent: the ticket itself is one sub-task in the parent's project; its key names the ticket and the branch. */
  @Test
  void parentWithoutItemsMakesTheTicketASubtask() throws Exception {
    setUp(true);
    jira.issues.put("OPS-5", existing("{\"issuetype\":{\"name\":\"Task\",\"subtask\":false}}"));
    String id = ticket("NYX-8", "");
    push.setTarget("shop", id, JiraPushService.checkTarget("LB", "OPS-5"), true);

    JiraPushService.Result r = push.push("shop", id, null, Actor.PMO);

    assertThat(r.errors()).isEmpty();
    String own = JiraStore.load(folder(id)).key(JiraDraftBuilder.TICKET);
    assertThat(own).startsWith("OPS-");
    assertThat(issue(own).path("project").path("key").asText()).isEqualTo("OPS");
    assertThat(issue(own).path("parent").path("key").asText()).isEqualTo("OPS-5");
    var task = tasks.list("shop").get(0);
    assertThat(task.externalRef()).isEqualTo(own);
    assertThat(task.branch()).contains(own);
    assertThat(JiraStore.refs(folder(id), "order-service")).containsExactly(own);
  }

  /** A ticket aimed at another project without a parent: DevMap's own tree goes there, with that project's metadata. */
  @Test
  void ticketProjectOverridesTheConfiguredOne() throws Exception {
    setUp(false);
    String id = ticket("NYX-9", JiraDraftBuilderTest.FIVE);
    push.setTarget("shop", id, JiraPushService.checkTarget("ops", null), true);
    assertThat(push.card("shop", id).project()).isEqualTo("OPS");

    push.push("shop", id, null, Actor.PMO);

    JiraStore store = JiraStore.load(folder(id));
    assertThat(store.top()).startsWith("OPS-");
    assertThat(store.key("T-1")).startsWith("OPS-");
    assertThat(jira.requests).anyMatch(q -> q.path().contains("/issue/createmeta/OPS/"));
    assertThat(jira.requests).filteredOn(q -> q.path().contains("/search")).allMatch(q -> q.path().contains("OPS"));
  }

  /** A typo is refused before the ticket exists; a sub-task or a missing issue cannot be the parent. */
  @Test
  void badParentIsRefused() throws Exception {
    assertThatThrownBy(() -> JiraPushService.checkTarget("", "LB")).hasMessageContaining("ticket cha");
    assertThatThrownBy(() -> JiraPushService.checkTarget("l b", "")).hasMessageContaining("Project key");
    setUp(true);
    jira.issues.put("LB-901", existing("{\"issuetype\":{\"name\":\"Sub-task\",\"subtask\":true}}"));
    String id = ticket("NYX-10", JiraDraftBuilderTest.FIVE);
    push.setTarget("shop", id, JiraPushService.checkTarget(null, "LB-901"), true);
    assertThatThrownBy(() -> push.push("shop", id, null, Actor.PMO)).hasMessageContaining("là sub-task");
    String other = ticket("NYX-11", JiraDraftBuilderTest.FIVE);
    push.setTarget("shop", other, JiraPushService.checkTarget(null, "LB-404"), true);
    assertThatThrownBy(() -> push.push("shop", other, null, Actor.PMO)).hasMessageContaining("Không đọc được issue cha LB-404");
  }

  /** AC-87 / AC-88 (Server/DC): Bearer PAT, wiki markup, /search; Epic → Story by group via Epic Link → sub-tasks. */
  @Test
  void serverEpicUsesEpicLinkAndWiki() throws Exception {
    setUp(false);
    enable(cfg(false, new JiraConfig.Split(null, null, null, 2), null, null));
    configs.refreshMeta("shop");
    String id = ticket("NYX-1", JiraDraftBuilderTest.FIVE);

    push.push("shop", id, null, Actor.PMO);

    JiraStore store = JiraStore.load(folder(id));
    String epic = store.top();
    assertThat(issue(epic).path("issuetype").path("name").asText()).isEqualTo("Epic");
    assertThat(issue(epic).path("customfield_10009").asText()).isEqualTo("[BE] Hoàn tiền một phần");
    String story = store.key("G:payment-service");
    assertThat(issue(story).path("customfield_10008").asText()).isEqualTo(epic);
    assertThat(issue(story).has("parent")).isFalse();
    assertThat(issue(store.key("T-1")).path("parent").path("key").asText()).isEqualTo(story);
    assertThat(issue(store.key("T-3")).path("parent").path("key").asText()).isEqualTo(store.key("G:order-service"));
    assertThat(issue(epic).path("description").asText()).contains("||Mã||Khi||Thì||BR||");
    assertThat(issue(epic).path("assignee").path("name").asText()).isEqualTo("pmo");
    assertThat(tasks.list("shop").get(0).externalRef()).isEqualTo(epic);
  }

  /** AC-88 (Cloud): a story joins its epic through `parent`. */
  @Test
  void cloudEpicUsesParent() throws Exception {
    setUp(true);
    enable(cfg(true, new JiraConfig.Split(null, null, null, 2), null, null));
    String id = ticket("NYX-1", JiraDraftBuilderTest.FIVE);

    push.push("shop", id, null, Actor.PMO);

    JiraStore store = JiraStore.load(folder(id));
    assertThat(issue(store.key("G:order-service")).path("parent").path("key").asText()).isEqualTo(store.top());
  }

  /** AC-89: merge two items, rename one, drop one → Jira gets that tree; "Bỏ qua" sends nothing. */
  @Test
  void pmoEditsTheTreeOrSkips() throws Exception {
    setUp(true);
    String id = ticket("NYX-1", JiraDraftBuilderTest.FIVE);
    List<Item> items = new ArrayList<>(push.card("shop", id).items());
    Item t1 = items.get(1);
    Item t2 = items.get(2);
    Item t3 = items.get(3);
    Item merged = new Item(t1.ref(), List.of("T-1", "T-2"), t1.kind(), t1.parent(), "API hoàn tiền và giới hạn", t1.issueType(),
        t1.description() + "\n" + t2.description(), t1.components(), t1.labels(), t1.acs(), 1.0, List.of(), t1.repo(), t1.src());
    Item renamed = new Item(t3.ref(), t3.refs(), t3.kind(), t3.parent(), "Order gọi Payment để hoàn", t3.issueType(), t3.description(),
        t3.components(), t3.labels(), t3.acs(), t3.estimateDays(), t3.dependsOn(), t3.repo(), t3.src());
    List<Item> edited = List.of(items.get(0), merged, renamed, items.get(5)); // T-4 dropped

    push.push("shop", id, edited, Actor.PMO);

    JiraStore store = JiraStore.load(folder(id));
    assertThat(jira.issues).hasSize(4);
    assertThat(store.key("T-1")).isEqualTo(store.key("T-2"));
    assertThat(issue(store.key("T-1")).path("description").toString()).contains("Thêm API hoàn tiền", "Kiểm tra giới hạn hoàn");
    assertThat(issue(store.key("T-1")).path("summary").asText()).isEqualTo("[BE] API hoàn tiền và giới hạn");
    assertThat(issue(store.key("T-3")).path("summary").asText()).isEqualTo("[BE] Order gọi Payment để hoàn");
    assertThat(store.key("T-4")).isNull();
    assertThat(store.dropped()).containsExactly("T-4");
    assertThat(push.card("shop", id).state()).isEqualTo("pushed"); // the dropped item is not proposed again

    String other = ticket("NYX-2", JiraDraftBuilderTest.FIVE);
    int before = jira.writes().size();
    push.skip("shop", other, Actor.PMO);
    assertThat(push.card("shop", other).state()).isEqualTo("skipped");
    assertThat(jira.writes()).hasSize(before);
    push.reopen("shop", other, Actor.PMO);
    assertThat(push.card("shop", other).state()).isEqualTo("push");
  }

  /** AC-91: 3 of 5 sub-tasks made, then a failure → Thử lại makes the 2 missing; pushing again makes nothing. */
  @Test
  void retrySendsOnlyWhatIsMissing() throws Exception {
    setUp(true);
    String id = ticket("NYX-1", JiraDraftBuilderTest.FIVE);
    jira.failBulk = List.of(3, 4);

    JiraPushService.Result first = push.push("shop", id, null, Actor.PMO);

    assertThat(first.created()).hasSize(4);
    assertThat(first.errors()).extracting(JiraStore.Failure::ref).containsExactly("T-4", "T-5");
    assertThat(first.errors().get(0).message()).contains("Component không tồn tại");
    JiraPushService.Card card = push.card("shop", id);
    assertThat(card.state()).isEqualTo("push");
    assertThat(card.errors()).hasSize(2);

    jira.failBulk = List.of();
    JiraPushService.Result retry = push.push("shop", id, null, Actor.PMO);
    assertThat(retry.created()).hasSize(2);
    assertThat(retry.errors()).isEmpty();
    assertThat(jira.issues).hasSize(6);
    assertThat(jira.links).hasSize(5);

    JiraPushService.Result again = push.push("shop", id, null, Actor.PMO);
    assertThat(again.created()).isEmpty();
    assertThat(jira.issues).hasSize(6);
    assertThat(push.card("shop", id).state()).isEqualTo("pushed");
  }

  /** AC-92: HTTP 429 waits for Retry-After; offline work is queued and sent once Jira answers again. */
  @Test
  void waitsOnRateLimitAndQueuesWhenOffline() throws Exception {
    setUp(true);
    String id = ticket("NYX-1", "| T-1 | payment-service | RefundApi | Thêm API | AC-1 | Không | 4h |\n");
    jira.rateLimitOnce = true;
    long t0 = System.nanoTime();
    push.push("shop", id, null, Actor.PMO);
    assertThat((System.nanoTime() - t0) / 1_000_000).isGreaterThanOrEqualTo(950);
    assertThat(jira.issues).hasSize(1);

    String other = ticket("NYX-2", "| T-1 | payment-service | RefundApi | Thêm API | AC-1 | Không | 4h |\n");
    jira.offline();
    JiraPushService.Result r = push.push("shop", other, null, Actor.PMO);
    assertThat(r.queued()).isTrue();
    JiraPushService.Card card = push.card("shop", other);
    assertThat(card.state()).isEqualTo("pending");
    assertThat(card.pending()).contains("Có thay đổi chưa gửi Jira");
    push.retryAll(); // still offline: stays queued
    assertThat(push.card("shop", other).state()).isEqualTo("pending");

    jira.online();
    push.retryAll();
    assertThat(push.card("shop", other).state()).isEqualTo("pushed");
    assertThat(jira.issues).hasSize(2);
  }

  /** AC-93: re-approval adds one T-n, edits one, drops one → 3 updates; the dropped one only gets a comment. */
  @Test
  void updateCardAfterThePlanChanged() throws Exception {
    setUp(true);
    String id = ticket("NYX-1", JiraDraftBuilderTest.FIVE);
    push.push("shop", id, null, Actor.PMO);
    JiraStore before = JiraStore.load(folder(id));
    String newRows = JiraDraftBuilderTest.FIVE.replace("Kiểm tra giới hạn hoàn", "Kiểm tra giới hạn hoàn theo ngày")
        .replace("| T-5 | order-service | RefundTest | Test tích hợp | AC-1..AC-2 | T-3, T-4 | 4 giờ |\n",
            "| T-6 | payment-service | RefundAudit | Ghi nhật ký hoàn | AC-1 | T-1 | 2h |\n");
    tasks.writeDoc("shop", id, "plan.md", JiraDraftBuilderTest.plan(newRows), Actor.SA);

    JiraPushService.Card card = push.card("shop", id);
    assertThat(card.state()).isEqualTo("update");
    assertThat(card.updates()).extracting(u -> u.op() + ":" + u.ref()).containsExactlyInAnyOrder("edit:T-2", "create:T-6", "comment:T-5");

    int issues = jira.issues.size();
    push.update("shop", id, null, null, Actor.PMO);

    JiraStore after = JiraStore.load(folder(id));
    assertThat(jira.issues).hasSize(issues + 1);
    assertThat(issue(after.key("T-6")).path("parent").path("key").asText()).isEqualTo(after.top());
    assertThat(issue(before.key("T-2")).path("summary").asText()).isEqualTo("[BE] Kiểm tra giới hạn hoàn theo ngày");
    assertThat(jira.comments.get(before.key("T-5"))).singleElement().asString().contains("Không còn trong phạm vi (plan v2)");
    assertThat(jira.issues).containsKey(before.key("T-5"));
    assertThat(push.card("shop", id).state()).isEqualTo("pushed");
  }

  /** "Không cập nhật": hides the update card without calling Jira; a further plan change brings it back. */
  @Test
  void muteHidesTheUpdateCardUntilThePlanChangesAgain() throws Exception {
    setUp(true);
    String id = ticket("NYX-1", JiraDraftBuilderTest.FIVE);
    push.push("shop", id, null, Actor.PMO);
    tasks.writeDoc("shop", id, "plan.md", JiraDraftBuilderTest.plan(JiraDraftBuilderTest.FIVE.replace("Kiểm tra giới hạn hoàn",
        "Kiểm tra giới hạn mới")), Actor.SA);
    assertThat(push.card("shop", id).state()).isEqualTo("update");
    int writes = jira.writes().size();

    push.mute("shop", id, Actor.PMO);
    assertThat(push.card("shop", id).state()).isEqualTo("pushed");
    assertThat(jira.writes()).hasSize(writes);

    tasks.writeDoc("shop", id, "plan.md", JiraDraftBuilderTest.plan(JiraDraftBuilderTest.FIVE.replace("Kiểm tra giới hạn hoàn",
        "Kiểm tra lần ba")), Actor.SA);
    assertThat(push.card("shop", id).state()).isEqualTo("update");
  }

  /** AC-94: an issue edited on Jira is not overwritten until the PMO chooses. */
  @Test
  void neverOverwritesAnIssueEditedOnJira() throws Exception {
    setUp(true);
    String id = ticket("NYX-1", JiraDraftBuilderTest.FIVE);
    push.push("shop", id, null, Actor.PMO);
    String t2 = JiraStore.load(folder(id)).key("T-2");
    jira.issues.get(t2).put("summary", "Sửa tay trên Jira");
    tasks.writeDoc("shop", id, "plan.md", JiraDraftBuilderTest.plan(JiraDraftBuilderTest.FIVE.replace("Kiểm tra giới hạn hoàn",
        "Kiểm tra giới hạn mới")), Actor.SA);
    long puts = jira.count("PUT", "/issue/");

    JiraPushService.Result r = push.update("shop", id, null, null, Actor.PMO);

    assertThat(r.conflicts()).singleElement().satisfies(c -> {
      assertThat(c.jira()).contains("Sửa tay trên Jira");
      assertThat(c.devmap()).contains("Kiểm tra giới hạn mới");
    });
    assertThat(jira.count("PUT", "/issue/")).isEqualTo(puts);
    assertThat(issue(t2).path("summary").asText()).isEqualTo("Sửa tay trên Jira");
    assertThat(push.card("shop", id).state()).isEqualTo("update");

    push.update("shop", id, null, Map.of("T-2", "jira"), Actor.PMO);
    assertThat(issue(t2).path("summary").asText()).isEqualTo("Sửa tay trên Jira");
    assertThat(push.card("shop", id).state()).isEqualTo("pushed");

    tasks.writeDoc("shop", id, "plan.md", JiraDraftBuilderTest.plan(JiraDraftBuilderTest.FIVE.replace("Kiểm tra giới hạn hoàn",
        "Kiểm tra lần ba")), Actor.SA);
    push.update("shop", id, null, Map.of("T-2", "devmap"), Actor.PMO);
    assertThat(issue(t2).path("summary").asText()).isEqualTo("[BE] Kiểm tra lần ba");
  }

  /** AC-95: no call to transition or delete exists, and the agents have no path to Jira. */
  @Test
  void noForbiddenOperationExists() throws Exception {
    for (Method m : JiraClient.class.getDeclaredMethods()) {
      if (Modifier.isPublic(m.getModifiers())) {
        assertThat(m.getName().toLowerCase()).doesNotContain("transition", "delete", "remove", "status");
      }
    }
    for (String f : List.of("agent/AgentTools.java", "agent/McpServer.java", "agent/ContextBuilder.java")) {
      assertThat(Files.readString(Path.of("src/main/java/com/devmap", f)).toLowerCase()).doesNotContain("jira");
    }
  }

  /** AC-96: a fake token and a machine path in a T-n never leave the machine. */
  @Test
  void requestsCarryNoSecrets() throws Exception {
    setUp(true);
    String id = ticket("NYX-1", "| T-1 | payment-service | D:\\work\\shop\\Refund.java | Dùng ghp_abcdefghijklmnopqrstuvwxyz0123456789"
        + " | AC-1 | Không | 4h |\n| T-2 | order-service | /home/dev/app.yml | Gọi | AC-1 | T-1 | 4h |\n");
    assertThat(push.card("shop", id).items().toString()).doesNotContain("ghp_abcdefghijklmnopqrstuvwxyz0123456789", "D:\\work");

    push.push("shop", id, null, Actor.PMO);

    assertThat(jira.requests).isNotEmpty().allSatisfy(q -> assertThat(q.body() + q.path())
        .doesNotContain("ghp_abcdefghijklmnopqrstuvwxyz0123456789", "D:\\\\work", "D:\\work", "/home/dev"));
  }

  /** AC-98: apply_to parent_only; an update next week keeps the old label or adds the new one, never removes. */
  @Test
  void weekLabelsOnPushAndUpdate() throws Exception {
    setUp(true);
    enable(cfg(true, null, new JiraConfig.WeekLabel(true, null, "parent_only", null), null));
    String id = ticket("NYX-1", JiraDraftBuilderTest.FIVE);
    push.push("shop", id, null, Actor.PMO);
    JiraStore store = JiraStore.load(folder(id));
    assertThat(labels(store.top())).contains("Week_50");
    assertThat(labels(store.key("T-1"))).doesNotContain("Week_50");

    enable(cfg(true, null, new JiraConfig.WeekLabel(true, null, "all", "keep"), null));
    push.clock = Clock.fixed(MONDAY_W50.plusSeconds(7 * 86400), ZoneId.of("Asia/Ho_Chi_Minh"));
    tasks.writeDoc("shop", id, "plan.md", JiraDraftBuilderTest.plan(JiraDraftBuilderTest.FIVE.replace("Thêm API hoàn tiền", "API v2")),
        Actor.SA);
    push.update("shop", id, null, null, Actor.PMO);
    assertThat(labels(store.key("T-1"))).doesNotContain("Week_51");

    enable(cfg(true, null, new JiraConfig.WeekLabel(true, null, "all", "add_current"), null));
    tasks.writeDoc("shop", id, "plan.md", JiraDraftBuilderTest.plan(JiraDraftBuilderTest.FIVE.replace("Thêm API hoàn tiền", "API v3")),
        Actor.SA);
    push.update("shop", id, null, null, Actor.PMO);
    assertThat(labels(store.key("T-1"))).contains("Week_51");
  }

  /** AC-84: connection check right/wrong; required fields block saving; the token is nowhere on disk. */
  @Test
  void configChecksAndKeepsTheTokenOffDisk() throws Exception {
    setUp(true);
    assertThatThrownBy(() -> configs.check("shop", jira.url(), "pmo@x.vn", "wrong")).hasMessageContaining("xác thực");
    JiraConfigService.Check ok = configs.check("shop", jira.url(), "pmo@x.vn", TOKEN);
    assertThat(ok.account()).isEqualTo("PMO Test");
    assertThat(ok.type()).isEqualTo("cloud");
    assertThat(configs.projectList("shop")).extracting(JiraConfigService.Allowed::id).containsExactly("LB", "OPS");

    jira.requiredField = "customfield_10050";
    configs.refreshMeta("shop");
    assertThatThrownBy(() -> configs.save("shop", cfg(true, null, null, null)))
        .hasMessageContaining("Trường bắt buộc chưa có giá trị mặc định: Team (customfield_10050)");
    configs.save("shop", cfg(true, null, null, Map.of("customfield_10050", "Team A")));
    assertThat(configs.status("shop").problems()).isEmpty();
    String id = ticket("NYX-1", "| T-1 | payment-service | RefundApi | Thêm API | AC-1 | Không | 4h |\n");
    push.push("shop", id, null, Actor.PMO);
    assertThat(issue(JiraStore.load(folder(id)).top()).path("customfield_10050").path("id").asText()).isEqualTo("901");
    JiraConfigService.TestIssue test = push.testPush("shop");
    assertThat(test.url()).startsWith(jira.url() + "/browse/LB-");
    JsonNode sample = issue(test.key());
    assertThat(sample.path("issuetype").path("name").asText()).isEqualTo("Story");
    assertThat(sample.path("assignee").path("accountId").asText()).isEqualTo("acc-1");
    assertThat(sample.path("components").get(0).path("name").asText()).isEqualTo("Order");
    assertThat(sample.path("customfield_10050").path("id").asText()).isEqualTo("901");
    assertThat(sample.path("labels").toString()).isEqualTo("[\"Week_50\"]");

    try (var files = Files.walk(tmp.resolve("data"))) {
      for (Path f : files.filter(Files::isRegularFile).toList()) {
        assertThat(Files.readString(f)).as(f.toString()).doesNotContain(TOKEN);
      }
    }
    try (var files = Files.walk(tmp.resolve("home"))) {
      for (Path f : files.filter(Files::isRegularFile).toList()) {
        assertThat(Files.readString(f)).as(f.toString()).doesNotContain(TOKEN);
      }
    }
    assertThat(Files.readString(projects.get("shop").dataDir() == null ? null
        : Path.of(projects.get("shop").dataDir(), "config.yml"))).contains("jira:", "project_key: LB").doesNotContain("pmo@x.vn");
  }

  /** Server/DC is detected from serverInfo and uses a Bearer PAT. */
  @Test
  void detectsServer() throws Exception {
    setUp(false);
    assertThat(configs.check("shop", jira.url(), "", TOKEN).type()).isEqualTo("server");
  }

  /** AC-85: config.yml came from another machine without the token: "Chưa có token", nothing can be pushed. */
  @Test
  void newMachineWithoutToken() throws Exception {
    setUp(true);
    String id = ticket("NYX-1", JiraDraftBuilderTest.FIVE);
    configs.removeToken("shop");

    assertThat(configs.status("shop").token()).isFalse();
    JiraPushService.Card card = push.card("shop", id);
    assertThat(card.state()).isEqualTo("push");
    assertThat(card.token()).isFalse();
    assertThatThrownBy(() -> push.push("shop", id, null, Actor.PMO)).hasMessageContaining("Chưa có token Jira trên máy này");
    assertThat(jira.requests).isEmpty();
  }

  /** AC-83 / AC-97: off = no card at all; reading the cards and the status hint never calls Jira. */
  @Test
  void offMeansNothingAndCardsNeverCallJira() throws Exception {
    setUp(true);
    String id = ticket("NYX-1", JiraDraftBuilderTest.FIVE);
    push.card("shop", id);
    assertThat(jira.requests).isEmpty();

    enable(new JiraConfig(false, "cloud", jira.url(), "LB", null, null, null, null, null, null, null, null, null, null, null, null, null));
    assertThat(push.card("shop", id).state()).isEqualTo("off");
    assertThatThrownBy(() -> push.push("shop", id, null, Actor.PMO)).hasMessageContaining("chưa bật tích hợp Jira");
    assertThat(JiraConfig.OFF.enabled()).isFalse();
    assertThat(JiraConfig.OFF.statusHints()).containsEntry("implement", "In Progress").containsEntry("wait_confirm", "In Review")
        .containsEntry("done", "Done");
  }

  /** FR-184: with add_pr_link on, the confirmed push links the branch to the top issue; off, nothing is written. */
  @Test
  void prLinkOnlyWhenTurnedOn() throws Exception {
    setUp(true);
    String id = ticket("NYX-1", "| T-1 | payment-service | RefundApi | Thêm API | AC-1 | Không | 4h |\n");
    push.push("shop", id, null, Actor.PMO);
    var pushed = new TicketGitService.Pushed("shop", id, "payment-service", "feature/x", "git@github.com:acme/payment.git");
    push.onPushed(pushed);
    assertThat(jira.count("POST", "/remotelink")).isZero();

    enable(new JiraConfig(true, "cloud", jira.url(), "LB", null, null, null, null, null, null, null,
        new JiraConfig.Options(false, true, true), null, null, null, null, null));
    push.onPushed(pushed);
    assertThat(jira.requests).anyMatch(q -> q.path().endsWith("/remotelink")
        && q.body().contains("https://github.com/acme/payment/tree/feature/x"));
  }

  /** FR-167: ai_titles rewrites titles once with the cheap model and keeps them in jira.json. */
  @Test
  void aiTitlesAreAskedOnce() throws Exception {
    setUp(true);
    enable(new JiraConfig(true, "cloud", jira.url(), "LB", null, null, null, null, null, null, null,
        new JiraConfig.Options(true, false, true), null, null, null, null, null));
    String id = ticket("NYX-1", JiraDraftBuilderTest.FIVE);

    assertThat(push.card("shop", id).items().get(1).title()).isEqualTo("[BE] AI: Thêm API hoàn tiền");
    push.card("shop", id);
    assertThat(agentCalls.get()).isEqualTo(1);
    push.redraft("shop", id); // "Đề xuất lại": titles asked again, nothing pushed
    push.card("shop", id);
    assertThat(agentCalls.get()).isEqualTo(2);
    assertThat(JiraStore.load(folder(id)).key("T-1")).isNull();
    push.push("shop", id, null, Actor.PMO);
    assertThat(issue(JiraStore.load(folder(id)).key("T-1")).path("summary").asText()).isEqualTo("[BE] AI: Thêm API hoàn tiền");
  }
}
