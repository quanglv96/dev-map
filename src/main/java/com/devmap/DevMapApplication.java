package com.devmap;

import com.devmap.cli.DevMapCommand;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Single entry point: every invocation of devmap.jar goes through the Picocli command tree. */
@SpringBootApplication
public class DevMapApplication {

  public static void main(String[] args) {
    // PROMPT_JIRA §4: Jira calls go through the system's HTTP proxy (read once, when the default ProxySelector loads)
    System.setProperty("java.net.useSystemProxies", "true");
    DevMapCommand.run(args);
  }
}
