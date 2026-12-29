package com.devmap.env;

import java.util.List;

/**
 * BR-31: one thing the gate of a repo needs and this machine does not have, as the approval card shows it.
 *
 * @param key what it is, stable while the need stays the same: "jdk:21", "libs:order-service", "var:order-service:DB_URL"
 * @param kind jdk | node | maven | python | libs | var | service | other
 * @param version null for a tool = the project does not say which version, the PMO is asked (BR-30)
 * @param basis where the project says so: "order-service/pom.xml: java.version"
 * @param source where it is downloaded from, null when nothing is
 * @param place where it is put
 * @param guide how to do it by hand (BR-31 "Tôi tự cài")
 * @param repo repo that needs it
 * @param dir folder of the service in the repo ("" = the repo itself); file or services for kind "service" are in items
 */
public record Need(String key, String kind, String name, String version, String basis, String source, String place, String guide,
    String repo, String dir, List<String> items) {

  public static final List<String> TOOLS = List.of("jdk", "node", "maven", "python");

  public Need {
    items = items == null ? List.of() : List.copyOf(items);
  }

  public boolean tool() {
    return TOOLS.contains(kind);
  }

  /** DevMap can do it after one approval, with nothing more to type. */
  public boolean ready() {
    return tool() && version != null || kind.equals("libs") || kind.equals("service");
  }

  /** The PMO has to type something first: the version of a tool, the value of a variable. */
  public boolean asks() {
    return tool() && version == null || kind.equals("var");
  }

  /** "JDK 21 (order-service/pom.xml: java.version)" */
  public String text() {
    return name + (version == null ? tool() ? " (dự án không ghi phiên bản)" : "" : " " + version)
        + (basis == null ? "" : " (" + basis + ")");
  }
}
