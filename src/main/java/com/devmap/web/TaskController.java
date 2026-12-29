package com.devmap.web;

import com.devmap.agent.AgentService;
import com.devmap.agent.ChatMessage;
import com.devmap.jira.JiraPushService;
import com.devmap.orchestration.Orchestrator;
import com.devmap.ticket.DevState;
import com.devmap.ticket.Level;
import com.devmap.ticket.OutputService;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TicketGitService;
import com.devmap.view.TicketViews;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Ticket API. Every call here comes from the PMO's browser, so it acts as {@link Actor#PMO}. */
@RestController
@RequestMapping("/api")
public class TaskController {

  /** analyze: send SA to analyse the new ticket right away (the form ticks it by default; scripts opt in). */
  /** CR-05: branch "direct" = code on the base branch; risk null/blank = SA proposes; autoRun false = PMO starts Dev by hand.
   * jiraProject / jiraParent: Jira project and existing parent issue of this ticket (blank = config's project, no parent).
   * jiraTask false = no Jira issue for this ticket (starts skipped); null/true = default, Jira as configured. */
  public record CreateTaskRequest(String type, String code, String title, String request, Boolean analyze, String branch,
      String risk, Boolean autoRun, Boolean pmoTest, Boolean apiTest, String jiraProject, String jiraParent, Boolean jiraTask) {
  }

  public record TransitionRequest(String to) {
  }

  public record DocRequest(String content) {
  }

  public record CancelRequest(String reason) {
  }

  /** keepQuestions: true keeps the open questions, false closes them, null = there are none or the PMO was not asked yet. */
  public record ForceStatusRequest(String to, String reason, Boolean keepQuestions) {
  }

  public record ReopenRequest(String kind, String description) {
  }

  public record FeedbackRequest(String feedback) {
  }

  public record RiskRequest(String level) {
  }

  /** reasons: codes of TaskService.VERBOSE; location, note: free text, optional (note required for "other" alone). */
  public record VerboseRequest(List<String> reasons, String location, String note) {
  }

  public record FlagRequest(String flag) {
  }

  public record StepRequest(String step) {
  }

  public record DependsRequest(List<String> tasks) {
  }

  private final TaskService tasks;
  private final TicketGitService dev;
  private final AgentService agents;
  private final Orchestrator sync;
  private final JiraPushService jiraPush;
  private final TicketViews views;
  private final OutputService outputs;

  public TaskController(TaskService tasks, TicketGitService dev, AgentService agents, Orchestrator sync, JiraPushService jiraPush,
      TicketViews views, OutputService outputs) {
    this.outputs = outputs;
    this.views = views;
    this.dev = dev;
    this.tasks = tasks;
    this.agents = agents;
    this.sync = sync;
    this.jiraPush = jiraPush;
  }

  @GetMapping("/overview")
  public List<TaskService.ProjectOverview> overview() {
    return views.overview();
  }

  @GetMapping("/projects/{project}/tasks")
  public List<Task> list(@PathVariable String project) {
    return tasks.list(project);
  }

  @PostMapping("/projects/{project}/tasks")
  @ResponseStatus(HttpStatus.CREATED)
  public TaskService.Created create(@PathVariable String project, @RequestBody CreateTaskRequest req) {
    Level level = req.risk() == null || req.risk().isBlank() ? null : Level.parse(req.risk());
    DevState.Options options = new DevState.Options(Boolean.FALSE.equals(req.autoRun()), Boolean.TRUE.equals(req.pmoTest()),
        Boolean.TRUE.equals(req.apiTest()), level == null ? null : level.risk());
    String[] jira = JiraPushService.checkTarget(req.jiraProject(), req.jiraParent());
    TaskService.Created created = tasks.create(project, req.type(), req.code(), req.title(), req.request(),
        "direct".equals(req.branch()), options, level);
    jiraPush.setTarget(project, created.task().id(), jira, !Boolean.FALSE.equals(req.jiraTask()));
    if (Boolean.TRUE.equals(req.analyze())) {
      agents.analyzeNew(project, created.task().id());
    }
    return created;
  }

