package com.devmap.env;

import com.devmap.secret.SecretMasker;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * BR-33: what one command started by DevMap gets on top of the machine's environment: tools of ~/.devmap/tools first on its PATH, and
 * the variables of the project. Only that process sees it. hidden: values that never leave it (BR-34).
 */
public record RunEnv(Map<String, String> vars, List<Path> path, List<String> hidden) {

  public static final RunEnv NONE = new RunEnv(Map.of(), List.of(), List.of());

  public void apply(Map<String, String> env) {
    env.putAll(vars);
    if (!path.isEmpty()) {
      String name = env.keySet().stream().filter(k -> k.equalsIgnoreCase("PATH")).findFirst().orElse("PATH"); // Windows says "Path"
      String before = String.join(File.pathSeparator, path.stream().map(Path::toString).toList());
      String old = env.get(name);
      env.put(name, old == null || old.isEmpty() ? before : before + File.pathSeparator + old);
    }
  }

  /** The output of the command without any value of the project's variables. */
  public String hide(String text) {
    String out = text;
    for (String v : hidden) {
      out = SecretMasker.hide(out, v);
    }
    return out;
  }

}
