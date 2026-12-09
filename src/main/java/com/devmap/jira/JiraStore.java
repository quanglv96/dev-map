package com.devmap.jira;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * PROMPT_JIRA FR-176: {@code tasks/<code>/jira.json}, what DevMap sent to Jira for a ticket. Synced with the data folder, so a
 * second machine knows the keys too. Never holds a token. Written after every created issue, so a failure half way loses nothing and
 * "Thử lại" sends only what is missing (FR-178, AC-91).
 * <ul>
 *   <li>items: ref → the issue made for it (a merged item: each of its refs points to the same key);</li>
 *   <li>links: "BLOCKER>BLOCKED" keys already linked; outOfScope: refs already commented "no longer in scope";</li>
 *   <li>dropped: refs the PMO left out at push (never proposed again); skipped: the PMO pressed "Bỏ qua";</li>
 *   <li>pending: approved work waiting for the network (FR-178), resent by the retry timer;</li>
 *   <li>titles: source title → title rewritten by the cheap model (FR-167, asked once per title);</li>
 *   <li>project: Jira project of this ticket chosen when it was created (null = config's project_key); parent: an existing issue the
 *   ticket's work goes under as sub-tasks (its project wins over project); asked: the PMO used menu ⋯ → Đẩy lên Jira;</li>
 *   <li>muted: the "Cập nhật Jira" list the PMO answered "Không cập nhật" to; the card comes back once the list changes.</li>
 * </ul>
 */
public record JiraStore(Boolean skipped, String top, Map<String, Entry> items, List<String> links, List<String> outOfScope,
    List<String> dropped, List<Failure> errors, Pending pending, String pushedAt, Map<String, String> titles, String project,
    String parent, Boolean asked, String muted) {

  /** src: DevMap's hash of the ref when sent (FR-180); sent: fingerprint of what Jira holds as sent (FR-181). */
  public record Entry(String key, String kind, String repo, String src, String sent, String at) {
  }

  public record Failure(String ref, String message) {
  }

  /** kind push: items as approved; kind update: refs selected and conflict choices (ref → jira | devmap | skip). */
  public record Pending(String kind, List<JiraDraftBuilder.Item> items, List<String> selected, Map<String, String> choices,
      String at, String reason) {
  }

  public static final JiraStore EMPTY = new JiraStore(null, null, null, null, null, null, null, null, null, null, null, null,
      null, null);

  private static final ObjectMapper JSON = new ObjectMapper()
      .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
      .setSerializationInclusion(JsonInclude.Include.NON_NULL)
      .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
      .enable(SerializationFeature.INDENT_OUTPUT);

  public JiraStore {
    skipped = skipped != null && skipped;
    asked = asked != null && asked;
    items = items == null ? new LinkedHashMap<>() : new LinkedHashMap<>(items);
    links = links == null ? new ArrayList<>() : new ArrayList<>(links);
    outOfScope = outOfScope == null ? new ArrayList<>() : new ArrayList<>(outOfScope);
    dropped = dropped == null ? new ArrayList<>() : new ArrayList<>(dropped);
    errors = errors == null ? new ArrayList<>() : new ArrayList<>(errors);
    titles = titles == null ? new LinkedHashMap<>() : new LinkedHashMap<>(titles);
  }

  static Path file(Path folder) {
    return folder.resolve("jira.json");
  }

  public static JiraStore load(Path folder) {
    Path f = file(folder);
    try {
      return Files.isRegularFile(f) ? JSON.readValue(f.toFile(), JiraStore.class) : EMPTY;
    } catch (IOException e) {
      throw new UncheckedIOException("Không đọc được " + f + ": " + e.getMessage(), e);
    }
  }

  public void save(Path folder) {
    try {
      com.devmap.config.Yaml.writeText(file(folder), JSON.writeValueAsString(this));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public String key(String ref) {
    Entry e = items.get(ref);
    return e == null ? null : e.key();
  }

  /** Distinct keys DevMap created for the ticket, in order. */
  public List<String> keys() {
    Set<String> out = new LinkedHashSet<>();
    items.values().forEach(e -> out.add(e.key()));
    return List.copyOf(out);
  }

  public JiraStore withSkipped(boolean v) {
    return new JiraStore(v, top, items, links, outOfScope, dropped, errors, pending, pushedAt, titles, project, parent, asked || !v, muted);
  }

  public JiraStore withMuted(String v) {
    return new JiraStore(skipped, top, items, links, outOfScope, dropped, errors, pending, pushedAt, titles, project, parent, asked, v);
  }

  public JiraStore withTop(String key, String at) {
    return new JiraStore(skipped, key, items, links, outOfScope, dropped, errors, pending, at, titles, project, parent, asked, muted);
  }

  public JiraStore withPending(Pending p) {
    return new JiraStore(skipped, top, items, links, outOfScope, dropped, errors, p, pushedAt, titles, project, parent, asked, muted);
  }

  public JiraStore withTarget(String jiraProject, String parentKey) {
    return new JiraStore(skipped, top, items, links, outOfScope, dropped, errors, pending, pushedAt, titles, jiraProject, parentKey,
        asked, muted);
  }

  /** The Jira project the ticket's issues go to: the parent's project, else the one picked at creation, else the config's. */
  public String projectKey(String configured) {
    return parent != null ? parent.substring(0, parent.lastIndexOf('-')) : project != null ? project : configured;
  }

  /**
   * FR-177: the keys a commit in this repo refers to: the sub-tasks of the repo, else the ticket's top issue. Empty when the ticket is
   * not on Jira.
   */
  public static List<String> refs(Path folder, String repo) {
    if (!Files.isRegularFile(file(folder))) {
      return List.of();
    }
    JiraStore s = load(folder);
    Set<String> out = new LinkedHashSet<>();
    s.items().values().stream().filter(e -> JiraDraftBuilder.SUBTASK.equals(e.kind()) && repo.equals(e.repo()))
        .forEach(e -> out.add(e.key()));
    if (out.isEmpty()) { // under an existing parent without T-n: the ticket's own sub-task
      s.items().values().stream().filter(e -> JiraDraftBuilder.SUBTASK.equals(e.kind()) && e.repo().isEmpty())
          .forEach(e -> out.add(e.key()));
    }
    if (out.isEmpty() && s.top() != null) {
      out.add(s.top());
    }
    return List.copyOf(out);
  }
}
