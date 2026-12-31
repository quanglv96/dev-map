package com.devmap.agent;

import com.devmap.agent.AgentSession.Mode;
import com.devmap.agent.AgentSession.Role;
import com.devmap.config.CleanCodeConfig;
import com.devmap.config.ProjectService;
import com.devmap.graph.Graph;
import com.devmap.graph.Graph.Edge;
import com.devmap.graph.GraphService;
import com.devmap.graph.Utilities;
import com.devmap.rule.ConventionService;
import com.devmap.rule.RuleService;
import com.devmap.secret.SecretMasker;
import com.devmap.ticket.Brief;
import com.devmap.ticket.CleanReport;
import com.devmap.ticket.DocFormat;
import com.devmap.ticket.RequestCleaner;
import com.devmap.ticket.Question;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskStatus;
import com.devmap.ticket.TicketGitService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * Builds what one agent session receives (FR-37, AIR-09 → AIR-11, token layers 1–3 and 5).
 * System prompt: static per project and role (the SRS verbatim instructions, role rules, layering rule, approved conventions), so
 * it is identical across sessions and served from the prompt cache. Prompt: spec.json and the ticket documents, a 2-hop service
 * neighbourhood with API signatures, and the PMO's question after local cleaning. Never the chat, never task.md, never code files.
 */
@Component
class ContextBuilder {

  /** parts: FR-131, estimated tokens of each input component (system prompt pieces, ticket docs, graph, PMO question) for the token log. */
  record Context(String system, String prompt, List<String> files, Map<String, Integer> parts, Map<String, String> sent, String step) {
  }

  /** FR-131: cuts a StringBuilder into named components as it grows, in estimated tokens; a name used twice adds up. */
  private static final class Parts {
    final Map<String, Integer> sizes = new LinkedHashMap<>();
    /** FR-147: item name → hash of what the prompt carries, so a tool never sends it again in the same session. */
    final Map<String, String> sent = new LinkedHashMap<>();
    private int mark;

    void cut(String name, StringBuilder sb) {
      if (sb.length() > mark) {
        sizes.merge(name, TokenLog.estimate(sb.subSequence(mark, sb.length())), Integer::sum);
        if (name.startsWith("system:")) {
          sent.put(name, DocFormat.hash(sb.substring(mark))); // FR-149: which static part changed when the cache misses
        }
      }
      mark = sb.length();
    }
  }

  private final TaskService tasks;
  private final GraphService graphs;
  private final ConventionService conventions;
  private final RuleService rules;
  private final ProjectService projects;
  private final RequestCleaner cleaner;
  private final SecretMasker masker;
  private final TicketGitService dev;
  private final AgentPlugins plugins;

  ContextBuilder(TaskService tasks, GraphService graphs, ConventionService conventions, RuleService rules, ProjectService projects,
      RequestCleaner cleaner, SecretMasker masker, TicketGitService dev, AgentPlugins plugins) {
    this.plugins = plugins;
    this.dev = dev;
    this.tasks = tasks;
    this.graphs = graphs;
    this.conventions = conventions;
    this.rules = rules;
    this.projects = projects;
    this.cleaner = cleaner;
    this.masker = masker;
  }

  String system(String project, Role role) {
    return system(project, role, null, new Parts(), null);
  }

  /** mode SIMPLIFY has its own instructions; id: whose repos' utilities close the prompt (FR-225), null for none. */
  private String system(String project, Role role, Mode mode, Parts p, String id) {
    StringBuilder sb = new StringBuilder();
    List<String> files = mode == Mode.SIMPLIFY ? List.of("ponytail.md", "simplify.md")
        : List.of("execution.md", "workflow.md", "ponytail.md", "docs-format.md", role == Role.SA ? "sa.md" : "dev.md");
    files.forEach(f -> sb.append(resource(f)).append("\n\n"));
    if (projects.self(project) != null && mode != Mode.SIMPLIFY) {
      sb.append(resource("self.md")).append("\n\n"); // SD-13, SD-14
    }
    p.cut("system:prompt", sb);
    // FR-148: static parts in a fixed order, byte-identical between calls (no time, ticket or machine path; sorted lists)
    sb.append("# Coding convention (conventions.md)\n\n");
    String conv = conventions.view(project).content();
    sb.append(conv == null || conv.isBlank() ? "(chưa có; theo phong cách code xung quanh)" : conv.strip()).append("\n\n");
    p.cut("system:conventions", sb);
    sb.append("# Quy tắc kiến trúc của dự án ").append(project).append("\n\n")
        .append("- Tách lớp bắt buộc: Controller → Service → Repository; Controller không import/gọi Repository (quality gate chặn).\n")
        .append("- Mẫu commit: `").append(rules.projectDefault(project).git().commitTemplate()).append("`; mọi commit mang mã ticket.\n")
        .append("- Không push, không force-push; branch được bảo vệ: ").append(new java.util.TreeSet<>(rules.protectedBranches(project)))
        .append(".\n")
        .append("- Repo của dự án: ").append(projects.get(project).config().repos().stream().map(r -> r.name() + "@" + r.baseBranch())
            .sorted().toList()).append(".\n")
        .append("- Thư mục tham khảo (chỉ đọc, ngoài repo dự án; list_reference/read_reference, đọc được cả Excel): ")
        .append(new java.util.TreeSet<>(projects.references(project).keySet())).append(".\n");
    p.cut("system:rules", sb);
    // FR-114 / FR-150: the newest lessons only, so the cached part stays bounded; older tagged ones join a matching session prompt
    String lessons = tasks.lessons(project, projects.get(project).config().docs().lessonsLimit(), "").recent();
    if (!lessons.isBlank()) {
      sb.append("\n# Bài học của dự án (lessons.md: lỗi đã lọt trước đây, kiểm lại khi làm task mới)\n\n").append(lessons);
      p.cut("system:lessons", sb);
    }
    String granted = plugins.system(role);
    if (!granted.isEmpty()) {
      sb.append("\n\n").append(granted);
      p.cut("system:plugins", sb);
    }
    String shared = id == null ? "" : utilities(project, id);
    if (!shared.isEmpty()) { // last: it follows the ticket's repos, everything above stays the same for every ticket
      sb.append(shared);
      p.cut("system:utilities", sb);
    }
    return masker.mask(sb.toString(), projects.get(project).config().secrets()).text();
  }

