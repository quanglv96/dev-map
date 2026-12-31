package com.devmap.agent;

import com.devmap.agent.AgentSession.Mode;
import com.devmap.agent.AgentSession.Role;
import com.devmap.config.CleanCodeConfig;
import com.devmap.config.Project;
import com.devmap.config.ProjectService;
import com.devmap.config.RepoConfig;
import com.devmap.git.GitService;
import com.devmap.graph.CodeShape;
import com.devmap.graph.Graph;
import com.devmap.graph.Graph.Direction;
import com.devmap.graph.Graph.Node;
import com.devmap.graph.Graph.Subgraph;
import com.devmap.graph.GraphService;
import com.devmap.graph.JavaCalls;
import com.devmap.graph.SourceIndexer;
import com.devmap.graph.Utilities;
import com.devmap.proposal.Proposal;
import com.devmap.proposal.ProposalService;
import com.devmap.rule.EditHook;
import com.devmap.rule.QualityGate;
import com.devmap.rule.ToolOutput;
import com.devmap.rule.RuleService;
import com.devmap.secret.SecretFiles;
import com.devmap.secret.SecretMasker;
import com.devmap.ticket.Brief;
import com.devmap.ticket.CleanReport;
import com.devmap.ticket.DocFormat;
import com.devmap.ticket.DocLint;
import com.devmap.ticket.PmoQuestions;
import com.devmap.ticket.Question;
import com.devmap.ticket.RiskLevel;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskDocs;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import com.devmap.ticket.TicketGitService;
import com.devmap.ticket.TicketGitService.RepoView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/**
 * The only way an agent touches the project (CLAUDE.md §4, AIR-09/10, FR-34 → FR-36): signatures and snippets from the graph,
 * ticket documents, diffs, the gate, commits and file edits in the ticket worktree. Secret files are refused by path before any
 * read; every result goes through the masker. No tool returns a whole file or folder, and the raw PMO request (task.md, bugs/)
 * is never served: the agent sees spec.json (FR-44).
 */
@Component
class AgentTools {

  record Tool(String name, String description, ObjectNode schema, Set<Role> roles) {
  }

  static final int SNIPPET_LINES = 80;
  static final int REF_FILES = 300;
  private static final Set<String> SKIP_DIRS = Set.of("node_modules", "target", "build", "dist", "out", "vendor", "__pycache__");
  private static final int MAX_TEXT = 40_000;
  private static final String EXCEL = "File Excel (.xlsx, .xlsm, .xls) đọc được như văn bản: dòng 1 là danh sách sheet kèm khoảng dòng, "
      + "sau đó mỗi hàng một dòng dạng Sheet!5 | A=… | C=…; không đọc được ảnh, biểu đồ.";
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Pattern COMMIT = Pattern.compile("[0-9a-fA-F]{7,40}");
  private static final Pattern DIFF_FILE = Pattern.compile("(?m)^diff --git a/(.+?) b/");
  private static final Map<Role, List<String>> DOCS = Map.of(
      Role.SA, List.of("brief.md", "analysis.md", "plan.md", "summary.md", "verify.md"),
      Role.DEV, List.of("summary.md", "trace.md", "api-tests.md"));
  /** Statuses where SA may still rewrite the plan in any session; after approval only a sync session may (FR-77, FR-79). */
  private static final Set<TaskStatus> PLANNING = Set.of(TaskStatus.NEW, TaskStatus.ANALYSIS, TaskStatus.WAIT_APPROVAL);
  private static final Set<TaskStatus> SYNC_EDIT = Set.of(TaskStatus.IMPLEMENT, TaskStatus.VERIFY);
  private static final Map<Role, List<String>> MOVES = Map.of(
      Role.SA, List.of(TaskStatus.WAIT_APPROVAL.code(), TaskStatus.IMPLEMENT.code(), TaskStatus.WAIT_CONFIRM.code()),
      Role.DEV, List.of(TaskStatus.VERIFY.code()));

  /** FR-242: all a simplify session needs; no documents (Dev's own account), no status, no gate. */
  private static final Set<String> SIMPLIFY = Set.of("search_graph", "get_signatures", "get_snippet", "find_similar", "git_diff",
      "write_file", "edit_file", "delete_file", "java_definition", "java_references", "java_diagnostics");
  /** INV-2: all a session may use once its ticket is closed: nothing here writes, moves a status or asks the PMO. */
  static final Set<String> READ_ONLY = Set.of("get_spec", "doc_index", "doc_get", "get_ticket_docs", "search_graph",
      "get_signatures", "get_snippet", "find_similar", "list_reference", "read_reference", "get_project_doc", "verify_facts", "git_diff",
      "java_definition", "java_references", "java_diagnostics");
  /** INV-3: what a session may use while another one holds the ticket; a proposal or a question changes neither code nor documents. */
  private static final Set<String> BESIDE = Stream.concat(READ_ONLY.stream(), Stream.of("write_proposal", "ask_pmo"))
      .collect(Collectors.toUnmodifiableSet());
  /** BR-41: all a session of a ticket without code may use. */
  private static final Set<String> ASSIST = Stream.concat(
      READ_ONLY.stream().filter(n -> !n.equals("verify_facts") && !n.equals("git_diff")),
      Stream.of("ask_pmo", "write_output", "set_risk", "scan_plan", "scan_module_done", "suggest_change"))
      .collect(Collectors.toUnmodifiableSet());
  private final SourceIndexer indexer = new SourceIndexer();
  private com.devmap.ticket.OutputService outputs;
  private com.devmap.knowledge.KnowledgeService knowledge;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void outputs(com.devmap.ticket.OutputService service) {
    this.outputs = service;
  }

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void knowledge(com.devmap.knowledge.KnowledgeService service) {
    this.knowledge = service;
  }

