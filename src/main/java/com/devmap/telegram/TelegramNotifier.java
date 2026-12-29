package com.devmap.telegram;

import com.devmap.config.Project;
import com.devmap.config.ProjectService;
import com.devmap.sync.SyncService;
import com.devmap.telegram.AwayModeService.AwayChanged;
import com.devmap.telegram.AwayModeService.Mode;
import com.devmap.telegram.PendingItems.Item;
import com.devmap.telegram.PendingItems.Option;
import com.devmap.telegram.TelegramClient.TelegramException;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskChanged;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskStatus;
import jakarta.annotation.PreDestroy;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * FR-208 → FR-215: what reaches Telegram, only while away mode is ON on the lock-holding machine (AC-100). Compares the pending
 * items of two reads like the tray does (D-61): a new item goes out at its level (NOW = own message, DIGEST = digest, OFF = never);
 * several events of one ticket within a minute become one message (FR-213); status changes go to the digest by default (FR-212).
 * Buttons carry only a short reference to a {@link Ref} kept here (§4, callback_data ≤ 64 bytes).
 */
@Service
public class TelegramNotifier {

  /** A button: the session it belongs to, what it does, its item (null = navigation), 24 h life. options/extras: for paging. */
  public record Ref(String session, String project, String ticket, String action, String arg, String itemKey, String text,
      List<Option> options, List<Option> extras, Instant expires) {
  }

  private record Tracked(String session, String ticketKey, String html) {
  }

  private record Outgoing(Instant created, String html, Object markup, String ticketKey, String session) {
  }

  private static final class Window {
    final Instant first;
    final List<Item> items = new ArrayList<>();
    final List<String> infos = new ArrayList<>();
    String header;

    Window(Instant first) {
      this.first = first;
    }
  }

  static final int PAGE = 6;
  static final long GROUP_SECONDS = 60;
  static final long REF_HOURS = 24;
  static final long OUTBOX_MINUTES = 60;
  private static final Logger LOG = LoggerFactory.getLogger(TelegramNotifier.class);
  private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
  private static final SecureRandom RANDOM = new SecureRandom();

  private final AwayModeService away;
  private final TelegramRepository repo;
  private final TelegramClient client;
  private final PendingItems pending;
  private final StallWatchdog stalls;
  private final TaskService tasks;
  private final ProjectService projects;
  private final SyncService sync;
  private Clock clock = Clock.systemDefaultZone();

  private final Map<String, Ref> refs = new ConcurrentHashMap<>();
  private final Map<Integer, Tracked> tracked = new LinkedHashMap<>();
  private final Map<Integer, String> messageTicket = new LinkedHashMap<>() {
    @Override
    protected boolean removeEldestEntry(Map.Entry<Integer, String> e) {
      return size() > 2000;
    }
  };
  /** message id → "ticketKey|itemKey" of the item it shows, so it loses its buttons once the item is handled elsewhere. */
  private final Map<Integer, String> itemMessages = new HashMap<>();
  private Set<String> seen;
  private Map<String, TaskStatus> statuses = new HashMap<>();
  private final Map<String, Window> windows = new LinkedHashMap<>();
  private final List<String> digest = new ArrayList<>();
  private Instant lastDigest;
  private final Deque<Outgoing> outbox = new ArrayDeque<>();
  private boolean dropped;
  private volatile boolean dirty = true;
  private Instant lastScan = Instant.EPOCH;
  private Instant lastStallCheck = Instant.EPOCH;
  private ScheduledExecutorService ticker;

  public TelegramNotifier(AwayModeService away, TelegramRepository repo, TelegramClient client, PendingItems pending,
      StallWatchdog stalls, TaskService tasks, ProjectService projects, SyncService sync) {
    this.away = away;
    this.repo = repo;
    this.client = client;
    this.pending = pending;
    this.stalls = stalls;
    this.tasks = tasks;
    this.projects = projects;
    this.sync = sync;
  }

  void clock(Clock c) {
    this.clock = c;
  }

