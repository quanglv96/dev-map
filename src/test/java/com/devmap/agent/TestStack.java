package com.devmap.agent;

import com.devmap.SampleRepos;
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
import com.devmap.orchestration.EventRepository;
import com.devmap.orchestration.Orchestrator;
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
import com.devmap.ticket.RequestCleaner;
import com.devmap.ticket.TaskChanged;
import com.devmap.ticket.TaskRepository;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TicketGitService;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.springframework.mock.env.MockEnvironment;

/**
 * The real ticket, room, agent and orchestration services over samples/shop with a scripted agent (no LLM), for tests outside this
 * package (Telegram). Same wiring as RoomFlowTest; everything runs in the calling thread. extra: more event listeners.
 */
public final class TestStack {

  public final ProjectService projects;
  public final TaskService tasks;
  public final TicketGitService dev;
  public final AgentService agents;
  public final ProposalService proposals;
  public final Orchestrator orchestrator;
  public final RoomService room;
  public final SecretMasker masker = new SecretMasker();
  public final List<AgentProvider.Call> calls = new ArrayList<>();
  public final List<Consumer<Object>> extra = new ArrayList<>();
  public final Path home;
  /** Set by {@link #connect}. */
  public com.devmap.view.TicketViews views;
  public com.devmap.view.TicketGuard guard;

  public TestStack(Path tmp) throws Exception {
    GitService git = new GitService();
    Path repos = SampleRepos.create(tmp.resolve("repos"));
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
    TaskRepository taskRepo = new TaskRepository();
    AuditLog audit = new AuditLog(masker);
    Orchestrator[] sync = new Orchestrator[1];
    AgentService[] agent = new AgentService[1];
    org.springframework.context.ApplicationEventPublisher publish = e -> {
      if (e instanceof AuditLog.Event a) {
        audit.on(a);
      }
      if (agent[0] != null && e instanceof TaskChanged tc) {
        agent[0].onTaskChanged(tc);
      }
      if (sync[0] != null && e instanceof TaskChanged tc) {
        sync[0].onTaskChanged(tc);
      }
      if (sync[0] != null && e instanceof AgentService.SessionEnded se) {
        sync[0].onSessionEnded(se);
      }
      if (sync[0] != null && e instanceof ProposalService.Created pc) {
        sync[0].onProposal(pc);
      }
      if (sync[0] != null && e instanceof TaskService.Asked a) {
        sync[0].onAsked(a);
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
      extra.forEach(x -> x.accept(e));
    };
    tasks = new TaskService(projects, taskRepo, masker, new RequestCleaner(), publish, git);
    RuleService rules = new RuleService(projects, new RuleRepository(), new QualityGate());
    Rules def = rules.projectDefault("shop");
    rules.saveDefault("shop", new Rules("maven", def.git(), new Rules.Quality(false, true, List.of("git status"), true, "java -version",
        false, "", 2), def.scope()));
    dev = new TicketGitService(tasks, taskRepo, git, rules, publish);
    SourceIndexer indexer = new SourceIndexer();
    GraphService graphs = new GraphService(projects, git, new GraphRepository(), indexer, masker, tasks, e -> { });
    proposals = new ProposalService(tasks, new ProposalRepository(), masker, projects, publish);
    AgentPlugins plugins = new AgentPlugins(String.join(",", AgentPlugins.ALL), String.join(",", AgentPlugins.ALL));
    AgentTools tools = new AgentTools(tasks, dev, graphs, git, projects, rules, masker, new VerifyFacts(dev, graphs, git, indexer),
        proposals, plugins, new JavaLsp(List.of(), home, 1));
    ContextBuilder context = new ContextBuilder(tasks, graphs, new ConventionService(projects, new RuleRepository(), git, masker), rules,
        projects, new RequestCleaner(), masker, dev, plugins);
    AgentProvider provider = (call, sink) -> {
      calls.add(call);
      return new AgentProvider.Result(true, "ok", AgentProvider.Usage.ZERO);
    };
    agents = new AgentService(tasks, dev, graphs, git, projects, context, tools, provider, new ChatRepository(), masker, publish,
        new MockEnvironment(), home, Runnable::run);
    agent[0] = agents;
    orchestrator = new Orchestrator(tasks, proposals, agents, dev, projects, new EventRepository(), Runnable::run);
    sync[0] = orchestrator;
    room = new RoomService(tasks, agents, orchestrator, proposals, new RoomRouter(), new BugCaseGuesser(tasks, dev), projects, dev);
  }

  /** The ticket summaries and the action guard, over the test's own idea of who holds the data. */
  public void connect(com.devmap.sync.SyncService machine) {
    views = new com.devmap.view.TicketViews(tasks, agents, orchestrator, dev, proposals, projects, machine, e -> { });
    guard = new com.devmap.view.TicketGuard(views, dev);
  }
}
