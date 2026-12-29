package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.devmap.ticket.DocFormat;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The prompts teach exactly what the code asks for: V3 of the BRD (137 refused verify.md) came from the two drifting apart. */
class PromptHeadingsTest {

  private static final Path PROMPTS = Path.of("src/main/resources/prompts");

  @Test
  @DisplayName("BR-26 every heading the code requires is taught by the prompts")
  void requiredHeadingsAreInThePrompts() throws IOException {
    String sa = Files.readString(PROMPTS.resolve("sa.md"));
    String format = Files.readString(PROMPTS.resolve("docs-format.md"));
    for (String h : List.of(AgentTools.OUTSIDE_AC, AgentTools.CALLERS, AgentTools.CROSS_SERVICE, AgentTools.MINIMAL)) {
      assertThat(sa).as(h).contains("## " + h);
    }
    DocFormat.SECTIONS.forEach((file, sections) -> {
      if (!file.equals("task.md")) { // written by DevMap
        sections.stream().filter(DocFormat.Sec::required).forEach(s ->
            assertThat(format).as(file + "#" + s.id()).contains("## " + s.title() + " {#" + s.id() + "}"));
      }
    });
  }

  @Test
  @DisplayName("BR-27 no prompt asks for what DevMap does not have or forbids")
  void promptsDoNotContradictTheFlow() throws IOException {
    try (Stream<Path> files = Files.walk(PROMPTS)) {
      for (Path p : files.filter(f -> f.toString().endsWith(".md")).toList()) {
        assertThat(Files.readString(p)).as(p.toString())
            .doesNotContain("SonarQube", "git pull", "worktree", "test trước", "2–3 hướng");
      }
    }
  }
}
