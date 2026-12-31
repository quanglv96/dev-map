package com.devmap.rule;

import static org.assertj.core.api.Assertions.assertThat;

import com.devmap.SampleRepos;
import com.devmap.config.CleanCodeConfig;
import com.devmap.git.GitService;
import com.devmap.graph.CodeShape;
import com.devmap.rule.CleanGate.Report;
import com.devmap.rule.CleanGate.Violation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** AC-116 → AC-122 on samples/shop, whose LegacyReport carries 5 old violations nobody may be told about. */
class CleanGateTest {

  private static final String SRC = "src/main/java/com/shop/order/";

  @TempDir
  Path tmp;
  private final GitService git = new GitService();
  private Path repo;
  private String base;

  @BeforeEach
  void setUp() throws Exception {
    repo = SampleRepos.create(tmp).resolve("order-service");
    base = git.head(repo);
  }

  private void write(String file, String text) throws Exception {
    Files.createDirectories(repo.resolve(file).getParent());
    Files.writeString(repo.resolve(file), text);
  }

  private void replace(String file, String old, String now) throws Exception {
    String text = Files.readString(repo.resolve(file)).replace("\r\n", "\n");
    assertThat(text).contains(old);
    write(file, text.replace(old, now));
  }

  private Report check(String planned, String coverage) {
    return CleanGate.check(new CleanGate.Input(repo, git.changedLines(repo, base), f -> git.show(repo, base, f),
        CleanCodeConfig.DEFAULT.gate(), planned, coverage));
  }

  private Report check() {
    return check(null, "off");
  }

  private static List<String> found(Report r, String check) {
    return r.violations().stream().filter(v -> v.check().equals(check)).map(Violation::symbol).toList();
  }

  private void service(String method) throws Exception {
    replace(SRC + "service/OrderService.java", "  @Transactional\n", method + "\n  @Transactional\n");
  }

  @Test
  void oldViolationsAreNeverReported() throws Exception { // AC-122
    replace(SRC + "legacy/LegacyReport.java", "return 42;", "return 43;");
    assertThat(check().violations()).isEmpty();
    assertThat(CodeShape.of("L.java", Files.readString(repo.resolve(SRC + "legacy/LegacyReport.java"))).functions())
        .filteredOn(f -> f.name().equals("score")).singleElement().extracting(CodeShape.Fn::complexity).isEqualTo(20);
  }

  @Test
  void newMethodNobodyCallsIsBlockedButEntryPointsAreNot() throws Exception { // AC-117
    service("  public int lonely(int a) {\n    return a + 1;\n  }\n\n  public int used(int a) {\n    return a + 2;\n  }\n");
    write(SRC + "web/RefundController.java", "package com.shop.order.web;\n\nimport com.shop.order.service.OrderService;\n"
        + "import org.springframework.web.bind.annotation.GetMapping;\nimport org.springframework.web.bind.annotation.RestController;\n\n"
        + "@RestController\npublic class RefundController {\n  private final OrderService service;\n\n"
        + "  public RefundController(OrderService service) {\n    this.service = service;\n  }\n\n"
        + "  @GetMapping(\"/refunds\")\n  public int refunds() {\n    return service.used(1);\n  }\n}\n");
    write(SRC + "service/Nightly.java", "package com.shop.order.service;\n\nimport org.springframework.scheduling.annotation.Scheduled;\n"
        + "import org.springframework.stereotype.Component;\n\n@Component\npublic class Nightly {\n  private int runs;\n\n"
        + "  @Scheduled(cron = \"0 0 2 * * *\")\n  public void nightly() {\n    runs++;\n    System.out.println(runs);\n  }\n}\n");
    Report r = check();
    assertThat(found(r, CleanGate.UNUSED)).containsExactly("OrderService.lonely");
    assertThat(r.violations()).filteredOn(v -> v.check().equals(CleanGate.UNUSED)).allMatch(v -> v.level().equals("error"));
    assertThat(r.created()).extracting(CleanGate.Created::symbol).contains("RefundController", "OrderService.used", "Nightly.nightly");
  }

  @Test
  void createdOutsideThePlanIsReported() throws Exception { // AC-116, FR-230
    write(SRC + "service/Extra.java", "package com.shop.order.service;\n\npublic class Extra {\n  public static int one() {\n"
        + "    return 1;\n  }\n}\n");
    service("  public int total() {\n    return Extra.one() + total2();\n  }\n\n  private int total2() {\n    return 2;\n  }\n");
    assertThat(found(check("OrderService.total()", "off"), CleanGate.UNPLANNED))
        .containsExactlyInAnyOrder("Extra", "Extra.one", "OrderService.total2");
    // a planned class covers its methods; "total" does not cover "total2"
    assertThat(found(check("class Extra, total(), total2()", "off"), CleanGate.UNPLANNED)).isEmpty();
    assertThat(check().skipped()).anyMatch(x -> x.contains("Được tạo mới"));
  }

