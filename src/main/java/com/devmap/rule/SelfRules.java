package com.devmap.rule;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * SD-15 → SD-18: what the running DevMap looks for in a change to DevMap itself. Everything is read from the git diff and from this
 * build's own list, never from the changed code (P1).
 */
public final class SelfRules {

  /** A file of the diff inside a protected zone. */
  public record Protected(String file, String zone) {
  }

  /** SD-17: a test file that checks less than before, and what was taken away. */
  public record Weakened(String file, List<String> what) {
  }

  private static final String LIST = "/rules/self-protected.txt";
  static final Map<String, String> ZONES = zones();

  private static final Pattern PATH = Pattern.compile("^(?:---|\\+\\+\\+) \"?[ab]/(.+?)\"?\\t?$");
  private static final Pattern HEADER = Pattern.compile("^diff --git \"?a/(.+?)\"? \"?b/(.+?)\"?$");
  private static final Pattern RENAME = Pattern.compile("^(?:rename|copy) (?:from|to) \"?(.+?)\"?$");
  private static final Pattern TEST = Pattern.compile("^\\s*(@(Test|ParameterizedTest|RepeatedTest|TestFactory)\\b|(test|it)\\()");
  private static final Pattern DISABLED = Pattern.compile("@(Disabled|Ignore|EnabledIf|DisabledIf|DisabledOn|EnabledOn)\\w*"
      + "|\\bassum(e|ing)\\w*\\(|\\b(test|it|describe)\\.(skip|todo|only)\\(|\\bskip:\\s*true|\\bt\\.skip\\(");
  private static final Pattern CHECK = Pattern.compile("\\b(assert\\w*|verify|fail|andExpect|expect)\\s*[.(]|^\\s*\\.(is|has|contains|does|"
      + "matches|starts|ends|all|any|none|satisfies|extracting|containsExactly)\\w*\\(");
  /** ponytail: enough to catch the tests of what changed; the whole suite runs once anyway before the push (SD-05). */
  private static final int MAX_RELATED = 10;

  private SelfRules() {
  }

  private static Map<String, String> zones() {
    try (InputStream in = SelfRules.class.getResourceAsStream(LIST)) {
      Map<String, String> out = new LinkedHashMap<>();
      new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().map(String::strip).filter(l -> !l.isEmpty() && !l.startsWith("#"))
          .map(l -> l.split("\\s*\\|\\s*", 2)).forEach(p -> out.put(p[0], p[1]));
      return out;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** The zone of a repo file, null when it is an ordinary one. Case does not matter: on Windows it is the same file. */
  static String zone(String file) {
    String f = "/" + file.toLowerCase(Locale.ROOT);
    return ZONES.entrySet().stream()
        .filter(z -> Glob.matches((z.getKey().startsWith("/") ? "" : "/") + z.getKey().toLowerCase(Locale.ROOT), f))
        .map(Map.Entry::getValue).findFirst().orElse(null);
  }

  /** Every path a git diff names, both sides of a rename and deleted files too. A changed line that looks like a path only adds one. */
  static Set<String> files(String diff) {
    Set<String> out = new LinkedHashSet<>();
    for (String line : diff.split("\n")) {
      for (Pattern p : List.of(PATH, HEADER, RENAME)) {
        Matcher m = p.matcher(line);
        if (m.find()) {
          for (int i = 1; i <= m.groupCount(); i++) {
            out.add(m.group(i));
          }
        }
      }
    }
    return out;
  }

  public static boolean anyProtected(Collection<String> files) {
    return files.stream().anyMatch(f -> zone(f) != null);
  }

  public static List<Protected> protectedFiles(String diff) {
    return files(diff).stream().filter(f -> zone(f) != null).map(f -> new Protected(f, zone(f))).toList();
  }

  /** SD-18: prompts of the agents have no test of their own; a ticket that changes one is watched after the update. */
  public static List<String> prompts(String diff) {
    return files(diff).stream().filter(f -> f.startsWith("src/main/resources/prompts/")).toList();
  }

  private static boolean isTest(String file) {
    return file.startsWith("src/test/");
  }

  /** SD-17: tests removed, switched off, or with a check taken away or changed. */
  public static List<Weakened> weakened(String diff) {
    List<Weakened> out = new ArrayList<>();
    for (String part : diff.split("(?m)^(?=diff --git )")) {
      Matcher header = HEADER.matcher(part.lines().findFirst().orElse(""));
      if (!header.find() || !isTest(header.group(1))) {
        continue;
      }
      List<String> what = part.lines().anyMatch(l -> l.startsWith("deleted file mode")) ? List.of("xoá cả file") : weaker(part);
      if (!what.isEmpty()) {
        out.add(new Weakened(header.group(1), what));
      }
    }
    return out;
  }

  private static List<String> weaker(String part) {
    List<String> added = new ArrayList<>();
    List<String> removed = new ArrayList<>();
    boolean body = false;
    for (String l : part.split("\n")) {
      body |= l.startsWith("@@");
      if (body && l.startsWith("+")) {
        added.add(l.substring(1).strip());
      } else if (body && l.startsWith("-")) {
        removed.add(l.substring(1).strip());
      }
    }
    List<String> out = new ArrayList<>();
    long tests = count(removed, TEST) - count(added, TEST);
    if (tests > 0) {
      out.add("bớt " + tests + " test");
    }
    added.stream().filter(l -> DISABLED.matcher(l).find() && !removed.contains(l)).forEach(l -> out.add("tắt test: " + clip(l)));
    removed.stream().filter(l -> CHECK.matcher(l).find() && !added.contains(l)).limit(5).forEach(l -> out.add("bỏ hoặc đổi: " + clip(l)));
    return out;
  }

  private static long count(List<String> lines, Pattern p) {
    return lines.stream().filter(l -> p.matcher(l).find()).count();
  }

  private static String clip(String s) {
    return s.length() <= 160 ? s : s.substring(0, 159) + "…";
  }

  /**
   * SD-05: test classes to run while Dev is still coding: the changed ones, XTest of a changed X, then tests that name X. "a,b" for
   * surefire's -Dtest; a name no class has when nothing fits, so the build still compiles everything and runs no test.
   */
  static String related(Path root, Collection<String> changed) {
    Set<String> own = new LinkedHashSet<>();
    Set<String> sources = new LinkedHashSet<>();
    for (String f : changed) {
      String name = f.substring(f.lastIndexOf('/') + 1);
      if (name.endsWith(".java")) {
        (isTest(f) ? own : sources).add(name.substring(0, name.length() - 5));
      }
    }
    Set<String> out = new LinkedHashSet<>();
    Set<String> users = new LinkedHashSet<>();
    try (Stream<Path> tests = Files.walk(root.resolve("src/test/java"))) {
      Pattern uses = sources.isEmpty() ? null : Pattern.compile("\\b(" + String.join("|", sources) + ")\\b");
      for (Path t : tests.filter(p -> p.toString().endsWith("Test.java")).sorted().toList()) {
        String name = t.getFileName().toString().replace(".java", "");
        if (own.contains(name) || sources.contains(name.substring(0, name.length() - 4))) {
          out.add(name);
        } else if (uses != null && uses.matcher(Files.readString(t)).find()) {
          users.add(name);
        }
      }
    } catch (IOException e) {
      // no Java tests here: nothing related
    }
    users.stream().limit(Math.max(0, MAX_RELATED - out.size())).forEach(out::add);
    return out.isEmpty() ? "KhongCoTestLienQuan" : String.join(",", out);
  }
}
