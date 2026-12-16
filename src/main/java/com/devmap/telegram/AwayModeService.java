package com.devmap.telegram;

import com.devmap.config.Project;
import com.devmap.config.ProjectService;
import com.devmap.sync.SyncService;
import com.devmap.telegram.TelegramClient.TelegramException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * FR-193 → FR-207: away mode of this machine. OFF → PAIRING (code shown on the machine) → ON, or OFF → ON with /&lt;PIN&gt;.
 * Every switch to ON opens a session; the buttons of a session die with it. The code and the PIN are never logged nor sent to
 * Telegram, and the messages holding them are deleted once read. What follows a switch (pending work sent, buttons removed) is the
 * notifier's, through {@link AwayChanged}.
 */
@Service
public class AwayModeService {

  public enum Mode { OFF, PAIRING, ON }

  /** MACHINE: the PMO acted on this machine (FR-206); BACK: /back; BUTTON: "Tắt" on the machine; LOCK_LOST: another machine. */
  public enum OffReason { MACHINE, BACK, BUTTON, LOCK_LOST }

  /** session: the session that started (ON) or ended (OFF). */
  public record AwayChanged(Mode mode, String session, OffReason reason) {
  }

  /** What the top bar, the pop-up and the tray show. code only while PAIRING, only to this machine's browser. */
  public record View(Mode mode, boolean configured, boolean holder, String code, String expiresAt, String failure, String remoteSince,
      String lockedUntil, String hotkey, List<String> remindLater, boolean keepAwake) {
  }

  static final int CODE_TRIES = 3;
  static final int PIN_TRIES = 5;
  static final long PIN_WINDOW_MINUTES = 30;
  private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
  private static final SecureRandom RANDOM = new SecureRandom();

  private final TelegramRepository repo;
  private final TelegramClient client;
  private final ProjectService projects;
  private final SyncService sync;
  private final SleepBlocker sleep;
  private final ApplicationEventPublisher events;
  private Clock clock = Clock.systemDefaultZone();

  private Mode mode = Mode.OFF;
  private String session;
  private String code;
  private Instant codeExpires;
  private int codeTries;
  private Integer requestMessage;
  private String failure;
  private LocalDateTime remoteSince;
  private Instant lockedUntil;
  private final Deque<Instant> pinFailures = new ArrayDeque<>();
  private final Set<String> remindLater = ConcurrentHashMap.newKeySet();

  public AwayModeService(TelegramRepository repo, TelegramClient client, ProjectService projects, SyncService sync, SleepBlocker sleep,
      ApplicationEventPublisher events) {
    this.repo = repo;
    this.client = client;
    this.projects = projects;
    this.sync = sync;
    this.sleep = sleep;
    this.events = events;
  }

  void clock(Clock c) {
    this.clock = c;
  }

  // ------------------------------------------------------------------ state

  public synchronized Mode mode() {
    return mode;
  }

  public synchronized String session() {
    return session;
  }

  public synchronized boolean on() {
    return mode == Mode.ON;
  }

  public boolean configured() {
    return repo.read().chatId() != null && repo.token().isPresent();
  }

  /**
   * FR-198: with several machines on one bot only the one holding a data sync lock speaks. A machine with no synced project is alone
   * by definition.
   */
  public boolean holder() {
    List<String> synced = projects.list().stream().filter(p -> p.error() == null).map(Project::name).filter(sync::enabled).toList();
    return synced.isEmpty() || synced.stream().anyMatch(p -> !sync.readOnly(p));
  }

  public synchronized View view() {
    TelegramSettings s = repo.read();
    return new View(mode, configured(), holder(), mode == Mode.PAIRING ? code : null,
        mode == Mode.PAIRING ? codeExpires.toString() : null, failure, remoteSince == null ? null : remoteSince.format(HM),
        locked() ? LocalDateTime.ofInstant(lockedUntil, clock.getZone()).format(HM) : null, s.awayHotkey(), List.copyOf(remindLater),
        sleep.holding());
  }

  private boolean locked() {
    return lockedUntil != null && clock.instant().isBefore(lockedUntil);
  }

  // ------------------------------------------------------------------ way 1: code shown on the machine (FR-199 → FR-202)

