package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The LSP client against a fake server on pipes: framing, answers by id, server requests, diagnostics, ServiceReady. */
class JavaLspTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  @TempDir
  Path root;

  @Test
  void talksLspToTheServer() throws Exception {
    Path file = root.resolve("src/A.java");
    Files.createDirectories(file.getParent());
    Files.writeString(file, "class A {\n  void run() { helper(); }\n  void helper() { }\n}\n");
    String uri = file.toUri().toString();

    PipedOutputStream toClient = new PipedOutputStream();
    PipedInputStream clientIn = new PipedInputStream(toClient, 1 << 16);
    PipedInputStream serverIn = new PipedInputStream(1 << 16);
    PipedOutputStream clientOut = new PipedOutputStream(serverIn);
    Thread fake = new Thread(() -> serve(serverIn, toClient, uri));
    fake.setDaemon(true);
    fake.start();

    JavaLsp.Server s = new JavaLsp.Server(clientIn, clientOut, null);
    s.initialize(root);
    s.awaitReady(5);

    JsonNode loc = s.request("textDocument/definition", s.position(file, 2, "helper"));
    assertThat(loc.get(0).path("range").path("start").path("line").asInt()).isEqualTo(2);
    assertThat(s.diagnostics(file).get(0).path("message").asText()).isEqualTo("boom");
    assertThatThrownBy(() -> s.position(file, 2, "missing")).hasMessageContaining("không có symbol missing");
  }

  @Test
  void locationsShowRepoPathAndLine() throws Exception {
    Path file = root.resolve("A.java");
    Files.writeString(file, "class A {\n  int x;\n}\n");
    JavaLsp lsp = new JavaLsp(List.of(), root, 1);
    JsonNode result = JSON.readTree("[{\"uri\":\"" + file.toUri() + "\",\"range\":{\"start\":{\"line\":1}}},"
        + "{\"uri\":\"jdt://contents/rt.jar/java.lang/String.class\",\"range\":{\"start\":{\"line\":0}}}]");
    assertThat(lsp.locations(root, result, "none"))
        .isEqualTo("A.java:2: int x;\n(ngoài repo) jdt://contents/rt.jar/java.lang/String.class\n");
    assertThat(lsp.locations(root, JSON.readTree("[]"), "none")).isEqualTo("none");
  }

  /** Answers initialize (and asks workspace/configuration first), says ServiceReady, answers definition, publishes diagnostics. */
  private static void serve(InputStream in, OutputStream out, String uri) {
    try {
      for (JsonNode msg = read(in); msg != null; msg = read(in)) {
        String method = msg.path("method").asText("");
        switch (method) {
          case "initialize" -> {
            write(out, JSON.createObjectNode().put("jsonrpc", "2.0").put("id", 900).put("method", "workspace/configuration")
                .set("params", JSON.readTree("{\"items\":[{},{}]}")));
            write(out, reply(msg).set("result", JSON.createObjectNode().putObject("capabilities")));
          }
          case "initialized" -> write(out, JSON.readTree("{\"jsonrpc\":\"2.0\",\"method\":\"language/status\","
              + "\"params\":{\"type\":\"ServiceReady\"}}"));
          case "textDocument/definition" -> write(out, reply(msg).set("result",
              JSON.readTree("[{\"uri\":\"" + uri + "\",\"range\":{\"start\":{\"line\":2,\"character\":7}}}]")));
          case "textDocument/didOpen", "textDocument/didChange" -> write(out, JSON.readTree("{\"jsonrpc\":\"2.0\",\"method\":"
              + "\"textDocument/publishDiagnostics\",\"params\":{\"uri\":\"" + uri + "\",\"diagnostics\":[{\"severity\":1,"
              + "\"message\":\"boom\",\"range\":{\"start\":{\"line\":0}}}]}}"));
          default -> {
            if (msg.has("id") && method.isEmpty() && msg.path("result").size() != 2) {
              throw new AssertionError("workspace/configuration must get one entry per item: " + msg);
            }
          }
        }
      }
    } catch (IOException e) {
      // client closed
    }
  }

  private static ObjectNode reply(JsonNode msg) {
    return JSON.createObjectNode().put("jsonrpc", "2.0").set("id", msg.get("id"));
  }

  private static void write(OutputStream out, JsonNode msg) throws IOException {
    byte[] body = msg.toString().getBytes(StandardCharsets.UTF_8);
    out.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    out.write(body);
    out.flush();
  }

  private static JsonNode read(InputStream in) throws IOException {
    ByteArrayOutputStream header = new ByteArrayOutputStream();
    int length = -1;
    while (true) {
      int b = in.read();
      if (b < 0) {
        return null;
      }
      if (b == '\n') {
        String h = header.toString(StandardCharsets.US_ASCII).strip();
        header.reset();
        if (h.isEmpty()) {
          break;
        }
        length = Integer.parseInt(h.substring(h.indexOf(':') + 1).strip());
      } else {
        header.write(b);
      }
    }
    return JSON.readTree(in.readNBytes(length));
  }
}
