package com.devmap.ticket;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The heading "Câu hỏi chờ PMO" older agents wrote into summary.md. Only read to import questions from before questions.json (BR-09)
 * and to tell an agent that writes it that nobody sees questions there; what waits for the PMO is {@link TaskService#questions}.
 */
public final class PmoQuestions {

  private static final Pattern HEAD = Pattern.compile("(?iu)^#{1,6}\\s*(câu hỏi chờ pmo|questions for (the )?pmo).*$");
  private static final Pattern HEADING = Pattern.compile("^#{1,6}\\s.*");
  private static final Pattern ITEM = Pattern.compile("^\\s*(?:\\d+[.)]|[-*])\\s+(.+)");
  private static final Pattern NONE = Pattern.compile("(?iu)^\\(?(không có|không còn|none|chưa có).*");

  private PmoQuestions() {
  }

  /** Question texts, a question over several lines joined into one. */
  public static List<String> list(String summary) {
    List<String> out = new ArrayList<>();
    boolean in = false;
    boolean open = false; // the last item is a question that may go on over the next lines
    for (String line : (summary == null ? "" : summary).replace("\r\n", "\n").split("\n", -1)) {
      if (HEADING.matcher(line).matches()) {
        in = HEAD.matcher(line).matches();
        open = false;
        continue;
      }
      if (!in || line.isBlank()) {
        continue;
      }
      Matcher item = ITEM.matcher(line);
      if (item.find()) {
        open = !NONE.matcher(item.group(1)).matches();
        if (open) {
          out.add(item.group(1).strip());
        }
      } else if (open) {
        out.set(out.size() - 1, out.get(out.size() - 1) + " " + line.strip());
      }
    }
    return out;
  }

  /** Text of an agent pasted into a document: headings become bold lines, so it opens no section there. */
  public static String flat(String text) {
    return text.replaceAll("(?m)^#{1,6}\\s+(.*?)\\s*$", "**$1**");
  }
}