  public View startPairing() {
    TelegramSettings s = repo.read();
    synchronized (this) {
      if (!configured()) {
        throw new IllegalStateException("Chưa cấu hình Telegram: nhập bot token và chat ID ở Trang chủ → Telegram");
      }
      if (!holder()) {
        throw new IllegalStateException("Máy khác đang giữ khoá đồng bộ: chỉ máy đó bật được chế độ ra ngoài");
      }
      if (mode == Mode.ON) {
        throw new IllegalStateException("Chế độ ra ngoài đang bật");
      }
      if (mode == Mode.PAIRING && clock.instant().isBefore(codeExpires)) {
        return view();
      }
      code = Pin.code();
      codeExpires = clock.instant().plusSeconds(s.codeMinutes() * 60L);
      codeTries = CODE_TRIES;
      failure = null;
      mode = Mode.PAIRING;
    }
    try {
      int msg = client.send(token(), s.chatId(), "🔐 DevMap trên máy <b>" + TelegramClient.html(machine(s))
          + "</b> yêu cầu bật chế độ ra ngoài. Nhập mã đang hiển thị trên máy.", Map.of("force_reply", true,
              "input_field_placeholder", "Mã 6 chữ số"), false, null);
      synchronized (this) {
        requestMessage = msg;
      }
    } catch (TelegramException e) {
      synchronized (this) {
        mode = Mode.OFF;
        code = null;
      }
      throw new IllegalStateException(e.getMessage());
    }
    repo.security("Yêu cầu bật chế độ ra ngoài bằng mã trên máy");
    events.publishEvent(new AwayChanged(Mode.PAIRING, null, null));
    return view();
  }

  /** "Huỷ" on the pop-up (FR-202). */
  public void cancelPairing() {
    endPairing("Đã huỷ", null);
  }

  /** The admin typed something while PAIRING. The message is deleted whatever it held. */
  public void codeEntered(String text, int messageId) {
    deleteQuietly(messageId);
    String reply;
    synchronized (this) {
      if (mode != Mode.PAIRING) {
        return;
      }
      if (!clock.instant().isBefore(codeExpires)) {
        reply = null;
      } else if (code.equals(text.strip())) {
        reply = "";
      } else {
        codeTries--;
        reply = codeTries > 0 ? "Mã không đúng, còn " + codeTries + " lần thử." : null;
      }
    }
    if (reply == null) {
      boolean expired = !clock.instant().isBefore(codeExpires);
      repo.security(expired ? "Mã bật chế độ ra ngoài hết hạn" : "Nhập sai mã " + CODE_TRIES + " lần, huỷ yêu cầu");
      endPairing(expired ? "Mã hết hạn" : "Sai mã quá " + CODE_TRIES + " lần", expired ? "Mã đã hết hạn." : "Sai mã quá 3 lần.");
    } else if (reply.isEmpty()) {
      Integer request;
      synchronized (this) {
        request = requestMessage;
      }
      if (request != null) {
        editQuietly(request, "✅ Đã bật chế độ ra ngoài");
      }
      turnOn("mã trên máy", false);
    } else {
      repo.security("Nhập sai mã bật chế độ ra ngoài");
      say(reply);
    }
  }

  /** Expired code (called every few seconds). */
  public void tick() {
    boolean expired;
    synchronized (this) {
      expired = mode == Mode.PAIRING && !clock.instant().isBefore(codeExpires);
    }
    if (expired) {
      repo.security("Mã bật chế độ ra ngoài hết hạn");
      endPairing("Mã hết hạn", "Mã đã hết hạn.");
    }
  }

  private void endPairing(String why, String told) {
    Integer request;
    synchronized (this) {
      if (mode != Mode.PAIRING) {
        return;
      }
      mode = Mode.OFF;
      code = null;
      request = requestMessage;
      requestMessage = null;
      failure = "Đã huỷ".equals(why) ? null : why;
    }
    if (request != null) {
      editQuietly(request, "Đã huỷ yêu cầu bật chế độ ra ngoài" + (told == null ? "." : ": " + told));
    }
    events.publishEvent(new AwayChanged(Mode.OFF, null, null));
  }

  // ------------------------------------------------------------------ way 2: /away <PIN> (FR-203 → FR-205)

  /** False = not handled at all (remote switch off, or not the lock holder): no answer is sent (FR-195, FR-198). */
  public boolean away(String pin, int messageId) {
    TelegramSettings s = repo.read();
    if (!s.remoteOn() || !holder()) {
      return false;
    }
    if (pin == null || pin.isBlank()) {
      say("Cú pháp: /&lt;PIN&gt;, vd /123456 (PIN 6–8 chữ số đặt ở Trang chủ → Telegram trên máy).");
      return true;
    }
    deleteQuietly(messageId);
    if (on()) {
      say("Chế độ ra ngoài đang bật trên <b>" + TelegramClient.html(machine(s)) + "</b>.");
      return true;
    }
    synchronized (this) {
      if (locked()) {
        say("Bật từ xa đang bị khoá đến " + LocalDateTime.ofInstant(lockedUntil, clock.getZone()).format(HM) + ".");
        return true;
      }
    }
    if (checkPin(pin.strip(), s)) {
      endPairingSilently();
      turnOn("/PIN từ Telegram", true);
      say("✅ Đã bật chế độ ra ngoài trên <b>" + TelegramClient.html(machine(s)) + "</b>");
      return true;
    }
    synchronized (this) {
      if (locked()) {
        say("Sai PIN " + PIN_TRIES + " lần: khoá bật từ xa đến " + LocalDateTime.ofInstant(lockedUntil, clock.getZone()).format(HM) + ".");
        return true;
      }
    }
    say("PIN không đúng.");
    return true;
  }

