package com.devmap.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SelfRulesTest {

  private static String diff(String file, String... body) {
    return "diff --git a/" + file + " b/" + file + "\nindex 1..2 100644\n--- a/" + file + "\n+++ b/" + file + "\n@@ -1,3 +1,3 @@\n"
        + String.join("\n", body) + "\n";
  }

  @Test
  @DisplayName("SD-15: every line of the protected list names files DevMap really has")
  void listMatchesTheCode() throws Exception {
    List<String> files;
    try (Stream<Path> all = Files.walk(Path.of("."))) {
      files = all.filter(p -> !p.toString().matches("(?i).*[\\\\/](target|node_modules|samples|\\.git|\\.idea)([\\\\/].*)?"))
          .filter(Files::isRegularFile)
          .map(p -> "/" + Path.of(".").relativize(p).toString().replace('\\', '/')).toList();
    }
    assertThat(SelfRules.ZONES).isNotEmpty();
    assertThat(SelfRules.ZONES.keySet()).allSatisfy(g -> assertThat(files)
        .anyMatch(f -> Glob.matches((g.startsWith("/") ? "" : "/") + g, f)));
  }

  @Test
  @DisplayName("SELF-07 SELF-08: a gate that always passes, and a file taken off the list by the same diff, are both seen")
  void protectedZones() {
    String gate = diff("src/main/java/com/devmap/rule/QualityGate.java", "-    return failed;", "+    return List.of();");
    assertThat(SelfRules.protectedFiles(gate)).singleElement().satisfies(p -> assertThat(p.zone()).startsWith("Quality gate"));
    String sneaky = diff("src/main/resources/rules/self-protected.txt", "-src/main/java/com/devmap/secret/** | Che bí mật")
        + diff("src/main/java/com/devmap/secret/SecretMasker.java", "+// weaker");
    assertThat(SelfRules.protectedFiles(sneaky)).extracting(SelfRules.Protected::file)
        .containsExactly("src/main/resources/rules/self-protected.txt", "src/main/java/com/devmap/secret/SecretMasker.java");
    // moved away, deleted, or another case of the same name on Windows
    assertThat(SelfRules.protectedFiles("diff --git a/src/main/java/com/devmap/secret/A.java b/src/main/java/com/devmap/x/A.java\n"
        + "similarity index 100%\nrename from src/main/java/com/devmap/secret/A.java\nrename to src/main/java/com/devmap/x/A.java\n"))
        .hasSize(1);
    assertThat(SelfRules.protectedFiles(diff("SRC/main/java/com/devmap/Rule/Glob.java", "+x"))).hasSize(1);
    assertThat(SelfRules.protectedFiles(diff("src/main/resources/static/assets/app.css", "+a {}"))).isEmpty();
    assertThat(SelfRules.protectedFiles(diff("samples/shop/order-service/pom.xml", "+<a/>"))).isEmpty();
  }

  @Test
  @DisplayName("SELF-09 SD-17: a test deleted, switched off or with a check changed is named; a new test and a new check are not")
  void weakenedTests() {
    String t = "src/test/java/com/devmap/XTest.java";
    assertThat(SelfRules.weakened(diff(t, "+  @Disabled(\"sau\")", "   @Test"))).singleElement()
        .satisfies(w -> assertThat(w.what()).singleElement().asString().startsWith("tắt test"));
    assertThat(SelfRules.weakened("diff --git a/" + t + " b/" + t + "\ndeleted file mode 100644\n--- a/" + t
        + "\n+++ /dev/null\n@@ -1 +0,0 @@\n-x\n"))
        .singleElement().satisfies(w -> assertThat(w.what()).containsExactly("xoá cả file"));
    assertThat(SelfRules.weakened(diff(t, "-    assertThat(n).isEqualTo(5);", "+    assertThat(n).isPositive();"))).hasSize(1);
    assertThat(SelfRules.weakened(diff(t, "-  @Test", "-  void a() {"))).singleElement()
        .satisfies(w -> assertThat(w.what()).contains("bớt 1 test"));
    assertThat(SelfRules.weakened(diff("src/test/js/flow.test.js", "-test(\"a\", () => {", "+test.skip(\"a\", () => {"))).hasSize(1);
    assertThat(SelfRules.weakened(diff(t, "+  @Test", "+  void b() {", "+    assertThat(1).isEqualTo(1);"))).isEmpty();
    assertThat(SelfRules.weakened(diff("src/main/java/com/devmap/X.java", "-    verify(a);"))).isEmpty();
  }

  @Test
  @DisplayName("SD-05: while coding only the tests of what changed run; SD-18: changed prompts are named")
  void relatedTests(@TempDir Path root) throws Exception {
    Path dir = Files.createDirectories(root.resolve("src/test/java/com/devmap"));
    Files.writeString(dir.resolve("GlobTest.java"), "class GlobTest {}");
    Files.writeString(dir.resolve("UsesTest.java"), "class UsesTest { Glob g; }");
    Files.writeString(dir.resolve("OtherTest.java"), "class OtherTest { Globe g; }");
    assertThat(SelfRules.related(root, List.of("src/main/java/com/devmap/rule/Glob.java"))).isEqualTo("GlobTest,UsesTest");
    assertThat(SelfRules.related(root, List.of("src/test/java/com/devmap/OtherTest.java"))).isEqualTo("OtherTest");
    assertThat(SelfRules.related(root, List.of("README.md"))).isEqualTo("KhongCoTestLienQuan");
    assertThat(SelfRules.prompts(diff("src/main/resources/prompts/sa.md", "+x"))).containsExactly("src/main/resources/prompts/sa.md");
  }
}