  /**
   * FR-225: what the ticket's repos already offer, within max_tokens_per_repo. Over it: the most called ones take half the room, then
   * those of the ticket's own services, then the most called again.
   */
  private String utilities(String project, String id) {
    CleanCodeConfig cfg = projects.get(project).config().cleanCode();
    if (!cfg.enabled() || cfg.utilities().maxTokensPerRepo() == 0) {
      return "";
    }
    StringBuilder sb = new StringBuilder();
    for (String repo : new java.util.TreeSet<>(tasks.detail(project, id).task().repos())) {
      List<Utilities.Utility> all;
      List<String> services;
      try {
        all = graphs.utilities(project, repo);
        services = graphs.ticketServices(project, id);
      } catch (RuntimeException e) {
        continue; // no index yet
      }
      int room = cfg.utilities().maxTokensPerRepo();
      Set<Utilities.Utility> kept = new LinkedHashSet<>();
      if (cost(all) <= room) {
        kept.addAll(all);
      } else {
        fill(kept, all, room / 2);
        fill(kept, all.stream().filter(u -> services.contains("svc:" + rules.serviceOf(project, repo, u.file()))).toList(), room);
        fill(kept, all, room);
      }
      if (!kept.isEmpty()) {
        sb.append("\n## ").append(repo).append("\n");
        kept.stream().sorted(java.util.Comparator.comparing(Utilities.Utility::symbol).thenComparing(Utilities.Utility::signature))
            .forEach(u -> sb.append(utility(u)));
      }
    }
    return sb.isEmpty() ? "" : "\n\n# Tiện ích dùng chung (đã có trong repo: gọi lại, không viết lại; tìm thêm bằng find_similar)\n" + sb;
  }

  private static void fill(Set<Utilities.Utility> kept, List<Utilities.Utility> from, int room) {
    int used = cost(kept);
    for (Utilities.Utility u : from) {
      int n = TokenLog.estimate(utility(u));
      if (!kept.contains(u) && used + n <= room) {
        kept.add(u);
        used += n;
      }
    }
  }

  private static int cost(java.util.Collection<Utilities.Utility> list) {
    return list.stream().mapToInt(u -> TokenLog.estimate(utility(u))).sum();
  }

  private static String utility(Utilities.Utility u) {
    return "- " + u.symbol() + " | " + u + "\n";
  }

  private static final int MAX_QUESTIONS = 20;

  /** What the PMO already answered or need not answer, and what still waits; text: what the prompt tells anyway (by question id). */
  private String questions(String project, String id, String text, Mode mode) {
    StringBuilder sb = new StringBuilder();
    List<Question> all = tasks.allQuestions(project, id).stream().filter(q -> text == null || !text.contains(q.id() + "."))
        .filter(q -> mode != Mode.VERIFY || q.status().equals(Question.ANSWERED)).toList();
    all.stream().skip(Math.max(0, all.size() - MAX_QUESTIONS)).forEach(q -> sb.append("- ").append(q.id()).append(". ").append(q.text())
        .append(q.open() ? " → đang chờ PMO trả lời" : q.status().equals(Question.ANSWERED) ? " → PMO: " + q.answer()
            : " → đã đóng (" + q.reason() + ")").append('\n'));
    return sb.isEmpty() ? "" : "\n## Câu hỏi đã gửi PMO (không hỏi lại)\n\n" + sb;
  }

  private static final int MAX_DIFF = 60_000;