  /** The PIN against its hash, with the same counter as /away: 5 wrong in 30 minutes lock remote use for 30 minutes (FR-205). */
  public boolean checkPin(String pin, TelegramSettings s) {
    boolean ok = Pin.matches(pin, s.pinHash());
    boolean lockedNow = false;
    synchronized (this) {
      if (ok) {
        pinFailures.clear();
        return true;
      }
      Instant now = clock.instant();
      pinFailures.addLast(now);
      while (!pinFailures.isEmpty() && pinFailures.peekFirst().isBefore(now.minusSeconds(PIN_WINDOW_MINUTES * 60))) {
        pinFailures.removeFirst();
      }
      if (pinFailures.size() >= PIN_TRIES) {
        lockedUntil = now.plusSeconds(PIN_WINDOW_MINUTES * 60);
        pinFailures.clear();
        lockedNow = true;
      }
    }
    repo.security("PIN sai");
    if (lockedNow) {
      repo.security("Sai PIN " + PIN_TRIES + " lần trong 30 phút: khoá bật từ xa 30 phút");
      events.publishEvent(new AwayChanged(mode(), session(), null)); // the machine shows the warning
    }
    return false;
  }

  public synchronized boolean pinLocked() {
    return locked();
  }

  private void endPairingSilently() {
    Integer request;
    synchronized (this) {
      if (mode != Mode.PAIRING) {
        return;
      }
      request = requestMessage;
      requestMessage = null;
      code = null;
    }
    if (request != null) {
      editQuietly(request, "✅ Đã bật chế độ ra ngoài");
    }
  }

  private void turnOn(String how, boolean remote) {
    String started;
    synchronized (this) {
      mode = Mode.ON;
      code = null;
      failure = null;
      session = HexFormat.of().formatHex(randomBytes());
      started = session;
      remoteSince = remote ? LocalDateTime.now(clock) : null;
    }
    sleep.hold(true);
    repo.security("Bật chế độ ra ngoài (" + how + ")");
    events.publishEvent(new AwayChanged(Mode.ON, started, null));
  }

  private static byte[] randomBytes() {
    byte[] b = new byte[6];
    RANDOM.nextBytes(b);
    return b;
  }

  // ------------------------------------------------------------------ off (FR-206, FR-207)

  public void off(OffReason reason) {
    String ended;
    synchronized (this) {
      if (mode == Mode.PAIRING && reason == OffReason.BUTTON) {
        ended = null;
      } else if (mode != Mode.ON) {
        return;
      } else {
        ended = session;
        mode = Mode.OFF;
        session = null;
        remoteSince = null;
      }
    }
    if (ended == null) {
      cancelPairing();
      return;
    }
    sleep.hold(repo.read().keepAwake());
    repo.security("Tắt chế độ ra ngoài (" + switch (reason) {
      case MACHINE -> "PMO thao tác trên máy";
      case BACK -> "/back từ Telegram";
      case BUTTON -> "nút Tắt trên máy";
      case LOCK_LOST -> "máy khác giữ khoá đồng bộ";
    } + ")");
    events.publishEvent(new AwayChanged(Mode.OFF, ended, reason));
  }

  /** FR-206: a write by the PMO on this machine (browser or CLI). Reading, scrolling or Telegram itself never come here. */
  public void machineActivity() {
    if (on()) {
      off(OffReason.MACHINE);
    }
  }

  /** §3.9 "Duyệt khi tôi quay lại": only a reminder, shown on the ticket page; the push itself stays on the machine. */
  public void remindLater(String project, String id) {
    remindLater.add(project + "/" + id);
  }

  public void forget(String project, String id) {
    remindLater.remove(project + "/" + id);
  }

  /** FR-196 "giữ máy không ngủ khi DevMap chạy", applied at start and when the setting changes. */
  public void applyKeepAwake() {
    sleep.hold(on() || repo.read().keepAwake());
  }

  // ------------------------------------------------------------------ helpers

  String machine(TelegramSettings s) {
    return s.machineName() == null || s.machineName().isBlank() ? sync.machine() : s.machineName();
  }

  public String machine() {
    return machine(repo.read());
  }

  private String token() {
    return repo.token().orElseThrow(() -> new IllegalStateException("Chưa lưu bot token"));
  }

  /** A plain line to the admin; a lost network only loses this line. */
  void say(String html) {
    try {
      client.send(token(), repo.read().chatId(), html, null, false, null);
    } catch (TelegramException | IllegalStateException e) {
      // the PMO sees the state on the machine anyway
    }
  }

  private void deleteQuietly(int messageId) {
    try {
      client.delete(token(), repo.read().chatId(), messageId);
    } catch (TelegramException | IllegalStateException e) {
      // best effort (§4); the code is single use and short-lived anyway
    }
  }

  private void editQuietly(int messageId, String html) {
    try {
      client.edit(token(), repo.read().chatId(), messageId, html, null);
    } catch (TelegramException | IllegalStateException e) {
      // the request message just keeps its old text
    }
  }
}