  @Test
  void complexityOfTouchedMethodsOnly() throws Exception { // AC-118
    String eight = "    if (a > 0) {\n      for (int i = 0; i < a; i++) {\n        if (i > 2) {\n          a--;\n        }\n      }\n"
        + "    }\n    if (a > 3) {\n      a++;\n    }\n    if (a > 4) {\n      a++;\n    }\n";
    write(SRC + "service/Calc.java", "package com.shop.order.service;\n\npublic class Calc {\n  public int calc(int a) {\n" + eight
        + "    return a;\n  }\n}\n");
    git.run(repo, "add", "-A");
    git.run(repo, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-qm", "calc");
    base = git.head(repo);
    replace(SRC + "service/Calc.java", "    return a;\n", eight + "    return a;\n");
    Report r = check();
    assertThat(r.violations()).filteredOn(v -> v.check().equals(CleanGate.COMPLEXITY)).singleElement()
        .satisfies(v -> assertThat(v.toString()).contains("[complexity]", "8 → 16", "Calc.calc"));
    assertThat(r.complexity()).isEqualTo(8);
  }

  @Test
  void copiedLinesNameTheirOrigin() throws Exception { // AC-119
    write(SRC + "service/Printer.java", "package com.shop.order.service;\n\nimport java.util.List;\n\npublic class Printer {\n"
        + "  static String print(List<String> rows) {\n    // copied\n    StringBuilder sb = new StringBuilder();\n"
        + "    sb.append(\"== report ==\\n\");\n    int n = 0;\n    for (String row : rows) {\n      n++;\n      sb.append(n);\n"
        + "      sb.append(\": \");\n      sb.append(row.trim());\n      sb.append('\\n');\n    }\n    sb.append(\"rows: \").append(n);\n"
        + "    return sb.toString();\n  }\n}\n");
    assertThat(check().violations()).filteredOn(v -> v.check().equals(CleanGate.DUPLICATE)).singleElement()
        .satisfies(v -> assertThat(v.message()).contains("legacy/LegacyReport.java:"));
  }

  @Test
  void needlessAbstractionIsAWarning() throws Exception { // AC-120
    write(SRC + "service/Pricer.java", "package com.shop.order.service;\n\npublic interface Pricer {\n  int price(int a);\n}\n");
    write(SRC + "service/FlatPricer.java", "package com.shop.order.service;\n\npublic class FlatPricer implements Pricer {\n"
        + "  @Override\n  public int price(int a) {\n    return a * 2;\n  }\n}\n");
    service("  private int limit(int max, String future) {\n    return max + new FlatPricer().price(limit(max, future));\n  }\n");
    replace("src/main/resources/application.yml", "spring:", "refund:\n  max-days: 7\nspring:");
    Report r = check();
    assertThat(found(r, CleanGate.ABSTRACTION)).contains("Pricer", "refund.max-days");
    assertThat(r.violations()).filteredOn(v -> v.check().equals(CleanGate.ABSTRACTION)).allMatch(v -> v.level().equals("warn"));
    service("  private int cap(int max, String locale) {\n    return max;\n  }\n");
    assertThat(check().violations()).anyMatch(v -> v.symbol().equals("OrderService.cap") && v.message().contains("\"locale\""));
  }

  @Test
  void controllerCallingRepositoryIsBlockedOnNewLinesOnly() throws Exception { // AC-121
    write(SRC + "web/BadController.java", "package com.shop.order.web;\n\nimport com.shop.order.repository.OrderRepository;\n"
        + "import org.springframework.web.bind.annotation.GetMapping;\nimport org.springframework.web.bind.annotation.RestController;\n\n"
        + "@RestController\npublic class BadController {\n  private final OrderRepository orders;\n\n"
        + "  public BadController(OrderRepository orders) {\n    this.orders = orders;\n  }\n\n  @GetMapping(\"/n\")\n"
        + "  public long n() {\n    return orders.count();\n  }\n}\n");
    List<Violation> l = check().violations().stream().filter(v -> v.check().equals(CleanGate.LAYERING)).toList();
    assertThat(l).isNotEmpty().allMatch(v -> v.file().endsWith("BadController.java") && v.level().equals("error"));
  }

  @Test
  void uncoveredNewLinesComeFromAFreshReport() throws Exception { // FR-237
    service("  public int plus(int a) {\n    return a + 1;\n  }\n");
    assertThat(check(null, "warn").skipped()).anyMatch(x -> x.contains("coverage"));
    String file = SRC + "service/OrderService.java";
    int line = List.of(Files.readString(repo.resolve(file)).split("\n")).indexOf("    return a + 1;") + 1;
    write("target/site/jacoco/jacoco.xml", "<report name=\"x\"><package name=\"com/shop/order/service\">"
        + "<sourcefile name=\"OrderService.java\">"
        + "<line nr=\"" + line + "\" mi=\"3\" ci=\"0\" mb=\"0\" cb=\"0\"/>"
        + "<line nr=\"2\" mi=\"3\" ci=\"0\"/></sourcefile></package></report>");
    Files.setLastModifiedTime(repo.resolve("target/site/jacoco/jacoco.xml"), FileTime.fromMillis(System.currentTimeMillis() + 5000));
    assertThat(check(null, "error").violations()).filteredOn(v -> v.check().equals(CleanGate.COVERAGE)).singleElement()
        .satisfies(v -> assertThat(v.toString()).contains(":" + line + ": error", "1 dòng mới"));
  }

  @Test
  void repoOwnLintLimitWins() throws Exception {
    write("checkstyle.xml", "<module name=\"Checker\"><module name=\"MethodLength\"/></module>");
    StringBuilder body = new StringBuilder();
    for (int i = 0; i < 70; i++) {
      body.append("    System.out.println(").append(i * 7).append(" + \"").append((char) ('a' + i % 26)).append(i).append("\");\n");
    }
    service("  @Deprecated\n  void longOne() {\n" + body + "  }\n");
    assertThat(found(check(), CleanGate.COMPLEXITY)).isEmpty();
    Files.delete(repo.resolve("checkstyle.xml"));
    assertThat(found(check(), CleanGate.COMPLEXITY)).containsExactly("OrderService.longOne");
  }

  @Test
  void otherLanguagesAreMeasured() {
    CodeShape ts = CodeShape.of("a.ts", "export function f(a: number, b: string) {\n  if (a > 1 && a < 5) {\n    for (const x of [1]) {\n"
        + "      a += x;\n    }\n  } else {\n    a = 0;\n  }\n  return a;\n}\nconst g = (z: number) => z ? 1 : 2;\n");
    assertThat(ts.functions()).extracting(CodeShape.Fn::symbol).containsExactly("f", "g");
    assertThat(ts.functions().get(0).complexity()).isEqualTo(5);
    assertThat(ts.functions().get(0).depth()).isEqualTo(2);
    assertThat(ts.functions().get(0).unusedParams()).containsExactly("b");
    CodeShape py = CodeShape.of("a.py", "class A:\n    def f(self, a, b):\n        if a:\n            return 1\n        elif b and a:\n"
        + "            return 2\n        return 3\n\ndef g():\n    pass\n");
    assertThat(py.functions()).extracting(CodeShape.Fn::symbol).containsExactly("A.f", "g");
    assertThat(py.functions().get(0).complexity()).isEqualTo(3);
    CodeShape go = CodeShape.of("a.go", "package a\nfunc (s *Srv) Do(n int) int {\n\tfor i := 0; i < n; i++ {\n\t\tif i > 1 {\n"
        + "\t\t\treturn i\n\t\t}\n\t}\n\treturn 0\n}\n");
    assertThat(go.functions()).singleElement().satisfies(f -> {
      assertThat(f.symbol()).isEqualTo("Srv.Do");
      assertThat(f.complexity()).isEqualTo(3);
    });
  }

  @Test
  void longStringOnOneLineDoesNotOverflow() throws Exception { // the gate answered HTTP 500 (StackOverflowError) on 30/12/2026
    String longText = "x".repeat(200_000);
    write(SRC + "service/Data.java", "package com.shop.order.service;\n\npublic class Data {\n  static final String D = \"" + longText
        + "\"; // note\n}\n");
    assertThat(check().created()).extracting(CleanGate.Created::symbol).contains("Data");
    assertThat(Duplicates.withoutComments("a.java", "a = \"" + longText + "\\\" // kept\"; // gone")).endsWith("// kept\"; ");
    assertThat(Duplicates.withoutComments("a.py", "a = '" + longText + "' # gone")).endsWith("' ");
    assertThat(Duplicates.withoutComments("a.java", "a = \"open " + longText + " // gone")).endsWith("x ");
  }

  @Test
  void bigDiffStaysFarUnderAMinute() throws Exception { // NFR-18
    StringBuilder body = new StringBuilder("package com.shop.order.service;\n\npublic class Big {\n");
    for (int i = 0; i < 120; i++) {
      body.append("  static int m").append(i).append("(int a) {\n    return a * ").append(i).append(";\n  }\n");
    }
    write(SRC + "service/Big.java", body + "}\n");
    long t0 = System.currentTimeMillis();
    assertThat(check().created()).hasSize(121);
    assertThat(System.currentTimeMillis() - t0).isLessThan(20_000);
  }
}