  /** FR-241: the diff, what the clean gate said, the AC and the PMO's reason; never Dev's own account of the code. */
  Context buildSimplify(String project, String id, String reason, List<String> notes, int sessionNo) {
    Task t = tasks.detail(project, id).task();
    List<String> files = new ArrayList<>();
    Parts p = new Parts();
    StringBuilder sb = new StringBuilder("# Phiên Rút gọn · ").append(id).append(" · #").append(sessionNo).append("\n\nRepo ")
        .append(t.repos()).append(". Test và cổng gọn đã đạt trên code này.\n");
    p.cut("ticket", sb);
    if (reason != null && !reason.isBlank()) {
      sb.append("\n## PMO yêu cầu sửa (làm trước)\n\n").append(reason).append('\n');
      p.cut("pmo", sb);
    }
    String req = tasks.requirement(project, id);
    DocFormat.Section ac = DocFormat.section(req, raw(project, id, req), "ac");
    if (ac != null) {
      files.add(req + "#ac");
      sb.append("\n## Tiêu chí nghiệm thu\n\n").append(ac.text().strip()).append('\n');
      p.cut("doc:" + req + "#ac", sb);
    }
    CleanReport clean = tasks.clean(project, id);
    if (clean != null) {
      sb.append("\n## Cổng gọn\n\n");
      clean.repos().forEach(r -> r.over()
          .forEach(o -> sb.append("- ").append(r.repo()).append(": vượt ước lượng, ").append(o).append('\n')));
      clean.violations().forEach(v -> sb.append("- ").append(v).append('\n'));
      sb.append("- Diff hiện tại: +").append(clean.numbers().added()).append("/-").append(clean.numbers().removed())
          .append(" dòng, độ phức tạp thêm ").append(clean.numbers().complexity()).append('\n');
      p.cut("clean", sb);
    }
    for (TicketGitService.RepoView r : dev.view(project, id).repos()) {
      if (r.head() == null || !t.repos().contains(r.repo())) {
        continue;
      }
      String diff = AgentTools.withoutSecretFiles(dev.diff(project, id, r.repo()));
      sb.append("\n## Diff ").append(r.repo()).append("\n\n```diff\n").append(diff.length() <= MAX_DIFF ? diff.strip()
          : diff.substring(0, MAX_DIFF) + "\n…(đã cắt; xem tiếp bằng git_diff với file)").append("\n```\n");
      p.cut("diff", sb);
    }
    sb.append(notes(notes)).append("\n## Nhiệm vụ\n\nLàm diff nhỏ hơn, hành vi không đổi. Không có gì đáng bỏ thì kết thúc ngay.\n");
    p.cut("task", sb);
    return context(project, id, Role.DEV, Mode.SIMPLIFY, sb, files, p, "dev.simplify");
  }

  private com.devmap.ticket.OutputService outputs;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void outputs(com.devmap.ticket.OutputService service) {
    this.outputs = service;
  }

  private static final int MAX_OUTPUT = 24_000;

  /** BR-41: a question, a document or a scan: its own short prompt; no code workflow, conventions, brief or plan. */
  Context buildAssist(String project, String id, Mode mode, String question, List<String> notes, int sessionNo) {
    Task t = tasks.detail(project, id).task();
    com.devmap.ticket.Level level = com.devmap.ticket.Level.of(t);
    Parts p = new Parts();
    StringBuilder sb = new StringBuilder("# Phiên mới · SA · ").append(id).append(" · câu hỏi #").append(sessionNo)
        .append("\n\nKhông có lịch sử chat: mọi ngữ cảnh ở dưới và trong công cụ devmap.\nTicket mức **").append(level.label())
        .append("**, trạng thái `").append(t.status().code()).append("`").append(t.repos().isEmpty() ? "" : ", repo liên quan "
        + t.repos()).append(".\n");
    p.cut("ticket", sb);
    sb.append("\n## Yêu cầu của PMO (spec.json)\n\n").append(raw(project, id, "spec.json").strip()).append('\n');
    p.cut("doc:spec.json", sb);
    List<String> files = new ArrayList<>(List.of("spec.json"));
    int room = MAX_OUTPUT;
    for (com.devmap.ticket.OutputService.Output o : outputs == null ? List.<com.devmap.ticket.OutputService.Output>of()
        : outputs.list(project, id)) {
      String text = outputs.read(project, id, o.name(), 0).content();
      sb.append("\n## Đã ghi: output/").append(o.name()).append(" (v").append(o.versions()).append(")\n\n");
      if (text.length() <= room) {
        sb.append(text.strip()).append('\n');
        room -= text.length();
        files.add("output/" + o.name());
      } else {
        sb.append("(").append(text.length()).append(" ký tự, không nạp vì quá dài)\n");
      }
      p.cut("output:" + o.name(), sb);
    }
    sb.append(questions(project, id, question, mode)).append(notes(notes));
    String asked = "";
    if (question != null && !question.isBlank()) {
      RequestCleaner.Cleaned c = cleaner.clean(question);
      asked = c.summary().isBlank() ? question : c.summary();
      sb.append("\n## Việc của phiên này\n\n").append(asked).append('\n');
      c.constraints().forEach(x -> sb.append("- Ràng buộc: ").append(x).append('\n'));
    }
    p.cut("task", sb);
    StringBuilder sys = new StringBuilder(resource("assist.md")).append("\n\n# Dự án ").append(project).append("\n\n- Repo: ")
        .append(projects.get(project).config().repos().stream().map(r -> r.name() + "@" + r.baseBranch()).sorted().toList())
        .append("\n- Thư mục tham khảo (chỉ đọc): ").append(new java.util.TreeSet<>(projects.references(project).keySet())).append('\n');
    Parts sp = new Parts();
    sp.cut("system:assist", sys);
    Map<String, Integer> parts = new LinkedHashMap<>(sp.sizes);
    parts.putAll(p.sizes);
    p.sent.putAll(sp.sent);
    var secrets = projects.get(project).config().secrets();
    return new Context(masker.mask(sys.toString(), secrets).text(), masker.mask(sb.toString(), secrets).text(), files, parts, p.sent,
        "sa.assist");
  }

