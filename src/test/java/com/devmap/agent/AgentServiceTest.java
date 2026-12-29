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
import com.devmap.config.ServiceDetector;
import com.devmap.config.WorkspaceRepository;
import com.devmap.git.GitService;
import com.devmap.graph.GraphRepository;
import com.devmap.graph.GraphService;
import com.devmap.graph.SourceIndexer;
import com.devmap.proposal.ProposalRepository;
import com.devmap.proposal.ProposalService;
import com.devmap.rule.ConventionService;
import com.devmap.rule.QualityGate;
import com.devmap.rule.RuleRepository;
import com.devmap.rule.RuleService;
import com.devmap.rule.Rules;
import com.devmap.secret.SecretMasker;
import com.devmap.ticket.RequestCleaner;
import com.devmap.ticket.TaskChanged;
import com.devmap.ticket.TaskRepository;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.RiskLevel;
import com.devmap.ticket.TaskStatus;
import com.devmap.ticket.TicketGitService;
import com.devmap.ticket.TicketGitService.RepoView;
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
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

/**
 * Phase 5 with a scripted agent instead of Claude Code: the script talks to DevMap through the real MCP JSON-RPC handler, so the
 * tools, gates, context and logs under test are exactly what a real agent gets. Runs synchronously.
 */
class AgentServiceTest {
  static final AgentPlugins PLUGINS = new AgentPlugins(String.join(",", AgentPlugins.ALL), String.join(",", AgentPlugins.ALL));

  @TempDir
  Path tmp;

  static final ObjectMapper JSON = new ObjectMapper();
  static final String REQUEST = "Chào em, nhờ em thêm hoàn tiền một phần cho order-service nhé. "
      + "Token ghp_abcdefghijklmnopqrstuvwxyz0123456789. Không được đổi API cũ. Cảm ơn!";

  final GitService git = new GitService();
  final List<Object> events = new ArrayList<>();
  final FakeAgent fake = new FakeAgent();
  Path repos;
  Path home;
  TaskService tasks;
  TicketGitService dev;
  GraphService graphs;
  AgentService agents;
  McpServer mcp;
  ProjectService projects;

  /** Runs one queued script per session and records what each session received. */
  static final class FakeAgent implements AgentProvider {
    final List<Call> calls = new ArrayList<>();
    final Deque<Function<Call, String>> scripts = new ArrayDeque<>();

    @Override
    public Result run(Call call, java.util.function.Consumer<Event> sink) {
      calls.add(call);
      sink.accept(new Event("tool", "scripted"));
      sink.accept(new Event("quota", "{\"status\":\"allowed_warning\",\"resetsAt\":1761900000,\"rateLimitType\":\"five_hour\","
          + "\"utilization\":0.82}"));
      return new Result(true, scripts.isEmpty() ? "ok" : scripts.poll().apply(call), new Usage(100, 20, 300, 50, 0.01));
    }
  }