  private final List<Tool> tools = List.of(
      tool("get_spec", "spec.json của ticket: yêu cầu PMO đã làm sạch (không có nguyên văn).", Set.of(Role.SA, Role.DEV)),
      tool("doc_index", "Mục lục tài liệu ticket: mỗi mục (brief.md#ac…) và đối tượng (AC-n, BR-n, Q-n, D-n, T-n, R-n) một dòng, "
          + "kèm số token và tóm tắt một dòng. Dùng trước doc_get để lấy đúng thứ cần.", Set.of(Role.SA, Role.DEV)),
      tool("doc_get", "Lấy mục hoặc đối tượng theo mã: \"plan.md#giai-phap\", \"AC-2\", \"T-1\". Thứ đã có trong ngữ cảnh phiên và "
          + "chưa đổi thì không gửi lại.", Set.of(Role.SA, Role.DEV), "ids:array:Mã mục hoặc đối tượng"),
      tool("get_ticket_docs", "Đọc nguyên tài liệu của ticket: brief.md (ticket cũ: analysis.md), plan.md, summary.md, changes.md, "
          + "tests.md, verify.md, "
          + "bugs/…md, evidence/…md (tên file bằng chứng có trong verify_facts). Chỉ cần một mục thì dùng doc_get.",
          Set.of(Role.SA, Role.DEV), "names:array:Tên tài liệu"),
      tool("search_graph", "Tìm node trong dependency graph theo tên và trả lân cận tối đa 3 tầng (chỉ chữ ký).", Set.of(Role.SA, Role.DEV),
          "query:string:Tên class/method/API/service/topic/table", "depth?:integer:1-3, mặc định 1",
          "direction?:string:in (ai phụ thuộc vào nó) | out | both"),
      tool("get_signatures", "Chữ ký class/method của một node (class/service) hoặc của một file.", Set.of(Role.SA, Role.DEV),
          "node?:string:Id node, ví dụ cls:order-service:OrderService", "repo?:string:Tên repo", "file?:string:Đường dẫn trong repo"),
      tool("get_snippet", "Đoạn code của một method (node fn:...) hoặc một khoảng dòng tối đa " + SNIPPET_LINES
          + " dòng; đã che bí mật. Không trả nguyên file. " + EXCEL, Set.of(Role.SA, Role.DEV),
          "node?:string:Id node fn:...", "repo?:string:Tên repo", "file?:string:Đường dẫn trong repo",
          "from?:integer:Dòng đầu", "to?:integer:Dòng cuối"),
      tool("find_similar", "Hàm có sẵn trong repo của ticket gần giống hàm bạn định viết (theo tên, kiểu tham số/trả về, từ khoá mô tả), "
          + "tối đa 5. Gọi trước khi lập \"Được tạo mới\" hoặc tạo hàm mới.", Set.of(Role.SA, Role.DEV),
          "name:string:Tên hàm định viết", "signature?:string:Chữ ký, ví dụ BigDecimal roundAmount(BigDecimal amount)",
          "description?:string:Hàm làm gì, một câu", "repo?:string:Chỉ tìm trong repo này"),
      tool("list_reference", "Thư mục tham khảo PMO chỉ định (ngoài repo dự án, chỉ đọc). Không tham số: danh sách thư mục; có ref: "
          + "liệt kê file (tối đa " + REF_FILES + "); có contains: chỉ file chứa chuỗi đó kèm số dòng khớp (tìm cả trong Excel).",
          Set.of(Role.SA, Role.DEV),
          "ref?:string:Tên thư mục tham khảo", "dir?:string:Thư mục con", "contains?:string:Chuỗi cần tìm (không phân biệt hoa thường)"),
      tool("read_reference", "Đọc tối đa " + SNIPPET_LINES + " dòng của một file trong thư mục tham khảo; đã che bí mật. Chỉ đọc, "
          + "không sửa được. " + EXCEL, Set.of(Role.SA, Role.DEV),
          "ref:string:Tên thư mục tham khảo", "file:string:Đường dẫn trong thư mục",
          "from?:integer:Dòng đầu", "to?:integer:Dòng cuối"),
      tool("write_ticket_doc", "Ghi tài liệu của ticket (SA: brief.md, plan.md, summary.md, verify.md; "
          + "Dev: summary.md, trace.md, api-tests.md). Bí mật bị che.",
          Set.of(Role.SA, Role.DEV), "name:string:Tên tài liệu",
          "content:string:Nội dung Markdown đầy đủ, hoặc chỉ nội dung một mục khi có section",
          "section?:string:Mã mục cần thay (ví dụ dang-lam, giai-phap): chỉ mục đó đổi, các mục khác giữ nguyên"),
      tool("set_status", "Chuyển trạng thái ticket. SA: wait_approval (xong phân tích; mức LIGHT chưa từng triển khai thì DevMap tự "
          + "đưa sang ready, không qua PMO chốt), implement (kiểm chứng thấy lệch: trả về Dev), wait_confirm (kiểm chứng đạt). "
          + "Dev: verify (xong, gate đạt). Không chốt giải pháp hay push thay PMO được.",
          Set.of(Role.SA, Role.DEV), "to:string:Trạng thái đích"),
      tool("write_output", "Ghi một tài liệu kết quả vào output/ của ticket Tài liệu hoặc Quét. Ghi lại cùng tên = bản mới, bản cũ còn.",
          Set.of(Role.SA), "name:string:Tên file, chữ thường và gạch nối, đuôi .md",
          "content:string:Toàn văn Markdown, dòng đầu # Tiêu đề"),
      tool("scan_plan", "Khung để quét dự án (BR-43): cập nhật chỉ mục rồi liệt kê module chưa đọc hoặc đã đổi từ lần quét trước.",
          Set.of(Role.SA)),
      tool("scan_module_done", "Ghi một module đã đọc xong. DevMap chỉ tính file phiên này đã mở bằng get_snippet.", Set.of(Role.SA),
          "repo:string:Repo", "module:string:Thư mục module đúng như trong scan_plan", "summary:string:Module làm gì, 1-3 câu"),
      tool("suggest_change", "Đề xuất một thay đổi code cho PMO chọn Làm / Để sau / Bỏ (BR-45). Không tự sửa code.", Set.of(Role.SA),
          "title:string:Tiêu đề ngắn", "problem:string:Vấn đề, lời thường",
          "evidence:array:Bằng chứng, mỗi phần tử một repo/đường-dẫn/File:dòng",
          "benefit:string:Lợi ích khi sửa", "risk:string:Rủi ro khi sửa", "size:string:nhỏ | vừa | lớn"),
      tool("get_project_doc", "Tài liệu dự án PMO đã duyệt (tổng quan, từng tính năng). Không truyền name = danh sách.",
          Set.of(Role.SA, Role.DEV), "name?:string:Tên file"),
      tool("set_risk", "Đề xuất mức xử lý khi phân tích, kèm một câu lý do (BR-36). Có sửa code: LIGHT (sửa nhỏ, ít file, không chạm API, "
          + "DB, quyền), STANDARD (tính năng, đổi logic), DEEP (schema, dữ liệu cũ, bảo mật, tiền). Không sửa code: ASK (chỉ cần câu "
          + "trả lời), DOC (đầu ra là tài liệu), SCAN (quét dự án). DevMap tự nâng mức theo diff thật khi Dev xong.", Set.of(Role.SA),
          "level:string:LIGHT | STANDARD | DEEP | ASK | DOC | SCAN", "reason:string:Một câu lý do"),
      tool("run_mutation", "Mức DEEP: chạy mutation testing (lệnh room.mutation_command) trên code vừa sửa; điểm dưới ngưỡng thì DevMap "
          + "trả ticket về Dev.", Set.of(Role.SA)),
      tool("add_lesson", "FR-114: thêm một dòng vào lessons.md của dự án (bug sau deploy, lỗi code PMO không đồng ý): lỗi gì, vì sao "
          + "lọt, lần sau kiểm gì. Bắt buộc trước khi kiểm chứng đạt nếu DevMap báo còn nợ bài học.", Set.of(Role.SA),
          "text:string:Một câu cụ thể", "tags?:array:Thẻ chủ đề, ví dụ tiền, phân quyền (để chỉ nạp khi ticket liên quan)"),
      tool("set_depends_on", "Ghi các task phải xong trước task này (FR-108). Dev không triển khai cho tới khi chúng Done; DevMap tự gỡ "
          + "khi task kia Done. Mảng rỗng để bỏ phụ thuộc.", Set.of(Role.SA), "tasks:array:Mã task, ví dụ [\"FEAT-012\"]"),
      tool("ask_pmo", "Hỏi PMO khi yêu cầu mơ hồ hoặc cần PMO quyết: cách duy nhất để câu hỏi tới PMO (viết vào tài liệu hay câu trả lời "
          + "thì PMO không thấy). Gửi mọi câu trong một lần rồi kết thúc phiên; DevMap mở phiên mới khi PMO đã trả lời. Không hỏi về "
          + "việc bỏ qua gate.", Set.of(Role.SA, Role.DEV), "questions:array:Mỗi phần tử một câu hỏi trọn nghĩa; có phương án để chọn "
          + "thì viết ngay trong câu: a) … b) … c) … (DevMap biến thành nút bấm)"),
      tool("write_proposal", "Ghi phát hiện/đề xuất có cấu trúc (FR-75); bên kia tự nhận qua sự kiện, PMO thấy thẻ trong room. Dev dùng "
          + "khi thấy bug, cần đổi giải pháp/phạm vi; trước khi PMO chốt, Dev chỉ được ghi đề xuất.", Set.of(Role.SA, Role.DEV),
          "type:string:BUG_FOUND | SOLUTION_CHANGE | SCOPE_CHANGE", "summary:string:Tóm tắt một câu",
          "proposal:string:Đề xuất cụ thể", "affects:string:TECHNICAL_ONLY | AC | BUSINESS_RULE | SCOPE (tự đánh giá)",
          "repo?:string:Repo", "file?:string:File trong repo", "signature?:string:Chữ ký method",
          "refs?:array:Đoạn tài liệu liên quan, dạng brief.md#AC-2 hoặc plan.md#Bước 3",
          "reply_to?:string:Id đề xuất đang trao đổi tiếp (giữ cùng mạch, DevMap đếm vòng)"),
      tool("resolve_proposal", "SA chốt một đề xuất sau khi đánh giá: APPLIED (đã cập nhật tài liệu), REJECTED (giữ nguyên, ghi lý do), "
          + "NEEDS_PMO (cần PMO quyết). affects: mức ảnh hưởng SA đánh giá; DevMap vẫn áp luật cứng (đổi AC, business rule, thêm repo "
          + "luôn cần PMO).", Set.of(Role.SA), "id:string:Id đề xuất", "status:string:APPLIED | REJECTED | NEEDS_PMO",
          "affects:string:TECHNICAL_ONLY | AC | BUSINESS_RULE | SCOPE", "note:string:Lý do / đã đổi gì (ngắn)"),
      tool("set_repos", "Ghi danh sách repo/service bị ảnh hưởng vào ticket (hiện cho PMO, Dev mở branch ở các repo này). "
          + "Chỉ khi đang phân tích, trước khi PMO chốt.", Set.of(Role.SA), "repos:array:Tên repo thuộc dự án",
          "branch?:string:Tên branch tiếng Anh ngắn gọn, 2-4 từ (ví dụ cancel-order-refund); DevMap thêm tiền tố loại và mã ticket",
          "title?:string:Tiêu đề ticket tiếng Anh, một câu 5-12 từ nêu việc cần làm, không chép yêu cầu "
              + "(ví dụ Refund payment when an order is cancelled)"),
      tool("verify_facts", "Dữ kiện kiểm chứng DevMap tính từ git diff và graph: file lệch phạm vi, chữ ký/API bị đổi và nơi gọi.",
          Set.of(Role.SA)),
      tool("git_diff", "Diff của branch ticket so với nhánh nền ở một repo (cả phần chưa commit); có commit thì là nội dung đúng "
          + "commit đó (ví dụ commit PMO hay commit mới của nhánh nền). Đã che bí mật.", Set.of(Role.SA, Role.DEV),
          "repo:string:Tên repo", "commit?:string:Mã commit (7-40 ký tự hex)",
          "file?:string:Chỉ xem diff của file này (dùng khi diff dài bị cắt)"),
      tool("run_quality_gate", "Chạy quality gate (tách lớp, phân tích tĩnh, unit test) ở mọi repo của ticket, ghi tests.md.",
          Set.of(Role.DEV)),
      tool("explain_change", "Ghi vào changes.md lý do một dòng cho thứ tạo ngoài \"Được tạo mới\", hàm chỉ framework gọi, hoặc cảnh báo "
          + "của cổng gọn để lại. Có lý do thì cổng gọn cho qua; SA và PMO đọc lý do này.", Set.of(Role.DEV),
          "item:string:Tên hàm (Class.method), class, file hoặc khoá cấu hình như cổng gọn nêu", "reason:string:Lý do cụ thể, một câu"),
      tool("write_file", "Tạo/ghi đè một file của repo trên branch của ticket.", Set.of(Role.DEV),
          "repo:string:Tên repo", "path:string:Đường dẫn trong repo", "content:string:Nội dung đầy đủ"),
      tool("edit_file", "Thay đúng một chỗ old bằng new trong một file của repo.", Set.of(Role.DEV),
          "repo:string:Tên repo", "path:string:Đường dẫn trong repo", "old:string:Đoạn cũ, phải khớp đúng một lần",
          "new:string:Đoạn mới"),
      tool("delete_file", "Xoá một file của repo trên branch của ticket.", Set.of(Role.DEV),
          "repo:string:Tên repo", "path:string:Đường dẫn trong repo"),
      // plugin lsp-java: only listed and callable when the role is granted the plugin
      tool("java_definition", "Java (JDT.LS): vị trí khai báo của symbol ở dòng đã cho, kèm một dòng code.", Set.of(Role.SA, Role.DEV),
          "repo:string:Tên repo", "file:string:Đường dẫn file .java trong repo", "line:integer:Số dòng (từ 1)",
          "symbol:string:Tên symbol trên dòng đó"),
      tool("java_references", "Java (JDT.LS): mọi nơi dùng symbol (tối đa 50), kèm một dòng code mỗi chỗ.", Set.of(Role.SA, Role.DEV),
          "repo:string:Tên repo", "file:string:Đường dẫn file .java trong repo", "line:integer:Số dòng (từ 1)",
          "symbol:string:Tên symbol trên dòng đó"),
      tool("java_diagnostics", "Java (JDT.LS): lỗi và cảnh báo biên dịch của một file theo bản hiện tại.", Set.of(Role.SA, Role.DEV),
          "repo:string:Tên repo", "file:string:Đường dẫn file .java trong repo"));

  private final TaskService tasks;
  private final TicketGitService dev;
  private final GraphService graphs;
  private final GitService git;
  private final ProjectService projects;
  private final RuleService rules;
  private final SecretMasker masker;
  private final VerifyFacts verifier;
  private final ProposalService proposals;
  private final Map<String, VerifyFacts.Facts> facts = new ConcurrentHashMap<>();
  private final AgentPlugins plugins;
  private final JavaLsp lsp;

  AgentTools(TaskService tasks, TicketGitService dev, GraphService graphs, GitService git, ProjectService projects, RuleService rules,
      SecretMasker masker, VerifyFacts verifier, ProposalService proposals, AgentPlugins plugins, JavaLsp lsp) {
    this.plugins = plugins;
    this.lsp = lsp;
    this.proposals = proposals;
    this.tasks = tasks;
    this.dev = dev;
    this.graphs = graphs;
    this.git = git;
    this.projects = projects;
    this.rules = rules;
    this.masker = masker;
    this.verifier = verifier;
  }

  List<Tool> list(AgentSession s) {
    boolean closed = closed(s);
    return list(s.role).stream().filter(t -> s.mode != Mode.SIMPLIFY || SIMPLIFY.contains(t.name()))
        .filter(t -> !closed || READ_ONLY.contains(t.name())).filter(t -> !s.reader || BESIDE.contains(t.name()))
        .filter(t -> fits(s, t.name())).toList();
  }

  /** BR-41: tools of the ticket's flow: no code or status for work without code, no output/ for a code ticket. */
  private boolean fits(AgentSession s, String tool) {
    return tasks.detail(s.project, s.taskId).task().assist() ? ASSIST.contains(tool) : !OUTPUT.contains(tool);
  }

  private static final Set<String> OUTPUT = Set.of("write_output", "scan_plan", "scan_module_done", "suggest_change");

  private boolean closed(AgentSession s) {
    return tasks.detail(s.project, s.taskId).task().status().isClosed();
  }

  List<Tool> list(Role role) {
    return tools.stream().filter(t -> allowed(t, role)).toList();
  }