  /** notes: what DevMap did before the session (pull, full scan, PMO's own edits). */
  Context build(String project, String id, Role role, Mode mode, String question, List<String> notes, int sessionNo) {
    Task t = tasks.detail(project, id).task();
    List<String> files = new ArrayList<>();
    Parts p = new Parts();
    StringBuilder sb = new StringBuilder("# Phiên mới · ").append(role).append(" · ").append(id).append(" · câu hỏi #").append(sessionNo)
        .append("\n\nKhông có lịch sử chat: mọi ngữ cảnh ở dưới và trong công cụ devmap.\n")
        .append("Ticket: ").append(t.type()).append(", trạng thái `").append(t.status().code()).append("`, repo ").append(t.repos())
        .append(dev.view(project, id).direct() ? ", code trên nhánh đang checkout của repo (PMO chọn, không tạo branch ticket)"
            : ", branch `" + t.branch() + "`").append(", mở lại ").append(t.reopened()).append(" lần.\n");
    sb.append(oldLayout(project, id));
    var opt = tasks.options(project, id); // CR-05: the PMO's choices on the create form
    if (opt.pmoTest()) {
      sb.append("PMO tự test: không dựng môi trường hay chạy smoke/integration test. SA ghi mục \"Hướng dẫn PMO tự test\" trong "
          + "verify.md: cách chạy service, từng bước theo AC, kết quả mong đợi.\n");
    }
    if (opt.apiTest() && role == Role.DEV) {
      sb.append("PMO cần bộ test API: ghi api-tests.md, mỗi AC một lệnh curl chạy được (URL dạng {{baseUrl}}/..., header, body mẫu, "
          + "kết quả mong đợi); không ghi token hay mật khẩu thật, dùng {{token}}. Postman nhập thẳng curl (Import → Raw text).\n");
    }
    p.cut("ticket", sb);
    String step = step(role, mode, t.status(), !raw(project, id, tasks.requirement(project, id)).isBlank());
    Map<String, String> tail = new LinkedHashMap<>();
    if (mode == Mode.VERIFY) {
      List<String> approved = dev.approved(project, id); // what history.md used to tell: never loaded (FR-147)
      if (!approved.isEmpty()) {
        tail.put("approved", "\n## File PMO đã duyệt qua thẻ duyệt (không tính là lệch phạm vi)\n\n" + String.join(", ", approved)
            + "\n");
      }
      String waived = t.checks().get(Task.GATE_UNCHECKED);
      if (waived != null) { // the PMO's decision: sending the ticket back for want of a test run would undo it
        tail.put("waived", "\n## PMO đã cho đi tiếp khi chưa có kết quả gate\n\nLý do: " + waived + ". Kiểm bằng đọc code. AC chưa có lần "
            + "chạy test nào thì ghi kết quả \"" + Brief.UNCHECKED + "\" và dẫn file evidence/…-gate-waived.md hoặc lần gate gần nhất. "
            + "**Không trả về Dev chỉ vì thiếu kết quả test hay thiếu môi trường**, không hỏi PMO chạy gate; chỉ trả về khi code sai, "
            + "thiếu hoặc ngoài phạm vi.\n");
      }
    }
    tail.put("questions", questions(project, id, question, mode));
    tail.put("notes", notes(notes));
    String use = plugins.stepLine(role, mode, t.status());
    tail.put("task", "\n## Nhiệm vụ\n\n" + Brief.named(task(role, mode, t), tasks.requirement(project, id)) + "\n"
        + (use.isEmpty() ? "" : use + "\n"));
    String asked = "";
    if (question != null && !question.isBlank()) {
      RequestCleaner.Cleaned c = cleaner.clean(question);
      asked = Brief.named(c.summary().isBlank() ? question : c.summary(), tasks.requirement(project, id));
      StringBuilder pmo = new StringBuilder("\n## Câu hỏi của PMO (đã làm sạch cục bộ)\n\n").append(asked).append('\n');
      c.constraints().forEach(x -> pmo.append("- Ràng buộc: ").append(x).append('\n'));
      tail.put("pmo", pmo.toString());
    }
    List<String> older = tasks.lessons(project, projects.get(project).config().docs().lessonsLimit(), raw(project, id, "spec.json")
        + " " + asked).older(); // FR-150: older lessons only when their tags match the ticket
    if (!older.isEmpty()) {
      tail.put("lessons", "\n## Bài học cũ liên quan (thẻ khớp ticket)\n\n" + String.join("\n", older) + "\n");
    }
    load(project, id, mode, step, asked, sb, tail, files, p);
    return context(project, id, role, mode, sb, files, p, step);
  }

