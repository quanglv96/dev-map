package com.devmap.ticket;

import com.devmap.config.Yaml;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.stereotype.Repository;

/** BR-42: output/ of a ticket: {@code <name>.md} is the newest text, {@code versions/<name>.v<N>.md} every one ever written. */
@Repository
public class OutputRepository {

  private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9-]{0,80}\\.md");

  public static boolean isName(String name) {
    return name != null && NAME.matcher(name).matches();
  }

  public List<String> names(Path folder) {
    Path dir = folder.resolve("output");
    if (!Files.isDirectory(dir)) {
      return List.of();
    }
    try (Stream<Path> files = Files.list(dir)) {
      return files.map(f -> f.getFileName().toString()).filter(OutputRepository::isName).sorted().toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public int versions(Path folder, String name) {
    int n = 0;
    while (Files.exists(version(folder, name, n + 1))) {
      n++;
    }
    return n;
  }

  /** version 0 = the newest. */
  public Optional<String> read(Path folder, String name, int version) {
    Path f = version == 0 ? folder.resolve("output").resolve(name) : version(folder, name, version);
    try {
      return Files.isRegularFile(f) ? Optional.of(Files.readString(f).replace("\r\n", "\n")) : Optional.empty();
    } catch (IOException e) {
      throw new UncheckedIOException("Không đọc được " + f, e);
    }
  }

  /** The version is kept first: a stop in between leaves the older text as the newest one, nothing lost. */
  public int write(Path folder, String name, String text) {
    int n = versions(folder, name) + 1;
    Yaml.writeText(version(folder, name, n), text);
    Yaml.writeText(folder.resolve("output").resolve(name), text);
    return n;
  }

  private static Path version(Path folder, String name, int n) {
    return folder.resolve("output/versions").resolve(name.replaceAll("\\.md$", "") + ".v" + n + ".md");
  }
}
