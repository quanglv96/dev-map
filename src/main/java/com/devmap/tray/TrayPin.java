package com.devmap.tray;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Windows 11 puts new tray icons in the hidden overflow. The switch in Settings > Taskbar is IsPromoted in the registry, one entry per
 * java.exe / javaw.exe, so pinning covers every DevMap icon; Explorer applies it at once. Older Windows has no such key: nothing happens.
 */
final class TrayPin {

  static final String ROOT = "HKCU:\\Control Panel\\NotifyIconSettings";

  /** Windows may store the path as {known-folder GUID}\rest, so the part after the GUID is compared with the end of ours. */
  private static final String SCRIPT = """
      $ErrorActionPreference='Stop'
      if (-not (Test-Path -LiteralPath $env:DEVMAP_PIN_ROOT)) { exit 0 }
      foreach ($key in Get-ChildItem -LiteralPath $env:DEVMAP_PIN_ROOT) {
        $path = [string]$key.GetValue('ExecutablePath')
        $rest = $path -replace '^\\{[0-9A-Fa-f-]+\\}',''
        $same = if ($rest -eq $path) { $path -eq $env:DEVMAP_PIN_EXE }
          else { $env:DEVMAP_PIN_EXE.EndsWith($rest, [StringComparison]::OrdinalIgnoreCase) }
        if ($path -and $rest -and $same -and $key.GetValue('IsPromoted') -ne 1) {
          Set-ItemProperty -LiteralPath $key.PSPath -Name IsPromoted -Value 1 -Type DWord
        }
      }
      """;

  private TrayPin() {
  }

  /** Call after the icons are up: Windows creates the entry when it first sees them. */
  static void pin(String root, String exe) throws IOException {
    String encoded = Base64.getEncoder().encodeToString(SCRIPT.getBytes(StandardCharsets.UTF_16LE));
    ProcessBuilder pb = new ProcessBuilder(List.of("powershell", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded));
    pb.environment().put("DEVMAP_PIN_ROOT", root);
    pb.environment().put("DEVMAP_PIN_EXE", exe);
    pb.redirectErrorStream(true);
    pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
    Process p = pb.start();
    try {
      if (!p.waitFor(30, TimeUnit.SECONDS)) {
        p.destroyForcibly();
        throw new IOException("Ghim biểu tượng quá lâu");
      }
    } catch (InterruptedException e) {
      p.destroyForcibly();
      Thread.currentThread().interrupt();
      throw new IOException("Bị ngắt khi ghim biểu tượng", e);
    }
    if (p.exitValue() != 0) {
      throw new IOException("PowerShell không ghim được biểu tượng (mã " + p.exitValue() + ")");
    }
  }
}
