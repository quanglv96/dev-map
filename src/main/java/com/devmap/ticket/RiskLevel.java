package com.devmap.ticket;

import java.util.Collection;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * FR-102: how carefully a ticket goes through the flow. LIGHT skips the solution gate, STANDARD and DEEP pass both gates. The hard
 * rule (FR-103) is the lowest level an agent may set; only the PMO goes below it.
 */
public enum RiskLevel {
  LIGHT, STANDARD, DEEP;

  /** The level the hard rule demands, and why (reason is null for LIGHT). */
  public record Floor(RiskLevel level, String reason) {
  }

  /** BR-38: more source files than this is no small change any more. */
  static final int SMALL_FILES = 5;
  private static final Pattern SCHEMA_FILE = Pattern.compile("(?i)((^|/)(migrations?|flyway|liquibase|changelogs?)/|\\.sql$)");
  private static final Pattern SCHEMA_LINE = Pattern.compile("(?i)\\b(create|alter|drop)\\s+table\\b|@(Entity|Table|Column|JoinColumn)\\b");
  private static final Pattern SECURITY = Pattern.compile("@(PreAuthorize|PostAuthorize|Secured|RolesAllowed|PermitAll)\\b"
      + "|\\b(SecurityFilterChain|hasRole|hasAnyRole|hasAuthority|permitAll|authorizeHttpRequests)\\b");
  private static final Pattern API_FILE = Pattern.compile("(?i)((openapi|swagger)[^/]*\\.(ya?ml|json)$|\\.(proto|graphqls?)$)");
  private static final Pattern API_LINE = Pattern.compile("@(Get|Post|Put|Delete|Patch|Request)Mapping\\b");

  public static RiskLevel parse(String code) {
    try {
      return valueOf(code.strip().toUpperCase(Locale.ROOT));
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("Mức rủi ro phải là LIGHT, STANDARD hoặc DEEP: " + code);
    }
  }

  public RiskLevel max(RiskLevel other) {
    return other != null && other.ordinal() > ordinal() ? other : this;
  }

  /**
   * FR-103 / BR-38: what the change itself demands, never words of a document. diff: git diff of every repo of the ticket ("" while
   * there is no code). Schema, permissions or a sensitive module (config room.sensitive_modules) → DEEP; an API contract, two
   * services or many files → STANDARD. Tests do not count.
   */
  public static Floor floor(Collection<String> repos, String diff, Collection<String> sensitive) {
    Floor out = new Floor(LIGHT, null);
    for (String repo : repos) {
      out = higher(out, sensitive(repo, sensitive));
    }
    if (repos.size() >= 2) {
      out = higher(out, new Floor(STANDARD, "chạm " + repos.size() + " service"));
    }
    java.util.Set<String> files = new java.util.LinkedHashSet<>();
    String file = null;
    for (String line : diff.split("\n")) {
      if (line.startsWith("diff --git ")) {
        file = line.substring(line.lastIndexOf(" b/") + 3);
        if (TicketGitService.isTestFile(file)) {
          file = null;
          continue;
        }
        files.add(file);
        out = higher(out, sensitive(file, sensitive));
        if (SCHEMA_FILE.matcher(file).find()) {
          out = higher(out, new Floor(DEEP, "đổi schema hoặc dữ liệu (" + file + ")"));
        } else if (API_FILE.matcher(file).find()) {
          out = higher(out, new Floor(STANDARD, "đổi contract API (" + file + ")"));
        }
      } else if (file != null && (line.startsWith("+") && !line.startsWith("+++") || line.startsWith("-") && !line.startsWith("---"))) {
        if (SCHEMA_LINE.matcher(line).find()) {
          out = higher(out, new Floor(DEEP, "đổi schema hoặc dữ liệu (" + file + ")"));
        } else if (SECURITY.matcher(line).find()) {
          out = higher(out, new Floor(DEEP, "đổi phân quyền (" + file + ")"));
        } else if (API_LINE.matcher(line).find()) {
          out = higher(out, new Floor(STANDARD, "đổi API (" + file + ")"));
        }
      }
    }
    return files.size() > SMALL_FILES ? higher(out, new Floor(STANDARD, "sửa " + files.size() + " file")) : out;
  }

  private static Floor higher(Floor a, Floor b) {
    return b != null && b.level().ordinal() > a.level().ordinal() ? b : a;
  }

  private static Floor sensitive(String name, Collection<String> sensitive) {
    return sensitive.stream().filter(m -> !m.isBlank() && Pattern.compile("(?<![a-z0-9])" + Pattern.quote(m.toLowerCase(Locale.ROOT))
        + "(?![a-z0-9])").matcher(name.toLowerCase(Locale.ROOT)).find()).findFirst().map(m -> new Floor(DEEP, "chạm module nhạy cảm " + m))
        .orElse(null);
  }
}