  @BeforeEach
  void setUp() throws Exception {
    repos = SampleRepos.create(tmp.resolve("repos"));
    home = tmp.resolve("home");
    for (String svc : List.of("order-service", "payment-service")) {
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
    SecretMasker masker = new SecretMasker();
    TaskRepository taskRepo = new TaskRepository();
    AuditLog audit = new AuditLog(masker);
    org.springframework.context.ApplicationEventPublisher publish = e -> {
      events.add(e);
      if (e instanceof AuditLog.Event a) {
        audit.on(a);
      }
      if (agents != null && e instanceof TaskChanged tc) {
        agents.onTaskChanged(tc);
      }
    };
    tasks = new TaskService(projects, taskRepo, masker, new RequestCleaner(), publish, git);
    RuleService rules = new RuleService(projects, new RuleRepository(), new QualityGate());
    Rules def = rules.projectDefault("shop");
    // cheap commands; layering is covered by RuleServiceTest (order-service has a known violation)
    rules.saveDefault("shop", new Rules("maven", def.git(), new Rules.Quality(false, true, List.of("git status"), true, "java -version",
        false, "", 2), def.scope()));
    dev = new TicketGitService(tasks, taskRepo, git, rules, publish);
    SourceIndexer indexer = new SourceIndexer();
    graphs = new GraphService(projects, git, new GraphRepository(), indexer, masker, tasks, e -> { });
    AgentTools tools = new AgentTools(tasks, dev, graphs, git, projects, rules, masker, new VerifyFacts(dev, graphs, git, indexer),
        new ProposalService(tasks, new ProposalRepository(), masker, projects, publish), PLUGINS, new JavaLsp(List.of(), home, 1));
    ContextBuilder context = new ContextBuilder(tasks, graphs, new ConventionService(projects, new RuleRepository(), git, masker), rules,
        projects, new RequestCleaner(), masker, dev, PLUGINS);
    agents = new AgentService(tasks, dev, graphs, git, projects, context, tools, fake, new ChatRepository(), masker, publish,
        new MockEnvironment(), home, Runnable::run);
    mcp = new McpServer(agents, tools);
  }

  /** Calls a DevMap tool over MCP JSON-RPC like Claude Code does; "ERR " prefix when the tool refused. */
  String tool(Call c, String name, Map<String, ?> args) {
    JsonNode req = JSON.valueToTree(Map.of("jsonrpc", "2.0", "id", 7, "method", "tools/call",
        "params", Map.of("name", name, "arguments", args)));
    JsonNode res = mcp.handle(c.sessionToken(), req).path("result");
    return (res.path("isError").asBoolean() ? "ERR " : "") + res.path("content").get(0).path("text").asText();
  }

  /** The PMO starts Dev by hand (manualStart), as these flows were written; CR-05 auto start has its own test. */
  String ticket(String code, String request) {
    return tasks.create("shop", "FEAT", code, "", request, false, MANUAL).task().id();
  }

  static final com.devmap.ticket.DevState.Options MANUAL = new com.devmap.ticket.DevState.Options(true, false, false, null);

  String inputLog(String id, int no) {
    return agents.inputLog("shop", id, no);
  }

  /** A Dev session cut by a DevMap restart left "running" in chat.json: with no session behind it, the chat shows it ended. */
  @Test
  void runningMessageWithoutSessionShowsAsEnded() {
    String id = ticket("NYX-8", "Thêm hoàn tiền cho order-service");
    new ChatRepository().write(tasks.folder("shop", id), List.of(
        new ChatMessage(1, "2026-12-15 09:11", "DEV", "ask", "", List.of(), List.of(), null, "running", null)));
    AgentService.ChatView chat = agents.chat("shop", id);
    assertThat(chat.running()).isFalse();
    assertThat(chat.messages()).singleElement().satisfies(m -> {
      assertThat(m.state()).isEqualTo("error");
      assertThat(m.text()).contains("bị ngắt");
    });
  }

  /** AC-07, AC-12, FR-37/38/40, AIR-11: three questions = three fresh sessions; no chat resent; summary.md carries the context. */
  /** New ticket with "analyse now": SA starts by itself; the quota line feeds the token/quota box, not the chat steps. */
  @Test
  void newTicketGoesToSaAndReportsTokensAndQuota() {
    String id = ticket("NYX-9", "Thêm hoàn tiền cho order-service");
    assertThat(agents.usage("shop").quota()).isEmpty();
    agents.analyzeNew("shop", id);
    assertThat(fake.calls).hasSize(1);
    assertThat(fake.calls.get(0).prompt()).contains(AgentService.AUTO_ANALYZE);
    assertThat(tasks.detail("shop", id).task().status()).isNotEqualTo(TaskStatus.NEW);
    assertThat(agents.chat("shop", id).messages()).last().satisfies(m -> {
      assertThat(m.from()).isEqualTo("SA");
      assertThat(m.steps()).noneMatch(st -> st.kind().equals("quota"));
    });
    AgentService.UsageView u = agents.usage("shop");
    assertThat(u.project().total()).isEqualTo(470);
    assertThat(u.today().total()).isEqualTo(470);
    assertThat(u.quota()).singleElement().satisfies(q -> {
      assertThat(q.type()).isEqualTo("five_hour");
      assertThat(q.status()).isEqualTo("allowed_warning");
      assertThat(q.resetsAt()).isEqualTo(1761900000L);
      assertThat(q.utilization()).isEqualTo(0.82);
    });
  }

  @Test
  void threeQuestionsAreThreeFreshSessions() throws Exception {
    String id = ticket("NYX-1", REQUEST);
    fake.scripts.add(c -> {
      JsonNode init = mcp.handle(c.sessionToken(), JSON.valueToTree(Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize",
          "params", Map.of("protocolVersion", "2025-06-18"))));
      assertThat(init.path("result").path("capabilities").has("tools")).isTrue();
      assertThat(mcp.handle(c.sessionToken(), JSON.valueToTree(Map.of("jsonrpc", "2.0", "method", "notifications/initialized"))))
          .isNull();
      JsonNode list = mcp.handle(c.sessionToken(), JSON.valueToTree(Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/list")));
      assertThat(list.findValuesAsText("name")).contains("get_spec", "search_graph", "get_snippet", "verify_facts", "write_ticket_doc")
          .doesNotContain("write_file", "edit_file", "delete_file", "commit", "run_quality_gate");
      assertThat(tool(c, "get_spec", Map.of())).contains("\"action_type\" : \"FEAT\"").contains("[MASKED_TOKEN]").doesNotContain("ghp_");
      assertThat(tool(c, "get_ticket_docs", Map.of("names", List.of("task.md")))).startsWith("ERR");
      assertThat(tool(c, "set_status", Map.of("to", "ready"))).startsWith("ERR").contains("PMO");
      assertThat(tool(c, "write_ticket_doc", Map.of("name", "summary.md", "content", "# Tóm tắt\n\nChốt: hoàn tiền tối đa 50%.\n")))
          .contains("Đã ghi", "Lint: 4 lỗi").contains("thiếu mục \"Trạng thái {#trang-thai}\""); // FR-142: lint after every write
      return "Phạm vi: chỉ order-service.";
    });
    agents.ask("shop", id, "", "Phạm vi hoàn tiền là gì?", false);
    fake.scripts.add(c -> "Tối đa 50%.");
    agents.ask("shop", id, "", "Tối đa bao nhiêu phần trăm?", false);
    fake.scripts.add(c -> "Đúng.");
    agents.ask("shop", id, "", "Xác nhận lại giúp mình", false);

    assertThat(fake.calls).hasSize(3);
    assertThat(fake.calls).extracting(Call::sessionToken).doesNotHaveDuplicates();
    assertThat(fake.calls).extracting(Call::systemPrompt).containsOnly(fake.calls.get(0).systemPrompt()); // static: prompt cache
    assertThat(fake.calls.get(0).systemPrompt())
        .contains("[SYSTEM REQUIREMENT & AI EXECUTION INSTRUCTIONS]", "Controller → Service → Repository");
    for (Call c : fake.calls) {
      assertThat(c.prompt()).contains("Phiên mới", "spec.json").doesNotContain("Chào em", "Cảm ơn", "ghp_", "nhé", "format: 2");
    }
    assertThat(fake.calls.get(1).prompt()).contains("hoàn tiền tối đa 50%").doesNotContain("Phạm vi hoàn tiền là gì", "chỉ order-service");
    // the second session did not write summary.md: DevMap kept its Q&A there for the third (FR-38)
    assertThat(fake.calls.get(2).prompt()).contains("Tối đa bao nhiêu phần trăm", "Tối đa 50%");
    assertThat(fake.calls.get(2).workDir()).doesNotExist(); // scratch folder removed after each session

    AgentService.ChatView chat = agents.chat("shop", id);
    assertThat(chat.messages()).extracting(ChatMessage::from).containsExactly("PMO", "SA", "PMO", "SA", "PMO", "SA");
    assertThat(chat.messages().get(1).context()).contains("spec.json");
    assertThat(chat.ticket().total()).isEqualTo(3 * 470);
    assertThat(chat.project().total()).isEqualTo(3 * 470);
    assertThat(tasks.detail("shop", id).task().status()).isEqualTo(TaskStatus.ANALYSIS);
    String log = inputLog(id, 2);
    assertThat(log).contains("System prompt", "### get_spec", "### set_status").doesNotContain("ghp_", "Chào em");
    assertThat(Files.readString(tasks.folder("shop", id).resolve("history.md"))).contains("Hỏi SA", "Trả lời câu #2");
    // FR-131: one token line per call, components by name, never content
    List<TokenLog.Entry> spent = new TokenLog().read(tmp.resolve("data/shop"));
    assertThat(spent).hasSize(3).allSatisfy(e -> {
      assertThat(e.ticket()).isEqualTo(id);
      assertThat(e.role()).isEqualTo("SA");
      assertThat(e.inputAll()).isEqualTo(450);
      assertThat(e.parts()).containsKeys("system:prompt", "system:rules", "system:conventions", "doc:spec.json", "task", "pmo");
    });
    assertThat(spent.get(0).step()).isEqualTo("ask/new");
    assertThat(spent.get(0).parts()).containsKeys("tool:get_spec", "tool:write_ticket_doc");
    assertThat(Files.readString(tmp.resolve("data/shop/logs/tokens.jsonl"))).doesNotContain("hoàn tiền", "ghp_");
    assertThat(agents.tokens("shop", id, null).total().calls()).isEqualTo(3);
  }

  /** FR-143 / AC-79: old documents move to the new format with the cheap model, a backup is kept, lint has no error after. */
  /**
   * FR-144 → FR-147, AC-76, AC-77: an answer loads summary.md and what the question names, not whole documents; the rest is listed
   * for doc_get, which never resends what the session holds; a tight budget drops whole items and names them; never history.md.
   */
  @Test
  void contextFollowsTheStepTableAndTheBudget() throws Exception {
    String id = ticket("NYX-7", REQUEST);
    tasks.writeDoc("shop", id, "analysis.md", com.devmap.ticket.DocLintTest.ANALYSIS, Actor.SA);
    tasks.writeDoc("shop", id, "plan.md", com.devmap.ticket.DocLintTest.PLAN, Actor.SA);
    tasks.writeDoc("shop", id, "summary.md", "## Trạng thái {#trang-thai}\nChờ PMO chốt.\n\n## Đã chốt {#da-chot}\n- Theo BR-1\n\n"
        + "## Đang làm {#dang-lam}\n-\n\n## Còn mở {#con-mo}\n-\n", Actor.SA);
    tasks.note("shop", id, Actor.PMO, "DONG-NHAT-KY-KHONG-DUOC-NAP");
    tasks.forceStatus("shop", id, "wait_approval", "test", Actor.PMO);
    assertThat(ContextBuilder.step(AgentSession.Role.SA, AgentSession.Mode.ASK, TaskStatus.WAIT_APPROVAL, true)).isEqualTo("sa.answer");

    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("Chờ PMO chốt", "AC-2 | Yêu cầu hoàn > 50%", "plan.md · Rủi ro", "R-1: Hoàn đồng thời",
              "Mục chưa nạp", "analysis.md#br", "plan.md#giai-phap")
          .doesNotContain("Mỗi lần hoàn trừ phí", "RefundService kiểm BR-1", "DONG-NHAT-KY", "Nhật ký");
      assertThat(tool(c, "doc_get", Map.of("ids", List.of("AC-2", "plan.md#r")))).contains("đã có trong ngữ cảnh phiên này")
          .doesNotContain("Từ chối");
      assertThat(tool(c, "doc_get", Map.of("ids", List.of("BR-2")))).contains("Mỗi lần hoàn trừ phí 10.000đ");
      assertThat(tool(c, "doc_get", Map.of("ids", List.of("BR-2")))).contains("đã có trong ngữ cảnh phiên này");
      assertThat(tool(c, "doc_get", Map.of("ids", List.of("BR-99")))).contains("không có");
      assertThat(tool(c, "doc_index", Map.of())).contains("- AC-2 * ·", "- analysis.md#br · ", "Business rule");
      assertThat(tool(c, "get_ticket_docs", Map.of("names", List.of("history.md")))).startsWith("ERR").contains("FR-147");
      assertThat(tool(c, "write_ticket_doc", Map.of("name", "summary.md", "section", "dang-lam", "content", "- Trả lời rủi ro R-1")))
          .contains("Đã ghi", "Lint: đạt");
      return "R-1: khoá theo đơn.";
    });
    agents.ask("shop", id, "sa", "Rủi ro của AC-2 là gì?", false);
    assertThat(tasks.readDoc("shop", id, "summary.md").content()).contains("Chờ PMO chốt", "- Trả lời rủi ro R-1", "## Còn mở");
    int budget = TokenLog.estimate(fake.calls.get(fake.calls.size() - 1).prompt()) - 40;

    projects.update("shop", projects.get("shop").config().withDocs(new com.devmap.config.DocsConfig(null, null, null,
        Map.of("sa.answer", budget))));
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("Bỏ vì vượt ngân sách " + budget + " token: ").doesNotContain("R-1: Hoàn đồng thời");
      assertThat(TokenLog.estimate(c.prompt())).isLessThanOrEqualTo(budget);
      return "ok";
    });
    agents.ask("shop", id, "sa", "Rủi ro của AC-2 là gì?", false);
    List<TokenLog.Entry> log = new TokenLog().read(tmp.resolve("data/shop"));
    assertThat(log.get(log.size() - 1).parts().keySet()).anyMatch(k -> k.startsWith("dropped:")).noneMatch(k -> k.equals("budget:over"));
    assertThat(log.get(log.size() - 2).parts()).containsKey("tool:doc_get"); // FR-145: fetches are in the token report
  }

  /**
   * FR-148 → FR-150, FR-153: the static prompt is the same bytes between tickets; a new lesson changes it and the token log says so;
   * a repeated lesson is not added; past the limit, older lessons join only a ticket whose request matches their tags; a sync session
   * that weighs a Dev proposal runs on the cheap model, an analysis on the default one.
   */
  @Test
  void staticPromptLessonsAndModelRouting() {
    String a = ticket("NYX-21", REQUEST);
    String b = ticket("NYX-22", "Thêm báo cáo đơn theo ngày ở order-service.");
    fake.scripts.add(c -> "ok");
    agents.ask("shop", a, "sa", "Phạm vi?", false);
    fake.scripts.add(c -> "ok");
    agents.ask("shop", b, "sa", "Phạm vi?", false);
    assertThat(fake.calls.get(1).systemPrompt()).isEqualTo(fake.calls.get(0).systemPrompt());
    assertThat(fake.calls).extracting(Call::model).containsOnlyNulls();

    projects.update("shop", projects.get("shop").config().withDocs(new com.devmap.config.DocsConfig(null, null, null, null, null, 1)));
    tasks.addLesson("shop", a, "Hoàn tiền phải trừ phí trước khi so với trần 50%", List.of("Hoàn tiền"), Actor.SA);
    tasks.addLesson("shop", a, "Báo cáo phải lọc theo múi giờ của cửa hàng", List.of("báo cáo"), Actor.SA);
    tasks.addLesson("shop", a, "báo cáo phải lọc theo múi giờ của cửa hàng", List.of("báo cáo"), Actor.SA); // same lesson
    assertThat(tasks.lessons("shop").lines().filter(l -> l.startsWith("- "))).hasSize(2)
        .first().asString().contains("· [hoàn tiền] Hoàn tiền phải trừ phí");
    fake.scripts.add(c -> {
      assertThat(c.systemPrompt()).contains("múi giờ").doesNotContain("trừ phí trước");
      assertThat(c.prompt()).contains("Bài học cũ liên quan", "trừ phí trước"); // request is about "hoàn tiền"
      return "ok";
    });
    agents.ask("shop", a, "sa", "Phạm vi?", false);
    fake.scripts.add(c -> {
      assertThat(c.prompt()).doesNotContain("trừ phí trước");
      return "ok";
    });
    agents.ask("shop", b, "sa", "Phạm vi?", false);
    List<TokenLog.Entry> log = new TokenLog().read(tmp.resolve("data/shop"));
    assertThat(log.get(2).parts()).containsKey("static-changed:system:lessons");
    assertThat(log.get(3).parts().keySet()).noneMatch(k -> k.startsWith("static-changed:"));

    tasks.forceStatus("shop", a, "implement", "test", Actor.PMO);
    fake.scripts.add(c -> "ok");
    agents.trigger("shop", a, "sa", new AgentService.Trigger("ev-2", "DEV_PROPOSAL", "SA xem đề xuất", "Dev đề xuất đổi tên hàm",
        List.of(), null, "Phân loại đề xuất."));
    assertThat(fake.calls.get(fake.calls.size() - 1).model()).isEqualTo("sonnet");
  }

  /** AIR-03: Dev handed over while an SA session ran (verification skipped as SA was busy): when that session ends, SA verifies. */
  @Test
  void verificationSkippedWhileSaWasBusyStartsAfterThatSession() {
    String id = ticket("NYX-8", REQUEST);
    tasks.forceStatus("shop", id, "verify", "Dev đã bàn giao", Actor.PMO);
    fake.scripts.add(c -> "Đã cập nhật plan.md theo PMO.");
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("KIỂM CHỨNG");
      return "Kiểm chứng xong.";
    });
    agents.trigger("shop", id, "sa", new AgentService.Trigger("ev-1", "PMO_CHANGE", "SA cập nhật theo PMO",
        "PMO đồng ý thêm dependency test",
        List.of(), null, "Cập nhật plan.md."));
    assertThat(fake.calls).hasSize(2);
    assertThat(fake.calls.get(0).prompt()).contains("Phiên tự kích hoạt");
  }

  @Test
  void migrationConvertsBacksUpAndLints() throws Exception {
    String id = ticket("NYX-9", REQUEST);
    Path folder = tasks.folder("shop", id);
    String oldAnalysis = "# Phân tích\n\nAC-1: hoàn 30% → 290.000đ\n";
    Files.writeString(folder.resolve("analysis.md"), oldAnalysis);
    Files.writeString(folder.resolve("plan.md"), "# Plan\n\nSửa RefundService.\n");
    Files.writeString(folder.resolve("verify.md"), "# Kiểm chứng\n");
    String task = Files.readString(folder.resolve("task.md"));
    Files.writeString(folder.resolve("task.md"), task.replaceFirst("## Tóm tắt\n\n[^\n]*\n\n", ""));
    assertThat(tasks.lint("shop", id)).extracting(com.devmap.ticket.DocLint.Issue::code).contains("FORMAT", "MISSING");

    fake.scripts.add(c -> "```markdown\n" + com.devmap.ticket.DocFormat.body(com.devmap.ticket.DocLintTest.ANALYSIS) + "```");
    fake.scripts.add(c -> com.devmap.ticket.DocFormat.body(com.devmap.ticket.DocLintTest.PLAN));
    fake.scripts.add(c -> "Xin lỗi, không làm được"); // verify.md: not in the new format → kept, reported
    List<DocMigration.Report> reports = new DocMigration(tasks, agents, fake, projects, new ChatRepository(), home).migrate("shop", id);

    assertThat(fake.calls).hasSize(3).allSatisfy(c -> {
      assertThat(c.mcpUrl()).isNull();
      assertThat(c.model()).isEqualTo("haiku");
      assertThat(c.systemPrompt()).contains("Định dạng tài liệu ticket", "Giữ nguyên mọi thông tin");
    });
    assertThat(fake.calls.get(0).prompt()).startsWith("File: analysis.md").contains("AC-1: hoàn 30%");
    DocMigration.Report r = reports.get(0);
    assertThat(r.migrated()).containsExactly("task.md", "analysis.md", "plan.md");
    assertThat(r.error()).contains("verify.md");
    assertThat(r.needsReview()).isTrue();
    assertThat(Files.readString(folder.resolve("backup/format1/analysis.md"))).isEqualTo(oldAnalysis);
    assertThat(com.devmap.ticket.DocFormat.format(Files.readString(folder.resolve("analysis.md")))).isEqualTo(2);
    assertThat(Files.readString(folder.resolve("verify.md"))).isEqualTo("# Kiểm chứng\n");
    assertThat(Files.readString(folder.resolve("task.md"))).contains("## Tóm tắt");
    assertThat(Files.readString(folder.resolve("index.json"))).contains("\"AC-1\"", "plan.md#giai-phap");
    assertThat(new TokenLog().read(tmp.resolve("data/shop"))).extracting(TokenLog.Entry::step)
        .contains("migrate/analysis.md", "migrate/plan.md");

    Files.delete(folder.resolve("verify.md"));
    fake.calls.clear();
    DocMigration.Report again = new DocMigration(tasks, agents, fake, projects, new ChatRepository(), home).migrate("shop", id).get(0);
    assertThat(fake.calls).isEmpty(); // already migrated: nothing to do
    assertThat(again.issues()).noneMatch(com.devmap.ticket.DocLint.Issue::error);
    assertThat(again.needsReview()).isFalse();
  }

  /** D-70: a PMO-named folder outside the project is readable (search, ≤80 lines, masked), never its secret/hidden files. */
  @Test
  void referenceFolderIsReadOnlyAndMasked() throws Exception {
    Path ref = Files.createDirectories(tmp.resolve("fb-crawler/src"));
    Files.writeString(ref.resolve("tunnel.js"), "const quick = startQuickTunnel();\nreport('ghp_abcdefghijklmnopqrstuvwxyz0123456789');\n");
    Files.writeString(ref.getParent().resolve(".env"), "TOKEN=x\n");
    Files.createDirectories(ref.getParent().resolve("node_modules/x"));
    Files.writeString(ref.getParent().resolve("node_modules/x/tunnel.js"), "quick");
    Files.write(ref.getParent().resolve("yeu-cau.xlsx"), ExcelTextTest.workbook(new org.apache.poi.xssf.usermodel.XSSFWorkbook()));
    assertThatThrownBy(() -> projects.setReferences("shop", List.of("relative/path"))).isInstanceOf(IllegalArgumentException.class);
    projects.setReferences("shop", List.of(ref.getParent().toString()));

    Path order = repos.resolve("order-service"); // D-107: a workbook committed in a repo, read from git
    git.run(order, "checkout", "-q", "test");
    Files.copy(ref.getParent().resolve("yeu-cau.xlsx"), order.resolve("spec.xlsx"));
    git.run(order, "add", "spec.xlsx");
    git.run(order, "commit", "-q", "-m", "spec");

    String id = ticket("NYX-30", "Đổi cách đăng ký tunnel theo fb-crawler");
    fake.scripts.add(c -> {
      assertThat(c.systemPrompt()).contains("Thư mục tham khảo", "fb-crawler");
      assertThat(tool(c, "list_reference", Map.of())).contains("fb-crawler");
      assertThat(tool(c, "list_reference", Map.of("ref", "fb-crawler"))).contains("src/tunnel.js")
          .doesNotContain(".env", "node_modules");
      assertThat(tool(c, "list_reference", Map.of("ref", "fb-crawler", "contains", "QUICK"))).contains("src/tunnel.js: dòng [1]")
          .doesNotContain("node_modules");
      assertThat(tool(c, "read_reference", Map.of("ref", "fb-crawler", "file", "src/tunnel.js")))
          .contains("1: const quick", "[MASKED_TOKEN]").doesNotContain("ghp_");
      assertThat(tool(c, "list_reference", Map.of("ref", "fb-crawler", "contains", "HOÀN TIỀN"))).contains("yeu-cau.xlsx: dòng [4]");
      assertThat(tool(c, "read_reference", Map.of("ref", "fb-crawler", "file", "yeu-cau.xlsx", "from", 4, "to", 6)))
          .contains("4: Yêu cầu!4 | A=YC-1", "[MASKED_SECRET]").doesNotContain("P@ss0rd99");
      assertThat(tool(c, "get_snippet", Map.of("repo", "order-service", "file", "spec.xlsx"))).contains("Yêu cầu!4 | A=YC-1");
      assertThat(tool(c, "read_reference", Map.of("ref", "fb-crawler", "file", ".env"))).startsWith("ERR");
      assertThat(tool(c, "read_reference", Map.of("ref", "fb-crawler", "file", "../repos/order-service/pom.xml"))).startsWith("ERR");
      assertThat(tool(c, "read_reference", Map.of("ref", "other", "file", "a.js"))).startsWith("ERR").contains("Thư mục tham khảo");
      return "ok";
    });
    agents.ask("shop", id, "", "fb-crawler đăng ký tunnel thế nào?", false);
    assertThat(fake.calls).hasSize(1);
  }

  /** AC-06, AC-09, AC-10, FR-34/35: secrets refused by path and masked in content; snippets only; full scan once per question. */
  @Test
  void toolsNeverServeSecretsOrWholeFiles() throws Exception {
    String id = ticket("NYX-2", "Sửa lời gọi thanh toán ở order-service");
    fake.scripts.add(c -> {
      assertThat(tool(c, "get_snippet", Map.of("repo", "order-service", "file", ".env"))).startsWith("ERR").contains("bí mật");
      assertThat(tool(c, "get_snippet", Map.of("repo", "order-service", "file", "../payment-service/.env"))).startsWith("ERR");
      String yml = "src/main/resources/application.yml";
      assertThat(tool(c, "get_snippet", Map.of("repo", "order-service", "file", yml, "from", 1, "to", 200)))
          .startsWith("ERR").contains("80");
      assertThat(tool(c, "get_snippet", Map.of("node", "cls:order-service:OrderService"))).startsWith("ERR");
      String search = tool(c, "search_graph", Map.of("query", "PaymentClient.charge", "depth", 2, "direction", "in"));
      assertThat(search).contains("fn:order-service:PaymentClient.charge");
      String code = tool(c, "get_snippet", Map.of("node", "fn:order-service:PaymentClient.charge"));
      assertThat(code).contains("charge").doesNotContain("10.12.0.");
      assertThat(code.split("\n").length).isLessThanOrEqualTo(AgentTools.SNIPPET_LINES + 1);
      assertThat(tool(c, "get_snippet", Map.of("repo", "order-service", "file", yml, "from", 1, "to", 30)))
          .contains("[MASKED_").doesNotContain("10.12.0.50");
      assertThat(tool(c, "get_signatures", Map.of("node", "cls:order-service:OrderService"))).contains("create(");
      return "ok";
    });
    agents.ask("shop", id, "sa", "Lời gọi thanh toán đi qua đâu?", true);
    fake.scripts.add(c -> "ok");
    agents.ask("shop", id, "sa", "Còn gì nữa?", false);

    List<ChatMessage> chat = agents.chat("shop", id).messages();
    assertThat(chat.get(1).steps()).anyMatch(s -> s.text().contains("quét toàn bộ"));
    // the follow-up only checks the ticket's own repo against the base branch, and says so in one line
    assertThat(chat.get(3).steps()).noneMatch(s -> s.text().contains("quét toàn bộ"))
        .anyMatch(s -> s.text().equals("Chỉ mục 1 repo của ticket đã mới nhất theo nhánh nền"));
    assertThat(fake.calls.get(1).prompt()).contains("svc:order-service", "svc:payment-service"); // 2-hop graph context

    String log = inputLog(id, 2) + inputLog(id, 4);
    for (String secret : envValues()) {
      assertThat(log).doesNotContain(secret);
    }
    assertThat(log).doesNotContain("10.12.0.").doesNotContain(Files.readString(repos.resolve(
        "order-service/src/main/java/com/shop/order/client/PaymentClient.java")).strip());
    // AC-32 / FR-73: before approval Dev may answer and propose, but the server refuses every code change
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("PMO CHƯA CHỐT");
      assertThat(tool(c, "edit_file", Map.of("repo", "order-service", "path", "pom.xml", "old", "a", "new", "b")))
          .startsWith("ERR").contains("write_proposal");
      assertThat(tool(c, "commit", Map.of("repo", "order-service", "message", "x"))).startsWith("ERR");
      assertThat(tool(c, "run_quality_gate", Map.of())).startsWith("ERR");
      assertThat(tool(c, "write_proposal", Map.of("type", "SOLUTION_CHANGE", "summary", "Dùng lại PaymentClient", "proposal", "x",
          "affects", "TECHNICAL_ONLY"))).contains("Đã ghi đề xuất");
      return "Đã ghi đề xuất";
    });
    agents.ask("shop", id, "dev", "code đi", false);
    assertThat(tasks.detail("shop", id).task().flags().openProposals()).isEqualTo(1);
    projects.update("shop", projects.get("shop").config().withRoom(com.devmap.config.RoomConfig.DEFAULT.withDevCanPropose(false)));
    assertThatThrownBy(() -> agents.ask("shop", id, "dev", "code đi", false)).hasMessageContaining("chốt");
  }

  /** AC-11, FR-43, AIR-03/13/14, FR-25, FR-28: Dev widens scope and breaks a caller; SA verification catches both and returns it. */
  @Test
  void saVerificationCatchesScopeCreepAndChangedSignature() throws Exception {
    graphs.update("shop", true);
    String id = ticket("NYX-3", "Thêm ghi chú khi tạo đơn ở order-service");
    fake.scripts.add(c -> {
      tool(c, "write_ticket_doc", Map.of("name", "analysis.md",
          "content", "# Ghi chú\n\n- AC-1: Given đơn mới When tạo Then lưu ghi chú\n\n## Ca kiểm thử\n"
              + "| TC-1 | AC-1 | ghi chú rỗng → lưu rỗng | biên |\n"));
      tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", "# Plan\n\n- order-service: sửa OrderService.java, thêm test\n"));
      tool(c, "write_ticket_doc", Map.of("name", "summary.md", "content", "Chờ PMO chốt"));
      assertThat(tool(c, "set_repos", Map.of("repos", List.of("nope-service")))).startsWith("ERR");
      assertThat(tool(c, "set_repos", Map.of("repos", List.of("order-service")))).contains("CHƯA có tiêu đề");
      assertThat(tool(c, "set_repos", Map.of("repos", List.of("order-service"),
          "title", "Save an optional note when an order is created"))).contains("order-service"); // FR-14
      assertThat(tool(c, "set_status", Map.of("to", "wait_approval"))).contains("wait_approval");
      return "Đã gửi PMO chốt";
    });
    agents.ask("shop", id, "", "Phân tích giúp", false);
    assertThat(tasks.detail("shop", id).task().repos()).containsExactly("order-service");
    assertThat(tasks.detail("shop", id).task().title()).isEqualTo("Save an optional note when an order is created"); // SA's English title
    tasks.transition("shop", id, "ready", Actor.PMO);

    String old = "public Order create(String customerId, BigDecimal amount) {";
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("Pull nhánh nền");
      assertThat(tool(c, "write_file", Map.of("repo", "order-service", "path", ".env", "content", "X=1"))).startsWith("ERR");
      assertThat(tool(c, "write_file", Map.of("repo", "order-service", "path", "../../escape.txt", "content", "x"))).startsWith("ERR");
      assertThat(tool(c, "edit_file", Map.of("repo", "order-service", "path", "src/main/java/com/shop/order/service/OrderService.java",
          "old", old, "new", "public Order create(String customerId, BigDecimal amount, String note) {"))).contains("Đã sửa");
      tool(c, "write_file", Map.of("repo", "order-service", "path", "src/main/java/com/shop/order/Extra.java",
          "content", "package com.shop.order;\n\nclass Extra {\n}\n"));
      assertThat(tool(c, "set_status", Map.of("to", "verify"))).startsWith("ERR").contains("gate"); // AIR-13
      assertThat(tool(c, "commit", Map.of("repo", "order-service", "message", "add note"))).startsWith("ERR"); // Dev never commits
      assertThat(tool(c, "run_quality_gate", Map.of())).contains("ĐẠT", "static (git status)");
      assertThat(tool(c, "set_status", Map.of("to", "verify"))).contains("verify");
      return "Xong, chuyển SA";
    });
    fake.scripts.add(c -> { // started by DevMap itself after Dev handed over
      assertThat(c.prompt()).contains("KIỂM CHỨNG");
      String facts = tool(c, "verify_facts", Map.of());
      assertThat(facts).contains("order-service:src/main/java/com/shop/order/Extra.java", "OrderService.create",
          "order-service:OrderController.create");
      // FR-111: SA sees the real evidence names and can read them, no guessing or asking the PMO
      String gate = tasks.detail("shop", id).docs().stream().filter(d -> d.endsWith("-gate.md")).findFirst().orElseThrow();
      assertThat(facts).contains("Bằng chứng có sẵn", gate);
      assertThat(tool(c, "get_ticket_docs", Map.of("names", List.of(gate)))).contains("chưa commit): order-service@");
      assertThat(tool(c, "get_ticket_docs", Map.of("names", List.of("evidence/x-gate.md")))).startsWith("ERR");
      assertThat(tool(c, "git_diff", Map.of("repo", "order-service"))).contains("String note");
      String head = dev.view("shop", id).repos().stream().filter(r -> r.repo().equals("order-service")).findFirst()
          .orElseThrow().head();
      assertThat(tool(c, "git_diff", Map.of("repo", "order-service", "commit", head.substring(0, 8)))).doesNotContain("String note");
      assertThat(tool(c, "git_diff", Map.of("repo", "order-service", "commit", "--output=x"))).startsWith("ERR");
      assertThat(tool(c, "git_diff", Map.of("repo", "order-service", "file", "src/main/java/com/shop/order/Extra.java")))
          .contains("class Extra").doesNotContain("String note");
      assertThat(tool(c, "git_diff", Map.of("repo", "order-service", "file", ".env"))).startsWith("ERR");
      assertThat(tool(c, "set_status", Map.of("to", "wait_confirm"))).startsWith("ERR").contains("verify.md");
      // the approved plan cannot be rewritten to make the deviation look planned
      assertThat(tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", "- order-service: Extra.java\n")))
          .startsWith("ERR").contains("đã được PMO chốt");
      tool(c, "write_ticket_doc", Map.of("name", "verify.md", "content", "AC-1 đạt.\n\nKết luận: ĐẠT"));
      assertThat(tool(c, "set_status", Map.of("to", "wait_confirm"))).startsWith("ERR").contains("Extra.java", "OrderService.create");
      tool(c, "write_ticket_doc", Map.of("name", "verify.md", "content", "Lệch phạm vi: Extra.java không thuộc AC nào. Hồi quy: "
          + "OrderService.create đổi chữ ký, OrderController.create chưa cập nhật.\n\nKết luận: KHÔNG ĐẠT"));
      assertThat(tool(c, "set_status", Map.of("to", "implement"))).contains("implement");
      return "Trả về Dev";
    });
    agents.ask("shop", id, "", "Triển khai", false);

    assertThat(fake.calls).hasSize(3);
    assertThat(tasks.detail("shop", id).task().status()).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(tasks.readDoc("shop", id, "verify.md").content()).contains("KHÔNG ĐẠT");
    assertThat(Files.readString(tasks.folder("shop", id).resolve("history.md"))).doesNotContain("→ wait_confirm");
    assertThat(agents.chat("shop", id).messages()).extracting(ChatMessage::mode).containsSubsequence("ask", "ask", "verify");

    // FR-28: the PMO commits by hand in the worktree; the next Dev session is told before it edits anything
    Path wt = Path.of(dev.view("shop", id).repos().get(0).worktree());
    Files.writeString(wt.resolve("PMO.md"), "sửa tay\n");
    git.run(wt, "add", "-A");
    git.run(wt, "commit", "-q", "-m", "NYX-3: PMO sửa tay");
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("Commit PMO tự làm ở order-service", "PMO sửa tay", "KHÔNG ĐẠT");
      assertThat(tool(c, "delete_file", Map.of("repo", "order-service", "path", "src/main/java/com/shop/order/Extra.java")))
          .contains("Đã xoá");
      assertThat(tool(c, "delete_file", Map.of("repo", "order-service", "path", ".env"))).startsWith("ERR").contains("bí mật");
      return "ok";
    });
    agents.ask("shop", id, "", "Sửa theo verify.md", false);
    assertThat(tasks.readDoc("shop", id, "changes.md").content()).contains("PMO sửa tay");
    assertThat(Path.of(dev.view("shop", id).repos().get(0).worktree()).resolve("src/main/java/com/shop/order/Extra.java")).doesNotExist();
    // Dev never commits: its delete stays uncommitted until the PMO's push confirmation makes the ticket's one commit
    RepoView after = dev.view("shop", id).repos().get(0);
    assertThat(after.uncommitted()).contains("src/main/java/com/shop/order/Extra.java");
    assertThat(after.commits()).noneMatch(c -> c.contains("Dev session"));

    // a PMO hand edit next to Dev's edit: both stay uncommitted, nothing is committed for Dev
    Files.writeString(wt.resolve("PMO2.md"), "sửa tay\n");
    fake.scripts.add(c -> {
      tool(c, "write_file", Map.of("repo", "order-service", "path", "src/main/java/com/shop/order/Extra2.java",
          "content", "package com.shop.order;\n\nclass Extra2 {\n}\n"));
      return "ok";
    });
    agents.ask("shop", id, "", "Thêm Extra2", false);
    assertThat(dev.view("shop", id).repos().get(0).uncommitted()).contains("PMO2.md", "src/main/java/com/shop/order/Extra2.java");
  }

  /** CR-05: a ticket that becomes Ready starts Dev by itself; one the PMO starts by hand (manualStart) waits. */
  @Test
  void readyTicketStartsDevUnlessPmoStartsByHand() throws Exception {
    List<String> started = new ArrayList<>();
    String manual = tasks.create("shop", "MAINT", "", "", "Dọn log ở order-service A", false,
        new com.devmap.ticket.DevState.Options(true, false, false, RiskLevel.LIGHT)).task().id();
    String auto = tasks.create("shop", "MAINT", "", "", "Dọn log ở order-service B", false,
        new com.devmap.ticket.DevState.Options(false, false, true, RiskLevel.LIGHT)).task().id();
    for (String id : List.of(manual, auto)) {
      tasks.transition("shop", id, "analysis", Actor.SA);
      tasks.writeDoc("shop", id, "plan.md", "- order-service: Log.java\n", Actor.SA);
      fake.scripts.add(c -> {
        started.add(c.prompt().contains(auto) ? auto : manual);
        assertThat(c.prompt()).contains("api-tests.md", "curl");
        return "ok";
      });
      assertThat(tasks.transition("shop", id, "wait_approval", Actor.SA).status()).isEqualTo(TaskStatus.READY);
    }
    assertThat(started).containsExactly(auto);
    assertThat(tasks.detail("shop", auto).task().status()).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(tasks.detail("shop", manual).task().status()).isEqualTo(TaskStatus.READY);
    assertThat(agents.activity("shop").queueRunning()).isFalse(); // Dev did nothing: passed over, the line ended
  }

  /** AC-04, FR-07, NFR-10: "Dev triển khai" – Dev works Ready MAINT tickets one by one in the PMO's order; every step is logged. */
  @Test
  void queueRunsMaintTicketsInPmoOrder() throws Exception {
    List<String> ids = new ArrayList<>();
    for (String n : List.of("1", "2")) {
      String id = tasks.create("shop", "MAINT", "", "", "Dọn log ở order-service " + n, false, MANUAL).task().id();
      tasks.transition("shop", id, "analysis", Actor.SA);
      tasks.writeDoc("shop", id, "analysis.md", "- AC-1: Given log When dọn Then gọn\n", Actor.SA);
      tasks.writeDoc("shop", id, "plan.md", "- order-service: Maint" + n + ".java\n", Actor.SA);
      tasks.setRisk("shop", id, "LIGHT", "dọn log", Actor.SA);
      assertThat(tasks.transition("shop", id, "wait_approval", Actor.SA).status()).isEqualTo(TaskStatus.READY);
      ids.add(id);
    }
    tasks.reorderQueue("shop", List.of(ids.get(1), ids.get(0))); // the PMO puts the second one first
    List<String> started = new ArrayList<>();
    for (String n : List.of("2", "1")) {
      fake.scripts.add(c -> { // Dev
        started.add(c.prompt().contains(ids.get(1)) ? ids.get(1) : ids.get(0));
        if (n.equals("1")) { // the first ticket of the line already left development when this one starts
          assertThat(tasks.detail("shop", ids.get(1)).task().status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
        }
        tool(c, "write_file", Map.of("repo", "order-service", "path", "src/main/java/com/shop/order/Maint" + n + ".java",
            "content", "package com.shop.order;\n\nclass Maint" + n + " {\n}\n"));
        assertThat(tool(c, "run_quality_gate", Map.of())).contains("ĐẠT").doesNotContain("KHÔNG ĐẠT"); // unit tests in the gate
        assertThat(tool(c, "set_status", Map.of("to", "verify"))).contains("verify");
        return "ok";
      });
      fake.scripts.add(c -> { // SA verification, started by DevMap
        tool(c, "write_ticket_doc", Map.of("name", "verify.md", "content", verifyDoc(c, "Maint" + n + ".java theo plan.")));
        assertThat(tool(c, "set_status", Map.of("to", "wait_confirm"))).contains("wait_confirm");
        return "ok";
      });
    }
    agents.runQueue("shop", true); // the test runner is synchronous: the whole line has run when this returns

    assertThat(started).containsExactly(ids.get(1), ids.get(0));
    assertThat(ids).allSatisfy(id -> assertThat(tasks.detail("shop", id).task().status()).isEqualTo(TaskStatus.WAIT_CONFIRM));
    // both wait for push from the one service repo, nothing committed: the first one's code was set aside (parked) when the second
    // took the repo, and still counts as gated
    assertThat(ids).allSatisfy(id -> assertThat(dev.view("shop", id).repos().get(0).gatePassed()).isTrue());
    assertThat(dev.view("shop", ids.get(1)).repos().get(0).uncommitted()).containsExactly("src/main/java/com/shop/order/Maint2.java");
    assertThat(dev.view("shop", ids.get(0)).repos().get(0).uncommitted()).containsExactly("src/main/java/com/shop/order/Maint1.java");
    assertThat(dev.view("shop", ids.get(0)).repos().get(0).commits()).isEmpty();
    AgentService.Activity a = agents.activity("shop");
    assertThat(a.queueRunning()).isFalse();
    assertThat(a.running()).isEmpty();
    assertThat(a.failed()).isEmpty();
    assertThatThrownBy(() -> agents.runQueue("shop", true)).hasMessageContaining("trống");

    String log = Files.readString(tmp.resolve("data/shop/logs/audit.jsonl"));
    assertThat(log).contains("Dev triển khai hàng đợi", "\"actor\":\"DEV\"", "Công cụ write_file", "\"service\":\"order-service\"",
        "scope + chặn file bí mật", "cổng duyệt PMO", "\"actor\":\"SA\"").doesNotContain("class Maint");
  }

  /**
   * PMO approved: one action and Dev implements from the documents in the service repo itself, after being told which base
   * commits landed since SA analysed; the tab shows who works; SA verifies by itself; open questions reach the PMO.
   */
  @Test
  void approvedTicketImplementsItselfAfterReviewingNewBaseCommits() throws Exception {
    graphs.update("shop", true); // the index SA analysed against
    String id = ticket("NYX-5", "Dọn log ở order-service");
    tasks.setRepos("shop", id, List.of("order-service"), Actor.PMO);
    tasks.writeDoc("shop", id, "summary.md", "# Tóm tắt\n\n## Câu hỏi chờ PMO\n\n1. Giữ log lỗi?\n   (cả log cảnh báo)\n"
        + "2. Bao nhiêu ngày?\n\n## Việc tiếp theo\n- chờ PMO\n", Actor.SA);
    assertThat(agents.activity("shop").questions()).containsEntry(id, 2);
    assertThatThrownBy(() -> agents.implement("shop", id)).hasMessageContaining("PMO đã chốt");
    tasks.transition("shop", id, "analysis", Actor.SA);
    tasks.writeDoc("shop", id, "summary.md", "# Tóm tắt\n\n## Câu hỏi chờ PMO\r\n- (không còn)\r\n", Actor.SA);
    tasks.writeDoc("shop", id, "plan.md", "- order-service: Cleanup.java\n", Actor.SA);
    tasks.setRisk("shop", id, "LIGHT", "dọn code", Actor.SA);
    assertThat(tasks.transition("shop", id, "wait_approval", Actor.SA).status()).isEqualTo(TaskStatus.READY);
    assertThat(agents.activity("shop").questions()).doesNotContainKey(id);
    SampleRepos.commit(repos.resolve("order-service"), "test", Map.of("NEWS.md", "new on test\n")); // after SA's analysis

    fake.scripts.add(c -> { // Dev
      assertThat(c.prompt()).contains(AgentService.IMPLEMENT, "Pull nhánh nền mới nhất vào repo",
          "Nhánh nền có commit mới ở order-service", "NEWS.md", "Rà soát nhánh nền");
      assertThat(agents.activity("shop").working()).containsEntry(id, "DEV");
      assertThat(git.currentBranch(repos.resolve("order-service"))).isEqualTo(tasks.detail("shop", id).task().branch());
      tool(c, "write_file", Map.of("repo", "order-service", "path", "src/main/java/com/shop/order/Cleanup.java",
          "content", "package com.shop.order;\n\nclass Cleanup {\n}\n"));
      tool(c, "run_quality_gate", Map.of());
      assertThat(tool(c, "set_status", Map.of("to", "verify"))).contains("verify");
      return "ok";
    });
    fake.scripts.add(c -> { // SA verification, started by DevMap
      assertThat(agents.activity("shop").working()).containsEntry(id, "VERIFY");
      tool(c, "write_ticket_doc", Map.of("name", "verify.md", "content", verifyDoc(c, "Cleanup.java theo plan.")));
      tool(c, "set_status", Map.of("to", "wait_confirm"));
      return "ok";
    });
    agents.implement("shop", id);

    assertThat(tasks.detail("shop", id).task().status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
    assertThat(repos.resolve("order-service/src/main/java/com/shop/order/Cleanup.java")).exists(); // in the service, not a copy
    assertThat(agents.activity("shop").working()).isEmpty();
  }

  /** A verify.md DevMap accepts (AC-67): every AC links the newest evidence file, the FR-112 sections are there. */
  String verifyDoc(AgentProvider.Call c, String text) {
    String id = c.prompt().replaceAll("(?s).*?· ([A-Z]+-\\d+) ·.*", "$1");
    String ev = tasks.detail("shop", id).docs().stream().filter(d -> d.startsWith("evidence/")).reduce((a, b) -> b).orElse("evidence/x.md");
    return text + "\n\n| AC | test | kết quả | bằng chứng |\n| AC-1 | gate | đạt | " + ev + " |\n\n## Thay đổi ngoài AC\n\nKhông có\n\n"
        + "## Chỗ gọi bị ảnh hưởng đã kiểm\n\nKhông có\n\nKết luận: ĐẠT\n";
  }

  /** FR-45, AC-12, FR-11, AC-03: Done drops the session context; a reopened ticket is answered from documents and must fix analysis. */
  @Test
  void doneDropsSessionContextAndReopenRebuildsFromDocs() throws Exception {
    String id = ticket("NYX-4", "Hoàn tiền một phần ở payment-service");
    tasks.setRepos("shop", id, List.of(), Actor.PMO); // documents only: no worktree in this flow
    fake.scripts.add(c -> {
      tool(c, "write_ticket_doc", Map.of("name", "analysis.md", "content", "- AC-1: hoàn tối đa số đã trả\n\n## Ca kiểm thử\n"
          + "| TC-1 | AC-1 | hoàn đúng bằng số đã trả | biên |\n"));
      tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", "- payment-service: PaymentService.java\n"));
      tool(c, "write_ticket_doc", Map.of("name", "summary.md", "content", "Logic: hoàn tối đa số đã trả."));
      tool(c, "set_status", Map.of("to", "wait_approval"));
      return "ok";
    });
    agents.ask("shop", id, "", "Phân tích", false);
    Path sessionDir = home.resolve("sessions/shop").resolve(id);
    assertThat(sessionDir.resolve("2.log")).exists();
    for (String s : List.of("ready", "implement", "verify", "wait_confirm", "done")) {
      tasks.transition("shop", id, s, s.equals("done") || s.equals("ready") ? Actor.PMO : Actor.SA);
    }
    assertThat(sessionDir).doesNotExist();
    assertThatThrownBy(() -> inputLog(id, 2)).hasMessageContaining("đã đóng");
    assertThat(tasks.folder("shop", id).resolve("analysis.md")).exists();

    tasks.reopen("shop", id, "bug", "Hoàn tiền lần 2 bị trùng", Actor.PMO);
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("REOPEN_BUG", "Logic: hoàn tối đa số đã trả.", "mở lại 1 lần");
      tool(c, "write_ticket_doc", Map.of("name", "plan.md", "content", "- payment-service: PaymentService.java chặn hoàn trùng\n"));
      tool(c, "set_status", Map.of("to", "wait_approval"));
      return "ok";
    });
    agents.ask("shop", id, "", "Vì sao hoàn trùng?", false);
    for (String s : List.of("ready", "implement", "verify")) {
      tasks.transition("shop", id, s, s.equals("ready") ? Actor.PMO : Actor.DEV);
    }
    String proof = tasks.evidence("shop", id, "manual", "Kịch bản kiểm thử tay: hoàn lần 2 bị từ chối");
    fake.scripts.add(c -> {
      tool(c, "write_ticket_doc", Map.of("name", "verify.md", "content", "| AC-1 | tay | đạt | " + proof + " |\n| AC-2 | tay | đạt | "
          + proof + " |\n\n## Thay đổi ngoài AC\n\nKhông có\n\n## Chỗ gọi bị ảnh hưởng đã kiểm\n\nKhông có\n\nKết luận: ĐẠT"));
      assertThat(tool(c, "set_status", Map.of("to", "wait_confirm"))).startsWith("ERR").contains("bài học");
      assertThat(tool(c, "add_lesson", Map.of("text",
          "Hoàn tiền phải idempotent theo mã đơn; test hồi quy hoàn lần 2"))).contains("lessons.md");
      assertThat(tool(c, "set_status", Map.of("to", "wait_confirm"))).startsWith("ERR").contains("BUG-01");
      tool(c, "write_ticket_doc", Map.of("name", "analysis.md",
          "content", "- AC-1: hoàn tối đa số đã trả\n- AC-2 (BUG-01): không hoàn trùng\n"));
      assertThat(tool(c, "set_status", Map.of("to", "wait_confirm"))).contains("wait_confirm");
      return "ok";
    });
    agents.ask("shop", id, "sa", "Kiểm chứng", false);
    assertThat(tasks.detail("shop", id).task().status()).isEqualTo(TaskStatus.WAIT_CONFIRM);
  }

  /** FR-10: "Báo bug" starts SA by itself; the report and SA's session show in the chat. Refused while a session still runs. */
  /** D-68: PMO sends an in_dev ticket back to SA; SA starts by itself on a new plan, refused while an agent runs. */
  @Test
  void reanalysisAfterApprovalStartsSa() {
    String id = ticket("NYX-7", "Outbox");
    tasks.setRepos("shop", id, List.of(), Actor.PMO);
    tasks.transition("shop", id, "analysis", Actor.SA);
    tasks.transition("shop", id, "wait_approval", Actor.SA);
    tasks.writeDoc("shop", id, "plan.md", "# Plan v1", Actor.SA);
    tasks.transition("shop", id, "ready", Actor.PMO);
    tasks.transition("shop", id, "implement", Actor.DEV);
    fake.scripts.add(c -> {
      assertThatThrownBy(() -> agents.transition("shop", id, "analysis")).hasMessageContaining("đang chạy");
      return "ok";
    });
    agents.ask("shop", id, "sa", "Còn việc gì?", false);
    int before = fake.calls.size();

    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("PMO yêu cầu phân tích lại", "ghi plan.md bản mới");
      return "Đang ghi plan mới";
    });
    assertThat(agents.transition("shop", id, "analysis").status()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(fake.calls).hasSize(before + 1);
    assertThat(agents.chat("shop", id).messages()).last().satisfies(m -> assertThat(m.from()).isEqualTo("SA"));
  }

  /** FEAT-005 / CR-04 group B: "Không chốt" needs feedback; SA runs on it at once. */
  @Test
  void reanalysisBeforeApprovalStartsSa() {
    String id = ticket("NYX-8", "Trigger");
    tasks.transition("shop", id, "analysis", Actor.SA);
    tasks.transition("shop", id, "wait_approval", Actor.SA);
    int before = fake.calls.size();
    fake.scripts.add(c -> {
      assertThat(c.prompt()).contains("phương án chưa được chốt");
      return "Đang xem lại";
    });
    assertThatThrownBy(() -> agents.transition("shop", id, "analysis")).hasMessageContaining("góp ý");
    assertThat(agents.reject("shop", id, "Chưa tính phí hoàn, xem lại phương án").status()).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(fake.calls).hasSize(before + 1);
    assertThat(fake.calls.get(before).prompt()).contains("Chưa tính phí hoàn");
    assertThat(agents.chat("shop", id).messages()).last().satisfies(m -> assertThat(m.text()).isEqualTo("Đang xem lại"));
  }

  @Test
  void unknownSessionTokenIsRejected() {
    JsonNode req = JSON.valueToTree(Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/list"));
    assertThatThrownBy(() -> mcp.handle("nope", req)).isInstanceOf(java.util.NoSuchElementException.class);
    assertThatThrownBy(() -> mcp.handle(null, req)).isInstanceOf(java.util.NoSuchElementException.class);
  }

  /** The fake values in the sample repos' .env files. */
  private List<String> envValues() throws Exception {
    List<String> out = new ArrayList<>();
    try (Stream<Path> files = Files.walk(Path.of("samples/shop"))) {
      for (Path f : files.filter(p -> p.getFileName().toString().equals(".env")).toList()) {
        Files.readAllLines(f).stream().filter(l -> l.contains("=") && !l.startsWith("#"))
            .map(l -> l.substring(l.indexOf('=') + 1).strip()).filter(v -> v.length() > 6).forEach(out::add);
      }
    }
    return out;
  }
}
