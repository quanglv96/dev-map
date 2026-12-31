package com.devmap.self;

import com.devmap.git.GitService;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** SD-11: which tests ran on which code, and how they ended (~/.devmap/self/tests/&lt;tree&gt;.json), from the whole check. */
@Repository
public class TestEvidence {

  /** results: "com.devmap.x.YTest#method" or "js:name" → passed | failed | skipped. */
  public record Run(String tree, String at, Map<String, String> results) {
  }

  private static final Logger LOG = LoggerFactory.getLogger(TestEvidence.class);
  private static final ObjectMapper JSON = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
  private static final int KEPT = 5;

  private final Path dir;

  public TestEvidence(@Value("${devmap.home:${user.home}/.devmap}") Path home) {
    this.dir = home.resolve("self").resolve("tests");
  }

  /** checked: the folder the whole check ran in. A report that is not there means its tests did not run. */
  public synchronized void record(String tree, Path checked) {
    Map<String, String> results = new TreeMap<>();
    Path target = checked.resolve("target");
    try {
      if (Files.isDirectory(target.resolve("surefire-reports"))) {
        try (Stream<Path> files = Files.list(target.resolve("surefire-reports"))) {
          for (Path f : files.filter(p -> p.getFileName().toString().matches("TEST-.*\\.xml")).toList()) {
            read(f, false, results);
          }
        }
      }
      if (Files.exists(target.resolve("js-tests.xml"))) {
        read(target.resolve("js-tests.xml"), true, results);
      }
      Files.createDirectories(dir);
      JSON.writeValue(dir.resolve(tree + ".json").toFile(),
          new Run(tree, LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")), results));
      for (Path old : files().stream().skip(KEPT).toList()) {
        Files.deleteIfExists(old);
      }
    } catch (IOException e) {
      LOG.warn("Không lưu được kết quả test của {}: {}", tree, e.toString());
    }
  }

  private static void read(Path file, boolean js, Map<String, String> out) {
    try {
      DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
      f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
      NodeList cases = f.newDocumentBuilder().parse(file.toFile()).getElementsByTagName("testcase");
      for (int i = 0; i < cases.getLength(); i++) {
        Element c = (Element) cases.item(i);
        String name = js ? "js:" + c.getAttribute("name")
            : c.getAttribute("classname") + "#" + c.getAttribute("name").replaceFirst("[(\\[{].*", ""); // parameters, repetitions
        String how = c.getElementsByTagName("failure").getLength() + c.getElementsByTagName("error").getLength() > 0 ? "failed"
            : c.getElementsByTagName("skipped").getLength() > 0 ? "skipped" : "passed";
        out.merge(name, how, TestEvidence::worse); // one method, several runs
      }
    } catch (Exception e) { // a report cut short by a killed run: its tests count as not run
      LOG.warn("Không đọc được báo cáo test {}: {}", file, e.toString());
    }
  }

  private static String worse(String a, String b) {
    return a.equals("failed") || b.equals("failed") ? "failed" : a.equals("skipped") || b.equals("skipped") ? "skipped" : "passed";
  }

  public boolean has(String tree) {
    return Files.exists(dir.resolve(tree + ".json"));
  }

  /** The newest run that speaks for tree: the same code, or code that differs in documents only. Null = none, its tests must run again. */
  public Run of(GitService git, Path clone, String tree) {
    for (Path f : files()) {
      try {
        Run r = JSON.readValue(f.toFile(), Run.class);
        if (r.tree().equals(tree) || git.differences(clone, r.tree(), tree).stream().allMatch(p -> p.startsWith("docs/"))) {
          return r;
        }
      } catch (IOException | IllegalStateException e) {
        LOG.debug("{}: {}", f, e.toString()); // broken file, or a tree this clone does not have any more
      }
    }
    return null;
  }

  /** Newest first. */
  private List<Path> files() {
    if (!Files.isDirectory(dir)) {
      return List.of();
    }
    try (Stream<Path> all = Files.list(dir)) {
      return all.filter(p -> p.toString().endsWith(".json")).sorted(Comparator.comparingLong((Path p) -> p.toFile().lastModified())
          .reversed()).toList();
    } catch (IOException e) {
      return List.of();
    }
  }
}
