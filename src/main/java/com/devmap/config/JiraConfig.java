package com.devmap.config;

import java.time.LocalDate;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code jira:} in config.yml (PROMPT_JIRA FR-161 → FR-169, FR-186): everything about the Jira integration of a project that is not a
 * secret, so it syncs between machines. Email and token live in the OS key store of each machine (JiraSecrets), never here.
 * Every field has a default: an old config.yml without the section means "Jira off".
 * <ul>
 *   <li>assignee: "me" = the account of the token (default), "" = nobody, else an account id (Cloud) or user name (Server).</li>
 *   <li>estimateField: "" = not sent, "timetracking" = original estimate in hours, else a custom field id that takes days.</li>
 *   <li>epicLinkField: Server/DC only, the Epic Link custom field; "" = found from the field list.</li>
 *   <li>statusHints: ticket status → the Jira status the ticket "should" have (FR-183, display only).</li>
 *   <li>titlePrefix: put before the summary of every issue DevMap creates (default "[BE]", "" = none).</li>
 * </ul>
 */
public record JiraConfig(
    Boolean enabled,
    String type,
    String url,
    String projectKey,
    Map<String, String> issueTypes,
    Map<String, String> components,
    Map<String, String> riskLabels,
    WeekLabel weekLabel,
    Map<String, String> requiredDefaults,
    Split split,
    String pushAfter,
    Options options,
    String assignee,
    String estimateField,
    String epicLinkField,
    Map<String, String> statusHints,
    String titlePrefix) {

  public static final List<String> TYPES = List.of("cloud", "server");
  public static final List<String> PUSH_AFTER = List.of("analysis", "approval");
  /** Keys of issue_types: the 3 ticket types, one T-n item, a large task. */
  public static final List<String> ISSUE_KEYS = List.of("FEAT", "MAINT", "BUG", "TASK_ITEM", "LARGE");
  public static final Map<String, String> ISSUE_TYPES = ordered("FEAT", "Story", "MAINT", "Task", "BUG", "Bug",
      "TASK_ITEM", "Sub-task", "LARGE", "Epic");
  /** Empty = no risk label: DevMap adds only the labels the PMO configured (the week label by default). */
  public static final Map<String, String> RISK_LABELS = ordered("LIGHT", "", "STANDARD", "", "DEEP", "");
  /** FR-183 default table, ticket status code → Jira status. */
  public static final Map<String, String> STATUS_HINTS = ordered("new", "To Do", "analysis", "To Do", "wait_approval", "To Do",
      "ready", "To Do", "implement", "In Progress", "verify", "In Progress", "wait_confirm", "In Review", "done", "Done");

  /** FR-186: label of the ISO week the PMO pushes in. applyTo all | parent_only; onUpdate keep | add_current. */
  public record WeekLabel(Boolean enabled, String format, String applyTo, String onUpdate) {

    public static final WeekLabel DEFAULT = new WeekLabel(null, null, null, null);

    public WeekLabel {
      enabled = enabled == null || enabled;
      format = format == null || format.isBlank() ? "Week_{w}" : format.strip();
      applyTo = "parent_only".equals(applyTo) ? applyTo : "all";
      onUpdate = "add_current".equals(onUpdate) ? onUpdate : "keep";
    }

    /** ISO 8601 week: {w} no leading zero, {ww} two digits, {yyyy} the week-based year (01/01/2027 is week 53 of 2026). */
    public String label(LocalDate day) {
      int w = day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
      return format.replace("{ww}", String.format("%02d", w)).replace("{w}", String.valueOf(w))
          .replace("{yyyy}", String.valueOf(day.get(IsoFields.WEEK_BASED_YEAR)));
    }

    /** A Jira label has no spaces; the format must name the week. Empty = valid. */
    public List<String> problems() {
      List<String> out = new ArrayList<>();
      if (format.chars().anyMatch(Character::isWhitespace)) {
        out.add("Định dạng nhãn tuần không được có khoảng trắng (label Jira): \"" + format + "\"");
      }
      if (!format.contains("{w}") && !format.contains("{ww}")) {
        out.add("Định dạng nhãn tuần phải có {w} hoặc {ww}");
      }
      return out;
    }
  }

  /** FR-166 thresholds: sub-tasks from minRepos repos, minItems T-n or more than maxEstimateDays; an epic from epicMinServices. */
  public record Split(Integer minRepos, Integer minItems, Double maxEstimateDays, Integer epicMinServices) {

    public static final Split DEFAULT = new Split(null, null, null, null);

    public Split {
      minRepos = minRepos == null || minRepos < 1 ? 2 : minRepos;
      minItems = minItems == null || minItems < 1 ? 4 : minItems;
      maxEstimateDays = maxEstimateDays == null || maxEstimateDays <= 0 ? 2.0 : maxEstimateDays;
      epicMinServices = epicMinServices == null || epicMinServices < 1 ? 4 : epicMinServices;
    }
  }

  /** FR-167. */
  public record Options(Boolean aiTitles, Boolean addPrLink, Boolean statusHint) {

    public static final Options DEFAULT = new Options(null, null, null);

    public Options {
      aiTitles = aiTitles != null && aiTitles;
      addPrLink = addPrLink != null && addPrLink;
      statusHint = statusHint == null || statusHint;
    }
  }

  public static final JiraConfig OFF = new JiraConfig(null, null, null, null, null, null, null, null, null, null, null, null, null,
      null, null, null, null);

  public JiraConfig {
    enabled = enabled != null && enabled;
    type = "server".equals(type) ? type : "cloud";
    url = url == null ? "" : url.strip().replaceFirst("/+$", "");
    projectKey = projectKey == null ? "" : projectKey.strip();
    issueTypes = merged(ISSUE_TYPES, issueTypes);
    components = components == null ? Map.of() : Map.copyOf(components);
    riskLabels = merged(RISK_LABELS, riskLabels);
    weekLabel = weekLabel == null ? WeekLabel.DEFAULT : weekLabel;
    requiredDefaults = requiredDefaults == null ? Map.of() : Map.copyOf(requiredDefaults);
    split = split == null ? Split.DEFAULT : split;
    pushAfter = "approval".equals(pushAfter) ? pushAfter : "analysis";
    options = options == null ? Options.DEFAULT : options;
    assignee = assignee == null ? "me" : assignee.strip();
    estimateField = estimateField == null ? "" : estimateField.strip();
    epicLinkField = epicLinkField == null ? "" : epicLinkField.strip();
    statusHints = merged(STATUS_HINTS, statusHints);
    titlePrefix = titlePrefix == null ? "[BE]" : titlePrefix.strip();
  }

  /** The summary with the title prefix, never twice. */
  public String prefixed(String title) {
    return titlePrefix.isEmpty() || title.startsWith(titlePrefix) ? title : titlePrefix + " " + title;
  }

  /** The same section aimed at another Jira project (a ticket that picked its own project or parent). */
  public JiraConfig withProjectKey(String key) {
    return key == null || key.equals(projectKey) ? this : new JiraConfig(enabled, type, url, key, issueTypes, components, riskLabels,
        weekLabel, requiredDefaults, split, pushAfter, options, assignee, estimateField, epicLinkField, statusHints, titlePrefix);
  }

  public boolean cloud() {
    return "cloud".equals(type);
  }

  /** Link to an issue on the Jira site. */
  public String browse(String key) {
    return url + "/browse/" + key;
  }

  /** Every problem of the section itself (metadata checks are JiraConfigService's); empty = valid. */
  public List<String> problems() {
    List<String> out = new ArrayList<>(weekLabel.problems());
    if (!enabled) {
      return out;
    }
    if (!url.matches("https?://[^\\s/]+.*")) {
      out.add("Jira URL phải bắt đầu bằng https:// (ví dụ https://congty.atlassian.net)");
    }
    if (!projectKey.isEmpty() && !projectKey.matches("[A-Z][A-Z0-9_]+")) {
      out.add("Project key Jira không hợp lệ: " + projectKey);
    }
    riskLabels.values().stream().filter(l -> l.chars().anyMatch(Character::isWhitespace))
        .forEach(l -> out.add("Label rủi ro không được có khoảng trắng: \"" + l + "\""));
    return out;
  }

  private static Map<String, String> merged(Map<String, String> defaults, Map<String, String> given) {
    Map<String, String> out = new LinkedHashMap<>(defaults);
    if (given != null) {
      given.forEach((k, v) -> {
        if (v != null) {
          out.put(k, v.strip());
        }
      });
    }
    return out;
  }

  private static Map<String, String> ordered(String... kv) {
    Map<String, String> out = new LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) {
      out.put(kv[i], kv[i + 1]);
    }
    return java.util.Collections.unmodifiableMap(out);
  }
}
