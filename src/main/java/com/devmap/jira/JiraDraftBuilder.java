package com.devmap.jira;

import com.devmap.config.JiraConfig;
import com.devmap.secret.SecretMasker;
import com.devmap.secret.SecretsConfig;
import com.devmap.ticket.Brief;
import com.devmap.ticket.DocFormat;
import com.devmap.ticket.PlanItems;
import com.devmap.ticket.Task;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * PROMPT_JIRA FR-170 → FR-172: the issue tree of a ticket, built from the documents it already has and nothing else (no LLM call):
 * <ul>
 *   <li>under the split thresholds: one issue of the ticket's type;</li>
 *   <li>over them: the parent issue plus one sub-task per T-n;</li>
 *   <li>over the epic thresholds: an Epic, one Story per group (T-n "Nhóm" column, else its repo), the sub-tasks under them;</li>
 *   <li>under an existing parent issue the PMO gave at creation (mode subtask): one sub-task per T-n, or one for the ticket itself
 *   when the plan has none; the parent is never created nor edited.</li>
 * </ul>
 * Every text goes through {@link JiraFormat#strip} and the secret filter here, before the PMO sees it. The week label is not part of
 * the draft: it depends on the day the PMO pushes (FR-186), the push adds it.
 */
public final class JiraDraftBuilder {

  public static final String EPIC = "EPIC";
  public static final String PARENT = "PARENT";
  public static final String STORY = "STORY";
  public static final String SUBTASK = "SUBTASK";
  /** The parent issue that already exists on Jira: shown on the card, never sent. */
  public static final String EXISTING = "EXISTING";
  /** Ref of the ticket's own sub-task under an existing parent when plan.md has no T-n. */
  public static final String TICKET = "ticket";

  /**
   * One issue of the tree. ref: "epic", "main", "G:&lt;group&gt;" or the T-n id; refs: the T-n ids it covers (several after the PMO
   * merges items); parent: ref of the issue above. src: hash of what DevMap built for this ref, the baseline that tells later whether
   * the plan changed (FR-180); null for an item the PMO made by splitting.
   */
  public record Item(String ref, List<String> refs, String kind, String parent, String title, String issueType, String description,
      List<String> components, List<String> labels, List<String> acs, Double estimateDays, List<String> dependsOn, String repo,
      String src) {

    public Item {
      refs = refs == null || refs.isEmpty() ? List.of(ref) : List.copyOf(refs);
      components = components == null ? List.of() : List.copyOf(components);
      labels = labels == null ? List.of() : List.copyOf(labels);
      acs = acs == null ? List.of() : List.copyOf(acs);
      dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
      title = title == null ? "" : title;
      description = description == null ? "" : description;
      repo = repo == null ? "" : repo;
    }

    public boolean top() {
      return EPIC.equals(kind) || PARENT.equals(kind) || EXISTING.equals(kind);
    }

    Item with(String newTitle, String newDescription, List<String> newLabels) {
      return new Item(ref, refs, kind, parent, newTitle, issueType, newDescription, components, newLabels, acs, estimateDays, dependsOn,
          repo, src);
    }
  }

  /** mode: single | split | epic; reasons: why that mode, in the PMO's words. */
  public record Draft(String mode, List<Item> items, List<String> reasons) {
  }

  private JiraDraftBuilder() {
  }

  /** A Jira label has no spaces. */
  static String label(String s) {
    return s.strip().replaceAll("\\s+", "-");
  }

  /**
   * Only labels the PMO configured: the risk label when one is set for the ticket's level (none by default). The week label is added
   * at push time (FR-186). DevMap adds no label of its own; jira.json is what tells which issue belongs to which T-n.
   */
  public static List<String> baseLabels(Task task, JiraConfig cfg) {
    String risk = cfg.riskLabels().get(task.riskLevel() == null ? "STANDARD" : task.riskLevel().name());
    return risk == null || risk.isBlank() ? List.of() : List.of(label(risk));
  }

  public static Draft build(Task task, String analysis, String plan, JiraConfig cfg, SecretMasker masker, SecretsConfig secrets) {
    return build(task, analysis, plan, cfg, masker, secrets, null);
  }

  /** parent: key of an existing issue the ticket goes under (null = DevMap makes the top issue). */
  public static Draft build(Task task, String analysis, String plan, JiraConfig cfg, SecretMasker masker, SecretsConfig secrets,
      String parent) {
    List<PlanItems.Item> items = PlanItems.parse(plan).stream().map(JiraDraftBuilder::withoutTestNote).toList();
    Map<String, String> acText = new LinkedHashMap<>();
    String req = analysis == null ? "" : Brief.withoutTests(analysis);
    DocFormat.objects(Brief.nameOf(req), req).stream().filter(o -> o.id().startsWith("AC-"))
        .forEach(o -> acText.put(o.id(), oneLine(o.text().replaceAll("\\|\\s*" + Brief.WAITING + "\\s*\\|\\s*$", "|"), o.id())));
    Set<String> repos = new LinkedHashSet<>();
    items.stream().map(PlanItems.Item::repo).filter(r -> !r.isBlank()).forEach(repos::add);
    if (repos.isEmpty()) {
      repos.addAll(task.repos());
    }
    double days = items.stream().map(PlanItems.Item::estimateDays).filter(java.util.Objects::nonNull).mapToDouble(Double::doubleValue)
        .sum();
    Set<String> groups = new LinkedHashSet<>();
    items.stream().map(PlanItems.Item::group).filter(g -> !g.isBlank()).forEach(groups::add);
    JiraConfig.Split sp = cfg.split();
    List<String> reasons = new ArrayList<>();
    if (repos.size() >= sp.minRepos()) {
      reasons.add(repos.size() + " repo (ngưỡng " + sp.minRepos() + ")");
    }
    if (items.size() >= sp.minItems()) {
      reasons.add(items.size() + " việc T-n (ngưỡng " + sp.minItems() + ")");
    }
    if (days > sp.maxEstimateDays()) {
      reasons.add("ước lượng " + trim(days) + " ngày (ngưỡng " + trim(sp.maxEstimateDays()) + ")");
    }
    if (parent != null) { // sub-tasks cannot nest: everything goes one level under the parent, thresholds do not apply
      reasons.clear();
      reasons.add("dưới issue cha " + parent);
    }
    boolean split = !items.isEmpty() && !reasons.isEmpty();
    boolean epic = parent == null && split && (repos.size() >= sp.epicMinServices() || groups.size() >= 2);
    if (epic) {
      reasons.add(repos.size() >= sp.epicMinServices() ? repos.size() + " service (ngưỡng Epic " + sp.epicMinServices() + ")"
          : groups.size() + " nhóm tính năng");
    }
    Text text = new Text(masker, secrets);
    String parentType = cfg.issueTypes().getOrDefault(task.type(), "Task");
    String parentDescription = parentDescription(analysis, plan);
    List<Item> out = new ArrayList<>();
    if (parent != null) {
      out.add(new Item("main", null, EXISTING, null, parent, "", "", List.of(), List.of(), List.of(), null, List.of(), "", null));
      if (items.isEmpty()) {
        out.add(item(task, cfg, text, TICKET, SUBTASK, "main", task.title(), cfg.issueTypes().get("TASK_ITEM"), parentDescription,
            new ArrayList<>(repos), List.of(), null, List.of(), ""));
        return new Draft("subtask", out, reasons);
      }
    }
    String top = epic ? "epic" : "main";
    if (parent == null) {
      out.add(item(task, cfg, text, top, epic ? EPIC : PARENT, null, task.title(),
          epic ? cfg.issueTypes().get("LARGE") : parentType, parentDescription, new ArrayList<>(repos), allAcs(items), null, List.of(),
          ""));
    }
    if (!split) {
      return new Draft("single", out, List.of(items.isEmpty() ? "plan.md chưa có việc T-n" : "dưới ngưỡng chia task"));
    }
    Map<String, String> groupOf = new LinkedHashMap<>();
    if (epic) {
      Map<String, List<PlanItems.Item>> byGroup = new LinkedHashMap<>();
      for (PlanItems.Item i : items) {
        String g = !i.group().isBlank() ? i.group() : !i.repo().isBlank() ? i.repo() : "khác";
        byGroup.computeIfAbsent(g, k -> new ArrayList<>()).add(i);
        groupOf.put(i.id(), "G:" + g);
      }
      byGroup.forEach((g, list) -> {
        StringBuilder d = new StringBuilder("## Nhóm " + g + "\n\n");
        list.forEach(i -> d.append("- ").append(i.id()).append(": ").append(i.title().isBlank() ? i.text() : i.title())
            .append(i.description().isBlank() ? "" : " – " + i.description()).append('\n'));
        d.append(acList(allAcs(list), acText));
        Set<String> comps = new LinkedHashSet<>();
        list.stream().map(PlanItems.Item::repo).filter(r -> !r.isBlank()).forEach(comps::add);
        out.add(item(task, cfg, text, "G:" + g, STORY, "epic", task.title() + " – " + g, parentType, d.toString(),
            new ArrayList<>(comps), allAcs(list), null, List.of(), ""));
      });
    }
    for (PlanItems.Item i : items) {
      StringBuilder d = new StringBuilder();
      if (!i.description().isBlank()) {
        d.append("## Mô tả\n\n").append(i.description().replace("<br>", "\n")).append("\n\n");
      }
      d.append("## Thông tin\n\n");
      d.append("- Việc: ").append(i.title().isBlank() ? i.text() : i.title()).append('\n');
      if (!i.repo().isBlank()) {
        d.append("- Repo: ").append(i.repo()).append('\n');
      }
      if (!i.files().isBlank()) {
        d.append("- File/class/hàm: ").append(i.files()).append('\n');
      }
      d.append('\n').append(acList(i.acs(), acText));
      out.add(item(task, cfg, text, i.id(), SUBTASK, epic ? groupOf.get(i.id()) : "main", i.title().isBlank() ? i.text() : i.title(),
          cfg.issueTypes().get("TASK_ITEM"), d.toString(), i.repo().isBlank() ? List.of() : List.of(i.repo()), i.acs(),
          i.estimateDays(), i.dependsOn().stream().filter(dep -> items.stream().anyMatch(x -> x.id().equals(dep))).toList(), i.repo()));
    }
    return new Draft(parent != null ? "subtask" : epic ? "epic" : "split", out, reasons);
  }

  /** "; test TC-12, TC-15:" / " test bằng MockMvc … : TC-3..TC-11": the plan's test notes stay out of Jira. */
  private static final Pattern TEST_NOTE = Pattern.compile(
      "\\s*[;,–-]?\\s*\\b(?:test|kiểm thử)\\b[^|\\n]*?TC-\\d+(?:\\s*(?:\\.\\.\\.?|,|–|→|-|đến)\\s*(?:TC-)?\\d+)*\\s*[:;.]?",
      Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

  static String stripTestNote(String s) {
    return TEST_NOTE.matcher(s).replaceAll("").strip();
  }

  private static PlanItems.Item withoutTestNote(PlanItems.Item i) {
    return new PlanItems.Item(i.id(), i.repo(), stripTestNote(i.title()), stripTestNote(i.description()), i.files(), i.acs(),
        i.dependsOn(), i.estimateDays(), i.group(), i.jira(), stripTestNote(i.text()), i.reuse(), i.create(), i.diff());
  }

  private static Item item(Task task, JiraConfig cfg, Text text, String ref, String kind, String parent, String title, String type,
      String description, List<String> repos, List<String> acs, Double estimate, List<String> deps, String repo) {
    String t = clip(text.of(cfg.prefixed(title.replaceAll("\\s+", " "))), 250);
    String d = text.of(description);
    List<String> comps = repos.stream().map(r -> cfg.components().getOrDefault(r, "")).filter(c -> !c.isBlank()).distinct().toList();
    return new Item(ref, List.of(ref), kind, parent, t, type, d, comps, baseLabels(task, cfg), acs, estimate, deps, repo,
        DocFormat.hash(t + "\n" + d));
  }

  /** The parent's description (FR-171): Tóm tắt, Phạm vi and the AC table of analysis.md; plan.md's summary when there is none. */
  static String parentDescription(String analysis, String plan) {
    StringBuilder d = new StringBuilder();
    String req = analysis == null ? "" : Brief.withoutTests(analysis);
    boolean brief = Brief.nameOf(req).equals(Brief.DOC);
    for (String[] s : new String[][] {{brief ? "lam-gi" : "tom-tat", "Tóm tắt"}, {brief ? "khong-lam" : "pham-vi", "Phạm vi"},
        {"ac", "Tiêu chí nghiệm thu"}}) {
      DocFormat.Section sec = req.isBlank() ? null : DocFormat.section(Brief.nameOf(req), req, s[0]);
      if (sec != null && !sec.text().isBlank()) {
        d.append("## ").append(s[1]).append("\n\n").append(sec.text().strip()).append("\n\n");
      }
    }
    if (d.length() == 0 && plan != null) {
      DocFormat.Section sec = DocFormat.section("plan.md", plan, "tom-tat");
      if (sec != null) {
        d.append("## Tóm tắt\n\n").append(sec.text().strip()).append('\n');
      }
    }
    return d.toString().strip();
  }

  private static String acList(List<String> acs, Map<String, String> acText) {
    if (acs.isEmpty()) {
      return "";
    }
    StringBuilder d = new StringBuilder("## Tiêu chí nghiệm thu\n\n");
    acs.forEach(a -> d.append("- ").append(a).append(acText.containsKey(a) ? ": " + acText.get(a) : "").append('\n'));
    return d.toString();
  }

  private static List<String> allAcs(List<PlanItems.Item> items) {
    Set<String> out = new LinkedHashSet<>();
    items.forEach(i -> out.addAll(i.acs()));
    return List.copyOf(out);
  }

  /** An AC table row "| AC-1 | khi | thì | BR-2 |" as "khi → thì (BR-2)". */
  private static String oneLine(String def, String id) {
    String s = def.split("\n")[0].replaceFirst("^[|\\-*#\\s]*\\**`?" + id + "`?\\**\\s*[|:.]?", "").replaceAll("\\|\\s*$", "");
    List<String> cells = java.util.Arrays.stream(s.split("\\|")).map(String::strip).filter(c -> !c.isEmpty()).toList();
    return cells.size() >= 2 ? String.join(" → ", cells.subList(0, 2))
        + (cells.size() > 2 ? " (" + String.join(", ", cells.subList(2, cells.size())) + ")" : "") : s.strip();
  }

  static String clip(String s, int max) {
    return s.length() <= max ? s : s.substring(0, max - 1) + "…";
  }

  private static String trim(double d) {
    return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(Math.round(d * 100) / 100.0);
  }

  /** FR-172 for every text of the draft: strip code and paths, then mask secrets. */
  record Text(SecretMasker masker, SecretsConfig secrets) {
    String of(String s) {
      return masker.mask(JiraFormat.strip(s), secrets).text();
    }
  }
}
