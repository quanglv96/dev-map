package com.devmap.launcher;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** SELF-13 → SELF-17 with real processes: {@link FakeDevMap} stands in for devmap.jar, its behaviour comes from its version id. */
class LauncherTest {

  @TempDir
  Path home;

  private Path fallback;

  @BeforeEach
  void setUp() throws Exception {
    fallback = jar(home.resolve("target/devmap.jar"), "goc");
  }

  private static Path jar(Path file, String name) throws Exception {
    Files.createDirectories(file.getParent());
    Manifest m = new Manifest();
    m.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
    m.getMainAttributes().put(Attributes.Name.MAIN_CLASS, FakeDevMap.class.getName());
    try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(file), m)) {
      String cls = FakeDevMap.class.getName().replace('.', '/') + ".class";
      out.putNextEntry(new JarEntry(cls));
      out.write(FakeDevMap.class.getClassLoader().getResourceAsStream(cls).readAllBytes());
      out.putNextEntry(new JarEntry("name.txt"));
      out.write(name.getBytes());
    }
    return file;
  }

  private void version(String id, String added) throws Exception {
    Path dir = home.resolve("versions").resolve(id);
    Properties p = new Properties();
    p.setProperty("sha256", Launcher.sha256(jar(dir.resolve("devmap.jar"), id)));
    p.setProperty("added", added);
    Launcher.save(dir.resolve(Launcher.VERSION), p);
  }

  private void state(String... kv) throws Exception {
    Properties p = new Properties();
    for (int i = 0; i < kv.length; i += 2) {
      p.setProperty(kv[i], kv[i + 1]);
    }
    Launcher.save(home.resolve("versions").resolve(Launcher.STATE), p);
  }

  /** What each start does, in order: "exit" = stop normally, "to:x" = ask for version x. */
  private int run(String plan, String... args) throws Exception {
    Files.writeString(home.resolve("plan.txt"), plan);
    return launcher().run(args.length == 0 ? new String[] {"serve"} : args);
  }

  private Launcher launcher() {
    return new Launcher(home, fallback, List.of(), 6000);
  }

  private List<String> starts() throws Exception {
    return Files.exists(home.resolve("starts.txt")) ? Files.readAllLines(home.resolve("starts.txt")) : List.of();
  }

  private Properties state() {
    return launcher().read(Launcher.STATE);
  }

  @Test
  @DisplayName("SD-22 SD-24: without a chosen version the build of the source folder runs; an update is checked first, then kept")
  void goodUpdate() throws Exception {
    version("moi", "2026-12-31 10:00:00");
    assertThat(run("to:moi\nexit")).isZero();
    assertThat(starts()).containsExactly("goc", "moi trying", "moi accepted");
    assertThat(state()).containsEntry("current", "moi").containsEntry("previous", "goc-1").doesNotContainKeys("trying", "failed");
    assertThat(run("exit")).isZero();
    assertThat(starts()).endsWith("moi");
  }

  @Test
  @DisplayName("SELF-14: a build that does not start is taken back by itself, with the reason and its log")
  void crashes() throws Exception {
    version("tot", "2026-12-30 10:00:00");
    version("crash", "2026-12-31 10:00:00");
    state("current", "tot");
    assertThat(run("to:crash\nexit")).isZero();
    assertThat(starts()).containsExactly("tot", "crash trying", "tot");
    assertThat(state()).containsEntry("current", "tot").containsEntry("failed", "crash").doesNotContainKey("trying");
    assertThat(state().getProperty("failed_why")).contains("không khởi động được");
    assertThat(state().getProperty("failed_log")).contains("Lỗi cố ý");
  }

  @Test
  @DisplayName("SELF-15: a build that starts but cannot read a project is not healthy and is taken back in time")
  void cannotRead() throws Exception {
    version("tot", "2026-12-30 10:00:00");
    version("blind", "2026-12-31 10:00:00");
    state("current", "tot");
    assertThat(run("to:blind\nexit")).isZero();
    assertThat(starts()).containsExactly("tot", "blind trying", "tot");
    assertThat(state().getProperty("failed_why")).contains("không đọc được dự án shop");
  }

  @Test
  @DisplayName("SD-24 SD-25: a build whose page does not open, or shows an error, is taken back when the time is up, with the reason")
  void neverHealthy() throws Exception {
    version("tot", "2026-12-30 10:00:00");
    for (var e : java.util.Map.of("silent", "chưa mở được trang", "page500", "trang lỗi").entrySet()) {
      Files.deleteIfExists(home.resolve("starts.txt"));
      Files.deleteIfExists(home.resolve("serve.url"));
      version(e.getKey(), "2026-12-31 10:00:00");
      state("current", "tot");
      long began = System.currentTimeMillis();
      assertThat(run("to:" + e.getKey() + "\nexit")).isZero();
      assertThat(System.currentTimeMillis() - began).isLessThan(30_000);
      assertThat(starts()).containsExactly("tot", e.getKey() + " trying", "tot");
      assertThat(state()).containsEntry("current", "tot").containsEntry("failed", e.getKey());
      assertThat(state().getProperty("failed_why")).contains("sau 6 giây", e.getValue());
    }
  }

  @Test
  @DisplayName("SELF-15: every project with all its tickets, and no rule broken that held before")
  void judge() {
    Properties e = new Properties();
    e.setProperty("tickets.shop", "3");
    e.setProperty("inv.shop", "1");
    assertThat(Launcher.judge("200 \nshop 3 1\nnyx 9 0", e)).isNull();
    assertThat(Launcher.judge("200 \nshop 2 0", e)).contains("2/3 ticket");
    assertThat(Launcher.judge("200 \nshop 4 2", e)).contains("INV");
    assertThat(Launcher.judge("200 \nnyx 3 0", e)).contains("không đọc được dự án shop");
    assertThat(Launcher.judge("200 \n! shop file hỏng", e)).isEqualTo("không đọc được dự án shop: file hỏng");
    assertThat(Launcher.judge("200 \nshop 3 0\n! cu folder không còn", e)).as("the build before could not read it either").isNull();
  }

  @Test
  @DisplayName("SELF-16: power lost while switching, or a version file cut short: the next start runs a whole build")
  void powerLost() throws Exception {
    version("tot", "2026-12-30 10:00:00");
    version("moi", "2026-12-31 10:00:00");
    state("current", "tot", "trying", "moi", "target", "moi");
    Files.writeString(home.resolve("versions/state.properties.tmp"), "curr");
    Files.writeString(home.resolve("versions/request.properties"), "to=moi\n");
    assertThat(run("exit")).isZero();
    assertThat(starts()).containsExactly("tot");
    assertThat(state().getProperty("failed_why")).contains("Máy tắt");
    state("current", "moi", "previous", "tot");
    Files.write(home.resolve("versions/moi/devmap.jar"), new byte[] {1, 2, 3});
    run("exit");
    assertThat(starts()).containsExactly("tot", "tot");
  }

  @Test
  @DisplayName("SELF-17: DevMap does not open any more: the rollback command starts the build from before, or the newest whole one")
  void rollbackWithoutDevMap() throws Exception {
    version("a", "2026-12-29 10:00:00");
    version("b", "2026-12-30 10:00:00");
    version("crash", "2026-12-31 10:00:00");
    state("current", "crash", "previous", "a");
    assertThat(run("exit", "serve")).isNotZero();
    assertThat(run("exit", "rollback", "serve", "--no-open")).isZero();
    assertThat(starts()).endsWith("a");
    state("current", "crash");
    assertThat(run("exit", "rollback")).isZero();
    assertThat(starts()).endsWith("b");
    assertThat(state()).containsEntry("current", "b");
    run("exit", "reset");
    run("exit");
    assertThat(starts()).endsWith("goc");
  }
}