  /** FR-144: role · step, the key of the docs.context and docs.budget tables. */
  static String step(Role role, Mode mode, TaskStatus status, boolean analysed) {
    if (mode == Mode.VERIFY) {
      return "sa.verify";
    }
    if (role == Role.DEV) {
      return status == TaskStatus.READY || status == TaskStatus.IMPLEMENT ? "dev.implement" : "dev.answer";
    }
    if (status == TaskStatus.NEW || status == TaskStatus.ANALYSIS) {
      return analysed ? "sa.reanalysis" : "sa.first";
    }
    return "sa.answer";
  }

  /** One thing the prompt can load (FR-144): its name in the table, the heading it goes under, its text. */
  private record Item(String name, String heading, String text) {
    int tokens() {
      return TokenLog.estimate(heading) + TokenLog.estimate(text) + 2;
    }
  }

  /**
   * FR-144 → FR-147: loads the items of the step's table in priority order, within the step's budget: over it, whole items go from
   * the end of the list and the prompt and the token log name them. Then the sections left out (doc_get), then tail (always sent).
   * Never history.md, task.md, old versions or the chat; a verification never gets Dev's own account (FR-113).
   */
  private void load(String project, String id, Mode mode, String step, String asked, StringBuilder sb, Map<String, String> tail,
      List<String> files, Parts p) {
    var cfg = projects.get(project).config().docs();
    Map<String, String> docs = new LinkedHashMap<>();
    for (String name : com.devmap.ticket.TaskDocs.ALL) {
      if (!name.equals("task.md") && !name.equals("history.md") && !(mode == Mode.VERIFY && FR113.contains(name))) {
        docs.put(name, raw(project, id, name));
      }
    }
    Map<String, Item> items = new LinkedHashMap<>();
    for (String ref : cfg.load(step).stream().flatMap(r -> Brief.refs(r, tasks.requirement(project, id)).stream()).distinct().toList()) {
      resolve(project, id, ref, asked, docs).forEach(i -> items.putIfAbsent(i.name(), i));
    }
    StringBuilder index = new StringBuilder();
    for (DocFormat.Entry e : DocFormat.index(docs)) {
      if (e.id().contains("#") && !items.containsKey(e.id()) && !items.containsKey(e.file())) {
        index.append("- ").append(e.id()).append(" · ").append(e.title()).append(" · ").append(e.tokens()).append(" token\n");
      }
    }
    emit(sb, new ArrayList<>(items.values()), index.toString(), tail, cfg.budget(step), files, p);
  }

  /** FR-146: whole items from the end go while over budget; the prompt and the token log ("dropped:…") name them. */
  private static void emit(StringBuilder sb, List<Item> kept, String index, Map<String, String> tail, int budgetTokens, List<String> files,
      Parts p) {
    int budget = budgetTokens - 60; // 60: the line naming dropped items
    int used = TokenLog.estimate(sb) + TokenLog.estimate(index) + TokenLog.estimate(String.join("", tail.values()))
        + kept.stream().mapToInt(Item::tokens).sum();
    List<String> dropped = new ArrayList<>();
    while (used > budget && !kept.isEmpty()) {
      Item last = kept.remove(kept.size() - 1);
      used -= last.tokens();
      dropped.add(0, last.name());
      p.sizes.put("dropped:" + last.name(), 0);
    }
    if (used > budget) {
      p.sizes.put("budget:over", used - budget);
    }
    for (Item i : kept) {
      files.add(i.name());
      sb.append("\n## ").append(i.heading()).append("\n\n").append(i.text().strip()).append('\n');
      p.cut(i.name().equals("graph") ? "graph" : "doc:" + i.name(), sb);
      p.sent.put(i.name(), DocFormat.hash(i.text().strip()));
    }
    if (!index.isEmpty() || !dropped.isEmpty()) {
      sb.append("\n## Mục chưa nạp (lấy bằng doc_get khi cần; doc_index cho cả AC/BR/D/T/R)\n\n").append(index);
      if (!dropped.isEmpty()) {
        sb.append("- Bỏ vì vượt ngân sách ").append(budgetTokens).append(" token: ").append(String.join(", ", dropped)).append('\n');
      }
      p.cut("index", sb);
    }
    tail.forEach((name, text) -> {
      sb.append(text);
      p.cut(name, sb);
    });
  }

