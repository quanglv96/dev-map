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

  // ponytail: keyword scan of the ticket's documents and changed paths; a real schema/contract diff if it misses too often
  private static final Pattern CONTRACT = Pattern.compile("(?iu)(migration|flyway|liquibase|changelog|\\.sql\\b"
      + "|(create|alter|drop)\\s+table|thêm cột|đổi cột|xoá cột|db schema|schema db|openapi|swagger|\\.proto\\b)");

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
   * FR-103: a sensitive module (config room.sensitive_modules) named in the repos or the text → DEEP; a DB table, migration file or
   * OpenAPI/proto contract in the text, or two services or more → at least STANDARD. text: analysis.md, plan.md and changed paths.
   */
  public static Floor floor(Collection<String> repos, String text, Collection<String> sensitive) {
    String all = (String.join(" ", repos) + "\n" + text).toLowerCase(Locale.ROOT);
    for (String m : sensitive) {
      if (!m.isBlank() && Pattern.compile("(?<![a-z0-9])" + Pattern.quote(m.toLowerCase(Locale.ROOT)) + "(?![a-z0-9])").matcher(all)
          .find()) {
        return new Floor(DEEP, "chạm module nhạy cảm " + m);
      }
    }
    var c = CONTRACT.matcher(text);
    if (c.find()) {
      return new Floor(STANDARD, "chạm DB, migration hoặc contract API (" + c.group(1).strip() + ")");
    }
    if (repos.size() >= 2) {
      return new Floor(STANDARD, "chạm " + repos.size() + " service");
    }
    return new Floor(LIGHT, null);
  }
}
