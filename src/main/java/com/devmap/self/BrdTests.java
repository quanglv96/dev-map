package com.devmap.self;

import com.devmap.rule.Brd;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.TextBlockLiteralExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** SD-11: the tests that carry a BRD code in their name or @DisplayName. Only what the test says of itself counts, no comment around it. */
final class BrdTests {

  /** key: as in {@link TestEvidence.Run}. off: disabled in the source (SELF-23). */
  record Test(String key, String title, String file, int line, boolean off, Set<String> codes) {
  }

  private static final Pattern JS = Pattern.compile("(?m)^\\s*(?:test|it)(\\.skip|\\.todo)?\\(\\s*([\"'`])((?:\\\\.|(?!\\2).)*)\\2"
      + "\\s*,\\s*(\\{[^}]*\\b(?:skip|todo)\\b[^}]*})?");
  private static final Pattern IN_NAME = Pattern.compile("(?i)(?<![a-z])(BR|SYNC|SD|SELF)_?(\\d{2,})(?!\\d)");

  private BrdTests() {
  }

  static List<Test> of(String file, String source) {
    return file.endsWith(".java") ? java(file, source) : js(file, source);
  }

  private static List<Test> js(String file, String source) {
    List<Test> out = new ArrayList<>();
    Matcher m = JS.matcher(source);
    while (m.find()) {
      String name = m.group(3).replaceAll("\\\\(.)", "$1");
      int line = (int) source.substring(0, m.start(3)).chars().filter(c -> c == '\n').count() + 1;
      out.add(new Test("js:" + name, name, file, line, m.group(1) != null || m.group(4) != null, codes(name, "")));
    }
    return out.stream().filter(t -> !t.codes().isEmpty()).toList();
  }

  private static List<Test> java(String file, String source) {
    CompilationUnit unit = new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        .parse(source).getResult().orElse(null);
    if (unit == null) {
      return List.of();
    }
    List<Test> out = new ArrayList<>();
    String pack = unit.getPackageDeclaration().map(p -> p.getNameAsString() + ".").orElse("");
    for (MethodDeclaration m : unit.findAll(MethodDeclaration.class)) {
      if (m.getAnnotations().stream().noneMatch(a -> a.getNameAsString().endsWith("Test") || a.getNameAsString().equals("TestFactory"))) {
        continue;
      }
      String title = m.getAnnotationByName("DisplayName").filter(a -> a instanceof SingleMemberAnnotationExpr)
          .map(a -> text(((SingleMemberAnnotationExpr) a).getMemberValue())).orElse("");
      Set<String> codes = codes(title, m.getNameAsString());
      if (codes.isEmpty()) {
        continue;
      }
      String cls = "";
      boolean off = off(m);
      for (var p = m.getParentNode(); p.isPresent(); p = p.get().getParentNode()) {
        if (p.get() instanceof ClassOrInterfaceDeclaration c) {
          cls = c.getNameAsString() + (cls.isEmpty() ? "" : "$" + cls);
          off |= off(c);
        }
      }
      out.add(new Test(pack + cls + "#" + m.getNameAsString(), title.isEmpty() ? m.getNameAsString() : title, file,
          m.getName().getBegin().map(b -> b.line).orElse(1), off, codes));
    }
    return out;
  }

  private static boolean off(NodeWithAnnotations<?> n) {
    return n.getAnnotations().stream().anyMatch(a -> a.getNameAsString().startsWith("Disabled"));
  }

  private static String text(Expression e) {
    return e instanceof StringLiteralExpr s ? s.asString() : e instanceof TextBlockLiteralExpr t ? t.asString()
        : e instanceof BinaryExpr b ? text(b.getLeft()) + text(b.getRight()) : "";
  }

  /** A range in a title claims nothing: only codes written out are tested by it. */
  private static Set<String> codes(String title, String method) {
    Set<String> out = new java.util.TreeSet<>();
    Matcher m = Brd.CODE.matcher(title);
    while (m.find()) {
      out.add(m.group());
    }
    Matcher n = IN_NAME.matcher(method);
    while (n.find()) {
      out.add(n.group(1).toUpperCase(java.util.Locale.ROOT) + "-" + n.group(2));
    }
    return out;
  }
}