  private static String notes(List<String> notes) {
    StringBuilder sb = new StringBuilder();
    if (!notes.isEmpty()) {
      sb.append("\n## DevMap đã làm trước phiên này\n\n");
      notes.forEach(n -> sb.append("- ").append(n).append('\n'));
    }
    return sb.toString();
  }

  /** Documents a verification never reads: Dev's own account (FR-113). */
  private static final Set<String> FR113 = Set.of("summary.md", "trace.md");

  /** A table entry → items: a document, a section ("plan.md#t"), graph, or asked (sections and ids the question names). */
  private List<Item> resolve(String project, String id, String ref, String asked, Map<String, String> docs) {
    if (ref.equals("graph")) {
      String g = graphContext(project, id);
      return g.isEmpty() ? List.of() : List.of(new Item("graph", "Graph quanh module đích (tối đa 2 tầng, chỉ chữ ký)", g));
    }
    if (ref.equals("asked")) {
      return asked(asked, docs);
    }
    int hash = ref.indexOf('#');
    String name = hash < 0 ? ref : ref.substring(0, hash);
    String content = docs.getOrDefault(name, "");
    if (content.isBlank()) {
      return List.of();
    }
    DocFormat.Section sec = hash < 0 ? null : DocFormat.section(name, content, ref.substring(hash + 1));
    if (hash < 0 || sec == null && !DocFormat.hasRequiredSection(name, content)) {
      return List.of(new Item(name, name, DocFormat.body(content))); // old layout (not migrated): the whole document, as before
    }
    return sec == null || sec.text().isBlank() ? List.of() : List.of(new Item(ref, name + " · " + sec.title(), sec.text()));
  }

  /** "sa.answer": the ids the question names (AC-2, D-1) and the sections whose title it uses ("rủi ro", "giải pháp"). */
  private static List<Item> asked(String question, Map<String, String> docs) {
    if (question == null || question.isBlank()) {
      return List.of();
    }
    String q = DocFormat.fold(question);
    Set<String> ids = new LinkedHashSet<>();
    java.util.regex.Matcher m = DocFormat.REF.matcher(question.toUpperCase(java.util.Locale.ROOT));
    while (m.find()) {
      ids.add(m.group());
    }
    List<Item> out = new ArrayList<>();
    docs.forEach((name, content) -> {
      if (content.isBlank() || !DocFormat.hasFormat(name)) {
        return;
      }
      for (DocFormat.Section s : DocFormat.sections(name, content)) {
        String title = DocFormat.fold(s.title());
        if (title.length() >= 4 && q.contains(title) && !s.text().isBlank()) {
          out.add(new Item(name + "#" + s.id(), name + " · " + s.title(), s.text()));
        }
      }
      for (DocFormat.Obj o : DocFormat.objects(name, content)) {
        if (ids.contains(o.id())) {
          out.add(new Item(o.id(), o.id() + " (" + name + ")", o.text()));
        }
      }
    });
    return out;
  }

  /**
   * FR-78: a session started by an event gets only the change (proposal or document diff), the document sections its refs name, and
   * the signatures around its location; never the whole ticket documents, never the chat. The system prompt is the role's usual
   * one, so the prompt cache still serves it.
   */
  Context buildSync(String project, String id, Role role, AgentService.Trigger trigger, List<String> notes, int sessionNo) {
    Task t = tasks.detail(project, id).task();
    List<String> files = new ArrayList<>();
    Parts p = new Parts();
    StringBuilder sb = new StringBuilder("# Phiên tự kích hoạt · ").append(role).append(" · ").append(id).append(" · sự kiện ")
        .append(trigger.kind()).append(" · #").append(sessionNo)
        .append("\n\nKhông có lịch sử chat, không có toàn bộ tài liệu ticket: chỉ phần thay đổi dưới đây. Cần thêm thì dùng ")
        .append("get_ticket_docs / get_snippet cho đúng đoạn cần, tối đa 2–3 tầng.\n")
        .append("Ticket: ").append(t.type()).append(", trạng thái `").append(t.status().code()).append("`, repo ").append(t.repos())
        .append(", branch `").append(t.branch()).append("`.\n").append(oldLayout(project, id));
    p.cut("ticket", sb);
    Map<String, String> docs = new LinkedHashMap<>();
    for (String name : List.of("spec.json", "summary.md", tasks.requirement(project, id), "plan.md", "verify.md", "changes.md")) {
      docs.put(name, raw(project, id, name));
    }
    List<Item> items = new ArrayList<>();
    for (String ref : projects.get(project).config().docs().load("sync")) {
      switch (ref) {
        case "change" -> { } // always sent, in the tail
        case "refs" -> {
          for (String r : trigger.refs().stream().flatMap(x -> Brief.refs(x, tasks.requirement(project, id)).stream()).toList()) {
            String section = section(project, id, r);
            if (!section.isBlank()) {
              items.add(new Item(r, "Đoạn tài liệu liên quan · " + r, section));
            }
          }
        }
        case "location" -> {
          String code = locationContext(project, trigger.location());
          if (!code.isBlank()) {
            items.add(new Item("graph", "Chữ ký code liên quan (theo location, 1 tầng)", code));
          }
        }
        default -> Brief.refs(ref, tasks.requirement(project, id)).forEach(r -> items.addAll(resolve(project, id, r, "", docs)));
      }
    }
    Map<String, String> tail = new LinkedHashMap<>();
    tail.put("change", "\n## Thay đổi cần xử lý\n\n" + (trigger.change() == null || trigger.change().isBlank() ? "(không có)"
        : trigger.change()) + "\n");
    tail.put("questions", questions(project, id, trigger.change(), Mode.SYNC));
    tail.put("notes", notes(notes));
    tail.put("task", "\n## Nhiệm vụ\n\n" + Brief.named(trigger.task(), tasks.requirement(project, id))
        + " Luôn ghi summary.md cuối phiên (chỉ sửa mục của mình: "
        + "write_ticket_doc với section).\n" + plugins.stepLine(role, Mode.SYNC, t.status()) + "\n");
    emit(sb, items, "", tail, projects.get(project).config().docs().budget("sync"), files, p);
    return context(project, id, role, Mode.SYNC, sb, files, p, "sync." + trigger.kind());
  }

