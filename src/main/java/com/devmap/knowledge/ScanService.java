package com.devmap.knowledge;

import com.devmap.config.ProjectService;
import com.devmap.config.RepoConfig;
import com.devmap.git.GitService;
import com.devmap.graph.GraphService;
import com.devmap.graph.RepoIndex;
import com.devmap.knowledge.KnowledgeRepository.ModuleScan;
import com.devmap.secret.SecretMasker;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * BR-43: what of the project was read and what was not. The frame comes from the index (files by repo and folder, tests left out); a file
 * counts as read only when a scan session really opened a part of it, never because the agent says so. A module goes back to "changed"
 * when one of its files changed after the commit it was read at, so the next scan reads only that.
 */
@Service
public class ScanService {

  static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
  private static final Pattern TEST = Pattern.compile("(^|/)(src/test|tests?|__tests__)/|(_test|\\.test|\\.spec)\\.\\w+$|(^|/)test_[^/]+$");
  private static final Pattern REF = Pattern.compile("([\\w.-]+)/([\\w@./-]+\\.\\w+):(\\d+)(?:\\s*[-–]\\s*(\\d+))?");

  /** state: new | changed | partial | read. unread: files no scan opened since they last changed. */
  public record Module(String repo, String dir, int files, List<String> unread, String state, String summary, String at, String ticket) {
  }

  public record RepoScan(String repo, String commit, int files, int read, List<Module> modules) {
  }

  private final ProjectService projects;
  private final GraphService graphs;
  private final GitService git;
  private final KnowledgeRepository repo;
  private final SecretMasker masker;

  public ScanService(ProjectService projects, GraphService graphs, GitService git, KnowledgeRepository repo, SecretMasker masker) {
    this.projects = projects;
    this.graphs = graphs;
    this.git = git;
    this.repo = repo;
    this.masker = masker;
  }

  public synchronized List<RepoScan> coverage(String project) {
    Map<String, ModuleScan> scans = repo.scans(data(project));
    List<RepoScan> out = new ArrayList<>();
    for (Map.Entry<String, RepoIndex> e : graphs.indexes(project).entrySet()) {
      String name = e.getKey();
      Map<String, List<String>> dirs = modules(e.getValue());
      Map<String, Set<String>> changedSince = new HashMap<>();
      List<Module> modules = new ArrayList<>();
      dirs.forEach((dir, files) -> {
        ModuleScan s = scans.get(name + ":" + dir);
        if (s == null) {
          modules.add(new Module(name, dir, files.size(), files, "new", null, null, null));
          return;
        }
        Set<String> changed = changedSince.computeIfAbsent(s.commit(), c -> changed(project, name, c, e.getValue().commit()));
        Set<String> read = still(s, changed);
        List<String> unread = files.stream().filter(f -> !read.contains(f)).toList();
        boolean stale = changed == null || s.read().stream().anyMatch(changed::contains) || unread.stream().anyMatch(changed::contains);
        modules.add(new Module(name, dir, files.size(), unread, unread.isEmpty() ? "read" : stale ? "changed" : "partial", s.summary(),
            s.at(), s.ticket()));
      });
      int files = modules.stream().mapToInt(Module::files).sum();
      out.add(new RepoScan(name, e.getValue().commit(), files, files - modules.stream().mapToInt(m -> m.unread().size()).sum(), modules));
    }
    return out;
  }

  private static Set<String> still(ModuleScan s, Set<String> changed) {
    Set<String> read = new TreeSet<>(s.read());
    if (changed == null) {
      read.clear();
    } else {
      read.removeAll(changed);
    }
    return read;
  }

  /** null when git cannot tell (the commit is gone): everything has to be read again. */
  private Set<String> changed(String project, String name, String from, String to) {
    if (from.equals(to)) {
      return Set.of();
    }
    try {
      return new HashSet<>(git.changedFiles(config(project, name).dir(), from, to));
    } catch (RuntimeException e) {
      return null;
    }
  }

  private static Map<String, List<String>> modules(RepoIndex index) {
    Map<String, List<String>> out = new TreeMap<>();
    index.files().keySet().stream().filter(f -> !TEST.matcher(f).find()).sorted().forEach(f -> out.computeIfAbsent(
        f.contains("/") ? f.substring(0, f.lastIndexOf('/')) : ".", k -> new ArrayList<>()).add(f));
    return out;
  }

