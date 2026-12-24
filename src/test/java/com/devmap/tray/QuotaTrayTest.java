package com.devmap.tray;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.devmap.agent.AccountQuota;
import java.awt.image.BufferedImage;
import org.junit.jupiter.api.Test;

class QuotaTrayTest {

  @Test
  void colorFollowsTheLevel() {
    assertEquals(TrayIconRenderer.quotaColor(10).getRGB(), TrayIconRenderer.quotaColor(74).getRGB());
    assertTrue(TrayIconRenderer.quotaColor(75).getRGB() != TrayIconRenderer.quotaColor(74).getRGB());
    assertTrue(TrayIconRenderer.quotaColor(90).getRGB() != TrayIconRenderer.quotaColor(89).getRGB());
  }

  @Test
  void squareFillsTheCornerCircleDoesNot() {
    BufferedImage square = TrayIconRenderer.renderPercent(32, 28, false);
    BufferedImage circle = TrayIconRenderer.renderPercent(32, 100, true);
    assertEquals(32, square.getWidth());
    assertTrue((square.getRGB(4, 16) >>> 24) > 0);
    assertEquals(0, circle.getRGB(0, 0) >>> 24);
  }

  @Test
  void tooltipShowsPercentAndErrorWithinWindowsLimit() {
    var v = new AccountQuota.View(new AccountQuota.Window(28, "2026-12-21T10:00:00Z"), null, "2026-12-21T08:00:00Z", "x".repeat(200));
    String tip = QuotaTray.tooltip("Claude 5 giờ", v.fiveHour(), v);
    assertTrue(tip.startsWith("Claude 5 giờ: 28%\nĐặt lại "));
    assertTrue(tip.length() <= 127);
    assertTrue(QuotaTray.tooltip("Claude 7 ngày", null, v).startsWith("Claude 7 ngày: --"));
  }
}
