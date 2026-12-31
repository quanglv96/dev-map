package com.devmap.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.devmap.SampleRepos;
import com.devmap.tray.StartupShortcut;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** FR-42 (Phase 1 commands): init, workspace add/list/remove, doctor run against the shared core. */
class CliTest {

  @TempDir
  Path tmp;

  private final String before = System.getProperty("devmap.home");

  @AfterEach
  void tearDown() {
    Core.close();
    if (before == null) {
      System.clearProperty("devmap.home");
    } else {
      System.setProperty("devmap.home", before); // the quality gate of DevMap itself sets one (SELF-06)
    }
  }

  private String run(int expectedCode, String... args) {
    PrintStream original = System.out;
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
    try {
      assertThat(new CommandLine(new DevMapCommand()).execute(args)).isEqualTo(expectedCode);
    } finally {
      System.setOut(original);
    }
    return out.toString(StandardCharsets.UTF_8);
  }

  @Test
  void initListDoctorRemove() throws Exception {
    System.setProperty("devmap.home", tmp.resolve("home").toString());
    Path repos = SampleRepos.create(tmp.resolve("repos"));
    String data = tmp.resolve("data").toString();

    String init = run(0, "init", "shop", "--data", data,
        "--repo", repos.resolve("order-service") + "@test",
        "--repo", repos.resolve("payment-service").toString());
    assertThat(init).contains("shop", "order-service @test", "payment-service @main");

    assertThat(run(0, "workspace", "list")).contains("shop", "2 repo");
    assertThat(run(1, "workspace", "add", "shop", "--data", data)).isEmpty();

    assertThat(run(0, "task", "new", "shop", "--type", "BUG", "--request", "Đơn hàng lỗi ở order-service, ip 10.1.2.3"))
        .contains("Đã tạo BUG-001", "bugfix/BUG-001-don-hang-loi-o-order-service-ip", "đã che 1");
    assertThat(run(0, "task", "list", "shop")).contains("BUG-001\tBUG\tnew");
    Core.get(com.devmap.ticket.TaskService.class).ask("shop", "BUG-001", com.devmap.ticket.TaskService.Actor.SA, null,
        java.util.List.of("Lỗi từ bao giờ?"));
    Core.get(com.devmap.view.ViewFile.class).write("shop"); // what `devmap serve` does after every change
    assertThat(run(0, "task", "list", "shop")).contains("cần bạn: Lỗi từ bao giờ?", "theo devmap serve lúc");
    assertThat(run(0, "task", "show", "shop", "BUG-001")).contains("đang chờ: cần bạn", "gate: not_run");
    assertThat(run(0, "task", "show", "shop", "BUG-001")).contains("repo: [order-service]", "spec.json", "analysis");

    assertThat(run(0, "index", "shop")).contains("chưa có chỉ mục", "Graph: 2 node");
    assertThat(run(0, "index", "shop", "--full")).contains("Quét toàn bộ:", "đọc 12", "ok");

    String doctor = run(0, "doctor");
    assertThat(doctor).contains("[OK]   Java", "[OK]   Dự án shop");

    assertThat(run(0, "workspace", "remove", "shop")).contains("giữ nguyên");
    assertThat(run(0, "workspace", "list")).isEmpty();
  }

  @Test
  void serveReusesTheRunningServerLink() throws Exception {
    System.setProperty("devmap.home", tmp.toString());
    try (ServerSocket running = new ServerSocket(0)) {
      String port = String.valueOf(running.getLocalPort());
      Files.writeString(tmp.resolve("serve.url"), "http://localhost:1/?token=abc\n" + ServeCommand.build() + "\n");
      assertThat(run(0, "serve", "--no-open", "--port", port)).contains("DevMap đang chạy: http://localhost:1/").doesNotContain("abc");
      // written by an older build: never open its stale UI
      Files.writeString(tmp.resolve("serve.url"), "http://localhost:1/?token=abc");
      assertThat(run(1, "serve", "--no-open", "--port", port)).contains("DevMap khác bản này đang chạy", "Ctrl+C");
    }
  }

  @Test
  void runningFromTheLauncherCopyReportsTheLaunchedJar() {
    String old = System.getProperty("devmap.jar");
    try {
      System.setProperty("devmap.jar", tmp.resolve("devmap.jar").toString());
      assertThat(StartupShortcut.jar()).isEqualTo(tmp.resolve("devmap.jar").toAbsolutePath());
      assertThat(ServeCommand.build()).startsWith(tmp.resolve("devmap.jar").toAbsolutePath() + "@");
    } finally {
      if (old == null) {
        System.clearProperty("devmap.jar");
      } else {
        System.setProperty("devmap.jar", old);
      }
    }
  }
}
