package com.devmap.web;

import com.devmap.view.TicketGuard;
import com.devmap.view.TicketView;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * BR-03 for the web: a request that changes a ticket carries the revision on screen (X-DevMap-Revision) and an action code
 * (X-DevMap-Op). Outdated or while another action runs: 409 with the current summary. Both are optional (CLI, scripts). Talking in the
 * room, writing a document, running the gate and Jira do not decide anything about the status: only the action code counts there.
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class TicketGuardFilter extends OncePerRequestFilter {

  static final String REVISION = "X-DevMap-Revision";
  static final String OP = "X-DevMap-Op";
  private static final Set<String> READS = Set.of("GET", "HEAD", "OPTIONS");
  private static final Pattern TICKET = Pattern.compile("^/api/projects/([^/]+)/tasks/([^/]+)/(.+)$");
  private static final Pattern FREE = Pattern.compile("^(ask|room/send|doc|dev/gate|jira(/.*)?)$");

  private final TicketGuard guard;
  private final ObjectMapper json;

  public TicketGuardFilter(TicketGuard guard, ObjectMapper json) {
    this.guard = guard;
    this.json = json;
  }

  private record Answer(int status, String type, byte[] body) {
  }

  @Override
  protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
      throws ServletException, IOException {
    if (READS.contains(req.getMethod()) || !req.getRequestURI().startsWith("/api/projects/")) {
      chain.doFilter(req, res);
      return;
    }
    Matcher m = TICKET.matcher(req.getRequestURI());
    boolean guarded = m.matches() && !FREE.matcher(m.group(3)).matches();
    Supplier<Answer> work = () -> pass(req, res, chain);
    Answer a;
    try {
      a = guard.once(req.getHeader(OP), guarded ? () -> guard.run(text(m.group(1)), text(m.group(2)), revision(req), work) : work);
    } catch (TicketGuard.Refused e) {
      Map<String, Object> body = new LinkedHashMap<>();
      body.put("error", e.getMessage());
      body.put("view", (TicketView) e.view());
      a = new Answer(HttpServletResponse.SC_CONFLICT, "application/json;charset=UTF-8", json.writeValueAsBytes(body));
    } catch (NoSuchElementException e) {
      a = new Answer(HttpServletResponse.SC_NOT_FOUND, "application/json;charset=UTF-8",
          json.writeValueAsBytes(Map.of("error", String.valueOf(e.getMessage()))));
    } catch (UncheckedIOException e) {
      throw e.getCause();
    }
    res.setStatus(a.status());
    if (a.type() != null) {
      res.setContentType(a.type());
    }
    res.setContentLength(a.body().length);
    res.getOutputStream().write(a.body());
  }

  private static Answer pass(HttpServletRequest req, HttpServletResponse res, FilterChain chain) {
    ContentCachingResponseWrapper kept = new ContentCachingResponseWrapper(res);
    try {
      chain.doFilter(req, kept);
      return new Answer(kept.getStatus(), kept.getContentType(), kept.getContentAsByteArray());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (ServletException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Long revision(HttpServletRequest req) {
    String v = req.getHeader(REVISION);
    return v == null || !v.matches("\\d{1,18}") ? null : Long.valueOf(v);
  }

  private static String text(String part) {
    return URLDecoder.decode(part.replace("+", "%2B"), StandardCharsets.UTF_8);
  }
}
