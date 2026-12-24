package com.devmap.agent;

import com.devmap.agent.AgentSession.Mode;
import com.devmap.agent.AgentSession.Role;
import com.devmap.ticket.TaskStatus;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * Claude Code plugins adapted to DevMap (D-89 in DECISIONS.md): the agent session loads no plugin of the machine, so each plugin's
 * instructions live in prompts/plugins/ and its tools are DevMap MCP tools. A role may use a plugin only when it is granted to it
 * (devmap.agent.plugins.sa / .dev); granted plugins go in the role's static, cached system prompt, and the prompt of each session
 * names the ones that fit the current step.
 */
@Component
class AgentPlugins {

  static final List<String> ALL = List.of("engineering", "feature-dev", "senior-partner", "code-simplifier", "code-review", "lsp-java");

  private final Map<Role, List<String>> granted;

  AgentPlugins(@Value("${devmap.agent.plugins.sa:engineering,feature-dev,senior-partner,code-review,lsp-java}") String sa,
      @Value("${devmap.agent.plugins.dev:engineering,feature-dev,senior-partner,code-simplifier,code-review,lsp-java}") String dev) {
    this.granted = Map.of(Role.SA, parse(sa), Role.DEV, parse(dev));
  }

  static List<String> parse(String csv) {
    List<String> names = Arrays.stream(csv.split(",")).map(String::strip).filter(s -> !s.isEmpty()).distinct().toList();
    names.stream().filter(n -> !ALL.contains(n)).findFirst().ifPresent(n -> {
      throw new IllegalArgumentException("Plugin không có: " + n + " (có: " + ALL + ")");
    });
    return names;
  }

  boolean granted(Role role, String plugin) {
    return granted.get(role).contains(plugin);
  }

  /** Instructions of every plugin granted to the role, in a fixed order so the system prompt stays cacheable. */
  String system(Role role) {
    StringBuilder sb = new StringBuilder();
    ALL.stream().filter(p -> granted(role, p)).forEach(p -> sb.append(resource(p)).append("\n\n"));
    return sb.isEmpty() ? "" : "# Plugin được cấp cho vai " + role + "\n\n" + sb.toString().strip();
  }

  /** Plugins that fit this step, among those granted; empty when none. */
  List<String> forStep(Role role, Mode mode, TaskStatus status) {
    return step(role, mode, status).stream().filter(p -> granted(role, p)).toList();
  }

  private static List<String> step(Role role, Mode mode, TaskStatus status) {
    if (mode == Mode.SYNC) {
      return List.of("senior-partner");
    }
    if (mode == Mode.SIMPLIFY) {
      return List.of("code-simplifier", "lsp-java");
    }
    if (mode == Mode.VERIFY) {
      return List.of("code-review", "senior-partner", "lsp-java");
    }
    if (role == Role.SA) {
      return status == TaskStatus.NEW || status == TaskStatus.ANALYSIS
          ? List.of("feature-dev", "engineering", "senior-partner", "lsp-java")
          : List.of("engineering", "senior-partner");
    }
    return status == TaskStatus.READY || status == TaskStatus.IMPLEMENT
        ? List.of("feature-dev", "senior-partner", "lsp-java", "code-simplifier", "code-review")
        : List.of("engineering", "senior-partner");
  }

  /** The line of the session prompt that says which plugins to use now. */
  String stepLine(Role role, Mode mode, TaskStatus status) {
    List<String> use = forStep(role, mode, status);
    return use.isEmpty() ? "" : "Plugin dùng ở bước này (theo thứ tự): " + String.join(" → ", use) + ".";
  }

  private static String resource(String plugin) {
    try {
      return new ClassPathResource("prompts/plugins/" + plugin + ".md", AgentPlugins.class.getClassLoader())
          .getContentAsString(StandardCharsets.UTF_8).strip();
    } catch (IOException e) {
      throw new UncheckedIOException("Thiếu prompts/plugins/" + plugin + ".md", e);
    }
  }
}
