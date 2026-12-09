package com.devmap.web;

import com.devmap.config.JiraConfig;
import com.devmap.jira.JiraConfigService;
import com.devmap.jira.JiraDraftBuilder.Item;
import com.devmap.jira.JiraPushService;
import com.devmap.ticket.TaskService.Actor;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** PROMPT_JIRA: the Jira tab of a project and the Jira cards of a ticket room. Calls come from the PMO's browser (Actor.PMO). */
@RestController
@RequestMapping("/api/projects/{project}")
public class JiraController {

  public record TokenRequest(String user, String token) {
  }

  public record CheckRequest(String url, String user, String token) {
  }

  public record PushRequest(List<Item> items) {
  }

  public record UpdateRequest(List<String> selected, Map<String, String> choices) {
  }

  public record Week(String label, List<String> problems) {
  }

  private final JiraConfigService configs;
  private final JiraPushService push;

  public JiraController(JiraConfigService configs, JiraPushService push) {
    this.configs = configs;
    this.push = push;
  }

  @GetMapping("/jira")
  public JiraConfigService.Status status(@PathVariable String project) {
    return configs.status(project);
  }

  @PutMapping("/jira")
  public JiraConfigService.Status save(@PathVariable String project, @RequestBody JiraConfig body) {
    configs.save(project, body);
    return configs.status(project);
  }

  @PostMapping("/jira/token")
  public JiraConfigService.Status saveToken(@PathVariable String project, @RequestBody TokenRequest body) {
    configs.saveToken(project, body.user(), body.token());
    return configs.status(project);
  }

  @DeleteMapping("/jira/token")
  public JiraConfigService.Status removeToken(@PathVariable String project) {
    configs.removeToken(project);
    return configs.status(project);
  }

  @PostMapping("/jira/check")
  public JiraConfigService.Check check(@PathVariable String project, @RequestBody CheckRequest body) {
    return configs.check(project, body.url(), body.user(), body.token());
  }

  /** The form's URL and type, saved or not. */
  @PostMapping("/jira/projects")
  public List<JiraConfigService.Allowed> projects(@PathVariable String project, @RequestBody JiraConfig form) {
    return configs.projectList(project, form);
  }

  @PostMapping("/jira/meta")
  public JiraConfigService.Status refreshMeta(@PathVariable String project, @RequestBody JiraConfig form) {
    configs.refreshMeta(project, form);
    JiraConfigService.Status s = configs.status(project);
    return new JiraConfigService.Status(s.config(), s.token(), s.user(), s.meta(), configs.problems(form, s.meta()));
  }

  @PostMapping("/jira/test-push")
  public JiraConfigService.TestIssue testPush(@PathVariable String project) {
    return push.testPush(project);
  }

  /** FR-186: preview of the week label for this week, and why a format is refused. */
  @GetMapping("/jira/week")
  public Week week(@RequestParam String format) {
    JiraConfig.WeekLabel w = new JiraConfig.WeekLabel(true, format, null, null);
    return new Week(w.label(LocalDate.now()), w.problems());
  }

  @GetMapping("/tasks/{id}/jira")
  public JiraPushService.Card card(@PathVariable String project, @PathVariable String id) {
    return push.card(project, id);
  }

  @PostMapping("/tasks/{id}/jira/push")
  public JiraPushService.Result push(@PathVariable String project, @PathVariable String id, @RequestBody PushRequest body) {
    return push.push(project, id, body.items(), Actor.PMO);
  }

  @PostMapping("/tasks/{id}/jira/update")
  public JiraPushService.Result update(@PathVariable String project, @PathVariable String id, @RequestBody UpdateRequest body) {
    return push.update(project, id, body.selected(), body.choices(), Actor.PMO);
  }

  @PostMapping("/tasks/{id}/jira/skip")
  public JiraPushService.Card skip(@PathVariable String project, @PathVariable String id) {
    push.skip(project, id, Actor.PMO);
    return push.card(project, id);
  }

  @PostMapping("/tasks/{id}/jira/mute")
  public JiraPushService.Card mute(@PathVariable String project, @PathVariable String id) {
    push.mute(project, id, Actor.PMO);
    return push.card(project, id);
  }

  @PostMapping("/tasks/{id}/jira/reopen")
  public JiraPushService.Card reopen(@PathVariable String project, @PathVariable String id) {
    push.reopen(project, id, Actor.PMO);
    return push.card(project, id);
  }

  @PostMapping("/tasks/{id}/jira/redraft")
  public JiraPushService.Card redraft(@PathVariable String project, @PathVariable String id) {
    push.redraft(project, id);
    return push.card(project, id);
  }

  @PostMapping("/tasks/{id}/jira/retry")
  public JiraPushService.Card retry(@PathVariable String project, @PathVariable String id) {
    push.retry(project, id);
    return push.card(project, id);
  }
}
