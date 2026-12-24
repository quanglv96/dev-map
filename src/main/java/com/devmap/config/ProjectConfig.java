package com.devmap.config;

import com.devmap.secret.SecretsConfig;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Contents of config.yml in a project's data folder. */
public record ProjectConfig(
    String project,
    String color,
    String ticketCode,
    String ticketPattern,
    Map<String, String> branchPatterns,
    List<RepoConfig> repos,
    List<String> environments,
    boolean scanFullProject,
    SecretsConfig secrets,
    RoomConfig room,
    DocsConfig docs,
    JiraConfig jira,
    CleanCodeConfig cleanCode) {

  /** manual: PMO may type a code, blank means auto-generate; auto: always generate. */
  public static final List<String> TICKET_CODE_MODES = List.of("manual", "auto");

  public static final Map<String, String> DEFAULT_BRANCH_PATTERNS = new TreeMap<>(Map.of(
      "FEAT", "feature/{code}-{slug}",
      "MAINT", "chore/{code}-{slug}",
      "BUG", "bugfix/{code}-{slug}"));

  public ProjectConfig {
    ticketCode = ticketCode == null ? "manual" : ticketCode;
    branchPatterns = branchPatterns == null ? DEFAULT_BRANCH_PATTERNS : new TreeMap<>(branchPatterns);
    repos = repos == null ? List.of() : List.copyOf(repos);
    environments = environments == null ? List.of() : List.copyOf(environments);
    secrets = secrets == null ? SecretsConfig.EMPTY : secrets;
    room = room == null ? RoomConfig.DEFAULT : room;
    docs = docs == null ? DocsConfig.DEFAULT : docs;
    jira = jira == null ? JiraConfig.OFF : jira;
    cleanCode = cleanCode == null ? CleanCodeConfig.DEFAULT : cleanCode;
  }

  /** Without a clean_code section (default thresholds). */
  public ProjectConfig(String project, String color, String ticketCode, String ticketPattern, Map<String, String> branchPatterns,
      List<RepoConfig> repos, List<String> environments, boolean scanFullProject, SecretsConfig secrets, RoomConfig room,
      DocsConfig docs, JiraConfig jira) {
    this(project, color, ticketCode, ticketPattern, branchPatterns, repos, environments, scanFullProject, secrets, room, docs, jira, null);
  }

  /** Without a jira section (Jira off). */
  public ProjectConfig(String project, String color, String ticketCode, String ticketPattern, Map<String, String> branchPatterns,
      List<RepoConfig> repos, List<String> environments, boolean scanFullProject, SecretsConfig secrets, RoomConfig room,
      DocsConfig docs) {
    this(project, color, ticketCode, ticketPattern, branchPatterns, repos, environments, scanFullProject, secrets, room, docs, null);
  }

  /** Without a docs section (default limits). */
  public ProjectConfig(String project, String color, String ticketCode, String ticketPattern, Map<String, String> branchPatterns,
      List<RepoConfig> repos, List<String> environments, boolean scanFullProject, SecretsConfig secrets, RoomConfig room) {
    this(project, color, ticketCode, ticketPattern, branchPatterns, repos, environments, scanFullProject, secrets, room, null, null);
  }

  /** Without a room section (default room settings). */
  public ProjectConfig(String project, String color, String ticketCode, String ticketPattern, Map<String, String> branchPatterns,
      List<RepoConfig> repos, List<String> environments, boolean scanFullProject, SecretsConfig secrets) {
    this(project, color, ticketCode, ticketPattern, branchPatterns, repos, environments, scanFullProject, secrets, null, null, null);
  }

  public static ProjectConfig create(String project, String color, List<RepoConfig> repos) {
    return new ProjectConfig(project, color, null, null, null, repos, null, false, null, null, null, null, null);
  }

  public ProjectConfig withRoom(RoomConfig r) {
    return new ProjectConfig(project, color, ticketCode, ticketPattern, branchPatterns, repos, environments, scanFullProject, secrets, r,
        docs, jira, cleanCode);
  }

  public ProjectConfig withDocs(DocsConfig d) {
    return new ProjectConfig(project, color, ticketCode, ticketPattern, branchPatterns, repos, environments, scanFullProject, secrets, room,
        d, jira, cleanCode);
  }

  public ProjectConfig withProject(String name) {
    return new ProjectConfig(name, color, ticketCode, ticketPattern, branchPatterns, repos, environments, scanFullProject, secrets,
        room, docs, jira, cleanCode);
  }

  /** Repos replaced (paths added or removed), every other section kept. */
  public ProjectConfig withRepos(List<RepoConfig> r) {
    return new ProjectConfig(project, color, ticketCode, ticketPattern, branchPatterns, r, environments, scanFullProject, secrets, room,
        docs, jira, cleanCode);
  }

  public ProjectConfig withJira(JiraConfig j) {
    return new ProjectConfig(project, color, ticketCode, ticketPattern, branchPatterns, repos, environments, scanFullProject, secrets, room,
        docs, j, cleanCode);
  }

  public ProjectConfig withCleanCode(CleanCodeConfig c) {
    return new ProjectConfig(project, color, ticketCode, ticketPattern, branchPatterns, repos, environments, scanFullProject, secrets, room,
        docs, jira, c);
  }
}
