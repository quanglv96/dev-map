package com.devmap.cli;

import com.devmap.agent.DocMigration;
import com.devmap.ticket.DocLint;
import com.devmap.ticket.Task;
import com.devmap.ticket.TaskService;
import java.util.List;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(name = "docs", mixinStandardHelpOptions = true, description = "Ticket document format (FR-134 → FR-143).")
class DocsCommand implements Runnable {

  @Spec
  CommandSpec spec;

  @Override
  public void run() {
    spec.commandLine().usage(System.out);
  }

  @Command(name = "lint", mixinStandardHelpOptions = true,
      description = "Check sections, ids, duplicates, length limits and secrets; refresh index.json. Exit 1 on errors.")
  int lint(@Parameters(paramLabel = "project") String project,
      @Option(names = "--ticket", description = "Only this ticket.") String ticket) {
    TaskService tasks = Core.get(TaskService.class);
    int errors = 0;
    for (Task t : tasks.list(project)) {
      if (ticket != null && !ticket.equals(t.id())) {
        continue;
      }
      List<DocLint.Issue> issues = tasks.lint(project, t.id());
      System.out.println(t.id() + ": " + (issues.isEmpty() ? "đạt" : issues.size() + " vấn đề"));
      issues.forEach(i -> System.out.println("  " + i));
      errors += (int) issues.stream().filter(DocLint.Issue::error).count();
    }
    return errors > 0 ? 1 : 0;
  }

  @Command(name = "migrate", mixinStandardHelpOptions = true,
      description = "Convert old ticket documents with the cheap model (docs.migrate_model), back up, lint, list tickets to review.")
  int migrate(@Parameters(paramLabel = "project") String project,
      @Option(names = "--ticket", description = "Only this ticket.") String ticket) {
    List<DocMigration.Report> reports = Core.get(DocMigration.class).migrate(project, ticket);
    for (DocMigration.Report r : reports) {
      System.out.println(r.ticket() + ": " + (r.migrated().isEmpty() ? "không cần chuyển" : "đã chuyển " + r.migrated())
          + (r.error() != null ? " · lỗi: " + r.error() : "") + (r.needsReview() ? " · CẦN PMO XEM LẠI" : ""));
      r.issues().stream().filter(DocLint.Issue::error).forEach(i -> System.out.println("  " + i));
    }
    return reports.stream().anyMatch(DocMigration.Report::needsReview) ? 1 : 0;
  }
}
