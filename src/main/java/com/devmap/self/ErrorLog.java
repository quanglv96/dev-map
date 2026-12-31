package com.devmap.self;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.AppenderBase;
import com.devmap.secret.SecretMasker;
import com.devmap.self.SelfRepository.ErrorEntry;
import com.devmap.self.SelfRepository.State;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * SD-06 / SD-08: every error logged with an exception becomes one counted entry per kind and place. Only counts: no ticket, no agent
 * session comes of it (SD-30).
 */
@Component
public class ErrorLog extends AppenderBase<ILoggingEvent> {

  private static final int KEPT = 200;
  private static final int STACK_LINES = 25;
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

  private final SelfRepository repo;
  private final SecretMasker masker;
  private final RunningVersion version;

  public ErrorLog(SelfRepository repo, SecretMasker masker, RunningVersion version) {
    this.repo = repo;
    this.masker = masker;
    this.version = version;
  }

  @PostConstruct
  void attach() {
    if (LoggerFactory.getILoggerFactory() instanceof LoggerContext context) {
      setContext(context);
      start();
      context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).addAppender(this);
    }
  }

  @PreDestroy
  void detach() {
    if (getContext() instanceof LoggerContext context) {
      context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).detachAppender(this);
      stop();
    }
  }

  @Override
  protected void append(ILoggingEvent e) {
    if (e.getLevel().isGreaterOrEqual(Level.ERROR) && e.getThrowableProxy() instanceof ThrowableProxy p) {
      record(p.getThrowable());
    }
  }

  /** The exception behind the wrappers of the servlet container. */
  private static Throwable root(Throwable e) {
    Throwable t = e;
    while (t.getCause() != null && t.getCause() != t && t.getClass().getName().matches("(jakarta|org\\.springframework)\\..*")) {
      t = t.getCause();
    }
    return t;
  }

  public void record(Throwable thrown) {
    try {
      Throwable e = root(thrown);
      String type = e.getClass().getSimpleName();
      String place = place(e.getStackTrace());
      String key = type + " @ " + place;
      String now = LocalDateTime.now().format(TIME);
      String build = String.valueOf(version.get().commit());
      String message = clip(masker.mask(String.valueOf(e.getMessage())).text(), 300);
      String stack = masker.mask(stack(e)).text();
      repo.update(s -> {
        ErrorEntry old = s.errors().stream().filter(x -> x.key().equals(key)).findFirst().orElse(null);
        List<ErrorEntry> all = new ArrayList<>(List.of(new ErrorEntry(key, type, place, message, old == null ? 1 : old.count() + 1,
            old == null ? now : old.first(), now, build, stack)));
        s.errors().stream().filter(x -> !x.key().equals(key)).limit(KEPT - 1).forEach(all::add);
        return new State(all, s.ignored(), s.trials(), s.seenFailure());
      });
    } catch (RuntimeException | StackOverflowError e) {
      // noting an error must never make another one
    }
  }

  /** "Duplicates.tokens:57", or the library class for a stack too deep to show who called it (a StackOverflowError). */
  static String place(StackTraceElement[] stack) {
    return Arrays.stream(stack).filter(f -> f.getClassName().startsWith("com.devmap.")).findFirst()
        .map(f -> f.getClassName().replaceAll("^.*\\.|\\$.*$", "") + "." + f.getMethodName() + ":" + f.getLineNumber())
        .orElse(stack.length == 0 ? "?" : stack[0].getClassName().replaceAll("\\$.*$", ""));
  }

  private static String stack(Throwable e) {
    StringBuilder sb = new StringBuilder(e.getClass().getName()).append(": ").append(e.getMessage()).append('\n');
    StackTraceElement[] all = e.getStackTrace();
    int n = 0;
    for (int i = 0; i < all.length && n < STACK_LINES; i++) {
      if (i < 8 || all[i].getClassName().startsWith("com.devmap.")) {
        sb.append("  at ").append(all[i]).append('\n');
        n++;
      }
    }
    return sb.toString();
  }

  private static String clip(String s, int n) {
    return s.length() <= n ? s : s.substring(0, n - 1) + "…";
  }
}
