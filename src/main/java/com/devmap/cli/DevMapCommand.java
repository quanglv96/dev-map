package com.devmap.cli;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.ParseResult;
import picocli.CommandLine.Spec;

@Command(name = "devmap", mixinStandardHelpOptions = true, version = "devmap 0.1.0",
    description = "DevMap: PMO requirement -> SA/Dev agents -> traced code changes.",
    subcommands = {InitCommand.class, WorkspaceCommand.class, TaskCommand.class, IndexCommand.class, RulesCommand.class,
        PromptCommand.class, ServeCommand.class, DoctorCommand.class, SyncCommand.class, DataCommand.class, TokensCommand.class,
        DocsCommand.class, JiraCommand.class})
public class DevMapCommand implements Runnable {

  @Spec
  CommandSpec spec;

  @Override
  public void run() {
    spec.commandLine().usage(System.out);
  }


  public static void run(String[] args) {
    // UTF-8 regardless of the platform default (Cp1252 on Windows with Java 17), or Vietnamese text is garbled.
    System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8));
    CommandLine cli = new CommandLine(new DevMapCommand());
    cli.setOut(new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true));
    cli.setErr(new PrintWriter(new OutputStreamWriter(new FileOutputStream(FileDescriptor.err), StandardCharsets.UTF_8), true));
    cli.setExecutionExceptionHandler((e, cmd, parsed) -> {
      cmd.getErr().println("Lỗi: " + e.getMessage());
      return 1;
    });
    // plain `devmap` = start the UI and open it (what a PMO types every morning)
    int code = cli.execute(args.length == 0 ? new String[] {"serve"} : args);
    if (code == 0 && isServe(cli.getParseResult())) {
      return; // the web server keeps the JVM alive until Ctrl+C
    }
    if (code == 0 && changesData(cli.getParseResult())) {
      ServeCommand.tellRunning("/api/away/activity"); // FR-206: the PMO is at the machine, away mode ends
    }
    Core.close();
    System.exit(code);
  }

  /** Commands that only read or check. Every other command changes data and counts as the PMO being at the machine. */
  private static final java.util.Set<String> READ_ONLY = java.util.Set.of("devmap", "list", "show", "status", "check", "doctor",
      "prompt", "tokens", "report", "export", "lint", "test", "draft", "serve", "help");

  private static boolean changesData(ParseResult parsed) {
    if (parsed == null || parsed.subcommand() == null || parsed.isUsageHelpRequested() || parsed.isVersionHelpRequested()) {
      return false;
    }
    ParseResult leaf = parsed;
    while (leaf.subcommand() != null) {
      leaf = leaf.subcommand();
    }
    return !leaf.isUsageHelpRequested() && !READ_ONLY.contains(leaf.commandSpec().name()) && leaf.commandSpec().subcommands().isEmpty();
  }

  private static boolean isServe(ParseResult parsed) {
    return parsed != null && parsed.subcommand() != null && "serve".equals(parsed.subcommand().commandSpec().name());
  }
}
