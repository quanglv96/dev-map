package com.devmap.self;

import com.devmap.launcher.Launcher;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;

/** SD-22: ~/.devmap/versions as DevMap uses it: adds builds and asks for a switch. Which one runs is written by the launcher alone. */
@Repository
public class VersionStore {

  /** id: first 12 digits of the git tree it was built from. commit: null while its code is not on the base branch. */
  public record Version(String id, String commit, String ticket, String added) {
  }

  /** What the launcher wrote. failed: the build it took back (or never finished switching to), with the reason and its log. */
  public record State(String current, String previous, String failed, String failedAt, String failedWhy, String failedLog) {
  }

  private static final int KEPT = 5;
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

  private final Path dir;

  public VersionStore(@Value("${devmap.home:${user.home}/.devmap}") Path home) {
    this.dir = home.resolve("versions");
  }

  public static String id(String tree) {
    return tree.substring(0, Math.min(12, tree.length()));
  }

  public Path jar(String id) {
    return dir.resolve(id).resolve("devmap.jar");
  }

  /** Newest first. */
  public List<Version> list() {
    if (!Files.isDirectory(dir)) {
      return List.of();
    }
    try (Stream<Path> all = Files.list(dir)) {
      return all.filter(d -> Files.exists(d.resolve(Launcher.VERSION))).map(d -> {
        Properties p = read(d.resolve(Launcher.VERSION));
        return new Version(d.getFileName().toString(), p.getProperty("commit"), p.getProperty("ticket"), p.getProperty("added", ""));
      }).sorted(Comparator.comparing(Version::added).reversed()).toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public Version get(String id) {
    return list().stream().filter(v -> v.id().equals(id)).findFirst().orElse(null);
  }

  /** The jar is copied and complete before the folder gets its name; a build that is there already keeps its jar. */
  public synchronized Version add(String id, Path jar, String commit, String ticket) {
    try {
      Path to = dir.resolve(id);
      Properties p = read(to.resolve(Launcher.VERSION));
      if (p.isEmpty()) {
        Path tmp = Files.createDirectories(dir.resolve(id + ".tmp"));
        Files.copy(jar, tmp.resolve("devmap.jar"), StandardCopyOption.REPLACE_EXISTING);
        p.setProperty("sha256", Launcher.sha256(tmp.resolve("devmap.jar")));
        p.setProperty("added", LocalDateTime.now().format(TIME));
        put(p, commit, ticket);
        Launcher.save(tmp.resolve(Launcher.VERSION), p);
        delete(to);
        Files.move(tmp, to);
      } else {
        put(p, commit, ticket);
        Launcher.save(to.resolve(Launcher.VERSION), p);
      }
      prune(id);
      return get(id);
    } catch (IOException e) {
      throw new UncheckedIOException("Không lưu được bản " + id + ": " + e.getMessage(), e);
    }
  }

  private static void put(Properties p, String commit, String ticket) {
    if (commit != null) {
      p.setProperty("commit", commit);
    }
    if (ticket != null) {
      p.setProperty("ticket", ticket);
    }
  }

  public State state() {
    Properties p = read(dir.resolve(Launcher.STATE));
    return new State(p.getProperty("current"), p.getProperty("previous"), p.getProperty("failed"), p.getProperty("failed_at"),
        p.getProperty("failed_why"), p.getProperty("failed_log"));
  }

  /** The launcher reads it once this DevMap has stopped. */
  public void request(Properties request) {
    try {
      Launcher.save(dir.resolve(Launcher.REQUEST), request);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** SD-27: never the running one, the one before it, the one just added, nor anything among the newest five. */
  private void prune(String added) throws IOException {
    State s = state();
    for (Version v : list().stream().skip(KEPT).toList()) {
      if (!v.id().equals(s.current()) && !v.id().equals(s.previous()) && !v.id().equals(added)) {
        delete(dir.resolve(v.id()));
      }
    }
  }

  static void delete(Path root) throws IOException {
    if (!Files.exists(root)) {
      return;
    }
    try (Stream<Path> all = Files.walk(root)) {
      for (Path p : all.sorted(Comparator.reverseOrder()).toList()) {
        p.toFile().setWritable(true); // git objects are read-only on Windows
        Files.deleteIfExists(p);
      }
    }
  }

  private static Properties read(Path file) {
    Properties p = new Properties();
    try (var in = Files.newBufferedReader(file)) {
      p.load(in);
    } catch (IOException e) {
      return new Properties();
    }
    return p;
  }
}
