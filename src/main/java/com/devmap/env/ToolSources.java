package com.devmap.env;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** BR-32: the only places DevMap downloads a tool from, all over https, each with the checksum its publisher gives. */
@Component
public class ToolSources {

  /** algorithm: a MessageDigest name; checksum: hex; version: the exact one behind what was asked for. */
  public record Archive(String version, URI url, String algorithm, String checksum) {
  }

  static final String MAVEN_REPO = "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/";
  private static final List<String> ALLOWED = List.of("https://github.com/adoptium/", "https://nodejs.org/dist/", MAVEN_REPO,
      "https://api.nuget.org/v3-flatcontainer/python/");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final boolean WINDOWS = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
  private static final boolean MAC = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac");
  private static final boolean ARM = List.of("aarch64", "arm64").contains(System.getProperty("os.arch").toLowerCase(Locale.ROOT));

  final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20))
      .build();

  /** What the card names as the source; null = DevMap has no official build of this tool for this machine. */
  public static String name(String kind) {
    return switch (kind) {
      case "jdk" -> "Eclipse Temurin (adoptium.net)";
      case "node" -> "nodejs.org";
      case "maven" -> "Maven Central (repo.maven.apache.org)";
      case "python" -> WINDOWS && !ARM ? "gói python của Python Software Foundation (nuget.org)" : null;
      default -> null;
    };
  }

  /** The newest official build of that version: "21" → 21.0.x, "20.18.1" → itself. */
  public Archive find(String kind, String version) throws IOException, InterruptedException {
    Archive a = switch (kind) {
      case "jdk" -> jdk(version);
      case "node" -> node(version);
      case "maven" -> maven(version);
      case "python" -> python(version);
      default -> throw new IllegalArgumentException("DevMap không cài " + kind);
    };
    if (ALLOWED.stream().noneMatch(a.url().toString()::startsWith)) {
      throw new IOException("Nguồn tải lạ, không dùng: " + a.url());
    }
    return a;
  }

  private Archive jdk(String version) throws IOException, InterruptedException {
    JsonNode all = json("https://api.adoptium.net/v3/assets/latest/" + number(version) + "/hotspot?image_type=jdk&vendor=eclipse&os="
        + (WINDOWS ? "windows" : MAC ? "mac" : "linux") + "&architecture=" + (ARM ? "aarch64" : "x64"));
    JsonNode p = all.path(0).path("binary").path("package");
    if (p.isMissingNode()) {
      throw new IOException("Adoptium không có JDK " + version + " cho máy này");
    }
    return new Archive(first(p.path("name").asText(), "hotspot_([\\d.]+)", version), URI.create(p.path("link").asText()), "SHA-256",
        p.path("checksum").asText());
  }

  private Archive node(String version) throws IOException, InterruptedException {
    String exact = null;
    for (JsonNode r : json("https://nodejs.org/dist/index.json")) { // newest first
      String v = r.path("version").asText().replaceFirst("^v", "");
      if (exact == null && matches(v, version)) {
        exact = v;
      }
    }
    if (exact == null) {
      throw new IOException("nodejs.org không có Node " + version);
    }
    String file = "node-v" + exact + "-" + (WINDOWS ? "win" : MAC ? "darwin" : "linux") + "-" + (ARM ? "arm64" : "x64")
        + (WINDOWS ? ".zip" : ".tar.gz");
    String base = "https://nodejs.org/dist/v" + exact + "/";
    return new Archive(exact, URI.create(base + file), "SHA-256",
        first(text(base + "SHASUMS256.txt"), "(?m)^([0-9a-f]{64})\\s+" + Pattern.quote(file) + "$", null));
  }

  private Archive maven(String version) throws IOException, InterruptedException {
    String exact = null;
    Matcher m = Pattern.compile("<version>(\\d+(?:\\.\\d+)+)</version>").matcher(text(MAVEN_REPO + "maven-metadata.xml"));
    while (m.find()) { // releases only: "4.0.0-rc-1" does not match
      if (matches(m.group(1), version) && (exact == null || ProjectTools.compare(m.group(1), exact) > 0)) {
        exact = m.group(1);
      }
    }
    if (exact == null) {
      throw new IOException("Maven Central không có Maven " + version);
    }
    String url = MAVEN_REPO + exact + "/apache-maven-" + exact + "-bin" + (WINDOWS ? ".zip" : ".tar.gz");
    return new Archive(exact, URI.create(url), "SHA-512", first(text(url + ".sha512"), "([0-9a-f]{128})", null));
  }

  private Archive python(String version) throws IOException, InterruptedException {
    if (name("python") == null) {
      throw new IOException("Không có bản Python chính thức dạng giải nén cho máy này");
    }
    String exact = null;
    for (JsonNode v : json("https://api.nuget.org/v3-flatcontainer/python/index.json").path("versions")) {
      String s = v.asText();
      if (s.matches("[\\d.]+") && matches(s, version) && (exact == null || ProjectTools.compare(s, exact) > 0)) {
        exact = s;
      }
    }
    if (exact == null) {
      throw new IOException("nuget.org không có Python " + version);
    }
    JsonNode entry = json(json("https://api.nuget.org/v3/registration5-semver1/python/" + exact + ".json").path("catalogEntry").asText());
    byte[] hash = java.util.Base64.getDecoder().decode(entry.path("packageHash").asText());
    return new Archive(exact, URI.create("https://api.nuget.org/v3-flatcontainer/python/" + exact + "/python." + exact + ".nupkg"),
        entry.path("packageHashAlgorithm").asText("SHA512").replaceFirst("^SHA(\\d)", "SHA-$1"), java.util.HexFormat.of().formatHex(hash));
  }

  /** 20.18.1 is a build of "20" and "20.18", not of "2". */
  static boolean matches(String exact, String asked) {
    return exact.equals(asked) || exact.startsWith(asked + ".");
  }

  private static String number(String version) {
    if (!version.matches("\\d+(\\.\\d+)*")) {
      throw new IllegalArgumentException("Phiên bản không hợp lệ: " + version);
    }
    return ProjectTools.release(version);
  }

  private static String first(String text, String regex, String otherwise) throws IOException {
    Matcher m = Pattern.compile(regex).matcher(text);
    if (m.find()) {
      return m.group(1);
    }
    if (otherwise == null) {
      throw new IOException("Nguồn tải không kèm checksum, không cài");
    }
    return otherwise;
  }

  private JsonNode json(String url) throws IOException, InterruptedException {
    return JSON.readTree(text(url));
  }

  private String text(String url) throws IOException, InterruptedException {
    if (!url.startsWith("https://")) {
      throw new IOException("Chỉ tải qua https: " + url);
    }
    HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).build(),
        HttpResponse.BodyHandlers.ofString());
    if (r.statusCode() != 200) {
      throw new IOException("HTTP " + r.statusCode() + " từ " + URI.create(url).getHost());
    }
    return r.body();
  }

  /** Overridden in tests; the caller checks the checksum. */
  protected void download(Archive a, java.nio.file.Path to) throws IOException, InterruptedException {
    HttpResponse<java.nio.file.Path> r = http.send(HttpRequest.newBuilder(a.url()).timeout(Duration.ofMinutes(30)).build(),
        HttpResponse.BodyHandlers.ofFile(to));
    if (r.statusCode() != 200) {
      throw new IOException("HTTP " + r.statusCode() + " từ " + a.url().getHost());
    }
  }
}
