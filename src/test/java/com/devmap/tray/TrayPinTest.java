package com.devmap.tray;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

@EnabledOnOs(OS.WINDOWS)
class TrayPinTest {

  /** Works on a throwaway key, never on the real tray settings. */
  @Test
  void pinsOnlyTheEntriesOfThisJava() throws Exception {
    String key = "Software\\DevMapTest-" + UUID.randomUUID();
    try {
      entry(key, "plain", "C:\\Program Files\\Java\\bin\\java.exe");
      entry(key, "guid", "{6D809377-6AF0-444B-8957-A3773F02200E}\\Java\\bin\\java.exe");
      entry(key, "other", "{6D809377-6AF0-444B-8957-A3773F02200E}\\Java\\bin\\javaw.exe");
      TrayPin.pin("HKCU:\\" + key, "C:\\Program Files\\java\\bin\\java.exe");
      assertEquals(true, reg("query", "HKCU\\" + key + "\\plain", "/v", "IsPromoted").contains("0x1"));
      assertEquals(true, reg("query", "HKCU\\" + key + "\\guid", "/v", "IsPromoted").contains("0x1"));
      assertEquals(false, reg("query", "HKCU\\" + key + "\\other", "/v", "IsPromoted").contains("0x1"));
    } finally {
      reg("delete", "HKCU\\" + key, "/f");
    }
  }

  @Test
  void windowsWithoutTheKeyIsFine() throws IOException {
    TrayPin.pin("HKCU:\\Software\\DevMapTest-" + UUID.randomUUID(), "C:\\java.exe");
  }

  private static void entry(String key, String id, String exe) throws Exception {
    reg("add", "HKCU\\" + key + "\\" + id, "/v", "ExecutablePath", "/d", exe, "/f");
  }

  private static String reg(String... args) throws Exception {
    List<String> command = new java.util.ArrayList<>(List.of("reg"));
    command.addAll(List.of(args));
    Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
    String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    p.waitFor();
    return out;
  }
}
