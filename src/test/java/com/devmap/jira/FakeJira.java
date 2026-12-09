package com.devmap.jira;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A Jira site in memory for the tests (PROMPT_JIRA §5): Cloud (REST v3, Basic) or Server/DC (REST v2, Bearer). Records every request
 * so a test can prove what was (and was not) sent. Knobs: a required custom field, failing bulk elements, one HTTP 429, going offline.
 */
class FakeJira {

  record Req(String method, String path, String body) {
    boolean write() {
      return !method.equals("GET");
    }
  }

  static final ObjectMapper JSON = new ObjectMapper();
  final boolean cloud;
  final String user;
  final String token;
  final List<Req> requests = Collections.synchronizedList(new ArrayList<>());
  final Map<String, ObjectNode> issues = new LinkedHashMap<>();
  final List<String[]> links = new ArrayList<>();
  final Map<String, List<String>> comments = new LinkedHashMap<>();
  final AtomicInteger seq = new AtomicInteger(100);
  /** Field id that the Story type requires (null = none). */
  String requiredField;
  /** Bulk elements (0-based, per request) that fail. */
  List<Integer> failBulk = new ArrayList<>();
  boolean rateLimitOnce;
  private HttpServer server;
  private int port;

  FakeJira(boolean cloud, String user, String token) throws IOException {
    this.cloud = cloud;
    this.user = user;
    this.token = token;
    start(0);
  }

  String url() {
    return "http://127.0.0.1:" + port;
  }

  void offline() {
    server.stop(0);
  }

  void online() throws IOException {
    start(port);
  }

  void stop() {
    server.stop(0);
  }

  List<Req> writes() {
    synchronized (requests) {
      return requests.stream().filter(Req::write).toList();
    }
  }

  long count(String method, String pathPart) {
    synchronized (requests) {
      return requests.stream().filter(r -> r.method.equals(method) && r.path.contains(pathPart)).count();
    }
  }