  @GetMapping("/projects/{project}/tasks/{id}")
  public TaskService.Detail detail(@PathVariable String project, @PathVariable String id) {
    return tasks.detail(project, id);
  }

  @PostMapping("/projects/{project}/tasks/{id}/transition")
  public Task transition(@PathVariable String project, @PathVariable String id, @RequestBody TransitionRequest req) {
    return sync.transition(project, id, req.to());
  }

  @PostMapping("/projects/{project}/tasks/{id}/cancel")
  public Task cancel(@PathVariable String project, @PathVariable String id, @RequestBody CancelRequest req) {
    return agents.cancel(project, id, req.reason());
  }

  /** BR-42: the documents of a ticket without code. */
  @GetMapping("/projects/{project}/tasks/{id}/outputs")
  public List<OutputService.Output> outputs(@PathVariable String project, @PathVariable String id) {
    return outputs.list(project, id);
  }

  /** version 0 or none = the newest. */
  @GetMapping("/projects/{project}/tasks/{id}/outputs/{name}")
  public OutputService.Text output(@PathVariable String project, @PathVariable String id, @PathVariable String name,
      @RequestParam(defaultValue = "0") int version) {
    return outputs.read(project, id, name, version);
  }

  /** CR-04 group H: pause, resume, restore a cancelled ticket. */
  @PostMapping("/projects/{project}/tasks/{id}/pause")
  public Task pause(@PathVariable String project, @PathVariable String id) {
    return agents.pause(project, id);
  }

  @PostMapping("/projects/{project}/tasks/{id}/resume")
  public Task resume(@PathVariable String project, @PathVariable String id) {
    return agents.resume(project, id);
  }

  /** BR-17 "Phân tích" of a ticket nobody started yet. */
  @PostMapping("/projects/{project}/tasks/{id}/analyze")
  public ChatMessage analyze(@PathVariable String project, @PathVariable String id) {
    return agents.analyzeNew(project, id);
  }

  /** BR-18 "Chạy tiếp" of a ticket that stands still: the agent of its step starts again. */
  @PostMapping("/projects/{project}/tasks/{id}/continue")
  public Task goOn(@PathVariable String project, @PathVariable String id) {
    return agents.continueWork(project, id);
  }

  @PostMapping("/projects/{project}/tasks/{id}/restore")
  public Task restore(@PathVariable String project, @PathVariable String id) {
    return agents.restore(project, id);
  }

  /** CR-04 group B: "Không chốt" / "Không đồng ý" with feedback (FR-106, FR-124); reroute = "Đổi" the guessed route. */
  @PostMapping("/projects/{project}/tasks/{id}/reject")
  public Task reject(@PathVariable String project, @PathVariable String id, @RequestBody FeedbackRequest req) {
    return agents.reject(project, id, req.feedback());
  }

  /** FR-248 "Code rườm rà": back to IMPLEMENT, the simplify step runs on these reasons. */
  @PostMapping("/projects/{project}/tasks/{id}/verbose")
  public Task verbose(@PathVariable String project, @PathVariable String id, @RequestBody VerboseRequest req) {
    return agents.verbose(project, id, req.reasons(), req.location(), req.note());
  }

  @PostMapping("/projects/{project}/tasks/{id}/reroute")
  public Task reroute(@PathVariable String project, @PathVariable String id) {
    return agents.reroute(project, id);
  }

  /** FR-102 / BR-36: the PMO changes the level at any time: LIGHT, STANDARD, DEEP, or ASK, DOC, SCAN for work without code. */
  @PostMapping("/projects/{project}/tasks/{id}/risk")
  public Task risk(@PathVariable String project, @PathVariable String id, @RequestBody RiskRequest req) {
    return agents.setLevel(project, id, req.level());
  }

  /** FR-108: the PMO clears a blocking flag ("Thử lại", "Bỏ phụ thuộc", "để Dev thử lại"); the ticket goes on where it stopped. */
  @PostMapping("/projects/{project}/tasks/{id}/flags/clear")
  public Task clearFlag(@PathVariable String project, @PathVariable String id, @RequestBody FlagRequest req) {
    return agents.clearFlag(project, id, req.flag());
  }

