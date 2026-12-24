package com.devmap.web;

import com.devmap.agent.AccountQuota;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Header quota widget: the Claude account's 5-hour / 7-day usage, shared by every page. */
@RestController
public class QuotaController {

  private final AccountQuota quota;

  public QuotaController(AccountQuota quota) {
    this.quota = quota;
  }

  @GetMapping("/api/quota")
  public AccountQuota.View quota(@RequestParam(defaultValue = "false") boolean force) {
    return quota.get(force);
  }
}
