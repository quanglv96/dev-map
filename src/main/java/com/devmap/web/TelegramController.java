package com.devmap.web;

import com.devmap.telegram.AwayModeService;
import com.devmap.telegram.Pin;
import com.devmap.telegram.TelegramClient.TelegramException;
import com.devmap.telegram.TelegramCommandRouter;
import com.devmap.telegram.TelegramService;
import com.devmap.telegram.TelegramSettings;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * FR-187 → FR-192 (Trang chủ → Telegram, machine config) and the away mode switch of this machine (FR-199, FR-206). The token and
 * the PIN go in, never out: the settings view only says whether they are set.
 */
@RestController
@RequestMapping("/api")
public class TelegramController {

  /** tokenSaved/pinSet instead of the values; machine: the default name when none is set (FR-190). */
  public record SettingsView(boolean tokenSaved, TelegramSettings settings, boolean pinSet, String machine, List<String> security,
      AwayModeService.View away) {
  }

  public record TokenRequest(String token) {
  }

  public record ChatRequest(Long chatId, String chatName) {
  }

  public record PinRequest(String pin, String again, Boolean enabled) {
  }

  private final TelegramService telegram;
  private final AwayModeService away;
  private final TelegramCommandRouter router;

  public TelegramController(TelegramService telegram, AwayModeService away, TelegramCommandRouter router) {
    this.telegram = telegram;
    this.away = away;
    this.router = router;
  }

  @GetMapping("/telegram")
  public SettingsView view() {
    TelegramSettings s = telegram.settings();
    return new SettingsView(telegram.tokenSaved(), s.withPin(null, s.pinEnabled()), s.pinHash() != null, away.machine(),
        telegram.securityLog(), away.view());
  }

  @PutMapping("/telegram")
  public SettingsView save(@RequestBody TelegramSettings options) {
    telegram.saveOptions(options);
    return view();
  }

  @PostMapping("/telegram/token")
  public SettingsView token(@RequestBody TokenRequest req) {
    telegram.saveToken(req.token());
    return view();
  }

  @DeleteMapping("/telegram/token")
  public SettingsView removeToken() {
    telegram.removeToken();
    return view();
  }

  @PutMapping("/telegram/chat")
  public SettingsView chat(@RequestBody ChatRequest req) {
    telegram.saveChat(req.chatId(), req.chatName());
    return view();
  }

  /** FR-191: set or change the PIN (pin + again), or only flip the switch (enabled). */
  @PostMapping("/telegram/pin")
  public SettingsView pin(@RequestBody PinRequest req) {
    if (req.pin() != null) {
      Pin.check(req.pin(), req.again());
    }
    telegram.savePin(req.pin(), req.enabled());
    return view();
  }

  /** FR-188 "Lấy chat ID": DevMap listens 2 minutes; the page asks GET until the admin wrote. */
  @PostMapping("/telegram/discover")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public void discover() {
    router.discover();
  }

  @GetMapping("/telegram/discover")
  public Map<String, Object> discovered() {
    TelegramCommandRouter.Discovered d = router.discovered();
    return d == null ? Map.of("waiting", router.discovering()) : Map.of("chatId", d.chatId(), "name", d.name());
  }

  /** FR-189 "Gửi thử". */
  @PostMapping("/telegram/test")
  public Map<String, String> test() {
    try {
      telegram.test();
      return Map.of("ok", "Đã gửi tin thử");
    } catch (TelegramException e) {
      throw new IllegalStateException(e.getMessage());
    }
  }

  // ------------------------------------------------------------------ away mode

  @GetMapping("/away")
  public AwayModeService.View away() {
    return away.view();
  }

  @PostMapping("/away/start")
  public AwayModeService.View start() {
    return away.startPairing();
  }

  @PostMapping("/away/cancel")
  public AwayModeService.View cancel() {
    away.cancelPairing();
    return away.view();
  }

  /** "Tắt" on the machine. */
  @PostMapping("/away/off")
  public AwayModeService.View off() {
    away.off(AwayModeService.OffReason.BUTTON);
    return away.view();
  }

  /** FR-206: a CLI command that changed data (it has no browser, so it tells the running server). */
  @PostMapping("/away/activity")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void activity() {
    away.machineActivity();
  }
}
