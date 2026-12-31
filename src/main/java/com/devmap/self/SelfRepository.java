package com.devmap.self;

import com.devmap.config.Yaml;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;

/** ~/.devmap/self: the errors of this DevMap and what the PMO chose to ignore (state.json), this machine only; and its log. */
@Repository
public class SelfRepository {

  /** One error, however often it happened (SD-08). key = type @ place in the code; version: build it was last seen on. */
  public record ErrorEntry(String key, String type, String place, String message, int count, String first, String last, String version,
      String stack) {
  }

  /**
   * trials: version → its last trial; seenFailure: the failed update whose tickets are open again already.
   * ignored: health item → build it was ignored on; an error seen again on a later build shows again. */
  public record State(List<ErrorEntry> errors, Map<String, String> ignored, Map<String, TrialService.Result> trials, String seenFailure) {
    public State {
      errors = errors == null ? List.of() : List.copyOf(errors);
      ignored = ignored == null ? new TreeMap<>() : new TreeMap<>(ignored);
      trials = trials == null ? new TreeMap<>() : new TreeMap<>(trials);
    }
  }

  private static final Logger LOG = LoggerFactory.getLogger(SelfRepository.class);
  private static final ObjectMapper JSON = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
  private static final int LOG_TAIL = 400_000;

  private final Path home;

  public SelfRepository(@Value("${devmap.home:${user.home}/.devmap}") Path home) {
    this.home = home;
  }

  public Path folder() {
    return home.resolve("self");
  }

  public synchronized State read() {
    Path f = folder().resolve("state.json");
    if (Files.exists(f)) {
      try {
        return JSON.readValue(Files.readAllBytes(f), State.class);
      } catch (IOException e) {
        LOG.warn("Không đọc được {}: {}", f, e.toString()); // only a list of errors: it starts over
      }
    }
    return new State(null, null, null, null);
  }

  public synchronized void update(java.util.function.UnaryOperator<State> change) {
    try {
      Yaml.writeText(folder().resolve("state.json"), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(change.apply(read())));
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  /** The end of devmap.log; "" when DevMap runs in a console and writes none. */
  public String log() {
    Path f = home.resolve("logs").resolve("devmap.log");
    try (var ch = Files.newByteChannel(f)) {
      long from = Math.max(0, ch.size() - LOG_TAIL);
      ch.position(from);
      return new String(java.nio.channels.Channels.newInputStream(ch).readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      return "";
    }
  }
}