  /** `devmap serve`: one thread checks every 5 seconds; nothing is sent while away mode is OFF. */
  public synchronized void start() {
    if (ticker != null) {
      return;
    }
    ticker = Executors.newSingleThreadScheduledExecutor(r -> {
      Thread t = new Thread(r, "devmap-telegram-notify");
      t.setDaemon(true);
      return t;
    });
    ticker.scheduleWithFixedDelay(() -> {
      try {
        tick();
      } catch (RuntimeException e) {
        LOG.warn("Telegram: {}", e.toString());
      }
    }, 5, 5, TimeUnit.SECONDS);
  }

  @PreDestroy
  public synchronized void stop() {
    if (ticker != null) {
      ticker.shutdownNow();
      ticker = null;
    }
  }

  @EventListener
  public void onTaskChanged(TaskChanged e) {
    dirty = true;
  }

  // ------------------------------------------------------------------ the tick

  public void tick() {
    Instant now = clock.instant();
    away.tick();
    if (now.isAfter(lastStallCheck.plusSeconds(300))) {
      lastStallCheck = now;
      stalls.check(LocalDateTime.now(clock));
      dirty = true;
    }
    if (dirty || now.isAfter(lastScan.plusSeconds(60))) {
      dirty = false;
      lastScan = now;
      scan(now);
    }
    flush(now);
    sendDigest(now);
    retry(now);
  }

  private synchronized void scan(Instant now) {
    // a ticket standing still is told only past the threshold; /pending shows it at once
    List<Item> items = pending.all().stream().filter(i -> !i.group().equals("STALL") || stalls.stall(i.project(), i.ticket()).isPresent())
        .toList();
    Map<String, TaskStatus> current = statuses();
    Set<String> keys = new HashSet<>();
    items.forEach(i -> keys.add(i.ticketKey() + "|" + i.key()));
    boolean first = seen == null;
    Set<String> before = first ? keys : seen;
    Map<String, TaskStatus> oldStatuses = statuses;
    seen = keys;
    statuses = current;
    if (first || !live()) {
      return;
    }
    closeHandled(keys);
    TelegramSettings s = repo.read();
    List<Item> urgent = new ArrayList<>();
    for (Item i : items) {
      if (before.contains(i.ticketKey() + "|" + i.key())) {
        continue;
      }
      String level = s.level(i.group());
      if (level.equals("NOW") && (i.group().equals("QUESTION") || i.group().equals("GATE"))) {
        // the ticket waits on them (agent questions, the two PMO gates): out now, full card with buttons, never behind a "Mở:" group
        // (the Jira push prompt appears together with wait_approval and used to hide the gate)
        urgent.add(i);
      } else if (level.equals("NOW")) {
        window(i.ticketKey(), now, header(i.icon(), i.project(), i.ticket(), i.title())).items.add(i);
      } else if (level.equals("DIGEST")) {
        digest.add(i.icon() + " [" + i.project() + "] " + i.ticket() + " · " + i.headline());
      }
    }
    current.forEach((key, st) -> {
      TaskStatus old = oldStatuses.get(key);
      if (old == null || old == st) {
        return;
      }
      String[] pt = key.split("/", 2);
      String line = pt[1] + " · " + title(pt[0], pt[1]) + ": " + statusName(old) + " → " + statusName(st);
      String level = s.level("STATUS");
      if (level.equals("NOW")) {
        window(key, now, header(PendingItems.WHITE, pt[0], pt[1], title(pt[0], pt[1]))).infos.add(statusName(old) + " → "
            + statusName(st));
      } else if (level.equals("DIGEST")) {
        digest.add("[" + pt[0] + "] " + line);
      }
    });
    urgent.forEach(this::sendItem);
  }

  /** Decided on the machine or by an agent (approved, answered, moved on): the Telegram message shows it and drops its buttons. */
  private void closeHandled(Set<String> open) {
    List<Integer> gone = itemMessages.entrySet().stream().filter(e -> !open.contains(e.getValue())).map(Map.Entry::getKey).toList();
    for (Integer id : gone) {
      itemMessages.remove(id);
      if (tracked.containsKey(id)) {
        finish(id, "", "<i>Đã được xử lý.</i>");
      }
    }
  }

  private boolean live() {
    return away.on() && away.holder() && repo.token().isPresent() && repo.read().chatId() != null;
  }

