package com.devmap.telegram;

import com.devmap.config.Yaml;
import com.devmap.secret.OsKeyStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;

/**
 * ~/.devmap/telegram.yml (FR-187, machine config), the bot token in the OS key store (FR-188) and the security log
 * ~/.devmap/logs/telegram-security.log (§4): who turned away mode on or off and how, wrong codes and PINs, the remote lock. The log
 * never holds a code, a PIN, a token or a message text.
 */
@Repository
public class TelegramRepository {

  static final String HOST = "telegram-bot.devmap.invalid";
  private static final Logger LOG = LoggerFactory.getLogger(TelegramRepository.class);
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

  private final Path file;
  private final Path security;
  private final OsKeyStore keys;
  private Optional<String> token;

  public TelegramRepository(@Value("${devmap.home:${user.home}/.devmap}") Path home, OsKeyStore keys) {
    this.file = home.resolve("telegram.yml");
    this.security = home.resolve("logs").resolve("telegram-security.log");
    this.keys = keys;
  }

  public TelegramSettings read() {
    if (!Files.exists(file)) {
      return TelegramSettings.defaults();
    }
    try {
      return Yaml.read(file, TelegramSettings.class);
    } catch (UncheckedIOException | IllegalArgumentException e) {
      LOG.warn("Không đọc được {}, dùng cấu hình Telegram mặc định: {}", file, e.getMessage());
      return TelegramSettings.defaults();
    }
  }

  public synchronized void write(TelegramSettings settings) {
    Yaml.write(file, settings);
  }

  /** Cached: the key store runs git for every read, and the poller asks often. */
  public synchronized Optional<String> token() {
    if (token == null) {
      token = keys.load(HOST).map(OsKeyStore.Cred::secret);
    }
    return token;
  }

  public synchronized void saveToken(String value) {
    if (value == null || !value.strip().matches("\\d+:[A-Za-z0-9_-]{20,}")) {
      throw new IllegalArgumentException("Bot token không đúng dạng của BotFather (123456:ABC…)");
    }
    keys.save(HOST, "bot", value.strip());
    token = Optional.of(value.strip());
  }

  public synchronized void removeToken() {
    keys.remove(HOST);
    token = Optional.empty();
  }

  public synchronized void security(String line) {
    try {
      Files.createDirectories(security.getParent());
      Files.writeString(security, LocalDateTime.now().format(TIME) + " · " + line + "\n", StandardCharsets.UTF_8,
          StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    } catch (IOException e) {
      LOG.warn("Không ghi được nhật ký bảo mật Telegram: {}", e.getMessage());
    }
  }

  /** Newest last. */
  public List<String> securityTail(int n) {
    try {
      if (!Files.exists(security)) {
        return List.of();
      }
      List<String> all = Files.readAllLines(security, StandardCharsets.UTF_8);
      return List.copyOf(all.subList(Math.max(0, all.size() - n), all.size()));
    } catch (IOException e) {
      return List.of();
    }
  }
}
