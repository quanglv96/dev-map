package com.devmap.config;

import java.util.List;
import java.util.Map;

/**
 * {@code clean_code:} in config.yml (FR-252): how small and plain the code of a ticket must be. Every check has its own switch:
 * "off" for the ones with a level (off | warn | error), 0 for the ones with a number. An old config.yml without the section gets
 * the defaults of the SRS.
 */
public record CleanCodeConfig(Boolean enabled, Utilities utilities, Gate gate, Simplify simplify, Hooks hooks) {

  public static final List<String> LEVELS = List.of("off", "warn", "error");
  public static final CleanCodeConfig DEFAULT = new CleanCodeConfig(null, null, null, null, null);
  public static final CleanCodeConfig OFF = new CleanCodeConfig(false, null, null, null, null);

  /** FR-224 / FR-225: what counts as shared code and how much of it an agent prompt carries. */
  public record Utilities(List<String> sharedPaths, Integer minCallersToBeShared, List<String> excludePaths, Integer maxTokensPerRepo) {
    public Utilities {
      sharedPaths = sharedPaths == null ? List.of("**/util/**", "**/common/**", "**/shared/**", "**/helper/**") : List.copyOf(sharedPaths);
      minCallersToBeShared = minCallersToBeShared == null || minCallersToBeShared < 1 ? 3 : minCallersToBeShared;
      excludePaths = excludePaths == null ? List.of() : List.copyOf(excludePaths);
      maxTokensPerRepo = maxTokensPerRepo == null || maxTokensPerRepo < 0 ? 1500 : maxTokensPerRepo;
    }
  }

  public record Complexity(Integer max, Integer maxIncrease) {
    public Complexity {
      max = max == null || max < 0 ? 15 : max;
      maxIncrease = maxIncrease == null || maxIncrease < 0 ? 5 : maxIncrease;
    }
  }

  public record Duplication(Integer minLines, Integer minTokens) {
    public Duplication {
      minLines = minLines == null || minLines < 0 ? 10 : minLines;
      minTokens = minTokens == null || minTokens < 0 ? 75 : minTokens;
    }
  }

  /** publicApiPaths: globs of library code whose public methods are called from outside the project (FR-232). */
  public record Gate(String unusedNewFunction, String unplannedCreation, Complexity cognitiveComplexity, Integer methodLength,
      Integer nestingDepth, Duplication duplication, String speculativeAbstraction, Integer diffOverEstimatePct, String uncoveredNewLines,
      String layering, List<String> entryPointAnnotations, List<String> publicApiPaths) {
    public Gate {
      unusedNewFunction = level(unusedNewFunction, "error");
      unplannedCreation = level(unplannedCreation, "error");
      cognitiveComplexity = cognitiveComplexity == null ? new Complexity(null, null) : cognitiveComplexity;
      methodLength = methodLength == null || methodLength < 0 ? 60 : methodLength;
      nestingDepth = nestingDepth == null || nestingDepth < 0 ? 4 : nestingDepth;
      duplication = duplication == null ? new Duplication(null, null) : duplication;
      speculativeAbstraction = level(speculativeAbstraction, "warn");
      diffOverEstimatePct = diffOverEstimatePct == null || diffOverEstimatePct < 0 ? 50 : diffOverEstimatePct;
      uncoveredNewLines = level(uncoveredNewLines, "warn");
      layering = level(layering, "error");
      entryPointAnnotations = entryPointAnnotations == null ? List.of("RestController", "Scheduled", "EventListener", "KafkaListener")
          : List.copyOf(entryPointAnnotations);
      publicApiPaths = publicApiPaths == null ? List.of() : List.copyOf(publicApiPaths);
    }
  }

  /** runOn: risk levels where the simplify step always runs; elsewhere only when the gate has something to say (FR-241). */
  public record Simplify(List<String> runOn) {
    public Simplify {
      runOn = runOn == null ? List.of("STANDARD", "DEEP") : List.copyOf(runOn);
    }
  }

  /**
   * FR-251: after every file edit of Dev. formatCommands / lintCommands: file extension → command with {file}, replacing the
   * built-in choice for that extension ("" turns it off).
   */
  public record Hooks(Boolean formatOnEdit, Boolean lintOnEdit, Map<String, String> formatCommands, Map<String, String> lintCommands) {
    public Hooks {
      formatOnEdit = formatOnEdit == null || formatOnEdit;
      lintOnEdit = lintOnEdit == null || lintOnEdit;
      formatCommands = formatCommands == null ? Map.of() : Map.copyOf(formatCommands);
      lintCommands = lintCommands == null ? Map.of() : Map.copyOf(lintCommands);
    }
  }

  public CleanCodeConfig {
    enabled = enabled == null || enabled;
    utilities = utilities == null ? new Utilities(null, null, null, null) : utilities;
    gate = gate == null ? new Gate(null, null, null, null, null, null, null, null, null, null, null, null) : gate;
    simplify = simplify == null ? new Simplify(null) : simplify;
    hooks = hooks == null ? new Hooks(null, null, null, null) : hooks;
  }

  public CleanCodeConfig withSimplify(List<String> runOn) {
    return new CleanCodeConfig(enabled, utilities, gate, new Simplify(runOn), hooks);
  }

  /** YAML reads a bare off as false. */
  private static String level(String v, String def) {
    String s = v == null || v.isBlank() ? def : v.strip().toLowerCase(java.util.Locale.ROOT);
    return s.equals("false") ? "off" : s;
  }
}
