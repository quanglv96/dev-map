package com.shop.order.legacy;

import java.util.List;

/** Old code kept on purpose with violations the clean gate must never report for a ticket that does not touch them (AC-122). */
public class LegacyReport {

  interface Exporter {
    String export(List<String> rows);
  }

  static class CsvExporter implements Exporter {
    @Override
    public String export(List<String> rows) {
      return String.join(",", rows);
    }
  }

  /** Nobody calls it. */
  public int neverCalled() {
    return 42;
  }

  /** locale is never read. */
  public String title(String name, String locale) {
    return "Report " + name;
  }

  /** Cognitive complexity 20. */
  public int score(List<Integer> values, boolean strict, boolean bonus) {
    int total = 0;
    for (Integer v : values) {
      if (v == null) {
        continue;
      }
      if (v > 100) {
        if (strict) {
          for (int i = 0; i < v; i++) {
            if (i % 7 == 0) {
              total += i;
            }
          }
        } else {
          total += 100;
        }
      } else if (bonus && v > 50) {
        total += v * 2;
      }
    }
    return total;
  }

  public String monthly(List<String> rows) {
    StringBuilder sb = new StringBuilder();
    sb.append("== report ==\n");
    int n = 0;
    for (String row : rows) {
      n++;
      sb.append(n);
      sb.append(": ");
      sb.append(row.trim());
      sb.append('\n');
    }
    sb.append("rows: ").append(n);
    sb.append("\n== end ==\n");
    return sb.toString();
  }

  public String yearly(List<String> rows) {
    StringBuilder sb = new StringBuilder();
    sb.append("== report ==\n");
    int n = 0;
    for (String row : rows) {
      n++;
      sb.append(n);
      sb.append(": ");
      sb.append(row.trim());
      sb.append('\n');
    }
    sb.append("rows: ").append(n);
    sb.append("\n== end ==\n");
    return sb.toString();
  }
}
