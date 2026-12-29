package com.devmap.tray;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The open tickets at one moment. Comparing two snapshots gives the pop-ups (CR-04 FR-128): a new decision card (a gate), a new
 * blocking card (a question, a blocking flag such as agent_error after the retries, a conflict). A plain status change, a document
 * update, a finished step or an agent retrying never raises one, and nothing is raised for what was already waiting at start.
 */
public record TraySnapshot(Map<String, Item> items) {

  /**
   * waiting: DECISION or PUSH while the ticket sits at that PMO gate, else null; blocks: the other kinds of TicketView.pmoItems.
   * Key = project/ticket.
   */
  public record Item(String project, String ticket, NoticeKind waiting, int questions, List<String> blocks) {

    public Item {
      blocks = blocks == null ? List.of() : List.copyOf(blocks);
    }

    /** Counts as "việc chờ bạn": a gate, an open question or a blocking flag. */
    public boolean waitsForPmo() {
      return waiting != null || questions > 0 || !blocks.isEmpty();
    }

    /** The error mark on the icon (FR-59): the agent or the test environment failed and DevMap stopped retrying. */
    public boolean failed() {
      return blocks.contains("agent_error") || blocks.contains("env");
    }

    public String reason() {
      return waiting != null ? text(waiting) : !blocks.isEmpty() ? blockText(blocks.get(0)) : text(NoticeKind.QUESTION);
    }
  }

  public List<Notice> noticesSince(TraySnapshot before) {
    List<Notice> out = new ArrayList<>();
    items.forEach((key, now) -> {
      Item old = before.items.get(key);
      if (now.waiting != null && (old == null || old.waiting != now.waiting)) {
        out.add(new Notice(now.waiting, now.project, now.ticket, text(now.waiting)));
      }
      if (now.questions > (old == null ? 0 : old.questions)) {
        out.add(new Notice(NoticeKind.QUESTION, now.project, now.ticket, text(NoticeKind.QUESTION)));
      }
      for (String flag : now.blocks) {
        if (old == null || !old.blocks.contains(flag)) {
          out.add(new Notice(blockKind(flag), now.project, now.ticket, blockText(flag)));
        }
      }
    });
    return out;
  }

  /** Which mute switch of the settings card covers a blocking flag. */
  static NoticeKind blockKind(String flag) {
    return switch (flag) {
      case "agent_error", "env" -> NoticeKind.FAILURE;
      case "base_conflict", "sync_conflict" -> NoticeKind.SYNC;
      default -> NoticeKind.DECISION;
    };
  }

  static String blockText(String flag) {
    return switch (flag) {
      case "agent_error" -> "Agent lỗi sau khi đã tự thử lại, cần bạn xem";
      case "env" -> "Môi trường test không chạy, cần bạn chọn";
      case "base_conflict" -> "Xung đột khi pull nhánh nền, cần bạn xử lý";
      case "sync_conflict" -> "Xung đột đồng bộ, cần bạn xử lý";
      case "overlap" -> "Chạm cùng file với task khác, cần bạn chọn task làm trước";
      case "scope" -> "Có file nhạy cảm chờ bạn duyệt trước khi push";
      case "stalled" -> "Ticket đang đứng, cần chạy lại";
      case "start_dev" -> "Sẵn sàng, chờ bạn bấm Triển khai";
      case "jira" -> "Đẩy ticket lên Jira?";
      case "dependency" -> "Ticket phải xong trước đã bị huỷ, cần bạn bỏ phụ thuộc";
      default -> "Cần bạn quyết định";
    };
  }

  static String text(NoticeKind kind) {
    return switch (kind) {
      case DECISION -> "Chờ bạn chốt giải pháp";
      case QUESTION -> "Agent hỏi lại nghiệp vụ, chờ bạn trả lời";
      case PUSH -> "SA kiểm chứng xong, chờ bạn duyệt kết quả và push";
      case FAILURE -> "Agent lỗi, cần bạn xem";
      case SYNC -> "Đồng bộ cần bạn xử lý";
    };
  }
}
