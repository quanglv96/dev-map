package com.devmap.jira;

import com.devmap.config.JiraConfig;
import com.devmap.config.Project;
import com.devmap.config.ProjectService;
import com.devmap.jira.JiraClient.JiraException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * PROMPT_JIRA FR-161 → FR-169: the Jira tab of a project. Connection check (detects Cloud or Server/DC), token in the OS key store,
 * project list, create metadata of the chosen project (cached on this machine, "Làm mới metadata"), checks that every required field
 * has a value before the section is saved, and the test push (FR-168).
 */
@Service
public class JiraConfigService {

  /** One allowed value of a select-like field: Jira's id and what the PMO sees. */
  public record Allowed(String id, String label) {
  }

  /** A create-screen field of one issue type; type: schema type (string, number, array, option, user...). */
  public record Field(String id, String name, boolean required, boolean hasDefault, String type, List<Allowed> allowed) {
  }

  public record IssueType(String id, String name, boolean subtask, List<Field> fields) {
  }

  /** Create metadata of the project, cached in ~/.devmap/jira-meta/&lt;project&gt;.json (not synced: another machine reads its own). */
  public record Meta(String projectKey, String at, String accountId, String accountName, String displayName, List<IssueType> types,
      List<String> components, String epicLinkField, String epicNameField) {
  }

  /** What the tab shows; token: a token for this project is in this machine's key store. */
  public record Status(JiraConfig config, boolean token, String user, Meta meta, List<String> problems) {
  }

  /** Result of "Kiểm tra kết nối": the account and the detected Jira type. */
  public record Check(String account, String type, String version) {
  }

  public record TestIssue(String key, String url) {
  }

  /** Fields DevMap fills itself; a required one of these never needs a default from the PMO. */
  private static final Set<String> HANDLED = Set.of("project", "issuetype", "summary", "description", "reporter", "labels",
      "components", "assignee", "parent", "timetracking");

  private static final ObjectMapper JSON = new ObjectMapper()
      .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
      .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
      .enable(SerializationFeature.INDENT_OUTPUT);

  private final ProjectService projects;
  private final JiraSecrets secrets;
  private final Path metaDir;

  public JiraConfigService(ProjectService projects, JiraSecrets secrets, @Value("${devmap.home:${user.home}/.devmap}") Path home) {
    this.projects = projects;
    this.secrets = secrets;
    this.metaDir = home.resolve("jira-meta");
  }

  public JiraConfig config(String project) {
    Project p = projects.get(project);
    if (p.config() == null) {
      throw new IllegalStateException(p.error());
    }
    return p.config().jira();
  }

  public Status status(String project) {
    JiraConfig cfg = config(project);
    Optional<JiraSecrets.Cred> cred = secrets.load(project);
    Meta meta = meta(project);
    return new Status(cfg, cred.isPresent(), cred.map(JiraSecrets.Cred::user).orElse(""), meta, problems(cfg, meta));
  }

  /** FR-162: the PMO saves email and token; only "đã lưu" is shown afterwards. */
  public void saveToken(String project, String user, String token) {
    config(project);
    if (token == null || token.isBlank()) {
      throw new IllegalArgumentException("Chưa nhập token");
    }
    secrets.save(project, user == null ? "" : user.strip(), token.strip());
  }

  public void removeToken(String project) {
    config(project);
    secrets.remove(project);
  }

  /** A client for the project with this machine's token; refused with the FR-169 message when there is none. */
  public JiraClient client(String project) {
    return client(config(project), project);
  }

  JiraClient client(JiraConfig cfg, String project) {
    JiraSecrets.Cred c = secrets.load(project)
        .orElseThrow(() -> new IllegalStateException("Chưa có token Jira trên máy này: vào Cấu hình → Jira để nhập token"));
    if (cfg.url().isBlank()) {
      throw new IllegalStateException("Chưa nhập Jira URL trong Cấu hình → Jira");
    }
    return new JiraClient(cfg.url(), cfg.cloud(), c.user(), c.token());
  }

  /**
   * FR-162 "Kiểm tra kết nối": url/user/token as typed (token blank = the saved one). The type comes from serverInfo
   * (deploymentType "Cloud" = Cloud, anything else Server/DC), then the account is read with the matching authentication.
   */
  public Check check(String project, String url, String user, String token) {
    config(project);
    String u = url == null ? "" : url.strip().replaceFirst("/+$", "");
    if (!u.matches("https?://[^\\s/]+.*")) {
      throw new IllegalArgumentException("Jira URL phải bắt đầu bằng https://");
    }
    JiraSecrets.Cred saved = secrets.load(project).orElse(null);
    String tok = token != null && !token.isBlank() ? token.strip() : saved == null ? null : saved.token();
    String usr = user != null && !user.isBlank() ? user.strip() : saved == null ? "" : saved.user();
    if (tok == null) {
      throw new IllegalArgumentException("Chưa nhập token");
    }
    String type = detect(u, usr, tok);
    boolean cloud = type.equals("cloud");
    if (cloud && usr.isBlank()) {
      throw new IllegalArgumentException("Jira Cloud cần email của tài khoản đi kèm API token");
    }
    JiraClient c = new JiraClient(u, cloud, usr, tok);
    JsonNode me = c.myself();
    JsonNode info = c.serverInfo();
    return new Check(me.path("displayName").asText(me.path("name").asText()), type, info.path("version").asText(""));
  }

