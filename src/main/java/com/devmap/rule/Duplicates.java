package com.devmap.rule;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * FR-234: new code that repeats code already in the repo, like CPD: the same run of lines or of tokens, comments and layout ignored.
 * Only lines the ticket wrote are looked for; an old duplicate between two old files is never reported (NFR-16).
 */
final class Duplicates {

  /** Lines from..to of file repeat origin (file:line). */
  record Match(String file, int from, int to, String originFile, int originLine) {
  }

  /** The text units of one file (code lines or tokens) and the line each stands on. */
  private record Units(List<String> text, List<Integer> line) {
  }

  private record Pos(String file, int index) {
  }

  /** Strings are matched with possessive quantifiers: a plain (a|b)* recurses once per character and a long literal overflows the stack. */
  private static final Pattern TOKEN = Pattern.compile("\"(?:[^\"\\\\\\n]++|\\\\.)*+\"|'(?:[^'\\\\\\n]++|\\\\.)*+'"
      + "|[\\p{L}_$][\\w$]*|\\d[\\w.]*|\\S");
  private static final Pattern COMMENT = Pattern.compile(
      "\"(?:[^\"\\\\\\n]++|\\\\.)*+\"|'(?:[^'\\\\\\n]++|\\\\.)*+'|(/\\*.*?\\*/|//[^\\n]*)",
      Pattern.DOTALL);
  private static final Pattern HASH_COMMENT = Pattern.compile("\"(?:[^\"\\\\\\n]++|\\\\.)*+\"|'(?:[^'\\\\\\n]++|\\\\.)*+'|(#[^\\n]*)");
  private static final Pattern IMPORT = Pattern.compile("^(package|import|from|using|export \\* from)\\b.*");

  private Duplicates() {
  }

  /** sources: every source file of the repo as it is now; changed: file → lines the ticket wrote. 0 turns a threshold off. */
  static List<Match> find(Map<String, String> sources, Map<String, Set<Integer>> changed, int minLines, int minTokens) {
    List<Match> out = new ArrayList<>();
    if (minLines > 0) {
      out.addAll(find(units(sources, false), changed, minLines));
    }
    if (minTokens > 0) {
      out.addAll(find(units(sources, true), changed, minTokens));
    }
    return merge(out);
  }

  private static List<Match> find(Map<String, Units> all, Map<String, Set<Integer>> changed, int n) {
    Map<Long, List<Pos>> wanted = new HashMap<>();
    all.forEach((file, u) -> {
      Set<Integer> mine = changed.get(file);
      if (mine != null) {
        long[] h = windows(u, n);
        for (int i = 0; i < h.length; i++) {
          if (mine.containsAll(u.line().subList(i, i + n))) {
            wanted.computeIfAbsent(h[i], k -> new ArrayList<>()).add(new Pos(file, i));
          }
        }
      }
    });
    Map<Pos, Pos> origin = new HashMap<>();
    if (!wanted.isEmpty()) {
      all.forEach((file, u) -> {
        long[] h = windows(u, n);
        for (int j = 0; j < h.length; j++) {
          for (Pos p : wanted.getOrDefault(h[j], List.of())) {
            boolean self = p.file().equals(file) && Math.abs(p.index() - j) < n;
            // two new copies of each other: only the later one is the copy
            boolean later = changed.containsKey(file) && changed.get(file).containsAll(u.line().subList(j, j + n))
                && (file.compareTo(p.file()) > 0 || file.equals(p.file()) && j > p.index());
            if (!self && !later) {
              origin.putIfAbsent(p, new Pos(file, j));
            }
          }
        }
      });
    }
    List<Match> out = new ArrayList<>();
    origin.forEach((p, o) -> {
      List<Integer> line = all.get(p.file()).line();
      out.add(new Match(p.file(), line.get(p.index()), line.get(p.index() + n - 1), o.file(), all.get(o.file()).line().get(o.index())));
    });
    return out;
  }

  /** Overlapping windows of one file become one match, named after its first origin. */
  private static List<Match> merge(List<Match> found) {
    List<Match> sorted = new ArrayList<>(found);
    sorted.sort(Comparator.comparing(Match::file).thenComparingInt(Match::from).thenComparingInt(m -> -m.to()));
    List<Match> out = new ArrayList<>();
    for (Match m : sorted) {
      Match last = out.isEmpty() ? null : out.get(out.size() - 1);
      if (last != null && last.file().equals(m.file()) && m.from() <= last.to()) {
        out.set(out.size() - 1, new Match(last.file(), last.from(), Math.max(last.to(), m.to()), last.originFile(), last.originLine()));
      } else {
        out.add(m);
      }
    }
    return out;
  }

  /** Rolling hash of every run of n units. */
  private static long[] windows(Units u, int n) {
    int count = u.text().size() - n + 1;
    if (count <= 0) {
      return new long[0];
    }
    final long base = 1_000_003L;
    long top = 1;
    for (int i = 1; i < n; i++) {
      top *= base;
    }
    long[] out = new long[count];
    long h = 0;
    for (int i = 0; i < u.text().size(); i++) {
      if (i >= n) {
        h -= mix(u.text().get(i - n)) * top;
      }
      h = h * base + mix(u.text().get(i));
      if (i >= n - 1) {
        out[i - n + 1] = h;
      }
    }
    return out;
  }

  private static long mix(String s) {
    long h = 1125899906842597L;
    for (int i = 0; i < s.length(); i++) {
      h = 31 * h + s.charAt(i);
    }
    return h * 0x9E3779B97F4A7C15L;
  }

  private static Map<String, Units> units(Map<String, String> sources, boolean tokens) {
    Map<String, Units> out = new java.util.TreeMap<>();
    sources.forEach((file, text) -> {
      Units u = new Units(new ArrayList<>(), new ArrayList<>());
      String[] lines = withoutComments(file, text).split("\n", -1);
      for (int i = 0; i < lines.length; i++) {
        String line = lines[i].strip();
        if (line.isEmpty() || IMPORT.matcher(line).matches()) {
          continue;
        }
        if (tokens) {
          Matcher m = TOKEN.matcher(line);
          while (m.find()) {
            u.text().add(m.group());
            u.line().add(i + 1);
          }
        } else {
          u.text().add(line.replaceAll("\\s+", " "));
          u.line().add(i + 1);
        }
      }
      out.put(file, u);
    });
    return out;
  }

  /** Comments blanked, line numbers kept. */
  static String withoutComments(String file, String text) {
    Matcher m = (file.endsWith(".py") ? HASH_COMMENT : COMMENT).matcher(text.replace("\r\n", "\n"));
    return m.replaceAll(r -> r.group(1) == null ? Matcher.quoteReplacement(r.group()) : r.group(1).replaceAll("[^\\n]+", ""));
  }
}
