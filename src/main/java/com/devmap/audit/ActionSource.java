package com.devmap.audit;

import java.util.function.Supplier;

/**
 * FR-221: where the PMO's action came from, for history.md and the audit log only (never shown as a label in the room). The
 * Telegram router runs the very same service calls the browser does inside {@link #run}; services stay unaware of the channel.
 */
public final class ActionSource {

  public static final String TELEGRAM = "telegram";

  private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

  private ActionSource() {
  }

  /** null = the PMO's own machine (browser or CLI), the default. */
  public static String current() {
    return CURRENT.get();
  }

  public static <T> T run(String source, Supplier<T> work) {
    String before = CURRENT.get();
    CURRENT.set(source);
    try {
      return work.get();
    } finally {
      CURRENT.set(before);
    }
  }
}
