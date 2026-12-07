package com.devmap.agent;

import com.devmap.secret.SecretFiles;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Plugin lsp-java: Eclipse JDT.LS over stdio (LSP JSON-RPC), one server per repo folder (ticket worktree or repo), started on first
 * use. Results are locations plus one line of code; AgentTools masks them like every other tool output.
 */
@Component
public class JavaLsp {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int MAX_SERVERS = 3;
  private static final int MAX_REFS = 50;

  private final List<String> command;
  private final Path home;
  private final int startupSeconds;
  // ponytail: up to 3 servers kept until DevMap exits, least recently used one stopped; idle timeout if memory hurts
  private final LinkedHashMap<Path, Server> servers = new LinkedHashMap<>(4, 0.75f, true);

  JavaLsp(@Value("${devmap.lsp.java.command:}") List<String> command, @Value("${devmap.home:${user.home}/.devmap}") Path home,
      @Value("${devmap.lsp.java.startup-seconds:180}") int startupSeconds) {
    this.command = command.isEmpty() ? List.of(defaultCommand()) : List.copyOf(command);
    this.home = home;
    this.startupSeconds = startupSeconds;
  }

  /** jdtls on PATH (jdtls.cmd / .bat / .exe on Windows), else the bare name. */
  static String defaultCommand() {
    String found = installed();
    return found == null ? "jdtls" : found;
  }

  /** Where jdtls is on PATH, or null; `devmap doctor` reports it. */
  public static String installed() {
    String path = System.getenv("Path") == null ? System.getenv("PATH") : System.getenv("Path");
    String win = ClaudeCodeProvider.findOnPath(path, "jdtls");
    if (!win.equals("jdtls")) {
      return win;
    }
    for (String dir : (path == null ? "" : path).split(java.io.File.pathSeparator)) {
      if (!dir.isBlank() && Files.isExecutable(Path.of(dir.strip(), "jdtls"))) {
        return Path.of(dir.strip(), "jdtls").toString();
      }
    }
    return null;
  }

  String definition(Path root, String file, int line, String symbol) {
    Server s = server(root);
    JsonNode result = s.request("textDocument/definition", s.position(root.resolve(file), line, symbol));
    return locations(root, result, "Không tìm thấy khai báo của " + symbol);
  }

  String references(Path root, String file, int line, String symbol) {
    Server s = server(root);
    ObjectNode params = s.position(root.resolve(file), line, symbol);
    params.putObject("context").put("includeDeclaration", false);
    return locations(root, s.request("textDocument/references", params), "Không có nơi nào dùng " + symbol);
  }

  String diagnostics(Path root, String file) {
    Server s = server(root);
    Path f = root.resolve(file);
    JsonNode diags = s.diagnostics(f);
    StringBuilder sb = new StringBuilder();
    for (JsonNode d : diags) {
      int sev = d.path("severity").asInt(1);
      if (sev <= 2) {
        sb.append(sev == 1 ? "LỖI " : "CẢNH BÁO ").append(file).append(':').append(d.path("range").path("start").path("line").asInt() + 1)
            .append(": ").append(d.path("message").asText()).append('\n');
      }
    }
    return sb.isEmpty() ? file + ": không có lỗi biên dịch" : sb.toString();
  }

  String locations(Path root, JsonNode result, String none) {
    List<JsonNode> list = new ArrayList<>();
    if (result != null && result.isArray()) {
      result.forEach(list::add);
    } else if (result != null && result.isObject()) {
      list.add(result);
    }
    if (list.isEmpty()) {
      return none;
    }
    StringBuilder sb = new StringBuilder();
    for (JsonNode loc : list.subList(0, Math.min(MAX_REFS, list.size()))) {
      String uri = loc.has("targetUri") ? loc.path("targetUri").asText() : loc.path("uri").asText();
      JsonNode start = (loc.has("targetRange") ? loc.path("targetRange") : loc.path("range")).path("start");
      int line = start.path("line").asInt() + 1;
      Path p = toPath(uri);
      if (p == null || !p.startsWith(root.toAbsolutePath().normalize())) {
        sb.append("(ngoài repo) ").append(uri).append('\n');
        continue;
      }
      String rel = root.toAbsolutePath().normalize().relativize(p).toString().replace('\\', '/');
      sb.append(rel).append(':').append(line);
      if (!SecretFiles.isSecret(rel)) {
        sb.append(": ").append(lineText(p, line).strip());
      }
      sb.append('\n');
    }
    if (list.size() > MAX_REFS) {
      sb.append("…còn ").append(list.size() - MAX_REFS).append(" chỗ nữa\n");
    }
    return sb.toString();
  }

  private static String lineText(Path file, int line) {
    try {
      List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
      return line <= lines.size() ? lines.get(line - 1) : "";
    } catch (IOException | UncheckedIOException e) {
      return "";
    }
  }