  /** Runs a tool for the session; the returned text is masked. Errors are exceptions whose message goes back to the agent. */
  String call(AgentSession s, String name, JsonNode args) {
    Tool tool = tools.stream().filter(t -> t.name().equals(name)).findFirst()
        .orElseThrow(() -> new IllegalArgumentException("Không có công cụ " + name));
    if (!allowed(tool, s.role) || s.mode == Mode.SIMPLIFY && !SIMPLIFY.contains(name)) {
      throw new IllegalArgumentException("Vai " + s.role + " không dùng được " + name);
    }
    if (s.stop != null) {
      throw new IllegalStateException("DevMap yêu cầu dừng phiên: " + s.stop + ". Không gọi thêm công cụ, kết thúc phiên ngay (FR-94).");
    }
    if (!READ_ONLY.contains(name) && closed(s)) {
      throw new IllegalStateException("Ticket đã đóng: phiên này chỉ đọc, không dùng được " + name
          + ". Nêu phát hiện trong câu trả lời, không hỏi PMO");
    }
    if (!fits(s, name)) {
      throw new IllegalStateException(name + (OUTPUT.contains(name) ? " chỉ dùng cho ticket Tài liệu hoặc Quét"
          : " không dùng cho ticket không ra code (BR-41)"));
    }
    if (s.answerOnly && !BESIDE.contains(name)) {
      throw new IllegalStateException("PMO chỉ hỏi: phiên này trả lời, không dùng được " + name + " (BR-40). Việc cần làm thì ghi "
          + "write_proposal");
    }
    if (s.reader && !BESIDE.contains(name)) {
      throw new IllegalStateException("Phiên khác đang làm việc trên ticket: phiên này chỉ đọc, không dùng được " + name
          + ". Trả lời PMO; việc cần làm thì ghi write_proposal");
    }
    String out = switch (name) {
      case "get_spec" -> doc(s, "spec.json");
      case "get_ticket_docs" -> docs(s, args.path("names"));
      case "doc_index" -> docIndex(s);
      case "doc_get" -> docGet(s, args.path("ids"));
      case "search_graph" -> search(s, text(args, "query"), args.path("depth").asInt(1), args.path("direction").asText("both"));
      case "get_signatures" -> signatures(s, args);
      case "get_snippet" -> snippet(s, args);
      case "find_similar" -> findSimilar(s, args);
      case "explain_change" -> {
        dev.explain(s.project, s.taskId, text(args, "item"), text(args, "reason"), s.role.actor);
        yield "Đã ghi lý do vào changes.md";
      }
      case "list_reference" -> listReference(s, args.path("ref").asText(""), args.path("dir").asText(""),
          args.path("contains").asText(""));
      case "read_reference" -> readReference(s, text(args, "ref"), text(args, "file"), args.path("from").asInt(1),
          args.path("to").asInt(args.path("from").asInt(1) + SNIPPET_LINES - 1));
      case "write_ticket_doc" -> writeDoc(s, text(args, "name"), args.path("section").asText("").isBlank() ? text(args, "content")
          : DocFormat.replaceSection(text(args, "name"), optRaw(s, text(args, "name")), args.path("section").asText().strip(),
          text(args, "content")));
      case "set_status" -> setStatus(s, text(args, "to"));
      case "set_risk" -> setRisk(s, text(args, "level"), args.path("reason").asText(""));
      case "write_output" -> {
        String hint = knowledge == null ? "" : knowledge.check(s.project, text(args, "name"), text(args, "content"));
        com.devmap.ticket.OutputService.Output o = outputs.write(s.project, s.taskId, text(args, "name"),
            text(args, "content"), s.role.actor);
        yield "Đã ghi output/" + o.name() + " (v" + o.versions() + ")" + hint;
      }
      case "scan_plan" -> knowledge.scans().plan(s.project);
      case "scan_module_done" -> knowledge.scans().finish(s.project, s.taskId, text(args, "repo"), text(args, "module"),
          text(args, "summary"), s.opened);
      case "suggest_change" -> knowledge.suggest(s.project, s.taskId, text(args, "title"), text(args, "problem"),
          strings(args.path("evidence")), text(args, "benefit"), text(args, "risk"), text(args, "size"));
      case "get_project_doc" -> projectDoc(s, args.path("name").asText(""));
      case "set_depends_on" -> dependsOn(s, args.path("tasks"));
      case "run_mutation" -> QualityGate.cancellable(() -> s.ended, () -> mutation(s));
      case "add_lesson" -> "Đã thêm vào lessons.md: " + tasks.addLesson(s.project, s.taskId, text(args, "text"),
          strings(args.path("tags")), s.role.actor);
      case "set_repos" -> setRepos(s, args.path("repos"), args.path("branch").asText(""), args.path("title").asText(""));
      case "ask_pmo" -> askPmo(s, strings(args.path("questions")));
      case "write_proposal" -> args.path("type").asText("").equalsIgnoreCase("QUESTION") ? askPmo(s, List.of(text(args, "summary")))
          : writeProposal(s, args);
      case "resolve_proposal" -> {
        Proposal p = proposals.resolve(s.project, s.taskId, text(args, "id"), text(args, "status"), text(args, "affects"),
            text(args, "affects"), args.path("note").asText(null), null, s.role.actor);
        yield "Đề xuất " + p.id() + " → " + p.status() + " (" + p.affects() + ")";
      }
      case "verify_facts" -> facts(s).markdown() + cleanFacts(s) + evidenceList(s);
      case "git_diff" -> narrowDiff(
          args.hasNonNull("commit") ? show(s, text(args, "repo"), text(args, "commit")) : diff(s, text(args, "repo")),
          args.hasNonNull("file") ? safePath(text(args, "file")) : null);
      case "run_quality_gate" -> QualityGate.cancellable(() -> s.ended, () -> gate(s));
      case "write_file" -> writeFile(s, text(args, "repo"), text(args, "path"), text(args, "content"));
      case "edit_file" -> editFile(s, text(args, "repo"), text(args, "path"), text(args, "old"), text(args, "new"));
      case "delete_file" -> deleteFile(s, text(args, "repo"), text(args, "path"));
      case "java_definition" -> lsp.definition(javaRoot(s, text(args, "repo")), javaFile(args), args.path("line").asInt(),
          text(args, "symbol"));
      case "java_references" -> lsp.references(javaRoot(s, text(args, "repo")), javaFile(args), args.path("line").asInt(),
          text(args, "symbol"));
      case "java_diagnostics" -> lsp.diagnostics(javaRoot(s, text(args, "repo")), javaFile(args));
      default -> throw new IllegalArgumentException("Không có công cụ " + name);
    };
    return mask(s, cap(out));
  }

  /** Facts are computed once per verify session (and again after Dev changed code, since each session is new). */
  VerifyFacts.Facts facts(AgentSession s) {
    return facts.computeIfAbsent(s.token,
        k -> verifier.compute(s.project, s.taskId, required(s) + "\n" + optDoc(s, "plan.md")));
  }

  void forget(AgentSession s) {
    s.ended = true;
    facts.remove(s.token);
  }

  private String docs(AgentSession s, JsonNode names) {
    if (!names.isArray() || names.isEmpty()) {
      throw new IllegalArgumentException("names phải là mảng tên tài liệu");
    }
    StringBuilder sb = new StringBuilder();
    for (JsonNode n : names) {
      String name = n.asText();
      boolean attached = (name.startsWith("bugs/") || name.startsWith("evidence/"))
          && tasks.detail(s.project, s.taskId).docs().contains(name);
      if (!attached && (!TaskDocs.ALL.contains(name) || name.equals("task.md"))) {
        throw new IllegalArgumentException("Không đọc được " + name + " (yêu cầu gốc chỉ có ở dạng spec.json)");
      }
      if (name.equals("history.md")) {
        throw new IllegalArgumentException("history.md là nhật ký cho PMO, không phải ngữ cảnh agent (FR-147): trạng thái hiện tại ở "
            + "summary.md, quyết định ở plan.md");
      }
      if (s.mode == Mode.VERIFY && (name.equals("summary.md") || name.equals("trace.md"))) {
        throw new IllegalArgumentException("Phiên kiểm chứng độc lập không đọc lời giải thích của Dev (" + name + "); chỉ yêu cầu, AC "
            + "và diff (FR-113)");
      }
      sb.append("## ").append(name).append("\n\n").append(optDoc(s, name).isEmpty() ? "(chưa có)" : optDoc(s, name)).append("\n\n");
    }
    return sb.toString();
  }

  /** Documents the index covers for this session: never task.md or history.md; a verification never Dev's own account (FR-113). */
  private Map<String, String> indexed(AgentSession s) {
    Map<String, String> docs = new java.util.LinkedHashMap<>();
    for (String name : TaskDocs.ALL) {
      if (!name.equals("task.md") && !name.equals("history.md")
          && !(s.mode == Mode.VERIFY && (name.equals("summary.md") || name.equals("trace.md")))) {
        docs.put(name, optRaw(s, name));
      }
    }
    return docs;
  }

  /** FR-145: one line per section and object. */
  private String docIndex(AgentSession s) {
    List<DocFormat.Entry> entries = DocFormat.index(indexed(s));
    if (entries.isEmpty()) {
      return "Ticket chưa có tài liệu định dạng mới; đọc bằng get_ticket_docs.";
    }
    StringBuilder sb = new StringBuilder("mã · token · tóm tắt (đã có trong ngữ cảnh: *)\n");
    entries.forEach(e -> sb.append("- ").append(e.id()).append(e.hash().equals(s.sent.get(e.id())) ? " *" : "").append(" · ")
        .append(e.tokens()).append(" · ").append(e.id().contains("#") ? e.title() : e.summary()).append('\n'));
    return sb.toString();
  }

  /** FR-145 / FR-147: sections or objects by id; what the session already holds unchanged is not sent again. */
  private String docGet(AgentSession s, JsonNode ids) {
    if (!ids.isArray() || ids.isEmpty()) {
      throw new IllegalArgumentException("ids phải là mảng mã, ví dụ [\"plan.md#giai-phap\", \"AC-2\"]");
    }
    Map<String, String> docs = indexed(s);
    Map<String, String> objects = DocFormat.allObjects(docs);
    StringBuilder sb = new StringBuilder();
    for (JsonNode n : ids) {
      String ref = n.asText().strip();
      int hash = ref.indexOf('#');
      String text;
      if (hash > 0) {
        String content = docs.getOrDefault(ref.substring(0, hash), "");
        DocFormat.Section sec = content.isBlank() ? null : DocFormat.section(ref.substring(0, hash), content, ref.substring(hash + 1));
        text = sec == null ? null : sec.text();
      } else {
        text = objects.get(ref.toUpperCase(java.util.Locale.ROOT));
        ref = ref.toUpperCase(java.util.Locale.ROOT);
      }
      if (text == null) {
        sb.append("## ").append(ref).append("\n\n(không có; xem doc_index)\n\n");
        continue;
      }
      String h = DocFormat.hash(text.strip());
      if (h.equals(s.sent.get(ref))) {
        sb.append("## ").append(ref).append("\n\n(đã có trong ngữ cảnh phiên này, chưa đổi)\n\n");
        continue;
      }
      s.sent.put(ref, h);
      sb.append("## ").append(ref).append("\n\n").append(text.strip()).append("\n\n");
    }
    return sb.toString();
  }

