package com.devmap.jira;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * PROMPT_JIRA §2, §4: the only way DevMap talks to Jira, straight from the PMO's machine over REST (Cloud: v3, email + API token as
 * Basic; Server/Data Center: v2, Personal Access Token as Bearer). The allowed operations are the public methods of this class and
 * nothing else: read the account, projects and create metadata, JQL search, create (one or in bulk), link, edit summary/description/
 * mapped fields, comment, remote link. There is deliberately no method to transition or delete an issue (AC-95).
 * Endpoints checked against Atlassian's published OpenAPI specs (Cloud swagger-v3, Jira Software DC 11.3), see DECISIONS D-JIRA.
 * Every request: 15 s timeout, the system proxy, HTTP 429 waits for Retry-After (at most 3 times).
 */
public class JiraClient {

  /** offline: the request never reached Jira (no network, DNS, timeout): the caller queues the work and retries later. */
  public static class JiraException extends RuntimeException {
    private final int status;
    private final boolean offline;

    JiraException(int status, boolean offline, String message) {
      super(message);
      this.status = status;
      this.offline = offline;
    }

    public int status() {
      return status;
    }

    public boolean offline() {
      return offline;
    }
  }

  static final ObjectMapper JSON = new ObjectMapper();
  private static final Duration TIMEOUT = Duration.ofSeconds(15);
  private static final int MAX_WAIT_SECONDS = 120;

  private final String base;
  private final boolean cloud;
  private final String auth;
  private final HttpClient http;

  /** cloud: user = email, Basic auth; server: Bearer PAT (user unused). */
  public JiraClient(String url, boolean cloud, String user, String token) {
    com.devmap.config.Trial.refuse("Jira");
    this.base = url.replaceFirst("/+$", "") + (cloud ? "/rest/api/3" : "/rest/api/2");
    this.cloud = cloud;
    this.auth = cloud ? "Basic " + Base64.getEncoder().encodeToString((user + ":" + token).getBytes(StandardCharsets.UTF_8))
        : "Bearer " + token;
    this.http = HttpClient.newBuilder().connectTimeout(TIMEOUT).proxy(ProxySelector.getDefault())
        .followRedirects(HttpClient.Redirect.NORMAL).build();
  }

  public boolean cloud() {
    return cloud;
  }

  // ------------------------------------------------------------------ reads

  public JsonNode myself() {
    return send("GET", "/myself", null);
  }

  /** deploymentType: "Cloud" on Cloud; "Server" or "DataCenter" otherwise. */
  public JsonNode serverInfo() {
    return send("GET", "/serverInfo", null);
  }

  /** Projects the account may create issues in (Cloud: action=create); Server lists the projects the account can see. */
  public List<JsonNode> projects() {
    List<JsonNode> out = new ArrayList<>();
    if (!cloud) {
      send("GET", "/project", null).forEach(out::add);
      return out;
    }
    for (int start = 0; start < 5000; ) {
      JsonNode page = send("GET", "/project/search?action=create&maxResults=50&startAt=" + start, null);
      page.path("values").forEach(out::add);
      if (page.path("isLast").asBoolean(true) || page.path("values").isEmpty()) {
        break;
      }
      start += page.path("values").size();
    }
    return out;
  }

  /** Issue types that can be created in the project (createmeta per project; Cloud "issueTypes", Server/DC "values"). */
  public List<JsonNode> issueTypes(String projectKey) {
    return paged("/issue/createmeta/" + enc(projectKey) + "/issuetypes", cloud ? "issueTypes" : "values");
  }

  /** Create-screen fields of one issue type: fieldId, name, required, hasDefaultValue, schema, allowedValues. */
  public List<JsonNode> createFields(String projectKey, String issueTypeId) {
    return paged("/issue/createmeta/" + enc(projectKey) + "/issuetypes/" + enc(issueTypeId), cloud ? "fields" : "values");
  }

  /** Every field of the site (Server/DC: finds the Epic Link and Epic Name custom fields). */
  public JsonNode allFields() {
    return send("GET", "/field", null);
  }

  public JsonNode components(String projectKey) {
    return send("GET", "/project/" + enc(projectKey) + "/components", null);
  }

  /** JQL search, first 100 matches (DevMap only looks up its own labels). Cloud uses the enhanced /search/jql. */
  public List<JsonNode> search(String jql, String fields) {
    String q = "?jql=" + enc(jql) + "&fields=" + enc(fields) + "&maxResults=100";
    List<JsonNode> out = new ArrayList<>();
    send("GET", (cloud ? "/search/jql" : "/search") + q, null).path("issues").forEach(out::add);
    return out;
  }

  public JsonNode issue(String key, String fields) {
    return send("GET", "/issue/" + enc(key) + "?fields=" + enc(fields), null);
  }

  // ------------------------------------------------------------------ writes (each one behind a PMO approval)

  /** Returns {id, key, self}. */
  public JsonNode create(ObjectNode fields) {
    ObjectNode body = JSON.createObjectNode();
    body.set("fields", fields);
    return send("POST", "/issue", body);
  }

  /** Up to 50 issues in one request: {issues: [{key}...] in order of the successful ones, errors: [{failedElementNumber, ...}]}. */
  public JsonNode createBulk(List<ObjectNode> fields) {
    if (fields.size() > 50) {
      throw new IllegalArgumentException("Jira tạo hàng loạt tối đa 50 issue một lần");
    }
    ObjectNode body = JSON.createObjectNode();
    ArrayNode updates = body.putArray("issueUpdates");
    fields.forEach(f -> updates.addObject().set("fields", f));
    return send("POST", "/issue/bulk", body);
  }

