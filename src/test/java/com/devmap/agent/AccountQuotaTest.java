package com.devmap.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class AccountQuotaTest {

  @Test
  void parsesBothWindowsAndRoundsPercent() throws Exception {
    var body = new ObjectMapper().readTree("""
        {"five_hour":{"utilization":27.6,"resets_at":"2026-12-21T10:00:00Z"},
         "seven_day":{"utilization":56,"resets_at":null},"seven_day_opus":null}""");
    AccountQuota.View v = AccountQuota.parse(body, "now");
    assertEquals(28, v.fiveHour().pct());
    assertEquals("2026-12-21T10:00:00Z", v.fiveHour().resetsAt());
    assertEquals(56, v.sevenDay().pct());
    assertNull(v.sevenDay().resetsAt());
    assertNull(v.error());
  }

  @Test
  void missingWindowIsNull() throws Exception {
    AccountQuota.View v = AccountQuota.parse(new ObjectMapper().readTree("{}"), "now");
    assertNull(v.fiveHour());
    assertNull(v.sevenDay());
  }
}
