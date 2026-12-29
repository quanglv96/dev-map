package com.devmap.ticket;

import com.devmap.config.Yaml;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** questions.json of a ticket (BR-07). Fields a newer DevMap adds are ignored, so an older one still reads the file. */
class QuestionRepository {

  static final String FILE = "questions.json";
  private static final ObjectMapper JSON = new ObjectMapper()
      .setSerializationInclusion(JsonInclude.Include.NON_NULL)
      .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
      .enable(SerializationFeature.INDENT_OUTPUT);

  /** null when the ticket is from before questions.json existed. */
  List<Question> read(Path folder) {
    Path f = folder.resolve(FILE);
    try {
      return Files.exists(f) ? JSON.readValue(Files.readAllBytes(f), new TypeReference<List<Question>>() { }) : null;
    } catch (IOException e) {
      throw new UncheckedIOException("questions.json hỏng: " + e.getMessage(), e);
    }
  }

  void write(Path folder, List<Question> all) {
    try {
      Yaml.writeText(folder.resolve(FILE), JSON.writeValueAsString(all) + "\n");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
