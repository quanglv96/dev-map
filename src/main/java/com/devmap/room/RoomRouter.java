package com.devmap.room;

import com.devmap.config.RoomConfig;
import com.devmap.ticket.TaskStatus;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * FR-72: who takes the PMO's message, decided locally without an LLM: (1) @SA / @Dev / @all, (2) keywords (configurable in
 * room.*_keywords), (3) ticket status. Not sure → the room asks with two buttons. While implementing, logic changes and bug reports
 * go to SA first (§2.5) unless the PMO named @Dev.
 */
@Component
public class RoomRouter {

  /**
   * ASK: talk to the role; TWEAK: a small remark inside the agreed scope, straight to Dev (BR-40); CHANGE: PMO changes logic
   * while implementing (SA classifies A1/A2); BUG: PMO reports a bug (case B1–B4).
   */
  public enum Kind { ASK, TWEAK, CHANGE, BUG }

  public record Assignment(String role, String text, Kind kind) {
  }

  /**
   * ask: not sure what the PMO wants, show the choices (to is then empty); question: the PMO only asks, the session answers and changes
   * nothing (BR-40).
   */
  public record Route(List<Assignment> to, boolean ask, boolean question) {
    public Route(List<Assignment> to, boolean ask) {
      this(to, ask, false);
    }
  }

  private static final Pattern QUESTION = Pattern.compile("(?iu)(?<!\\p{L})(là gì|vì sao|tại sao|thế nào|như nào|ra sao|bao nhiêu|bao giờ"
      + "|khi nào|ở đâu|có phải|đã .{1,40} chưa|có .{1,60} không)(?!\\p{L})");
  /** Remarks on looks and wording: no business rule can hide in them. */
  private static final List<String> TWEAKS = List.of("chính tả", "căn lề", "căn giữa", "canh lề", "màu", "font", "cỡ chữ", "icon",
      "khoảng cách", "đổi tên biến", "đổi tên hàm", "đổi nhãn", "nội dung log", "comment", "thụt lề");
  /** Words that mean the agreed scope or a case moves. */
  private static final Pattern SCOPE = Pattern.compile("(?iu)(\\bac-?\\d|(?<!\\p{L})(phạm vi|nghiệp vụ|quy tắc|tiêu chí|yêu cầu|chính sách)"
      + "(?!\\p{L}))");

  /** Ends with a question mark, or asks without asking for a change. */
  static boolean question(String text, RoomConfig cfg) {
    String t = MENTION.matcher(text).replaceAll("").strip();
    return t.endsWith("?") || QUESTION.matcher(t).find() && hits(t.toLowerCase(Locale.ROOT), cfg.changeKeywords()) == 0
        && hits(t.toLowerCase(Locale.ROOT), cfg.bugKeywords()) == 0;
  }

  /** The role that knows the answer: code words → Dev, else SA. */
  static String answers(String text, RoomConfig cfg) {
    String lower = text.toLowerCase(Locale.ROOT);
    return hits(lower, cfg.devKeywords()) > hits(lower, cfg.saKeywords()) ? "DEV" : "SA";
  }

  private static final Pattern MENTION = Pattern.compile("(?i)@(sa|dev|all)\\b");

  public Route route(String text, TaskStatus status, RoomConfig cfg) {
    boolean mentioned = MENTION.matcher(text).find();
    if (question(text, cfg)) {
      return new Route(mentioned ? decide(text, status, cfg).to().stream().map(a -> new Assignment(a.role(), a.text(), Kind.ASK)).toList()
          : List.of(new Assignment(answers(text, cfg), text.strip(), Kind.ASK)), false, true);
    }
    boolean agreed = status == TaskStatus.READY || status == TaskStatus.IMPLEMENT || status == TaskStatus.VERIFY
        || status == TaskStatus.WAIT_CONFIRM;
    if (agreed && !mentioned) {
      if (hits(text.toLowerCase(Locale.ROOT), TWEAKS) > 0 && !SCOPE.matcher(text).find()) {
        return one("DEV", text, Kind.TWEAK);
      }
      if (status == TaskStatus.WAIT_CONFIRM) { // a remark on the result sends it back: only on the PMO's word
        return new Route(List.of(), true);
      }
    }
    return decide(text, status, cfg);
  }

