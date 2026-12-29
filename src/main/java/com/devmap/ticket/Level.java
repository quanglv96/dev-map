package com.devmap.ticket;

import java.util.Locale;

/**
 * BRD §9.1: how a ticket is worked. The first three need no code (flow "assist": no branch, repo, gate or push); the others are the
 * {@link RiskLevel} of a code ticket: small, usual and risky changes.
 */
public enum Level {
  ASK("Hỏi"), DOC("Tài liệu"), SCAN("Quét"), LIGHT("Sửa nhỏ"), STANDARD("Sửa thường"), DEEP("Sửa rủi ro");

  private final String label;

  Level(String label) {
    this.label = label;
  }

  public String label() {
    return label;
  }

  public boolean assist() {
    return ordinal() < LIGHT.ordinal();
  }

  /** null for a level that has no code to risk. */
  public RiskLevel risk() {
    return assist() ? null : RiskLevel.valueOf(name());
  }

  public static Level parse(String code) {
    try {
      return valueOf(code.strip().toUpperCase(Locale.ROOT));
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("Mức phải là ASK, DOC, SCAN, LIGHT, STANDARD hoặc DEEP: " + code);
    }
  }

  public static Level of(Task t) {
    return t.assist() ? parse(t.checks().getOrDefault(Task.WORK, ASK.name())) : valueOf(t.riskLevel().name());
  }
}
