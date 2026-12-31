package com.devmap.ticket;

import com.devmap.config.Yaml;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

/**
 * Files of the tickets in {@code <data>/<project>/tasks/}. Writes text as given: callers (TaskService) mask secrets first.
 * Old versions of analysis.md / plan.md are kept as {@code versions/<doc>.v<N>.md}.
 */
@Repository
public class TaskRepository {

  private static final ObjectMapper JSON = new ObjectMapper()
      .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
      .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
      .enable(SerializationFeature.INDENT_OUTPUT);
  private static final String FRONT = "---\n";
  private static final Pattern STATUS_LINE = Pattern.compile("(?m)^status: \"?([a-z_]+)\"?\\s*$");
  private static final Pattern RISK_LINE = Pattern.compile("(?m)^risk_level: ");
  private static final Pattern LEGACY_REOPENED = Pattern.compile("(?m)^status: \"?reopened\"?\\s*$");
  private static final Pattern BUG_DOC = Pattern.compile("bugs/[A-Z]+-\\d{2,}\\.md|evidence/[\\w-]+\\.md|evidence/clean-gate\\.json");
  private static final Logger LOG = LoggerFactory.getLogger(TaskRepository.class);

  private final Set<Path> warned = ConcurrentHashMap.newKeySet();
  /** D-112: dormant tickets already read, by folder; read again only when task.md changes. */
  private final Map<Path, Dormant> dormant = new ConcurrentHashMap<>();

  private record Dormant(FileTime modified, long size, Task task) {
  }

  record Queue(List<String> order) {
    Queue {
      order = order == null ? List.of() : List.copyOf(order);
    }
  }

  /** A ticket and the folder it lives in. */
  public record Stored(Path folder, Task task) {
  }

  /** Tickets that read; one whose task.md does not parse (e.g. left with conflict markers) is skipped and logged once. */
  public List<Stored> list(Path projectDir) {
    List<Stored> out = new ArrayList<>();
    for (Path d : folders(projectDir)) {
      try {
        out.add(new Stored(d, readListed(d)));
      } catch (RuntimeException e) {
        if (warned.add(d)) {
          LOG.warn("Bỏ qua ticket lỗi {}: {}", d, e.getMessage());
        }
      }
    }
    return out;
  }

