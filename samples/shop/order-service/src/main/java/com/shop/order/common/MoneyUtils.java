package com.shop.order.common;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Money helpers shared by every layer. */
public final class MoneyUtils {

  private MoneyUtils() {
  }

  /** Rounds an amount to the nearest cent, half up. */
  public static BigDecimal round(BigDecimal amount) {
    return amount.setScale(2, RoundingMode.HALF_UP);
  }
}
