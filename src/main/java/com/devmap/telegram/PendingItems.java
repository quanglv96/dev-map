package com.devmap.telegram;

import com.devmap.config.Project;
import com.devmap.config.ProjectService;
import com.devmap.secret.SecretsConfig;
import com.devmap.jira.JiraPushService;
import com.devmap.proposal.Proposal;
import com.devmap.proposal.ProposalService;
import com.devmap.secret.SecretMasker;
import com.devmap.sync.SyncService;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskStatus;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
  private static final Pattern QUESTIONS = Pattern.compile("^#{1,6}\\s*(câu hỏi chờ pmo|questions for (the )?pmo)",
      Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
  private static final Pattern ITEM = Pattern.compile("^\\s*(?:\\d+[.)]|[-*])\\s+(.+)");
  private static final Pattern NONE = Pattern.compile("^\\(?(không có|không còn|none|chưa có).*",
      Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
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
  private final JiraPushService jira;
  private final SecretMasker masker;
  private final StallWatchdog stalls;
  private final TelegramRepository settings;

  public PendingItems(TaskService tasks, ProjectService projects, SyncService sync, ProposalService proposals, JiraPushService jira,
      SecretMasker masker, StallWatchdog stalls, TelegramRepository settings) {
    this.settings = settings;
    this.tasks = tasks;
    this.projects = projects;
    this.sync = sync;
    this.proposals = proposals;
    this.jira = jira;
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

  private List<Item> of(String project, Task t) {
    List<Item> out = new ArrayList<>();
    SecretsConfig secrets = projects.get(project).config().secrets();
    String title = clean(t.title(), secrets);
    String since = t.updated() == null ? "" : t.updated();
    Option summary = new Option("Tóm tắt task", "summary", null);
    if (t.status() == TaskStatus.WAIT_APPROVAL) {
      String analysis = doc(project, t.id(), "analysis.md");
      List<String> lines = new ArrayList<>();
      section(analysis, "Tóm tắt").stream().limit(3).map(l -> clean(l, secrets)).filter(l -> !l.isBlank()).forEach(lines::add);
      lines.add("Mức rủi ro: " + t.riskLevel() + " · Repo: " + (t.repos().isEmpty() ? "chưa chọn" : String.join(", ", t.repos())));
      List<String> acs = acs(analysis);
      if (!acs.isEmpty()) {
        lines.add("AC: " + String.join(", ", acs));
      }
      lines.add(t.approvalRound() == 0 ? "Chốt lần đầu" : "Chốt lại · lần " + (t.approvalRound() + 1));
      out.add(new Item("gate:approve:" + t.approvalRound() + ":" + t.version(), "GATE", YELLOW, project, t.id(), title,
          "Chờ bạn chốt giải pháp", lines, null, List.of(new Option("✅ Chốt", "approve", null),
              new Option("✏️ Không chốt", "reject", null)), List.of(summary), since));
    }
    if (t.status() == TaskStatus.WAIT_CONFIRM) {
      String analysis = doc(project, t.id(), "analysis.md");
      String verify = doc(project, t.id(), "verify.md");
      List<String> lines = new ArrayList<>();
      List<String> acs = acs(analysis);
      long passed = acs.stream().filter(ac -> verify.lines().anyMatch(l -> l.contains(ac) && passes(l))).count();
      lines.add("AC đạt: " + passed + "/" + acs.size() + (acs.isEmpty() ? "" : " (" + String.join(", ", acs) + ")"));
      List<String> outside = section(verify, "Thay đổi ngoài AC");
      lines.add("Thay đổi ngoài AC: " + (outside.isEmpty() ? "không ghi" : clean(outside.get(0), secrets)));
      lines.add("Repo: " + String.join(", ", t.repos()));
      if (!settings.read().allowPush()) {
        lines.add("Push từ Telegram đang tắt: bật \"Cho phép push từ Telegram\" ở Cài đặt Telegram trên máy để có nút Chốt push.");
      }
      out.add(new Item("gate:confirm:" + t.version() + ":" + t.pushState().hashCode(), "GATE", YELLOW, project, t.id(), title,
          "SA kiểm chứng xong, chờ bạn duyệt kết quả", lines, null, confirmOptions(), List.of(summary), since));
    }
    List<String> questions = questions(doc(project, t.id(), "summary.md"));
    for (int n = 0; n < questions.size(); n++) {
      String q = questions.get(n);
      List<Option> choices = choices(q).stream().map(c -> new Option(clip(clean(c, secrets), 60), "answer", c)).toList();
      out.add(new Item("q:" + Integer.toHexString(q.hashCode()), "QUESTION", YELLOW, project, t.id(), title,
          "Agent hỏi bạn · câu " + (n + 1) + "/" + questions.size(), List.of(clean(q, secrets)), q, choices,
          List.of(new Option("Trả lời khác ✏️", "answer_other", null), summary), since));
    }
    Task.Flags f = t.flags();
    if (f.envUnavailable() != null) {
      Matcher m = Pattern.compile("\\[([^\\]]+)]").matcher(f.envUnavailable().reason());
      String step = m.find() ? m.group(1) : "bước kiểm thử";
      out.add(new Item("flag:env:" + f.envUnavailable().since(), "BLOCKED", RED, project, t.id(), title,
          "Môi trường test không chạy được", List.of("Bước: " + clean(step, secrets)), step,
          List.of(new Option("🔁 Thử lại", "retry", "env_unavailable"), new Option("⏭ Bỏ qua bước này", "skip", null)),
          List.of(summary), f.envUnavailable().since()));
    }
    if (f.agentError() != null) {
      out.add(new Item("flag:agent:" + f.agentError().since(), "BLOCKED", RED, project, t.id(), title,
          "Agent lỗi sau khi đã tự thử lại", List.of(), null, List.of(new Option("🔁 Thử lại", "retry", "agent_error"),
              new Option("⏸ Tạm dừng task", "pause", null)), List.of(summary), f.agentError().since()));
    }
    if (f.baseConflict() != null) {
      out.add(new Item("flag:base:" + f.baseConflict().since(), "BLOCKED", RED, project, t.id(), title,
          "Xung đột khi pull nhánh nền: cần xử lý trên máy", List.of(), null, List.of(), List.of(summary), f.baseConflict().since()));
    }
    if (!f.fileOverlap().isEmpty()) {
      List<Option> pick = new ArrayList<>();
      pick.add(new Option("Làm " + t.id() + " trước", "priority", t.id()));
      f.fileOverlap().forEach(o -> pick.add(new Option("Làm " + o + " trước", "priority", o)));
      out.add(new Item("flag:overlap:" + String.join(",", f.fileOverlap()), "BLOCKED", RED, project, t.id(), title,
          "Chạm cùng file với " + String.join(", ", f.fileOverlap()) + ": chọn task làm trước", List.of(), null, pick, List.of(summary),
          since));
    }
    List<Proposal> disputed = proposals.list(project, t.id()).stream().filter(p -> p.status().equals("NEEDS_PMO")
        && !p.type().equals("QUESTION")).toList();
    for (Proposal p : disputed) {
      List<String> lines = new ArrayList<>(List.of(clean(p.summary(), secrets)));
      p.views().stream().limit(2).map(v -> "• " + clip(clean(v, secrets), 200)).forEach(lines::add);
      out.add(new Item("proposal:" + p.id(), "GATE", YELLOW, project, t.id(), title, "SA và Dev cần bạn chọn phương án", lines, p.id(),
          List.of(new Option("✅ Đồng ý đề xuất", "proposal", "APPLIED"), new Option("❌ Không đồng ý", "proposal", "REJECTED")),
          List.of(summary), since));
    }
    if (f.needsPmo() != null && disputed.isEmpty() && questions.isEmpty()) {
      out.add(new Item("flag:needs:" + Integer.toHexString(f.needsPmo().hashCode()), "BLOCKED", RED, project, t.id(), title,
          "Cần bạn quyết định", List.of(clip(clean(f.needsPmo(), secrets), 300)), null,
          List.of(new Option("✏️ Trả lời vào room", "reply", null), new Option("🔁 Gỡ cờ, cho chạy tiếp", "retry", "needs_pmo")),
          List.of(summary), since));
    }
    try {
      if (!t.status().isClosed() && "push".equals(jira.card(project, t.id()).state())) {
        out.add(new Item("jira:" + t.version(), "GATE", YELLOW, project, t.id(), title, "Đẩy task lên Jira?",
            List.of("Đẩy theo bản đề xuất của DevMap; sửa cây thì làm trên máy."), null,
            List.of(new Option("⬆️ Đẩy", "jira_push", null), new Option("Bỏ qua", "jira_skip", null)), List.of(summary), since));
      }
    } catch (RuntimeException e) {
      // Jira not configured or unreadable here: nothing to ask
    }
    stalls.stall(project, t.id()).ifPresent(s -> out.add(new Item("stall:" + s.since(), "STALL", RED, project, t.id(), title,
        "Task đứng", List.of("Trạng thái: " + TelegramNotifier.statusName(t.status()), "Hoạt động cuối: " + s.last(),
            "Chẩn đoán: " + s.diagnosis()), null,
        List.of(new Option("▶️ Chạy tiếp", "continue", null), new Option("🔍 Giao SA xem lại", "sa_review", null),
            new Option("⏸ Tạm dừng task", "pause", null), new Option("🔕 Bỏ qua 1 giờ", "snooze", null)), List.of(summary), s.since())));
    return out;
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
    out.add("Trạng thái: " + TelegramNotifier.statusName(t.status()) + " · mức " + t.riskLevel());
    section(doc(project, id, "analysis.md"), "Tóm tắt").stream().map(l -> clean(l, secrets)).filter(l -> !l.isBlank()).limit(5)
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

  /** The items under "Câu hỏi chờ PMO" of summary.md, same rule as the ticket page's Questions tab. */
  public static List<String> questions(String summary) {
    List<String> out = new ArrayList<>();
    String[] lines = summary.split("\n");
    int start = -1;
    for (int i = 0; i < lines.length; i++) {
      if (QUESTIONS.matcher(lines[i]).find()) {
        start = i;
        break;
      }
    }
    if (start < 0) {
      return out;
    }
    for (int i = start + 1; i < lines.length; i++) {
      String line = lines[i];
      if (line.matches("#{1,6}\\s.*")) {
        break;
      }
      Matcher m = ITEM.matcher(line);
      if (m.find() && !NONE.matcher(m.group(1)).matches()) {
        out.add(m.group(1).strip());
      } else if (!m.find(0) && !line.isBlank() && !out.isEmpty()) {
        out.set(out.size() - 1, out.get(out.size() - 1) + " " + line.strip());
      }
    }
    return out;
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