  private Route decide(String text, TaskStatus status, RoomConfig cfg) {
    String lower = text.toLowerCase(Locale.ROOT);
    boolean implementing = status == TaskStatus.IMPLEMENT || status == TaskStatus.VERIFY;
    Matcher m = MENTION.matcher(text);
    List<int[]> at = new ArrayList<>();
    List<String> who = new ArrayList<>();
    while (m.find()) {
      at.add(new int[] {m.start(), m.end()});
      who.add(m.group(1).toUpperCase(Locale.ROOT));
    }
    if (!at.isEmpty()) {
      String rest = MENTION.matcher(text).replaceAll("").strip();
      if (who.contains("ALL")) {
        return new Route(List.of(new Assignment("SA", rest, kind("SA", rest, implementing, cfg)),
            new Assignment("DEV", rest, Kind.ASK)), false);
      }
      // "@SA rà nghiệp vụ, @Dev dò log": each role gets the words after its mention (FR-74)
      Map<String, StringBuilder> parts = new LinkedHashMap<>();
      String lead = text.substring(0, at.get(0)[0]).strip();
      for (int i = 0; i < at.size(); i++) {
        int end = i + 1 < at.size() ? at.get(i + 1)[0] : text.length();
        String seg = text.substring(at.get(i)[1], end).strip().replaceAll("^[,;:.\\s]+|[,;\\s]+$", "");
        parts.computeIfAbsent(who.get(i), k -> new StringBuilder()).append(parts.get(who.get(i)).isEmpty() ? "" : "; ").append(seg);
      }
      List<Assignment> out = new ArrayList<>();
      parts.forEach((role, sb) -> {
        String seg = (lead.isEmpty() ? "" : lead + " ") + (sb.isEmpty() ? rest : sb.toString());
        out.add(new Assignment(role, seg.strip(), role.equals("SA") ? kind("SA", seg, implementing, cfg) : Kind.ASK));
      });
      return new Route(out, false);
    }
    int sa = hits(lower, cfg.saKeywords());
    int dev = hits(lower, cfg.devKeywords());
    int bug = hits(lower, cfg.bugKeywords());
    int change = hits(lower, cfg.changeKeywords());
    if (implementing && bug > 0) {
      return one("SA", text, Kind.BUG);
    }
    if (dev > sa) {
      return one("DEV", text, Kind.ASK);
    }
    if (sa > dev) {
      return one("SA", text, implementing && change > 0 ? Kind.CHANGE : Kind.ASK);
    }
    if (implementing && change > 0) {
      return one("SA", text, Kind.CHANGE);
    }
    boolean devTime = status == TaskStatus.READY || implementing;
    if (devTime || sa > 0) {
      return new Route(List.of(), true);
    }
    return one("SA", text, Kind.ASK);
  }

  private static Kind kind(String role, String text, boolean implementing, RoomConfig cfg) {
    String lower = text.toLowerCase(Locale.ROOT);
    if (!implementing || !role.equals("SA")) {
      return Kind.ASK;
    }
    return hits(lower, cfg.bugKeywords()) > 0 ? Kind.BUG : hits(lower, cfg.changeKeywords()) > 0 ? Kind.CHANGE : Kind.ASK;
  }

  private static Route one(String role, String text, Kind kind) {
    return new Route(List.of(new Assignment(role, text.strip(), kind)), false);
  }

  /** Whole-word-ish match: a keyword counts when it is not glued to letters on both sides ("test" not in "latest"). */
  static int hits(String lower, List<String> words) {
    int n = 0;
    for (String w : words) {
      String k = w.toLowerCase(Locale.ROOT);
      if (Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(k) + (k.endsWith("-") ? "" : "(?![\\p{L}\\p{N}])"))
          .matcher(lower).find()) {
        n++;
      }
    }
    return n;
  }
}
