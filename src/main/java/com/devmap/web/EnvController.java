package com.devmap.web;

import com.devmap.env.EnvService;
import com.devmap.ticket.Task;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** BR-31: the environment card of a ticket. Values of variables come in here and go to the key store; nothing returns them. */
@RestController
@RequestMapping("/api/projects/{project}/tasks/{id}/env")
public class EnvController {

  private final EnvService env;

  public EnvController(EnvService env) {
    this.env = env;
  }

  @GetMapping
  public EnvService.Card card(@PathVariable String project, @PathVariable String id) {
    return env.card(project, id);
  }

  @PostMapping("/install")
  public EnvService.Card install(@PathVariable String project, @PathVariable String id, @RequestBody EnvService.Approval approval) {
    return env.install(project, id, approval);
  }

  @PostMapping("/recheck")
  public EnvService.Card recheck(@PathVariable String project, @PathVariable String id) {
    return env.recheck(project, id);
  }

  @PostMapping("/skip")
  public Task skip(@PathVariable String project, @PathVariable String id) {
    return env.skip(project, id);
  }
}
