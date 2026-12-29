package com.devmap.knowledge;

import com.devmap.config.Yaml;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Repository;

/** {@code <data>/knowledge/}: scan.json (BR-43), suggestions.json (BR-45), docs.json and docs/ (BR-44). Older DevMap ignores the folder. */
@Repository
public class KnowledgeRepository {

  /** One module read by a scan. commit: the code it was read at; read: files of it a session really opened. */
  public record ModuleScan(String commit, String at, String ticket, String summary, List<String> read) {
  }

  /** A project document: which ticket wrote the text, and when the PMO accepted it. */
  public record DocEntry(String title, String ticket, int version, String at) {
  }

  /** kind: code | doc. status: new | later | dropped | done; ticket: the one made from it. source: the ticket it was found in. */
  public record Suggestion(String id, String kind, String title, String problem, List<String> evidence, String benefit, String risk,
      String size, String status, String source, String ticket, String at) {

    Suggestion with(String newStatus, String newTicket) {
      return new Suggestion(id, kind, title, problem, evidence, benefit, risk, size, newStatus, source, newTicket, at);
    }
  }

  private static final ObjectMapper JSON = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL)
      .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false).enable(SerializationFeature.INDENT_OUTPUT);

  /** "repo:dir" → what was read. */
  Map<String, ModuleScan> scans(Path data) {
    return read(data, "scan.json", new TypeReference<TreeMap<String, ModuleScan>>() { }, new TreeMap<>());
  }

  void saveScans(Path data, Map<String, ModuleScan> all) {
    write(data, "scan.json", all);
  }

  List<Suggestion> suggestions(Path data) {
    return read(data, "suggestions.json", new TypeReference<List<Suggestion>>() { }, List.of());
  }

  void saveSuggestions(Path data, List<Suggestion> all) {
    write(data, "suggestions.json", all);
  }

  Map<String, DocEntry> docs(Path data) {
    return read(data, "docs.json", new TypeReference<TreeMap<String, DocEntry>>() { }, new TreeMap<>());
  }

  void saveDoc(Path data, String name, DocEntry entry, String text) {
    Yaml.writeText(folder(data).resolve("docs").resolve(name), text);
    Map<String, DocEntry> all = docs(data);
    all.put(name, entry);
    write(data, "docs.json", all);
  }

  String doc(Path data, String name) {
    try {
      return Files.readString(folder(data).resolve("docs").resolve(name)).replace("\r\n", "\n");
    } catch (IOException e) {
      throw new UncheckedIOException("Không đọc được tài liệu dự án " + name, e);
    }
  }

  private static Path folder(Path data) {
    return data.resolve("knowledge");
  }

  private static <T> T read(Path data, String file, TypeReference<T> type, T none) {
    Path f = folder(data).resolve(file);
    try {
      return Files.exists(f) ? JSON.readValue(Files.readAllBytes(f), type) : none;
    } catch (IOException e) {
      throw new UncheckedIOException("knowledge/" + file + " hỏng: " + e.getMessage(), e);
    }
  }

  private static void write(Path data, String file, Object value) {
    try {
      Yaml.writeText(folder(data).resolve(file), JSON.writeValueAsString(value) + "\n");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
