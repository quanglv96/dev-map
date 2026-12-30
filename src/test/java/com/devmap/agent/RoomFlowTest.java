package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.SampleRepos;
import com.devmap.agent.AgentProvider.Call;
import com.devmap.agent.AgentProvider.Result;
import com.devmap.agent.AgentProvider.Usage;
import com.devmap.audit.AuditLog;
import com.devmap.config.ProjectRepository;
import com.devmap.config.ProjectService;
import com.devmap.config.ProjectService.RepoInput;
import com.devmap.config.RoomConfig;
import com.devmap.config.ServiceDetector;
import com.devmap.config.WorkspaceRepository;
import com.devmap.git.GitService;
import com.devmap.graph.GraphRepository;
import com.devmap.graph.GraphService;
import com.devmap.graph.SourceIndexer;
import com.devmap.orchestration.EventRepository;
import com.devmap.orchestration.Orchestrator;
import com.devmap.orchestration.SyncEvent;
import com.devmap.orchestration.TriggerRules.Kind;
import com.devmap.proposal.Proposal;
import com.devmap.proposal.ProposalRepository;
import com.devmap.proposal.ProposalService;
import com.devmap.room.BugCaseGuesser;
import com.devmap.room.RoomRouter;
import com.devmap.room.RoomService;
import com.devmap.rule.ConventionService;
import com.devmap.rule.QualityGate;
import com.devmap.rule.RuleRepository;
import com.devmap.rule.RuleService;
import com.devmap.rule.Rules;
import com.devmap.secret.SecretMasker;
import com.devmap.ticket.DocFormat;
import com.devmap.ticket.RequestCleaner;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskChanged;
import com.devmap.ticket.TaskRepository;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import com.devmap.ticket.TicketGitService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

/**
 * PROMPT_ROOM AC-31 → AC-50 with a scripted agent (no LLM): the room, proposals, the trigger table and the hard rule run for real,
 * over the real MCP handler, git repos of samples/shop and the data folder. Everything runs in the test thread, in the order the
 * orchestration picks, so each script below is the next session DevMap starts.
 */
class RoomFlowTest {
  static final AgentPlugins PLUGINS = new AgentPlugins(String.join(",", AgentPlugins.ALL), String.join(",", AgentPlugins.ALL));

  @TempDir
  Path tmp;

  static final ObjectMapper JSON = new ObjectMapper();
  static final String ANALYSIS = """
      # Phân tích

      ## Business rule
      - BR-1: chỉ hoàn tiền đơn đã thanh toán

      ## AC
      - AC-1: Given đơn đã trả When huỷ Then hoàn đủ tiền
      - AC-2: Given đơn chưa trả When huỷ Then không hoàn

      ## Ca kiểm thử
      | mã | AC | Given/When/Then | loại |
      | TC-1 | AC-1 | đơn 100k huỷ → hoàn 100k | đúng |
      | TC-9 | AC-2 | đơn 0đ huỷ → không hoàn | biên |
      """;
  static final String PLAN = """
      # Plan

      ## Việc
      - Bước 1: thêm RefundService ở order-service
      - Bước 2: gọi PaymentClient.refund
      - Bước 3: lưu trạng thái REFUNDED
      - Bước 4: unit test
      - Bước 5: log request id
      - Bước 6: cập nhật README
      - Bước 7: cấu hình timeout
      - Bước 8: dọn code
      - Bước 9: ZZZ-UNRELATED-STEP
      """;
  static final String CODE = "src/main/java/com/shop/order/service/";

  /** BR-21: a complete brief.md; every case "Case | Phải xử lý thế nào | Nếu bỏ sót" becomes AC-1, AC-2… */
  static String brief(String name, String... cases) {
    StringBuilder rows = new StringBuilder();
    for (int i = 0; i < cases.length; i++) {
      rows.append("| AC-").append(i + 1).append(" | ").append(cases[i]).append(" | Chờ |\n");
    }
    return "# " + name + "\n\n## 1. Tính năng này làm gì\n- Hiện tại: chưa có\n- Sau khi sửa: có " + name + "\n- Luồng chính: tạo đơn\n\n"
        + "## 2. Cần sửa gì\n| Chỗ sửa | Hiện tại | Sẽ thành | Vì sao |\n|---|---|---|---|\n| Tạo đơn | chưa có | có | yêu cầu |\n\n"
        + "## 3. Case cần lưu ý khi code\n| Mã | Case | Phải xử lý thế nào | Nếu bỏ sót | Test |\n|---|---|---|---|---|\n" + rows
        + "\n## 4. Không làm và phần bị ảnh hưởng\nKhông có\n\n## 5. Cần bạn quyết\nKhông có\n";
  }

  final GitService git = new GitService();
  final FakeAgent fake = new FakeAgent();
  Path repos;
  Path home;
  ProjectService projects;
  TaskService tasks;
  TicketGitService dev;
  RuleService rules;
  AgentService agents;
  McpServer mcp;
  ProposalService proposals;
  Orchestrator sync;
  RoomService room;
  BugCaseGuesser guesser;
  EventRepository eventRepo;
  AgentTools tools;
  ContextBuilder context;
  GraphService graphs;
  SecretMasker masker;
  org.springframework.context.ApplicationEventPublisher publish;
  com.devmap.view.TicketViews views;
  com.devmap.view.TicketGuard guard;
  com.devmap.ticket.OutputService outputs;
  com.devmap.knowledge.KnowledgeService knowledge;
  final List<com.devmap.view.ViewChanged> shown = java.util.Collections.synchronizedList(new ArrayList<>());
  /** Not null = that machine holds the lock and this one only shows. */
  String lockedBy;
  final com.devmap.sync.SyncService otherMachine = new com.devmap.sync.SyncService(null, null, null, null, e -> { }) {
    @Override
    public boolean readOnly(String project) {
      return lockedBy != null;
    }

    @Override
    public boolean opened(String project) {
      return true;
    }

    @Override
    public Status status(String project) {
      return new Status(project, State.LOCKED, "may-b", null, null, true, true, false,
          new com.devmap.sync.DataRepo.Lock(lockedBy, "2026-12-01 08:00", "2026-12-01 09:00"), 0, 0, false, "2026-12-01 09:05", null,
          List.of(), List.of(), null);
    }
  };

  /** One queued script per session, in the order DevMap starts them. */
  static final class FakeAgent implements AgentProvider {
    final List<Call> calls = new ArrayList<>();
    final Deque<Function<Call, String>> scripts = new ArrayDeque<>();
    int failures;
    String failure = "API Error: 529 overloaded";
    boolean outOfTokens; // set by a script: this session ends on the usage limit

    @Override
    public Result run(Call call, java.util.function.Consumer<Event> sink) {
      calls.add(call);
      if (failures > 0) {
        failures--;
        return new Result(false, failure, Usage.ZERO);
      }
      String text = scripts.isEmpty() ? "ok" : scripts.poll().apply(call);
      if (outOfTokens) {
        outOfTokens = false;
        return new Result(false, "You've hit your 5-hour limit · resets 1:10pm (Asia/Ho_Chi_Minh)", Usage.ZERO);
      }
      return new Result(true, text, new Usage(100, 20, 300, 50, 0.01));
    }
  }

  @BeforeEach
  void setUp() throws Exception {
    repos = SampleRepos.create(tmp.resolve("repos"));
    home = tmp.resolve("home");
    for (String svc : SampleRepos.SERVICES) {
      git.run(repos.resolve(svc), "config", "user.name", "devmap-test");
      git.run(repos.resolve(svc), "config", "user.email", "devmap@example.invalid");
    }
    projects = new ProjectService(new WorkspaceRepository(home), new ProjectRepository(), new ServiceDetector(), git);
    projects.create("shop", tmp.resolve("data"), "#ff8800", List.of(
        new RepoInput(repos.resolve("order-service").toString(), "test"),
        new RepoInput(repos.resolve("payment-service").toString(), "main"),
        new RepoInput(repos.resolve("notification-service").toString(), "main")));
    // the clean gate and the simplify step have their own flow test (CleanFlowTest); here every session is one the script expects
    projects.update("shop", projects.get("shop").config().withCleanCode(com.devmap.config.CleanCodeConfig.OFF));
    masker = new SecretMasker();
    TaskRepository taskRepo = new TaskRepository();
    AuditLog audit = new AuditLog(masker);
    publish = e -> {
      if (e instanceof AuditLog.Event a) {
        audit.on(a);
      }
      if (agents != null && e instanceof TaskChanged tc) {
        agents.onTaskChanged(tc);
      }
      if (sync != null && e instanceof TaskChanged tc) {
        sync.onTaskChanged(tc);
      }
      if (knowledge != null && e instanceof TaskChanged tc) {
        knowledge.onTaskChanged(tc);
      }
      if (sync != null && e instanceof AgentService.SessionEnded se) {
        sync.onSessionEnded(se);
      }
      if (sync != null && e instanceof AgentService.QuotaReset qr) {
        sync.onQuotaReset(qr);
      }
      if (sync != null && e instanceof ProposalService.Created pc) {
        sync.onProposal(pc);
      }
      if (sync != null && e instanceof TaskService.Asked a) {
        sync.onAsked(a);
      }
      if (views != null && e instanceof TaskChanged tc) {
        views.onTaskChanged(tc);
      }
      if (views != null && e instanceof AgentService.AgentProgress ap) {
        views.onAgent(ap);
      }
      if (views != null && e instanceof AgentService.QueueChanged q) {
        views.onQueue(q);
      }
      if (e instanceof com.devmap.view.ViewChanged v) {
        shown.add(v);
      }
    };
    tasks = new TaskService(projects, taskRepo, masker, new RequestCleaner(), publish, git);
    rules = new RuleService(projects, new RuleRepository(), new QualityGate());
    Rules def = rules.projectDefault("shop");
    rules.saveDefault("shop", new Rules("maven", def.git(), new Rules.Quality(false, true, List.of("git status"), true, "java -version",
        false, "", 2), def.scope()));
    dev = new TicketGitService(tasks, taskRepo, git, rules, publish);
    SourceIndexer indexer = new SourceIndexer();
    graphs = new GraphService(projects, git, new GraphRepository(), indexer, masker, tasks, e -> { });
    proposals = new ProposalService(tasks, new ProposalRepository(), masker, projects, publish);
    tools = new AgentTools(tasks, dev, graphs, git, projects, rules, masker, new VerifyFacts(dev, graphs, git, indexer),
        proposals, PLUGINS, new JavaLsp(List.of(), home, 1));
    context = new ContextBuilder(tasks, graphs, new ConventionService(projects, new RuleRepository(), git, masker), rules,
        projects, new RequestCleaner(), masker, dev, PLUGINS);
    outputs = new com.devmap.ticket.OutputService(tasks, new com.devmap.ticket.OutputRepository(), masker);
    tools.outputs(outputs);
    context.outputs(outputs);
    agents = new AgentService(tasks, dev, graphs, git, projects, context, tools, fake, new ChatRepository(), masker, publish,
        new MockEnvironment(), home, Runnable::run);
    var store = new com.devmap.knowledge.KnowledgeRepository();
    knowledge = new com.devmap.knowledge.KnowledgeService(tasks, projects, dev, git, outputs,
        new com.devmap.knowledge.ScanService(projects, graphs, git, store, masker), store, masker, Runnable::run);
    tools.knowledge(knowledge);
    agents.knowledge(knowledge, outputs);
    mcp = new McpServer(agents, tools);
    eventRepo = new EventRepository();
    sync = new Orchestrator(tasks, proposals, agents, dev, projects, eventRepo, Runnable::run);
    guesser = new BugCaseGuesser(tasks, dev);
    room = new RoomService(tasks, agents, sync, proposals, new RoomRouter(), guesser, projects, dev);
    connect();
  }

