package com.devmap.telegram;

import com.devmap.agent.AgentService;
import com.devmap.agent.ChatMessage;
import com.devmap.config.Project;
import com.devmap.config.ProjectService;
import com.devmap.orchestration.Orchestrator;
import com.devmap.orchestration.SyncEvent;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * FR-211: a ticket is stalled when it sits in an AI step, no agent session runs for it, nothing waits in its event queue, nothing
 * waits for the PMO, and nothing happened for longer than the threshold. Runs whatever the away mode: the machine always gets a card in
 * the room; Telegram only while ON (the notifier picks the stall up through {@link PendingItems}).
 */
@Service
public class StallWatchdog {

  /** since: when the episode was seen (part of the button key); last: last activity, HH:mm. */
  public record Stall(String project, String ticket, String since, String last, String diagnosis) {
  }

  private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

  private final ProjectService projects;
  private final TaskService tasks;
  private final AgentService agents;
  private final Orchestrator orchestrator;
  private final TelegramRepository settings;
  private final Map<String, Stall> stalled = new ConcurrentHashMap<>();
  private final Map<String, LocalDateTime> snoozed = new ConcurrentHashMap<>();

  public StallWatchdog(ProjectService projects, TaskService tasks, AgentService agents, Orchestrator orchestrator,
      TelegramRepository settings) {
    this.projects = projects;
    this.tasks = tasks;
    this.agents = agents;
    this.orchestrator = orchestrator;
    this.settings = settings;
  }

  public Optional<Stall> stall(String project, String id) {
    return Optional.ofNullable(stalled.get(project + "/" + id));
  }

  /** "Bỏ qua 1 giờ": no report for this ticket for an hour, then a new episode if it is still stalled. */
  public void snooze(String project, String id, LocalDateTime until) {
    snoozed.put(project + "/" + id, until);
    stalled.remove(project + "/" + id);
  }

  /** One check of every open ticket (every 5 minutes; now is a parameter for the tests). */
  public void check(LocalDateTime now) {
    int minutes = settings.read().stallMinutes();
    for (Project p : projects.list()) {
      if (p.error() != null || p.config() == null) {
        continue;
      }
      for (Task t : tasks.list(p.name())) {
        String key = p.name() + "/" + t.id();
        LocalDateTime until = snoozed.get(key);
        if (until != null && now.isBefore(until)) {
          continue;
        }
        snoozed.remove(key);
        LocalDateTime last = lastActivity(p.name(), t);
        boolean stuck = t.status().isRunning() && !agents.busy(p.name(), t.id()) && !agents.waitingQuota(p.name(), t.id())
            && !t.needsYou() && !queued(p.name(), t.id())
            && PendingItems.questions(summary(p.name(), t.id())).isEmpty() && last != null && last.plusMinutes(minutes).isBefore(now);
        if (!stuck) {
          stalled.remove(key);
          continue;
        }
        if (!stalled.containsKey(key)) {
          Stall s = new Stall(p.name(), t.id(), now.format(MINUTE), last.format(DateTimeFormatter.ofPattern("HH:mm dd/MM")),
              diagnosis(p.name(), t));
          stalled.put(key, s);
          agents.card(p.name(), t.id(), ChatMessage.Card.notice("warn", "Task đứng: không có hoạt động từ " + s.last() + ". "
              + s.diagnosis() + ". Gửi tin vào room hoặc bấm Tiếp tục để agent làm tiếp."));
        }
      }
    }
  }

  private boolean queued(String project, String id) {
    return orchestrator.list(project, id).stream().anyMatch(e -> e.status().equals("PENDING") || e.status().equals("RUNNING"));
  }

  private String diagnosis(String project, Task t) {
    if (!t.flags().dependsOn().isEmpty()) {
      return "Chờ task phụ thuộc " + String.join(", ", t.flags().dependsOn());
    }
    List<SyncEvent> events = orchestrator.list(project, t.id());
    if (!events.isEmpty() && events.get(events.size() - 1).status().equals("FAILED")) {
      return "Hàng đợi đồng bộ kẹt (sự kiện cuối bị lỗi)";
    }
    return messages(project, t.id()).stream().filter(m -> !m.from().equals("PMO") && !m.from().equals("DEVMAP")).reduce((a, b) -> b)
        .filter(m -> m.state().equals("error")).isPresent() ? "Phiên agent cuối kết thúc lỗi" : "Agent dừng không báo lỗi";
  }

  /** The later of task.md's update and the last message that is not a DevMap card (a stall card must not reset the clock). */
  private LocalDateTime lastActivity(String project, Task t) {
    LocalDateTime last = parse(t.updated());
    for (ChatMessage m : messages(project, t.id())) {
      LocalDateTime at = m.from().equals("DEVMAP") ? null : parse(m.at());
      if (at != null && (last == null || at.isAfter(last))) {
        last = at;
      }
    }
    return last;
  }

  private List<ChatMessage> messages(String project, String id) {
    try {
      return agents.chat(project, id).messages();
    } catch (RuntimeException e) {
      return List.of();
    }
  }

  private String summary(String project, String id) {
    try {
      return tasks.readDoc(project, id, "summary.md").content();
    } catch (NoSuchElementException | IllegalArgumentException e) {
      return "";
    }
  }

  private static LocalDateTime parse(String s) {
    if (s == null || s.length() < 16) {
      return null;
    }
    try {
      return LocalDateTime.parse(s.substring(0, 16), MINUTE);
    } catch (DateTimeParseException e) {
      return null;
    }
  }
}
