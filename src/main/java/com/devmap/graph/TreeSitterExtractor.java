package com.devmap.graph;

import com.devmap.graph.FileIndex.Endpoint;
import com.devmap.graph.FileIndex.HttpCall;
import com.devmap.graph.FileIndex.Ref;
import com.devmap.graph.FileIndex.Symbol;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.treesitter.TSLanguage;
import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TreeSitterGo;
import org.treesitter.TreeSitterJavascript;
import org.treesitter.TreeSitterPython;
import org.treesitter.TreeSitterTypescript;

/**
 * TypeScript, JavaScript, Python and Go via tree-sitter: functions, classes, methods with their signatures, calls by
 * name, HTTP routes (Express/Fastify-style, FastAPI/Flask decorators, net/http and gin) and outgoing HTTP calls.
 */
// ponytail: route/client detection by common call shapes; NestJS decorators and dynamic URLs are left to the SA agent
class TreeSitterExtractor {

  private static final Set<String> VERBS = Set.of("get", "post", "put", "delete", "patch", "route", "handlefunc", "handle", "any");
  private static final Set<String> CLIENTS = Set.of("axios", "http", "https", "requests", "httpx", "session", "client",
      "fetch", "got", "superagent", "resty", "$http", "ky");
  private static final Pattern URL = Pattern.compile("^(https?)://([^/:\"'`]+)(?::\\d+)?(/[^\"'`]*)?$");

  private final String lang;
  private final TSLanguage language;

  private TreeSitterExtractor(String lang, TSLanguage language) {
    this.lang = lang;
    this.language = language;
  }

  /** null when the extension is not one of the tree-sitter languages. */
  static TreeSitterExtractor forFile(String path) {
    String p = path.toLowerCase(Locale.ROOT);
    if (p.endsWith(".ts") || p.endsWith(".tsx")) {
      return new TreeSitterExtractor("typescript", new TreeSitterTypescript());
    }
    if (p.endsWith(".js") || p.endsWith(".jsx") || p.endsWith(".mjs") || p.endsWith(".cjs")) {
      return new TreeSitterExtractor("javascript", new TreeSitterJavascript());
    }
    if (p.endsWith(".py")) {
      return new TreeSitterExtractor("python", new TreeSitterPython());
    }
    if (p.endsWith(".go")) {
      return new TreeSitterExtractor("go", new TreeSitterGo());
    }
    return null;
  }

  FileIndex extract(byte[] source) {
    TSParser parser = new TSParser();
    parser.setLanguage(language);
    String text = new String(source, StandardCharsets.UTF_8);
    FileIndex.Builder out = new FileIndex.Builder(lang);
    walk(parser.parseString(null, text).getRootNode(), source, null, null, out);
    return out.build();
  }

  /** owner = enclosing class/type name, fn = enclosing function symbol. */
  private void walk(TSNode node, byte[] src, String owner, String fn, FileIndex.Builder out) {
    String type = node.getType();
    String nextOwner = owner;
    String nextFn = fn;
    switch (type) {
      case "class_declaration", "abstract_class_declaration", "interface_declaration", "class_definition" -> {
        String name = text(node.getChildByFieldName("name"), src);
        if (!name.isEmpty()) {
          out.symbols.add(symbol(type.contains("interface") ? "interface" : "class", name, node, src));
          nextOwner = name;
        }
      }
      case "type_spec" -> {
        TSNode t = node.getChildByFieldName("type");
        if (!t.isNull() && (t.getType().equals("struct_type") || t.getType().equals("interface_type"))) {
          out.symbols.add(symbol(t.getType().startsWith("struct") ? "class" : "interface", text(node.getChildByFieldName("name"), src),
              node, src));
        }
      }
      case "function_declaration", "generator_function_declaration", "function_definition", "method_definition" -> {
        nextFn = qualify(owner, text(node.getChildByFieldName("name"), src));
        out.symbols.add(symbol(owner == null ? "function" : "method", nextFn, node, src));
      }
      case "method_declaration" -> {
        String receiver = text(node.getChildByFieldName("receiver"), src).replaceAll("[()*]", " ").trim().replaceAll(".*\\s", "");
        nextFn = qualify(receiver, text(node.getChildByFieldName("name"), src));
        out.symbols.add(symbol("method", nextFn, node, src));
      }
      case "variable_declarator" -> {
        TSNode value = node.getChildByFieldName("value");
        if (!value.isNull() && (value.getType().equals("arrow_function") || value.getType().equals("function_expression"))) {
          nextFn = qualify(owner, text(node.getChildByFieldName("name"), src));
          out.symbols.add(new Symbol("function", nextFn, signature(node, value.getChildByFieldName("body"), src),
              row(node), node.getEndPoint().getRow() + 1, doc(node.getParent(), src)));
        }
      }
      case "decorated_definition" -> decorators(node, src, owner, out);
      case "call_expression", "call" -> call(node, src, fn == null ? owner : fn, out);
      case "string", "template_string", "interpreted_string_literal", "raw_string_literal" -> {
        String s = unquote(text(node, src));
        if (URL.matcher(s).matches() && node.getParent() != null && !isCallArgument(node)) {
          out.httpCalls.add(urlCall(null, s, fn == null ? owner : fn));
        }
      }
      default -> {
      }
    }
    for (int i = 0; i < node.getNamedChildCount(); i++) {
      walk(node.getNamedChild(i), src, nextOwner, nextFn, out);
    }
  }