  /** The summaries and the guard over the services as they are now; again after a test replaced one of them. */
  void connect() {
    views = new com.devmap.view.TicketViews(tasks, agents, sync, dev, proposals, projects, otherMachine, publish);
    views.outputs(outputs);
    guard = new com.devmap.view.TicketGuard(views, dev);
  }

  String tool(Call c, String name, Map<String, ?> args) {
    JsonNode req = JSON.valueToTree(Map.of("jsonrpc", "2.0", "id", 7, "method", "tools/call",
        "params", Map.of("name", name, "arguments", args)));
    JsonNode res = mcp.handle(c.sessionToken(), req).path("result");
    return (res.path("isError").asBoolean() ? "ERR " : "") + res.path("content").get(0).path("text").asText();
  }

  /** An approved ticket on order-service, checked out and in IMPLEMENT (plan.md v1, analysis.md v1), no agent session yet. */
  String implementing(String code) {
    String id = tasks.create("shop", "FEAT", code, "Hoàn tiền", "Hoàn tiền khi huỷ đơn ở order-service",
        false, AgentServiceTest.MANUAL).task().id();
    tasks.setRepos("shop", id, List.of("order-service"), Actor.PMO);
    tasks.transition("shop", id, "analysis", Actor.SA);
    tasks.writeDoc("shop", id, "analysis.md", ANALYSIS, Actor.SA);
    tasks.writeDoc("shop", id, "plan.md", PLAN, Actor.SA);
    tasks.transition("shop", id, "wait_approval", Actor.SA);
    tasks.transition("shop", id, "ready", Actor.PMO);
    dev.start("shop", id, Actor.DEV);
    assertThat(status(id)).isEqualTo(TaskStatus.IMPLEMENT);
    return id;
  }

  /** Dev's work so far: files written in the service repo, left uncommitted (only the PMO's push confirmation commits). */
  void devWrote(String id, Map<String, String> files, boolean ignored) throws Exception {
    for (var e : files.entrySet()) {
      Path f = repos.resolve("order-service").resolve(e.getKey());
      Files.createDirectories(f.getParent());
      Files.writeString(f, e.getValue());
    }
  }

  /** Puts a fresh ticket in a status directly in task.md (setup only: the table of CR-04 §7 does not allow such jumps). */
  void put(String id, String code) {
    try {
      Path f = tasks.folder("shop", id).resolve("task.md");
      Files.writeString(f, Files.readString(f).replaceFirst("(?m)^status: [a-z_]+","status: " + code));
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  TaskStatus status(String id) {
    return tasks.detail("shop", id).task().status();
  }

  Task.Flags flags(String id) {
    return tasks.detail("shop", id).task().flags();
  }

  List<ChatMessage.Card> cards(String id) {
    return agents.chat("shop", id).messages().stream().map(ChatMessage::card).filter(c -> c != null).toList();
  }

  List<Kind> done(String id) {
    return sync.list("shop", id).stream().filter(e -> e.status().equals("DONE")).map(SyncEvent::kind).toList();
  }

  String history(String id) throws Exception {
    return Files.readString(tasks.folder("shop", id).resolve("history.md"));
  }

  void config(RoomConfig r) {
    projects.update("shop", projects.get("shop").config().withRoom(r));
  }

  /** AC-31: the router is local; a vague message asks with two buttons and starts nothing. */
  @Test
  void vagueMessageAsksWithoutAnyLlmCall() {
    String id = implementing("R-31");
    RoomService.Sent sent = room.send("shop", id, "xem giúp cái này với", "", null);
    assertThat(sent.ask()).isEqualTo("intent"); // BR-40
    assertThat(sent.options()).containsExactly("question", "tweak", "scope");
    assertThat(fake.calls).isEmpty();
    assertThat(agents.chat("shop", id).messages()).isEmpty();

    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("· DEV ·", "Chạy lại test");
      return "Đã chạy test";
    });
    room.send("shop", id, "@Dev chạy lại test", "", null);
    List<ChatMessage> chat = agents.chat("shop", id).messages();
    assertThat(chat).extracting(ChatMessage::from).containsExactly("PMO", "DEV");
    assertThat(chat.get(0).text()).isEqualTo("@Dev chạy lại test"); // shown once, as typed
  }

  /** FR-100: the agent's question puts the ticket in "Cần bạn"; the PMO's answer in the room takes it out again. */
  @Test
  void pmoAnswerInTheRoomClosesTheQuestion() {
    String id = implementing("R-Q1");
    tasks.ask("shop", id, Actor.DEV, 1, List.of("Hoàn tiền có tính phí không?"));
    assertThat(tasks.detail("shop", id).questions()).hasSize(1);
    fake.scripts.add(c -> "Đã rõ");
    room.send("shop", id, "@Dev không tính phí", "", null);
    assertThat(tasks.questions("shop", id)).isEmpty();
    assertThat(tasks.allQuestions("shop", id)).singleElement().satisfies(q -> {
      assertThat(q.id()).isEqualTo("PQ-1");
      assertThat(q.answer()).contains("không tính phí");
    });
    assertThat(fake.calls).hasSize(1);
  }

  /** A question back from the PMO is no answer: the agent's question stays open. */
  @Test
  void aQuestionFromThePmoAnswersNothing() {
    String id = implementing("R-Q2");
    tasks.ask("shop", id, Actor.SA, null, List.of("Giới hạn số lần hoàn?"));
    fake.scripts.add(c -> "Vì chưa ghi trong yêu cầu");
    room.send("shop", id, "@Dev sao phải giới hạn?", "", null);
    assertThat(tasks.questions("shop", id)).hasSize(1);
  }

  /** D-106: skipping the gate also settles the gate question and the gate flags; other questions stay. */
  @Test
  void waivingTheGateSettlesItsQuestionsAndFlags() {
    String id = implementing("R-Q3");
    String gate = "Gate order-service: bấm \"Bỏ qua gate\" (lý do: 7 test lỗi có sẵn), hay làm ticket riêng?";
    tasks.ask("shop", id, Actor.DEV, null, List.of(gate, "Giới hạn số lần hoàn?"));
    tasks.block("shop", id, "env_unavailable", "Môi trường test không chạy được");

    dev.waiveGate("shop", id, "known_failures", "7 test lỗi có sẵn", Actor.PMO);
    proposals.gateWaived("shop", id, "7 test lỗi có sẵn");

    assertThat(status(id)).isEqualTo(TaskStatus.VERIFY);
    assertThat(flags(id).needsPmo()).isNull();
    assertThat(flags(id).envUnavailable()).isNull();
    assertThat(tasks.questions("shop", id)).singleElement().satisfies(q -> assertThat(q.text()).isEqualTo("Giới hạn số lần hoàn?"));
    assertThat(tasks.allQuestions("shop", id).get(0).answer()).contains("bỏ qua quality gate");
  }

