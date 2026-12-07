package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.agent.AgentSession.Mode;
import com.devmap.agent.AgentSession.Role;
import com.devmap.ticket.TaskStatus;
import org.junit.jupiter.api.Test;

class AgentPluginsTest {

  private final AgentPlugins plugins = new AgentPlugins("engineering,feature-dev,senior-partner,code-review,lsp-java",
      "engineering,feature-dev,senior-partner,code-simplifier,code-review");

  @Test
  void stepsUseOnlyPluginsGrantedToTheRole() {
    assertThat(plugins.forStep(Role.SA, Mode.ASK, TaskStatus.ANALYSIS)).containsExactly("feature-dev", "engineering", "senior-partner",
        "lsp-java");
    assertThat(plugins.forStep(Role.SA, Mode.VERIFY, TaskStatus.VERIFY)).containsExactly("code-review", "senior-partner", "lsp-java");
    // Dev was not granted lsp-java here: implement uses the rest, in order
    assertThat(plugins.forStep(Role.DEV, Mode.ASK, TaskStatus.IMPLEMENT)).containsExactly("feature-dev", "senior-partner",
        "code-simplifier", "code-review");
    assertThat(plugins.forStep(Role.DEV, Mode.ASK, TaskStatus.ANALYSIS)).containsExactly("engineering", "senior-partner");
    assertThat(plugins.stepLine(Role.DEV, Mode.SYNC, TaskStatus.IMPLEMENT)).contains("senior-partner");
  }

  @Test
  void systemPromptHoldsGrantedPluginsOnly() {
    assertThat(plugins.system(Role.SA)).contains("Plugin `code-review`").contains("Plugin `lsp-java`").doesNotContain("code-simplifier`");
    assertThat(plugins.system(Role.DEV)).contains("Plugin `code-simplifier`").doesNotContain("Plugin `lsp-java`");
    assertThat(new AgentPlugins("", "").system(Role.SA)).isEmpty();
    assertThat(new AgentPlugins("", "").stepLine(Role.SA, Mode.VERIFY, TaskStatus.VERIFY)).isEmpty();
  }

  @Test
  void unknownPluginIsRejected() {
    assertThatThrownBy(() -> AgentPlugins.parse("engineering, nope")).hasMessageContaining("nope");
  }
}