  static Path toPath(String uri) {
    try {
      return uri.startsWith("file:") ? Path.of(URI.create(uri)).toAbsolutePath().normalize() : null;
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private Server server(Path root) {
    Path key = root.toAbsolutePath().normalize();
    Server stale = null;
    Server s;
    synchronized (servers) {
      s = servers.get(key);
      if (s != null && !s.alive()) {
        servers.remove(key);
        s = null;
      }
      if (s == null) {
        if (servers.size() >= MAX_SERVERS) {
          Path oldest = servers.keySet().iterator().next();
          stale = servers.remove(oldest);
        }
        s = start(key);
        servers.put(key, s);
      }
    }
    if (stale != null) {
      stale.close();
    }
    s.awaitReady(startupSeconds);
    return s;
  }

  private Server start(Path root) {
    Path data = home.resolve("jdtls").resolve(root.getFileName() + "-" + Integer.toHexString(root.toString().hashCode()));
    List<String> argv = new ArrayList<>(command);
    argv.addAll(List.of("-data", data.toString()));
    try {
      Files.createDirectories(data);
      Process p = new ProcessBuilder(argv).directory(root.toFile()).redirectError(data.resolve("stderr.txt").toFile()).start();
      Server s = new Server(p.getInputStream(), p.getOutputStream(), p);
      s.initialize(root);
      return s;
    } catch (IOException e) {
      throw new IllegalStateException("Không chạy được jdtls (`" + String.join(" ", command) + "`): cài Eclipse JDT.LS và đặt `jdtls` vào "
          + "PATH, hoặc cấu hình devmap.lsp.java.command. Tạm dùng search_graph/get_snippet.", e);
    }
  }

  @PreDestroy
  void close() {
    synchronized (servers) {
      servers.values().forEach(Server::close);
      servers.clear();
    }
  }

  /** One LSP connection: Content-Length framed JSON-RPC, a reader thread, answers by id, diagnostics by file. */
  static final class Server {

    private static final Pattern LENGTH = Pattern.compile("Content-Length:\\s*(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final long REQUEST_SECONDS = 60;

    private final InputStream in;
    private final OutputStream out;
    private final Process process;
    private final AtomicInteger ids = new AtomicInteger();
    private final AtomicLong seq = new AtomicLong();
    private final Map<Integer, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final Map<Path, Diagnostics> diags = new ConcurrentHashMap<>();
    private final Map<Path, Integer> versions = new ConcurrentHashMap<>();
    private final CountDownLatch ready = new CountDownLatch(1);

    private record Diagnostics(long seq, JsonNode items) {
    }

    Server(InputStream in, OutputStream out, Process process) {
      this.in = in;
      this.out = out;
      this.process = process;
      Thread reader = new Thread(this::readLoop, "jdtls-reader");
      reader.setDaemon(true);
      reader.start();
    }

    boolean alive() {
      return process == null || process.isAlive();
    }

    void initialize(Path root) {
      ObjectNode params = JSON.createObjectNode().put("processId", ProcessHandle.current().pid()).put("rootUri", root.toUri().toString());
      ObjectNode text = params.putObject("capabilities").putObject("textDocument");
      text.putObject("publishDiagnostics");
      text.putObject("definition").put("linkSupport", false);
      params.putObject("initializationOptions").putObject("extendedClientCapabilities").put("progressReportProvider", false);
      requestAsync("initialize", params).thenRun(() -> notify("initialized", JSON.createObjectNode()));
    }

    /** jdtls says "ServiceReady" once the project is imported; a server that never says it is used after the wait anyway. */
    void awaitReady(int seconds) {
      try {
        ready.await(seconds, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }

    /** Opens (or refreshes) the file with its current content and returns the position of symbol on the 1-based line. */
    ObjectNode position(Path file, int line, String symbol) {
      String content = sync(file);
      String[] lines = content.split("\n", -1);
      if (line < 1 || line > lines.length) {
        throw new IllegalArgumentException("Dòng " + line + " ngoài file (" + lines.length + " dòng)");
      }
      Matcher m = Pattern.compile("\\b" + Pattern.quote(symbol) + "\\b").matcher(lines[line - 1]);
      if (!m.find()) {
        throw new IllegalArgumentException("Dòng " + line + " không có symbol " + symbol + ": " + lines[line - 1].strip());
      }
      ObjectNode params = JSON.createObjectNode();
      params.putObject("textDocument").put("uri", file.toUri().toString());
      params.putObject("position").put("line", line - 1).put("character", m.start());
      return params;
    }

    JsonNode diagnostics(Path file) {
      long before = seq.get();
      sync(file);
      Path key = file.toAbsolutePath().normalize();
      long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(REQUEST_SECONDS);
      try {
        while (System.currentTimeMillis() < deadline) {
          Diagnostics d = diags.get(key);
          if (d != null && d.seq() > before) {
            Thread.sleep(1000); // jdtls publishes syntax errors first, then the full build result
            return diags.get(key).items();
          }
          Thread.sleep(100);
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      throw new IllegalStateException("jdtls chưa trả lỗi biên dịch cho " + file.getFileName() + " sau " + REQUEST_SECONDS + " giây");
    }

    private synchronized String sync(Path file) {
      String content;
      try {
        content = Files.readString(file).replace("\r\n", "\n");
      } catch (IOException e) {
        throw new IllegalArgumentException("Không đọc được " + file.getFileName() + ": " + e.getMessage(), e);
      }
      Path key = file.toAbsolutePath().normalize();
      String uri = file.toUri().toString();
      Integer v = versions.get(key);
      ObjectNode params = JSON.createObjectNode();
      if (v == null) {
        params.putObject("textDocument").put("uri", uri).put("languageId", "java").put("version", 1).put("text", content);
        notify("textDocument/didOpen", params);
        versions.put(key, 1);
      } else {
        params.putObject("textDocument").put("uri", uri).put("version", v + 1);
        params.putArray("contentChanges").addObject().put("text", content);
        notify("textDocument/didChange", params);
        versions.put(key, v + 1);
      }
      return content;
    }

    JsonNode request(String method, JsonNode params) {
      try {
        return requestAsync(method, params).get(REQUEST_SECONDS, TimeUnit.SECONDS);
      } catch (TimeoutException e) {
        throw new IllegalStateException("jdtls không trả lời " + method + " sau " + REQUEST_SECONDS + " giây", e);
      } catch (ExecutionException e) {
        throw new IllegalStateException("jdtls lỗi: " + e.getCause().getMessage(), e);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Bị ngắt khi chờ jdtls", e);
      }
    }

    private CompletableFuture<JsonNode> requestAsync(String method, JsonNode params) {
      int id = ids.incrementAndGet();
      CompletableFuture<JsonNode> f = new CompletableFuture<>();
      pending.put(id, f);
      send(JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id).put("method", method).set("params", params));
      return f;
    }

    void notify(String method, JsonNode params) {
      send(JSON.createObjectNode().put("jsonrpc", "2.0").put("method", method).set("params", params));
    }

    private void send(JsonNode msg) {
      byte[] body = msg.toString().getBytes(StandardCharsets.UTF_8);
      synchronized (out) {
        try {
          out.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
          out.write(body);
          out.flush();
        } catch (IOException e) {
          throw new IllegalStateException("jdtls đã dừng: " + e.getMessage(), e);
        }
      }
    }

    private void readLoop() {
      try {
        for (JsonNode msg = read(); msg != null; msg = read()) {
          handle(msg);
        }
      } catch (IOException e) {
        // the server stopped; pending requests fail below
      }
      pending.values().forEach(f -> f.completeExceptionally(new IOException("jdtls đã dừng")));
      ready.countDown();
    }

    private void handle(JsonNode msg) {
      String method = msg.path("method").asText("");
      if (msg.has("id") && method.isEmpty()) {
        CompletableFuture<JsonNode> f = pending.remove(msg.path("id").asInt());
        if (f != null && msg.has("error")) {
          f.completeExceptionally(new IOException(msg.path("error").path("message").asText()));
        } else if (f != null) {
          f.complete(msg.get("result"));
        }
      } else if (msg.has("id")) {
        // a request from the server (configuration, capability registration, progress): answer so it never waits
        ObjectNode reply = JSON.createObjectNode().put("jsonrpc", "2.0").set("id", msg.get("id"));
        if (method.equals("workspace/configuration")) {
          reply.putArray("result");
          msg.path("params").path("items").forEach(i -> ((ArrayNode) reply.get("result")).addNull());
        } else {
          reply.putNull("result");
        }
        send(reply);
      } else if (method.equals("textDocument/publishDiagnostics")) {
        Path p = toPath(msg.path("params").path("uri").asText());
        if (p != null) {
          diags.put(p, new Diagnostics(seq.incrementAndGet(), msg.path("params").path("diagnostics")));
        }
      } else if (method.equals("language/status") && msg.path("params").path("type").asText().equals("ServiceReady")) {
        ready.countDown();
      }
    }

    private JsonNode read() throws IOException {
      int length = -1;
      ByteArrayOutputStream header = new ByteArrayOutputStream();
      while (true) {
        int b = in.read();
        if (b < 0) {
          return null;
        }
        if (b == '\n') {
          String h = header.toString(StandardCharsets.US_ASCII).strip();
          header.reset();
          if (h.isEmpty() && length >= 0) {
            break;
          }
          Matcher m = LENGTH.matcher(h);
          if (m.find()) {
            length = Integer.parseInt(m.group(1));
          }
        } else {
          header.write(b);
        }
      }
      byte[] body = in.readNBytes(length);
      return body.length < length ? null : JSON.readTree(body);
    }

    void close() {
      try {
        requestAsync("shutdown", null).get(5, TimeUnit.SECONDS);
        notify("exit", null);
      } catch (RuntimeException | ExecutionException | TimeoutException e) {
        // already gone or hung: killed below
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      if (process != null) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
      }
    }
  }
}
