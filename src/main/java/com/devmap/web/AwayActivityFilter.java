package com.devmap.web;

import com.devmap.telegram.AwayModeService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * FR-206: the PMO answered on this machine, so away mode turns itself off. Any successful write to a project from the browser counts
 * (room message, decision, pause, resume, cancel, risk, bug report, document edit…); except the background pull the project page
 * sends on opening. Reading, scrolling or tab focus are not writes. Telegram actions call the services directly and never pass here.
 */
@Component
public class AwayActivityFilter extends OncePerRequestFilter {

  private static final Set<String> WRITES = Set.of("POST", "PUT", "DELETE");
  private static final Pattern PROJECT = Pattern.compile("^/api/projects/[^/]+(/.*)?$");
  private static final Pattern NOT_A_RESPONSE = Pattern.compile("^/api/projects/[^/]+/sync/pull$");

  private final AwayModeService away;

  public AwayActivityFilter(AwayModeService away) {
    this.away = away;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
      throws ServletException, IOException {
    chain.doFilter(req, res);
    String uri = req.getRequestURI();
    if (WRITES.contains(req.getMethod()) && res.getStatus() < 400 && PROJECT.matcher(uri).matches()
        && !NOT_A_RESPONSE.matcher(uri).matches()) {
      away.machineActivity();
    }
  }
}
