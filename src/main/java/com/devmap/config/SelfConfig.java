package com.devmap.config;

import java.util.Map;
import java.util.TreeMap;

/**
 * self.yml in the data folder of the project that is DevMap itself (SD-01): its presence is what makes the project "devmap", on every
 * machine that has the folder. Kept out of config.yml so an older DevMap still reads that file.
 *
 * @param costLimitUsd SD-29: a ticket that cost this much stops and asks the PMO
 * @param fullCommand SD-05: the whole check, run once in the background before the PMO can push
 * @param issued SD-14: highest number ever given per kind of BRD code
 */
public record SelfConfig(Double costLimitUsd, String fullCommand, Integer fullMinutes, Map<String, Integer> issued) {

  public static final SelfConfig DEFAULT = new SelfConfig(null, null, null);

  public SelfConfig(Double costLimitUsd, String fullCommand, Integer fullMinutes) {
    this(costLimitUsd, fullCommand, fullMinutes, null);
  }

  public SelfConfig withIssued(Map<String, Integer> top) {
    return new SelfConfig(costLimitUsd, fullCommand, fullMinutes, top);
  }

  public SelfConfig {
    costLimitUsd = costLimitUsd == null || costLimitUsd <= 0 ? 15.0 : costLimitUsd;
    fullCommand = fullCommand == null || fullCommand.isBlank() ? "mvn -B verify" : fullCommand;
    fullMinutes = fullMinutes == null || fullMinutes < 1 ? 60 : fullMinutes;
    issued = issued == null ? Map.of() : new TreeMap<>(issued);
  }
}
