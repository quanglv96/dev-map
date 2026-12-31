package com.devmap.config;

/**
 * SD-19 → SD-21: this process is a build being tried out beside the real DevMap, on a home and sample data of its own. Whatever would
 * reach the outside world asks here first.
 */
public final class Trial {

  private Trial() {
  }

  public static boolean on() {
    return Boolean.getBoolean("devmap.trial");
  }

  public static void refuse(String what) {
    if (on()) {
      throw new IllegalStateException("Bản thử: " + what + " đã tắt");
    }
  }
}
