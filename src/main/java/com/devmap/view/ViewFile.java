package com.devmap.view;

import com.devmap.config.Project;
import com.devmap.config.ProjectService;
import com.devmap.config.Yaml;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * BR-01 / INV-8 for the CLI: a `devmap task` command is a process of its own and cannot know which sessions run, so `devmap serve` keeps
 * the last summaries in &lt;home&gt;/runtime/views/&lt;project&gt;.json and the CLI prints those instead of working something out.
 */
@Component
public class ViewFile {

  private static final int EVERY_SECONDS = 1;

  /** at: "yyyy-MM-dd HH:mm" when the server wrote it. */
  public record Saved(String at, List<TicketView> views) {
  }

  private static final ObjectMapper JSON = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  private final TicketViews views;
  private final ProjectService projects;
  private final Path dir;
  private final Set<String> changed = ConcurrentHashMap.newKeySet();
  private ScheduledExecutorService worker;

  public ViewFile(TicketViews views, ProjectService projects, @Value("${devmap.home:${user.home}/.devmap}") Path home) {
    this.views = views;
    this.projects = projects;
    this.dir = home.resolve("runtime/views");
  }

  /** `devmap serve` only. */
  public synchronized void start() {
    if (worker == null) {
      projects.list().stream().filter(p -> p.error() == null).map(Project::name).forEach(changed::add);
      worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "devmap-view-file");
        t.setDaemon(true);
        return t;
      });
      worker.scheduleWithFixedDelay(this::flush, 1, EVERY_SECONDS, TimeUnit.SECONDS);
    }
  }

  @EventListener
  public void onView(ViewChanged e) {
    changed.add(e.project());
  }

  void flush() {
    for (String project : List.copyOf(changed)) {
      changed.remove(project);
      try {
        write(project);
      } catch (RuntimeException e) {
        // project removed or disk busy: the next change writes again
      }
    }
  }

  public void write(String project) {
    try {
      Yaml.writeText(dir.resolve(project + ".json"), JSON.writeValueAsString(new Saved(LocalDateTime.now()
          .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")), views.list(project))));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public Optional<Saved> read(String project) {
    Path f = dir.resolve(project + ".json");
    try {
      return Files.exists(f) ? Optional.of(JSON.readValue(Files.readAllBytes(f), Saved.class)) : Optional.empty();
    } catch (IOException e) {
      return Optional.empty();
    }
  }
}
