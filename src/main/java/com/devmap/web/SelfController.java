package com.devmap.web;

import com.devmap.config.Project;
import com.devmap.config.SelfConfig;
import com.devmap.self.SelfService;
import com.devmap.ticket.Task;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The tab "devmap tự phát triển" and the button "Báo lỗi devmap". Every call is a click of the PMO. */
@RestController
@RequestMapping("/api/self")
public class SelfController {

  public record RegisterRequest(String dataRoot, String source, String baseBranch) {
  }

  private final SelfService self;

  public SelfController(SelfService self) {
    this.self = self;
  }

  @GetMapping
  public SelfService.Overview overview() {
    return self.overview();
  }

  @PostMapping("/register")
  @ResponseStatus(HttpStatus.CREATED)
  public Project register(@RequestBody RegisterRequest req) {
    return self.register(req.dataRoot(), req.source(), req.baseBranch());
  }

  @PutMapping("/cost-limit")
  public SelfConfig costLimit(@RequestBody Map<String, Double> req) {
    return self.setCostLimit(req.getOrDefault("usd", 0.0));
  }

  @PostMapping("/ignore")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void ignore(@RequestBody Map<String, String> req) {
    self.ignore(req.get("key"));
  }

  @PostMapping("/report/preview")
  public SelfService.Draft preview(@RequestBody SelfService.ReportRequest req) {
    return self.preview(req);
  }

  @PostMapping("/report")
  @ResponseStatus(HttpStatus.CREATED)
  public Map<String, String> report(@RequestBody SelfService.CreateRequest req) {
    Task t = self.create(req);
    return Map.of("project", self.overview().project(), "id", t.id());
  }

  @DeleteMapping("/blocked/{project}/{id}")
  public Task unblock(@PathVariable String project, @PathVariable String id) {
    return self.unblock(project, id);
  }

  /** 204 for a ticket that is not DevMap's own. */
  @GetMapping("/review/{project}/{id}")
  public ResponseEntity<SelfService.Review> review(@PathVariable String project, @PathVariable String id) {
    SelfService.Review r = self.review(project, id);
    return r == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(r);
  }
}
