package com.devmap.graph;

import com.devmap.config.CleanCodeConfig;
import com.devmap.graph.FileIndex.Symbol;
import com.devmap.rule.Glob;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * FR-223 → FR-226: what a repo already offers. Derived from the signature index (rebuilt from it after each incremental update, no file
 * is read again), so it follows git diff like the index does. No LLM.
 */
public final class Utilities {

  /** graph/&lt;repo&gt;/utilities.json. callers: calls from other files; doc: first Javadoc/docstring line, may be null. */
  public record Utility(String symbol, String signature, String file, int line, String doc, int callers) {
    @Override
    public String toString() {
      return signature + (doc == null ? "" : " – " + doc);
    }
  }

  /** A function that looks like the one asked for; score 0..1. */
  public record Similar(String repo, Utility utility, double score) {
    @Override
    public String toString() {
      return "`" + utility.signature() + "` tại " + repo + ":" + utility.file() + ":" + utility.line() + " (`" + utility.symbol() + "`)"
          + (utility.doc() == null ? "" : " – " + utility.doc());
    }
  }

  private static final int MAX_SIMILAR = 5;
  private static final double MIN_SCORE = 0.45;
  /** Words that say nothing about what a function is for. */
  private static final Set<String> STOP = Set.of("get", "set", "is", "has", "to", "of", "the", "by", "for", "with", "do", "handle", "and",
      "find", "create", "new", "from", "in", "on", "a", "cho", "theo", "va", "cua", "mot", "ham");
  private static final Pattern PARAMS = Pattern.compile("\\(([^()]*(?:\\([^()]*\\)[^()]*)*)\\)");

  private Utilities() {
  }

  /** Every callable symbol of the repo with its number of callers in other files. */
  static List<Utility> functions(RepoIndex index) {
    Map<String, Set<String>> callers = callers(index);
    List<Utility> out = new ArrayList<>();
    index.files().forEach((file, idx) -> idx.symbols().stream().filter(Utilities::callable)
        .forEach(s -> out.add(new Utility(s.name(), s.signature(), file, s.line(), s.doc(),
            (int) callers.getOrDefault(key(idx.lang(), s.name()), Set.of()).stream().filter(f -> !f.equals(file)).count()))));
    return out;
  }

  /** FR-224: under a shared path, or in a class (file) called from at least min files of other packages. */
  static List<Utility> shared(RepoIndex index, CleanCodeConfig.Utilities cfg) {
    Map<String, Set<String>> callers = callers(index);
    Map<String, Set<String>> outside = new HashMap<>(); // class or file → calling files in other folders
    index.files().forEach((file, idx) -> idx.symbols().stream().filter(Utilities::callable).forEach(s -> callers
        .getOrDefault(key(idx.lang(), s.name()), Set.of()).stream().filter(f -> !folder(f).equals(folder(file)))
        .forEach(f -> outside.computeIfAbsent(file + "#" + owner(s.name()), k -> new TreeSet<>()).add(f))));
    return functions(index).stream()
        .filter(u -> !Glob.any(cfg.excludePaths(), u.file()))
        .filter(u -> Glob.any(cfg.sharedPaths(), "/" + u.file())
            || outside.getOrDefault(u.file() + "#" + owner(u.symbol()), Set.of()).size() >= cfg.minCallersToBeShared())
        .sorted(Comparator.comparingInt((Utility u) -> -u.callers()).thenComparing(Utility::symbol).thenComparing(Utility::signature))
        .toList();
  }

  /** FR-226: at most 5, best first; own: symbols the caller is writing now, never suggested to itself. */
  static List<Similar> similar(String repo, List<Utility> all, String name, String signature, String description, Set<String> own) {
    Set<String> words = words(name.substring(name.lastIndexOf('.') + 1));
    Set<String> about = words(description == null ? "" : description);
    about.addAll(words);
    List<String> params = signature == null ? List.of() : params(signature);
    String returns = signature == null ? "" : returns(signature, name);
    List<Similar> out = new ArrayList<>();
    for (Utility u : all) {
      if (own.contains(u.symbol())) {
        continue;
      }
      Set<String> theirs = words(u.symbol().substring(u.symbol().lastIndexOf('.') + 1));
      double byName = overlap(words, theirs);
      Set<String> theirAbout = words(owner(u.symbol()) + " " + (u.doc() == null ? "" : u.doc()));
      theirAbout.addAll(theirs);
      long shared = about.stream().filter(theirAbout::contains).count();
      double byText = about.isEmpty() ? 0 : (double) shared / about.size();
      if (byName == 0 && shared < 2) {
        continue; // same types alone do not make two functions alike
      }
      double score = signature == null || signature.isBlank() ? 0.7 * byName + 0.3 * byText
          : 0.5 * byName + 0.15 * byText + 0.2 * types(params, params(u.signature()))
              + 0.15 * (returns.equals(returns(u.signature(), u.symbol())) ? 1 : 0);
      if (score >= MIN_SCORE) {
        out.add(new Similar(repo, u, score));
      }
    }
    out.sort(Comparator.comparingDouble(Similar::score).reversed().thenComparing(s -> s.utility().symbol()));
    return out.subList(0, Math.min(MAX_SIMILAR, out.size()));
  }

