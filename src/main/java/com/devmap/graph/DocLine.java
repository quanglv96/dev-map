package com.devmap.graph;

/** One-line description of a symbol: the first sentence, at most 120 characters. */
final class DocLine {

  private DocLine() {
  }

  static String of(String text) {
    String s = text == null ? "" : text.strip().split("(?<=[.!?])\\s", 2)[0].strip();
    return s.isEmpty() ? null : s.length() <= 120 ? s : s.substring(0, 119) + "…";
  }
}
