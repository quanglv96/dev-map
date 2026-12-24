package com.devmap.tray;

import com.devmap.agent.AccountQuota;
import java.awt.AWTException;
import java.awt.EventQueue;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Two tray icons next to DevMap's: the Claude account's 5-hour usage (rounded square) and 7-day usage (circle), the percent drawn on
 * each. Tray icons stay when the PMO switches apps, unlike a floating window the taskbar covers.
 */
@Component
public class QuotaTray {

  private static final Logger LOG = LoggerFactory.getLogger(QuotaTray.class);
  private static final DateTimeFormatter RESET = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.forLanguageTag("vi"));
  private static final DateTimeFormatter SEEN = DateTimeFormatter.ofPattern("HH:mm");

  private final AccountQuota quota;
  private final int refreshSeconds;
  private final boolean pin;
  private final ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor(r -> {
    Thread t = new Thread(r, "devmap-quota-tray");
    t.setDaemon(true);
    return t;
  });
  private TrayIcon fiveHour;
  private TrayIcon sevenDay;

  public QuotaTray(AccountQuota quota, @Value("${devmap.quota.refresh-seconds:120}") int refreshSeconds,
      @Value("${devmap.quota.pin:true}") boolean pin) {
    this.quota = quota;
    this.refreshSeconds = refreshSeconds;
    this.pin = pin;
  }

  /** Called by `devmap serve` once DevMap's own tray icon is up. */
  public void start() {
    EventQueue.invokeLater(() -> {
      try {
        fiveHour = add("Claude 5 giờ");
        sevenDay = add("Claude 7 ngày");
      } catch (AWTException | UnsupportedOperationException | SecurityException e) {
        LOG.warn("Không tạo được biểu tượng quota: {}", e.toString());
      }
    });
    ticker.scheduleWithFixedDelay(() -> refresh(false), 0, refreshSeconds, TimeUnit.SECONDS);
    if (pin) {
      ticker.schedule(this::pinIcons, 5, TimeUnit.SECONDS); // the first run: give Windows time to register the icons
    }
  }

  /** Off with devmap.quota.pin=false: the PMO's own choice in the Windows taskbar settings then stays. */
  private void pinIcons() {
    String exe = ProcessHandle.current().info().command().orElse(null);
    if (exe == null || !System.getProperty("os.name").startsWith("Windows")) {
      return;
    }
    try {
      TrayPin.pin(TrayPin.ROOT, exe);
    } catch (IOException e) {
      LOG.warn("Không ghim được biểu tượng quota: {}", e.getMessage());
    }
  }

  private TrayIcon add(String name) throws AWTException {
    TrayIcon icon = new TrayIcon(TrayIconRenderer.renderPercent(size(), null, false), name);
    icon.setImageAutoSize(true);
    PopupMenu menu = new PopupMenu();
    MenuItem now = new MenuItem("Làm mới quota");
    now.addActionListener(e -> ticker.execute(() -> refresh(true)));
    menu.add(now);
    icon.setPopupMenu(menu);
    icon.addActionListener(e -> ticker.execute(() -> refresh(true)));
    SystemTray.getSystemTray().add(icon);
    return icon;
  }

  private void refresh(boolean force) {
    try {
      AccountQuota.View v = quota.get(force);
      EventQueue.invokeLater(() -> {
        show(fiveHour, "Claude 5 giờ", v.fiveHour(), v, false);
        show(sevenDay, "Claude 7 ngày", v.sevenDay(), v, true);
      });
    } catch (RuntimeException e) {
      LOG.warn("Không cập nhật được quota: {}", e.toString());
    }
  }

  private void show(TrayIcon icon, String name, AccountQuota.Window w, AccountQuota.View v, boolean round) {
    if (icon == null) {
      return;
    }
    icon.setImage(TrayIconRenderer.renderPercent(size(), w == null ? null : w.pct(), round));
    icon.setToolTip(tooltip(name, w, v));
  }

  static String tooltip(String name, AccountQuota.Window w, AccountQuota.View v) {
    StringBuilder s = new StringBuilder(name).append(": ");
    s.append(w == null || w.pct() == null ? "--" : w.pct() + "%");
    if (w != null && w.resetsAt() != null) {
      s.append("\nĐặt lại ").append(local(w.resetsAt(), RESET));
    }
    if (v.fetchedAt() != null) {
      s.append("\nCập nhật ").append(local(v.fetchedAt(), SEEN));
    }
    if (v.error() != null) {
      s.append("\nLỗi: ").append(v.error());
    }
    // Windows cuts tray tooltips at 127 characters
    return s.length() > 127 ? s.substring(0, 126) + "…" : s.toString();
  }

  private static String local(String iso, DateTimeFormatter format) {
    try {
      return OffsetDateTime.parse(iso).atZoneSameInstant(ZoneId.systemDefault()).format(format);
    } catch (DateTimeParseException e) {
      return "?";
    }
  }

  private static int size() {
    return TrayIconRenderer.pickSize(SystemTray.getSystemTray().getTrayIconSize().getWidth()
        * java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice().getDefaultConfiguration()
            .getDefaultTransform().getScaleX());
  }
}
