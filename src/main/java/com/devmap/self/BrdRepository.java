package com.devmap.self;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Repository;

/** brd.json in the data folder of the project devmap: what a person or an agent said of a requirement. Travels with the project. */
@Repository
public class BrdRepository {

  /**
   * mark: the requirement and its code as they were then; another mark now = said of something older.
   *
   * @param state Confirmed by the PMO: null. Judged by the agent: UNCHECKED, MISSING or DRIFT, never PASS (SD-12)
   * @param code DRIFT: "path:line" where the code does something else
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Said(String at, String commit, String mark, String note, String state, List<String> code, String ticket) {
  }

  public record Data(Map<String, Said> confirmed, Map<String, Said> judged) {
    public Data {
      confirmed = confirmed == null ? new TreeMap<>() : new TreeMap<>(confirmed);
      judged = judged == null ? new TreeMap<>() : new TreeMap<>(judged);
    }
  }

  private static final ObjectMapper JSON = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
      .enable(SerializationFeature.INDENT_OUTPUT);

  public Data read(Path project) {
    Path f = project.resolve("brd.json");
    try {
      return Files.exists(f) ? JSON.readValue(f.toFile(), Data.class) : new Data(null, null);
    } catch (IOException e) {
      throw new UncheckedIOException("Không đọc được " + f + ": " + e.getMessage(), e);
    }
  }

  public void write(Path project, Data data) {
    Path f = project.resolve("brd.json");
    try {
      Path tmp = f.resolveSibling("brd.json.tmp");
      JSON.writeValue(tmp.toFile(), data);
      Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