  private Context context(String project, String id, Role role, Mode mode, StringBuilder sb, List<String> files, Parts p, String step) {
    Parts sys = new Parts();
    String system = system(project, role, mode, sys, id);
    Map<String, Integer> parts = new LinkedHashMap<>(sys.sizes);
    parts.putAll(p.sizes);
    p.sent.putAll(sys.sent);
    return new Context(system, masker.mask(sb.toString(), projects.get(project).config().secrets()).text(), files,
        parts, p.sent, step);
  }

  /** "analysis.md#AC-2": the heading or line naming AC-2 and what follows it up to the next heading of that level (max 40 lines). */
  private String section(String project, String id, String ref) {
    int hash = ref.indexOf('#');
    if (hash < 0) {
      return ""; // a whole document is never sent (FR-78)
    }
    String name = ref.substring(0, hash).strip();
    String anchor = ref.substring(hash + 1).strip().toLowerCase(java.util.Locale.ROOT);
    if (!com.devmap.ticket.TaskRepository.isDocName(name) || name.equals("task.md") || anchor.isEmpty()) {
      return "";
    }
    String[] lines = doc(project, id, name).split("\n", -1);
    for (int i = 0; i < lines.length; i++) {
      if (!lines[i].toLowerCase(java.util.Locale.ROOT).contains(anchor)) {
        continue;
      }
      StringBuilder out = new StringBuilder(lines[i]).append('\n');
      boolean heading = lines[i].startsWith("#");
      int level = heading ? lines[i].indexOf(' ') : 0;
      for (int j = i + 1; j < lines.length && j < i + 40; j++) {
        int l = lines[j].startsWith("#") ? lines[j].indexOf(' ') : 0;
        // a heading runs to the next heading of its level; a list line or table row only takes its indented sub-lines
        if (heading ? l > 0 && l <= level : lines[j].isBlank() || !Character.isWhitespace(lines[j].charAt(0))) {
          break;
        }
        out.append(lines[j]).append('\n');
      }
      return out.toString();
    }
    return "";
  }

  /** Signatures of the file the location names, and the graph nodes next to its method (depth 1). */
  private String locationContext(String project, com.devmap.proposal.Proposal.Location loc) {
    if (loc == null || loc.repo() == null || loc.file() == null) {
      return "";
    }
    try {
      Graph g = graphs.graph(project);
      StringBuilder sb = new StringBuilder();
      g.nodesIn(loc.repo(), loc.file()).stream().limit(40).forEach(n -> sb.append("- ").append(n.id()).append(" | ")
          .append(n.signature() == null ? n.kind() : n.signature()).append('\n'));
      if (loc.signature() != null && !loc.signature().isBlank()) {
        List<Graph.Node> hits = g.search(loc.signature(), 3);
        if (!hits.isEmpty()) {
          Graph.Subgraph sub = g.neighborhood(hits.stream().map(Graph.Node::id).toList(), 1, Graph.Direction.BOTH, 30);
          sub.edges().forEach(e -> sb.append("- ").append(e.from()).append(" -").append(e.type()).append("-> ").append(e.to())
              .append('\n'));
        }
      }
      return sb.toString();
    } catch (RuntimeException e) {
      return ""; // no index: the agent can still search_graph
    }
  }

  /** BR-24: the prompts describe brief.md; a ticket from before is told what it has instead. */
  private String oldLayout(String project, String id) {
    return tasks.requirement(project, id).equals(Brief.DOC) ? ""
        : "Ticket này theo định dạng cũ: tài liệu yêu cầu là analysis.md (Tóm tắt, "
        + "Phạm vi, Business rule, Tiêu chí nghiệm thu, Ca kiểm thử, Câu hỏi đã chốt; mã AC-n, BR-n, Q-n, TC-n). Chỗ nào hướng dẫn nói "
        + "brief.md thì dùng analysis.md, không tạo brief.md.\n";
  }