  private static boolean callable(Symbol s) {
    return (s.kind().equals("method") || s.kind().equals("function")) && !s.signature().startsWith("private ")
        && !s.name().substring(s.name().lastIndexOf('.') + 1).startsWith("_");
  }

  /** Called symbol → files calling it. Java refs name the type ("MoneyUtils.round"), other languages only the function. */
  private static Map<String, Set<String>> callers(RepoIndex index) {
    Map<String, Set<String>> out = new HashMap<>();
    index.files().forEach((file, idx) -> idx.refs().stream().filter(r -> r.type().equals("calls"))
        .forEach(r -> out.computeIfAbsent(key(idx.lang(), r.to()), k -> new TreeSet<>()).add(file)));
    return out;
  }

  private static String key(String lang, String symbol) {
    return "java".equals(lang) ? symbol : symbol.substring(symbol.lastIndexOf('.') + 1);
  }

  private static String owner(String symbol) {
    return symbol.contains(".") ? symbol.substring(0, symbol.lastIndexOf('.')) : "";
  }

  private static String folder(String file) {
    return file.contains("/") ? file.substring(0, file.lastIndexOf('/')) : "";
  }

  /** camelCase, snake_case and plain text → lowercase words without diacritics and stop words. */
  static Set<String> words(String text) {
    Set<String> all = new LinkedHashSet<>(Arrays.stream(com.devmap.ticket.DocFormat.fold(
        text.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replaceAll("([A-Z]+)([A-Z][a-z])", "$1 $2")).split("[^a-z0-9]+"))
        .filter(w -> w.length() > 1).toList());
    Set<String> kept = new LinkedHashSet<>(all);
    kept.removeAll(STOP);
    return kept.isEmpty() ? all : kept;
  }

  private static double overlap(Set<String> a, Set<String> b) {
    Set<String> union = new LinkedHashSet<>(a);
    union.addAll(b);
    return union.isEmpty() ? 0 : (double) a.stream().filter(b::contains).count() / union.size();
  }

  private static double types(List<String> a, List<String> b) {
    if (a.isEmpty() && b.isEmpty()) {
      return 1;
    }
    List<String> left = new ArrayList<>(b);
    long same = a.stream().filter(left::remove).count();
    return (double) same / Math.max(a.size(), b.size());
  }

  /** Parameter types: "BigDecimal amount" and "BigDecimal" → bigdecimal, "amount: number" → number, a bare Python name → "?". */
  private static List<String> params(String signature) {
    Matcher m = PARAMS.matcher(signature);
    if (!m.find() || m.group(1).isBlank()) {
      return List.of();
    }
    List<String> out = new ArrayList<>();
    int depth = 0;
    StringBuilder cur = new StringBuilder();
    for (char c : (m.group(1) + ",").toCharArray()) {
      depth += c == '<' || c == '[' || c == '(' ? 1 : c == '>' || c == ']' || c == ')' ? -1 : 0;
      if (c == ',' && depth <= 0) {
        if (!cur.toString().isBlank()) {
          out.add(type(cur.toString()));
        }
        cur.setLength(0);
      } else {
        cur.append(c);
      }
    }
    return out;
  }

  private static String type(String param) {
    String p = param.strip().replaceAll("^(final|@\\w+)\\s+", "").toLowerCase(Locale.ROOT);
    if (p.contains(":")) {
      return p.substring(p.indexOf(':') + 1).strip().replaceAll("\\s*=.*", "");
    }
    int cut = p.lastIndexOf(' ');
    return cut > 0 ? p.substring(0, cut).strip() : Character.isUpperCase(param.strip().charAt(0)) || param.contains("<") ? p : "?";
  }

  /** Java: the word before the name; TS/Python: what follows the parameters. */
  private static String returns(String signature, String symbol) {
    String fn = symbol.substring(symbol.lastIndexOf('.') + 1);
    Matcher java = Pattern.compile("([\\w<>\\[\\],.? ]+?)\\s+" + Pattern.quote(fn) + "\\s*\\(").matcher(signature);
    int close = signature.lastIndexOf(')');
    String after = close < 0 ? "" : signature.substring(close + 1).replaceAll("^\\s*(:|->)?\\s*|\\s*throws.*$", "").strip();
    if (!after.isEmpty()) {
      return after.toLowerCase(Locale.ROOT);
    }
    return java.find() ? java.group(1).replaceAll("\\b(public|protected|private|static|final|async|function|export|def|func)\\b", "")
        .strip().toLowerCase(Locale.ROOT) : "";
  }
}