  /** The frame for a scan session: index brought up to date first; modules already read and unchanged are only counted. */
  public String plan(String project) {
    StringBuilder sb = new StringBuilder();
    try {
      graphs.update(project, false);
      // a scan ticket is the PMO asking for it: a repo never indexed gets its first full index here
      List<String> missing = projects.get(project).config().repos().stream().map(RepoConfig::name)
          .filter(n -> !graphs.indexes(project).containsKey(n)).toList();
      if (!missing.isEmpty()) {
        graphs.update(project, true, missing);
      }
    } catch (RuntimeException e) {
      sb.append("Không cập nhật được chỉ mục (").append(e.getMessage()).append("), dùng bản đang có.\n");
    }
    List<RepoScan> all = coverage(project);
    if (all.isEmpty()) {
      return sb + "Không có file code nào đọc được trên nhánh nền: không có gì để quét. Báo PMO kiểm lại repo và nhánh nền.";
    }
    int room = 200;
    for (RepoScan r : all) {
      sb.append("\n## ").append(r.repo()).append(" @").append(r.commit()).append(" · đã đọc ").append(r.read()).append('/')
          .append(r.files()).append(" file\n");
      for (Module m : r.modules()) {
        if (!m.state().equals("read") && room-- > 0) {
          sb.append("- ").append(m.dir()).append(" · ").append(STATE.get(m.state())).append(" · cần đọc: ").append(String.join(", ",
              m.unread().stream().limit(15).map(f -> f.substring(f.lastIndexOf('/') + 1)).toList()))
              .append(m.unread().size() > 15 ? " … (" + m.unread().size() + " file)" : "").append('\n');
        }
      }
      long done = r.modules().stream().filter(m -> m.state().equals("read")).count();
      if (done > 0) {
        sb.append("- ").append(done).append(" module đã đọc và không đổi: không đọc lại\n");
      }
    }
    return sb.append(room < 0 ? "\nDanh sách đã cắt bớt; gọi lại sau khi xong các module trên.\n" : "").toString().strip();
  }

  private static final Map<String, String> STATE = Map.of("new", "chưa đọc", "changed", "đã đổi từ lần đọc trước", "partial", "đọc dở");

  /** opened: "repo:file" the session opened with get_snippet. */
  public synchronized String finish(String project, String ticket, String name, String dir, String summary, Collection<String> opened) {
    RepoIndex index = graphs.indexes(project).get(name);
    List<String> files = index == null ? null : modules(index).get(dir);
    if (files == null) {
      throw new IllegalArgumentException("Không có module " + dir + " ở repo " + name + "; tên module lấy từ scan_plan");
    }
    Set<String> read = new TreeSet<>(files.stream().filter(f -> opened.contains(name + ":" + f)).toList());
    if (read.isEmpty()) {
      throw new IllegalArgumentException("Phiên này chưa mở file nào của " + dir + " bằng get_snippet nên chưa thể ghi là đã đọc");
    }
    Map<String, ModuleScan> all = new TreeMap<>(repo.scans(data(project)));
    ModuleScan before = all.get(name + ":" + dir);
    if (before != null) {
      Set<String> kept = still(before, changed(project, name, before.commit(), index.commit()));
      kept.retainAll(files);
      read.addAll(kept);
    }
    all.put(name + ":" + dir, new ModuleScan(index.commit(), LocalDateTime.now().format(TIME), ticket,
        masker.mask(summary.strip(), projects.get(project).config().secrets()).text(), List.copyOf(read)));
    repo.saveScans(data(project), all);
    List<String> left = files.stream().filter(f -> !read.contains(f)).toList();
    return "Đã ghi " + name + ":" + dir + " · đọc " + read.size() + "/" + files.size() + " file"
        + (left.isEmpty() ? "" : " · chưa mở: " + left);
  }

  public boolean touched(String project, String ticket) {
    return repo.scans(data(project)).values().stream().anyMatch(s -> ticket.equals(s.ticket()));
  }

