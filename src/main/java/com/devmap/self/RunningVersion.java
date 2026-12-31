package com.devmap.self;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import org.springframework.stereotype.Component;

/** Which code this DevMap was built from (git.properties, written by the build). */
@Component
public class RunningVersion {

  /** commit null: built outside git; dirty: with files not committed yet, so the commit does not say everything. */
  public record Version(String commit, boolean dirty, String built) {

    @Override
    public String toString() {
      return (commit == null ? "không rõ commit" : commit.substring(0, Math.min(8, commit.length())))
          + (dirty ? " + thay đổi chưa commit" : "") + (built == null ? "" : ", build " + built);
    }
  }

  public Version get() {
    Properties p = new Properties();
    try (InputStream in = RunningVersion.class.getResourceAsStream("/git.properties")) {
      if (in != null) {
        p.load(in);
      }
    } catch (IOException e) {
      // unknown, which the page says
    }
    return new Version(p.getProperty("git.commit.id.full", p.getProperty("git.commit.id")), "true".equals(p.getProperty("git.dirty")),
        p.getProperty("git.build.time"));
  }
}
