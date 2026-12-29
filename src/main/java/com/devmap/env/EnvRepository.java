package com.devmap.env;

import com.devmap.config.Yaml;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;

/** &lt;home&gt;/env/&lt;project&gt;.json, this machine only: what the PMO answered about its environment. Names, never a value (BR-34). */
@Repository
public class EnvRepository {

  /**
   * versions: "repo/dir:tool" → version the PMO gave (BR-30); variables: repo → names whose value is in the key store; found: repo →
   * what a gate run showed to be missing (variable names, {@link #SERVICES}).
   */
  public record State(Map<String, String> versions, Map<String, Set<String>> variables, Map<String, Set<String>> found) {
    public State {
      versions = versions == null ? new TreeMap<>() : new TreeMap<>(versions);
      variables = variables == null ? new TreeMap<>() : new TreeMap<>(variables);
      found = found == null ? new TreeMap<>() : new TreeMap<>(found);
    }
  }

  static final String SERVICES = "@services";

  private static final ObjectMapper JSON = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
      .enable(SerializationFeature.INDENT_OUTPUT);

  private final Path dir;

  public EnvRepository(@Value("${devmap.home:${user.home}/.devmap}") Path home) {
    this.dir = home.resolve("env");
  }

  public synchronized State read(String project) {
    Path f = dir.resolve(project + ".json");
    try {
      return Files.exists(f) ? JSON.readValue(Files.readAllBytes(f), State.class) : new State(null, null, null);
    } catch (IOException e) {
      return new State(null, null, null); // broken file: the PMO is asked again
    }
  }

  synchronized void update(String project, UnaryOperator<State> change) {
    State before = read(project);
    State after = change.apply(read(project));
    if (after.equals(before)) {
      return;
    }
    try {
      Yaml.writeText(dir.resolve(project + ".json"), JSON.writeValueAsString(after) + "\n");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static void add(Map<String, Set<String>> map, String repo, String name) {
    Set<String> names = new TreeSet<>(map.getOrDefault(repo, Set.of()));
    names.add(name);
    map.put(repo, names);
  }

  static void drop(Map<String, Set<String>> map, String repo, String name) {
    Set<String> names = new TreeSet<>(map.getOrDefault(repo, Set.of()));
    names.remove(name);
    if (names.isEmpty()) {
      map.remove(repo);
    } else {
      map.put(repo, names);
    }
  }
}
