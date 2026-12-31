package com.devmap.view;

import com.devmap.agent.AgentService;
import com.devmap.config.Project;
import com.devmap.config.ProjectService;
import com.devmap.env.Toolbox;
import com.devmap.orchestration.Orchestrator;
import com.devmap.sync.SyncService;
import com.devmap.sync.SyncService.SyncChanged;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * BR-06: `devmap serve` puts every project right once after a start, then keeps it so. Only the server does this, never a CLI command
 * that runs beside it. A project another machine holds is left alone until this machine gets the lock. Safe to repeat: what is right
 * already is not touched, and each correction leaves its line in the ticket's history.md.
 */
@Service
public class Recovery {

  private static final Logger LOG = LoggerFactory.getLogger(Recovery.class);

  private final ProjectService projects;
  private final TaskService tasks;
  private final AgentService agents;
  private final Orchestrator lane;
  private final TicketViews views;
  private final SyncService sync;
  private final Set<String> recovered = ConcurrentHashMap.newKeySet();

  public Recovery(ProjectService projects, TaskService tasks, AgentService agents, Orchestrator lane, TicketViews views,
      SyncService sync) {
    this.projects = projects;
    this.tasks = tasks;
    this.agents = agents;
    this.lane = lane;
    this.views = views;
    this.sync = sync;
  }

  @Autowired(required = false)
  private Toolbox toolbox;

  public void start() {
    if (toolbox != null) {
      toolbox.clean(); // BR-35: an install that was cut off with the last run
    }
    var timer = Executors.newSingleThreadScheduledExecutor(r -> {
      Thread t = new Thread(r, "devmap-recovery");
      t.setDaemon(true);
      return t;
    });
    timer.scheduleWithFixedDelay(this::check, 0, 5, TimeUnit.SECONDS);
    views.start();
    lane.watch();
  }

  /** What the timer runs: projects not looked at yet and writable here by now. */
  public void check() {
    for (Project p : projects.list()) {
      try {
        if (p.error() == null && !recovered.contains(p.name()) && sync.opened(p.name()) && !sync.readOnly(p.name())) {
          recovered.add(p.name());
          List<String> left = recover(p.name());
          left.forEach(v -> LOG.warn("{}: {}", p.name(), v));
        }
      } catch (RuntimeException e) {
        LOG.warn("Không khôi phục được dự án {}: {}", p.name(), e.toString()); // the others still are
      }
    }
  }

  /** Returns the rules (INV-1 → INV-8) still broken afterwards; normally none. */
  public List<String> recover(String project) {
    projects.stampFormat(project);
    tasks.migrateQuestions(project);
    agents.restore(project);
    tasks.settleClosed(project);
    lane.recover(project);
    agents.goOn(project);
    return views.violations(project);
  }

  /** SYNC-46: the other machine closed tickets; whatever this one still had for them goes. */
  @EventListener
  public void onSync(SyncChanged e) {
    if (!e.pulled()) {
      return;
    }
    String project = e.status().project();
    for (Task t : tasks.list(project)) {
      if (t.status().isClosed()) {
        agents.letGo(project, t.id());
      }
    }
  }
}
