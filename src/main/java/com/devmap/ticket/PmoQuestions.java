package com.devmap.ticket;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The questions an agent leaves for the PMO under "Câu hỏi chờ PMO" of summary.md: the only parser of that section. Whether they still
 * wait is decided by {@link TaskService#questions}, never by the caller.
 */
public final class PmoQuestions {

  private static final Pattern HEAD = Pattern.compile("(?iu)^(#{1,6})\\s*(câu hỏi chờ pmo|questions for (the )?pmo).*$");
  private static final Pattern HEADING = Pattern.compile("^#{1,6}\\s.*");
  private static final Pattern ITEM = Pattern.compile("^\\s*(?:\\d+[.)]|[-*])\\s+(.+)");
  private static final Pattern NONE = Pattern.compile("(?iu)^\\(?(không có|không còn|none|chưa có).*");

  /** One section: line numbers [start, end) with its heading, its lines grouped per item, the question of each group or null. */
  private record Section(int start, int end, List<List<String>> blocks, List<String> texts) {
    List<String> questions() {
      return texts.stream().filter(q -> q != null).toList();
    }
  }

  private PmoQuestions() {
  }

  /** Question texts, a question over several lines joined into one. */
  public static List<String> list(String summary) {
    List<String> out = new ArrayList<>();
    sections(lines(summary)).forEach(s -> out.addAll(s.questions()));
    return out;
  }

  /**
   * The PMO answered: the answered items leave the section (the whole section once empty) and the answer lands under "PMO đã trả lời".
   * answered: texts as {@link #list} gives them, null = every open question (a free answer in the room).
   */
  public static String answer(String summary, List<String> answered, String text, String now) {
    List<String> lines = lines(summary);
    List<String> removed = new ArrayList<>();
    List<Section> all = sections(lines);
    for (int n = all.size() - 1; n >= 0; n--) { // last first: the line numbers of the earlier ones stay right
      Section s = all.get(n);
      List<String> body = new ArrayList<>(List.of(lines.get(s.start)));
      List<String> gone = new ArrayList<>();
      for (int i = 0; i < s.blocks.size(); i++) {
        String q = s.texts.get(i);
        if (q != null && (answered == null || answered.contains(q))) {
          gone.add(q);
        } else {
          body.addAll(s.blocks.get(i));
        }
      }
      if (gone.isEmpty()) {
        continue;
      }
      removed.addAll(0, gone);
      List<String> section = lines.subList(s.start, s.end);
      section.clear();
      if (gone.size() < s.questions().size()) {
        section.addAll(body);
      }
    }
    if (removed.isEmpty()) {
      return summary;
    }
    StringBuilder asked = new StringBuilder();
    removed.stream().filter(q -> !text.contains(q)).forEach(q -> asked.append("- ").append(q).append('\n'));
    return String.join("\n", lines).stripTrailing() + "\n\n## PMO đã trả lời (" + now + ")\n\n" + asked
        + (asked.isEmpty() ? "" : "\n") + text.strip() + "\n";
  }

  /** BR-11: nobody has to answer any more. Only the heading changes, so every word the agent wrote stays where it was. */
  public static String close(String summary, String why, String now) {
    List<String> lines = lines(summary);
    for (Section s : sections(lines)) {
      if (!s.questions().isEmpty()) {
        Matcher m = HEAD.matcher(lines.get(s.start));
        lines.set(s.start, (m.matches() ? m.group(1) : "##") + " Câu hỏi đã đóng (" + now + ": " + why + ")");
      }
    }
    return String.join("\n", lines);
  }

  /** Text of an agent that must not open a question or any other section where it is pasted: headings become bold lines. */
  public static String flat(String text) {
    return text.replaceAll("(?m)^#{1,6}\\s+(.*?)\\s*$", "**$1**");
  }

  private static List<String> lines(String summary) {
    return new ArrayList<>(List.of((summary == null ? "" : summary).replace("\r\n", "\n").split("\n", -1)));
  }

  private static List<Section> sections(List<String> lines) {
    List<Section> out = new ArrayList<>();
    for (int i = 0; i < lines.size(); i++) {
      if (!HEAD.matcher(lines.get(i)).matches()) {
        continue;
      }
      int end = i + 1;
      while (end < lines.size() && !HEADING.matcher(lines.get(end)).matches()) {
        end++;
      }
      List<List<String>> blocks = new ArrayList<>();
      List<String> texts = new ArrayList<>();
      int last = -1;
      for (String line : lines.subList(i + 1, end)) {
        Matcher item = ITEM.matcher(line);
        boolean isItem = item.find();
        if (!isItem && !line.isBlank() && last >= 0) {
          blocks.get(last).add(line);
          texts.set(last, texts.get(last) + " " + line.strip());
          continue;
        }
        boolean question = isItem && !NONE.matcher(item.group(1)).matches();
        blocks.add(new ArrayList<>(List.of(line)));
        texts.add(question ? item.group(1).strip() : null);
        last = question ? blocks.size() - 1 : last;
      }
      out.add(new Section(i, end, blocks, texts));
      i = end - 1;
    }
    return out;
  }
}