  /** app.get("/x", h) → endpoint; axios.post("http://svc/x") / requests.get(url) / fetch(url) → outgoing call. */
  private void call(TSNode node, byte[] src, String from, FileIndex.Builder out) {
    TSNode callee = node.getChildByFieldName("function");
    TSNode args = node.getChildByFieldName("arguments");
    if (callee.isNull()) {
      return;
    }
    String object = "";
    String method = text(callee, src);
    if (callee.getType().equals("member_expression") || callee.getType().equals("attribute")
        || callee.getType().equals("selector_expression")) {
      TSNode obj = callee.getChildByFieldName(callee.getType().equals("selector_expression") ? "operand" : "object");
      TSNode prop = callee.getChildByFieldName(switch (callee.getType()) {
        case "attribute" -> "attribute";
        case "selector_expression" -> "field";
        default -> "property";
      });
      object = text(obj, src);
      method = text(prop, src);
    }
    String verb = method.toLowerCase(Locale.ROOT);
    String first = args.isNull() || args.getNamedChildCount() == 0 ? "" : unquote(text(args.getNamedChild(0), src));
    boolean literal = !args.isNull() && args.getNamedChildCount() > 0 && args.getNamedChild(0).getType().contains("string");
    String objectName = object.replaceAll(".*[.]", "").toLowerCase(Locale.ROOT);
    boolean registration = verb.equals("handlefunc") || verb.equals("handle") || verb.equals("route");
    if (literal && !registration && (CLIENTS.contains(objectName) || object.isEmpty() && verb.equals("fetch"))) {
      if (first.startsWith("/") || URL.matcher(first).matches()) {
        out.httpCalls.add(urlCall(VERBS.contains(verb) && !verb.equals("route") ? verb.toUpperCase(Locale.ROOT) : null, first, from));
      }
    } else if (literal && !object.isEmpty() && VERBS.contains(verb) && first.startsWith("/") && args.getNamedChildCount() >= 2) {
      String handler = text(args.getNamedChild(args.getNamedChildCount() - 1), src);
      out.endpoints.add(new Endpoint(httpVerb(verb), first, handler.matches("[\\w.]+") ? handler : from, "code"));
    }
    if (from != null && method.matches("[A-Za-z_$][\\w$]*")) {
      out.refs.add(new Ref(from, method, "calls"));
    }
  }

  /** Python: @app.get("/x") / @router.post(...) / @app.route("/x", methods=["POST"]) on a function. */
  private void decorators(TSNode node, byte[] src, String owner, FileIndex.Builder out) {
    TSNode def = node.getChildByFieldName("definition");
    String fn = qualify(owner, text(def.getChildByFieldName("name"), src));
    for (int i = 0; i < node.getNamedChildCount(); i++) {
      TSNode d = node.getNamedChild(i);
      if (!d.getType().equals("decorator") || d.getNamedChildCount() == 0 || !d.getNamedChild(0).getType().equals("call")) {
        continue;
      }
      TSNode call = d.getNamedChild(0);
      TSNode callee = call.getChildByFieldName("function");
      TSNode args = call.getChildByFieldName("arguments");
      if (!callee.getType().equals("attribute") || args.isNull() || args.getNamedChildCount() == 0) {
        continue;
      }
      String verb = text(callee.getChildByFieldName("attribute"), src).toLowerCase(Locale.ROOT);
      String path = unquote(text(args.getNamedChild(0), src));
      if (VERBS.contains(verb) && path.startsWith("/")) {
        String methods = text(args, src);
        String flask = methods.contains("methods")
            ? methods.replaceAll("(?s).*methods\\s*=\\s*\\[\\s*['\"](\\w+).*", "$1").toUpperCase(Locale.ROOT) : "GET";
        String method = verb.equals("route") ? flask : httpVerb(verb);
        out.endpoints.add(new Endpoint(method, path, fn, "code"));
      }
    }
  }

  private static String httpVerb(String verb) {
    return switch (verb) {
      case "handlefunc", "handle", "any", "route" -> "ANY";
      default -> verb.toUpperCase(Locale.ROOT);
    };
  }

