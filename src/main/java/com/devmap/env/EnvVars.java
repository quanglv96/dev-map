package com.devmap.env;

import com.devmap.secret.OsKeyStore;
import com.devmap.secret.SecretMasker;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * BR-31 / BR-34: values of a project's environment variables for the test runs, in the OS key store of this machine. They are read
 * only to start a gate command; the masker knows them, so no document, chat or prompt shows one.
 */
@Component
public class EnvVars {

  private final EnvRepository repo;
  private final SecretMasker masker;
  private final OsKeyStore store = new OsKeyStore();
  private final Map<String, String> loaded = new ConcurrentHashMap<>();

  public EnvVars(EnvRepository repo, SecretMasker masker) {
    this.repo = repo;
    this.masker = masker;
  }

  /** The key store names an entry by host; a fake one per variable. */
  private static String host(String project, String repoName, String name) {
    return (name.replace('_', '-') + "." + repoName + "." + project + ".env.devmap.invalid").toLowerCase(Locale.ROOT);
  }

  /** Overridden in tests: no real key store there. */
  protected String load(String project, String repoName, String name) {
    return store.load(host(project, repoName, name)).map(OsKeyStore.Cred::secret).orElse(null);
  }

  protected void store(String project, String repoName, String name, String value) {
    store.save(host(project, repoName, name), name, value);
  }

  public void save(String project, String repoName, String name, String value) {
    if (!name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
      throw new IllegalArgumentException("Tên biến không hợp lệ: " + name);
    }
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("Chưa nhập giá trị cho " + name);
    }
    store(project, repoName, name, value.strip());
    know(name, value.strip());
    loaded.put(project + "/" + repoName + "/" + name, value.strip());
    repo.update(project, s -> {
      EnvRepository.add(s.variables(), repoName, name);
      EnvRepository.drop(s.found(), repoName, name);
      return s;
    });
  }

  public Set<String> names(String project, String repoName) {
    return repo.read(project).variables().getOrDefault(repoName, Set.of());
  }

  /** Name → value; one the key store no longer has is left out and asked for again. */
  Map<String, String> values(String project, String repoName) {
    Map<String, String> out = new LinkedHashMap<>();
    for (String name : names(project, repoName)) {
      String key = project + "/" + repoName + "/" + name;
      String v = loaded.get(key);
      if (v == null) {
        v = load(project, repoName, name);
        if (v == null) {
          repo.update(project, s -> {
            EnvRepository.drop(s.variables(), repoName, name);
            EnvRepository.add(s.found(), repoName, name);
            return s;
          });
          continue;
        }
        know(name, v);
        loaded.put(key, v);
      }
      out.put(name, v);
    }
    return out;
  }

  /** "localhost" or "postgres" as a value is no secret, and hiding such a word everywhere would hide it in the code Dev reads. */
  private void know(String name, String value) {
    if (value.length() >= 6 && (SecretMasker.looksSecret(value) || SecretMasker.isSecretLabel(name))) {
      masker.remember(value);
    }
  }
}
