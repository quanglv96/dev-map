package com.devmap.agent;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import org.springframework.stereotype.Repository;

/**
 * FR-131 / FR-132: one line per LLM call in {@code <data>/logs/tokens.jsonl}: role, step, ticket, model, turns, the token counts the
 * provider reports, and the estimated size of each input component (system prompt pieces, ticket docs, graph, tool results, PMO
 * question). Only names and numbers, never content.
 */
@Repository
public class TokenLog {

  private static final ObjectMapper JSON = new ObjectMapper()
      .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
  private static final Object LOCK = new Object();

  /** parts: estimated tokens per component, as loaded once; the provider bills them again on every turn (mostly as cache reads). */
  public record Entry(String at, String ticket, String role, String step, String model, int turns, long input, long output,
      long cacheRead, long cacheWrite, double costUsd, Map<String, Integer> parts) {

    /** Every input token the provider counted: fresh, read from cache and written to cache. */
    public long inputAll() {
      return input + cacheRead + cacheWrite;
    }
  }

  public record Row(String key, int calls, long input, long output, long cacheRead, long cacheWrite, double costUsd) {

    public long total() {
      return input + output + cacheRead + cacheWrite;
    }

    /** Tokens weighted by price, in fresh-input tokens: cache read 0.1x, cache write 1.25x, output 5x (Claude list prices). */
    public long priced() {
      return Math.round(input + cacheRead * 0.1 + cacheWrite * 1.25 + output * 5.0);
    }

    /** Share of input tokens served from the prompt cache (FR-149). */
    public double cacheHit() {
      long in = input + cacheRead + cacheWrite;
      return in == 0 ? 0 : (double) cacheRead / in;
    }
  }

  public record Part(String name, long tokens, int calls) {
  }

  public record Report(Row total, List<Row> byTicket, List<Row> byStep, List<Row> byRole, List<Row> byModel, List<Part> topParts) {
  }

  /**
   * Rough Claude token count: ~4 ASCII characters per token, ~1 token per other character (Vietnamese diacritics, symbols).
   * ponytail: heuristic, within ~20% on mixed Vietnamese/code text; use the provider's count_tokens if exact parts are ever needed.
   */
  public static int estimate(CharSequence s) {
    if (s == null) {
      return 0;
    }
    int ascii = 0;
    for (int i = 0; i < s.length(); i++) {
      if (s.charAt(i) < 128) {
        ascii++;
      }
    }
    return (ascii + 3) / 4 + (s.length() - ascii);
  }

  public void record(Path dataDir, String ticket, String role, String step, AgentProvider.Result result, Map<String, Integer> parts,
      Map<String, Integer> tools) {
    AgentProvider.Usage u = result.usage();
    Map<String, Integer> all = new LinkedHashMap<>(parts == null ? Map.of() : parts);
    if (tools != null) {
      all.putAll(new TreeMap<>(tools));
    }
    append(dataDir, new Entry(LocalDateTime.now().format(TIME), ticket, role, step, result.model(), result.turns(), u.input(),
        u.output(), u.cacheRead(), u.cacheWrite(), u.costUsd(), all));
  }

  void append(Path dataDir, Entry e) {
    try {
      String line = JSON.writeValueAsString(e) + "\n";
      synchronized (LOCK) {
        Files.createDirectories(dataDir.resolve("logs"));
        Files.writeString(file(dataDir), line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
      }
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
  }

  public List<Entry> read(Path dataDir) {
    Path f = file(dataDir);
    if (!Files.exists(f)) {
      return List.of();
    }
    try {
      List<Entry> out = new ArrayList<>();
      for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
        if (!line.isBlank()) {
          out.add(JSON.readValue(line, Entry.class));
        }
      }
      return out;
    } catch (IOException ex) {
      throw new UncheckedIOException("tokens.jsonl hỏng: " + ex.getMessage(), ex);
    }
  }

  /** ticket: null = all; since: "yyyy-MM-dd" or null. */
  public Report report(Path dataDir, String ticket, String since) {
    List<Entry> es = read(dataDir).stream()
        .filter(e -> ticket == null || ticket.isBlank() || ticket.equals(e.ticket()))
        .filter(e -> since == null || since.isBlank() || e.at().compareTo(since) >= 0).toList();
    Map<String, long[]> parts = new HashMap<>();
    es.forEach(e -> e.parts().forEach((k, v) -> {
      long[] p = parts.computeIfAbsent(k, x -> new long[2]);
      p[0] += v;
      p[1]++;
    }));
    List<Part> top = parts.entrySet().stream().map(x -> new Part(x.getKey(), x.getValue()[0], (int) x.getValue()[1]))
        .sorted(Comparator.comparingLong(Part::tokens).reversed()).limit(10).toList();
    Row total = es.isEmpty() ? new Row("all", 0, 0, 0, 0, 0, 0) : group(es, e -> "all").get(0);
    return new Report(total, group(es, Entry::ticket), group(es, Entry::step), group(es, Entry::role),
        group(es, e -> e.model() == null || e.model().isBlank() ? "?" : e.model()), top);
  }

  private static List<Row> group(List<Entry> es, Function<Entry, String> key) {
    Map<String, Row> rows = new LinkedHashMap<>();
    for (Entry e : es) {
      rows.merge(key.apply(e), new Row(key.apply(e), 1, e.input(), e.output(), e.cacheRead(), e.cacheWrite(), e.costUsd()),
          (a, b) -> new Row(a.key(), a.calls() + b.calls(), a.input() + b.input(), a.output() + b.output(),
              a.cacheRead() + b.cacheRead(), a.cacheWrite() + b.cacheWrite(), a.costUsd() + b.costUsd()));
    }
    return rows.values().stream().sorted(Comparator.comparingLong(Row::total).reversed()).toList();
  }

  private static Path file(Path dataDir) {
    return dataDir.resolve("logs").resolve("tokens.jsonl");
  }
}
