package com.devmap.web;

import com.devmap.agent.AgentService.AgentProgress;
import com.devmap.graph.GraphService.GraphChanged;
import com.devmap.sync.SyncService.SyncChanged;
import com.devmap.telegram.AwayModeService.AwayChanged;
import com.devmap.ticket.TaskChanged;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Server-Sent Events: open tabs learn about ticket ("task"), graph ("graph") and agent ("agent") changes, all projects or
 * ?project=; data sync ("sync") always.
 */
@RestController
public class EventController {

  private final Map<SseEmitter, String> emitters = new ConcurrentHashMap<>();

  @GetMapping("/api/events")
  public SseEmitter events(@RequestParam(defaultValue = "") String project) {
    SseEmitter emitter = new SseEmitter(0L);
    emitters.put(emitter, project);
    emitter.onCompletion(() -> emitters.remove(emitter));
    emitter.onTimeout(() -> emitters.remove(emitter));
    emitter.onError(e -> emitters.remove(emitter));
    return emitter;
  }

  /**
   * First of all listeners: AgentService's listener may start Dev synchronously (git checkout, pull) and may throw; the tabs must hear
   * of a move made from Telegram or the CLI before that, and whatever happens after.
   */
  @EventListener
  @Order(Ordered.HIGHEST_PRECEDENCE)
  public void onTaskChanged(TaskChanged change) {
    send(change.project(), "task", change);
  }

  /** BR-02: the ticket's new summary; a tab that does not hold prev reloads it. */
  @EventListener
  public void onView(com.devmap.view.ViewChanged change) {
    send(change.project(), "view", change);
  }

  @EventListener
  public void onGraphChanged(GraphChanged change) {
    send(change.project(), "graph", change);
  }

  @EventListener
  public void onAgent(AgentProgress progress) {
    send(progress.project(), "agent", progress);
  }

  /** FR-56: the project's tabs and the home page. */
  @EventListener
  public void onSync(SyncChanged change) {
    send(change.status().project(), "sync", change);
  }

  /** FR-193: every tab shows the away mode; the page reads GET /api/away (the pairing code never travels over SSE). */
  @EventListener
  public void onAway(AwayChanged change) {
    send(null, "away", java.util.Map.of("mode", change.mode()));
  }

  /** Writing is what reveals a closed tab, and the server drives it so a throttled background tab still counts as open. */
  public int pingTabs() {
    emitters.keySet().forEach(emitter -> {
      try {
        emitter.send(SseEmitter.event().comment("ping"));
      } catch (IOException | IllegalStateException e) {
        emitters.remove(emitter);
      }
    });
    return emitters.size();
  }

  private void send(String changed, String name, Object data) {
    emitters.forEach((emitter, project) -> {
      if (changed != null && !project.isEmpty() && !project.equals(changed)) {
        return;
      }
      try {
        emitter.send(SseEmitter.event().name(name).data(data));
      } catch (IOException | IllegalStateException e) {
        emitters.remove(emitter);
      }
    });
  }
}
