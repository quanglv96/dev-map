package com.devmap.self;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.git.GitService;
import com.devmap.jira.JiraClient;
import com.devmap.secret.OsKeyStore;
import com.devmap.telegram.TelegramClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TrialServiceTest {

  @TempDir
  Path tmp;

  @AfterEach
  void tearDown() {
    System.clearProperty("devmap.trial");
  }

  private TrialService trials() {
    return new TrialService(new VersionStore(tmp), new SelfRepository(tmp), new GitService());
  }

  @Test
  @DisplayName("SELF-11: a trial has its own home, port, fake agent and sample tickets; the real workspaces.yml is untouched")
  void ownData() throws Exception {
    Files.writeString(tmp.resolve("workspaces.yml"), "projects: []\n");
    var argv = trials().command("abc", 7071, false).command();
    assertThat(argv).contains("-Ddevmap.trial=true", "-Ddevmap.trial.agent=fake", "--no-tray", "7071")
        .contains("-Ddevmap.home=" + tmp.resolve("self").resolve("trial"));
    assertThat(trials().command("abc", 7071, true).command()).contains("-Ddevmap.trial.agent=real");
    Path home = tmp.resolve("self").resolve("trial");
    trials().sampleData(home, Path.of("samples", "shop").toAbsolutePath());
    assertThat(trials().problem(home)).isNull();
    assertThat(home.resolve("data/shop/tasks")).isDirectoryContaining(p -> p.getFileName().toString().contains("MAU-3"));
    assertThat(new GitService().run(home.resolve("repos/order-service"), "remote").output()).isBlank();
    assertThat(Files.readString(tmp.resolve("workspaces.yml"))).isEqualTo("projects: []\n");

    // SD-26: what the build wrote cannot be read by the running one
    Files.writeString(home.resolve("data/shop/config.yml"), "repos: [");
    assertThat(trials().problem(home)).startsWith("shop: ");
  }

  @Test
  @DisplayName("SELF-11: in a trial no push, Jira or Telegram leaves, and secrets stay in memory")
  void nothingLeaves() {
    System.setProperty("devmap.trial", "true");
    assertThatThrownBy(() -> new JiraClient("http://localhost:1", true, "a", "b")).hasMessageContaining("Jira");
    assertThatThrownBy(() -> new TelegramClient("http://localhost:1").call("t", "getMe", Map.of(), 0)).hasMessageContaining("Telegram");
    OsKeyStore store = new OsKeyStore();
    store.save("trial.example.invalid", "u", "s");
    assertThat(store.load("trial.example.invalid")).isPresent();
    assertThat(new OsKeyStore().load("trial.example.invalid")).isEmpty();
  }
}
