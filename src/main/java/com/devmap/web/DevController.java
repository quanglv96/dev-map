package com.devmap.web;

import com.devmap.agent.AgentService;
import com.devmap.orchestration.Orchestrator;
import com.devmap.proposal.ProposalService;
import com.devmap.sync.SyncService;
import com.devmap.rule.QualityGate;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TicketGitService;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Dev side of a ticket: checkout, quality gate, the one commit and push. Calls come from the PMO's browser, so they act as the PMO. */
@RestController
@RequestMapping("/api/projects/{project}/tasks/{id}")
public class DevController {

  /** agent: approved on the room card, the agent goes on; false when the PMO waives the gate right after. */
  public record ApproveRequest(String repo, List<String> files, boolean agent) {
  }

  public record DirectRequest(boolean direct) {
  }

  /** kind: a key of TicketGitService.WAIVE (BR-28); reason: more words, required for "other". */
  public record WaiveRequest(String kind, String reason) {
  }

  private final TicketGitService dev;
  private final TaskService tasks;
  private final SyncService sync;
  private final AgentService agents;
  private final Orchestrator orchestrator;
  private final ProposalService proposals;

  public DevController(TicketGitService dev, TaskService tasks, SyncService sync, AgentService agents, Orchestrator orchestrator,
      ProposalService proposals) {
    this.proposals = proposals;
    this.orchestrator = orchestrator;
    this.dev = dev;
    this.tasks = tasks;
    this.sync = sync;
    this.agents = agents;
  }

  @PutMapping("/repos")
  public Task repos(@PathVariable String project, @PathVariable String id, @RequestBody List<String> repos) {
    return tasks.setRepos(project, id, repos, Actor.PMO);
  }

  @GetMapping("/dev")
  public TicketGitService.View view(@PathVariable String project, @PathVariable String id) {
    return dev.view(project, id);
  }

  @PutMapping("/dev/direct")
  public TicketGitService.View direct(@PathVariable String project, @PathVariable String id, @RequestBody DirectRequest req) {
    return dev.setDirect(project, id, req.direct(), Actor.PMO);
  }

  @PostMapping("/dev/start")
  public TicketGitService.View start(@PathVariable String project, @PathVariable String id) {
    return dev.start(project, id, Actor.PMO);
  }

  @GetMapping("/dev/diff")
  public Map<String, String> diff(@PathVariable String project, @PathVariable String id, @RequestParam String repo) {
    return Map.of("diff", dev.diff(project, id, repo));
  }

  @GetMapping("/dev/scope")
  public TicketGitService.ScopeCheck scope(@PathVariable String project, @PathVariable String id, @RequestParam String repo) {
    return dev.checkScope(project, id, repo);
  }

  @PostMapping("/dev/approve")
  public TicketGitService.ScopeCheck approve(@PathVariable String project, @PathVariable String id, @RequestBody ApproveRequest req) {
    List<String> files = req.files() == null ? List.of() : req.files();
    TicketGitService.ScopeCheck check = dev.approve(project, id, req.repo(), files, Actor.PMO);
    if (req.agent()) {
      agents.continueAfterApproval(project, id, req.repo(), files);
    }
    return check;
  }

  /** Every file that waits, in one click (the card of the ticket). */
  @PostMapping("/dev/approve-all")
  public com.devmap.ticket.Task approveAll(@PathVariable String project, @PathVariable String id) {
    return agents.approveScope(project, id);
  }

  @PostMapping("/dev/gate")
  public List<QualityGate.Result> gate(@PathVariable String project, @PathVariable String id) {
    return dev.gate(project, id, Actor.PMO);
  }

  /** D-65: PMO vouches for the current code instead of the gate; SA verification starts as it does after Dev hands over. */
  @PostMapping("/dev/waive-gate")
  public void waiveGate(@PathVariable String project, @PathVariable String id, @RequestBody WaiveRequest req) {
    String why = dev.waiveGate(project, id, req.kind(), req.reason(), Actor.PMO);
    proposals.gateWaived(project, id, why);
    agents.ask(project, id, "sa", "PMO đã bỏ qua quality gate, lý do: " + why
        + ". Kiểm chứng ticket; phần gate không chạy được thì đối chiếu với lý do này.", false);
  }

  @PostMapping("/dev/push")
  public TicketGitService.View push(@PathVariable String project, @PathVariable String id,
      @RequestParam(defaultValue = "false") boolean zonesSeen) {
    return orchestrator.confirmPush(project, id, zonesSeen);
  }

  /** FR-55: what the handoff will commit and push, for the confirmation card. */
  @GetMapping("/dev/handoff")
  public List<TicketGitService.HandoffRepo> handoffPlan(@PathVariable String project, @PathVariable String id) {
    return dev.handoffPlan(project, id);
  }

  /** FR-55: the PMO confirmed the push; WIP commit, push the ticket branches, record the handoff. */
  @PostMapping("/dev/handoff")
  public List<Task.Handoff.Repo> handoff(@PathVariable String project, @PathVariable String id) {
    return dev.handoff(project, id, sync.machine(), Actor.PMO);
  }

  /** FR-55 on the other machine: continue from the handed-over commits. */
  @PostMapping("/dev/resume")
  public TicketGitService.View resume(@PathVariable String project, @PathVariable String id) {
    return dev.resume(project, id, sync.machine(), Actor.PMO);
  }
}