  /** "blocker blocks blocked": the outward issue is the one the link starts from ("blocks"), the inward one "is blocked by". */
  public void linkBlocks(String blocker, String blocked) {
    ObjectNode body = JSON.createObjectNode();
    body.putObject("type").put("name", "Blocks");
    body.putObject("outwardIssue").put("key", blocker);
    body.putObject("inwardIssue").put("key", blocked);
    send("POST", "/issueLink", body);
  }

  /** fields: summary, description, mapped fields; addLabels: labels added (never removed). */
  public void edit(String key, ObjectNode fields, List<String> addLabels) {
    ObjectNode body = JSON.createObjectNode();
    body.set("fields", fields);
    if (!addLabels.isEmpty()) {
      ArrayNode ops = body.putObject("update").putArray("labels");
      addLabels.forEach(l -> ops.addObject().put("add", l));
    }
    send("PUT", "/issue/" + enc(key), body);
  }

  /** body: ADF document (Cloud) or wiki text (Server). */
  public void comment(String key, JsonNode body) {
    ObjectNode b = JSON.createObjectNode();
    b.set("body", body);
    send("POST", "/issue/" + enc(key) + "/comment", b);
  }

  /** Creates or updates (same globalId) a link from the issue to a web page, e.g. the pushed branch (FR-184). */
  public void remoteLink(String key, String globalId, String url, String title) {
    ObjectNode body = JSON.createObjectNode();
    body.put("globalId", globalId);
    body.putObject("object").put("url", url).put("title", title);
    send("POST", "/issue/" + enc(key) + "/remotelink", body);
  }

  // ------------------------------------------------------------------ transport

  private List<JsonNode> paged(String path, String field) {
    List<JsonNode> out = new ArrayList<>();
    for (int start = 0; start < 2000; ) {
      JsonNode page = send("GET", path + "?maxResults=50&startAt=" + start, null);
      JsonNode values = page.path(field).isArray() ? page.path(field) : page.path("values");
      values.forEach(out::add);
      int total = page.path("total").asInt(-1);
      if (values.isEmpty() || page.path("isLast").asBoolean(false) || total >= 0 && start + values.size() >= total
          || total < 0 && !page.has("isLast")) {
        break;
      }
      start += values.size();
    }
    return out;
  }

  JsonNode send(String method, String path, JsonNode body) {
    HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(base + path)).timeout(TIMEOUT)
        .header("Authorization", auth).header("Accept", "application/json")
        .header("X-Atlassian-Token", "no-check");
    if (body != null) {
      rb.header("Content-Type", "application/json");
    }
    rb.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
        : HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
    HttpRequest request = rb.build();
    for (int attempt = 1; ; attempt++) {
      HttpResponse<String> r;
      try {
        r = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      } catch (IOException e) {
        throw new JiraException(0, true, "Không kết nối được Jira (" + e.getClass().getSimpleName()
            + (e.getMessage() == null ? "" : ": " + e.getMessage()) + ")");
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new JiraException(0, true, "Bị ngắt khi gọi Jira");
      }
      if (r.statusCode() == 429 && attempt <= 3) {
        sleep(retryAfter(r));
        continue;
      }
      if (r.statusCode() >= 200 && r.statusCode() < 300) {
        try {
          return r.body() == null || r.body().isBlank() ? JSON.createObjectNode() : JSON.readTree(r.body());
        } catch (IOException e) {
          throw new JiraException(r.statusCode(), false, "Jira trả về dữ liệu không phải JSON (sai URL Jira?)");
        }
      }
      throw new JiraException(r.statusCode(), false, explain(r.statusCode(), r.body()));
    }
  }

  static int retryAfter(HttpResponse<?> r) {
    try {
      return Math.max(1, Math.min(MAX_WAIT_SECONDS, Integer.parseInt(r.headers().firstValue("Retry-After").orElse("5").strip())));
    } catch (NumberFormatException e) {
      return 5;
    }
  }

  private static void sleep(int seconds) {
    try {
      Thread.sleep(seconds * 1000L);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new JiraException(429, false, "Bị ngắt khi chờ Jira hết giới hạn tần suất");
    }
  }

  /** A message the PMO understands, with Jira's own field errors when there are some. */
  static String explain(int status, String body) {
    StringBuilder detail = new StringBuilder();
    try {
      JsonNode n = JSON.readTree(body == null ? "" : body);
      if (n != null) {
        n.path("errorMessages").forEach(m -> detail.append(detail.length() > 0 ? "; " : "").append(m.asText()));
        n.path("errors").fields().forEachRemaining(e -> detail.append(detail.length() > 0 ? "; " : "")
            .append(e.getKey()).append(": ").append(e.getValue().asText()));
      }
    } catch (IOException ignored) {
      // not JSON (an HTML error page): the status alone explains it
    }
    String what = switch (status) {
      case 401 -> "Jira từ chối xác thực: email/token sai hoặc token đã hết hạn";
      case 403 -> "Tài khoản không có quyền thực hiện thao tác này trên Jira";
      case 404 -> "Không tìm thấy trên Jira (sai URL, project key, loại issue hoặc issue đã bị xoá)";
      case 400 -> "Jira không nhận dữ liệu (trường bắt buộc, component hoặc loại issue không hợp lệ)";
      case 429 -> "Jira đang giới hạn tần suất gọi, thử lại sau";
      default -> "Jira trả lỗi HTTP " + status;
    };
    return detail.length() == 0 ? what : what + ": " + detail;
  }

  private static String enc(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
  }
}