  private Window window(String ticketKey, Instant now, String header) {
    Window w = windows.computeIfAbsent(ticketKey, k -> new Window(now));
    w.header = header;
    return w;
  }

  private synchronized void flush(Instant now) {
    List<String> due = windows.entrySet().stream().filter(e -> !now.isBefore(e.getValue().first.plusSeconds(GROUP_SECONDS)))
        .map(Map.Entry::getKey).toList();
    for (String key : due) {
      Window w = windows.remove(key);
      if (!live()) {
        continue;
      }
      if (w.items.size() == 1 && w.infos.isEmpty()) {
        sendItem(w.items.get(0));
        continue;
      }
      // FR-213: one message for the ticket; each decision opens as its own message with its buttons
      StringBuilder html = new StringBuilder(w.header);
      w.infos.forEach(x -> html.append("\n• ").append(TelegramClient.html(x)));
      List<List<Map<String, String>>> rows = new ArrayList<>();
      for (Item i : w.items) {
        html.append("\n• ").append(TelegramClient.html(i.headline()));
        rows.add(List.of(button("Mở: " + PendingItems.clip(i.headline(), 40), ref(i.project(), i.ticket(), "open", null, i.key(), null,
            null, null))));
      }
      send(html.toString(), rows.isEmpty() ? null : Map.of("inline_keyboard", rows), key);
    }
  }

  private synchronized void sendDigest(Instant now) {
    TelegramSettings s = repo.read();
    if (lastDigest == null) {
      lastDigest = now;
    }
    if (now.isBefore(lastDigest.plusSeconds(s.digestMinutes() * 60L)) || s.quiet(LocalTime.now(clock))) {
      return;
    }
    lastDigest = now;
    if (digest.isEmpty() || !live()) {
      digest.clear();
      return;
    }
    StringBuilder html = new StringBuilder("📰 <b>Bản tin</b> · ").append(TelegramClient.html(away.machine()));
    digest.forEach(l -> html.append("\n").append(TelegramClient.html(l)));
    digest.clear();
    send(html.toString(), null, null);
  }

  // ------------------------------------------------------------------ away mode switches (FR-207, FR-208)

  @EventListener
  public void onAwayChanged(AwayChanged e) {
    if (e.mode() == Mode.ON) {
      synchronized (this) {
        windows.clear();
        digest.clear();
        outbox.clear();
        lastDigest = clock.instant();
        seen = null; // the next scan primes from what is pending now: all of it goes out below, once
      }
      scan(clock.instant());
      sendPending();
    } else if (e.mode() == Mode.OFF && e.session() != null) {
      ended(e);
    }
  }

  private synchronized void ended(AwayChanged e) {
    itemMessages.clear();
    windows.clear();
    digest.clear();
    outbox.clear();
    dropped = false;
    String token = repo.token().orElse(null);
    Long chat = repo.read().chatId();
    if (token == null || chat == null) {
      return;
    }
    try {
      for (Map.Entry<Integer, Tracked> t : tracked.entrySet()) {
        if (e.session().equals(t.getValue().session())) {
          client.edit(token, chat, t.getKey(), t.getValue().html() + "\n\n<i>Đã chuyển về máy tính</i>", null);
        }
      }
      tracked.values().removeIf(t -> e.session().equals(t.session()));
      refs.values().removeIf(r -> e.session().equals(r.session()));
      String line = e.reason() == AwayModeService.OffReason.MACHINE
          ? repo.read().confirmAutoOff() ? "Đã tắt chế độ ra ngoài vì bạn thao tác trên máy." : null
          : "Đã tắt chế độ ra ngoài.";
      if (line != null) {
        client.send(token, chat, line, null, true, null);
      }
    } catch (TelegramException ex) {
      // no network: the old buttons are dead anyway (their session ended)
      tracked.values().removeIf(t -> e.session().equals(t.session()));
      refs.values().removeIf(r -> e.session().equals(r.session()));
    }
  }

  /** FR-208 and /pending: every pending item, oldest first, one message each. */
  public void sendPending() {
    List<Item> items = pending.all();
    if (items.isEmpty()) {
      send("Không có việc nào đang chờ bạn.", null, null);
      return;
    }
    items.forEach(this::sendItem);
  }

