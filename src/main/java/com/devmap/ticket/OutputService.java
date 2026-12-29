package com.devmap.ticket;

import com.devmap.secret.SecretMasker;
import com.devmap.ticket.TaskRepository.Stored;
import com.devmap.ticket.TaskService.Actor;
import java.util.List;
import java.util.NoSuchElementException;
import org.springframework.stereotype.Service;

/** BR-42: the documents an assist ticket delivers: masked, versioned, readable by the PMO on the web. */
@Service
public class OutputService {

  /** title: the first heading of the text, else its file name. */
  public record Output(String name, String title, int versions) {
  }

  public record Text(String name, int version, int versions, String content) {
  }

  private final TaskService tasks;
  private final OutputRepository repo;
  private final SecretMasker masker;

  public OutputService(TaskService tasks, OutputRepository repo, SecretMasker masker) {
    this.tasks = tasks;
    this.repo = repo;
    this.masker = masker;
  }

  public List<Output> list(String project, String id) {
    return list(tasks.stored(project, id));
  }

  public List<Output> list(Stored s) {
    return repo.names(s.folder()).stream().map(n -> new Output(n, title(n, repo.read(s.folder(), n, 0).orElse("")),
        repo.versions(s.folder(), n))).toList();
  }

  /** version 0 = the newest. */
  public Text read(String project, String id, String name, int version) {
    Stored s = tasks.stored(project, id);
    if (!OutputRepository.isName(name)) {
      throw new IllegalArgumentException("Tên tài liệu không hợp lệ: " + name);
    }
    String text = repo.read(s.folder(), name, version).orElseThrow(() -> new NoSuchElementException("Không có " + name
        + (version > 0 ? " bản v" + version : "")));
    int all = repo.versions(s.folder(), name);
    return new Text(name, version == 0 ? all : version, all, text);
  }

  /** The same text again makes no new version. */
  public synchronized Output write(String project, String id, String name, String content, Actor actor) {
    Stored s = tasks.stored(project, id);
    if (!s.task().assist() || s.task().status().isClosed()) {
      throw new IllegalArgumentException("Chỉ ghi output/ khi ticket Tài liệu hoặc Quét đang mở");
    }
    if (!OutputRepository.isName(name)) {
      throw new IllegalArgumentException("Tên tài liệu chỉ gồm chữ thường, số, gạch nối và đuôi .md: " + name);
    }
    if (content == null || content.isBlank()) {
      throw new IllegalArgumentException(name + " trống");
    }
    String text = masker.mask(content.strip() + "\n", tasks.project(project).config().secrets()).text();
    if (!text.equals(repo.read(s.folder(), name, 0).orElse(null))) {
      int v = repo.write(s.folder(), name, text);
      tasks.outputWritten(project, id, name, v, actor);
    }
    return new Output(name, title(name, text), repo.versions(s.folder(), name));
  }

  private static String title(String name, String text) {
    return text.lines().filter(l -> l.startsWith("# ")).map(l -> l.substring(2).strip()).filter(l -> !l.isEmpty()).findFirst()
        .orElse(name);
  }
}