  private String search(AgentSession s, String query, int depth, String direction) {
    Graph g = graphs.graph(s.project);
    List<Node> hits = g.search(query, 10);
    if (hits.isEmpty()) {
      return "Không có node nào khớp \"" + query + "\"" + (g.nodeCount() <= projects.get(s.project).config().repos().size() * 3
          ? ". Graph chưa có chỉ mục: PMO có thể bật \"Quét toàn bộ dự án\" cho câu hỏi." : "");
    }
    Direction dir = switch (direction) {
      case "in" -> Direction.IN;
      case "out" -> Direction.OUT;
      default -> Direction.BOTH;
    };
    StringBuilder sb = new StringBuilder("Khớp:\n");
    hits.forEach(n -> sb.append(line(n)));
    Subgraph sub = g.neighborhood(hits.stream().limit(3).map(Node::id).toList(), depth, dir, 80);
    sb.append("\nLân cận ").append(Math.max(1, Math.min(depth, 3))).append(" tầng (").append(direction).append("):\n");
    sub.nodes().forEach(n -> sb.append(line(n)));
    sb.append("\nEdge:\n");
    sub.edges().forEach(e -> sb.append("- ").append(e.from()).append(" -").append(e.type()).append("/").append(e.confidence())
        .append("-> ").append(e.to()).append('\n'));
    return sb.append(sub.truncated() ? "(đã cắt bớt)\n" : "").toString();
  }

  private String projectDoc(AgentSession s, String name) {
    if (!name.isBlank()) {
      return knowledge.doc(s.project, name);
    }
    var all = knowledge == null ? List.<com.devmap.knowledge.KnowledgeService.ProjectDoc>of() : knowledge.docs(s.project);
    return all.isEmpty() ? "Dự án chưa có tài liệu nào" : all.stream().map(d -> "- " + d.name() + ": " + d.title() + " (" + d.at() + ")")
        .collect(Collectors.joining("\n"));
  }

  private String signatures(AgentSession s, JsonNode args) {
    Graph g = graphs.graph(s.project);
    List<Node> nodes;
    if (args.hasNonNull("node")) {
      String id = args.get("node").asText();
      if (g.node(id) == null) {
        throw new NoSuchElementException("Không có node " + id);
      }
      List<String> children = g.edges().stream().filter(e -> e.from().equals(id) && e.type().equals("contains"))
          .map(Graph.Edge::to).toList();
      nodes = new ArrayList<>(List.of(g.node(id)));
      children.stream().map(g::node).forEach(nodes::add);
    } else {
      String file = safePath(text(args, "file"));
      nodes = g.nodesIn(text(args, "repo"), file);
    }
    StringBuilder sb = new StringBuilder();
    nodes.stream().limit(150).forEach(n -> sb.append(line(n)));
    return sb.length() == 0 ? "Không có chữ ký nào (file chưa được index?)" : sb.toString();
  }

  private String snippet(AgentSession s, JsonNode args) {
    String repo;
    String file;
    int from;
    int to;
    if (args.hasNonNull("node")) {
      Node n = graphs.graph(s.project).node(args.get("node").asText());
      if (n == null || !n.kind().equals("function")) {
        throw new IllegalArgumentException("get_snippet theo node chỉ nhận method/function (fn:...); class dùng get_signatures");
      }
      repo = n.repo();
      file = n.file();
      from = n.line();
      to = Math.min(n.endLine(), n.line() + SNIPPET_LINES - 1);
    } else {
      repo = text(args, "repo");
      file = text(args, "file");
      from = args.path("from").asInt(1);
      to = args.path("to").asInt(from + SNIPPET_LINES - 1);
      if (to < from || to - from >= SNIPPET_LINES) {
        throw new IllegalArgumentException("Tối đa " + SNIPPET_LINES + " dòng mỗi lần");
      }
    }
    String path = safePath(file);
    String text = source(s, repo, path);
    if (text == null) {
      throw new NoSuchElementException(repo + ":" + path + " không tồn tại");
    }
    s.opened.add(repo + ":" + path); // BR-43: what a scan may call read
    String[] lines = text.split("\n", -1);
    StringBuilder sb = new StringBuilder(repo + ":" + path + " dòng " + from + "-" + Math.min(to, lines.length) + "\n");
    for (int i = Math.max(1, from); i <= Math.min(to, lines.length); i++) {
      sb.append(i).append(": ").append(lines[i - 1]).append('\n');
    }
    return sb.toString();
  }

