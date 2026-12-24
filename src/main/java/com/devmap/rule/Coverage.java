package com.devmap.rule;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * FR-237: new lines no test runs through, from the coverage report the repo's own test command just wrote: JaCoCo XML, lcov (c8,
 * istanbul), Cobertura XML (coverage.py) or a Go cover profile. DevMap adds no plugin to a repo: no fresh report, no check.
 */
final class Coverage {

  private static final Pattern REPORT = Pattern.compile("(^|.*/)(jacoco[^/]*\\.xml|lcov\\.info|coverage\\.xml|c(over|overage)\\.out)$");
  private static final Set<String> SKIP = Set.of("node_modules", ".git", ".gradle", "src", "vendor");
  private static final Pattern SOURCE = Pattern.compile("<package name=\"([^\"]*)\"|<sourcefile name=\"([^\"]*)\""
      + "|<class [^>]*filename=\"([^\"]*)\"|<line nr=\"(\\d+)\" mi=\"(\\d+)\" ci=\"(\\d+)\"|<line number=\"(\\d+)\" hits=\"(\\d+)\"");
  private static final Pattern GO = Pattern.compile("^(.+\\.go):(\\d+)\\.\\d+,(\\d+)\\.\\d+ \\d+ (\\d+)$");

  private Coverage() {
  }

  /** file → changed lines a report lists as not run; null when no report is newer than the changed files. */
  static Map<String, Set<Integer>> uncovered(Path root, Map<String, Set<Integer>> changed) {
    Map<String, Set<Integer>> missed = new TreeMap<>(); // report's file name → lines never run
    long newest = changed.keySet().stream().mapToLong(f -> modified(root.resolve(f))).max().orElse(0);
    boolean any = false;
    for (Path report : reports(root)) {
      if (modified(report) >= newest) {
        any = true;
        read(report, missed);
      }
    }
    if (!any) {
      return null;
    }
    Map<String, Set<Integer>> out = new TreeMap<>();
    changed.forEach((file, lines) -> missed.forEach((name, not) -> {
      if (("/" + file).endsWith("/" + name) || ("/" + name).endsWith("/" + file)) {
        Set<Integer> both = new TreeSet<>(lines);
        both.retainAll(not);
        if (!both.isEmpty()) {
          out.computeIfAbsent(file, k -> new TreeSet<>()).addAll(both);
        }
      }
    }));
    return out;
  }

  private static void read(Path report, Map<String, Set<Integer>> missed) {
    try {
      String text = Files.readString(report);
      String name = report.getFileName().toString();
      if (name.endsWith(".xml")) {
        xml(text, missed);
      } else if (name.endsWith(".info")) {
        String file = "";
        for (String l : text.split("\\R")) {
          if (l.startsWith("SF:")) {
            file = l.substring(3).replace('\\', '/');
          } else if (l.matches("DA:\\d+,0.*")) {
            add(missed, file, Integer.parseInt(l.substring(3, l.indexOf(','))));
          }
        }
      } else {
        text.lines().map(GO::matcher).filter(m -> m.matches() && m.group(4).equals("0")).forEach(m -> {
          for (int i = Integer.parseInt(m.group(2)); i <= Integer.parseInt(m.group(3)); i++) {
            add(missed, m.group(1), i);
          }
        });
      }
    } catch (IOException e) {
      // unreadable report: as if it named nothing
    }
  }

  /** JaCoCo and Cobertura by their few attributes: no XML parser, so no DTD is ever fetched. */
  private static void xml(String text, Map<String, Set<Integer>> missed) {
    String pkg = "";
    String file = "";
    Matcher m = SOURCE.matcher(text);
    while (m.find()) {
      if (m.group(1) != null) {
        pkg = m.group(1);
      } else if (m.group(2) != null) {
        file = pkg.isEmpty() ? m.group(2) : pkg + "/" + m.group(2);
      } else if (m.group(3) != null) {
        file = m.group(3).replace('\\', '/');
      } else if (m.group(4) != null && m.group(6).equals("0") && !m.group(5).equals("0")) {
        add(missed, file, Integer.parseInt(m.group(4)));
      } else if (m.group(7) != null && m.group(8).equals("0")) {
        add(missed, file, Integer.parseInt(m.group(7)));
      }
    }
  }

  private static void add(Map<String, Set<Integer>> missed, String file, int line) {
    missed.computeIfAbsent(file, k -> new TreeSet<>()).add(line);
  }

  private static List<Path> reports(Path root) {
    List<Path> out = new ArrayList<>();
    try {
      Files.walkFileTree(root, Set.of(), 8, new SimpleFileVisitor<>() {
        @Override
        public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) {
          return !d.equals(root) && SKIP.contains(d.getFileName().toString()) ? FileVisitResult.SKIP_SUBTREE
              : FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
          if (REPORT.matcher(root.relativize(f).toString().replace('\\', '/')).matches()) {
            out.add(f);
          }
          return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path f, IOException e) {
          return FileVisitResult.CONTINUE;
        }
      });
    } catch (IOException e) {
      return List.of();
    }
    return out;
  }

  private static long modified(Path f) {
    try {
      return Files.getLastModifiedTime(f).toMillis();
    } catch (IOException e) {
      return 0; // deleted file
    }
  }
}
