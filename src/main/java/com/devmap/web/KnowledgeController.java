package com.devmap.web;

import com.devmap.agent.AgentService;
import com.devmap.knowledge.KnowledgeService;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** BR-43 → BR-45: what was scanned, the project's documents, the proposed changes. */
@RestController
@RequestMapping("/api/projects/{project}")
public class KnowledgeController {

  public record DecideRequest(String action) {
  }

  public record ExportRequest(String repo) {
  }

  private final KnowledgeService knowledge;
  private final AgentService agents;

  public KnowledgeController(KnowledgeService knowledge, AgentService agents) {
    this.knowledge = knowledge;
    this.agents = agents;
  }

  @GetMapping("/knowledge")
  public KnowledgeService.Overview overview(@PathVariable String project) {
    return knowledge.overview(project);
  }

  @GetMapping("/knowledge/docs/{name}")
  public Map<String, String> doc(@PathVariable String project, @PathVariable String name) {
    return Map.of("name", name, "content", knowledge.doc(project, name));
  }

  /** Làm / Để sau / Bỏ. "Làm" makes the ticket and lets SA start on it, like a ticket the PMO creates. */
  @PostMapping("/knowledge/suggestions/{id}")
  public KnowledgeService.Taken decide(@PathVariable String project, @PathVariable String id, @RequestBody DecideRequest req) {
    KnowledgeService.Taken taken = knowledge.decide(project, id, req.action());
    if (taken.fresh()) {
      agents.analyzeNew(project, taken.task().id());
    }
    return taken;
  }

  @PostMapping("/tasks/{id}/outputs/{name}/export")
  public KnowledgeService.Exported export(@PathVariable String project, @PathVariable String id, @PathVariable String name,
      @RequestBody ExportRequest req) {
    return knowledge.export(project, id, name, req.repo());
  }
}