  private static boolean isCallArgument(TSNode node) {
    TSNode p = node.getParent();
    return p.getType().equals("arguments") || p.getType().equals("argument_list");
  }

  private static HttpCall urlCall(String method, String target, String from) {
    Matcher m = URL.matcher(target);
    return m.matches() ? new HttpCall(method, m.group(2), m.group(3) == null ? "" : m.group(3), from)
        : new HttpCall(method, null, target, from);
  }

  private Symbol symbol(String kind, String name, TSNode node, byte[] src) {
    return new Symbol(kind, name, signature(node, node.getChildByFieldName("body"), src), row(node), node.getEndPoint().getRow() + 1,
        doc(node, src));
  }

  /** FR-223: a Python docstring, else the comment right above the declaration (JSDoc, Go doc). */
  private static String doc(TSNode node, byte[] src) {
    TSNode body = node.getChildByFieldName("body");
    if (node.getType().endsWith("_definition") && !body.isNull() && body.getNamedChildCount() > 0
        && body.getNamedChild(0).getNamedChildCount() > 0 && body.getNamedChild(0).getNamedChild(0).getType().equals("string")) {
      return DocLine.of(unquote(text(body.getNamedChild(0).getNamedChild(0), src)));
    }
    TSNode top = node.getParent() != null && !node.getParent().isNull() && node.getParent().getType().equals("export_statement")
        ? node.getParent() : node;
    TSNode above = top.getPrevNamedSibling();
    if (above == null || above.isNull() || !above.getType().equals("comment") || row(top) - above.getEndPoint().getRow() > 2) {
      return null;
    }
    return DocLine.of(text(above, src).replaceAll("^/\\*+|\\*+/$|(?m)^\\s*(\\*|//)", " ").split("(?m)^\\s*@", 2)[0]
        .replaceAll("\\s+", " "));
  }

  /** Declaration text up to the body: the signature without the implementation. */
  private static String signature(TSNode node, TSNode body, byte[] src) {
    int end = body == null || body.isNull() ? node.getEndByte() : body.getStartByte();
    String s = new String(src, node.getStartByte(), Math.max(0, end - node.getStartByte()), StandardCharsets.UTF_8);
    s = s.replaceAll("\\s+", " ").replaceAll("(\\s*(=>|[:{=]))+\\s*$", "").trim();
    return s.length() > 240 ? s.substring(0, 240) + "…" : s;
  }

  private static String qualify(String owner, String name) {
    return owner == null || owner.isEmpty() ? name : owner + "." + name;
  }

  private static int row(TSNode n) {
    return n.getStartPoint().getRow() + 1;
  }

  private static String text(TSNode n, byte[] src) {
    return n == null || n.isNull() ? "" : new String(src, n.getStartByte(), n.getEndByte() - n.getStartByte(), StandardCharsets.UTF_8);
  }

  private static String unquote(String s) {
    return s.replaceAll("^[rbfu]*[\"'`]+|[\"'`]+$", "");
  }

  // ---------------------------------------------------------------- shape for the clean gate (FR-233)

  private static final Set<String> LOOPS = Set.of("for_statement", "for_in_statement", "while_statement", "do_statement",
      "switch_statement", "expression_switch_statement", "type_switch_statement", "select_statement", "match_statement", "catch_clause",
      "except_clause");
  private static final Set<String> FUNCTIONS = Set.of("function_declaration", "generator_function_declaration", "function_definition",
      "method_definition", "method_declaration");

  /** Complexity and nesting of the function being measured. */
  private static final class Counter {
    int complexity;
    int depth;
  }

  CodeShape shape(String text) {
    byte[] src = text.getBytes(StandardCharsets.UTF_8);
    TSParser parser = new TSParser();
    parser.setLanguage(language);
    List<CodeShape.Fn> functions = new ArrayList<>();
    List<CodeShape.Type> types = new ArrayList<>();
    TSNode root = parser.parseString(null, text).getRootNode();
    shape(root, src, "", functions, types);
    return new CodeShape(lang, functions, types, List.of());
  }

  private void shape(TSNode node, byte[] src, String owner, List<CodeShape.Fn> functions, List<CodeShape.Type> types) {
    String type = node.getType();
    String nextOwner = owner;
    TSNode value = type.equals("variable_declarator") ? node.getChildByFieldName("value") : null;
    boolean arrow = value != null && !value.isNull() && (value.getType().equals("arrow_function")
        || value.getType().equals("function_expression"));
    if (type.equals("class_declaration") || type.equals("abstract_class_declaration") || type.equals("class_definition")) {
      nextOwner = text(node.getChildByFieldName("name"), src);
      types.add(new CodeShape.Type("class", nextOwner, row(node), node.getEndPoint().getRow() + 1, Set.of(), List.of()));
    } else if (FUNCTIONS.contains(type) || arrow) {
      String receiver = type.equals("method_declaration") ? text(node.getChildByFieldName("receiver"), src).replaceAll("[()*]", " ").trim()
          .replaceAll(".*\\s", "") : owner;
      functions.add(function(node, arrow ? value : node, qualify(receiver, text(node.getChildByFieldName("name"), src)), src));
    }
    for (int i = 0; i < node.getNamedChildCount(); i++) {
      shape(node.getNamedChild(i), src, nextOwner, functions, types);
    }
  }

