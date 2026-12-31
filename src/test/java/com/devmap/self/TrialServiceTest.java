package com.devmap.self;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.agent.AgentProvider;
import com.devmap.agent.TrialProvider;
import com.devmap.git.GitService;
import com.devmap.jira.JiraClient;
import com.devmap.secret.OsKeyStore;
import com.devmap.sync.DataRepo;
import com.devmap.sync.SyncService;
import com.devmap.telegram.TelegramClient;
import com.devmap.web.SelfController;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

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
  @DisplayName("SELF-11 SD-20: a trial has its own home, port, fake agent and sample tickets; the real workspaces.yml is untouched")
  void ownData() throws Exception {
    String real = "projects:\n- name: that\n  data_dir: D:/du-lieu-that/that\n";
    Files.writeString(tmp.resolve("workspaces.yml"), real);
    var argv = trials().command("abc", 7071, false).command();
    assertThat(argv).contains("-Ddevmap.trial=true", "-Ddevmap.trial.agent=fake", "--no-tray", "7071")
        .contains("-Ddevmap.home=" + tmp.resolve("self").resolve("trial"));
    assertThat(trials().command("abc", 7071, true).command()).contains("-Ddevmap.trial.agent=real");
    Path home = tmp.resolve("self").resolve("trial");
    trials().sampleData(home, Path.of("samples", "shop").toAbsolutePath());
    assertThat(trials().problem(home)).isNull();
    assertThat(home.resolve("data/shop/tasks")).isDirectoryContaining(p -> p.getFileName().toString().contains("MAU-3"));
    assertThat(new GitService().run(home.resolve("repos/order-service"), "remote").output()).isBlank();
    assertThat(Files.readString(tmp.resolve("workspaces.yml"))).isEqualTo(real);
    assertThat(Files.readString(home.resolve("workspaces.yml"))).contains("shop").doesNotContain("du-lieu-that");

    // SD-26: what the build wrote cannot be read by the running one
    Files.writeString(home.resolve("data/shop/config.yml"), "repos: [");
    assertThat(trials().problem(home)).startsWith("shop: ");
  }

  @Test
  @DisplayName("SD-19: a trial takes another port and carries the label BẢN THỬ on every page; the real one shows none")
  void label() throws Exception {
    try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      assertThat(TrialService.freePort(taken.getLocalPort())).isGreaterThan(taken.getLocalPort());
    }
    SelfController page = new SelfController(null, null, null);
    assertThat(page.trialCss()).isEmpty();
    System.setProperty("devmap.trial", "true");
    assertThat(page.trialCss()).contains("body::before", "BẢN THỬ");
    Path pages = Path.of("src/main/resources/static");
    assertThat(Files.readString(pages.resolve("assets/app.css"))).contains("@import \"/api/self/trial.css\"");
    try (var all = Files.list(pages)) {
      assertThat(all.filter(p -> p.toString().endsWith(".html")).toList()).hasSizeGreaterThan(2)
          .allSatisfy(p -> assertThat(Files.readString(p)).contains("/assets/app.css"));
    }
  }

  @Test
  @DisplayName("SELF-11 SD-21: in a trial no push, sync, Jira or Telegram leaves, secrets stay in memory, the agent is a fake")
  void nothingLeaves() {
    System.setProperty("devmap.trial", "true");
    assertThatThrownBy(() -> new JiraClient("http://localhost:1", true, "a", "b")).hasMessageContaining("Jira");
    assertThatThrownBy(() -> new TelegramClient("http://localhost:1").call("t", "getMe", Map.of(), 0)).hasMessageContaining("Telegram");
    assertThatThrownBy(() -> new GitService().push(tmp, "0".repeat(40), "x")).hasMessageContaining("push đã tắt");
    assertThatThrownBy(() -> new DataRepo(new GitService()).push(tmp)).hasMessageContaining("đồng bộ git đã tắt");
    SyncService sync = new SyncService(null, null, null, null, null);
    assertThatThrownBy(() -> sync.initSync("shop", "https://example.invalid/x.git")).hasMessageContaining("đồng bộ git đã tắt");
    assertThat(TrialProvider.class.getAnnotation(ConditionalOnProperty.class).havingValue()).isEqualTo("fake");
    assertThat(new TrialProvider().run(null, e -> { }).usage()).isEqualTo(AgentProvider.Usage.ZERO);
    OsKeyStore store = new OsKeyStore();
    store.save("trial.example.invalid", "u", "s");
    assertThat(store.load("trial.example.invalid")).isPresent();
    assertThat(new OsKeyStore().load("trial.example.invalid")).isEmpty();
  }
}
