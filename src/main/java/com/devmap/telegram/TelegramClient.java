package com.devmap.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Telegram Bot API over java.net.http, through the system proxy (§2). Methods checked against core.telegram.org/bots/api (D-101):
 * every reply is {ok, result} or {ok:false, error_code, description, parameters.retry_after}; flood control (429) waits exactly
 * retry_after and repeats. Texts go as parse_mode HTML, so callers escape with {@link #html}.
 */
@Component
public class TelegramClient {

  /** What went wrong, in words the PMO understands (FR-189). */
  public static class TelegramException extends RuntimeException {
    private final String kind;

    public TelegramException(String kind, String message) {
      super(message);
      this.kind = kind;
    }

    /** TOKEN | CHAT | NETWORK | OTHER */
    public String kind() {
      return kind;
    }
  }

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int MAX_RETRIES = 3;
  private static final int MAX_TEXT = 4000;

  private final String api;
  private final HttpClient http;

  public TelegramClient(@Value("${devmap.telegram.api:https://api.telegram.org}") String api) {
    this.api = api.replaceAll("/+$", "");
    this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).proxy(ProxySelector.getDefault()).build();
  }

  public static String html(String s) {
    return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }

  /** One call; longPoll = seconds the server may hold the request (getUpdates). */
  public JsonNode call(String token, String method, Map<String, ?> body, int longPoll) {
    com.devmap.config.Trial.refuse("Telegram");
    for (int attempt = 0; ; attempt++) {
      JsonNode reply;
      try {
        HttpRequest req = HttpRequest.newBuilder(URI.create(api + "/bot" + token + "/" + method))
            .timeout(Duration.ofSeconds(20L + longPoll)).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body), StandardCharsets.UTF_8)).build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        reply = JSON.readTree(res.body().isBlank() ? "{}" : res.body());
        if (!reply.has("ok")) {
          throw new TelegramException("NETWORK", "Telegram trả về dữ liệu lạ (HTTP " + res.statusCode() + "), kiểm tra proxy/mạng");
        }
      } catch (IOException e) {
        throw new TelegramException("NETWORK", "Không kết nối được Telegram (mạng hoặc proxy): " + e.getClass().getSimpleName());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new TelegramException("NETWORK", "Bị ngắt khi gọi Telegram");
      }
      if (reply.path("ok").asBoolean()) {
        return reply.path("result");
      }
      int code = reply.path("error_code").asInt();
      int wait = reply.path("parameters").path("retry_after").asInt(0);
      if (code == 429 && attempt < MAX_RETRIES) {
        sleep(Math.max(1, wait));
        continue;
      }
      throw failure(code, reply.path("description").asText(""));
    }
  }

  private static TelegramException failure(int code, String description) {
    String d = description.toLowerCase();
    if (code == 401 || code == 404 && d.contains("not found") && !d.contains("chat")) {
      return new TelegramException("TOKEN", "Bot token sai hoặc đã bị thu hồi (BotFather → /token)");
    }
    if (code == 403 || d.contains("chat not found") || d.contains("bot can't initiate")) {
      return new TelegramException("CHAT", "Admin chưa bấm Start với bot, đã chặn bot, hoặc chat ID sai");
    }
    return new TelegramException("OTHER", "Telegram từ chối (" + code + "): " + description);
  }

  private static void sleep(int seconds) {
    try {
      Thread.sleep(seconds * 1000L);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  // ------------------------------------------------------------------ the methods DevMap uses

  public JsonNode getMe(String token) {
    return call(token, "getMe", Map.of(), 0);
  }

  public JsonNode getUpdates(String token, long offset, int timeout) {
    return call(token, "getUpdates", Map.of("offset", offset, "timeout", timeout,
        "allowed_updates", List.of("message", "callback_query")), timeout);
  }

  /** FR-197: offset -1 returns only the newest update and forgets every earlier one; the next offset skips that one too. */
  public long dropPending(String token) {
    JsonNode u = call(token, "getUpdates", Map.of("offset", -1, "timeout", 0), 0);
    return u.isArray() && !u.isEmpty() ? u.get(u.size() - 1).path("update_id").asLong() + 1 : 0;
  }

  /** markup: an inline keyboard or ForceReply object, or null. Returns message_id. */
  public int send(String token, long chat, String htmlText, Object markup, boolean silent, Integer replyTo) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("chat_id", chat);
    body.put("text", clip(htmlText));
    body.put("parse_mode", "HTML");
    body.put("link_preview_options", Map.of("is_disabled", true));
    body.put("disable_notification", silent);
    if (markup != null) {
      body.put("reply_markup", markup);
    }
    if (replyTo != null) {
      body.put("reply_parameters", Map.of("message_id", replyTo, "allow_sending_without_reply", true));
    }
    return call(token, "sendMessage", body, 0).path("message_id").asInt();
  }

  /** markup null removes the buttons. An unchanged text is not an error worth reporting. */
  public void edit(String token, long chat, int message, String htmlText, Object markup) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("chat_id", chat);
    body.put("message_id", message);
    body.put("text", clip(htmlText));
    body.put("parse_mode", "HTML");
    body.put("link_preview_options", Map.of("is_disabled", true));
    body.put("reply_markup", markup == null ? Map.of("inline_keyboard", List.of()) : markup);
    ignoreUnchanged(() -> call(token, "editMessageText", body, 0));
  }

  public void editMarkup(String token, long chat, int message, Object markup) {
    Map<String, Object> body = Map.of("chat_id", chat, "message_id", message,
        "reply_markup", markup == null ? Map.of("inline_keyboard", List.of()) : markup);
    ignoreUnchanged(() -> call(token, "editMessageReplyMarkup", body, 0));
  }

  /** Always called for a pressed button, or the client keeps spinning (FR-215). */
  public void answer(String token, String callbackId, String text) {
    call(token, "answerCallbackQuery", text == null ? Map.of("callback_query_id", callbackId)
        : Map.of("callback_query_id", callbackId, "text", text.length() > 200 ? text.substring(0, 199) + "…" : text), 0);
  }

  /** §4: messages holding a code or a PIN. Deleting may fail after 48 hours; nothing else to do then. */
  public void delete(String token, long chat, int message) {
    try {
      call(token, "deleteMessage", Map.of("chat_id", chat, "message_id", message), 0);
    } catch (TelegramException e) {
      if (e.kind().equals("NETWORK")) {
        throw e;
      }
    }
  }

  public void setCommands(String token, Map<String, String> commands) {
    call(token, "setMyCommands", Map.of("commands", commands.entrySet().stream()
        .map(c -> Map.of("command", c.getKey(), "description", c.getValue())).toList()), 0);
  }

  private static void ignoreUnchanged(Runnable r) {
    try {
      r.run();
    } catch (TelegramException e) {
      if (!e.getMessage().contains("not modified") && !e.getMessage().contains("message to edit not found")) {
        throw e;
      }
    }
  }

  private static String clip(String s) {
    return s.length() <= MAX_TEXT ? s : s.substring(0, MAX_TEXT) + "…";
  }
}