  /** The page a scan leaves behind, written by DevMap: commit, what was read, what was not. */
  public String report(String project) {
    StringBuilder sb = new StringBuilder("# Phạm vi đã quét\n\nDevMap ghi theo file các phiên quét đã thật sự mở "
        + "(mỗi file ít nhất một đoạn). Chỉ tính file code có trong chỉ mục, không tính file test, cấu hình và tài liệu.\n\n"
        + "| Repo | Commit | Đã đọc | Chưa đọc |\n|---|---|---|---|\n");
    List<RepoScan> all = coverage(project);
    all.forEach(r -> sb.append("| ").append(r.repo()).append(" | ").append(r.commit(), 0, Math.min(10, r.commit().length())).append(" | ")
        .append(r.read()).append('/').append(r.files()).append(" file | ").append(r.files() - r.read()).append(" file |\n"));
    projects.get(project).config().repos().stream().map(RepoConfig::name)
        .filter(n -> all.stream().noneMatch(r -> r.repo().equals(n)))
        .forEach(n -> sb.append("| ").append(n).append(" | chưa có chỉ mục | 0 | tất cả |\n"));
    sb.append("\n## Phần đã đọc\n\n");
    all.forEach(r -> r.modules().stream().filter(m -> m.unread().size() < m.files()).forEach(m -> sb.append("- **").append(r.repo())
        .append('/').append(m.dir()).append("** (").append(m.files() - m.unread().size()).append('/').append(m.files()).append(" file, ")
        .append(m.ticket()).append("): ").append(m.summary().replaceAll("\\s+", " ")).append('\n')));
    sb.append("\n## Phần chưa đọc\n\n");
    int before = sb.length();
    all.forEach(r -> r.modules().stream().filter(m -> !m.unread().isEmpty()).forEach(m -> sb.append("- ").append(r.repo()).append('/')
        .append(m.dir()).append(" (").append(STATE.get(m.state())).append("): ").append(String.join(", ", m.unread().stream()
        .map(f -> f.substring(f.lastIndexOf('/') + 1)).toList())).append('\n')));
    return sb.length() == before ? sb.append("Không còn\n").toString() : sb.toString();
  }

  /** The references "repo/path:line" of a text that point at nothing on the base branch. */
  public List<String> brokenRefs(String project, String text) {
    Set<String> names = new HashSet<>(projects.get(project).config().repos().stream().map(RepoConfig::name).toList());
    Map<String, Integer> lines = new HashMap<>();
    Set<String> bad = new LinkedHashSet<>();
    Matcher m = REF.matcher(text);
    while (m.find()) {
      if (names.contains(m.group(1))) {
        String name = m.group(1);
        String path = m.group(2);
        int n = lines.computeIfAbsent(name + "/" + path, k -> count(project, name, path));
        int last = Integer.parseInt(m.group(4) == null ? m.group(3) : m.group(4));
        if (Integer.parseInt(m.group(3)) < 1 || last > n) {
          bad.add(m.group() + (n == 0 ? " (không có file này)" : " (file chỉ có " + n + " dòng)"));
        }
      }
    }
    return List.copyOf(bad);
  }

  /** The files a text refers to, as "repo/path". */
  Set<String> refs(String project, String text) {
    Set<String> names = new HashSet<>(projects.get(project).config().repos().stream().map(RepoConfig::name).toList());
    Set<String> out = new TreeSet<>();
    Matcher m = REF.matcher(text);
    while (m.find()) {
      if (names.contains(m.group(1))) {
        out.add(m.group(1) + "/" + m.group(2));
      }
    }
    return out;
  }

  private int count(String project, String name, String path) {
    Path dir = config(project, name).dir();
    String head = git.resolveBranch(dir, config(project, name).baseBranch());
    String text = head == null || path.contains("..") ? null : git.show(dir, head, path);
    return text == null ? 0 : (int) text.lines().count();
  }

  private RepoConfig config(String project, String name) {
    return projects.get(project).config().repos().stream().filter(r -> r.name().equals(name)).findFirst()
        .orElseThrow(() -> new IllegalArgumentException("Dự án không có repo " + name));
  }

  private Path data(String project) {
    return Path.of(projects.get(project).dataDir());
  }
}
