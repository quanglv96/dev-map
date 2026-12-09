package com.devmap.jira;

import com.devmap.secret.OsKeyStore;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * PROMPT_JIRA §2: the Jira email/user and token of a project, kept in the OS key store of this machine ({@link OsKeyStore}). Never
 * written to config.yml, logs or the data folder; another machine has to enter its own token (FR-169).
 */
@Component
public class JiraSecrets {

  public record Cred(String user, String token) {
  }

  private final OsKeyStore store = new OsKeyStore();

  /** A fake host per project: the key store entry is named after it and never collides with a real git remote. */
  static String host(String project) {
    return "jira." + project + ".devmap.invalid";
  }

  public Optional<Cred> load(String project) {
    return store.load(host(project)).map(c -> new Cred(c.user(), c.secret()));
  }

  public void save(String project, String user, String token) {
    store.save(host(project), user, token);
  }

  public void remove(String project) {
    store.remove(host(project));
  }
}