  /** AC-33 + AC-35: Dev's technical finding → SA updates plan.md v2 by itself → Dev gets only the changed step. */
  @Test
  void devTechnicalFindingUpdatesPlanAndDevContinues() {
    String id = implementing("R-33");
    fake.scripts.add(c -> { // Dev, asked by the PMO
      assertThat(tool(c, "write_proposal", Map.of("type", "BUG_FOUND", "summary", "PaymentClient.refund nhận cả số âm",
          "proposal", "Chặn số âm trước khi gọi", "affects", "TECHNICAL_ONLY", "repo", "order-service",
          "file", "src/main/java/com/shop/order/client/PaymentClient.java", "refs", List.of("plan.md#Bước 2"))))
          .contains("Đã ghi đề xuất");
      return "Đã báo SA";
    });
    fake.scripts.add(c -> { // SA, started by the proposal
      assertThat(c.prompt()).contains("Phiên tự kích hoạt", "DEV_PROPOSAL", "PaymentClient.refund nhận cả số âm",
          "Bước 2: gọi PaymentClient.refund").doesNotContain("Bước 3").doesNotContain("Given đơn đã trả");
      String pid = proposals.list("shop", id).get(0).id();
      tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", PLAN.replace("- Bước 2: gọi PaymentClient.refund",
          "- Bước 2: gọi PaymentClient.refund, chặn số âm trước")));
      assertThat(tool(c, "resolve_proposal", Map.of("id", pid, "status", "APPLIED", "affects", "TECHNICAL_ONLY",
          "note", "Thêm bước chặn số âm"))).contains("APPLIED");
      return "Đã cập nhật plan";
    });
    fake.scripts.add(c -> { // Dev, started by the plan change: the diff only (AC-35)
      assertThat(c.prompt()).contains("DOC_CHANGED", "Diff plan.md v1 → v2", "+- Bước 2: gọi PaymentClient.refund, chặn số âm trước")
          .doesNotContain("ZZZ-UNRELATED-STEP").doesNotContain("Given đơn đã trả").doesNotContain("Lịch sử chat:");
      return "Đã chỉnh code";
    });
    agents.ask("shop", id, "dev", "Làm tiếp", false);

    assertThat(fake.calls).hasSize(3);
    assertThat(status(id)).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(flags(id).needsPmo()).isNull();
    assertThat(tasks.readDoc("shop", id, "plan.md").versions()).isEqualTo(2);
    assertThat(proposals.list("shop", id).get(0).status()).isEqualTo("APPLIED");
    assertThat(cards(id)).anySatisfy(c -> {
      assertThat(c.type()).isEqualTo("doc");
      assertThat(c.text()).contains("SA đã cập nhật plan.md (v2) theo đề xuất của Dev", "Dev tiếp tục");
      assertThat(c.from()).isEqualTo(1);
      assertThat(c.to()).isEqualTo(2);
    });
    assertThat(done(id)).containsExactly(Kind.DEV_PROPOSAL, Kind.DOC_CHANGED);
    assertThat(tasks.readDoc("shop", id, "summary.md").content()).contains("## Đồng bộ tự động", "DEV_PROPOSAL → SA", "DOC_CHANGED → DEV");
    AgentService.UsageView u = agents.usage("shop");
    assertThat(u.syncSessions()).isEqualTo(2);
    assertThat(u.sync().total()).isEqualTo(2 * 470);
  }

  /** AC-34: a change of an AC goes back to the PMO even when the agent called it technical; Dev's work is kept uncommitted. */
  @Test
  void acChangeFromDevProposalNeedsThePmoWhateverTheAgentSays() throws Exception {
    String id = implementing("R-34");
    devWrote(id, Map.of(CODE + "RefundNote.java", "package com.shop.order.service;\n\nclass RefundNote {\n}\n"), false);
    fake.scripts.add(c -> { // SA evaluates Dev's proposal and edits AC-1, calling it technical
      tool(c, "write_ticket_doc", Map.of("name", "analysis.md", "content", ANALYSIS.replace("hoàn đủ tiền", "hoàn đủ hoặc một phần")));
      tool(c, "resolve_proposal", Map.of("id", proposals.list("shop", id).get(0).id(), "status", "APPLIED", "affects", "TECHNICAL_ONLY",
          "note", "chỉ là chi tiết"));
      return "ok";
    });
    fake.scripts.add(c -> { // SA prepares the re-approval
      assertThat(c.prompt()).contains("REANALYZE", "Code đang làm (chưa commit)", "Ảnh hưởng tới code đang làm");
      assertThat(status(id)).isEqualTo(TaskStatus.ANALYSIS);
      tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", PLAN + "\n## Ảnh hưởng tới code đang làm\n"
          + "| file | quyết định | vì sao |\n| RefundNote.java | phải sửa | thêm hoàn một phần |\n"));
      assertThat(tool(c, "set_status", Map.of("to", "wait_approval"))).contains("wait_approval");
      return "ok";
    });
    proposals.create("shop", id, new ProposalService.Input("DEV", "BUG_FOUND", "AC-1 thiếu hoàn một phần", null, "Đổi AC-1",
        "TECHNICAL_ONLY", List.of("analysis.md#AC-1"), null));

    assertThat(status(id)).isEqualTo(TaskStatus.WAIT_APPROVAL);
    TaskService.Detail d = tasks.detail("shop", id);
    assertThat(d.reapproval()).isEqualTo(2); // "chốt lại · v2" (FR-87)
    assertThat(d.actions()).extracting(TaskService.Action::to).contains("implement").doesNotContain("ready");
    assertThat(flags(id).needsPmo()).contains("cần PMO chốt lại");
    assertThat(flags(id).midChange()).isTrue();
    Proposal p = proposals.list("shop", id).get(0);
    assertThat(p.status()).isEqualTo("NEEDS_PMO");
    assertThat(p.affects()).isEqualTo("AC");
    assertThat(p.agentAffects()).isEqualTo("TECHNICAL_ONLY");
    assertThat(cards(id)).anySatisfy(c -> assertThat(c.level()).isEqualTo("important"));
    assertThat(git.uncommitted(repos.resolve("order-service"))).containsExactly(CODE + "RefundNote.java"); // kept, not committed
    assertThat(history(id)).contains("case A2", "implement → analysis");

    // FR-86: approved again → straight back to IMPLEMENT, never the queue; Dev gets the change and the keep/fix/drop list
    assertThatThrownBy(() -> tasks.transition("shop", id, "ready", Actor.PMO)).hasMessageContaining("đã từng triển khai");
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("REAPPROVED", "Diff plan.md v1 → v2", "RefundNote.java | phải sửa");
      return "ok";
    });
    assertThat(sync.transition("shop", id, "implement").status()).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(flags(id).midChange()).isFalse();
    assertThat(flags(id).needsPmo()).isNull();
    assertThat(done(id)).endsWith(Kind.REAPPROVED);
  }

  /** AC-36 / AC-40: SA and Dev disagree → stopped after 2 rounds for the PMO; the status never moved, only the activity did. */
  @Test
  void loopStopsAfterTwoRoundsAndHourlyCapPauses() {
    String id = implementing("R-36");
    for (int round = 1; round <= 2; round++) {
      fake.scripts.add(c -> { // SA rejects
        Proposal last = proposals.list("shop", id).get(proposals.list("shop", id).size() - 1);
        tool(c, "resolve_proposal", Map.of("id", last.id(), "status", "REJECTED", "affects", "TECHNICAL_ONLY",
            "note", "Giữ plan: đã có retry"));
        return "Giữ nguyên";
      });
      fake.scripts.add(c -> { // Dev insists
        assertThat(c.prompt()).contains("PROPOSAL_RESOLVED", "Giữ plan: đã có retry");
        String origin = proposals.list("shop", id).get(0).id();
        tool(c, "write_proposal", Map.of("type", "SOLUTION_CHANGE", "summary", "Vẫn nên thêm circuit breaker", "proposal", "Thêm breaker",
            "affects", "TECHNICAL_ONLY", "reply_to", origin));
        return "Không đồng ý";
      });
    }
    proposals.create("shop", id, new ProposalService.Input("DEV", "SOLUTION_CHANGE", "Nên thêm circuit breaker", null, "Thêm breaker",
        "TECHNICAL_ONLY", List.of(), null));

    assertThat(fake.calls).hasSize(4);
    List<Proposal> all = proposals.list("shop", id);
    assertThat(all).hasSize(3);
    Proposal third = all.get(2);
    assertThat(third.round()).isEqualTo(3);
    assertThat(third.status()).isEqualTo("NEEDS_PMO");
    assertThat(third.views()).hasSize(2).anySatisfy(v -> assertThat(v).startsWith("SA: Giữ plan"));
    assertThat(flags(id).needsPmo()).contains("chưa thống nhất sau 2 vòng");
    assertThat(status(id)).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(sync.list("shop", id)).noneMatch(e -> e.status().equals("PENDING"));

    // hourly cap: 2 automatic sessions per hour, the third event waits and the ticket pauses for the PMO
    String other = tasks.create("shop", "MAINT", "R-36B", "trần", "x", false, AgentServiceTest.MANUAL).task().id();
    put(other, "implement");
    config(new RoomConfig(null, null, null, 2, null, null, null, null, null, null, null, null, null, null, null, null));
    int before = fake.calls.size();
    for (int i = 0; i < 3; i++) {
      sync.enqueue("shop", other, Kind.PMO_CODE_CHANGE, Map.of("text", "commit " + i), null, 0);
    }
    assertThat(fake.calls).hasSize(before + 2);
    assertThat(flags(other).syncPaused()).isTrue();
    assertThat(flags(other).needsPmo()).startsWith("Vượt trần 2");
    assertThat(sync.list("shop", other)).extracting(SyncEvent::status).containsExactly("DONE", "DONE", "PENDING");
  }

  /** AC-37 / FR-82 / FR-83: one ticket's events run one by one and survive a restart; pausing records them for later. */
  @Test
  void eventsRunInOrderAndSurviveARestart() {
    String id = implementing("R-37");
    sync.pause("shop", id, true);
    sync.enqueue("shop", id, Kind.PMO_CODE_CHANGE, Map.of("text", "commit A"), null, 0);
    SyncEvent second = sync.enqueue("shop", id, Kind.PMO_CODE_CHANGE, Map.of("text", "commit B"), null, 0);
    assertThat(fake.calls).isEmpty(); // paused: recorded only
    // DevMap stopped while the second event was running
    eventRepo.update(tasks.folder("shop", id), second.id(), e -> new SyncEvent(e.id(), e.kind(), "RUNNING", e.created(), e.created(),
        null, e.payload(), e.origin(), e.round(), null));

    Orchestrator restarted = new Orchestrator(tasks, proposals, agents, dev, projects, new EventRepository(), Runnable::run);
    sync = restarted;
    assertThat(restarted.recover("shop")).isEqualTo(1);
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("commit A");
      tool(c, "write_ticket_doc", Map.of("name", "summary.md", "content", "# Tóm tắt\n\nA đã ghi nhận\n"));
      return "A";
    });
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("commit B", "A đã ghi nhận"); // B starts after A, from A's documents
      return "B";
    });
    restarted.pause("shop", id, false);
    assertThat(fake.calls).hasSize(2);
    assertThat(restarted.list("shop", id)).extracting(SyncEvent::status).containsExactly("DONE", "DONE");
  }

  /** AC-38 / FR-80: undo puts the document back and Dev is told. */
  @Test
  void undoRestoresThePreviousVersionAndTellsDev() {
    String id = implementing("R-38");
    fake.scripts.add(c -> { // SA classifies the PMO's technical clarification
      tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", PLAN.replace("- Bước 5: log request id",
          "- Bước 5: log request id, dùng lại MoneyFormatter")));
      tool(c, "resolve_proposal", Map.of("id", proposals.list("shop", id).get(0).id(), "status", "APPLIED", "affects",
          "TECHNICAL_ONLY", "note", "A1"));
      return "ok";
    });
    fake.scripts.add(c -> "Dev đã đọc v2");
    room.send("shop", id, "dùng lại hàm format tiền có sẵn", "", null);
    assertThat(tasks.readDoc("shop", id, "plan.md").versions()).isEqualTo(2);

    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("UNDONE", "-- Bước 5: log request id, dùng lại MoneyFormatter");
      return "Dev bỏ phần MoneyFormatter";
    });
    sync.undo("shop", id, "plan.md", 1, 2);
    assertThat(tasks.readDoc("shop", id, "plan.md").content()).isEqualTo(DocFormat.normalize("plan.md", PLAN));
    assertThat(tasks.readDoc("shop", id, "plan.md").versions()).isEqualTo(3);
    assertThat(cards(id)).anySatisfy(c -> {
      assertThat(c.type()).isEqualTo("doc");
      assertThat(c.undone()).isTrue();
    });
    assertThat(done(id)).endsWith(Kind.UNDONE);
  }

  /** AC-42 / FR-90: a technical clarification while implementing keeps IMPLEMENT and reaches Dev as the plan's new lines only. */
  @Test
  void caseA1KeepsImplementing() throws Exception {
    String id = implementing("R-42");
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("PMO_CHANGE", "dùng lại hàm format tiền có sẵn");
      tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", PLAN.replace("- Bước 3: lưu trạng thái REFUNDED",
          "- Bước 3: lưu trạng thái REFUNDED, format tiền bằng MoneyFormatter có sẵn")));
      tool(c, "resolve_proposal", Map.of("id", proposals.list("shop", id).get(0).id(), "status", "APPLIED", "affects",
          "TECHNICAL_ONLY", "note", "A1"));
      return "ok";
    });
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("+- Bước 3: lưu trạng thái REFUNDED, format tiền bằng MoneyFormatter có sẵn")
          .doesNotContain("ZZZ-UNRELATED-STEP").doesNotContain("Given đơn chưa trả");
      return "ok";
    });
    room.send("shop", id, "dùng lại hàm format tiền có sẵn", "", null);
    assertThat(status(id)).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(cards(id)).anySatisfy(c -> assertThat(c.text()).contains("SA đã bổ sung plan.md (v2) theo yêu cầu của PMO, Dev tiếp tục"));
    assertThat(proposals.list("shop", id).get(0).author()).isEqualTo("PMO");
    assertThat(history(id)).contains("nguồn PMO · case A1 · plan.md v1 → v2");
  }

  /** AC-43 / FR-91 / FR-94: business change after Dev touched 3 files → code kept uncommitted, re-approval, back to IMPLEMENT. */
  @Test
  void caseA2StopsDevCommitsWipAndReapproves() throws Exception {
    String id = implementing("R-43");
    devWrote(id, Map.of(CODE + "RefundService.java", "package com.shop.order.service;\n\nclass RefundService {\n}\n",
        CODE + "RefundPolicy.java", "package com.shop.order.service;\n\nclass RefundPolicy {\n}\n",
        CODE + "RefundLog.java", "package com.shop.order.service;\n\nclass RefundLog {\n}\n"), false);
    fake.scripts.add(c -> { // SA: this changes AC-1
      tool(c, "write_ticket_doc", Map.of("name", "analysis.md", "content", ANALYSIS.replace("hoàn đủ tiền", "hoàn tối đa 50%")));
      tool(c, "resolve_proposal", Map.of("id", proposals.list("shop", id).get(0).id(), "status", "APPLIED", "affects", "AC",
          "note", "A2"));
      return "ok";
    });
    fake.scripts.add(c -> { // SA: keep / fix / drop
      assertThat(c.prompt()).contains("Code đang làm (chưa commit)", "hoàn tối đa 50%");
      tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", PLAN + "\n## Ảnh hưởng tới code đang làm\n"
          + "| RefundService.java | phải sửa | trần 50% |\n| RefundPolicy.java | giữ nguyên | |\n"
          + "| RefundLog.java | phải bỏ | không cần |\n"));
      tool(c, "set_status", Map.of("to", "wait_approval"));
      return "ok";
    });
    int mark = history(id).length();
    room.send("shop", id, "hoàn tiền tối đa 50%", "", null);

    assertThat(status(id)).isEqualTo(TaskStatus.WAIT_APPROVAL);
    assertThat(tasks.detail("shop", id).reapproval()).isEqualTo(2);
    Path repo = repos.resolve("order-service");
    assertThat(git.run(repo, "log", "-1", "--format=%s").output()).doesNotContain("WIP");
    assertThat(git.uncommitted(repo)).containsExactlyInAnyOrder(CODE + "RefundService.java", CODE + "RefundPolicy.java",
        CODE + "RefundLog.java");
    assertThat(tasks.readDoc("shop", id, "changes.md").content()).contains("Chưa commit", "RefundLog.java");
    assertThat(dev.view("shop", id).repos().get(0).pushedHead()).isNull(); // never pushed
    String plan = tasks.readDoc("shop", id, "plan.md").content();
    assertThat(plan).contains("RefundService.java | phải sửa", "RefundPolicy.java | giữ nguyên", "RefundLog.java | phải bỏ");
    assertThat(history(id).substring(mark)).contains("implement → analysis", "analysis → wait_approval").doesNotContain("→ ready");

    String head = git.head(repo);
    fake.scripts.add(c -> {
      assertThat(git.head(repo)).isEqualTo(head); // Dev starts from the code it left, still uncommitted
      assertThat(git.uncommitted(repo)).hasSize(3);
      assertThat(c.prompt()).contains("REAPPROVED", "RefundLog.java | phải bỏ");
      return "ok";
    });
    sync.transition("shop", id, "implement");
    assertThat(status(id)).isEqualTo(TaskStatus.IMPLEMENT);
  }

  /** AC-44 / FR-92 B1: a bug in the code just written stays in IMPLEMENT, BUG_FOUND by the PMO, a new test case, Dev fixes. */
  @Test
  void caseB1BugInTheWorkInProgress() throws Exception {
    String id = implementing("R-44");
    devWrote(id, Map.of(CODE + "RefundCalculator.java", "package com.shop.order.service;\n\nclass RefundCalculator {\n"
        + "  long calculateRefund(long paid) {\n    return paid * 2;\n  }\n}\n"), true);
    fake.scripts.add(c -> { // Dev first: the cause names its own code
      assertThat(c.prompt()).contains("PMO_BUG_DEV", "calculateRefund");
      return "Đã sửa calculateRefund";
    });
    fake.scripts.add(c -> { // SA adds the missed case to the AC as a test case
      assertThat(c.prompt()).contains("PMO_BUG");
      tool(c, "write_ticket_doc", Map.of("name", "analysis.md", "content", ANALYSIS + "| TC-2 | AC-1 | đơn 100k → hoàn đúng 100k, "
          + "không nhân đôi | lỗi |\n"));
      tool(c, "resolve_proposal", Map.of("id", proposals.list("shop", id).get(0).id(), "status", "APPLIED", "affects",
          "TECHNICAL_ONLY", "note", "case sót của AC-1"));
      return "ok";
    });
    fake.scripts.add(c -> { // Dev gets the new test case
      assertThat(c.prompt()).contains("DOC_CHANGED", "TC-2");
      return "Đã thêm test TC-2";
    });
    RoomService.Sent sent = room.send("shop", id, "số tiền hoàn ở calculateRefund bị sai", "", null);

    assertThat(sent.guess()).isEqualTo("B1");
    assertThat(status(id)).isEqualTo(TaskStatus.IMPLEMENT);
    Proposal p = proposals.list("shop", id).get(0);
    assertThat(p.type()).isEqualTo("BUG_FOUND");
    assertThat(p.author()).isEqualTo("PMO");
    assertThat(tasks.readDoc("shop", id, "analysis.md").content()).contains("TC-2");
    assertThat(done(id)).containsExactly(Kind.PMO_BUG_DEV, Kind.PMO_BUG, Kind.DOC_CHANGED);
  }

  /** AC-45 / FR-92 B2: fix an old bug in this task = wider scope → like A2, plan gets the fix. */
  @Test
  void caseB2FixOldBugHereGoesLikeA2() throws Exception {
    String id = implementing("R-45");
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("REANALYZE", "B2", "OrderReportController");
      tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", PLAN + "- Bước 10: sửa bug OrderReportController gọi thẳng "
          + "repository\n"));
      tool(c, "set_status", Map.of("to", "wait_approval"));
      return "ok";
    });
    RoomService.Sent sent = room.send("shop", id, "bug ở OrderReportController cũ, sửa luôn trong task này", "", null);
    assertThat(sent.guess()).isEqualTo("B2");
    assertThat(status(id)).isEqualTo(TaskStatus.WAIT_APPROVAL);
    assertThat(tasks.readDoc("shop", id, "plan.md").content()).contains("Bước 10: sửa bug OrderReportController");
    assertThat(history(id)).contains("case B2");
    assertThat(proposals.list("shop", id).get(0).type()).isEqualTo("SCOPE_CHANGE");
  }

  /** AC-46 / FR-92 B3: the bug is a Done ticket's, same file → that ticket reopens, both flagged, the PMO picks the order. */
  @Test
  void caseB3ReopensTheOtherTicketAndFlagsOverlap() throws Exception {
    String old = tasks.create("shop", "FEAT", "R-46A", "Thông báo đơn", "x", false, AgentServiceTest.MANUAL).task().id();
    put(old, "done");
    tasks.writeDoc("shop", old, "changes.md", "# Thay đổi – R-46A\n\n## order-service\n\n- Commit:\n  - abc123 notify\n- File sửa:\n"
        + "  - src/main/java/com/shop/order/service/OrderService.java\n", Actor.DEVMAP);
    String id = implementing("R-46");
    devWrote(id, Map.of(CODE + "OrderService.java", Files.readString(repos.resolve("order-service").resolve(CODE + "OrderService.java"))
        + "// refund hook\n"), true);

    RoomService.Sent unsure = room.send("shop", id, "OrderService.java gửi thông báo sai", "", null);
    assertThat(unsure.ask()).isEqualTo("case"); // matches both tickets: DevMap asks
    assertThat(unsure.options()).containsExactly("B1", "B2", "B3", "B4");
    assertThat(fake.calls).isEmpty();

    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("BUG_AFTER_DEPLOY", "OrderService.java gửi thông báo sai");
      return "SA đang tìm";
    });
    room.send("shop", id, "OrderService.java gửi thông báo sai", "", "B3");
    assertThat(status(old)).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(tasks.detail("shop", old).task().reopened()).isEqualTo(1);
    assertThat(status(id)).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(flags(id).fileOverlap()).containsExactly(old);
    assertThat(flags(old).fileOverlap()).containsExactly(id);
    assertThat(cards(id)).anySatisfy(c -> assertThat(c.options()).containsExactly("priority:" + id, "priority:" + old));

    room.priority("shop", id, old); // CR-04: the ticket put second waits for the first and an implementing one is paused safely
    assertThat(status(id)).isEqualTo(TaskStatus.PAUSED);
    assertThat(flags(id).dependsOn()).containsExactly(old);
    assertThat(flags(id).fileOverlap()).isEmpty();
    assertThat(flags(old).fileOverlap()).isEmpty();
    assertThat(flags(old).syncPaused()).isFalse();
  }

  /** AC-47 / FR-92 B4: no ticket matches → a new BUG ticket; the current one does not change. */
  @Test
  void caseB4CreatesANewBugTicket() {
    String id = implementing("R-47");
    fake.scripts.add(c -> "SA phân tích BUG mới");
    RoomService.Sent sent = room.send("shop", id, "Email gửi trùng ở NotificationSender", "", null);
    assertThat(sent.guess()).isEqualTo("B4");
    List<Task> bugs = tasks.list("shop").stream().filter(t -> t.type().equals("BUG")).toList();
    assertThat(bugs).hasSize(1);
    assertThat(bugs.get(0).status()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(status(id)).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(proposals.list("shop", id)).isEmpty();
  }

  /** AC-48 / FR-93: four sample reports guessed locally (or asked), no LLM call. */
  @Test
  void bugCasesAreGuessedLocally() throws Exception {
    String old = tasks.create("shop", "FEAT", "R-48A", "Báo cáo", "x", false, AgentServiceTest.MANUAL).task().id();
    put(old, "done");
    tasks.writeDoc("shop", old, "changes.md", "- File sửa:\n  - src/main/java/com/shop/order/web/OrderReportController.java\n",
        Actor.DEVMAP);
    String id = implementing("R-48");
    devWrote(id, Map.of(CODE + "RefundCalculator.java", "package com.shop.order.service;\n\nclass RefundCalculator {\n"
        + "  long calculateRefund(long paid) {\n    return paid;\n  }\n}\n"), true);

    assertThat(guesser.guess("shop", id, "calculateRefund trả sai số tiền").kase()).isEqualTo("B1");
    assertThat(guesser.guess("shop", id, "lỗi cũ ở OrderController, sửa luôn trong task này").kase()).isEqualTo("B2");
    BugCaseGuesser.Guess b3 = guesser.guess("shop", id, "OrderReportController.java tính tổng sai");
    assertThat(b3.kase()).isEqualTo("B3");
    assertThat(b3.other()).isEqualTo(old);
    assertThat(b3.sure()).isTrue();
    assertThat(guesser.guess("shop", id, "NotificationSender gửi email trùng").kase()).isEqualTo("B4");
    assertThat(guesser.guess("shop", id, "màn hình bị lỗi").sure()).isFalse(); // nothing to match: ask
    assertThat(fake.calls).isEmpty();
  }

  /** AC-50 / FR-96: skip re-approval for the PMO's own change; a new repo still needs the PMO. */
  @Test
  void skipReapprovalUnlessANewRepoIsAdded() throws Exception {
    config(RoomConfig.DEFAULT.withSkipReapproval(true));
    String id = implementing("R-50");
    fake.scripts.add(c -> {
      tool(c, "write_ticket_doc", Map.of("name", "analysis.md", "content", ANALYSIS.replace("hoàn đủ tiền", "hoàn tối đa 50%")));
      tool(c, "resolve_proposal", Map.of("id", proposals.list("shop", id).get(0).id(), "status", "APPLIED", "affects", "AC", "note", "A2"));
      return "ok";
    });
    fake.scripts.add(c -> {
      assertThat(status(id)).isEqualTo(TaskStatus.IMPLEMENT);
      tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", PLAN + "\n## Ảnh hưởng tới code đang làm\n| RefundService | phải "
          + "sửa | 50% |\n"));
      return "ok";
    });
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("REAPPROVED", "RefundService | phải sửa");
      return "ok";
    });
    int mark = history(id).length();
    room.send("shop", id, "hoàn tiền tối đa 50%", "", null);
    assertThat(status(id)).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(history(id).substring(mark)).doesNotContain("→ wait_approval").doesNotContain("→ analysis");
    assertThat(cards(id)).anySatisfy(c -> {
      assertThat(c.text()).contains("Đã áp dụng thay đổi của PMO, không chốt lại");
      assertThat(c.type()).isEqualTo("doc"); // with diff and undo
    });
    assertThat(flags(id).midChange()).isFalse();

    fake.scripts.add(c -> { // second change adds payment-service: re-approval is required again
      tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", tasks.readDoc("shop", id, "plan.md").content()
          + "- Bước 11: payment-service thêm API hoàn một phần\n"));
      tool(c, "resolve_proposal", Map.of("id", proposals.list("shop", id).get(1).id(), "status", "APPLIED", "affects", "TECHNICAL_ONLY",
          "note", "cần payment-service"));
      return "ok";
    });
    fake.scripts.add(c -> {
      tool(c, "set_status", Map.of("to", "wait_approval"));
      return "ok";
    });
    room.send("shop", id, "thêm hoàn tiền một phần qua cổng thanh toán", "", null);
    assertThat(status(id)).isEqualTo(TaskStatus.WAIT_APPROVAL);
    assertThat(history(id)).contains("plan.md thêm repo/service [payment-service]");
  }

  /** FR-77: PMO edits code by hand → SA records it once; PMO reports a bug after deploy → SA fixes the requirement before Dev. */
  @Test
  void pmoHandEditsAndBugsAfterDeployReachSa() throws Exception {
    String id = implementing("R-77");
    fake.scripts.add(c -> "Dev xong một phần");
    agents.ask("shop", id, "dev", "Làm tiếp", false); // records the worktree heads of the last Dev session
    Path repo = repos.resolve("order-service");
    Files.writeString(repo.resolve("PMO.md"), "pmo edit\n");
    git.run(repo, "add", "PMO.md");
    git.run(repo, "commit", "-m", "PMO tweak");
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("PMO_CODE_CHANGE", "PMO tweak");
      return "Đã ghi nhận";
    });
    assertThat(sync.scanPmoChanges()).isEqualTo(1);
    assertThat(sync.scanPmoChanges()).isZero(); // once per head
    assertThat(done(id)).containsExactly(Kind.PMO_CODE_CHANGE);

    String other = tasks.create("shop", "FEAT", "R-77B", "Hoàn tiền cũ", "x", false, AgentServiceTest.MANUAL).task().id();
    put(other, "done");
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("BUG_AFTER_DEPLOY", "REOPEN_BUG", "Hoàn tiền lần 2 bị trùng");
      tool(c, "write_ticket_doc", Map.of("name", "brief.md", "content", brief("Hoàn tiền",
          "Huỷ đơn đã trả | Hoàn đủ tiền | Khách mất tiền", "BUG-01: hoàn lần 2 | Từ chối | Hoàn tiền đôi")));
      tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", "- sửa idempotency\n"));
      tool(c, "set_status", Map.of("to", "wait_approval"));
      return "ok";
    });
    assertThatThrownBy(() -> sync.reportAfterDeploy("shop", other, "bug", " ")).hasMessageContaining("Chưa mô tả");
    sync.reportAfterDeploy("shop", other, "bug", "Hoàn tiền lần 2 bị trùng");
    assertThat(status(other)).isEqualTo(TaskStatus.WAIT_APPROVAL);
    assertThat(tasks.detail("shop", other).task().reopened()).isEqualTo(1);
  }

  /** A second agent runner with real threads (2 slots) over the same project, for the tests that need sessions side by side. */
  AgentService threaded(AgentProvider provider) {
    java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
    return new AgentService(tasks, dev, graphs, git, projects, context, tools, provider, new ChatRepository(), masker, e -> { },
        new MockEnvironment(), home, pool);
  }

  /** AC-39 / FR-74: "@SA rà nghiệp vụ, @Dev dò log" opens two sessions that run at the same time; both answers land in the room. */
  @Test
  void twoJobsInOneMessageRunInParallel() throws Exception {
    String id = tasks.create("shop", "FEAT", "R-39", "Hoàn tiền", "x", false, AgentServiceTest.MANUAL).task().id();
    tasks.transition("shop", id, "analysis", Actor.SA);
    java.util.concurrent.CountDownLatch both = new java.util.concurrent.CountDownLatch(2);
    java.util.concurrent.atomic.AtomicInteger together = new java.util.concurrent.atomic.AtomicInteger();
    AgentService parallel = threaded((call, sink) -> {
      both.countDown();
      try {
        if (both.await(10, java.util.concurrent.TimeUnit.SECONDS)) {
          together.incrementAndGet(); // this session saw the other one running
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return new Result(true, call.prompt().contains("· SA ·") ? "SA: nghiệp vụ ổn" : "Dev: log sạch", Usage.ZERO);
    });
    RoomService.Sent sent = new RoomService(tasks, parallel, sync, proposals, new RoomRouter(), guesser, projects, dev)
        .send("shop", id, "@SA rà nghiệp vụ, @Dev dò log", "", null);
    assertThat(sent.started()).extracting(ChatMessage::from).containsExactly("SA", "DEV");
    long end = System.currentTimeMillis() + 20_000;
    while (parallel.busy("shop", id) && System.currentTimeMillis() < end) {
      Thread.sleep(50);
    }
    assertThat(together.get()).isEqualTo(2);
    List<ChatMessage> chat = parallel.chat("shop", id).messages();
    assertThat(chat).extracting(ChatMessage::from).containsExactly("PMO", "SA", "DEV");
    assertThat(chat).extracting(ChatMessage::text).contains("SA: nghiệp vụ ổn", "Dev: log sạch");
  }

  /** AC-49 / FR-94: a Dev session that ignores the stop is cancelled after the timeout; what it wrote stays uncommitted. */
  @Test
  void devThatDoesNotStopIsCancelledAndItsWorkCommitted() throws Exception {
    String id = implementing("R-49");
    java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
    java.util.concurrent.CountDownLatch cancelled = new java.util.concurrent.CountDownLatch(1);
    AgentService stuck = threaded(new AgentProvider() {
      @Override
      public Result run(Call call, java.util.function.Consumer<Event> sink) {
        try {
          Files.writeString(repos.resolve("order-service").resolve(CODE + "Half.java"),
              "package com.shop.order.service;\n\nclass Half {\n}\n");
        } catch (java.io.IOException e) {
          throw new java.io.UncheckedIOException(e);
        }
        started.countDown();
        try {
          cancelled.await(30, java.util.concurrent.TimeUnit.SECONDS); // never answers on its own
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        return new Result(false, "bị huỷ", Usage.ZERO);
      }

      @Override
      public void cancel(String token) {
        cancelled.countDown();
      }
    });
    stuck.answer("shop", id, "dev", "Làm tiếp", false, true);
    assertThat(started.await(20, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    long t0 = System.currentTimeMillis();
    assertThat(stuck.stopDev("shop", id, "PMO đổi logic", 1)).isTrue();
    assertThat(System.currentTimeMillis() - t0).isGreaterThanOrEqualTo(1000);
    assertThat(cancelled.getCount()).isZero();
    assertThat(stuck.busy("shop", id, "DEV")).isFalse();
    String before = git.head(repos.resolve("order-service"));
    List<String> wip = dev.wip("shop", id, Actor.DEVMAP);
    assertThat(wip).containsExactly("order-service: 1 file");
    Path repo = repos.resolve("order-service");
    assertThat(git.head(repo)).isEqualTo(before); // nothing committed: code is committed once, when the PMO confirms
    assertThat(git.uncommitted(repo)).containsExactly(CODE + "Half.java");
    assertThat(dev.view("shop", id).repos().get(0).pushedHead()).isNull();
    assertThat(history(id)).contains("Dev không dừng trong 1 giây: huỷ phiên", "giữ nguyên 1 file chưa commit");
  }

  // ---------------------------------------------------------------- CR-04 group H (AC-62 → AC-65)

  /** A commit on the base branch "test" of order-service while the ticket branch stays checked out (someone else merged). */
  void baseMoved(String file) throws Exception {
    Path repo = repos.resolve("order-service");
    Path side = tmp.resolve("base-" + file);
    git.run(repo, "worktree", "add", side.toString(), "test");
    Files.writeString(side.resolve(file), "base\n");
    git.run(side, "add", file);
    git.run(side, "commit", "-m", "base moved " + file);
    git.run(repo, "worktree", "remove", side.toString());
  }

  /** AC-62 / BR-11: pause while implementing leaves the code uncommitted as it is; resume pulls the base branch under it. */
  @Test
  void pauseWhileImplementingKeepsCodeAndResumePullsBase() throws Exception {
    String id = implementing("R-62");
    devWrote(id, Map.of(CODE + "Half.java", "package com.shop.order.service;\n\nclass Half {\n}\n"), false);
    Task p = agents.pause("shop", id);
    assertThat(p.status()).isEqualTo(TaskStatus.PAUSED);
    assertThat(p.previousStatus()).isEqualTo(TaskStatus.IMPLEMENT);
    Path repo = repos.resolve("order-service");
    String branch = tasks.detail("shop", id).task().branch();
    assertThat(git.uncommitted(repo)).containsExactly(CODE + "Half.java");
    assertThat(git.run(repo, "log", "-1", "--format=%s", branch).output()).doesNotContain("WIP");
    assertThat(dev.view("shop", id).repos().get(0).pushedHead()).isNull();
    String head = git.head(repo);

    baseMoved("BASE62.md");
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("PMO cho tiếp tục sau khi tạm dừng", "Pull nhánh nền");
      String log = git.run(repo, "log", "--format=%s").output();
      assertThat(log).contains("base moved BASE62.md").doesNotContain("WIP"); // the new base came in under the open work
      assertThat(git.run(repo, "merge-base", "--is-ancestor", head, "HEAD").code()).isZero();
      assertThat(Files.exists(repo.resolve(CODE + "Half.java"))).isTrue();
      return "Đã làm tiếp";
    });
    Task r = agents.resume("shop", id);
    assertThat(r.status()).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(fake.calls).hasSize(1);
    assertThat(history(id)).contains("implement → paused", "paused → implement", "pull nhánh nền");
  }

  /** AC-63: cancel then restore keeps documents, branch and WIP; the ticket comes back in ANALYSIS and SA picks it up. */
  @Test
  void cancelThenRestoreKeepsEverything() throws Exception {
    String id = implementing("R-63");
    devWrote(id, Map.of(CODE + "Draft.java", "package com.shop.order.service;\n\nclass Draft {\n}\n"), false);
    Task c = agents.cancel("shop", id, null);
    assertThat(c.status()).isEqualTo(TaskStatus.CANCELLED);
    Path repo = repos.resolve("order-service");
    String branch = tasks.detail("shop", id).task().branch();
    assertThat(git.run(repo, "log", "-1", "--format=%s", branch).output()).doesNotContain("WIP");
    assertThat(git.uncommitted(repo)).containsExactly(CODE + "Draft.java");
    assertThat(tasks.readDoc("shop", id, "plan.md").content()).isEqualTo(DocFormat.normalize("plan.md", PLAN));

    fake.scripts.add(call -> {
      assertThat(call.prompt()).contains("PMO cho tiếp tục ticket");
      return "Đã đọc lại tài liệu";
    });
    assertThat(agents.restore("shop", id).status()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(fake.calls).hasSize(1);
    assertThat(git.uncommitted(repo)).containsExactly(CODE + "Draft.java");
    assertThat(tasks.readDoc("shop", id, "analysis.md").content()).isEqualTo(DocFormat.normalize("analysis.md", ANALYSIS));
  }

  /** AC-64: a LIGHT ticket raised to STANDARD while implementing: Dev stops safely (code kept), the ticket waits for approval. */
  @Test
  void raisingLightWhileImplementingStopsDevAndAsksApproval() throws Exception {
    String id = tasks.create("shop", "MAINT", "R-64", "Đổi nhãn", "Đổi nhãn nút hoàn tiền ở order-service",
        false, AgentServiceTest.MANUAL).task().id();
    tasks.setRepos("shop", id, List.of("order-service"), Actor.PMO);
    tasks.transition("shop", id, "analysis", Actor.SA);
    tasks.writeDoc("shop", id, "analysis.md", ANALYSIS, Actor.SA);
    tasks.writeDoc("shop", id, "plan.md", PLAN, Actor.SA);
    tasks.setRisk("shop", id, "LIGHT", "chỉ đổi nhãn", Actor.SA);
    assertThat(tasks.transition("shop", id, "wait_approval", Actor.SA).status()).isEqualTo(TaskStatus.READY);
    dev.start("shop", id, Actor.DEV);
    devWrote(id, Map.of(CODE + "Label.java", "package com.shop.order.service;\n\nclass Label {\n}\n"), false);

    Task t = agents.setRisk("shop", id, "STANDARD");
    assertThat(t.status()).isEqualTo(TaskStatus.WAIT_APPROVAL);
    assertThat(t.riskLevel()).isEqualTo(com.devmap.ticket.RiskLevel.STANDARD);
    Path repo = repos.resolve("order-service");
    assertThat(git.uncommitted(repo)).containsExactly(CODE + "Label.java");
    assertThat(history(id)).contains("implement → wait_approval · nhóm H: nâng mức từ Nhẹ");

    sync.transition("shop", id, "implement"); // approved: straight back to IMPLEMENT, Dev gets the plan diff (REAPPROVED)
    assertThat(status(id)).isEqualTo(TaskStatus.IMPLEMENT);
  }

  /** AC-65: the PMO commits code while the ticket waits for result approval → back to VERIFY, gate again, SA verifies again. */
  @Test
  void pmoEditWhileWaitingForApprovalVerifiesAgain() throws Exception {
    String id = implementing("R-65");
    devWrote(id, Map.of(CODE + "Refund.java", "package com.shop.order.service;\n\nclass Refund {\n}\n"), true);
    fake.scripts.add(c -> "Dev xong");
    agents.ask("shop", id, "dev", "Làm tiếp", false); // records the worktree heads of the last Dev session
    dev.gate("shop", id, Actor.DEV);
    tasks.transition("shop", id, "verify", Actor.DEV);
    tasks.transition("shop", id, "wait_confirm", Actor.SA);

    Path repo = repos.resolve("order-service");
    Files.writeString(repo.resolve("PMO.md"), "pmo edit\n");
    git.run(repo, "add", "PMO.md");
    git.run(repo, "commit", "-m", "PMO tweak while waiting");
    fake.scripts.add(c -> { // SA verification of the new code
      assertThat(agents.chat("shop", id).messages().get(agents.chat("shop", id).messages().size() - 1).mode()).isEqualTo("verify");
      return "Đang kiểm chứng lại";
    });
    assertThat(sync.scanPmoChanges()).isEqualTo(1);
    assertThat(status(id)).isEqualTo(TaskStatus.VERIFY);
    assertThat(history(id)).contains("wait_confirm → verify", "Chạy quality gate: đạt");
    assertThat(dev.view("shop", id).repos().get(0).gatePassed()).isTrue(); // push would send the PMO's commit
    assertThat(cards(id)).anySatisfy(c -> assertThat(c.text()).contains("SA kiểm chứng lại trước khi duyệt"));
  }

  /** AC-65: the commit DevMap makes itself at "Đồng ý push" is Dev's code; the PMO's still counts. */
  @Test
  void commitsDevMapMakesAreNotPmoEdits() throws Exception {
    String id = implementing("R-65C");
    fake.scripts.add(c -> "Dev xong");
    agents.ask("shop", id, "dev", "Làm tiếp", false); // heads recorded before the commit
    devWrote(id, Map.of(CODE + "Refund.java", "package com.shop.order.service;\n\nclass Refund {\n}\n"), true);
    dev.gate("shop", id, Actor.DEV);
    tasks.transition("shop", id, "verify", Actor.DEV);
    tasks.transition("shop", id, "wait_confirm", Actor.SA);
    assertThatThrownBy(() -> sync.confirmPush("shop", id)).hasMessageContaining("Chưa push được 1 repo"); // committed, no origin to push to
    assertThat(dev.view("shop", id).repos().get(0).commits()).hasSize(1);
    assertThat(sync.scanPmoChanges()).isZero();
    assertThat(status(id)).isEqualTo(TaskStatus.WAIT_CONFIRM);
    assertThat(cards(id)).noneSatisfy(c -> assertThat(c.text()).contains("PMO tự sửa code"));

    Path repo = repos.resolve("order-service");
    Files.writeString(repo.resolve("PMO.md"), "pmo edit\n");
    git.run(repo, "add", "PMO.md");
    git.run(repo, "commit", "-m", "PMO tweak");
    AgentService.PmoChange change = agents.pmoCodeChange("shop", id);
    assertThat(change.text()).contains("PMO tweak", "PMO.md").doesNotContain("Refund.java");
  }

  // ---------------------------------------------------------------- CR-04 step 2: blocking flags, group G (AC-56 → AC-61)

  /** The unit-test step of the quality gate runs this shell command (cmd /c on Windows, sh -c elsewhere). */
  void unitTest(String command) {
    RuleService rules = new RuleService(projects, new RuleRepository(), new QualityGate());
    Rules def = rules.projectDefault("shop");
    rules.saveDefault("shop", new Rules("maven", def.git(), new Rules.Quality(false, true, List.of("git status"), true, command,
        false, "", 2), def.scope()));
  }

  /** WAIT_CONFIRM with a committed, gated and verified change on order-service. */
  String waitingForPush(String code) throws Exception {
    String id = implementing(code);
    devWrote(id, Map.of(CODE + "Refund.java", "package com.shop.order.service;\n\nclass Refund {\n}\n"), true);
    dev.gate("shop", id, Actor.DEV);
    tasks.transition("shop", id, "verify", Actor.DEV);
    tasks.transition("shop", id, "wait_confirm", Actor.SA);
    return id;
  }

  /** AC-56 / FR-107: the 4th failed self-check (limit 3) raises needs_pmo, the ticket stays in IMPLEMENT and shows in "Cần bạn". */
  @Test
  void selfFixFailsThreeTimesThenNeedsPmo() throws Exception {
    String id = implementing("R-56");
    unitTest("echo FAILED RefundTest expected 50 but was 100 && exit 1");
    for (int i = 1; i <= 3; i++) {
      dev.gate("shop", id, Actor.DEV);
      assertThat(flags(id).needsPmo()).isNull();
      assertThat(tasks.detail("shop", id).task().selfFixAttempts()).isEqualTo(i);
    }
    dev.gate("shop", id, Actor.DEV);
    assertThat(flags(id).needsPmo()).startsWith("Dev tự sửa thất bại 4 lần").contains("unit_test", "expected 50 but was 100");
    assertThat(status(id)).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(tasks.detail("shop", id).task().needsYou()).isTrue();
    assertThat(tasks.overview().get(0).pending()).extracting(Task::id).contains(id);

    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("PMO cho chạy tiếp sau khi gỡ cờ chặn");
      return "Dev làm tiếp";
    });
    agents.clearFlag("shop", id, "needs_pmo");
    assertThat(flags(id).needsPmo()).isNull();
    assertThat(tasks.detail("shop", id).task().selfFixAttempts()).isZero();
    assertThat(fake.calls).hasSize(1);

    dev.gate("shop", id, Actor.DEV); // still failing: counts again from 1
    assertThat(tasks.detail("shop", id).task().selfFixAttempts()).isEqualTo(1);
    unitTest("java -version");
    dev.gate("shop", id, Actor.DEV);
    tasks.transition("shop", id, "verify", Actor.DEV);
    assertThat(tasks.detail("shop", id).task().selfFixAttempts()).isZero(); // resets once past VERIFY
  }

  /** FR-32: approving scope files on the room card starts Dev to commit and go on; no second session while one runs. */
  @Test
  void approvalCardStartsDev() {
    String id = implementing("R-32");
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("PMO đã duyệt order-service", "V1__init.sql", "Chạy quality gate");
      return "Dev commit tiếp";
    });
    agents.continueAfterApproval("shop", id, "order-service", List.of("V1__init.sql"));
    assertThat(fake.calls).hasSize(1);
  }

  /** AC-57 / FR-110: an agent error is retried twice (delays 0 here, 1 and 5 minutes by default); only then the blocking card. */
  @Test
  void agentErrorRetriesTwiceThenBlocks() {
    config(RoomConfig.DEFAULT.withSelfFix(3, List.of(0, 0)));
    String id = implementing("R-57");
    fake.failures = 2;
    agents.ask("shop", id, "dev", "Làm tiếp", false);
    assertThat(fake.calls).hasSize(3); // failed, failed, then the second retry works
    assertThat(flags(id).agentError()).isNull();

    fake.failures = 3;
    agents.ask("shop", id, "dev", "Làm tiếp", false);
    assertThat(fake.calls).hasSize(6);
    assertThat(flags(id).agentError()).isNotNull();
    assertThat(flags(id).agentError().reason()).contains("Dev lỗi sau 2 lần tự thử lại", "overloaded");
    assertThat(status(id)).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(cards(id)).anySatisfy(c -> assertThat(c.text()).contains("Thử lại", "Tạm dừng task"));
    assertThat(Files.exists(tasks.folder("shop", id).resolve("history.md"))).isTrue();

    agents.clearFlag("shop", id, "agent_error"); // "Thử lại": the session works now
    assertThat(fake.calls).hasSize(7);
    assertThat(flags(id).agentError()).isNull();
  }

  /** Out of tokens: no retry spent, no blocking flag; DevMap schedules the same session for when the usage window resets. */
  @Test
  void outOfTokensSchedulesResumeInsteadOfBlocking() {
    config(RoomConfig.DEFAULT.withSelfFix(3, List.of(0, 0)));
    String id = implementing("R-QUOTA");
    fake.failures = 1;
    fake.failure = "Claude AI usage limit reached|" + (java.time.Instant.now().getEpochSecond() + 3600);
    agents.ask("shop", id, "dev", "Làm tiếp", false);
    assertThat(fake.calls).hasSize(1); // not retried at once like other errors
    assertThat(flags(id).agentError()).isNull();
    assertThat(cards(id)).anySatisfy(c -> assertThat(c.text()).contains("hết token", "hẹn tự tiếp tục lúc"));
    assertThat(agents.waitingQuota("shop", id)).isTrue(); // the stall check leaves the ticket alone while it waits

    agents.ask("shop", id, "dev", "Làm tiếp", false); // a session started by hand replaces the scheduled resume
    assertThat(agents.waitingQuota("shop", id)).isFalse();
  }

  /** The session of a sync event runs out of tokens: the event waits (not FAILED) and runs again, SA's half-done edits still count. */
  @Test
  void outOfTokensKeepsSyncEventPending() {
    String id = implementing("R-QUOTA2");
    fake.scripts.add(c -> { // Dev, asked by the PMO
      tool(c, "write_proposal", Map.of("type", "BUG_FOUND", "summary", "refund nhận số âm", "proposal", "Chặn số âm",
          "affects", "TECHNICAL_ONLY", "refs", List.of("plan.md#Bước 2")));
      return "Đã báo SA";
    });
    fake.scripts.add(c -> { // SA: updates plan.md, then the account runs out
      tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", PLAN.replace("- Bước 2: gọi PaymentClient.refund",
          "- Bước 2: gọi PaymentClient.refund, chặn số âm trước")));
      fake.outOfTokens = true;
      return "";
    });
    agents.ask("shop", id, "dev", "Làm tiếp", false);
    assertThat(fake.calls).hasSize(2); // not started again on the empty account
    assertThat(sync.list("shop", id)).singleElement().satisfies(e -> assertThat(e.status()).isEqualTo("PENDING"));
    assertThat(agents.waitingQuota("shop", id)).isTrue();
    sync.kick("shop", id);
    assertThat(fake.calls).hasSize(2);

    agents.ask("shop", id, "sa", "Tiếp tục", false); // tokens are back: the PMO's session ends the wait, the event follows
    assertThat(agents.waitingQuota("shop", id)).isFalse();
    assertThat(sync.list("shop", id)).allMatch(e -> e.status().equals("DONE"));
    assertThat(done(id)).contains(Kind.DEV_PROPOSAL, Kind.DOC_CHANGED); // Dev heard about the plan change of the cut session
  }

  @Test
  void quotaWaitReadsResetTime() {
    long now = 1_000_000_000L;
    assertThat(AgentService.quotaWait("You've hit your 5-hour limit · resets 1:10pm (Asia/Ho_Chi_Minh)", List.of(), now))
        .isEqualTo(AgentService.QUOTA_FALLBACK_SECONDS);
    assertThat(AgentService.quotaWait("API Error: 529 overloaded", List.of(), now)).isEqualTo(-1);
    assertThat(AgentService.quotaWait("Claude AI usage limit reached|1000003600", List.of(), now))
        .isEqualTo(3600 + AgentService.QUOTA_MARGIN_SECONDS);
    assertThat(AgentService.quotaWait("You've hit your limit · resets 3pm", List.of(), now))
        .isEqualTo(AgentService.QUOTA_FALLBACK_SECONDS);
    var rejected = new AgentService.Quota("five_hour", "rejected", now + 600, 1.0, "x");
    assertThat(AgentService.quotaWait("Agent dừng (mã 1)", List.of(rejected), now)).isEqualTo(600 + AgentService.QUOTA_MARGIN_SECONDS);
    var stale = new AgentService.Quota("five_hour", "rejected", now - 600, 1.0, "x");
    assertThat(AgentService.quotaWait("Agent dừng (mã 1)", List.of(stale), now)).isEqualTo(-1);
  }

  /** AC-58: the test environment is down → env_unavailable, no self-fix count; "Bỏ qua bước này" lands in verify.md. */
  @Test
  void envDownSkipStepIsRecordedInVerify() throws Exception {
    String id = implementing("R-58");
    unitTest("echo Cannot connect to the Docker daemon at unix:///var/run/docker.sock && exit 1");
    dev.gate("shop", id, Actor.DEV);
    assertThat(flags(id).envUnavailable()).isNotNull();
    assertThat(flags(id).envUnavailable().reason()).contains("unit_test", "Docker daemon");
    assertThat(tasks.detail("shop", id).task().selfFixAttempts()).isZero();
    assertThat(dev.view("shop", id).repos().get(0).gatePassed()).isFalse();

    fake.scripts.add(c -> "Dev chạy lại gate");
    agents.skipStep("shop", id, "unit_test");
    assertThat(flags(id).envUnavailable()).isNull();
    assertThat(flags(id).skippedSteps()).contains("unit_test");
    dev.gate("shop", id, Actor.DEV);
    assertThat(dev.view("shop", id).repos().get(0).gatePassed()).isTrue();
    assertThat(views.get("shop", id).gateResult()).as("SYNC-35").isEqualTo("unchecked");
    assertThat(tasks.detail("shop", id).task().checks()).containsEntry(com.devmap.ticket.Task.GATE_UNCHECKED,
        "thiếu môi trường: bỏ qua unit_test");
    assertThat(tasks.readDoc("shop", id, "tests.md").content()).contains("PMO bỏ qua", "unit_test");
    tasks.transition("shop", id, "verify", Actor.DEV);
    tasks.writeDoc("shop", id, "verify.md", "# Kiểm chứng\n\nKết luận: ĐẠT\n", Actor.SA);
    assertThat(tasks.readDoc("shop", id, "verify.md").content()).contains("Kết luận: ĐẠT", "## Bước đã bỏ qua",
        "unit_test: PMO bỏ qua");
  }

  /** AC-59: two tickets touch the same file; the later one does not enter IMPLEMENT until the PMO chose, then waits for the first. */
  @Test
  void twoTicketsOnTheSameFileWaitForThePmo() throws Exception {
    String a = implementing("R-59A");
    tasks.writeDoc("shop", a, "plan.md", PLAN + "- File: " + CODE + "RefundService.java\n", Actor.SA);
    String b = tasks.create("shop", "FEAT", "R-59B", "Hoàn phí", "Hoàn phí ở order-service", false, AgentServiceTest.MANUAL).task().id();
    tasks.setRepos("shop", b, List.of("order-service"), Actor.PMO);
    tasks.transition("shop", b, "analysis", Actor.SA);
    tasks.writeDoc("shop", b, "plan.md", "- sửa RefundService.java thêm phí\n", Actor.SA);
    tasks.transition("shop", b, "wait_approval", Actor.SA);
    tasks.transition("shop", b, "ready", Actor.PMO);

    assertThatThrownBy(() -> dev.start("shop", b, Actor.DEV)).hasMessageContaining("Chạm cùng file với [R-59A]")
        .hasMessageContaining("RefundService.java");
    assertThat(status(b)).isEqualTo(TaskStatus.READY);
    assertThat(flags(b).fileOverlap()).containsExactly(a);
    assertThat(tasks.detail("shop", b).task().needsYou()).isTrue();
    agents.implement("shop", b); // the queue or the PMO tries again: still refused, the choice card shows
    assertThat(status(b)).isEqualTo(TaskStatus.READY);
    assertThat(cards(b)).anySatisfy(c -> assertThat(c.options()).containsExactly("priority:" + b, "priority:" + a));
    assertThat(fake.calls).isEmpty();

    room.priority("shop", b, a); // A first
    assertThat(flags(b).fileOverlap()).isEmpty();
    assertThat(flags(b).dependsOn()).containsExactly(a);
    assertThat(status(a)).isEqualTo(TaskStatus.IMPLEMENT);
    assertThatThrownBy(() -> dev.start("shop", b, Actor.DEV)).hasMessageContaining("Chờ [R-59A] xong trước");

    for (String s : List.of("verify", "wait_confirm", "done")) {
      tasks.forceStatus("shop", a, s, "test", Actor.PMO);
    }
    assertThat(flags(b).dependsOn()).isEmpty(); // cleared by itself
    dev.start("shop", b, Actor.DEV);
    assertThat(status(b)).isEqualTo(TaskStatus.IMPLEMENT);
  }

  /** AC-60: the base branch moved while waiting for approval → "Đồng ý push" pulls and verifies again instead of pushing. */
  @Test
  void baseMovedAtApprovalVerifiesAgain() throws Exception {
    String id = waitingForPush("R-60");
    baseMoved("BASE60.md");
    fake.scripts.add(c -> "SA kiểm chứng lại");
    sync.confirmPush("shop", id);
    assertThat(status(id)).isEqualTo(TaskStatus.VERIFY);
    Path repo = repos.resolve("order-service");
    assertThat(git.run(repo, "log", "--format=%s").output()).contains("base moved BASE60.md");
    assertThat(dev.view("shop", id).repos().get(0).pushedHead()).isNull();
    assertThat(dev.view("shop", id).repos().get(0).gatePassed()).isTrue();
    assertThat(cards(id)).anySatisfy(c -> assertThat(c.text()).contains("Nhánh nền có thay đổi mới", "chưa push"));
    assertThat(agents.chat("shop", id).messages()).last().satisfies(m -> assertThat(m.mode()).isEqualTo("verify"));
  }

  /** AC-61: push works for 1 of 2 repos → still WAIT_CONFIRM with push_state; the retry pushes only the other repo. */
  @Test
  @org.junit.jupiter.api.DisplayName("AC-61, SYNC-25 two repos, one push refused: not done, retry pushes only the other")
  void partialPushKeepsWaitingAndRetriesOnlyTheRest() throws Exception {
    String id = tasks.create("shop", "FEAT", "R-61", "Hoàn tiền hai service", "Hoàn tiền ở order-service và payment-service",
        false, AgentServiceTest.MANUAL)
        .task().id();
    tasks.setRepos("shop", id, List.of("order-service", "payment-service"), Actor.PMO);
    tasks.transition("shop", id, "analysis", Actor.SA);
    tasks.writeDoc("shop", id, "analysis.md", ANALYSIS, Actor.SA);
    tasks.writeDoc("shop", id, "plan.md", PLAN, Actor.SA);
    tasks.transition("shop", id, "wait_approval", Actor.SA);
    tasks.transition("shop", id, "ready", Actor.PMO);
    dev.start("shop", id, Actor.DEV);
    devWrote(id, Map.of(CODE + "Refund.java", "package com.shop.order.service;\n\nclass Refund {\n}\n"), true);
    Path pay = repos.resolve("payment-service");
    Files.writeString(pay.resolve("REFUND.md"), "refund\n");
    dev.gate("shop", id, Actor.DEV); // on the uncommitted code: Dev never commits
    tasks.transition("shop", id, "verify", Actor.DEV);
    tasks.transition("shop", id, "wait_confirm", Actor.SA);

    Path order = repos.resolve("order-service");
    Path bareOrder = tmp.resolve("origin-order.git");
    git.run(tmp, "init", "--bare", "-q", bareOrder.toString());
    git.run(order, "remote", "add", "origin", bareOrder.toString());
    assertThatThrownBy(() -> sync.confirmPush("shop", id)).hasMessageContaining("Chưa push được 1 repo")
        .hasMessageContaining("payment-service");
    Task t = tasks.detail("shop", id).task();
    assertThat(t.status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
    assertThat(t.pushState()).containsEntry("order-service", "PUSHED").containsEntry("payment-service", "FAILED");
    String branch = t.branch();
    assertThat(git.run(bareOrder, "branch", "--list", branch).output()).contains(branch);

    Path barePay = tmp.resolve("origin-pay.git");
    git.run(tmp, "init", "--bare", "-q", barePay.toString());
    git.run(pay, "remote", "add", "origin", barePay.toString());
    sync.confirmPush("shop", id);
    assertThat(status(id)).isEqualTo(TaskStatus.DONE);
    assertThat(tasks.detail("shop", id).task().pushState()).containsEntry("payment-service", "PUSHED")
        .containsEntry("order-service", "PUSHED");
    String log = history(id);
    assertThat(log.split("order-service: PMO xác nhận push", -1)).hasSize(2); // pushed once, not again on the retry
  }

  // ---------------------------------------------------------------- CR-04 step 3: self-verification by risk level (AC-66 → AC-69)

  /** IMPLEMENT with a committed, gated change: ready for SA verification. */
  String verifying(String code) throws Exception {
    String id = implementing(code);
    devWrote(id, Map.of(CODE + "Refund.java", "package com.shop.order.service;\n\nclass Refund {\n}\n"), true);
    dev.gate("shop", id, Actor.DEV);
    tasks.transition("shop", id, "verify", Actor.DEV);
    return id;
  }

  String gateEvidence(String id) {
    return tasks.detail("shop", id).docs().stream().filter(d -> d.endsWith("-gate.md")).reduce((a, b) -> b).orElseThrow();
  }

  static String verifyMd(String ev, String outside, String extra) {
    return "# Kiểm chứng\n\nRefund.java, RefundService theo plan.\n\n| AC | test | kết quả | dòng code | bằng chứng |\n"
        + "| AC-1 | RefundTest#full | đạt | Refund.java:3 | " + ev + " |\n| AC-2 | RefundTest#unpaid | đạt | Refund.java:3 | "
            + ev + " |\n\n"
        + "## Thay đổi ngoài AC\n\n" + outside + "\n\n## Chỗ gọi bị ảnh hưởng đã kiểm\n\nKhông có\n\n" + extra + "Kết luận: ĐẠT\n";
  }

  /** D-88: STANDARD ticket, Dev writes code and tests in one session; no test-first gate, no SA trace review in between. */
  @Test
  void devWritesCodeAndTestsTogether() throws Exception {
    String id = implementing("R-66");
    fake.scripts.add(c -> {
      assertThat(tool(c, "write_file", Map.of("repo", "order-service", "path", CODE + "Refund.java", "content",
          "package com.shop.order.service;\n\nclass Refund {\n}\n"))).contains("Đã ghi");
      assertThat(tool(c, "run_test_first", Map.of())).startsWith("ERR");
      return "ok";
    });
    agents.ask("shop", id, "dev", "Làm đi", false);
    assertThat(fake.calls).hasSize(1);
    assertThat(AgentTools.acIds(ANALYSIS)).containsExactly("AC-1", "AC-2");
  }

  /** AC-67 / FR-112 / FR-113: verify.md without evidence for an AC, or with changes outside the AC, does not pass VERIFY. */
  @Test
  void verifyNeedsEvidenceForEveryAc() throws Exception {
    String id = verifying("R-67");
    tasks.writeDoc("shop", id, "summary.md", "LOI-GIAI-THICH-CUA-DEV: em nghĩ là đúng hết", Actor.DEV);
    String ev = gateEvidence(id);
    fake.scripts.add(c -> { // SA verification: independent, no Dev reasoning
      assertThat(c.prompt()).doesNotContain("LOI-GIAI-THICH-CUA-DEV").contains("AC-1");
      assertThat(tool(c, "get_ticket_docs", Map.of("names", List.of("summary.md")))).startsWith("ERR").contains("FR-113");
      tool(c, "write_ticket_doc", Map.of("name", "verify.md", "content", verifyMd(ev, "Không có", "").replace(
          "| AC-2 | RefundTest#unpaid | đạt | Refund.java:3 | " + ev + " |",
              "| AC-2 | RefundTest#unpaid | đạt | Refund.java:3 | đã chạy |")));
      assertThat(tool(c, "set_status", Map.of("to", "wait_confirm"))).startsWith("ERR").contains("[AC-2]", "bằng chứng");
      tool(c, "write_ticket_doc", Map.of("name", "verify.md", "content", verifyMd(ev, "- README.md đổi format", "")));
      assertThat(tool(c, "set_status", Map.of("to", "wait_confirm"))).startsWith("ERR").contains("thay đổi ngoài AC");
      tool(c, "write_ticket_doc", Map.of("name", "verify.md", "content", verifyMd(ev, "Không có", "")));
      assertThat(tool(c, "set_status", Map.of("to", "wait_confirm"))).contains("wait_confirm");
      return "ok";
    });
    agents.verify("shop", id);
    assertThat(status(id)).isEqualTo(TaskStatus.WAIT_CONFIRM);
    assertThat(tasks.readDoc("shop", id, "verify.md").content()).contains("## Bước đã bỏ qua", "smoke test");
  }

  /** AC-68: DEEP runs mutation testing; a weak score sends the ticket back to Dev; DEEP verification may use another model. */
  @Test
  void deepMutationBelowThresholdGoesBackToDev() throws Exception {
    config(RoomConfig.DEFAULT.withDeep("echo Mutation score: 40.0", 60, "claude-opus-5-5"));
    String id = verifying("R-68");
    tasks.setRisk("shop", id, "DEEP", null, Actor.PMO);
    fake.scripts.add(c -> { // SA verification
      assertThat(c.model()).isEqualTo("claude-opus-5-5");
      assertThat(tool(c, "run_mutation", Map.of())).contains("dưới ngưỡng 60%", "trả ticket về Dev");
      return "Test yếu";
    });
    fake.scripts.add(c -> { // Dev, with the verify.md list
      assertThat(c.prompt()).contains("VERIFY_FAILED", "Mutation testing KHÔNG ĐẠT");
      return "Đã thêm assert";
    });
    agents.verify("shop", id);
    assertThat(status(id)).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(tasks.detail("shop", id).task().checks().get("mutation")).startsWith("40.0%");

    config(RoomConfig.DEFAULT.withDeep("echo Mutation score: 85", 60, ""));
    dev.gate("shop", id, Actor.DEV); // Dev's session pulled the base branch: the gate runs again on the commit to verify
    tasks.transition("shop", id, "verify", Actor.DEV);
    String ev = gateEvidence(id);
    fake.scripts.add(c -> {
      assertThat(c.model()).isNull();
      assertThat(tool(c, "run_mutation", Map.of())).contains("đạt ngưỡng");
      tool(c, "write_ticket_doc", Map.of("name", "verify.md", "content", verifyMd(ev, "Không có", "")));
      assertThat(tool(c, "set_status", Map.of("to", "wait_confirm"))).startsWith("ERR").contains("Kịch bản xuyên service");
      tool(c, "write_ticket_doc", Map.of("name", "verify.md", "content", verifyMd(ev, "Không có",
          "## Kịch bản xuyên service\n\norder → payment refund: đạt (" + ev + ")\n\n")));
      assertThat(tool(c, "set_status", Map.of("to", "wait_confirm"))).contains("wait_confirm");
      return "ok";
    });
    agents.verify("shop", id);
    assertThat(status(id)).isEqualTo(TaskStatus.WAIT_CONFIRM);
  }

  /** AC-69 / FR-114: a bug after deploy owes a lesson; SA writes it to lessons.md and the next tickets get it in the cached prompt. */
  @Test
  void bugAfterDeployOwesALessonThatLaterTasksSee() throws Exception {
    String old = tasks.create("shop", "FEAT", "R-69", "Hoàn tiền cũ", "x", false, AgentServiceTest.MANUAL).task().id();
    put(old, "done");
    fake.scripts.add(c -> "SA phân tích bug"); // BUG_AFTER_DEPLOY
    sync.reportAfterDeploy("shop", old, "bug", "Hoàn tiền lần 2 bị trùng");
    assertThat(tasks.detail("shop", old).task().checks().get("lesson_needed")).contains("bugs/BUG-01.md");
    fake.scripts.add(c -> {
      assertThat(tool(c, "add_lesson", Map.of("text", "ngắn"))).startsWith("ERR");
      assertThat(tool(c, "add_lesson", Map.of("text", "Hoàn tiền phải idempotent theo mã đơn; luôn có test hoàn lần 2")))
          .contains("lessons.md");
      return "ok";
    });
    agents.ask("shop", old, "sa", "Ghi bài học", false);
    Task t = tasks.detail("shop", old).task();
    assertThat(t.checks()).doesNotContainKey("lesson_needed");
    assertThat(t.checks().get("lesson")).contains("R-69", "idempotent");
    assertThat(tasks.lessons("shop")).contains("R-69", "luôn có test hoàn lần 2");

    String next = tasks.create("shop", "FEAT", "R-69B", "Hoàn phí", "Hoàn phí ở order-service", false, AgentServiceTest.MANUAL).task().id();
    fake.scripts.add(c -> {
      assertThat(c.systemPrompt()).contains("Bài học của dự án", "idempotent theo mã đơn"); // static part: prompt cache
      return "ok";
    });
    agents.ask("shop", next, "sa", "Phân tích", false);

    String code = waitingForPush("R-69C"); // a code fault the PMO refuses also owes a lesson
    fake.scripts.add(c -> "Dev sửa");
    agents.reject("shop", code, "Bấm hoàn tiền lỗi 500");
    assertThat(tasks.detail("shop", code).task().checks().get("lesson_needed")).contains("PMO không đồng ý");
  }

  /** Section 9 contract check: a STANDARD ticket that removes a line of openapi.yaml gets contract evidence naming it. */
  @Test
  void contractDiffIsEvidence() throws Exception {
    String id = tasks.create("shop", "FEAT", "R-CT", "Đổi API", "Đổi API ở payment-service", false, AgentServiceTest.MANUAL).task().id();
    tasks.setRepos("shop", id, List.of("payment-service"), Actor.PMO);
    tasks.transition("shop", id, "analysis", Actor.SA);
    tasks.writeDoc("shop", id, "plan.md", "- openapi.yaml", Actor.SA);
    tasks.transition("shop", id, "wait_approval", Actor.SA);
    tasks.transition("shop", id, "ready", Actor.PMO);
    dev.start("shop", id, Actor.DEV);
    Path spec = repos.resolve("payment-service/src/main/resources/openapi.yaml");
    List<String> lines = Files.readAllLines(spec);
    Files.write(spec, lines.subList(0, lines.size() - 1));
    dev.gate("shop", id, Actor.DEV);
    assertThat(tasks.readDoc("shop", id, "tests.md").content()).contains("Contract OpenAPI/proto", "openapi.yaml", "dòng bị xoá");
    assertThat(tasks.detail("shop", id).docs()).anySatisfy(d -> assertThat(d).endsWith("-contract.md"));
  }
}