  private CodeShape.Fn function(TSNode node, TSNode fn, String symbol, byte[] src) {
    TSNode body = fn.getChildByFieldName("body");
    Counter c = new Counter();
    if (!body.isNull()) {
      measure(body, src, 0, 0, c);
    }
    List<String> params = new ArrayList<>();
    TSNode list = fn.getChildByFieldName("parameters");
    for (int i = 0; !list.isNull() && i < list.getNamedChildCount(); i++) {
      Matcher m = Pattern.compile("^[\\w$]+").matcher(text(list.getNamedChild(i), src).replaceFirst("^\\*+", ""));
      if (m.find() && !Set.of("self", "cls", "public", "private", "protected", "readonly").contains(m.group())) {
        params.add(m.group());
      }
    }
    String code = text(body, src);
    // a decorated function (@app.get, @Get()) or an exported one of a framework file is called from outside
    Set<String> marks = new java.util.TreeSet<>();
    TSNode parent = node.getParent();
    if (parent != null && !parent.isNull() && parent.getType().equals("decorated_definition")
        || node.getPrevNamedSibling() != null && !node.getPrevNamedSibling().isNull()
        && node.getPrevNamedSibling().getType().equals("decorator")) {
      marks.add("decorator");
    }
    String name = symbol.substring(symbol.lastIndexOf('.') + 1);
    return new CodeShape.Fn(symbol, symbol + "(" + params.size() + ")", row(node), node.getEndPoint().getRow() + 1, c.complexity, c.depth,
        params, params.stream().filter(p -> !p.startsWith("_") && !Pattern.compile("(?<![\\w$])" + Pattern.quote(p) + "(?![\\w$])")
            .matcher(code).find()).toList(), marks, !name.startsWith("_"), false, false, signature(node, body, src));
  }

  private static void measure(TSNode n, byte[] src, int nest, int level, Counter c) {
    String type = n.getType();
    if (type.equals("if_statement")) {
      measureIf(n, src, nest, level, c, false);
      return;
    }
    if (LOOPS.contains(type) || type.equals("ternary_expression") || type.equals("conditional_expression")) {
      c.complexity += 1 + nest;
      boolean ternary = !LOOPS.contains(type);
      c.depth = Math.max(c.depth, ternary ? level : level + 1);
      children(n, src, nest + 1, ternary ? level : level + 1, c);
      return;
    }
    if (type.equals("boolean_operator") || type.equals("binary_expression")) {
      String op = operator(n, src);
      TSNode parent = n.getParent();
      if (op.matches("&&|\\|\\||and|or") && !(parent.getType().equals(type) && operator(parent, src).equals(op))) {
        c.complexity++;
      }
    }
    boolean nested = type.equals("arrow_function") || type.equals("function_expression") || type.equals("func_literal")
        || type.equals("lambda") || FUNCTIONS.contains(type);
    children(n, src, nested ? nest + 1 : nest, level, c);
  }

  private static void measureIf(TSNode n, byte[] src, int nest, int level, Counter c, boolean elseIf) {
    c.complexity += elseIf ? 1 : 1 + nest;
    c.depth = Math.max(c.depth, level + 1);
    TSNode other = n.getChildByFieldName("alternative");
    for (int i = 0; i < n.getNamedChildCount(); i++) {
      TSNode child = n.getNamedChild(i);
      boolean alternative = child.getType().equals("else_clause") || child.getType().equals("elif_clause")
          || !other.isNull() && child.getStartByte() == other.getStartByte();
      if (!alternative) {
        measure(child, src, nest + 1, level + 1, c);
        continue;
      }
      TSNode inner = child.getType().equals("else_clause") && child.getNamedChildCount() > 0 ? child.getNamedChild(0) : child;
      if (inner.getType().equals("if_statement")) {
        measureIf(inner, src, nest, level, c, true);
      } else {
        c.complexity++;
        children(child, src, nest + 1, level + 1, c);
      }
    }
  }

  private static void children(TSNode n, byte[] src, int nest, int level, Counter c) {
    for (int i = 0; i < n.getNamedChildCount(); i++) {
      measure(n.getNamedChild(i), src, nest, level, c);
    }
  }

  private static String operator(TSNode n, byte[] src) {
    return text(n.getChildByFieldName("operator"), src);
  }
}