  /** The ticket worktree when there is one (Dev's current code), else the base-branch commit (what the index was built from). */
  private String source(AgentSession s, String repo, String path) {
    RepoView w = worktree(s, repo);
    if (w != null) {
      Path f = Path.of(w.worktree()).resolve(path);
      try {
        return Files.exists(f) ? readText(f) : null;
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    RepoConfig rc = repoConfig(s, repo);
    String head = git.resolveBranch(rc.dir(), rc.baseBranch());
    if (head != null && ExcelText.isExcel(path)) {
      List<String> found = new ArrayList<>(); // git.show decodes as text, a workbook needs its bytes
      git.readFiles(rc.dir(), head, path::equals, (p, bytes) -> found.add(ExcelText.read(bytes)));
      return found.isEmpty() ? null : found.get(0);
    }
    return head == null ? null : git.show(rc.dir(), head, path);
  }

  private static String readText(Path f) throws IOException {
    if (!ExcelText.isExcel(f.toString())) {
      return Files.readString(f).replace("\r\n", "\n");
    }
    return ExcelText.read(Files.readAllBytes(f));
  }

  /** D-70: files of a PMO-named reference folder; hidden, build and secret files never show up. */
  private String listReference(AgentSession s, String ref, String dir, String contains) {
    Map<String, Path> refs = projects.references(s.project);
    if (ref.isBlank()) {
      return refs.isEmpty() ? "PMO chưa chỉ định thư mục tham khảo nào (Cấu hình dự án → Thư mục tham khảo)"
          : "Thư mục tham khảo: " + String.join(", ", refs.keySet());
    }
    Path root = referenceRoot(refs, ref);
    Path start = dir.isBlank() ? root : inside(root, dir);
    String needle = contains.toLowerCase(Locale.ROOT);
    StringBuilder sb = new StringBuilder();
    int count = 0;
    try (Stream<Path> walk = Files.walk(start)) {
      for (Path f : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
        String rel = root.relativize(f).toString().replace('\\', '/');
        if (skipped(rel)) {
          continue;
        }
        if (count >= REF_FILES) {
          return sb.append("…(đã cắt ở ").append(REF_FILES).append(" file, thu hẹp bằng dir/contains)\n").toString();
        }
        if (needle.isEmpty()) {
          sb.append(rel).append('\n');
          count++;
          continue;
        }
        List<Integer> hits = matchingLines(f, needle);
        if (!hits.isEmpty()) {
          sb.append(rel).append(": dòng ").append(hits.subList(0, Math.min(10, hits.size()))).append('\n');
          count++;
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return sb.length() == 0 ? "Không có file nào" + (needle.isEmpty() ? "" : " chứa \"" + contains + "\"") : sb.toString();
  }

  private String readReference(AgentSession s, String ref, String file, int from, int to) {
    if (to < from || to - from >= SNIPPET_LINES) {
      throw new IllegalArgumentException("Tối đa " + SNIPPET_LINES + " dòng mỗi lần");
    }
    Path root = referenceRoot(projects.references(s.project), ref);
    String rel = safePath(file);
    if (skipped(rel)) {
      throw new IllegalArgumentException("Không đọc file ẩn/build/bí mật: " + file);
    }
    String[] lines;
    try {
      lines = readText(inside(root, rel)).split("\n", -1);
    } catch (NoSuchFileException e) {
      throw new NoSuchElementException(ref + ":" + rel + " không tồn tại");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    StringBuilder sb = new StringBuilder(ref + ":" + rel + " dòng " + from + "-" + Math.min(to, lines.length) + " (tham khảo, chỉ đọc)\n");
    for (int i = Math.max(1, from); i <= Math.min(to, lines.length); i++) {
      sb.append(i).append(": ").append(lines[i - 1]).append('\n');
    }
    return sb.toString();
  }

  private static Path referenceRoot(Map<String, Path> refs, String ref) {
    Path root = refs.get(ref);
    if (root == null) {
      throw new NoSuchElementException("Không có thư mục tham khảo " + ref + "; có: " + refs.keySet()
          + ". Thư mục khác thì nhờ PMO thêm ở Cấu hình dự án → Thư mục tham khảo");
    }
    return root;
  }

  /** A path under root even after following links, so a symlink cannot lead the agent out of the folder the PMO named. */
  static Path inside(Path root, String rel) {
    try {
      Path f = root.resolve(safePath(rel)).normalize();
      if (Files.exists(f) && !f.toRealPath().startsWith(root.toRealPath())) {
        throw new IllegalArgumentException("Đường dẫn phải nằm trong thư mục tham khảo");
      }
      return f;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Hidden (.git, .env…), build output and secret files of a reference folder. */
  static boolean skipped(String rel) {
    return SecretFiles.isSecret(rel) || Stream.of(rel.split("/")).anyMatch(p -> p.startsWith(".") || SKIP_DIRS.contains(p));
  }

  private static List<Integer> matchingLines(Path f, String needle) {
    try {
      boolean excel = ExcelText.isExcel(f.toString());
      if (Files.size(f) > (excel ? ExcelText.MAX_BYTES : 1_000_000)) {
        return List.of();
      }
      String[] lines = (excel ? readText(f) : new String(Files.readAllBytes(f), StandardCharsets.UTF_8)).split("\n", -1);
      List<Integer> out = new ArrayList<>();
      for (int i = 0; i < lines.length; i++) {
        if (lines[i].toLowerCase(Locale.ROOT).contains(needle)) {
          out.add(i + 1);
        }
      }
      return out;
    } catch (IOException | IllegalArgumentException e) {
      return List.of(); // unreadable file: not a match
    }
  }

  private String writeDoc(AgentSession s, String name, String content) {
    if (!DOCS.get(s.role).contains(name)) {
      throw new IllegalArgumentException(s.role + " chỉ ghi được " + DOCS.get(s.role));
    }
    // FR-08 / NFR-03: after approval the plan changes only in a sync session (Dev proposal, PMO change), where DevMap classifies
    // the impact afterwards and sends AC / business rule / scope changes back to the PMO (FR-79); never while verifying
    TaskStatus st = tasks.detail(s.project, s.taskId).task().status();
    String req = tasks.requirement(s.project, s.taskId);
    if ((name.equals(Brief.DOC) || name.equals(Brief.OLD)) && !name.equals(req)) { // BR-24
      throw new IllegalArgumentException("Ticket này dùng " + req + ", không ghi " + name);
    }
    if ((name.equals("plan.md") || name.equals(req)) && !PLANNING.contains(st)
        && !(s.mode == Mode.SYNC && SYNC_EDIT.contains(st)) && !(s.mode == Mode.VERIFY && name.equals(req))) {
      throw new IllegalArgumentException(name + " đã được PMO chốt: chỉ cập nhật trong phiên đồng bộ (đề xuất của Dev, thay đổi của "
          + "PMO). Lệch plan khi kiểm chứng thì ghi vào verify.md và trả về Dev (implement)");
    }
    TaskService.Doc d = tasks.writeDoc(s.project, s.taskId, name, content, s.role.actor);
    s.written.add(name);
    return "Đã ghi " + name + (d.versions() > 0 ? " (v" + d.versions() + ")" : "") + (d.maskedCount() > 0 ? ", đã che " + d.maskedCount()
        + " giá trị giống bí mật" : "") + (PmoQuestions.list(content).isEmpty() ? "" : ". PMO KHÔNG thấy câu hỏi viết trong tài liệu: "
        + "gọi ask_pmo rồi bỏ mục \"Câu hỏi chờ PMO\"") + lintNote(s);
  }

  /** FR-142: the lint runs after every document write; errors must be fixed before the session ends. */
  private String lintNote(AgentSession s) {
    List<DocLint.Issue> issues = tasks.lint(s.project, s.taskId).stream().filter(i -> !i.code().equals("FORMAT")).toList();
    if (issues.isEmpty()) {
      return ". Lint: đạt.";
    }
    long errors = issues.stream().filter(DocLint.Issue::error).count();
    StringBuilder sb = new StringBuilder(". Lint: ").append(errors).append(" lỗi, ").append(issues.size() - errors)
        .append(" cảnh báo").append(errors > 0 ? " (sửa lỗi trước khi kết thúc phiên)" : "").append(":");
    issues.stream().limit(12).forEach(i -> sb.append("\n- ").append(i));
    return sb.toString();
  }

  /** FR-14: the SA's impacted services land on the ticket; once the PMO approved, only the PMO changes them. */
  private String setRepos(AgentSession s, JsonNode repos, String branch, String title) {
    TaskStatus st = tasks.detail(s.project, s.taskId).task().status();
    if (st != TaskStatus.ANALYSIS && st != TaskStatus.WAIT_APPROVAL && !(s.mode == Mode.SYNC && SYNC_EDIT.contains(st))) {
      throw new IllegalArgumentException("Chỉ ghi repo khi đang phân tích; ticket ở " + st.code() + ", PMO tự đổi nếu cần");
    }
    if (!repos.isArray()) {
      throw new IllegalArgumentException("repos phải là mảng tên repo");
    }
    List<String> names = new ArrayList<>();
    repos.forEach(r -> names.add(r.asText()));
    String out = "Repo của ticket: " + tasks.setRepos(s.project, s.taskId, names, s.role.actor).repos();
    if (!title.isBlank()) {
      out += "; title: " + tasks.setTitle(s.project, s.taskId, title, s.role.actor).title();
    } else if (tasks.untitled(s.project, s.taskId)) {
      out += "; CHƯA có tiêu đề (đang là câu đầu của yêu cầu): gọi lại set_repos kèm title";
    }
    return branch.isBlank() ? out : out + "; branch: " + tasks.setBranch(s.project, s.taskId, branch, s.role.actor).branch();
  }

  private String setStatus(AgentSession s, String to) {
    if (!MOVES.get(s.role).contains(to)) {
      throw new IllegalArgumentException(s.role + " chỉ chuyển được sang " + MOVES.get(s.role)
          + "; chốt giải pháp và push là việc của PMO");
    }
    Task t = tasks.detail(s.project, s.taskId).task();
    if (to.equals(TaskStatus.WAIT_APPROVAL.code()) && (required(s).isBlank() || optDoc(s, "plan.md").isBlank())) {
      throw new IllegalArgumentException("Cần " + tasks.requirement(s.project, s.taskId) + " và plan.md trước khi gửi PMO chốt");
    }
    boolean old = tasks.requirement(s.project, s.taskId).equals(Brief.OLD);
    String incomplete = old || !to.equals(TaskStatus.WAIT_APPROVAL.code()) ? null : Brief.incomplete(required(s));
    if (incomplete != null) {
      throw new IllegalArgumentException("brief.md chưa gửi PMO được: " + incomplete);
    }
    if (old && to.equals(TaskStatus.WAIT_APPROVAL.code()) && t.riskLevel() != RiskLevel.LIGHT
        && !String.valueOf(section(optDoc(s, "analysis.md"), "ca kiểm thử")).toLowerCase(java.util.Locale.ROOT).contains("biên")) {
      throw new IllegalArgumentException("Mức " + t.riskLevel() + ": mục \"Ca kiểm thử\" của analysis.md cần ca biên của business rule "
          + "(cột loại = biên) trước khi gửi (mục 9)");
    }
    if (t.status() == TaskStatus.VERIFY) {
      requireVerified(s, t, to.equals(TaskStatus.WAIT_CONFIRM.code()));
    }
    if (s.role == Role.DEV && t.status() == TaskStatus.IMPLEMENT) {
      List<String> open = dev.openWarnings(s.project, s.taskId);
      if (!open.isEmpty()) {
        throw new IllegalArgumentException("Cổng gọn còn cảnh báo chưa sửa và chưa có lý do (explain_change):\n- "
            + String.join("\n- ", open));
      }
      if (dev.needsSimplify(s.project, s.taskId)) {
        tasks.check(s.project, s.taskId, TicketGitService.SIMPLIFY, TicketGitService.PENDING, Actor.DEVMAP);
        return "Đã nhận: gate đạt. DevMap chạy phiên Rút gọn rồi tự chuyển ticket sang verify; ghi summary.md và kết thúc phiên, "
            + "không sửa code nữa";
      }
    }
    Task moved = tasks.transition(s.project, s.taskId, to, s.role.actor);
    return "Ticket chuyển sang " + moved.status().code() + (moved.status().code().equals(to) ? ""
        : " (mức " + moved.riskLevel() + ": " + (moved.status() == TaskStatus.READY ? "bỏ qua chốt giải pháp" : "phải chờ PMO chốt") + ")");
  }

  /** FR-102: SA proposes the level while the plan is still open; afterwards only the PMO changes it (group H). */
  private static final Pattern AC_ID = Pattern.compile("\\bAC-\\d+\\b");

  static List<String> acIds(String analysis) {
    List<String> out = new ArrayList<>();
    Matcher m = AC_ID.matcher(analysis);
    while (m.find()) {
      if (!out.contains(m.group())) {
        out.add(m.group());
      }
    }
    return out;
  }

  private static final Pattern SCORE = Pattern.compile("(?i)(?:killed \\d+ \\((\\d+(?:\\.\\d+)?)%\\)"
      + "|mutation score[^0-9]*(\\d+(?:\\.\\d+)?))");

  /** AC-68: mutation testing on the changed code (DEEP); a score under room.mutation_min_score sends the ticket back to Dev. */
  private String mutation(AgentSession s) {
    Task t = tasks.detail(s.project, s.taskId).task();
    if (t.status() != TaskStatus.VERIFY) {
      throw new IllegalArgumentException("Mutation testing chạy khi kiểm chứng");
    }
    var room = projects.get(s.project).config().room();
    if (room.mutationCommand() == null || room.mutationCommand().isBlank()) {
      tasks.flags(s.project, s.taskId, f -> f.skippedSteps().contains(MUTATION_MISSING) ? f
          : f.withSkippedSteps(java.util.stream.Stream.concat(f.skippedSteps().stream(), java.util.stream.Stream.of(MUTATION_MISSING))
              .toList()), Actor.DEVMAP, "Mục 9: chưa cấu hình mutation testing, ghi bỏ qua");
      tasks.check(s.project, s.taskId, "mutation", "bỏ qua", Actor.DEVMAP);
      return "Chưa cấu hình room.mutation_command: ghi bỏ qua vào verify.md (mục Bước đã bỏ qua)";
    }
    StringBuilder md = new StringBuilder("# Mutation testing – " + s.taskId + "\n\n");
    double score = 100;
    for (String repoName : t.repos()) {
      RepoView w = worktree(s, repoName);
      if (w == null) {
        continue;
      }
      Path wt = Path.of(w.worktree());
      QualityGate.Step st = rules.runCommand(s.project, repoName, "mutation", room.mutationCommand(), wt, 30);
      Matcher m = SCORE.matcher(st.output());
      double v = -1;
      while (m.find()) {
        v = Double.parseDouble(m.group(1) != null ? m.group(1) : m.group(2));
      }
      if (!st.passed() || v < 0) {
        throw new IllegalArgumentException(repoName + ": mutation testing không chạy được hoặc không đọc được điểm: "
            + st.output().lines().reduce((a, b) -> b).orElse(""));
      }
      score = Math.min(score, v);
      md.append("## ").append(repoName).append(" @").append(git.head(wt), 0, 8).append(" – `").append(st.command()).append("`: ")
          .append(v).append("%\n\n```\n").append(st.output()).append("\n```\n");
    }
    String file = tasks.evidence(s.project, s.taskId, "mutation", md.toString());
    String result = score + "% (" + file + ")";
    tasks.check(s.project, s.taskId, "mutation", result, s.role.actor);
    if (score < room.mutationMinScore()) {
      String verify = optDoc(s, "verify.md");
      tasks.writeDoc(s.project, s.taskId, "verify.md", verify + "\n\n## Mutation testing KHÔNG ĐẠT\n\nĐiểm " + score + "% < ngưỡng "
          + room.mutationMinScore() + "% (" + file + "): test chưa bắt được thay đổi của code; Dev bổ sung assert/ca kiểm thử.\n",
          Actor.DEVMAP);
      s.written.add("verify.md");
      tasks.transition(s.project, s.taskId, TaskStatus.IMPLEMENT.code(), s.role.actor);
      return "Mutation " + result + " dưới ngưỡng " + room.mutationMinScore() + "%: đã trả ticket về Dev";
    }
    return "Mutation " + result + ", đạt ngưỡng " + room.mutationMinScore() + "%";
  }

  /**
   * "Sửa nhỏ" (BRD §9.1): DevMap checks the code itself instead of an SA session, writes verify.md and returns nothing; what only a reader
   * can judge (a file no document names, a changed signature somebody calls, a file the PMO must approve) is returned: SA verifies then.
   */
  List<String> autoVerify(String project, String id) {
    Task t = tasks.detail(project, id).task();
    java.util.function.Function<String, String> read = n -> {
      try {
        return tasks.readDoc(project, id, n).content();
      } catch (NoSuchElementException e) {
        return "";
      }
    };
    String brief = read.apply(tasks.requirement(project, id));
    VerifyFacts.Facts facts = verifier.compute(project, id, brief + "\n" + read.apply("plan.md"));
    List<String> doubts = new ArrayList<>(facts.mustMention());
    for (String repo : t.repos()) {
      TicketGitService.ScopeCheck scope = dev.checkScope(project, id, repo);
      doubts.addAll(scope.needApproval());
      doubts.addAll(scope.secrets());
    }
    if (facts.files().isEmpty()) {
      doubts.add("không có thay đổi nào");
    }
    if (!doubts.isEmpty()) {
      return doubts;
    }
    String proof = tasks.detail(project, id).docs().stream().filter(d -> d.startsWith("evidence/")).max(java.util.Comparator.naturalOrder())
        .map(d -> "[" + d + "](" + d + ")").orElse("–");
    StringBuilder rows = new StringBuilder();
    Brief.cases(brief).forEach(c -> rows.append("| ").append(c.id()).append(" | ").append(c.test()).append(" | ")
        .append(c.test().contains(":") || !c.test().equals(Brief.WAITING) ? "gate đạt" : "chưa có test riêng").append(" | – | ")
        .append(proof).append(" |\n"));
    tasks.writeDoc(project, id, "verify.md", "# Kiểm chứng\n\nDevMap kiểm tự động (mức Sửa nhỏ), không có phiên SA: quality gate đạt trên "
        + "đúng code này; mọi file đã đổi đều nằm trong kế hoạch; không đổi chữ ký hay API nào đang được gọi.\n\n"
        + "## AC → test → kết quả {#ac-test}\n\n| AC | test | kết quả | dòng code | bằng chứng |\n|---|---|---|---|---|\n" + rows
        + "\n## " + OUTSIDE_AC + "\n\nKhông có\n\n## " + CALLERS + "\n\nKhông có\n", Actor.DEVMAP);
    return List.of();
  }

  static final String MUTATION_MISSING = "mutation testing: chưa cấu hình room.mutation_command";

  private String setRisk(AgentSession s, String level, String reason) {
    TaskStatus st = tasks.detail(s.project, s.taskId).task().status();
    if (!PLANNING.contains(st)) {
      throw new IllegalArgumentException("Chỉ đề xuất mức rủi ro khi đang phân tích; ticket ở " + st.code() + ", PMO tự đổi nếu cần");
    }
    if (reason.isBlank()) {
      throw new IllegalArgumentException("Cần một câu lý do cho mức " + level + " (BR-36)");
    }
    boolean before = tasks.detail(s.project, s.taskId).task().assist();
    Task t = tasks.setLevel(s.project, s.taskId, level, reason, s.role.actor);
    com.devmap.ticket.Level now = com.devmap.ticket.Level.of(t);
    if (now.assist() || before) {
      return "Mức xử lý: " + now.label() + ". " + (!now.assist() ? "Kết thúc phiên: DevMap mở phiên phân tích của luồng code."
          : now == com.devmap.ticket.Level.ASK ? "Trả lời câu hỏi ngay trong câu trả lời cuối rồi kết thúc phiên."
          : before ? "Ghi kết quả bằng write_output." : "Kết thúc phiên: DevMap mở phiên viết tài liệu.");
    }
    return "Mức rủi ro: " + t.riskLevel() + (t.riskLevel().name().equalsIgnoreCase(level.strip()) ? ""
        : " (không hạ dưới luật cứng: " + tasks.floor(s.project, s.taskId).reason() + ")");
  }

  /** FR-43 / FR-11 / AC-11: SA decides only after writing verify.md in this session; passing needs every flagged item addressed. */
  private void requireVerified(AgentSession s, Task t, boolean passing) {
    if (s.mode != Mode.VERIFY || !s.written.contains("verify.md")) {
      throw new IllegalArgumentException("Ghi verify.md (đối chiếu AC với diff) trong phiên kiểm chứng trước khi quyết");
    }
    if (!passing) {
      return;
    }
    String verify = optDoc(s, "verify.md").toLowerCase();
    List<String> missing = facts(s).mustMention().stream().filter(m -> !verify.contains(m.toLowerCase())).toList();
    if (!missing.isEmpty()) {
      throw new IllegalArgumentException("verify.md chưa xét: " + missing
          + ". Lệch phạm vi hoặc chưa kiểm nơi gọi thì trả về Dev (implement)");
    }
    requireEvidence(s, t, optDoc(s, "verify.md"));
    if (t.reopened() > 0) {
      List<String> bugs = tasks.detail(s.project, s.taskId).docs().stream().filter(d -> d.startsWith("bugs/")).toList();
      String last = bugs.isEmpty() ? null : bugs.get(bugs.size() - 1).replaceAll("^bugs/|\\.md$", "");
      if (last != null && !required(s).contains(last)) {
        throw new IllegalArgumentException("Ticket mở lại: cập nhật " + tasks.requirement(s.project, s.taskId)
            + " theo logic đúng và thêm case " + last
            + " vào AC trước (FR-11)");
      }
    }
  }

  /** FR-245: what SA must tie to the plan, and what the clean gate left. */
  private String cleanFacts(AgentSession s) {
    CleanReport r = tasks.clean(s.project, s.taskId);
    if (r == null) {
      return "";
    }
    StringBuilder sb = new StringBuilder("\n### Hàm/class mới (mục \"Tối thiểu\": mỗi thứ một dòng với T-n hoặc AC-n)\n");
    r.created().forEach(c -> sb.append("- ").append(c.kind().equals("class") ? "class " : "").append('`').append(c.symbol()).append("` ")
        .append(c.file()).append(':').append(c.line()).append('\n'));
    return sb.append(r.created().isEmpty() ? "- (không có)\n" : "").append("\n### Cổng gọn\n")
        .append(r.markdown(dev.reasons(s.project, s.taskId))).toString();
  }

  /** FR-111: the evidence files DevMap saved for this ticket, newest first, so verify.md links real names instead of guessing. */
  private String evidenceList(AgentSession s) {
    List<String> files = tasks.detail(s.project, s.taskId).docs().stream().filter(d -> d.startsWith("evidence/"))
        .sorted(java.util.Comparator.reverseOrder()).toList();
    StringBuilder sb = new StringBuilder("\n### Bằng chứng có sẵn (mới nhất trước; link đúng tên này trong verify.md)\n");
    if (files.isEmpty()) {
      sb.append("- (chưa có; Dev cần chạy run_quality_gate)\n");
    }
    files.forEach(f -> sb.append("- ").append(f).append('\n'));
    return sb.toString();
  }

  /** Headings of verify.md the checks below ask for, exactly as sa.md and docs-format.md teach them (BR-26, PromptHeadingsTest). */
  static final String OUTSIDE_AC = "Thay đổi ngoài AC";
  static final String CALLERS = "Chỗ gọi đã kiểm";
  static final String CROSS_SERVICE = "Kịch bản xuyên service";
  static final String MINIMAL = "Tối thiểu";

  private static final Pattern EVIDENCE = Pattern.compile("evidence/[\\w-]+\\.md");

  /**
   * FR-111 / FR-112 / AC-67: every AC of analysis.md has a row in verify.md that links an existing evidence file (a claim without
   * evidence counts as not verified); the sections "Thay đổi ngoài AC" (empty) and "Chỗ gọi bị ảnh hưởng" exist. DEEP also needs
   * mutation testing and the cross-service scenario; a lesson owed (FR-114) must be written first.
   */
  private void requireEvidence(AgentSession s, Task t, String verify) {
    List<String> docs = tasks.detail(s.project, s.taskId).docs();
    List<String> noProof = new ArrayList<>();
    for (String ac : acIds(required(s))) {
      boolean proved = verify.lines().filter(l -> l.contains(ac)).anyMatch(l -> {
        Matcher m = EVIDENCE.matcher(l);
        while (m.find()) {
          if (docs.contains(m.group())) {
            return true;
          }
        }
        return false;
      });
      if (!proved) {
        noProof.add(ac);
      }
    }
    if (!noProof.isEmpty()) {
      throw new IllegalArgumentException("verify.md: " + noProof + " chưa có dòng dẫn tới bằng chứng (evidence/…md đã có); "
          + "khẳng định không kèm bằng chứng là chưa kiểm (AC-67)." + evidenceList(s));
    }
    String outside = section(verify, "thay đổi ngoài ac");
    boolean callers = DocFormat.section("verify.md", verify, "cho-goi") != null
        || section(verify, "chỗ gọi bị ảnh hưởng") != null; // the heading asked for until D-116, still in older documents
    if (outside == null || !callers) {
      throw new IllegalArgumentException("verify.md cần mục \"" + OUTSIDE_AC + "\" và \"" + CALLERS + "\" (FR-112)");
    }
    if (outside.lines().map(String::strip).filter(l -> !l.isEmpty())
        .anyMatch(l -> !l.matches("(?iu)[-*]?\\s*\\(?(không có|không|none|trống)\\)?\\.?"))) {
      throw new IllegalArgumentException("verify.md có thay đổi ngoài AC: trả về Dev (implement), không cho qua kiểm chứng");
    }
    if (t.riskLevel() == RiskLevel.DEEP) {
      if (t.checks().get("mutation") == null && !t.checks().containsKey(Task.GATE_UNCHECKED)) { // no gate, no mutation run either
        throw new IllegalArgumentException("Mức DEEP: chạy run_mutation trước khi kiểm chứng đạt");
      }
      if (section(verify, "kịch bản xuyên service") == null) {
        throw new IllegalArgumentException("Mức DEEP: verify.md cần mục \"" + CROSS_SERVICE + "\" theo plan.md");
      }
    }
    CleanReport clean = projects.get(s.project).config().cleanCode().enabled() ? tasks.clean(s.project, s.taskId) : null;
    if (clean != null) { // FR-245
      if (DocFormat.section("verify.md", verify, "toi-thieu") == null) {
        throw new IllegalArgumentException("verify.md cần mục \"" + MINIMAL + "\": mỗi hàm/class mới gắn với T-n/AC-n (FR-245)");
      }
      Set<String> known = new java.util.HashSet<>(acIds(required(s)));
      com.devmap.ticket.PlanItems.table(optDoc(s, "plan.md")).items().forEach(i -> known.add(i.id()));
      List<String> untied = clean.untied(verify, known, dev.reasons(s.project, s.taskId));
      if (!untied.isEmpty()) {
        throw new IllegalArgumentException("Mục \"Tối thiểu\" chưa gắn " + untied + " với T-n hoặc AC-n nào có thật. Không gắn được thì "
            + "là code thừa: trả về Dev (implement)");
      }
    }
    if (t.checks().get("lesson_needed") != null) {
      throw new IllegalArgumentException("Còn nợ bài học (" + t.checks().get("lesson_needed") + "): thêm test hồi quy và gọi add_lesson "
          + "(FR-114)");
    }
  }

  /** Body of the Markdown section whose heading contains name (case-insensitive), null when there is none. */
  static String section(String doc, String name) {
    StringBuilder out = null;
    for (String line : doc.split("\n")) {
      if (line.matches("^#{1,6}\\s+.*")) {
        if (out != null) {
          break;
        }
        if (line.toLowerCase(java.util.Locale.ROOT).contains(name)) {
          out = new StringBuilder();
        }
        continue;
      }
      if (out != null) {
        out.append(line).append('\n');
      }
    }
    return out == null ? null : out.toString();
  }

  /** BR-08: the questions become data the PMO answers one by one; the session has nothing left to do but end. */
  private String askPmo(AgentSession s, List<String> texts) {
    List<Question> asked = tasks.ask(s.project, s.taskId, s.role.actor, s.messageId, texts);
    return "Đã gửi PMO " + String.join(", ", asked.stream().map(Question::id).toList()) + ". Ghi tài liệu rồi kết thúc phiên, không "
        + "đoán câu trả lời và không gửi chốt; DevMap mở phiên mới khi PMO trả lời.";
  }

  /** FR-73 / FR-75: Dev may always write proposals; before approval that is all it may write. */
  private String writeProposal(AgentSession s, JsonNode args) {
    List<String> refs = new ArrayList<>();
    args.path("refs").forEach(r -> refs.add(r.asText()));
    Proposal.Location loc = args.hasNonNull("repo") || args.hasNonNull("file") || args.hasNonNull("signature")
        ? new Proposal.Location(args.path("repo").asText(null), args.hasNonNull("file") ? safePath(args.get("file").asText()) : null,
            args.path("signature").asText(null)) : null;
    Proposal p = proposals.create(s.project, s.taskId, new ProposalService.Input(s.role.name(), text(args, "type"), text(args, "summary"),
        loc, args.path("proposal").asText(""), args.path("affects").asText("TECHNICAL_ONLY"), refs, args.path("reply_to").asText(null)));
    return "Đã ghi đề xuất " + p.id() + " (vòng " + p.round() + "), trạng thái " + p.status();
  }

  private String diff(AgentSession s, String repo) {
    if (worktree(s, repo) == null) {
      throw notOpen(repo);
    }
    return withoutSecretFiles(dev.diff(s.project, s.taskId, repo));
  }

  private String show(AgentSession s, String repo, String commit) {
    if (!COMMIT.matcher(commit).matches()) {
      throw new IllegalArgumentException("Mã commit phải là 7-40 ký tự hex: " + commit);
    }
    GitService.Out o = git.run(Path.of(repoConfig(s, repo).path()), "show", "--stat", "--patch", "--format=%H %an %ad%n%s%n", commit);
    if (!o.ok()) {
      throw new NoSuchElementException(repo + ": không có commit " + commit);
    }
    return withoutSecretFiles(o.output());
  }

  /** One file's blocks of a diff; with no file, a diff about to be cut starts with its file list, so the agent can ask for the rest. */
  static String narrowDiff(String diff, String file) {
    List<String> blocks = List.of(diff.split("(?m)(?=^diff --git )"));
    if (file != null) {
      String one = String.join("", blocks.stream().filter(b -> file.equals(diffFile(b))).toList());
      return one.isEmpty() ? "Diff không có file " + file : one;
    }
    if (diff.length() <= MAX_TEXT) {
      return diff;
    }
    List<String> files = blocks.stream().map(AgentTools::diffFile).filter(f -> f != null).distinct().toList();
    return "Diff dài, chỉ hiện phần đầu. " + files.size() + " file trong diff (xem từng file bằng tham số file):\n"
        + String.join("\n", files) + "\n\n" + diff;
  }

  private static String diffFile(String block) {
    var m = DIFF_FILE.matcher(block);
    return m.find() ? m.group(1) : null;
  }

  /** Drops whole file blocks of secret files from a diff before masking (FR-34). */
  static String withoutSecretFiles(String diff) {
    StringBuilder out = new StringBuilder();
    for (String block : diff.split("(?m)(?=^diff --git )")) {
      var m = DIFF_FILE.matcher(block);
      if (m.find() && SecretFiles.isSecret(m.group(1))) {
        out.append("diff --git a/").append(m.group(1)).append(" (file bí mật, không hiển thị)\n");
      } else {
        out.append(block);
      }
    }
    return out.toString();
  }

  /** FR-226: local search over the signature index of the ticket's repos (every repo while SA has picked none). */
  private String findSimilar(AgentSession s, JsonNode args) {
    String only = args.path("repo").asText("");
    List<String> repos = only.isBlank() ? tasks.detail(s.project, s.taskId).task().repos() : List.of(repoConfig(s, only).name());
    if (repos.isEmpty()) {
      repos = projects.get(s.project).config().repos().stream().map(RepoConfig::name).toList();
    }
    List<Utilities.Similar> found = graphs.similar(s.project, repos, text(args, "name"), args.path("signature").asText(null),
        args.path("description").asText(""), Set.of());
    return found.isEmpty() ? "Không thấy hàm nào gần giống trong " + repos
        : String.join("\n", found.stream().map(x -> "- " + x).toList());
  }

  /** FR-227: an edit that adds a function DevMap already knows a twin of. before: null for a new file. */
  private String reuseHint(AgentSession s, String repo, String path, String before, String after) {
    if (!indexer.indexable(path) || !projects.get(s.project).config().cleanCode().enabled()) {
      return "";
    }
    CodeShape now = CodeShape.of(path, after);
    if (now == null) {
      return "";
    }
    CodeShape was = CodeShape.of(path, before);
    Set<String> old = was == null ? Set.of() : was.functions().stream().map(CodeShape.Fn::symbol).collect(Collectors.toSet());
    Set<String> own = now.functions().stream().map(CodeShape.Fn::symbol).collect(Collectors.toSet());
    StringBuilder sb = new StringBuilder();
    now.functions().stream().filter(f -> !old.contains(f.symbol()) && !f.accessor() && !f.annotations().contains("Override")).limit(20)
        .forEach(f -> graphs.similar(s.project, List.of(repo), f.symbol(), f.signature(), "", own).stream().limit(2).forEach(x -> sb
            .append("\nĐã có ").append(x).append(": thay cho `").append(f.name())
            .append("` thì dùng lại, hoặc ghi lý do không dùng (explain_change)")));
    return sb.toString();
  }

  /** FR-251, then FR-227; before: the file's text before the edit, null for a new file. */
  private String edited(AgentSession s, String repo, String path, Path f, String before) {
    CleanCodeConfig cfg = projects.get(s.project).config().cleanCode();
    Path root = Path.of(worktree(s, repo).worktree());
    String hook = cfg.enabled() ? EditHook.after(root, safePath(path), before, cfg.hooks()) : "";
    String now = read(f);
    if (s.mode == Mode.SIMPLIFY) {
      int n = s.lines.addAndGet((int) (now.lines().count() - (before == null ? 0 : before.lines().count())));
      s.activity = "Đang rút gọn: " + (n > 0 ? "+" + n : n < 0 ? "−" + -n : "0") + " dòng";
      return hook;
    }
    return hook + reuseHint(s, repo, safePath(path), before, now);
  }

  /** null when there is no such text file. */
  private static String read(Path f) {
    try {
      return Files.isRegularFile(f) ? Files.readString(f) : null;
    } catch (IOException e) {
      return null;
    }
  }

  /**
   * FR-242: a simplify session stays inside the files of the diff, leaves the tests alone (they are what proves the behaviour did not
   * change) and keeps every endpoint and every function that code outside the diff calls. after: null = the file is deleted.
   */
  private void requireSimplifies(AgentSession s, String repo, String path, Path f, String after) {
    if (s.mode != Mode.SIMPLIFY) {
      return;
    }
    RepoView w = worktree(s, repo);
    Path root = Path.of(w.worktree());
    Set<String> diff = s.diffFiles.computeIfAbsent(repo, k -> Stream.concat(w.files().stream(), w.uncommitted().stream())
        .collect(Collectors.toCollection(java.util.TreeSet::new)));
    if (!diff.contains(path)) {
      throw new IllegalArgumentException("Rút gọn chỉ sửa file trong diff của ticket: " + path + " nằm ngoài");
    }
    if (VerifyFacts.isTest(path)) {
      throw new IllegalArgumentException("Rút gọn không sửa file test: test là bằng chứng hành vi không đổi");
    }
    if (after == null && git.show(root, w.baseCommit(), path) != null) {
      throw new IllegalArgumentException("Rút gọn chỉ xoá được file do ticket tạo: " + path + " có từ trước");
    }
    String before = read(f);
    CodeShape was = CodeShape.of(path, before);
    if (was == null) {
      return;
    }
    if (after != null) {
      List<String> now = endpoints(path, after);
      List<String> gone = endpoints(path, before).stream().filter(e -> !now.contains(e)).toList();
      if (!gone.isEmpty()) {
        throw new IllegalArgumentException("Rút gọn không được đổi hay bỏ endpoint " + gone);
      }
    }
    CodeShape now = after == null ? null : CodeShape.of(path, after);
    Set<String> kept = now == null ? Set.of() : now.functions().stream().map(x -> x.key() + x.signature()).collect(Collectors.toSet());
    Set<String> types = now == null ? Set.of() : now.types().stream().map(CodeShape.Type::name).collect(Collectors.toSet());
    for (CodeShape.Fn x : was.functions()) {
      if (!kept.contains(x.key() + x.signature()) && usedOutside(root, x.name(), x.params().size(), diff)) {
        throw new IllegalArgumentException("Rút gọn không được đổi chữ ký hay bỏ `" + x.symbol() + "`: file ngoài diff đang gọi");
      }
    }
    was.types().stream().map(CodeShape.Type::name).filter(x -> !types.contains(x) && usedOutside(root, x, -1, diff)).findFirst()
        .ifPresent(x -> {
          throw new IllegalArgumentException("Rút gọn không được bỏ `" + x + "`: file ngoài diff đang dùng");
        });
  }

  private List<String> endpoints(String path, String text) {
    try {
      return indexer.extract(path, text.getBytes(StandardCharsets.UTF_8)).endpoints().stream()
          .map(e -> e.method() + " " + e.path()).toList();
    } catch (RuntimeException | LinkageError e) {
      return List.of();
    }
  }

  /** args: number of arguments, -1 for a type. Java calls are matched by name and arguments, anything else by the word. */
  private boolean usedOutside(Path root, String name, int args, Set<String> diff) {
    List<String> files = git.run(root, "-c", "core.quotepath=off", "grep", "-lwIF", "--untracked", "-e", name).output().lines()
        .filter(x -> !diff.contains(x) && !SecretFiles.isSecret(x) && CodeShape.supports(x)).toList();
    if (args < 0) {
      return !files.isEmpty();
    }
    Map<String, String> java = new java.util.HashMap<>();
    files.stream().filter(x -> x.endsWith(".java")).forEach(x -> java.put(x, String.valueOf(read(root.resolve(x)))));
    return files.stream().anyMatch(x -> !x.endsWith(".java")) || new JavaCalls(java).calledOutside(name, args, diff);
  }

  private String gate(AgentSession s) {
    if (tasks.detail(s.project, s.taskId).task().status() != TaskStatus.IMPLEMENT) {
      throw new IllegalArgumentException("Chỉ chạy quality gate khi ticket đang triển khai (PMO đã chốt)");
    }
    StringBuilder sb = new StringBuilder();
    List<QualityGate.Result> results = dev.gate(s.project, s.taskId, s.role.actor);
    long violations = results.stream().flatMap(r -> r.steps().stream()).filter(st -> st.name().equals("clean_code") && !st.passed())
        .flatMap(st -> st.output().lines()).filter(l -> l.contains(": error [")).count();
    s.activity = violations == 0 ? null : "Dev đang sửa " + violations + " vi phạm cổng gọn";
    for (QualityGate.Result r : results) {
      sb.append(r.service()).append(": ").append(r.passed() ? "ĐẠT" : "KHÔNG ĐẠT").append('\n');
      // the command too: otherwise the agent repeats the one an older summary.md names
      r.steps().forEach(st -> sb.append("- ").append(st.name()).append(" (").append(st.command()).append("): ")
          // clean_code: one short line per violation already (FR-239), warnings included, so nothing is cut
          .append(st.passed() ? "đạt" : "không đạt").append(st.name().equals("clean_code") ? st.output().isBlank() ? "" : "\n" + st.output()
              : st.passed() ? "" : "\n" + ToolOutput.digest(st.output())).append('\n'));
    }
    Task t = tasks.detail(s.project, s.taskId).task();
    if (t.flags().needsPmo() != null && t.flags().needsPmo().startsWith("Dev tự sửa thất bại")) {
      s.stop = t.flags().needsPmo(); // FR-107: stop and wait for the PMO, every later tool call is refused
      sb.append("DỪNG: ").append(t.flags().needsPmo()).append(". PMO sẽ quyết; tóm tắt lỗi vào summary.md rồi kết thúc.\n");
    } else if (t.flags().envUnavailable() != null) {
      sb.append("Môi trường test không chạy được: ").append(t.flags().envUnavailable().reason())
          .append(". Không sửa code vì lỗi này; DevMap chờ PMO thử lại hoặc bỏ qua bước.\n");
    }
    return sb.append("Bản đầy đủ của log trong evidence/ (tên file: verify_facts); chỉ đọc khi bản rút gọn không đủ.").toString();
  }

  /** FR-108 depends_on: SA names tickets that must be Done before this one is implemented. */
  private String dependsOn(AgentSession s, JsonNode ids) {
    if (!ids.isArray()) {
      throw new IllegalArgumentException("tasks phải là mảng mã task");
    }
    List<String> list = new ArrayList<>();
    ids.forEach(x -> list.add(x.asText()));
    Task t = tasks.dependsOn(s.project, s.taskId, list, s.role.actor);
    return t.flags().dependsOn().isEmpty() ? "Không còn phụ thuộc task nào chưa Done" : "Chờ " + t.flags().dependsOn() + " xong trước";
  }

  private String writeFile(AgentSession s, String repo, String path, String content) {
    Path f = editable(s, repo, path);
    if (ExcelText.isExcel(path)) {
      throw new IllegalArgumentException("File Excel chỉ đọc, không ghi được: " + path);
    }
    if (content.contains("[MASKED_")) {
      throw new IllegalArgumentException("Nội dung có giá trị đã che [MASKED_…]: không ghi giá trị che vào code; PMO tự điền nếu cần");
    }
    requireSimplifies(s, repo, safePath(path), f, content);
    String before = read(f);
    try {
      Files.createDirectories(f.getParent());
      Files.writeString(f, content);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return "Đã ghi " + repo + ":" + path + scopeWarning(s, repo, path) + edited(s, repo, path, f, before);
  }

  private String deleteFile(AgentSession s, String repo, String path) {
    Path f = editable(s, repo, path);
    requireSimplifies(s, repo, safePath(path), f, null);
    try {
      if (!Files.deleteIfExists(f)) {
        throw new NoSuchElementException("Không có file " + path);
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return "Đã xoá " + repo + ":" + path + scopeWarning(s, repo, path);
  }

  private String editFile(AgentSession s, String repo, String path, String old, String now) {
    Path f = editable(s, repo, path);
    if (ExcelText.isExcel(path)) {
      throw new IllegalArgumentException("File Excel chỉ đọc, không sửa được: " + path);
    }
    if (old.contains("[MASKED_") || now.contains("[MASKED_")) {
      throw new IllegalArgumentException("Đoạn có giá trị đã che [MASKED_…]: dòng chứa bí mật do PMO tự sửa");
    }
    String raw;
    try {
      raw = Files.readString(f);
      boolean crlf = raw.contains("\r\n");
      String text = crlf ? raw.replace("\r\n", "\n") : raw;
      int at = text.indexOf(old);
      if (old.isEmpty() || at < 0 || text.indexOf(old, at + 1) >= 0) {
        throw new IllegalArgumentException("old phải khớp đúng một lần trong " + path + "; lấy lại đoạn code bằng get_snippet");
      }
      String out = text.substring(0, at) + now + text.substring(at + old.length());
      requireSimplifies(s, repo, safePath(path), f, out);
      Files.writeString(f, crlf ? out.replace("\n", "\r\n") : out); // keep the file's line endings: no whole-file diff
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return "Đã sửa " + repo + ":" + path + scopeWarning(s, repo, path) + edited(s, repo, path, f, raw);
  }

  /** FR-34 + NFR-06: inside the ticket worktree only, never a secret file, only while the ticket is in development. */
  private Path editable(AgentSession s, String repo, String path) {
    if (tasks.detail(s.project, s.taskId).task().status() != TaskStatus.IMPLEMENT) {
      throw new IllegalArgumentException("Chỉ sửa code khi ticket đang triển khai (PMO đã chốt); trước đó Dev chỉ ghi đề xuất bằng "
          + "write_proposal (FR-73)");
    }
    RepoView w = worktree(s, repo);
    if (w == null) {
      throw notOpen(repo);
    }
    Path root = Path.of(w.worktree()).toAbsolutePath().normalize();
    Path f = root.resolve(safePath(path)).normalize();
    if (!f.startsWith(root) || f.startsWith(root.resolve(".git"))) {
      throw new IllegalArgumentException("Đường dẫn phải nằm trong repo của ticket");
    }
    return f;
  }

  private String scopeWarning(AgentSession s, String repo, String path) {
    RuleService.ScopeReport r = rules.scope(s.project, repo, List.of(path));
    return r.clean() ? "" : ". Lưu ý: file thuộc thư mục cấm/DB schema/dependency, PMO phải duyệt trước khi commit";
  }

  /** NFR-10: repo, service and rule of a tool call for the audit log; the service comes from the file path when there is one. */
  String[] auditFields(AgentSession s, String name, JsonNode args) {
    String repo = args.path("repo").asText(null);
    String path = args.hasNonNull("path") ? args.path("path").asText() : args.path("file").asText(null);
    String service = null;
    if (repo != null) {
      try {
        service = rules.serviceOf(s.project, repo, path);
      } catch (RuntimeException e) {
        // unknown repo: the tool call already failed and says so
      }
    }
    String rule = switch (name) {
      case "write_file", "edit_file", "delete_file" -> "scope + chặn file bí mật (FR-32, FR-34)";
      case "run_quality_gate" -> "quality: tách lớp, phân tích tĩnh, unit test";
      case "set_status", "set_repos", "set_risk", "set_depends_on", "run_mutation",
          "add_lesson" -> "bảng chuyển trạng thái CR-04 §7, cổng duyệt PMO, luật cứng FR-103";
      case "ask_pmo" -> "câu hỏi chờ PMO (BR-08), che bí mật";
      case "write_proposal", "resolve_proposal" -> "đề xuất có cấu trúc, che bí mật (FR-75)";
      default -> "lọc bí mật, ngữ cảnh 2–3 tầng, không nguyên file (FR-34/35)";
    };
    return new String[] {repo, service, rule};
  }

  /** Relative path inside a repo, never a secret file (refused before any read, FR-34). */
  static String safePath(String path) {
    String p = path.replace('\\', '/').replaceAll("^\\./", "");
    if (p.isBlank() || p.startsWith("/") || p.matches("^[A-Za-z]:.*") || List.of(p.split("/")).contains("..")) {
      throw new IllegalArgumentException("Đường dẫn phải là đường dẫn tương đối trong repo: " + path);
    }
    if (SecretFiles.isSecret(p)) {
      throw new IllegalArgumentException("File bí mật, DevMap không bao giờ mở: " + path);
    }
    return p;
  }

  private boolean allowed(Tool t, Role role) {
    return t.roles().contains(role) && (!t.name().startsWith("java_") || plugins.granted(role, "lsp-java"));
  }

  /** JDT.LS works on files on disk: the ticket worktree when there is one, else the repo folder itself. */
  private Path javaRoot(AgentSession s, String repo) {
    RepoView w = worktree(s, repo);
    return w != null ? Path.of(w.worktree()) : repoConfig(s, repo).dir();
  }

  private static String javaFile(JsonNode args) {
    String file = safePath(text(args, "file")).replace('\\', '/');
    if (!file.endsWith(".java")) {
      throw new IllegalArgumentException("Chỉ file .java: " + file);
    }
    return file;
  }

  private static NoSuchElementException notOpen(String repo) {
    return new NoSuchElementException(repo + ": ticket chưa mở branch ở repo này. DevMap tự mở repo khi bắt đầu phiên; lý do chưa mở "
        + "được nằm ở ghi chú \"Không pull được nhánh nền\" đầu phiên. Báo PMO đúng lý do đó, không hỏi PMO mở repo");
  }

  private RepoView worktree(AgentSession s, String repo) {
    return dev.view(s.project, s.taskId).repos().stream().filter(r -> r.repo().equals(repo) && r.head() != null).findFirst().orElse(null);
  }

  private RepoConfig repoConfig(AgentSession s, String repo) {
    Project p = projects.get(s.project);
    return p.config().repos().stream().filter(r -> r.name().equals(repo)).findFirst()
        .orElseThrow(() -> new NoSuchElementException("Dự án không có repo " + repo
            + "; code ngoài dự án thì đọc bằng list_reference/read_reference nếu PMO đã thêm vào Thư mục tham khảo"));
  }

  /** FR-134: the agent gets the body; the front matter is for DevMap and the reader page. */
  private String doc(AgentSession s, String name) {
    return DocFormat.body(tasks.readDoc(s.project, s.taskId, name).content());
  }

  private String optRaw(AgentSession s, String name) {
    try {
      return tasks.readDoc(s.project, s.taskId, name).content();
    } catch (NoSuchElementException e) {
      return "";
    }
  }

  /** The document with the ticket's AC: brief.md, or analysis.md of a ticket from before. */
  private String required(AgentSession s) {
    return optDoc(s, tasks.requirement(s.project, s.taskId));
  }

  String optDoc(AgentSession s, String name) {
    try {
      return doc(s, name);
    } catch (NoSuchElementException e) {
      return "";
    }
  }

  String mask(AgentSession s, String text) {
    return masker.mask(text, projects.get(s.project).config().secrets()).text();
  }

  private static String line(Node n) {
    return "- " + n.id() + " | " + n.kind() + (n.signature() == null || n.signature().isBlank() ? "" : " | " + n.signature())
        + (n.file() == null || n.file().isBlank() ? "" : " | " + n.repo() + ":" + n.file() + (n.line() > 0 ? ":" + n.line() : "")) + "\n";
  }

  private static String cap(String text) {
    return text.length() <= MAX_TEXT ? text : text.substring(0, MAX_TEXT) + "\n…(đã cắt, hỏi hẹp hơn)";
  }

  private static List<String> strings(JsonNode array) {
    List<String> out = new ArrayList<>();
    if (array != null && array.isArray()) {
      array.forEach(x -> out.add(x.asText()));
    }
    return out;
  }

  private static String text(JsonNode args, String field) {
    JsonNode v = args.get(field);
    if (v == null || v.isNull()) {
      throw new IllegalArgumentException("Thiếu tham số " + field);
    }
    return v.asText();
  }

  /** fields: "name:type:description", "name?:..." for optional. */
  private static Tool tool(String name, String description, Set<Role> roles, String... fields) {
    ObjectNode schema = JSON.createObjectNode().put("type", "object");
    ObjectNode props = schema.putObject("properties");
    ArrayNode required = JSON.createArrayNode();
    for (String f : fields) {
      String[] p = f.split(":", 3);
      boolean optional = p[0].endsWith("?");
      String key = optional ? p[0].substring(0, p[0].length() - 1) : p[0];
      ObjectNode prop = props.putObject(key).put("type", p[1]).put("description", p[2]);
      if (p[1].equals("array")) {
        prop.putObject("items").put("type", "string");
      }
      if (!optional) {
        required.add(key);
      }
    }
    if (!required.isEmpty()) {
      schema.set("required", required);
    }
    return new Tool(name, description, schema, roles);
  }
}
