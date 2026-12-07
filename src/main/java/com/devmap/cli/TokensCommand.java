package com.devmap.cli;

import com.devmap.agent.TokenLog;
import com.devmap.agent.TokenLog.Report;
import com.devmap.agent.TokenLog.Row;
import com.devmap.config.ProjectService;
import java.nio.file.Path;
import java.util.List;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(name = "tokens", mixinStandardHelpOptions = true, description = "Token use of the SA/Dev agents (FR-131, FR-132).")
class TokensCommand implements Runnable {

  @Spec
  CommandSpec spec;

  @Override
  public void run() {
    spec.commandLine().usage(System.out);
  }

  @Command(name = "report", mixinStandardHelpOptions = true,
      description = "Totals by ticket, step, role and model; top 10 input components; cache hit rate.")
  int report(@Parameters(paramLabel = "project") String project,
      @Option(names = "--ticket", description = "Only this ticket.") String ticket,
      @Option(names = "--since", description = "Only calls on or after this day, yyyy-MM-dd.") String since) {
    Path data = Path.of(Core.get(ProjectService.class).get(project).dataDir());
    System.out.print(render(Core.get(TokenLog.class).report(data, ticket, since)));
    return 0;
  }

  static String render(Report r) {
    StringBuilder sb = new StringBuilder();
    Row t = r.total();
    sb.append(String.format("Tổng: %d lần gọi, %,d token (quy theo giá %,d; vào %,d, ra %,d, đọc cache %,d, ghi cache %,d), "
        + "trúng cache %.0f%%, $%.2f%n", t.calls(), t.total(), t.priced(), t.input(), t.output(), t.cacheRead(), t.cacheWrite(),
        t.cacheHit() * 100, t.costUsd()));
    table(sb, "Theo ticket", r.byTicket());
    table(sb, "Theo bước", r.byStep());
    table(sb, "Theo vai", r.byRole());
    table(sb, "Theo model", r.byModel());
    sb.append("\nTop 10 thành phần đầu vào (ước tính, nạp một lần mỗi lần gọi)\n");
    r.topParts().forEach(p -> sb.append(String.format("  %-28s %,12d  (%d lần gọi)%n", p.name(), p.tokens(), p.calls())));
    return sb.toString();
  }

  private static void table(StringBuilder sb, String title, List<Row> rows) {
    sb.append('\n').append(title).append('\n')
        .append(String.format("  %-24s %6s %14s %12s %8s %9s%n", "", "gọi", "tổng token", "ra", "cache", "USD"));
    rows.forEach(x -> sb.append(String.format("  %-24s %6d %,14d %,12d %7.0f%% %9.2f%n", x.key(), x.calls(), x.total(), x.output(),
        x.cacheHit() * 100, x.costUsd())));
  }
}
