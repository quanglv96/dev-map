package com.devmap.agent;

import com.devmap.config.ProjectService;
import com.devmap.ticket.DocFormat;
import com.devmap.ticket.DocLint;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService;
import com.devmap.ticket.TaskService.Actor;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

/**
 * FR-143: moves ticket documents written before FR-134 to the new format with the cheap model (config.yml docs.migrate_model), one
 * call per document and no tools. The old file is kept in backup/format1/ (and as the previous version of analysis/plan), the result
 * is linted, and tickets with lint errors are reported for the PMO to read again.
 */
@Service
public class DocMigration {

  public record Report(String ticket, List<String> migrated, List<DocLint.Issue> issues, String error) {

    public boolean needsReview() {
      return error != null || issues.stream().anyMatch(DocLint.Issue::error);
    }
  }

  private static final List<String> DOCS = List.of("analysis.md", "plan.md", "verify.md", "summary.md");
  private static final String TASK = """
      Chuyển tài liệu dưới đây sang đúng định dạng trên.
      - Giữ nguyên mọi thông tin và mọi mã có sẵn (AC-n, BR-n, TC-n, D-n…); chỉ xếp lại vào đúng mục, đổi sang bảng hoặc gạch đầu \
      dòng, bỏ câu dẫn dắt. Không thêm thông tin mới, không bịa mã mới cho thứ chưa có.
      - Nội dung không thuộc mục bắt buộc nào: đặt ở mục bổ sung cuối file.
      - Chỉ trả về nội dung Markdown của file, không giải thích, không bọc trong ```.
      """;

  private final TaskService tasks;
  private final AgentService agents;
  private final AgentProvider provider;
  private final ProjectService projects;
  private final ChatRepository chats;
  private final Path scratch;
  private final TokenLog tokens = new TokenLog();

  public DocMigration(TaskService tasks, AgentService agents, AgentProvider provider, ProjectService projects, ChatRepository chats,
      @Value("${devmap.home:${user.home}/.devmap}") Path home) {
    this.tasks = tasks;
    this.agents = agents;
    this.provider = provider;
    this.projects = projects;
    this.chats = chats;
    this.scratch = home.resolve("sessions").resolve("migrate");
  }

  /** only: one ticket id, or null for every ticket of the project. */
  public List<Report> migrate(String project, String only) {
    List<Report> out = new ArrayList<>();
    for (Task t : tasks.list(project)) {
      if (only == null || only.isBlank() || only.equals(t.id())) {
        out.add(migrateTicket(project, t.id()));
      }
    }
    return out;
  }

  Report migrateTicket(String project, String id) {
    List<String> done = new ArrayList<>();
    try {
      agents.requireIdle(project, id);
      if (tasks.addTaskSummary(project, id)) {
        done.add("task.md");
      }
      Path folder = tasks.folder(project, id);
      for (String doc : DOCS) {
        String content = read(project, id, doc);
        if (content.isBlank() || DocFormat.format(content) >= DocFormat.VERSION) {
          continue;
        }
        backup(folder, doc, content);
        tasks.writeDoc(project, id, doc, convert(project, id, doc, DocFormat.body(content)), Actor.DEVMAP);
        done.add(doc);
      }
      if (!done.isEmpty()) {
        tasks.note(project, id, Actor.DEVMAP, "Chuyển tài liệu sang định dạng mới (FR-143): " + done + "; bản cũ ở backup/format1/");
      }
      return new Report(id, done, tasks.lint(project, id), null);
    } catch (RuntimeException e) {
      return new Report(id, done, List.of(), e.getMessage());
    }
  }

  private String convert(String project, String id, String doc, String body) {
    String token = UUID.randomUUID().toString();
    Path dir = scratch.resolve(token);
    AgentProvider.Result r;
    try {
      Files.createDirectories(dir);
      String model = projects.get(project).config().docs().migrateModel();
      r = provider.run(new AgentProvider.Call(resource("docs-format.md") + "\n\n" + TASK, "File: " + doc + "\n\n" + body, dir, null, token,
          model), e -> { });
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } finally {
      chats.deleteTree(dir);
    }
    tokens.record(Path.of(projects.get(project).dataDir()), id, "DEVMAP", "migrate/" + doc, r,
        Map.of("doc:" + doc, TokenLog.estimate(body)), null);
    if (!r.ok()) {
      throw new IllegalStateException("Model lỗi khi chuyển " + doc + ": " + r.text());
    }
    String text = r.text().strip().replaceFirst("^```(?:markdown|md)?\\n", "").replaceFirst("\\n```$", "");
    // the cheap model sometimes writes the right headings without {#id}: DevMap adds the ids; no required section at all = refused
    String withIds = com.devmap.ticket.DocFormat.withIds(doc, text);
    if (!com.devmap.ticket.DocFormat.hasRequiredSection(doc, withIds)) {
      throw new IllegalStateException(doc + ": kết quả không theo định dạng mới, giữ bản cũ");
    }
    return withIds;
  }

  private String read(String project, String id, String doc) {
    try {
      return tasks.readDoc(project, id, doc).content();
    } catch (NoSuchElementException e) {
      return "";
    }
  }

  private static void backup(Path folder, String doc, String content) {
    Path f = folder.resolve("backup/format1").resolve(doc);
    try {
      if (!Files.exists(f)) {
        Files.createDirectories(f.getParent());
        Files.writeString(f, content, StandardCharsets.UTF_8);
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String resource(String name) {
    try (var in = new ClassPathResource("prompts/" + name).getInputStream()) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
