package com.devmap.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Telegram Bot API in memory (PROMPT_TELEGRAM §5): records every call; knobs for a bad token, one 429 and going offline. */
class FakeTelegram {

  /** id: the message_id answered to a sendMessage, else 0. */
  record Call(String method, JsonNode body, int id) {
    String text() {
      return body.path("text").asText("");
    }
  }

  static final ObjectMapper JSON = new ObjectMapper();
  final List<Call> calls = Collections.synchronizedList(new ArrayList<>());
  final List<JsonNode> updates = Collections.synchronizedList(new ArrayList<>());
  final AtomicInteger messageIds = new AtomicInteger(1000);
  boolean badToken;
  boolean rateLimitOnce;
  private final HttpServer server;

  FakeTelegram() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", this::serve);
    server.start();
  }

  String url() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  void stop() {
    server.stop(0);
  }

  List<Call> calls(String method) {
    synchronized (calls) {
      return calls.stream().filter(c -> c.method().equals(method)).toList();
    }
  }

  List<Call> sent() {
    return calls("sendMessage");
  }

  void clear() {
    calls.clear();
  }

  private void serve(HttpExchange ex) throws IOException {
    String method = ex.getRequestURI().getPath().replaceAll(".*/", "");
    JsonNode body = JSON.readTree(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
    String reply;
    int status = 200;
    if (badToken) {
      status = 401;
      reply = "{\"ok\":false,\"error_code\":401,\"description\":\"Unauthorized\"}";
    } else if (rateLimitOnce && method.equals("sendMessage")) {
      rateLimitOnce = false;
      status = 429;
      reply = "{\"ok\":false,\"error_code\":429,\"description\":\"Too Many Requests: retry after 1\",\"parameters\":{\"retry_after\":1}}";
    } else {
      int id = method.equals("sendMessage") ? messageIds.incrementAndGet() : 0;
      calls.add(new Call(method, body, id));
      reply = switch (method) {
        case "sendMessage" -> "{\"ok\":true,\"result\":{\"message_id\":" + id + "}}";
        case "getMe" -> "{\"ok\":true,\"result\":{\"id\":1,\"is_bot\":true,\"username\":\"devmap_bot\"}}";
        case "getUpdates" -> "{\"ok\":true,\"result\":" + updates(body.path("offset").asLong()) + "}";
        default -> "{\"ok\":true,\"result\":true}";
      };
    }
    byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().set("Content-Type", "application/json");
    ex.sendResponseHeaders(status, bytes.length);
    ex.getResponseBody().write(bytes);
    ex.close();
  }

  private String updates(long offset) {
    ArrayNode out = JSON.createArrayNode();
    synchronized (updates) {
      if (offset < 0) {
        if (!updates.isEmpty()) {
          out.add(updates.get(updates.size() - 1));
        }
      } else {
        updates.stream().filter(u -> u.path("update_id").asLong() >= offset).forEach(out::add);
      }
    }
    return out.toString();
  }
}
