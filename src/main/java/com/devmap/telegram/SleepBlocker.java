package com.devmap.telegram;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * FR-196: keeps the machine awake without admin rights by holding a small child process that tells the OS so, and watches DevMap's
 * own process so it ends with it: Windows SetThreadExecutionState from PowerShell, macOS caffeinate, Linux systemd-inhibit.
 */
@Component
public class SleepBlocker {

  private static final Logger LOG = LoggerFactory.getLogger(SleepBlocker.class);

  private Process process;

  public synchronized void hold(boolean on) {
    if (on == (process != null && process.isAlive())) {
      return;
    }
    if (!on) {
      process.destroy();
      process = null;
      return;
    }
    List<String> cmd = command(ProcessHandle.current().pid());
    if (cmd.isEmpty()) {
      return;
    }
    try {
      process = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
    } catch (IOException e) {
      LOG.warn("Không giữ được máy khỏi ngủ: {}", e.getMessage());
    }
  }

  public synchronized boolean holding() {
    return process != null && process.isAlive();
  }

  static List<String> command(long pid) {
    String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
    if (os.contains("win")) {
      // ES_CONTINUOUS | ES_SYSTEM_REQUIRED, held by this thread until the process ends; the loop ends when DevMap does
      String ps = "$t=Add-Type -MemberDefinition '[DllImport(''kernel32.dll'')]public static extern uint SetThreadExecutionState(uint f);'"
          + " -Name P -Namespace DevMapAwake -PassThru; [void]$t::SetThreadExecutionState([uint32]2147483649);"
          + " while (Get-Process -Id " + pid + " -ErrorAction SilentlyContinue) { Start-Sleep -Seconds 30 }";
      return List.of("powershell", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", ps);
    }
    if (os.contains("mac")) {
      return List.of("caffeinate", "-i", "-w", String.valueOf(pid));
    }
    return List.of("systemd-inhibit", "--what=sleep:idle", "--who=DevMap", "--why=Che do ra ngoai", "tail", "--pid=" + pid,
        "-f", "/dev/null");
  }
}
