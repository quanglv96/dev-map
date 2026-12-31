package com.devmap.agent;

import com.devmap.config.Yaml;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.springframework.stereotype.Repository;

/** chat.json of a ticket (kept: the PMO reads it back) and the session scratch folders outside the data folder (purged, FR-45). */
@Repository
public class ChatRepository {

  private static final ObjectMapper JSON = new ObjectMapper()
      .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false).enable(SerializationFeature.INDENT_OUTPUT);

  private record Slim(FileTime modified, List<ChatMessage> messages) {
  }

  private final Map<Path, Slim> slim = new ConcurrentHashMap<>();

  public List<ChatMessage> read(Path ticketFolder) {
    Path f = ticketFolder.resolve("chat.json");
    try {
      return Files.exists(f) ? JSON.readValue(Files.readAllBytes(f), new TypeReference<List<ChatMessage>>() { }) : List.of();
    } catch (IOException e) {
      throw new UncheckedIOException("chat.json hỏng: " + e.getMessage(), e);
    }
  }

  /** D-112: chat.json without texts and steps (enough for token sums and the last state), read again only when the file changes. */
  public List<ChatMessage> readUsage(Path ticketFolder) {
    Path f = ticketFolder.resolve("chat.json");
    if (!Files.exists(f)) {
      return List.of();
    }
    try {
      FileTime modified = Files.getLastModifiedTime(f);
      Slim known = slim.get(f);
      if (known == null || !known.modified().equals(modified)) {
        known = new Slim(modified, read(ticketFolder).stream().map(m -> new ChatMessage(m.id(), m.at(), m.from(), m.mode(), "", null,
            null, m.usage(), m.state(), null)).toList());
        slim.put(f, known);
      }
      return known.messages();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public void write(Path ticketFolder, List<ChatMessage> messages) {
    try {
      Yaml.writeText(ticketFolder.resolve("chat.json"), JSON.writeValueAsString(messages) + "\n");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Appends to a session's input log (text is already masked by the caller). */
  public void log(Path log, String text) {
    try {
      Files.createDirectories(log.getParent());
      Files.writeString(log, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * Best effort, never throws: on Windows the agent's child processes may hold a file for a moment after it exits, so this retries
   * briefly and gives up with false. A scratch folder left behind must not cost the session its answer.
   */
  public boolean deleteTree(Path dir) {
    for (int attempt = 0; attempt < 5; attempt++) {
      if (!Files.exists(dir)) {
        return true;
      }
      try (Stream<Path> files = Files.walk(dir)) {
        for (Path f : files.sorted(Comparator.reverseOrder()).toList()) {
          Files.deleteIfExists(f);
        }
        return true;
      } catch (IOException | UncheckedIOException e) {
        try {
          Thread.sleep(300L * (attempt + 1));
        } catch (InterruptedException ie) {
          Thread.currentThread().interrupt();
          return false;
        }
      }
    }
    return false;
  }
}
