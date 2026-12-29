package com.devmap.telegram;

import com.devmap.config.Project;
import com.devmap.config.ProjectService;
import com.devmap.secret.SecretsConfig;
import com.devmap.env.EnvService;
import com.devmap.env.Need;
import com.devmap.proposal.ProposalService;
import com.devmap.secret.SecretMasker;
import com.devmap.sync.SyncService;
import com.devmap.ticket.Brief;
import com.devmap.ticket.Level;
import com.devmap.ticket.Question;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService;
import com.devmap.view.TicketView;
import com.devmap.view.TicketView.PmoItem;
import com.devmap.view.TicketViews;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Everything waiting for the PMO on this machine (FR-208 → FR-211), one {@link Item} per decision with a stable key: the key is the
 * "state version" of a button (§4, FR-222). A button whose item no longer exists was handled elsewhere and does nothing. Texts are
 * minimal and pass {@link #clean}: masked, no code, no machine paths (§4, AC-111).
 */
@Component
public class PendingItems {

  /** action: what the router does; arg: its parameter. Label is shown as is (already clean). */
  public record Option(String label, String action, String arg) {
  }

  /**
   * group: QUESTION | GATE | BLOCKED | STALL (FR-192 levels); icon: 🔴 blocked, 🟡 waits for a decision, ⚪ information (FR-214);
   * subject: the question text, proposal id, flag or step the actions act on. options: the choices (paged by 6); extras: fixed
   * buttons under them. since: for "oldest first".
   */
  public record Item(String key, String group, String icon, String project, String ticket, String title, String headline,
      List<String> lines, String subject, List<Option> options, List<Option> extras, String since) {

    public String ticketKey() {
      return project + "/" + ticket;
    }
  }

  static final String RED = "🔴";
  static final String YELLOW = "🟡";
  static final String WHITE = "⚪";
  /** "a) … b) …", "(1) … (2) …", "A. … B. …" inside one question. */
  private static final Pattern CHOICE = Pattern.compile("(?:^|\\s)\\(?([a-fA-F1-6])[).]\\s+(.+?)(?=\\s+\\(?[a-fA-F1-6][).]\\s|$)");
  private static final Pattern FENCE = Pattern.compile("(?s)```.*?(```|$)");
  private static final Pattern WIN_PATH = Pattern.compile("[A-Za-z]:[\\\\/][^\\s,;)]*");
  private static final Pattern UNIX_PATH = Pattern.compile("(?<![\\w.])/(?:[\\w.@-]+/)+[\\w.@-]*");
  private static final Pattern CODE_LINE = Pattern.compile("^(\\s{4,}|\\t).*|.*[;{}]\\s*$");
  private static final Pattern AC_ID = Pattern.compile("\\bAC-\\d+\\b");

  private final TaskService tasks;
  private final ProjectService projects;
  private final SyncService sync;
  private final ProposalService proposals;
  private final TicketViews views;
  private final SecretMasker masker;
  private final StallWatchdog stalls;
  private final TelegramRepository settings;
  private EnvService environment;

  @Autowired(required = false)
  public void environment(EnvService env) {
    this.environment = env;
  }

  public PendingItems(TaskService tasks, ProjectService projects, SyncService sync, ProposalService proposals, TicketViews views,
      SecretMasker masker, StallWatchdog stalls, TelegramRepository settings) {
    this.settings = settings;
    this.tasks = tasks;
    this.projects = projects;
    this.sync = sync;
    this.proposals = proposals;
    this.views = views;
    this.masker = masker;
    this.stalls = stalls;
  }

  /** Every project this machine may act on (not view-only), oldest first. */
  public List<Item> all() {
    List<Item> out = new ArrayList<>();
    for (Project p : projects.list()) {
      if (p.error() != null || p.config() == null || sync.readOnly(p.name())) {
        continue;
      }
      for (Task t : tasks.list(p.name())) {
        if (!t.status().isClosed()) {
          out.addAll(of(p.name(), t));
        }
      }
    }
    out.sort(Comparator.comparing(Item::since));
    return out;
  }

  public List<Item> of(String project, String id) {
    Task t = tasks.detail(project, id).task();
    return t.status().isClosed() ? List.of() : of(project, t);
  }

  public Optional<Item> find(String project, String id, String key) {
    try {
      return of(project, id).stream().filter(i -> i.key().equals(key)).findFirst();
    } catch (NoSuchElementException | IllegalStateException e) {
      return Optional.empty();
    }
  }

  /** INV-8: exactly the items of the ticket's summary, dressed for Telegram. A ticket that was merely not started is no reminder. */
  private List<Item> of(String project, Task t) {
    TicketView view = views.get(project, t.id());
    SecretsConfig secrets = projects.get(project).config().secrets();
    List<Item> out = new ArrayList<>();
    int questions = (int) view.pmoItems().stream().filter(i -> i.kind().equals("question")).count();
    int no = 0;
    for (PmoItem i : view.pmoItems()) {
      if (!i.kind().equals("start")) {
        no += i.kind().equals("question") ? 1 : 0;
        out.add(item(project, t, i, secrets, no, questions));
      }
    }
    return out;
  }

  private Item item(String project, Task t, PmoItem i, SecretsConfig secrets, int no, int questions) {
    String detail = i.detail() == null ? "" : clip(clean(i.detail(), secrets), 300);
    List<String> lines = new ArrayList<>(detail.isEmpty() ? List.of() : List.of(detail));
    List<Option> options = new ArrayList<>();
    List<Option> extras = new ArrayList<>(List.of(new Option("Tóm tắt task", "summary", null)));
    String group = "BLOCKED";
    String title = i.title();
    switch (i.kind()) {
      case "approve" -> {
        group = "GATE";
        lines = approveLines(project, t, detail, secrets);
        options.addAll(List.of(new Option("✅ Chốt", "approve", null), new Option("✏️ Không chốt", "reject", null)));
      }
      case "confirm" -> {
        group = "GATE";
        title = t.assist() ? "Tài liệu đã viết xong, chờ bạn duyệt" : "Đã kiểm xong, chờ bạn duyệt kết quả";
        lines = t.assist() ? List.of("Đọc tài liệu trên trang ticket") : confirmLines(project, t, secrets);
        options.addAll(t.assist() ? List.of(new Option("✅ Duyệt", "accept", null), new Option("✏️ Không đồng ý", "reject", null))
            : confirmOptions());
      }
      case "scope" -> {
        group = "GATE";
        options.add(new Option("✅ Duyệt các file này", "scope", null));
      }
      case "question" -> {
        group = "QUESTION";
        title = "Agent hỏi bạn · câu " + no + "/" + questions;
        lines = List.of(clean(i.title(), secrets));
        choices(i.title()).forEach(c -> options.add(new Option(clip(clean(c, secrets), 60), "answer", c)));
        extras.add(0, new Option("Trả lời khác ✏️", "answer_other", null));
        if (tasks.allQuestions(project, t.id()).stream().anyMatch(q -> q.status().equals(Question.ANSWERED) && !q.sent())) {
          extras.add(1, new Option("▶️ Tiếp tục với phần đã trả lời", "proceed", null));
        }
      }
      case "env" -> {
        List<Need> needs = environment == null ? List.of() : environment.card(project, t.id()).needs();
        if (!needs.isEmpty()) { // BR-31: a version or a value is typed on the machine, never in a chat (BR-34)
          lines = needs.stream().map(n -> clean(n.text(), secrets)).toList();
          if (needs.stream().allMatch(Need::ready)) {
            options.add(new Option("⬇️ Cài", "env_install", String.join("\n", needs.stream().map(Need::key).toList())));
          }
          options.addAll(List.of(new Option("🔁 Kiểm tra lại", "env_recheck", null), new Option("⏭ Bỏ qua gate", "env_skip", null)));
          break;
        }
        lines = List.of("Bước: " + clean(i.subject(), secrets));
        options.addAll(List.of(new Option("🔁 Thử lại", "retry", "env_unavailable"), new Option("⏭ Bỏ qua bước này", "skip", null)));
      }
      case "agent_error" -> {
        lines = List.of();
        options.addAll(List.of(new Option("🔁 Thử lại", "retry", "agent_error"), new Option("⏸ Tạm dừng task", "pause", null)));
      }
      case "base_conflict" -> {
        title += ": cần xử lý trên máy";
        lines = List.of();
      }
      case "sync_conflict" -> title += ": cần xử lý trên máy";
      case "overlap" -> {
        title += ": chọn task làm trước";
        lines = List.of();
        options.add(new Option("Làm " + t.id() + " trước", "priority", t.id()));
        List.of(i.subject().split(",")).forEach(o -> options.add(new Option("Làm " + o + " trước", "priority", o)));
      }
      case "proposal" -> {
        group = "GATE";
        title = "SA và Dev cần bạn chọn phương án";
        List<String> opinions = new ArrayList<>(lines);
        proposals.list(project, t.id()).stream().filter(p -> p.id().equals(i.subject())).flatMap(p -> p.views().stream()).limit(2)
            .forEach(v -> opinions.add("• " + clip(clean(v, secrets), 200)));
        lines = opinions;
        options.addAll(List.of(new Option("✅ Đồng ý đề xuất", "proposal", "APPLIED"),
            new Option("❌ Không đồng ý", "proposal", "REJECTED")));
      }
      case "needs_pmo" -> options.addAll(List.of(new Option("✏️ Trả lời vào room", "reply", null),
          new Option("🔁 Gỡ cờ, cho chạy tiếp", "retry", "needs_pmo")));
      case "dependency" -> options.add(new Option("Bỏ phụ thuộc", "retry", "depends_on"));
      case "jira" -> {
        group = "GATE";
        title = "Đẩy task lên Jira?";
        lines = List.of("Đẩy theo bản đề xuất của DevMap; sửa cây thì làm trên máy.");
        options.addAll(List.of(new Option("⬆️ Đẩy", "jira_push", null), new Option("Bỏ qua", "jira_skip", null)));
      }
      case "start_dev" -> {
        group = "STATUS";
        options.add(new Option("▶️ Triển khai", "implement", null));
      }
      case "stalled" -> {
        group = "STALL";
        lines.add(0, "Trạng thái: " + TelegramNotifier.statusName(t.status()));
        StallWatchdog.Stall s = stalls.stall(project, t.id()).orElse(null);
        if (s != null) {
          lines.addAll(List.of("Hoạt động cuối: " + s.last(), "Chẩn đoán: " + s.diagnosis()));
        }
        options.addAll(List.of(new Option("▶️ Chạy tiếp", "continue", null), new Option("🔍 Giao SA xem lại", "sa_review", null),
            new Option("⏸ Tạm dừng task", "pause", null), new Option("🔕 Bỏ qua 1 giờ", "snooze", null)));
      }
      default -> { }
    }
    return new Item(i.key(), group, List.of("GATE", "QUESTION", "STATUS").contains(group) ? YELLOW : RED, project, t.id(),
        clean(t.title(), secrets), title, lines, i.subject(), options, extras, i.since());
  }

  private List<String> approveLines(String project, Task t, String round, SecretsConfig secrets) {
    String analysis = doc(project, t.id(), tasks.requirement(project, t.id()));
    List<String> lines = new ArrayList<>();
    Brief.summary(analysis).lines().limit(3).map(l -> clean(l, secrets)).filter(l -> !l.isBlank()).forEach(lines::add);
    lines.add("Mức: " + Level.of(t).label() + " · Repo: " + (t.repos().isEmpty() ? "chưa chọn" : String.join(", ", t.repos())));
    List<String> acs = acs(analysis);
    if (!acs.isEmpty()) {
      lines.add("AC: " + String.join(", ", acs));
    }
    lines.add(round);
    return lines;
  }

  private List<String> confirmLines(String project, Task t, SecretsConfig secrets) {
    String analysis = doc(project, t.id(), tasks.requirement(project, t.id()));
    String verify = doc(project, t.id(), "verify.md");
    List<String> lines = new ArrayList<>();
    List<String> acs = acs(analysis);
    long passed = acs.stream().filter(ac -> verify.lines().anyMatch(l -> l.contains(ac) && passes(l))).count();
    lines.add("AC đạt: " + passed + "/" + acs.size() + (acs.isEmpty() ? "" : " (" + String.join(", ", acs) + ")"));
    List<String> outside = section(verify, "Thay đổi ngoài AC");
    lines.add("Thay đổi ngoài AC: " + (outside.isEmpty() ? "không ghi" : clean(outside.get(0), secrets)));
    lines.add("Repo: " + String.join(", ", t.repos()));
    String unchecked = t.checks().get(Task.GATE_UNCHECKED);
    if (unchecked != null) {
      lines.add("Quality gate: Chưa kiểm (" + clean(unchecked, secrets) + ")");
    }
    if (!settings.read().allowPush()) {
      lines.add("Push từ Telegram đang tắt: bật \"Cho phép push từ Telegram\" ở Cài đặt Telegram trên máy để có nút Chốt push.");
    }
    return lines;
  }

  /** §3.9: no push button unless telegram.allow_push is on, and then only behind the PIN (AC-110). */
  private List<Option> confirmOptions() {
    List<Option> out = new ArrayList<>();
    if (settings.read().allowPush()) {
      out.add(new Option("✅ Chốt push (cần PIN)", "push", null));
    }
    out.add(new Option("🕓 Duyệt khi tôi quay lại", "later", null));
    out.add(new Option("✏️ Không đồng ý", "reject", null));
    out.add(new Option("🧹 Code rườm rà", "verbose", null)); // FR-248
    return out;
  }

  /** FR-219: status, analysis "Tóm tắt", what waits; at most 10 lines. */
  public List<String> summary(String project, String id) {
    Task t = tasks.detail(project, id).task();
    SecretsConfig secrets = projects.get(project).config().secrets();
    List<String> out = new ArrayList<>();
    out.add("Trạng thái: " + TelegramNotifier.statusName(t.status()) + " · mức " + Level.of(t).label());
    Brief.summary(doc(project, id, tasks.requirement(project, id))).lines().map(l -> clean(l, secrets)).filter(l -> !l.isBlank()).limit(5)
        .forEach(out::add);
    of(project, id).forEach(i -> out.add("Đang chờ bạn: " + i.headline()));
    return out.subList(0, Math.min(10, out.size()));
  }

  // ------------------------------------------------------------------ text helpers

  /** §4 / AC-111: secrets masked, code blocks and code-looking lines dropped, machine paths cut, one line. */
  public String clean(String text, SecretsConfig secrets) {
    if (text == null) {
      return "";
    }
    String s = (secrets == null ? masker.mask(text) : masker.mask(text, secrets)).text();
    s = FENCE.matcher(s).replaceAll(" ");
    StringBuilder kept = new StringBuilder();
    for (String line : s.split("\\R")) {
      if (!CODE_LINE.matcher(line).matches()) {
        kept.append(line.strip()).append(' ');
      }
    }
    s = WIN_PATH.matcher(kept.toString()).replaceAll("…");
    s = UNIX_PATH.matcher(s).replaceAll("…");
    return s.replace("`", "").replaceAll("\\s+", " ").strip();
  }

  static String clip(String s, int n) {
    return s.length() <= n ? s : s.substring(0, n - 1) + "…";
  }

  /** FR-209: the options SA wrote inside a question ("a) … b) …"); fewer than two = none. */
  static List<String> choices(String question) {
    List<String> out = new ArrayList<>();
    Matcher m = CHOICE.matcher(question);
    while (m.find()) {
      out.add(m.group(2).strip().replaceAll("[,;]$", ""));
    }
    return out.size() >= 2 ? out : List.of();
  }

  private static boolean passes(String line) {
    String l = line.toLowerCase();
    return !l.contains("không đạt") && !l.contains("fail") && (l.contains("đạt") || l.contains("pass") || l.contains("✅"));
  }

  private static List<String> acs(String analysis) {
    List<String> out = new ArrayList<>();
    Matcher m = AC_ID.matcher(analysis);
    while (m.find()) {
      if (!out.contains(m.group())) {
        out.add(m.group());
      }
    }
    return out;
  }

  /** Lines of the "## <name>" section (any level 2–3 heading starting with name), blank lines dropped. */
  static List<String> section(String md, String name) {
    List<String> out = new ArrayList<>();
    boolean in = false;
    for (String line : md.split("\n")) {
      if (line.matches("#{1,3}\\s.*")) {
        if (in) {
          break;
        }
        in = line.replaceFirst("#{1,3}\\s+", "").toLowerCase().startsWith(name.toLowerCase());
        continue;
      }
      if (in && !line.isBlank()) {
        out.add(line.replaceFirst("^\\s*[-*]\\s+", ""));
      }
    }
    return out;
  }

  private String doc(String project, String id, String name) {
    try {
      return tasks.readDoc(project, id, name).content();
    } catch (NoSuchElementException | IllegalArgumentException e) {
      return "";
    }
  }
}
