package com.devmap.graph;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Who calls a method, over files on disk rather than the index of the base branch: a ticket's new code calls its own new code. Matched
 * by name and number of arguments, so a doubtful case counts as called (never blocks a method that has a caller).
 */
public final class JavaCalls {

  private final Map<String, String> sources;
  private final Map<String, Optional<CompilationUnit>> parsed = new HashMap<>();

  /** sources: path → text of every main Java file of the repo. */
  public JavaCalls(Map<String, String> sources) {
    this.sources = sources;
  }

  /** ownFile/from/to: the method itself, where a recursive call does not count. */
  public boolean called(String name, int args, String ownFile, int from, int to) {
    return sources.keySet().stream().anyMatch(f -> f.equals(ownFile) ? calls(f, name, args, from, to) : calls(f, name, args, 0, 0));
  }

  /** The same without files of a set: does code outside the ticket's diff call it (FR-242)? */
  public boolean calledOutside(String name, int args, Set<String> diff) {
    return sources.keySet().stream().filter(f -> !diff.contains(f)).anyMatch(f -> calls(f, name, args, 0, 0));
  }

  private boolean calls(String file, String name, int args, int from, int to) {
    if (!sources.get(file).contains(name)) {
      return false;
    }
    CompilationUnit cu = parsed.computeIfAbsent(file, f -> {
      try {
        return JavaShape.parse(sources.get(f));
      } catch (RuntimeException e) {
        return Optional.empty();
      }
    }).orElse(null);
    if (cu == null) {
      return true; // cannot tell: not blocked
    }
    return cu.findFirst(MethodCallExpr.class, c -> c.getNameAsString().equals(name) && c.getArguments().size() == args
        && !inside(c, from, to)).isPresent()
        || cu.findFirst(MethodReferenceExpr.class, r -> r.getIdentifier().equals(name) && !inside(r, from, to)).isPresent()
        // SpEL and @MethodSource-style names: "@orders.canCancel(#id)"
        || cu.findFirst(StringLiteralExpr.class, l -> l.getValue().matches("(?s).*\\b" + Pattern.quote(name) + "\\b.*")
        && l.findAncestor(AnnotationExpr.class).isPresent()).isPresent();
  }

  private static boolean inside(Node n, int from, int to) {
    int line = n.getBegin().map(p -> p.line).orElse(0);
    return line >= from && line <= to;
  }
}
