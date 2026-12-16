package com.devmap.telegram;

import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * FR-187 → FR-192, ~/.devmap/telegram.yml: this machine only, never synced, one away mode for every project on the machine. The bot
 * token is not here (OS key store); the PIN only as a salted PBKDF2 hash ({@link Pin}).
 *
 * <p>levels: event group → NOW (its own message) | DIGEST (in the periodic digest) | OFF. Groups: QUESTION, GATE, BLOCKED, STALL,
 * STATUS. allowPush: §3.9, off by default; on, a push from Telegram needs the PIN in the form.
 */
public record TelegramSettings(Long chatId, String chatName, String machineName, Boolean pinEnabled, String pinHash,
    Map<String, String> levels, Integer digestMinutes, Integer stallMinutes, Boolean quietEnabled, String quietFrom, String quietTo,
    Boolean keepAwake, Boolean confirmAutoOff, Integer codeMinutes, Boolean allowPush, String awayHotkey) {

  public static final Map<String, String> DEFAULT_LEVELS = Map.of("QUESTION", "NOW", "GATE", "NOW", "BLOCKED", "NOW", "STALL", "NOW",
      "STATUS", "DIGEST");

  public TelegramSettings {
    Map<String, String> all = new LinkedHashMap<>(DEFAULT_LEVELS);
    if (levels != null) {
      levels.forEach((k, v) -> {
        if (!DEFAULT_LEVELS.containsKey(k) || !v.matches("NOW|DIGEST|OFF")) {
          throw new IllegalArgumentException("Mức gửi không hợp lệ: " + k + "=" + v);
        }
        all.put(k, v);
      });
    }
    levels = Map.copyOf(all);
    pinEnabled = pinEnabled == null ? pinHash != null : pinEnabled;
    digestMinutes = digestMinutes == null ? 30 : digestMinutes;
    stallMinutes = stallMinutes == null ? 15 : stallMinutes;
    quietEnabled = quietEnabled == null ? Boolean.FALSE : quietEnabled;
    quietFrom = quietFrom == null ? "22:00" : quietFrom;
    quietTo = quietTo == null ? "07:00" : quietTo;
    LocalTime.parse(quietFrom);
    LocalTime.parse(quietTo);
    keepAwake = keepAwake == null ? Boolean.FALSE : keepAwake;
    confirmAutoOff = confirmAutoOff == null ? Boolean.TRUE : confirmAutoOff;
    codeMinutes = codeMinutes == null ? 5 : codeMinutes;
    allowPush = allowPush == null ? Boolean.TRUE : allowPush; // the PIN still guards every push
    awayHotkey = awayHotkey == null ? "Alt+Shift+O" : awayHotkey;
    if (digestMinutes < 5 || stallMinutes < 5 || codeMinutes < 1 || codeMinutes > 30) {
      throw new IllegalArgumentException("Bản tin ≥ 5 phút, ngưỡng task đứng ≥ 5 phút, thời hạn mã 1–30 phút");
    }
  }

  public static TelegramSettings defaults() {
    return new TelegramSettings(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
  }

  /** /away works only with a PIN set and the switch on (FR-191). */
  public boolean remoteOn() {
    return pinEnabled && pinHash != null;
  }

  public String level(String group) {
    return levels.get(group);
  }

  /** The range may cross midnight; from == to means no quiet hours (same rule as the tray, FR-66). */
  public boolean quiet(LocalTime time) {
    LocalTime from = LocalTime.parse(quietFrom);
    LocalTime to = LocalTime.parse(quietTo);
    if (!quietEnabled || from.equals(to)) {
      return false;
    }
    return from.isBefore(to) ? !time.isBefore(from) && time.isBefore(to) : !time.isBefore(from) || time.isBefore(to);
  }

  public TelegramSettings withChat(Long id, String name) {
    return new TelegramSettings(id, name, machineName, pinEnabled, pinHash, levels, digestMinutes, stallMinutes, quietEnabled, quietFrom,
        quietTo, keepAwake, confirmAutoOff, codeMinutes, allowPush, awayHotkey);
  }

  public TelegramSettings withPin(String hash, boolean enabled) {
    return new TelegramSettings(chatId, chatName, machineName, enabled, hash, levels, digestMinutes, stallMinutes, quietEnabled, quietFrom,
        quietTo, keepAwake, confirmAutoOff, codeMinutes, allowPush, awayHotkey);
  }

  /** The options the settings card edits; chat, PIN hash stay as they are. */
  public TelegramSettings withOptions(TelegramSettings o) {
    return new TelegramSettings(chatId, chatName, o.machineName, pinHash != null && o.pinEnabled, pinHash, o.levels, o.digestMinutes,
        o.stallMinutes, o.quietEnabled, o.quietFrom, o.quietTo, o.keepAwake, o.confirmAutoOff, o.codeMinutes, o.allowPush, o.awayHotkey);
  }
}