  /** AC-58 "Bỏ qua bước này" while the test environment is down. */
  @PostMapping("/projects/{project}/tasks/{id}/skip-step")
  public Task skipStep(@PathVariable String project, @PathVariable String id, @RequestBody StepRequest req) {
    return agents.skipStep(project, id, req.step());
  }

  @PutMapping("/projects/{project}/tasks/{id}/depends-on")
  public Task dependsOn(@PathVariable String project, @PathVariable String id, @RequestBody DependsRequest req) {
    return tasks.dependsOn(project, id, req.tasks(), Actor.PMO);
  }

  @PostMapping("/projects/{project}/tasks/{id}/status")
  public Task forceStatus(@PathVariable String project, @PathVariable String id, @RequestBody ForceStatusRequest req) {
    return agents.forceStatus(project, id, req.to(), req.reason(), req.keepQuestions());
  }

  /** BR-12: what the confirmation of "Kết thúc task" / "Huỷ" says: open questions, uncommitted files per repo, the gate. */
  @GetMapping("/projects/{project}/tasks/{id}/close-check")
  public AgentService.CloseCheck closeCheck(@PathVariable String project, @PathVariable String id) {
    return agents.closeCheck(project, id);
  }

  /** BR-13: uncommitted code closed tickets left in the project's repos. */
  @GetMapping("/projects/{project}/left-code")
  public List<TicketGitService.LeftCode> leftCode(@PathVariable String project) {
    return dev.leftCode(project);
  }

  /** PMO "Kết thúc task": Done with a reason, then SA reads the code and leaves suggestions. */
  @PostMapping("/projects/{project}/tasks/{id}/finish")
  public Task finish(@PathVariable String project, @PathVariable String id, @RequestBody ForceStatusRequest req) {
    return agents.finish(project, id, req.reason());
  }

  @PostMapping("/projects/{project}/tasks/{id}/reopen")
  public Task reopen(@PathVariable String project, @PathVariable String id, @RequestBody ReopenRequest req) {
    return sync.reportAfterDeploy(project, id, req.kind(), req.description());
  }

  @GetMapping("/projects/{project}/tasks/{id}/doc")
  public TaskService.Doc doc(@PathVariable String project, @PathVariable String id, @RequestParam String name) {
    return tasks.readDoc(project, id, name);
  }

  @PutMapping("/projects/{project}/tasks/{id}/doc")
  public TaskService.Doc writeDoc(@PathVariable String project, @PathVariable String id, @RequestParam String name,
      @RequestBody DocRequest req) {
    return tasks.writeDoc(project, id, name, req.content(), Actor.PMO);
  }

  @GetMapping("/projects/{project}/tasks/{id}/doc/version")
  public Map<String, String> version(@PathVariable String project, @PathVariable String id, @RequestParam String name,
      @RequestParam int n) {
    return Map.of("content", tasks.version(project, id, name, n));
  }

  @GetMapping("/projects/{project}/tasks/{id}/doc/diff")
  public Map<String, String> diff(@PathVariable String project, @PathVariable String id, @RequestParam String name,
      @RequestParam int from, @RequestParam int to) {
    return Map.of("diff", tasks.diff(project, id, name, from, to));
  }

  /** FR-114: the project's lessons.md. */
  @GetMapping("/projects/{project}/lessons")
  public Map<String, String> lessons(@PathVariable String project) {
    return Map.of("content", tasks.lessons(project));
  }

  /** FR-115: quality of the project in a month (yyyy-MM). */
  @GetMapping("/projects/{project}/quality")
  public TaskService.Quality quality(@PathVariable String project, @RequestParam String month) {
    if (!month.matches("\\d{4}-\\d{2}")) {
      throw new IllegalArgumentException("month phải dạng yyyy-MM");
    }
    return tasks.quality(project, month);
  }

  @GetMapping("/projects/{project}/queue")
  public List<Task> queue(@PathVariable String project) {
    return tasks.queue(project);
  }

  @PutMapping("/projects/{project}/queue")
  public List<Task> reorder(@PathVariable String project, @RequestBody List<String> order) {
    return tasks.reorderQueue(project, order);
  }
}