  // ------------------------------------------------------------------ messages and buttons

  public static String header(String icon, String project, String ticket, String title) {
    return icon + " [" + TelegramClient.html(project) + "] " + TelegramClient.html(ticket) + " · " + TelegramClient.html(title);
  }

  public static String render(Item i) {
    StringBuilder html = new StringBuilder(header(i.icon(), i.project(), i.ticket(), i.title())).append("\n<b>")
        .append(TelegramClient.html(i.headline())).append("</b>");
    i.lines().forEach(l -> html.append("\n").append(TelegramClient.html(l)));
    return html.toString();
  }

  public synchronized int sendItem(Item i) {
    int id = send(render(i), keyboard(i.project(), i.ticket(), i.key(), i.options(), i.extras(), 0), i.ticketKey());
    if (id > 0) {
      itemMessages.put(id, i.ticketKey() + "|" + i.key());
    }
    return id;
  }

  /** FR-215: at most 6 choices a page, ‹ › to turn; the fixed buttons stay under every page. */
  public Map<String, Object> keyboard(String project, String ticket, String itemKey, List<Option> options, List<Option> extras,
      int page) {
    List<List<Map<String, String>>> rows = new ArrayList<>();
    int pages = Math.max(1, (options.size() + PAGE - 1) / PAGE);
    int p = Math.max(0, Math.min(page, pages - 1));
    for (Option o : options.subList(p * PAGE, Math.min(options.size(), (p + 1) * PAGE))) {
      rows.add(List.of(button(o.label(), ref(project, ticket, o.action(), o.arg(), itemKey, o.label(), null, null))));
    }
    if (pages > 1) {
      List<Map<String, String>> nav = new ArrayList<>();
      nav.add(button(p > 0 ? "‹" : "·", ref(project, ticket, "page", String.valueOf(Math.max(0, p - 1)), itemKey, null, options,
          extras)));
      nav.add(button((p + 1) + "/" + pages, ref(project, ticket, "noop", null, null, null, null, null)));
      nav.add(button(p < pages - 1 ? "›" : "·", ref(project, ticket, "page", String.valueOf(Math.min(pages - 1, p + 1)), itemKey, null,
          options, extras)));
      rows.add(nav);
    }
    if (extras != null && !extras.isEmpty()) {
      rows.add(extras.stream().map(o -> button(o.label(), ref(project, ticket, o.action(), o.arg(), itemKey, o.label(), null, null)))
          .toList());
    }
    return Map.of("inline_keyboard", rows);
  }

  public static Map<String, String> button(String label, String ref) {
    return Map.of("text", label, "callback_data", "r:" + ref);
  }

  /** A reference of the current session; text: the label or a message waiting for its route. */
  public String ref(String project, String ticket, String action, String arg, String itemKey, String text, List<Option> options,
      List<Option> extras) {
    Instant now = clock.instant();
    if (refs.size() > 5000) {
      refs.values().removeIf(r -> r.expires().isBefore(now));
    }
    StringBuilder id = new StringBuilder();
    for (int i = 0; i < 12; i++) {
      id.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
    }
    refs.put(id.toString(), new Ref(away.session(), project, ticket, action, arg, itemKey, text, options, extras,
        now.plusSeconds(REF_HOURS * 3600)));
    return id.toString();
  }

  /** Null when unknown; the caller checks session and expiry (AC-108). */
  public Ref resolve(String id) {
    return refs.get(id);
  }

  public boolean valid(Ref r) {
    return r != null && r.session() != null && r.session().equals(away.session()) && clock.instant().isBefore(r.expires());
  }

  /**
   * Sends now, or queues it when Telegram cannot be reached (§4): a queued message older than an hour is dropped and /pending is sent
   * instead once the network is back. Returns the message id, -1 when queued or refused.
   */
  public synchronized int send(String html, Object markup, String ticketKey) {
    return deliver(new Outgoing(clock.instant(), html, markup, ticketKey, away.session()), true);
  }

