package com.devmap.rule;

import static org.assertj.core.api.Assertions.assertThat;

import com.devmap.config.CleanCodeConfig;
import com.devmap.config.CleanCodeConfig.Hooks;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** AC-127: format and lint of the edited lines, in the same turn. */
class EditHookTest {

  private static final Hooks DEFAULT = CleanCodeConfig.DEFAULT.hooks();

  @TempDir
  Path dir;

  @Test
  void javaEditIsTidiedAndOnlyTheEdit() throws Exception {
    String old = "class A {   \n  int a;\n}\n";
    Files.writeString(dir.resolve("A.java"), "class A {   \n  int a;\n\tint b;  \n}\n");
    assertThat(EditHook.after(dir, "A.java", old, DEFAULT)).contains("Hook:");
    assertThat(Files.readString(dir.resolve("A.java"))).as("the old untidy line stays").isEqualTo("class A {   \n  int a;\n  int b;\n}\n");
  }

  @Test
  void javaErrorsComeBack() throws Exception {
    Files.writeString(dir.resolve("A.java"), "import java.util.Map;\nimport java.util.List;\n\nclass A {\n  Map<String, String> m;\n}\n");
    assertThat(EditHook.after(dir, "A.java", null, DEFAULT)).contains("import không dùng java.util.List").doesNotContain("java.util.Map");
    assertThat(EditHook.after(dir, "A.java", "import java.util.List;\n\nclass A {\n}\n", DEFAULT)).as("unused before the edit").isEmpty();
    Files.writeString(dir.resolve("A.java"), "class A {\n  int a = ;\n}\n");
    assertThat(EditHook.after(dir, "A.java", null, DEFAULT)).contains("A.java:2: lỗi cú pháp");
  }

  @Test
  void customFormatterThatRewritesOldLinesIsUndone() throws Exception {
    Files.writeString(dir.resolve("up.js"), "const fs = require('fs');\nconst f = process.argv[2];\n"
        + "fs.writeFileSync(f, fs.readFileSync(f, 'utf8').toUpperCase());\n");
    Hooks h = new Hooks(true, false, Map.of("txt", "node up.js {file}"), null);
    Files.writeString(dir.resolve("a.txt"), "old\nnew\n");
    assertThat(EditHook.after(dir, "a.txt", "old\n", h)).isEmpty();
    assertThat(Files.readString(dir.resolve("a.txt"))).isEqualTo("old\nnew\n");
    assertThat(EditHook.after(dir, "a.txt", null, h)).contains("đã format");
    assertThat(Files.readString(dir.resolve("a.txt"))).isEqualTo("OLD\nNEW\n");
    assertThat(EditHook.after(dir, "a b;.txt", null, h)).as("odd names never reach a command").isEmpty();
  }

  @Test
  void customLinterReportsEditedLinesOnly() throws Exception {
    Files.writeString(dir.resolve("lint.js"), "console.log(process.argv[2] + ':1: old');"
        + "console.log(process.argv[2] + ':2: bad'); process.exit(1);");
    Files.writeString(dir.resolve("a.txt"), "old\nnew\n");
    assertThat(EditHook.after(dir, "a.txt", "old\n", new Hooks(true, true, null, Map.of("txt", "node lint.js {file}"))))
        .contains("a.txt:2: bad").doesNotContain("old");
    assertThat(EditHook.after(dir, "a.txt", "old\n", new Hooks(false, false, null, Map.of("txt", "node lint.js {file}")))).isEmpty();
  }
}
