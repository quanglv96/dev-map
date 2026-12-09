package com.devmap.cli;

import com.devmap.config.JiraConfig;
import com.devmap.jira.JiraConfigService;
import com.devmap.jira.JiraDraftBuilder;
import com.devmap.jira.JiraPushService;
import com.devmap.ticket.TaskService.Actor;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/** PROMPT_JIRA FR-185: the Jira integration of a project from the terminal; pushing still asks for confirmation. */
@Command(name = "jira", mixinStandardHelpOptions = true, description = "Jira integration of a project (create and update issues only).")
class JiraCommand implements Runnable {

  @Spec
  CommandSpec spec;

  @Override
  public void run() {
    spec.commandLine().usage(System.out);
  }

  @Command(name = "status", description = "On/off, connection and Jira project of a project.")
  int status(@Parameters(paramLabel = "project") String project) {
    JiraConfigService.Status s = Core.get(JiraConfigService.class).status(project);
    JiraConfig c = s.config();
    System.out.println("Jira: " + (c.enabled() ? "bật" : "tắt") + (c.url().isBlank() ? "" : " · " + c.type() + " · " + c.url()));
    System.out.println("  project: " + (c.projectKey().isBlank() ? "(chưa chọn)" : c.projectKey())
        + " · token: " + (s.token() ? "đã lưu trên máy này" : "Chưa có token trên máy này"));
    System.out.println("  metadata: " + (s.meta() == null ? "chưa đọc" : s.meta().projectKey() + ", đọc lúc " + s.meta().at()));
    s.problems().forEach(p -> System.out.println("  ! " + p));
    return 0;
  }

  @Command(name = "test", description = "Check the connection with the saved URL and token.")
  int test(@Parameters(paramLabel = "project") String project) {
    JiraConfigService svc = Core.get(JiraConfigService.class);
    JiraConfigService.Check c = svc.check(project, svc.config(project).url(), null, null);
    System.out.println("Kết nối được: " + c.account() + " · Jira " + c.type() + (c.version().isBlank() ? "" : " " + c.version()));
    return 0;
  }

  @Command(name = "refresh-meta", description = "Read again issue types, fields and components of the Jira project.")
  int refreshMeta(@Parameters(paramLabel = "project") String project) {
    JiraConfigService.Meta m = Core.get(JiraConfigService.class).refreshMeta(project);
    System.out.println("Đã đọc metadata " + m.projectKey() + ": " + m.types().size() + " loại issue, " + m.components().size()
        + " component");
    return 0;
  }

  @Command(name = "draft", description = "Print the issue tree DevMap would push for a ticket.")
  int draft(@Parameters(paramLabel = "project") String project, @Parameters(paramLabel = "id") String id) {
    print(Core.get(JiraPushService.class).draft(project, id));
    return 0;
  }

  @Command(name = "push", description = "Push the draft of a ticket to Jira (asks before sending).")
  int push(@Parameters(paramLabel = "project") String project, @Parameters(paramLabel = "id") String id,
      @Option(names = "--yes", description = "Confirm without asking.") boolean yes) throws IOException {
    JiraPushService svc = Core.get(JiraPushService.class);
    JiraDraftBuilder.Draft d = svc.draft(project, id);
    print(d);
    if (!yes) {
      System.out.print("Đẩy " + d.items().size() + " issue lên Jira? [y/N] ");
      String answer = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine();
      if (answer == null || !answer.strip().equalsIgnoreCase("y")) {
        System.out.println("Không đẩy.");
        return 1;
      }
    }
    JiraPushService.Result r = svc.push(project, id, null, Actor.PMO);
    if (r.queued()) {
      System.out.println("Mất kết nối Jira: đã đưa vào hàng đợi, DevMap gửi lại khi có mạng.");
      return 2;
    }
    System.out.println("Đã tạo " + r.created().size() + " issue: " + String.join(", ", r.created()));
    r.errors().forEach(e -> System.out.println("  ! " + e.ref() + ": " + e.message()));
    return r.errors().isEmpty() ? 0 : 3;
  }

  private static void print(JiraDraftBuilder.Draft d) {
    System.out.println("Cách chia: " + d.mode() + " (" + String.join("; ", d.reasons()) + ")");
    for (JiraDraftBuilder.Item i : d.items()) {
      String indent = i.kind().equals(JiraDraftBuilder.SUBTASK) ? "    " : i.kind().equals(JiraDraftBuilder.STORY) ? "  " : "";
      System.out.println(indent + "- [" + i.issueType() + "] " + i.title() + "  " + i.labels()
          + (i.components().isEmpty() ? "" : " comp=" + i.components())
          + (i.dependsOn().isEmpty() ? "" : " sau " + i.dependsOn()));
    }
  }
}
