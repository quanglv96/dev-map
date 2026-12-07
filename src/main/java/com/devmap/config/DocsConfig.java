package com.devmap.config;

import java.util.List;
import java.util.Map;

/**
 * {@code docs:} in config.yml (PROMPT_OPTIMIZE FR-138, FR-143, FR-144, FR-146).
 * <ul>
 *   <li>limits: length limits of ticket documents in estimated tokens (keys summary, tom-tat, ac, br, giai-phap; missing keys keep the
 *   defaults of DocLint).</li>
 *   <li>migrateModel: the cheap model that migrates old documents.</li>
 *   <li>context: role · step → what the prompt loads, in priority order. An item is a document ({@code spec.json}, {@code changes.md}),
 *   a section ({@code plan.md#giai-phap}), {@code graph} (2-hop signatures) or {@code asked} (summary.md is not implied: the sections and
 *   ids the PMO's question names). A key given in config.yml replaces the default list of that key.</li>
 *   <li>budget: role · step → token budget of the prompt; over it, items are dropped from the end of the list, whole.</li>
 *   <li>models: role · step or sync.KIND → model (FR-153); lessonsMax: lessons in the system prompt (FR-150).</li>
 *   <li>glossary: term → short explanation shown on hover in the reader page, added to its built-in table (FR-159).</li>
 * </ul>
 */
public record DocsConfig(Map<String, Integer> limits, String migrateModel, Map<String, List<String>> context,
    Map<String, Integer> budget, Map<String, String> models, Integer lessonsMax, Map<String, String> glossary) {

  public static final DocsConfig DEFAULT = new DocsConfig(null, null, null, null, null, null, null);

  /**
   * FR-153 default routing: role · step or "sync.KIND" → model; absent = Claude Code's default (the strong model) for analysis, code
   * and verification. The cheap model takes the sessions that classify or record: SA weighing a Dev proposal, SA noting the PMO's
   * own code change, Dev reading SA's answer to its proposal or the documents after an undo.
   */
  public static final Map<String, String> MODELS = Map.of("sync.DEV_PROPOSAL", "sonnet", "sync.PMO_CODE_CHANGE", "sonnet",
      "sync.PROPOSAL_RESOLVED", "sonnet", "sync.UNDONE", "sonnet");

  /** FR-144 default table (PROMPT_OPTIMIZE section 3). */
  public static final Map<String, List<String>> CONTEXT = Map.of(
      "sa.first", List.of("spec.json", "summary.md", "graph"),
      "sa.reanalysis", List.of("spec.json", "summary.md", "analysis.md#tom-tat", "analysis.md#br", "analysis.md#ac",
          "plan.md#anh-huong", "graph"),
      "sa.answer", List.of("spec.json", "summary.md", "asked"),
      "sa.verify", List.of("spec.json", "analysis.md#pham-vi", "analysis.md#ac", "analysis.md#case-bien", "changes.md",
          "plan.md#anh-huong"),
      "dev.implement", List.of("spec.json", "plan.md#giai-phap", "plan.md#t", "analysis.md#ac", "analysis.md#case-bien",
          "verify.md#tom-tat", "verify.md#ac-test", "summary.md", "changes.md", "plan.md#d", "asked"),
      "dev.answer", List.of("spec.json", "summary.md", "plan.md#giai-phap", "analysis.md#ac", "asked"),
      "sync", List.of("spec.json", "summary.md", "change", "refs", "location"));

  /** FR-146 default budgets in estimated tokens of the prompt (the static system prompt is cached and not counted). */
  public static final Map<String, Integer> BUDGET = Map.of("sa.first", 6000, "sa.reanalysis", 8000, "sa.answer", 6000,
      "sa.verify", 8000, "dev.implement", 9000, "dev.answer", 6000, "sync", 6000);

  public DocsConfig {
    limits = limits == null ? Map.of() : Map.copyOf(limits);
    migrateModel = migrateModel == null || migrateModel.isBlank() ? "haiku" : migrateModel;
    context = context == null ? Map.of() : Map.copyOf(context); // only the PMO's overrides: config.yml never freezes the defaults
    budget = budget == null ? Map.of() : Map.copyOf(budget);
    models = models == null ? Map.of() : Map.copyOf(models);
    glossary = glossary == null ? Map.of() : Map.copyOf(glossary);
  }

  public DocsConfig(Map<String, Integer> limits, String migrateModel, Map<String, List<String>> context, Map<String, Integer> budget,
      Map<String, String> models, Integer lessonsMax) {
    this(limits, migrateModel, context, budget, models, lessonsMax, null);
  }

  public DocsConfig(Map<String, Integer> limits, String migrateModel) {
    this(limits, migrateModel, null, null, null, null, null);
  }

  public DocsConfig(Map<String, Integer> limits, String migrateModel, Map<String, List<String>> context, Map<String, Integer> budget) {
    this(limits, migrateModel, context, budget, null, null, null);
  }

  /** The model for a step, null for Claude Code's default; "" in config.yml turns a default routing off. */
  public String model(String step) {
    String m = models.containsKey(step) ? models.get(step) : MODELS.get(step);
    return m == null || m.isBlank() ? null : m;
  }

  /** FR-150: lessons.md lines in the cached system prompt (the newest); older ones join a prompt only when their tags match. */
  public int lessonsLimit() {
    return lessonsMax == null || lessonsMax <= 0 ? 40 : lessonsMax;
  }

  public List<String> load(String step) {
    return context.getOrDefault(step, CONTEXT.getOrDefault(step, List.of("spec.json", "summary.md")));
  }

  public int budget(String step) {
    return budget.getOrDefault(step, BUDGET.getOrDefault(step, 6000));
  }
}
