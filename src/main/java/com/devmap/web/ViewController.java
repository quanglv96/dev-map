package com.devmap.web;

import com.devmap.view.TicketView;
import com.devmap.view.TicketViews;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** BR-01: the summary every screen draws a ticket from. */
@RestController
@RequestMapping("/api/projects/{project}")
public class ViewController {

  private final TicketViews views;

  public ViewController(TicketViews views) {
    this.views = views;
  }

  @GetMapping("/views")
  public List<TicketView> list(@PathVariable String project) {
    return views.list(project);
  }

  @GetMapping("/tasks/{id}/view")
  public TicketView get(@PathVariable String project, @PathVariable String id) {
    return views.get(project, id);
  }
}