  private static String detect(String url, String user, String token) {
    if (URI.create(url).getHost() != null && URI.create(url).getHost().endsWith(".atlassian.net")) {
      return "cloud";
    }
    try { // /rest/api/2/serverInfo answers on both kinds of site
      JsonNode info = new JiraClient(url, false, user, token).serverInfo();
      return "Cloud".equalsIgnoreCase(info.path("deploymentType").asText()) ? "cloud" : "server";
    } catch (JiraException e) {
      if (e.offline()) {
        throw e;
      }
      return user.contains("@") ? "cloud" : "server";
    }
  }

  /** FR-163: key and name of the projects the account can create issues in. */
  public List<Allowed> projectList(String project) {
    return projectList(project, config(project));
  }

  /** form: the tab's values not saved yet (URL, type). */
  public List<Allowed> projectList(String project, JiraConfig form) {
    List<Allowed> out = new ArrayList<>();
    client(form, project).projects().forEach(p -> out.add(new Allowed(p.path("key").asText(), p.path("name").asText())));
    return out;
  }

  /** FR-163 "Làm mới metadata": issue types, their create fields, components, Epic fields (Server/DC) and the account. */
  public Meta refreshMeta(String project) {
    return refreshMeta(project, config(project));
  }

  /** cfg: the tab's values (project key and issue type mapping may not be saved yet: saving needs this metadata). */
  public Meta refreshMeta(String project, JiraConfig cfg) {
    Meta meta = readMeta(project, cfg);
    try {
      Files.createDirectories(metaDir);
      com.devmap.config.Yaml.writeText(metaDir.resolve(project + ".json"), JSON.writeValueAsString(meta));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return meta;
  }

  /**
   * The metadata a push uses: the cached one for the config's project, read fresh (not cached) for a ticket aimed at another project.
   */
  public Meta meta(String project, JiraConfig cfg) {
    return cfg.projectKey().equals(config(project).projectKey()) ? meta(project) : readMeta(project, cfg);
  }

  private Meta readMeta(String project, JiraConfig cfg) {
    config(project);
    if (cfg.projectKey().isBlank()) {
      throw new IllegalArgumentException("Chưa chọn project Jira");
    }
    JiraClient c = client(cfg, project);
    JsonNode me = c.myself();
    Set<String> wanted = new LinkedHashSet<>(cfg.issueTypes().values());
    List<IssueType> types = new ArrayList<>();
    for (JsonNode t : c.issueTypes(cfg.projectKey())) {
      String name = t.path("name").asText();
      List<Field> fields = wanted.contains(name) ? fields(c.createFields(cfg.projectKey(), t.path("id").asText())) : List.of();
      types.add(new IssueType(t.path("id").asText(), name, t.path("subtask").asBoolean(), fields));
    }
    List<String> comps = new ArrayList<>();
    c.components(cfg.projectKey()).forEach(x -> comps.add(x.path("name").asText()));
    String epicLink = null;
    String epicName = null;
    if (!cfg.cloud()) {
      for (JsonNode f : c.allFields()) {
        String custom = f.path("schema").path("custom").asText("");
        if (custom.endsWith(":gh-epic-link")) {
          epicLink = f.path("id").asText();
        } else if (custom.endsWith(":gh-epic-label")) {
          epicName = f.path("id").asText();
        }
      }
    }
    return new Meta(cfg.projectKey(), LocalDateTime.now().withNano(0).toString(), me.path("accountId").asText(null),
        me.path("name").asText(null), me.path("displayName").asText(""), types, comps, epicLink, epicName);
  }

  private static List<Field> fields(List<JsonNode> raw) {
    List<Field> out = new ArrayList<>();
    for (JsonNode f : raw) {
      List<Allowed> allowed = new ArrayList<>();
      f.path("allowedValues").forEach(a -> allowed.add(new Allowed(a.path("id").asText(),
          a.path("value").asText(a.path("name").asText(a.path("key").asText())))));
      String id = f.path("fieldId").asText(f.path("key").asText());
      out.add(new Field(id, f.path("name").asText(id), f.path("required").asBoolean(), f.path("hasDefaultValue").asBoolean(),
          f.path("schema").path("type").asText(""), allowed));
    }
    return out;
  }

  /** The cached metadata of this machine, null when never read. */
  public Meta meta(String project) {
    Path f = metaDir.resolve(project + ".json");
    try {
      return Files.isRegularFile(f) ? JSON.readValue(f.toFile(), Meta.class) : null;
    } catch (IOException e) {
      return null; // a broken cache is refreshed by the PMO, never an error
    }
  }

  /**
   * FR-164 / FR-165: what blocks saving. The section's own rules, plus with metadata of the chosen project: a mapped issue type the
   * project lacks, a sub-task type that is not a sub-task, and every required field DevMap does not fill and the PMO gave no default.
   */
  public List<String> problems(JiraConfig cfg, Meta meta) {
    return problems(cfg, meta, null);
  }

  /** used: only the issue type names a push will create (null = every mapped type). */
  public List<String> problems(JiraConfig cfg, Meta meta, Set<String> used) {
    List<String> out = new ArrayList<>(cfg.problems());
    if (!cfg.enabled() || meta == null || !meta.projectKey().equals(cfg.projectKey())) {
      return out;
    }
    cfg.issueTypes().forEach((k, name) -> {
      if (name.isBlank() || used != null && !used.contains(name)) {
        return;
      }
      IssueType t = meta.types().stream().filter(x -> x.name().equals(name)).findFirst().orElse(null);
      if (t == null) {
        out.add("Project " + meta.projectKey() + " không có loại issue \"" + name + "\" (dùng cho " + k + ")");
        return;
      }
      if (k.equals("TASK_ITEM") != t.subtask()) {
        out.add("Loại \"" + name + "\" " + (t.subtask() ? "là sub-task, không dùng được cho " + k : "không phải sub-task"));
      }
      for (Field f : t.fields()) {
        if (f.required() && !f.hasDefault() && !handled(cfg, meta, f.id()) && blank(cfg.requiredDefaults().get(f.id()))) {
          out.add("Trường bắt buộc chưa có giá trị mặc định: " + f.name() + " (" + f.id() + ") của loại " + name);
        }
      }
    });
    return out.stream().distinct().toList();
  }

  private static boolean handled(JiraConfig cfg, Meta meta, String id) {
    return HANDLED.contains(id) || id.equals(cfg.estimateField()) || id.equals(epicLink(cfg, meta)) || id.equals(meta.epicNameField());
  }

  static String epicLink(JiraConfig cfg, Meta meta) {
    return !cfg.epicLinkField().isBlank() ? cfg.epicLinkField() : meta == null ? null : meta.epicLinkField();
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }

  /** FR-169: saves the non-secret section in config.yml, refused while a problem remains. */
  public JiraConfig save(String project, JiraConfig cfg) {
    Project p = projects.get(project);
    if (p.config() == null) {
      throw new IllegalStateException(p.error());
    }
    Meta meta = meta(project);
    if (cfg.enabled() && !cfg.projectKey().isBlank() && (meta == null || !meta.projectKey().equals(cfg.projectKey()))) {
      throw new IllegalArgumentException("Chưa có metadata của project " + cfg.projectKey() + ": bấm \"Làm mới metadata\" trước khi lưu");
    }
    List<String> problems = problems(cfg, meta);
    if (!problems.isEmpty()) {
      throw new IllegalArgumentException(String.join("; ", problems));
    }
    projects.update(project, p.config().withJira(cfg));
    return config(project);
  }

  /** The PMO's defaults for required fields of this issue type, in the shape the field's schema asks for. */
  static void requiredDefaults(ObjectNode fields, JiraConfig cfg, Meta meta, String typeName, boolean cloud) {
    IssueType t = meta == null ? null : meta.types().stream().filter(x -> x.name().equals(typeName)).findFirst().orElse(null);
    cfg.requiredDefaults().forEach((id, raw) -> {
      if (blank(raw)) {
        return;
      }
      Field f = t == null ? null : t.fields().stream().filter(x -> x.id().equals(id)).findFirst().orElse(null);
      if (t != null && f == null) {
        return; // the field is not on this type's create screen: sending it would be refused
      }
      fields.set(id, value(f, raw.strip(), cloud));
    });
  }

  static JsonNode value(Field f, String raw, boolean cloud) {
    ObjectMapper m = JiraClient.JSON;
    if (f == null) {
      return m.getNodeFactory().textNode(raw);
    }
    JsonNode one;
    Allowed a = f.allowed().stream().filter(x -> x.label().equals(raw) || x.id().equals(raw)).findFirst().orElse(null);
    if (!f.allowed().isEmpty()) {
      one = a != null ? m.createObjectNode().put("id", a.id()) : m.createObjectNode().put("value", raw);
    } else if (f.type().equals("number")) {
      one = m.getNodeFactory().numberNode(Double.parseDouble(raw));
    } else if (f.type().equals("user")) {
      one = m.createObjectNode().put(cloud ? "accountId" : "name", raw);
    } else {
      one = m.getNodeFactory().textNode(raw);
    }
    return f.type().equals("array") ? m.createArrayNode().add(one) : one;
  }
}
