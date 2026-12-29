package com.devmap.env;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProjectToolsTest {

  @TempDir
  Path dir;

  private void file(String name, String text) throws Exception {
    Path f = dir.resolve(name);
    Files.createDirectories(f.getParent());
    Files.writeString(f, text);
  }

  private String version(String tool, String name, String text) throws Exception {
    file(name, text);
    ProjectTools.Version v = ProjectTools.version(tool, dir, dir);
    Files.delete(dir.resolve(name));
    return v.value() + " | " + v.basis();
  }

  @Test
  @DisplayName("BR-30 the version comes from the project's own files, with the place it was read from")
  void versions() throws Exception {
    assertThat(version("jdk", "pom.xml", "<properties><java.version>1.8</java.version></properties>"))
        .isEqualTo("8 | pom.xml: java.version");
    assertThat(version("jdk", "pom.xml", "<java.level>21</java.level><plugin><release>${java.level}</release></plugin>"))
        .isEqualTo("21 | pom.xml: release");
    assertThat(version("jdk", "build.gradle.kts", "java { toolchain { languageVersion = JavaLanguageVersion.of(17) } }"))
        .isEqualTo("17 | build.gradle.kts: toolchain");
    assertThat(version("jdk", "build.gradle", "sourceCompatibility = '11'")).isEqualTo("11 | build.gradle: sourceCompatibility");
    assertThat(version("jdk", ".sdkmanrc", "java=21.0.2-tem\n")).isEqualTo("21 | .sdkmanrc: java");
    assertThat(version("node", ".nvmrc", "v20.18.1\n")).isEqualTo("20.18.1 | .nvmrc");
    assertThat(version("node", "package.json", "{\"engines\":{\"node\":\">=18 <21\"}}")).isEqualTo("18 | package.json: engines.node");
    assertThat(version("maven", "pom.xml", "<requireMavenVersion><version>[3.8.1,)</version></requireMavenVersion>"))
        .isEqualTo("3.8.1 | pom.xml: requireMavenVersion");
    assertThat(version("python", "pyproject.toml", "requires-python = \">=3.11\"")).isEqualTo("3.11 | pyproject.toml: requires-python");
  }

  @Test
  @DisplayName("BR-30 nothing says it: unknown, never a guess")
  void unknown() throws Exception {
    assertThat(version("node", ".nvmrc", "lts/iron\n")).isEqualTo("null | null");
    assertThat(version("jdk", "pom.xml", "<parent><artifactId>spring-boot-starter-parent</artifactId><version>3.5.6</version></parent>"))
        .isEqualTo("null | null");
  }

  @Test
  void toolsOfTheCommands() throws Exception {
    assertThat(ProjectTools.of(List.of("mvn -q test", "npm ci", "git status"), dir)).containsExactly("jdk", "maven", "node");
    file("mvnw.cmd", "");
    assertThat(ProjectTools.of(List.of("mvn -q test"), dir)).as("the wrapper brings Maven").containsExactly("jdk");
  }

  @Test
  @DisplayName("BR-31 variables without a default that the test configuration needs")
  void variables() throws Exception {
    file("src/main/resources/application.yml", "url: ${DB_URL}\nport: ${PORT:8080}\n# ${OLD_ONE}\n");
    assertThat(ProjectTools.variables(dir)).as("no test starts Spring").isEmpty();
    file("src/test/java/AppTest.java", "@SpringBootTest class AppTest { }");
    assertThat(ProjectTools.variables(dir)).containsExactly("DB_URL");
    file("src/test/resources/application.yml", "url: jdbc:h2:mem\n");
    assertThat(ProjectTools.variables(dir)).as("the test file replaces the main one").isEmpty();
  }

  @Test
  @DisplayName("BR-32 only known databases and queues of the compose file are started")
  void compose() throws Exception {
    file("docker-compose.yml", "services:\n  app: {build: .}\n  db: {image: 'postgres:16', ports: ['15432:5432']}\n"
        + "  evil: {image: 'someone/miner:1', ports: ['1:1']}\n  cache: {image: redis, ports: ['127.0.0.1:16379:6379']}\n");
    ProjectTools.Compose c = ProjectTools.compose(dir, dir);
    assertThat(c.services()).containsExactly("db", "cache");
    assertThat(c.ports()).containsExactly(15432, 16379);
  }
}
