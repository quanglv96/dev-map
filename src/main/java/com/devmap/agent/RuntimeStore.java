package com.devmap.agent;

import com.devmap.agent.AgentSession.Mode;
import com.devmap.agent.AgentSession.Role;
import com.devmap.config.Yaml;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * BR-06: what this machine has under way for a project and must survive a restart: the queue run, scheduled runs with their time, retry
 * counts, tickets being closed. ~/.devmap/runtime/&lt;project&gt;.json, never in the data folder: another machine must not run it too.
 */
final class RuntimeStore {

  static final String RETRY = "retry";
  static final String QUOTA = "quota";

  /** A session that starts again by itself at epoch second at. sync: its event does, this only wakes the lane. */
  record Wait(String token, String ticket, Role role, String kind, long at, Mode mode, String question, boolean fullScan, boolean sync) {

    String key(String project) {
      return project + "/" + ticket + "/" + role.name();
    }
  }

  /** on: a run is going; auto: DevMap started it itself; current: ticket it works on ("" = none yet). */
  record QueueRun(boolean on, boolean auto, String current, List<String> skipped) {
  }

  /**
   * A change of status by the PMO that has begun (close, pause, manual move): what finishes it after a crash (BR-11). reason: null for
   * a pause; keepQuestions: only for a manual move to an open status.
   */
  record Closing(String ticket, String to, String reason, Boolean keepQuestions) {
  }

  record State(QueueRun queue, List<Wait> waits, Map<String, Integer> retries, List<Closing> closing) {

    static final State EMPTY = new State(new QueueRun(false, false, "", List.of()), List.of(), Map.of(), List.of());

    State {
      queue = queue == null ? new QueueRun(false, false, "", List.of()) : queue;
      waits = waits == null ? List.of() : List.copyOf(waits);
      retries = retries == null ? Map.of() : Map.copyOf(retries);
      closing = closing == null ? List.of() : List.copyOf(closing);
    }
  }

  private static final ObjectMapper JSON = new ObjectMapper()
      .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
      .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
      .enable(SerializationFeature.INDENT_OUTPUT);

  private final Path dir;

  RuntimeStore(Path home) {
    this.dir = home.resolve("runtime");
  }

  State read(String project) {
    Path f = dir.resolve(project + ".json");
    try {
      return Files.exists(f) ? JSON.readValue(Files.readAllBytes(f), State.class) : State.EMPTY;
    } catch (IOException e) {
      return State.EMPTY; // a broken file only loses schedules: the tickets then show as standing still (INV-6)
    }
  }

  void write(String project, State state) {
    try {
      if (state.equals(State.EMPTY)) {
        Files.deleteIfExists(dir.resolve(project + ".json"));
      } else {
        Yaml.writeText(dir.resolve(project + ".json"), JSON.writeValueAsString(state) + "\n");
      }
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }
}
