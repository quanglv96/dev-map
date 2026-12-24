package com.devmap.graph;

import java.util.List;
import java.util.Set;

/**
 * What the clean gate (FR-231 → FR-235) measures in one source file: its functions with size, nesting and cognitive complexity, and its
 * types. Java through JavaParser; TypeScript, JavaScript, Python and Go through tree-sitter. Bodies are read, never stored.
 */
public record CodeShape(String lang, List<Fn> functions, List<Type> types, List<Field> fields) {

  /**
   * key: symbol plus parameter types, so an overload is its own function. annotations: on the function itself; accessor: get/set of a
   * field with a one-statement body; delegates: the whole body is one call to something else; unusedParams: never read in the body.
   */
  public record Fn(String symbol, String key, int line, int end, int complexity, int depth, List<String> params,
      List<String> unusedParams, Set<String> annotations, boolean isPublic, boolean accessor, boolean delegates, String signature) {

    public String name() {
      return symbol.substring(symbol.lastIndexOf('.') + 1);
    }

    /** Enclosing type, "" for a plain function. */
    public String owner() {
      return symbol.contains(".") ? symbol.substring(0, symbol.lastIndexOf('.')) : "";
    }

    public int lines() {
      return end - line + 1;
    }
  }

  /** kind: class | abstract | interface | enum | record; supers: extended and implemented type names. */
  public record Type(String kind, String name, int line, int end, Set<String> annotations, List<String> supers) {
  }

  /** A private field of a Java class and whether anything in the file mentions it besides its declaration. */
  public record Field(String symbol, int line, boolean used) {
  }

  public CodeShape {
    functions = List.copyOf(functions);
    types = List.copyOf(types);
    fields = List.copyOf(fields);
  }

  public static boolean supports(String path) {
    return path.endsWith(".java") || TreeSitterExtractor.forFile(path) != null;
  }

  /** null when the file is not source code or does not parse. */
  public static CodeShape of(String path, String text) {
    if (text == null || !supports(path)) {
      return null;
    }
    try {
      return path.endsWith(".java") ? JavaShape.of(text) : TreeSitterExtractor.forFile(path).shape(text);
    } catch (RuntimeException | LinkageError e) {
      return null;
    }
  }
}
