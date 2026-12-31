package com.devmap.telegram;

import com.devmap.telegram.TelegramClient.TelegramException;
import java.util.List;
import org.springframework.stereotype.Service;

/** FR-187 → FR-192: the settings card, and starting the Telegram threads with `devmap serve`. */
@Service
public class TelegramService {

  private final TelegramRepository repo;
  private final TelegramClient client;
  private final AwayModeService away;
  private final TelegramNotifier notifier;
  private final TelegramCommandRouter router;

  public TelegramService(TelegramRepository repo, TelegramClient client, AwayModeService away, TelegramNotifier notifier,
      TelegramCommandRouter router) {
    this.repo = repo;
    this.client = client;
    this.away = away;
    this.notifier = notifier;
    this.router = router;
  }

  /** `devmap serve` only: CLI commands never talk to Telegram. */
  public void start() {
    if (com.devmap.config.Trial.on()) {
      return; // SD-21
    }
    away.applyKeepAwake();
    notifier.start();
    router.start();
  }

  public TelegramSettings settings() {
    return repo.read();
  }

  public boolean tokenSaved() {
    return repo.token().isPresent();
  }

  public List<String> securityLog() {
    return repo.securityTail(20);
  }

  public void saveOptions(TelegramSettings options) {
    repo.write(repo.read().withOptions(options));
    away.applyKeepAwake();
  }

  /** Checked with getMe before it is kept, so a wrong token is said at once (FR-189). */
  public void saveToken(String token) {
    if (token == null || token.isBlank()) {
      throw new IllegalArgumentException("Chưa nhập bot token");
    }
    try {
      client.getMe(token.strip());
    } catch (TelegramException e) {
      if (!e.kind().equals("NETWORK")) {
        throw new IllegalArgumentException(e.getMessage());
      }
      // offline: keep it, "Gửi thử" tells later
    }
    repo.saveToken(token);
  }

  public void removeToken() {
    away.off(AwayModeService.OffReason.BUTTON);
    repo.removeToken();
  }

  public void saveChat(Long chatId, String name) {
    if (chatId == null) {
      throw new IllegalArgumentException("Chưa có chat ID");
    }
    repo.write(repo.read().withChat(chatId, name == null ? null : name.strip()));
  }

  /** pin null = only the switch. The PIN itself is hashed here and forgotten. */
  public void savePin(String pin, Boolean enabled) {
    TelegramSettings s = repo.read();
    String hash = pin == null ? s.pinHash() : Pin.hash(pin);
    if (hash == null && Boolean.TRUE.equals(enabled)) {
      throw new IllegalArgumentException("Đặt PIN trước khi bật");
    }
    repo.write(s.withPin(hash, enabled == null ? pin != null || s.pinEnabled() : enabled));
    repo.security(pin != null ? "Đặt/đổi PIN bật từ xa" : "Bật từ xa bằng PIN: " + (Boolean.TRUE.equals(enabled) ? "bật" : "tắt"));
  }

  public void test() {
    TelegramSettings s = repo.read();
    String token = repo.token().orElseThrow(() -> new IllegalStateException("Chưa lưu bot token"));
    if (s.chatId() == null) {
      throw new IllegalStateException("Chưa có chat ID của admin");
    }
    client.send(token, s.chatId(), "✅ DevMap trên máy <b>" + TelegramClient.html(away.machine()) + "</b> kết nối được với bot.", null,
        false, null);
  }
}
