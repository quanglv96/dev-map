package com.devmap.view;

import com.devmap.ticket.TicketGitService;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;

/**
 * BR-03: what the PMO does to a ticket goes through here, from whatever channel. One action at a time per ticket; an action decided on an
 * outdated screen is refused with the current summary; an action code seen before gives its first result again and runs nothing.
 */
@Service
public class TicketGuard {

  /** The ticket moved on since the screen was drawn, or another action on it is still running. */
  public static class Refused extends IllegalStateException {
    private final transient TicketView view;

    Refused(String message, TicketView view) {
      super(message);
      this.view = view;
    }

    /** The current summary, to redraw the screen with. */
    public TicketView view() {
      return view;
    }
  }

  private static final int REMEMBERED = 500;

  private final TicketViews views;
  private final TicketGitService dev;
  private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();
  private final Map<String, CompletableFuture<Object>> done = new LinkedHashMap<>() {
    @Override
    protected boolean removeEldestEntry(Map.Entry<String, CompletableFuture<Object>> eldest) {
      return size() > REMEMBERED && eldest.getValue().isDone();
    }
  };

  public TicketGuard(TicketViews views, TicketGitService dev) {
    this.views = views;
    this.dev = dev;
  }

  /** revision: what the PMO was looking at, null when the caller shows none (CLI, a Telegram button with its own check). */
  public <T> T run(String project, String id, Long revision, Supplier<T> work) {
    ReentrantLock lock = locks.computeIfAbsent(project + "/" + id, k -> new ReentrantLock());
    if (!lock.tryLock()) {
      throw new Refused(dev.pushing(project, id) ? "Ticket " + id + " đang push, chờ xong rồi làm lại"
          : "Thao tác trước trên " + id + " đang được xử lý, chờ xong rồi làm lại", views.get(project, id));
    }
    try {
      if (revision != null) {
        TicketView now = views.get(project, id);
        if (now.revision() != revision) {
          throw new Refused("Ticket vừa thay đổi, màn hình đã cập nhật. Xem lại rồi bấm lại nếu vẫn cần", now);
        }
      }
      return work.get();
    } finally {
      lock.unlock();
    }
  }

  /** The same action code (a double click, a request sent again after a lost answer) waits for and returns the first result. */
  @SuppressWarnings("unchecked")
  public <T> T once(String op, Supplier<T> work) {
    if (op == null || op.isBlank()) {
      return work.get();
    }
    CompletableFuture<Object> mine = new CompletableFuture<>();
    CompletableFuture<Object> first;
    synchronized (done) {
      first = done.putIfAbsent(op, mine);
    }
    if (first != null) {
      try {
        return (T) first.join();
      } catch (CompletionException e) {
        throw e.getCause() instanceof RuntimeException r ? r : e;
      }
    }
    try {
      T result = work.get();
      mine.complete(result);
      return result;
    } catch (RuntimeException | Error e) {
      mine.completeExceptionally(e);
      throw e;
    }
  }
}
