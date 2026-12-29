package com.devmap.env;

import com.devmap.config.Yaml;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** BR-30: which tools the gate commands of a service use and which version its own files ask for. Reads files only, runs nothing. */
final class ProjectTools {

  /** value: "21", "20.18.1", null when no file says so; basis: "pom.xml: java.version". */
  record Version(String value, String basis) {
    static final Version UNKNOWN = new Version(null, null);
  }

  /** services: compose services with a known test image; ports: what they open on this machine. */
  record Compose(String file, List<String> services, List<Integer> ports) {
  }

  private static final Pattern NUMBER = Pattern.compile("(\\d+(?:\\.\\d+)*)");
  private static final Pattern TAG = Pattern.compile("<(maven\\.compiler\\.release|java\\.version|maven\\.compiler\\.target"
      + "|maven\\.compiler\\.source|release)>\\s*([^<]+?)\\s*</");
  private static final Pattern GRADLE = Pattern.compile("(JavaLanguageVersion\\.of|jvmToolchain)\\(\\s*(\\d+)\\s*\\)"
      + "|(sourceCompatibility)\\s*=?\\s*['\"]?(?:JavaVersion\\.VERSION_)?([\\d._]+)");
  private static final Pattern MAVEN = Pattern.compile("<requireMavenVersion>\\s*<version>([^<]+)</version>");
  private static final Pattern PYTHON = Pattern.compile("requires-python\\s*=\\s*[\"']([^\"']+)");
  private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([A-Z][A-Z0-9_]{2,})}");
  private static final Pattern TEST_IMAGE = Pattern.compile("(?i)(^|.*/)(postgres|postgis|mysql|mariadb|redis|valkey|mongo|mssql"
      + "|mssql-server|mssql/server|rabbitmq|kafka|cp-kafka|cp-zookeeper|zookeeper|elasticsearch|opensearch"
      + "|memcached|minio|oracle-xe|oracle-free)"
      + "(:.*|@.*)?");
  private static final Pattern PORT = Pattern.compile("(?:^|:)(\\d{2,5}):\\d{2,5}(?:/tcp)?$");
  private static final List<String> OTHER = List.of("gradle", "go", "ruff", "pytest", "pnpm", "yarn");

  private ProjectTools() {
  }

  /** The tools behind the commands: jdk, maven, node, python, or the plain name of one DevMap only gives guidance for. */
  static Set<String> of(List<String> commands, Path dir) {
    Set<String> out = new LinkedHashSet<>();
    for (String command : commands) {
      String first = command.strip().split("\\s+", 2)[0].replace('\\', '/');
      String name = first.substring(first.lastIndexOf('/') + 1).replaceFirst("\\.(cmd|bat|exe)$", "");
      switch (name) {
        case "java", "javac", "mvnw", "gradlew" -> out.add("jdk");
        case "sh" -> {
          if (command.contains("mvnw") || command.contains("gradlew")) {
            out.add("jdk");
          }
        }
        case "mvn" -> {
          out.add("jdk");
          if (!Files.exists(dir.resolve("mvnw")) && !Files.exists(dir.resolve("mvnw.cmd"))) {
            out.add("maven");
          }
        }
        case "gradle" -> {
          out.add("jdk");
          if (!Files.exists(dir.resolve("gradlew")) && !Files.exists(dir.resolve("gradlew.bat"))) {
            out.add("gradle");
          }
        }
        case "node", "npm", "npx" -> out.add("node");
        case "pnpm", "yarn" -> out.addAll(List.of("node", name));
        case "python", "python3", "pip", "py" -> out.add("python");
        case "pytest", "ruff" -> out.addAll(List.of("python", name));
        default -> {
          if (OTHER.contains(name)) {
            out.add(name);
          }
        }
      }
    }
    return out;
  }

  /** Looked up in the service folder, then its parents up to the repo root. */
  static Version version(String tool, Path root, Path dir) {
    for (Path d = dir; d != null && d.startsWith(root); d = d.getParent()) {
      Version v = in(tool, d);
      if (v.value() != null) {
        String at = root.relativize(d).toString().replace('\\', '/');
        return new Version(v.value(), (at.isEmpty() ? "" : at + "/") + v.basis());
      }
    }
    return Version.UNKNOWN;
  }

  private static Version in(String tool, Path d) {
    return switch (tool) {
      case "jdk" -> first(plain(d, ".java-version"), sdkman(d, "java"), asdf(d, "java"), pom(d), gradle(d, "build.gradle"),
          gradle(d, "build.gradle.kts"));
      case "node" -> first(plain(d, ".nvmrc"), plain(d, ".node-version"), asdf(d, "nodejs"), packageJson(d));
      case "maven" -> first(sdkman(d, "maven"), asdf(d, "maven"), match(d, "pom.xml", MAVEN, "requireMavenVersion"));
      case "python" -> first(plain(d, ".python-version"), asdf(d, "python"), match(d, "pyproject.toml", PYTHON, "requires-python"));
      default -> Version.UNKNOWN;
    };
  }

  private static Version first(Version... all) {
    return Stream.of(all).filter(v -> v.value() != null).findFirst().orElse(Version.UNKNOWN);
  }

  /** "lts/iron" or "system" name no number: unknown, the PMO is asked. */
  private static Version plain(Path d, String file) {
    String text = read(d.resolve(file)).strip();
    Matcher m = Pattern.compile("^[a-z]*-?v?(\\d+(?:\\.\\d+)*)").matcher(text);
    return m.find() ? new Version(java(file, m.group(1)), file) : Version.UNKNOWN;
  }

  private static String java(String file, String v) {
    return file.equals(".java-version") ? release(v) : v;
  }

  private static Version sdkman(Path d, String tool) {
    Matcher m = Pattern.compile("(?m)^" + tool + "=(\\d+(?:\\.\\d+)*)").matcher(read(d.resolve(".sdkmanrc")));
    return m.find() ? new Version(tool.equals("java") ? release(m.group(1)) : m.group(1), ".sdkmanrc: " + tool) : Version.UNKNOWN;
  }

  private static Version asdf(Path d, String tool) {
    Matcher m = Pattern.compile("(?m)^" + tool + "\\s+[a-z-]*(\\d+(?:\\.\\d+)*)").matcher(read(d.resolve(".tool-versions")));
    return m.find() ? new Version(tool.equals("java") ? release(m.group(1)) : m.group(1), ".tool-versions: " + tool) : Version.UNKNOWN;
  }

  private static Version pom(Path d) {
    String pom = read(d.resolve("pom.xml"));
    Matcher m = TAG.matcher(pom);
    while (m.find()) {
      String v = m.group(2);
      if (v.startsWith("${") && v.endsWith("}")) {
        Matcher p = Pattern.compile("<" + Pattern.quote(v.substring(2, v.length() - 1)) + ">\\s*([^<]+?)\\s*</").matcher(pom);
        v = p.find() ? p.group(1) : "";
      }
      if (v.matches("\\d+(\\.\\d+)*")) {
        return new Version(release(v), "pom.xml: " + m.group(1));
      }
    }
    return Version.UNKNOWN;
  }

  private static Version gradle(Path d, String file) {
    Matcher m = GRADLE.matcher(read(d.resolve(file)));
    return !m.find() ? Version.UNKNOWN : m.group(1) != null ? new Version(m.group(2), file + ": toolchain")
        : new Version(release(m.group(4).replace('_', '.')), file + ": sourceCompatibility");
  }

  private static Version packageJson(Path d) {
    String text = read(d.resolve("package.json"));
    try {
      JsonNode json = text.isEmpty() ? null : new ObjectMapper().readTree(text);
      for (String at : json == null ? List.<String>of() : List.of("volta", "engines")) {
        Matcher m = NUMBER.matcher(json.path(at).path("node").asText(""));
        if (m.find()) {
          return new Version(m.group(1), "package.json: " + at + ".node");
        }
      }
    } catch (IOException e) {
      // broken package.json: npm reports it itself
    }
    return Version.UNKNOWN;
  }

  private static Version match(Path d, String file, Pattern p, String basis) {
    Matcher m = p.matcher(read(d.resolve(file)));
    Matcher n = m.find() ? NUMBER.matcher(m.group(1)) : null;
    return n != null && n.find() ? new Version(n.group(1), file + ": " + basis) : Version.UNKNOWN;
  }

  /** 1.8 → 8, 21.0.2 → 21: a JDK is chosen by its feature release. */
  static String release(String v) {
    String[] p = v.split("\\.");
    return p[0].equals("1") && p.length > 1 ? p[1] : p[0];
  }

  /**
   * Names of environment variables the Spring configuration used by the tests needs and gives no default for. src/test/resources
   * replaces the file of the same name in src/main, which only counts when a test starts the application.
   */
  static Set<String> variables(Path dir) {
    Set<String> out = new LinkedHashSet<>();
    if (!names(dir.resolve("src/test/resources"), out) && startsSpring(dir.resolve("src/test/java"))) {
      names(dir.resolve("src/main/resources"), out);
    }
    return out;
  }

  /** true when the folder has the main application file. */
  private static boolean names(Path resources, Set<String> out) {
    boolean main = false;
    for (String base : List.of("application", "application-test")) {
      for (String ext : List.of(".yml", ".yaml", ".properties")) {
        Path f = resources.resolve(base + ext);
        if (Files.isRegularFile(f)) {
          main |= base.equals("application");
          read(f).lines().filter(l -> !l.strip().startsWith("#")).forEach(l -> PLACEHOLDER.matcher(l).results()
              .forEach(r -> out.add(r.group(1))));
        }
      }
    }
    return main;
  }

  private static boolean startsSpring(Path tests) {
    if (!Files.isDirectory(tests)) {
      return false;
    }
    try (Stream<Path> files = Files.walk(tests)) {
      return files.filter(f -> f.toString().endsWith(".java")).anyMatch(f -> read(f).contains("@SpringBootTest"));
    } catch (IOException | java.io.UncheckedIOException e) {
      return false;
    }
  }

  /** The databases and queues of the repo's own compose file, null when it has none DevMap knows. */
  static Compose compose(Path root, Path dir) {
    for (Path d : dir.equals(root) ? List.of(root) : List.of(dir, root)) {
      for (String name : List.of("compose.yaml", "compose.yml", "docker-compose.yml", "docker-compose.yaml")) {
        Path f = d.resolve(name);
        if (Files.isRegularFile(f)) {
          return services(root, f);
        }
      }
    }
    return null;
  }

  private static Compose services(Path root, Path file) {
    List<String> services = new ArrayList<>();
    List<Integer> ports = new ArrayList<>();
    JsonNode all;
    try (var in = Files.newInputStream(file)) {
      all = Yaml.readTree(in).path("services");
    } catch (IOException | RuntimeException e) {
      return null;
    }
    all.fields().forEachRemaining(s -> {
      if (TEST_IMAGE.matcher(s.getValue().path("image").asText("")).matches()) {
        services.add(s.getKey());
        s.getValue().path("ports").forEach(p -> {
          Matcher m = PORT.matcher(p.isObject() ? p.path("published").asText("") + ":" + p.path("target").asText("") : p.asText(""));
          if (m.find()) {
            ports.add(Integer.parseInt(m.group(1)));
          }
        });
      }
    });
    return services.isEmpty() ? null : new Compose(root.relativize(file).toString().replace('\\', '/'), List.copyOf(services),
        List.copyOf(ports));
  }

  static String read(Path f) {
    try {
      return Files.isRegularFile(f) && Files.size(f) < 2_000_000 ? Files.readString(f) : "";
    } catch (IOException e) {
      return ""; // unreadable or not text: it says nothing
    }
  }

  /** -1, 0, 1 by number; only as many parts as the shorter one has, so "21" and "21.0.2" are the same version. */
  static int compare(String a, String b) {
    String[] x = a.split("\\.");
    String[] y = b.split("\\.");
    for (int i = 0; i < Math.min(x.length, y.length); i++) {
      int c = Integer.compare(Integer.parseInt(x[i]), Integer.parseInt(y[i]));
      if (c != 0) {
        return c;
      }
    }
    return 0;
  }

  static final Function<String, String> NUMBERS = text -> {
    Matcher m = NUMBER.matcher(text);
    return m.find() ? m.group(1) : null;
  };
}