  private Task readListed(Path folder) {
    BasicFileAttributes at;
    try {
      at = Files.readAttributes(folder.resolve("task.md"), BasicFileAttributes.class);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    Dormant known = dormant.get(folder);
    if (known != null && known.size() == at.size() && known.modified().equals(at.lastModifiedTime())) {
      return known.task();
    }
    Task t = readTask(folder);
    if (t.dormant()) {
      dormant.put(folder, new Dormant(at.lastModifiedTime(), at.size(), t));
    } else {
      dormant.remove(folder);
    }
    return t;
  }

  /** Every ticket folder ({@code <id>-<slug>}) with a task.md, readable or not. */
  public List<Path> folders(Path projectDir) {
    Path tasks = projectDir.resolve("tasks");
    if (!Files.isDirectory(tasks)) {
      return List.of();
    }
    try (Stream<Path> dirs = Files.list(tasks)) {
      return dirs.filter(d -> Files.isRegularFile(d.resolve("task.md"))).sorted().toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public Optional<Stored> find(Path projectDir, String id) {
    return list(projectDir).stream().filter(s -> s.task().id().equals(id)).findFirst();
  }

  public Task readTask(Path folder) {
    String text = read(folder.resolve("task.md"));
    int end = text.indexOf("\n" + FRONT.trim(), FRONT.length());
    if (!text.startsWith(FRONT) || end < 0) {
      throw new IllegalStateException("task.md thiếu phần đầu YAML: " + folder);
    }
    String front = text.substring(FRONT.length(), end + 1);
    Task t = Yaml.parse(front, Task.class);
    // FR-85 migration: the old "Mở lại" state reads as ANALYSIS with the reopened flag
    return LEGACY_REOPENED.matcher(front).find() && t.reopened() == 0 ? t.withReopened(1) : t;
  }

  /** True when task.md carries a pre-D-74 status code or no risk_level (before CR-04); TaskService.migrate rewrites it. */
  public boolean needsMigration(Path folder) {
    String text = read(folder.resolve("task.md"));
    Matcher m = STATUS_LINE.matcher(text);
    return m.find() && TaskStatus.LEGACY.containsKey(m.group(1)) || !RISK_LINE.matcher(text).find();
  }

  /** CR-04 §12: the file as it was before migration, kept once next to it. */
  public void backupTask(Path folder) {
    Path bak = folder.resolve("task.md.bak");
    if (!Files.exists(bak)) {
      Yaml.writeText(bak, read(folder.resolve("task.md")));
    }
  }

  /** The Markdown body of task.md (the original request), without the YAML header. */
  public String readTaskBody(Path folder) {
    String text = read(folder.resolve("task.md"));
    int end = text.indexOf("\n" + FRONT, FRONT.length());
    return end < 0 ? "" : text.substring(end + 1 + FRONT.length());
  }

  public void writeTask(Path folder, Task task, String body) {
    Yaml.writeText(folder.resolve("task.md"), FRONT + Yaml.toText(task) + FRONT + body);
    writeIndex(folder);
  }

  /** FR-141: index.json of the ticket (sections and objects of its documents), rebuilt whenever a document changes. */
  public void writeIndex(Path folder) {
    java.util.Map<String, String> docs = new java.util.TreeMap<>();
    TaskDocs.ALL.forEach(n -> readDoc(folder, n).ifPresent(c -> docs.put(n, c)));
    try {
      Yaml.writeText(folder.resolve("index.json"), JSON.writeValueAsString(DocFormat.index(docs)) + "\n");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public void writeSpec(Path folder, Spec spec) {
    try {
      Yaml.writeText(folder.resolve("spec.json"), JSON.writeValueAsString(spec) + "\n");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public Spec readSpec(Path folder) {
    try {
      return JSON.readValue(Files.readAllBytes(folder.resolve("spec.json")), Spec.class);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public DevState readDevState(Path folder) {
    Path f = folder.resolve("dev.json");
    try {
      return Files.exists(f) ? JSON.readValue(Files.readAllBytes(f), DevState.class) : DevState.EMPTY;
    } catch (IOException e) {
      throw new UncheckedIOException("dev.json hỏng: " + e.getMessage(), e);
    }
  }

  public void writeDevState(Path folder, DevState state) {
    try {
      Yaml.writeText(folder.resolve("dev.json"), JSON.writeValueAsString(state) + "\n");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** FR-239: evidence/clean-gate.json, the last clean gate of the ticket; null when it never ran or reads no more. */
  public CleanReport readClean(Path folder) {
    Path f = folder.resolve(CleanReport.FILE);
    try {
      return Files.exists(f) ? JSON.readValue(Files.readAllBytes(f), CleanReport.class) : null;
    } catch (IOException e) {
      return null; // evidence of an older layout: the next gate rewrites it
    }
  }

  public void writeClean(Path folder, CleanReport report) {
    try {
      if (report == null) {
        Files.deleteIfExists(folder.resolve(CleanReport.FILE));
      } else {
        Yaml.writeText(folder.resolve(CleanReport.FILE), JSON.writeValueAsString(report) + "\n");
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Document names that exist in the ticket folder, e.g. analysis.md, bugs/BUG-01.md. */
  public List<String> docs(Path folder) {
    List<String> out = new ArrayList<>();
    for (String name : TaskDocs.ALL) {
      if (Files.isRegularFile(folder.resolve(name))) {
        out.add(name);
      }
    }
    for (String sub : List.of("bugs", "evidence")) {
      Path dir = folder.resolve(sub);
      if (Files.isDirectory(dir)) {
        try (Stream<Path> files = Files.list(dir)) {
          files.map(f -> sub + "/" + f.getFileName()).filter(n -> BUG_DOC.matcher(n).matches()).sorted().forEach(out::add);
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
      }
    }
    return out;
  }

  public static boolean isDocName(String name) {
    return TaskDocs.ALL.contains(name) || BUG_DOC.matcher(name).matches();
  }

  public Optional<String> readDoc(Path folder, String name) {
    Path f = folder.resolve(name);
    return Files.isRegularFile(f) ? Optional.of(read(f)) : Optional.empty();
  }

  /** FR-134: formatted documents get DevMap's front matter; every ticket document but history.md refreshes index.json. */
  public void writeDoc(Path folder, String name, String content) {
    Yaml.writeText(folder.resolve(name), DocFormat.normalize(name, content));
    if (TaskDocs.ALL.contains(name) && !name.equals("history.md")) {
      writeIndex(folder);
    }
  }

  /** Read-append-write under one lock: SA and Dev sessions of one ticket run side by side (FR-74) and both log to history.md. */
  public synchronized void appendDoc(Path folder, String name, String line) {
    writeDoc(folder, name, readDoc(folder, name).orElse("") + line);
  }

  /** Stores content as the next version of doc and returns its number (1, 2, ...). */
  public int saveVersion(Path folder, String doc, String content) {
    int n = versionCount(folder, doc) + 1;
    writeDoc(folder, versionName(doc, n), content);
    return n;
  }

  public int versionCount(Path folder, String doc) {
    int n = 0;
    while (Files.exists(folder.resolve(versionName(doc, n + 1)))) {
      n++;
    }
    return n;
  }

  public Optional<String> readVersion(Path folder, String doc, int n) {
    return readDoc(folder, versionName(doc, n));
  }

  public List<String> readQueue(Path projectDir) {
    Path f = projectDir.resolve("tasks/queue.yml");
    return Files.exists(f) ? Yaml.read(f, Queue.class).order() : List.of();
  }

  public void writeQueue(Path projectDir, List<String> order) {
    Yaml.write(projectDir.resolve("tasks/queue.yml"), new Queue(order));
  }

  private static String versionName(String doc, int n) {
    return "versions/" + doc.replace(".md", "") + ".v" + n + ".md";
  }

  private static String read(Path f) {
    try {
      return Files.readString(f).replace("\r\n", "\n");
    } catch (IOException e) {
      throw new UncheckedIOException("Không đọc được " + f, e);
    }
  }
}
