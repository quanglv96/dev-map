package com.devmap.graph;

import com.devmap.graph.CodeShape.Field;
import com.devmap.graph.CodeShape.Fn;
import com.devmap.graph.CodeShape.Type;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.ConditionalExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.expr.SwitchExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.BreakStmt;
import com.github.javaparser.ast.stmt.CatchClause;
import com.github.javaparser.ast.stmt.ContinueStmt;
import com.github.javaparser.ast.stmt.DoStmt;
import com.github.javaparser.ast.stmt.ForEachStmt;
import com.github.javaparser.ast.stmt.ForStmt;
import com.github.javaparser.ast.stmt.IfStmt;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.ast.stmt.SwitchStmt;
import com.github.javaparser.ast.stmt.WhileStmt;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/** CodeShape of a Java file. Cognitive complexity follows the SonarSource definition (structure +1 and +nesting, operator runs +1). */
final class JavaShape {

  private int complexity;
  private int depth;

  private JavaShape() {
  }

  static Optional<CompilationUnit> parse(String text) {
    return new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)).parse(text).getResult();
  }

  static CodeShape of(String text) {
    CompilationUnit cu = parse(text).orElse(null);
    if (cu == null) {
      return null;
    }
    List<Fn> functions = new ArrayList<>();
    List<Type> types = new ArrayList<>();
    List<Field> fields = new ArrayList<>();
    for (TypeDeclaration<?> t : cu.findAll(TypeDeclaration.class)) {
      types.add(new Type(kind(t), t.getNameAsString(), t.getBegin().orElseThrow().line, t.getEnd().orElseThrow().line, annotations(t),
          supers(t)));
      Set<String> names = new HashSet<>();
      for (FieldDeclaration f : t.getFields()) {
        f.getVariables().forEach(v -> names.add(v.getNameAsString().toLowerCase(Locale.ROOT)));
        if (f.isPrivate() && f.getAnnotations().stream().noneMatch(a -> !a.getNameAsString().equals("Value"))) {
          f.getVariables().forEach(v -> fields.add(new Field(t.getNameAsString() + "." + v.getNameAsString(),
              v.getBegin().orElseThrow().line,
              cu.findAll(SimpleName.class, n -> n.getIdentifier().equals(v.getNameAsString())).size() > 1)));
        }
      }
      for (MethodDeclaration m : t.getMethods()) {
        functions.add(function(t, m, names));
      }
    }
    return new CodeShape("java", functions, types, fields);
  }

  private static Fn function(TypeDeclaration<?> t, MethodDeclaration m, Set<String> fields) {
    String symbol = t.getNameAsString() + "." + m.getNameAsString();
    JavaShape s = new JavaShape();
    BlockStmt body = m.getBody().orElse(null);
    Set<String> used = new HashSet<>();
    if (body != null) {
      body.getChildNodes().forEach(n -> s.visit(n, 0, 0));
      if (body.findFirst(MethodCallExpr.class, c -> c.getScope().isEmpty() && c.getNameAsString().equals(m.getNameAsString())
          && c.getArguments().size() == m.getParameters().size()).isPresent()) {
        s.complexity++;
      }
      body.findAll(SimpleName.class).forEach(n -> used.add(n.getIdentifier()));
    }
    List<String> params = m.getParameters().stream().map(Parameter::getNameAsString).toList();
    boolean isInterface = t instanceof ClassOrInterfaceDeclaration c && c.isInterface();
    return new Fn(symbol, symbol + "(" + String.join(",", m.getParameters().stream().map(p -> p.getType().asString()).toList()) + ")",
        m.getBegin().orElseThrow().line, m.getEnd().orElseThrow().line, s.complexity, s.depth, params,
        body == null ? List.of() : params.stream().filter(p -> !used.contains(p)).toList(), annotations(m), m.isPublic() || isInterface,
        accessor(m, body, fields), delegates(body), m.getDeclarationAsString(true, true, true));
  }

  private static boolean accessor(MethodDeclaration m, BlockStmt body, Set<String> fields) {
    String n = m.getNameAsString();
    String field = n.replaceFirst("^(get|set|is)(?=[A-Z])", "").toLowerCase(Locale.ROOT);
    return body != null && body.getStatements().size() <= 1 && fields.contains(field) && !n.toLowerCase(Locale.ROOT).equals(field)
        && m.getParameters().size() <= 1;
  }

  /** "return other.call(...);" or "other.call(...);" and nothing else. */
  private static boolean delegates(BlockStmt body) {
    if (body == null || body.getStatements().size() != 1) {
      return false;
    }
    Statement only = body.getStatement(0);
    Expression e = only.isReturnStmt() ? only.asReturnStmt().getExpression().orElse(null)
        : only.isExpressionStmt() ? only.asExpressionStmt().getExpression() : null;
    return e != null && e.isMethodCallExpr() && e.asMethodCallExpr().getScope().filter(s -> s.isNameExpr() || s.isFieldAccessExpr())
        .isPresent();
  }

  private void visit(Node n, int nest, int level) {
    if (n instanceof IfStmt i) {
      ifStmt(i, nest, level, false);
    } else if (n instanceof ForStmt || n instanceof ForEachStmt || n instanceof WhileStmt || n instanceof DoStmt
        || n instanceof SwitchStmt || n instanceof SwitchExpr || n instanceof CatchClause) {
      structure(nest, level);
      n.getChildNodes().forEach(c -> visit(c, nest + 1, level + 1));
    } else if (n instanceof ConditionalExpr c) {
      complexity += 1 + nest;
      n.getChildNodes().forEach(x -> visit(x, x == c.getCondition() ? nest : nest + 1, level));
    } else if (n instanceof LambdaExpr || n instanceof TypeDeclaration) {
      n.getChildNodes().forEach(c -> visit(c, nest + 1, level));
    } else {
      if (n instanceof BinaryExpr b && logical(b) && !(b.getParentNode().orElse(null) instanceof BinaryExpr p
          && p.getOperator() == b.getOperator())) {
        complexity++; // one per run of the same operator
      }
      if (n instanceof BreakStmt b && b.getLabel().isPresent() || n instanceof ContinueStmt c && c.getLabel().isPresent()) {
        complexity++;
      }
      n.getChildNodes().forEach(c -> visit(c, nest, level));
    }
  }

  private void ifStmt(IfStmt i, int nest, int level, boolean elseIf) {
    if (elseIf) {
      complexity++;
    } else {
      structure(nest, level);
    }
    visit(i.getCondition(), nest, level);
    visit(i.getThenStmt(), nest + 1, level + 1);
    i.getElseStmt().ifPresent(e -> {
      if (e instanceof IfStmt next) {
        ifStmt(next, nest, level, true);
      } else {
        complexity++;
        visit(e, nest + 1, level + 1);
      }
    });
  }

  private void structure(int nest, int level) {
    complexity += 1 + nest;
    depth = Math.max(depth, level + 1);
  }

  private static boolean logical(BinaryExpr b) {
    return b.getOperator() == BinaryExpr.Operator.AND || b.getOperator() == BinaryExpr.Operator.OR;
  }

  private static String kind(TypeDeclaration<?> t) {
    if (t instanceof ClassOrInterfaceDeclaration c) {
      return c.isInterface() ? "interface" : c.isAbstract() ? "abstract" : "class";
    }
    return t.isEnumDeclaration() ? "enum" : t.isRecordDeclaration() ? "record" : "annotation";
  }

  private static List<String> supers(TypeDeclaration<?> t) {
    List<String> out = new ArrayList<>();
    if (t instanceof ClassOrInterfaceDeclaration c) {
      c.getExtendedTypes().forEach(x -> out.add(x.getNameAsString()));
      c.getImplementedTypes().forEach(x -> out.add(x.getNameAsString()));
    } else if (t.isEnumDeclaration()) {
      t.asEnumDeclaration().getImplementedTypes().forEach(x -> out.add(x.getNameAsString()));
    } else if (t.isRecordDeclaration()) {
      t.asRecordDeclaration().getImplementedTypes().forEach(x -> out.add(x.getNameAsString()));
    }
    return out;
  }

  private static Set<String> annotations(NodeWithAnnotations<?> n) {
    Set<String> out = new TreeSet<>();
    n.getAnnotations().forEach(a -> out.add(a.getName().getIdentifier()));
    return out;
  }
}
