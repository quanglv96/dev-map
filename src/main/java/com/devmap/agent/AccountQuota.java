package com.devmap.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Header quota widget: the account's 5-hour and 7-day usage, read live from the endpoint Claude Code itself uses, with the
 * login Claude Code keeps in ~/.claude/.credentials.json. The token stays in this process, the page only gets the numbers.
 */
@Service
public class AccountQuota {

  /** pct 0-100, resetsAt ISO time (may be null). */
  public record Window(Integer pct, String resetsAt) {
  }

  /** error: null when the numbers are fresh; otherwise the last good numbers (if any) stay with the reason. */
  public record View(Window fiveHour, Window sevenDay, String fetchedAt, String error) {
  }

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final URI USAGE = URI.create("https://api.anthropic.com/api/oauth/usage");
  private static final Duration TIMEOUT = Duration.ofSeconds(15);

  private final Path credentials;
  private final Duration cacheFor;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
  private View last;
  private Instant lastAt = Instant.EPOCH;
  private boolean triedRefresh;

  public AccountQuota(@Value("${devmap.quota.refresh-seconds:120}") int refreshSeconds) {
    String dir = System.getenv("CLAUDE_CONFIG_DIR");
    Path config = dir == null || dir.isBlank() ? Path.of(System.getProperty("user.home"), ".claude") : Path.of(dir);
    this.credentials = config.resolve(".credentials.json");
    this.cacheFor = Duration.ofSeconds(refreshSeconds);
  }

  /** force: the PMO pressed refresh; otherwise every open tab shares one call per refresh period. */
  public synchronized View get(boolean force) {
    if (!force && last != null && Instant.now().isBefore(lastAt.plus(cacheFor))) {
      return last;
    }
    lastAt = Instant.now();
    try {
      last = parse(JSON.readTree(fetch()), Instant.now().toString());
      triedRefresh = false;
    } catch (Exception e) {
      String why = e instanceof InterruptedException ? "interrupted" : e.getMessage();
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      last = new View(last == null ? null : last.fiveHour(), last == null ? null : last.sevenDay(),
          last == null ? null : last.fetchedAt(), why);
    }
    return last;
  }

  private String fetch() throws IOException, InterruptedException {
    if (!Files.isRegularFile(credentials)) {
      throw new IOException("no Claude Code login (" + credentials + "): run `claude auth login`");
    }
    String token = JSON.readTree(credentials.toFile()).path("claudeAiOauth").path("accessToken").asText("");
    if (token.isBlank()) {
      throw new IOException("Claude Code is logged in with an API key, the quota exists only for subscription plans");
    }
    HttpRequest req = HttpRequest.newBuilder(USAGE).timeout(TIMEOUT)
        .header("Authorization", "Bearer " + token).header("anthropic-beta", "oauth-2025-04-20").GET().build();
    HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
    if (res.statusCode() == 401 && !triedRefresh) {
      // expired login: any Claude Code start refreshes it; the next poll retries once it has
      triedRefresh = true;
      new ProcessBuilder(ClaudeCodeProvider.defaultCommand(), "update").redirectErrorStream(true)
          .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
      throw new IOException("login expired, refreshing via Claude Code…");
    }
    if (res.statusCode() != 200) {
      throw new IOException("HTTP " + res.statusCode() + (res.statusCode() == 401 ? ": run `claude auth login`" : ""));
    }
    return res.body();
  }

  static View parse(JsonNode body, String fetchedAt) {
    return new View(window(body.path("five_hour")), window(body.path("seven_day")), fetchedAt, null);
  }

  private static Window window(JsonNode w) {
    if (!w.isObject()) {
      return null;
    }
    JsonNode u = w.path("utilization");
    String reset = w.path("resets_at").asText(null);
    return new Window(u.isNumber() ? (int) Math.round(u.asDouble()) : null, reset);
  }
}