  private static String task(Role role, Mode mode, Task t) {
    if (t.status().isClosed()) {
      return "Ticket ĐÃ ĐÓNG: phiên này chỉ đọc. Trả lời ngay trong câu trả lời; không ghi tài liệu, không đổi trạng thái, không đặt câu "
          + "hỏi chờ PMO (DevMap từ chối). Việc cần làm thêm thì nêu là gợi ý, PMO sẽ tạo ticket mới hoặc mở lại ticket này.";
    }
    if (mode == Mode.VERIFY) {
      return "KIỂM CHỨNG: Dev báo xong. Đối chiếu AC với diff ở mọi repo, ghi verify.md, rồi set_status wait_confirm hoặc implement.";
    }
    if (role == Role.DEV && t.status() != TaskStatus.READY && t.status() != TaskStatus.IMPLEMENT) {
      return "PMO CHƯA CHỐT giải pháp: chỉ trả lời câu hỏi và ghi phát hiện/đề xuất bằng write_proposal (FR-73). Không sửa code, "
          + "không chạy gate: DevMap từ chối mọi thao tác sửa code trước khi chốt.";
    }
    if (role == Role.DEV) {
      return "TRIỂN KHAI theo plan.md đã chốt, test từ AC, quality gate, rồi set_status verify (không commit: "
          + "DevMap chỉ commit một lần khi PMO xác nhận push). Phát hiện bug hay cần đổi giải "
          + "pháp thì ghi write_proposal (SA tự cập nhật tài liệu), không tự đổi phạm vi.";
    }
    String what = switch (t.status()) {
      case NEW, ANALYSIS -> "PHÂN TÍCH theo action_type trong spec.json; hỏi lại nếu mơ hồ; đủ rồi thì ghi brief.md, plan.md, "
          + "summary.md và set_status wait_approval.";
      default -> "Trả lời câu hỏi của PMO. Phương án đã chốt thì không sửa brief.md, plan.md trong phiên này.";
    };
    // a follow-up question must not rebuild the impact table: that is the graph sweep that costs tokens on every answer
    String known = t.repos().isEmpty() ? "" : " Service ảnh hưởng đã xác định " + t.repos()
        + " (bảng trong plan.md/summary.md): không quét lại graph, chỉ tra điểm mới PMO nêu; set_repos chỉ khi phạm vi đổi.";
    return what + known + " Luôn ghi summary.md cuối phiên.";
  }

  /** Token layer 2: services of the ticket, their service-level dependencies 2 hops out, and their API signatures. */
  private String graphContext(String project, String id) {
    Graph g = graphs.graph(project);
    List<String> seeds = graphs.ticketServices(project, id);
    if (seeds.isEmpty()) {
      return "";
    }
    Graph.Subgraph level = g.serviceLevel();
    Set<String> reached = new LinkedHashSet<>(seeds);
    Set<Edge> shown = new LinkedHashSet<>();
    for (int hop = 0; hop < 2; hop++) {
      for (Edge e : level.edges()) {
        if (reached.contains(e.from()) || reached.contains(e.to())) {
          shown.add(e);
        }
      }
      shown.forEach(e -> {
        reached.add(e.from());
        reached.add(e.to());
      });
    }
    StringBuilder sb = new StringBuilder("Service của ticket: ").append(seeds).append('\n');
    shown.stream().limit(40).forEach(e -> sb.append("- ").append(e.from()).append(" -").append(e.type()).append("/").append(e.confidence())
        .append("-> ").append(e.to()).append('\n'));
    for (String svc : seeds) {
      g.serviceDetail(svc).nodes().stream().filter(n -> n.kind().equals("api") && n.service() != null && svc.equals("svc:" + n.service()))
          .limit(30).forEach(n -> sb.append("- ").append(n.id()).append(" | ").append(n.signature()).append('\n'));
    }
    if (g.nodeCount() <= seeds.size() * 3 && shown.isEmpty()) {
      sb.append("(Graph chưa có chỉ mục chữ ký: dùng search_graph; PMO có thể bật \"Quét toàn bộ dự án\" cho một câu hỏi.)\n");
    }
    return sb.toString();
  }

  private String doc(String project, String id, String name) {
    return DocFormat.body(raw(project, id, name));
  }

  /** The stored document, front matter included; "" when absent. */
  private String raw(String project, String id, String name) {
    try {
      return tasks.readDoc(project, id, name).content();
    } catch (NoSuchElementException e) {
      return "";
    }
  }

  private static String resource(String name) {
    try {
      // The app's own class loader: agent pool threads may carry the system loader, which cannot see BOOT-INF/classes in the jar
      return new ClassPathResource("prompts/" + name, ContextBuilder.class.getClassLoader()).getContentAsString(StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("Thiếu prompts/" + name + ": " + e.getMessage(), e);
    }
  }
}