  private int deliver(Outgoing o, boolean queueOnFailure) {
    String token = repo.token().orElse(null);
    TelegramSettings s = repo.read();
    if (token == null || s.chatId() == null) {
      return -1;
    }
    try {
      int id = client.send(token, s.chatId(), o.html(), o.markup(), s.quiet(LocalTime.now(clock)), null);
      if (o.ticketKey() != null) {
        messageTicket.put(id, o.ticketKey());
      }
      if (o.markup() != null && o.session() != null) {
        tracked.put(id, new Tracked(o.session(), o.ticketKey(), o.html()));
      }
      return id;
    } catch (TelegramException e) {
      if (e.kind().equals("NETWORK") && queueOnFailure) {
        outbox.addLast(o);
      } else {
        LOG.warn("Telegram không nhận tin: {}", e.getMessage());
      }
      return -1;
    }
  }

  private void retry(Instant now) {
    boolean resend;
    synchronized (this) {
      while (!outbox.isEmpty() && outbox.peekFirst().created().isBefore(now.minusSeconds(OUTBOX_MINUTES * 60))) {
        outbox.removeFirst();
        dropped = true;
      }
      while (!outbox.isEmpty()) {
        Outgoing o = outbox.peekFirst();
        if (!live() || o.session() != null && !o.session().equals(away.session())) {
          outbox.removeFirst();
          continue;
        }
        if (deliver(o, false) < 0) {
          return; // still offline; keep the order
        }
        outbox.removeFirst();
      }
      resend = dropped && live();
      dropped = false;
    }
    if (resend) {
      sendPending();
    }
  }

  /** The ticket a bot message was about, for replies (FR-217). */
  public synchronized String ticketOf(int messageId) {
    return messageTicket.get(messageId);
  }

  public synchronized String html(int messageId) {
    Tracked t = tracked.get(messageId);
    return t == null ? null : t.html();
  }

  /** A decision made: the message shows it and loses its buttons (FR-215). */
  public synchronized void finish(int messageId, String fallbackHtml, String suffix) {
    Tracked t = tracked.remove(messageId);
    String base = t != null ? t.html() : fallbackHtml;
    try {
      client.edit(repo.token().orElseThrow(), repo.read().chatId(), messageId, base + "\n\n" + suffix, null);
    } catch (TelegramException | java.util.NoSuchElementException e) {
      // the choice is made; only the old buttons stay visible
    }
  }

  public synchronized void editMarkup(int messageId, Object markup) {
    try {
      client.editMarkup(repo.token().orElseThrow(), repo.read().chatId(), messageId, markup);
    } catch (TelegramException | java.util.NoSuchElementException e) {
      // paging only
    }
  }

  /** Router messages with buttons (forms, /task) are tracked too, so OFF removes their buttons. */
  public synchronized void track(int messageId, String html, String ticketKey) {
    if (messageId > 0 && away.session() != null) {
      tracked.put(messageId, new Tracked(away.session(), ticketKey, html));
      if (ticketKey != null) {
        messageTicket.put(messageId, ticketKey);
      }
    }
  }

  // ------------------------------------------------------------------ names

  private Map<String, TaskStatus> statuses() {
    Map<String, TaskStatus> out = new HashMap<>();
    for (Project p : projects.list()) {
      if (p.error() == null && p.config() != null && !sync.readOnly(p.name())) {
        for (Task t : tasks.list(p.name())) {
          out.put(p.name() + "/" + t.id(), t.status());
        }
      }
    }
    return out;
  }

  private String title(String project, String id) {
    try {
      return pending.clean(tasks.detail(project, id).task().title(), projects.get(project).config().secrets());
    } catch (RuntimeException e) {
      return "";
    }
  }

  public static String statusName(TaskStatus s) {
    return switch (s) {
      case NEW -> "Mới";
      case ANALYSIS -> "Phân tích";
      case WAIT_APPROVAL -> "Chờ chốt giải pháp";
      case READY -> "Sẵn sàng";
      case IMPLEMENT -> "Triển khai";
      case VERIFY -> "Kiểm chứng";
      case WAIT_CONFIRM -> "Chờ duyệt kết quả";
      case DONE -> "Done";
      case PAUSED -> "Tạm dừng";
      case CANCELLED -> "Đã huỷ";
    };
  }
}
