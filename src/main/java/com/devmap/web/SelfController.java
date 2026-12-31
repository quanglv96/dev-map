package com.devmap.web;

import com.devmap.config.Project;
import com.devmap.config.SelfConfig;
import com.devmap.config.Trial;
import com.devmap.self.BrdService;
import com.devmap.self.SelfService;
import com.devmap.self.TrialService;
import com.devmap.self.UpdateService;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The tab "devmap tự phát triển" and the button "Báo lỗi devmap". Every call is a click of the PMO. */
@RestController
@RequestMapping("/api/self")
public class SelfController {

  public record RegisterRequest(String dataRoot, String source, String baseBranch) {
  }

  private final SelfService self;
  private final UpdateService updates;
  private final BrdService brd;

  public SelfController(SelfService self, UpdateService updates, BrdService brd) {
    this.brd = brd;
    this.self = self;
    this.updates = updates;
  }

  public record UpdateRequest(String version, boolean whenIdle, boolean dataLossSeen) {
  }

  public record TrialRequest(String version, boolean realAgent) {
  }

  @GetMapping("/brd")
  public BrdService.Overview brd() {
    return brd.overview(false);
  }

  @PostMapping("/brd/refresh")
  public BrdService.Overview refreshBrd() {
    return brd.overview(true);
  }

  /** SD-12: costs tokens, only on the PMO's click. */
  @PostMapping("/brd/review")
  public Task reviewBrd() {
    return brd.review();
  }

  /** note: how the PMO checked it. */
  @PostMapping("/brd/{code}/confirm")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void confirmBrd(@PathVariable String code, @RequestBody Map<String, String> req) {
    brd.confirm(code, req.get("note"));
  }

  @DeleteMapping("/brd/{code}/confirm")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void unconfirmBrd(@PathVariable String code) {
    brd.unconfirm(code);
  }

  /** how: code | brd | test (SD-13). */
  @PostMapping("/brd/{code}/ticket")
  public Task brdTicket(@PathVariable String code, @RequestBody Map<String, String> req) {
    return brd.ticket(code, req.get("how"));
  }

  @GetMapping("/versions")
  public UpdateService.Overview versions() {
    return updates.overview();
  }

  @PostMapping("/versions/prepare")
  public UpdateService.Overview prepare() {
    updates.prepare();
    return updates.overview();
  }

  @PostMapping("/trial")
  public TrialService.Running trial(@RequestBody TrialRequest req) {
    return updates.openTrial(req.version(), req.realAgent());
  }

  @DeleteMapping("/trial")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void stopTrial() {
    updates.stopTrial();
  }

  /** started false: nothing happened (or it waits), busy says what runs. */
  @PostMapping("/update")
  public UpdateService.Started update(@RequestBody UpdateRequest req) {
    return updates.update(req.version(), req.whenIdle(), req.dataLossSeen());
  }

  @DeleteMapping("/update")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void cancelUpdate() {
    updates.cancel();
  }

  /** For the launcher: what this build can read, see {@link UpdateService#check}. */
  @GetMapping(value = "/check", produces = "text/plain;charset=UTF-8")
  public String check(@RequestParam(defaultValue = "") String inv) {
    return updates.check(inv);
  }

  /** From the launcher: this build stays, it may start working. */
  @PostMapping("/accept")
  public String accept() {
    updates.accept();
    return "ok";
  }

  /** app.css imports it: the label "BẢN THỬ" on every page of a trial build, nothing otherwise. */
  @GetMapping(value = "/trial.css", produces = "text/css;charset=UTF-8")
  public String trialCss() {
    return Trial.on() ? "body::before{content:\"BẢN THỬ · dữ liệu mẫu · " + System.getProperty("devmap.version", "") + "\";display:block;"
        + "position:sticky;top:0;z-index:1000;padding:4px 12px;background:#b45309;color:#fff;font-weight:700;text-align:center}" : "";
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