  private void start(int p) throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", p), 0);
    server.createContext("/", this::handle);
    server.start();
    port = server.getAddress().getPort();
  }

  private String api() {
    return cloud ? "/rest/api/3" : "/rest/api/2";
  }

  private synchronized void handle(HttpExchange ex) throws IOException {
    String method = ex.getRequestMethod();
    String path = ex.getRequestURI().getRawPath();
    String query = ex.getRequestURI().getRawQuery();
    String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    requests.add(new Req(method, path + (query == null ? "" : "?" + query), body));
    if (rateLimitOnce) {
      rateLimitOnce = false;
      ex.getResponseHeaders().add("Retry-After", "1");
      send(ex, 429, "{\"errorMessages\":[\"Rate limit exceeded\"]}");
      return;
    }
    if (path.endsWith("/serverInfo")) {
      send(ex, 200, "{\"deploymentType\":\"" + (cloud ? "Cloud" : "Server") + "\",\"version\":\"" + (cloud ? "1001.0.0" : "9.12.0")
          + "\"}");
      return;
    }
    String expected = cloud ? "Basic " + Base64.getEncoder().encodeToString((user + ":" + token).getBytes(StandardCharsets.UTF_8))
        : "Bearer " + token;
    if (!expected.equals(ex.getRequestHeaders().getFirst("Authorization"))) {
      send(ex, 401, "{\"errorMessages\":[\"Unauthorized\"]}");
      return;
    }
    if (!path.startsWith(api())) {
      send(ex, 404, "{}");
      return;
    }
    String p = path.substring(api().length());
    JsonNode in = body.isBlank() ? null : JSON.readTree(body);
    switch (method + " " + p.replaceAll("/[A-Z]+-\\d+", "/{key}").replaceFirst("^/issue/createmeta/[A-Z]+/", "/issue/createmeta/LB/")
        .replaceFirst("^/project/[A-Z]+/components", "/project/LB/components")) {
      case "GET /myself" -> send(ex, 200, "{\"accountId\":\"acc-1\",\"name\":\"pmo\",\"displayName\":\"PMO Test\"}");
      case "GET /project/search", "GET /project" -> {
        String list = "[{\"key\":\"LB\",\"name\":\"Lendbiz\"},{\"key\":\"OPS\",\"name\":\"Ops\"}]";
        send(ex, 200, cloud ? "{\"values\":" + list + ",\"isLast\":true}" : list);
      }
      case "GET /project/LB/components" -> send(ex, 200, "[{\"name\":\"Order\"},{\"name\":\"Payment\"}]");
      case "GET /field" -> send(ex, 200,
          "[{\"id\":\"customfield_10008\",\"schema\":{\"custom\":\"com.pyxis.greenhopper.jira:gh-epic-link\"}},"
          + "{\"id\":\"customfield_10009\",\"schema\":{\"custom\":\"com.pyxis.greenhopper.jira:gh-epic-label\"}}]");
      case "GET /issue/createmeta/LB/issuetypes" -> {
        String types = "[{\"id\":\"1\",\"name\":\"Story\",\"subtask\":false},{\"id\":\"2\",\"name\":\"Task\",\"subtask\":false},"
            + "{\"id\":\"3\",\"name\":\"Bug\",\"subtask\":false},{\"id\":\"4\",\"name\":\"Sub-task\",\"subtask\":true},"
            + "{\"id\":\"5\",\"name\":\"Epic\",\"subtask\":false}]";
        send(ex, 200, "{\"" + (cloud ? "issueTypes" : "values") + "\":" + types + ",\"total\":5,\"startAt\":0,\"maxResults\":50}");
      }
      case "GET /issue/createmeta/LB/issuetypes/1", "GET /issue/createmeta/LB/issuetypes/2", "GET /issue/createmeta/LB/issuetypes/3",
          "GET /issue/createmeta/LB/issuetypes/4", "GET /issue/createmeta/LB/issuetypes/5" -> {
        String f = "{\"fieldId\":\"summary\",\"name\":\"Summary\",\"required\":true,\"schema\":{\"type\":\"string\"}},"
            + "{\"fieldId\":\"labels\",\"name\":\"Labels\",\"required\":false,\"schema\":{\"type\":\"array\"}}";
        if (requiredField != null && p.endsWith("/1")) {
          f += ",{\"fieldId\":\"" + requiredField + "\",\"name\":\"Team\",\"required\":true,\"hasDefaultValue\":false,"
              + "\"schema\":{\"type\":\"option\"},\"allowedValues\":[{\"id\":\"901\",\"value\":\"Team A\"}]}";
        }
        send(ex, 200, "{\"" + (cloud ? "fields" : "values") + "\":[" + f + "],\"total\":"
            + (requiredField != null && p.endsWith("/1") ? 3 : 2)
            + ",\"startAt\":0,\"maxResults\":50}");
      }
      case "GET /search/jql", "GET /search" -> {
        if (cloud != p.equals("/search/jql")) {
          send(ex, 410, "{\"errorMessages\":[\"wrong search endpoint\"]}");
          return;
        }
        String jql = URLDecoder.decode(query.replaceFirst("^.*jql=([^&]*).*$", "$1"), StandardCharsets.UTF_8);
        List<String> wanted = new ArrayList<>();
        Matcher m = Pattern.compile("\"([^\"]+)\"").matcher(jql.substring(jql.indexOf("labels")));
        while (m.find()) {
          wanted.add(m.group(1));
        }
        ArrayNode out = JSON.createArrayNode();
        issues.forEach((k, f) -> {
          boolean hit = false;
          for (JsonNode l : f.path("labels")) {
            hit |= wanted.contains(l.asText());
          }
          if (hit) {
            ObjectNode i = out.addObject().put("key", k);
            i.putObject("fields").set("labels", f.path("labels"));
          }
        });
        send(ex, 200, "{\"issues\":" + out + "}");
      }
      case "POST /issue" -> {
        String err = invalid(in.path("fields"));
        if (err != null) {
          send(ex, 400, "{\"errors\":{\"" + requiredField + "\":\"" + err + "\"}}");
          return;
        }
        String key = create((ObjectNode) in.path("fields"));
        send(ex, 201, "{\"id\":\"1\",\"key\":\"" + key + "\"}");
      }
      case "POST /issue/bulk" -> {
        ArrayNode ok = JSON.createArrayNode();
        ArrayNode errs = JSON.createArrayNode();
        int k = 0;
        for (JsonNode u : in.path("issueUpdates")) {
          if (failBulk.contains(k)) {
            errs.addObject().put("status", 400).put("failedElementNumber", k).putObject("elementErrors").putObject("errors")
                .put("components", "Component không tồn tại");
          } else {
            ok.addObject().put("key", create((ObjectNode) u.path("fields")));
          }
          k++;
        }
        send(ex, 201, "{\"issues\":" + ok + ",\"errors\":" + errs + "}");
      }
      case "POST /issueLink" -> {
        links.add(new String[] {in.path("outwardIssue").path("key").asText(), in.path("inwardIssue").path("key").asText(),
            in.path("type").path("name").asText()});
        send(ex, 201, "");
      }
      case "GET /issue/{key}" -> {
        ObjectNode f = issues.get(key(p));
        send(ex, f == null ? 404 : 200, f == null ? "{}" : "{\"key\":\"" + key(p) + "\",\"fields\":" + f + "}");
      }
      case "PUT /issue/{key}" -> {
        ObjectNode f = issues.get(key(p));
        in.path("fields").fields().forEachRemaining(e -> f.set(e.getKey(), e.getValue()));
        in.path("update").path("labels").forEach(op -> ((ArrayNode) f.withArray("labels")).add(op.path("add").asText()));
        send(ex, 204, "");
      }
      case "POST /issue/{key}/comment" -> {
        comments.computeIfAbsent(key(p), x -> new ArrayList<>()).add(FakeJira.text(in.path("body")));
        send(ex, 201, "{}");
      }
      case "POST /issue/{key}/remotelink" -> send(ex, 201, "{\"id\":1}");
      default -> send(ex, 404, "{\"errorMessages\":[\"no route " + method + " " + p + "\"]}");
    }
  }

  private String invalid(JsonNode fields) {
    if (requiredField != null && fields.path("issuetype").path("name").asText().equals("Story") && !fields.has(requiredField)) {
      return "Team is required.";
    }
    return null;
  }

  private String create(ObjectNode fields) {
    String key = fields.path("project").path("key").asText("LB") + "-" + seq.incrementAndGet();
    issues.put(key, fields.deepCopy());
    return key;
  }

  private static String key(String p) {
    Matcher m = Pattern.compile("[A-Z]+-\\d+").matcher(p);
    return m.find() ? m.group() : "";
  }

  static String text(JsonNode n) {
    return JiraFormat.plain(n);
  }

  private static void send(HttpExchange ex, int status, String body) throws IOException {
    byte[] b = body.getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().add("Content-Type", "application/json");
    ex.sendResponseHeaders(status, status == 204 || b.length == 0 ? -1 : b.length);
    if (b.length > 0 && status != 204) {
      ex.getResponseBody().write(b);
    }
    ex.close();
  }
}
