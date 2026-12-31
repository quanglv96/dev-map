package com.devmap.git;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.springframework.stereotype.Service;

/**
 * Git access. Reads go through JGit object storage (commit trees), never the working tree, so indexing does not
 * depend on what the PMO has checked out. Network operations use the git CLI so the user's credential manager applies.
 */
@Service
public class GitService {

  private static final Pattern HUNK = Pattern.compile("^@@ -\\S+ \\+(\\d+)(?:,(\\d+))? @@");

  /** One changed path between two commits; oldPath is set for deletes/renames. */
  public record Change(String path, String oldPath, boolean deleted) {
  }

  public boolean isRepository(Path dir) {
    return Files.exists(dir.resolve(".git"));
  }

  /** True when the branch exists locally or as origin/branch (fresh clones only have the remote one). */
  public boolean branchExists(Path repo, String branch) {
    return resolveBranch(repo, branch) != null;
  }

  /** False for a fresh `git init` (HEAD points at a branch with no commit yet). */
  public boolean hasCommits(Path repo) {
    try (Git git = Git.open(repo.toFile())) {
      return git.getRepository().resolve("HEAD") != null;
    } catch (IOException e) {
      return false;
    }
  }

  /** False once history was rewritten (re-init, force push, re-clone) and the commit is gone from this repo. */
  public boolean hasCommit(Path repo, String sha) {
    return sha != null && run(repo, "cat-file", "-e", sha + "^{commit}").ok();
  }

  /** Common ancestor of a and b, or null when they share none. */
  public String mergeBase(Path repo, String a, String b) {
    Out o = run(repo, "merge-base", a, b);
    return o.ok() ? o.output().strip() : null;
  }

  /** Newest commit of the base branch: origin/branch when present (after fetch it is the shared truth), else local. */
  public String resolveBranch(Path repo, String branch) {
    try (Git git = Git.open(repo.toFile())) {
      Repository r = git.getRepository();
      Ref ref = r.exactRef("refs/remotes/origin/" + branch);
      if (ref == null) {
        ref = r.exactRef("refs/heads/" + branch);
      }
      return ref == null ? null : ref.getObjectId().name();
    } catch (IOException e) {
      return null;
    }
  }

  /** `git fetch origin` when the repo has an origin; returns an error message or null. Never touches the working tree. */
  public String fetch(Path repo) {
    try (Git git = Git.open(repo.toFile())) {
      if (!git.getRepository().getRemoteNames().contains("origin")) {
        return null;
      }
    } catch (IOException e) {
      return e.getMessage();
    }
    try {
      Process p = new ProcessBuilder("git", "-C", repo.toString(), "fetch", "--quiet", "origin").redirectErrorStream(true).start();
      String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
      if (!p.waitFor(120, TimeUnit.SECONDS)) {
        p.destroyForcibly();
        return "git fetch quá 120 giây";
      }
      return p.exitValue() == 0 ? null : "git fetch lỗi: " + out;
    } catch (IOException e) {
      return "Không chạy được git: " + e.getMessage();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return "git fetch bị ngắt";
    }
  }

  /** Result of a git CLI call. */
  public record Out(int code, String output) {
    public boolean ok() {
      return code == 0;
    }
  }

  /**
   * Runs `git -C dir args...` (worktrees, merge, commit, push need the CLI: JGit has no worktree support and the CLI uses the
   * machine's credentials and hooks). Never used with --force; push refspecs are built by {@link #push} only.
   */
  public Out run(Path dir, String... args) {
    return run(Map.of(), dir, args);
  }

  private Out run(Map<String, String> env, Path dir, String... args) {
    List<String> argv = new ArrayList<>(List.of("git", "-C", dir.toString()));
    argv.addAll(List.of(args));
    try {
      ProcessBuilder pb = new ProcessBuilder(argv).redirectErrorStream(true);
      pb.environment().putAll(env);
      Process p = pb.start();
      byte[] out = p.getInputStream().readAllBytes();
      if (!p.waitFor(10, TimeUnit.MINUTES)) {
        p.destroyForcibly();
        return new Out(-1, "git " + args[0] + " quá 10 phút");
      }
      return new Out(p.exitValue(), new String(out, StandardCharsets.UTF_8).stripTrailing()); // keep leading blanks: porcelain status
    } catch (IOException e) {
      return new Out(-1, "Không chạy được git: " + e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Out(-1, "git bị ngắt");
    }
  }

  private String must(Path dir, String... args) {
    return must(Map.of(), dir, args);
  }

  private String must(Map<String, String> env, Path dir, String... args) {
    Out o = run(env, dir, args);
    if (!o.ok()) {
      throw new IllegalStateException("git " + String.join(" ", args) + " lỗi ở " + dir + ": " + o.output());
    }
    return o.output();
  }

  /** Switches the repo itself to branch (created from startPoint when it does not exist locally). Never forced. */
  public void checkout(Path repo, String branch, String startPoint) {
    if (run(repo, "rev-parse", "--verify", "--quiet", "refs/heads/" + branch).ok()) {
      must(repo, "checkout", "-q", branch);
    } else {
      must(repo, "checkout", "-q", "-b", branch, startPoint);
    }
  }

  /**
   * Local branch from → to, with its parked code; checked out or not, files on disk stay as they are. keepOld: from was pushed, so it
   * stays where it is and to starts at its tip.
   */
  public void moveBranch(Path repo, String from, String to, boolean keepOld) {
    if (!keepOld) {
      must(repo, "branch", "-m", from, to);
    } else if (from.equals(currentBranch(repo))) {
      must(repo, "checkout", "-q", "--no-track", "-b", to); // same commit: uncommitted code stays on disk
    } else {
      must(repo, "branch", "--no-track", to, from);
    }
    String parked = parked(repo, from);
    if (parked != null) {
      must(repo, "update-ref", PARKED + to, parked);
      must(repo, "update-ref", "-d", PARKED + from);
    }
  }

  /** Drops a clean worktree left from before code moved into the service repo; the branch and its commits stay. */
  public void removeWorktree(Path repo, Path worktree) {
    must(repo, "worktree", "remove", worktree.toString());
  }

  /**
   * Stashes every uncommitted change (untracked too) of a worktree; returns the stash commit. The stash is shared by all worktrees
   * of the repo, so the main checkout can apply it after the worktree is gone.
   */
  public String stash(Path dir, String message) {
    must(dir, "stash", "push", "-u", "-m", message);
    return must(dir, "rev-parse", "refs/stash");
  }

  /** Applies a stash; drops it only once applied cleanly, so a conflict never loses the changes. */
  public void applyStash(Path repo, String stash) {
    Out o = run(repo, "stash", "apply", stash);
    if (!o.ok()) {
      throw new IllegalStateException("Không áp được thay đổi cũ (stash " + stash.substring(0, 8) + ", vẫn giữ trong git stash list): "
          + o.output());
    }
    if (run(repo, "rev-parse", "stash@{0}").output().strip().equals(stash)) {
      run(repo, "stash", "drop", "stash@{0}");
    }
  }

  /** Checked-out branch, or null for a detached HEAD or unreadable repo. */
  public String currentBranch(Path repo) {
    try (Git git = Git.open(repo.toFile())) {
      String branch = git.getRepository().getBranch();
      return branch == null || ObjectId.isId(branch) ? null : branch;
    } catch (IOException e) {
      return null;
    }
  }

  public String head(Path dir) {
    return must(dir, "rev-parse", "HEAD");
  }

  /** Newest commit of a local branch whether or not it is checked out (several tickets share one service repo), else HEAD. */
  public String tip(Path repo, String branch) {
    Out o = run(repo, "rev-parse", "--verify", "--quiet", "refs/heads/" + branch);
    return o.ok() ? o.output().strip() : head(repo);
  }

  /** Uncommitted paths (modified, added, deleted, untracked), relative to the worktree root. */
  public List<String> uncommitted(Path dir) {
    List<String> out = new ArrayList<>();
    for (String entry : must(dir, "-c", "core.quotepath=off", "status", "--porcelain", "--untracked-files=all").split("\n")) {
      if (entry.length() > 3) {
        String path = entry.substring(3);
        out.add(path.contains(" -> ") ? path.substring(path.indexOf(" -> ") + 4) : path);
      }
    }
    return out;
  }

  /** FR-24: brings the newest base branch into the ticket branch; a conflict is aborted and reported, never left half-merged. */
  public void merge(Path dir, String ref) {
    Out o = run(dir, "merge", "--no-edit", ref);
    if (!o.ok()) {
      run(dir, "merge", "--abort");
      throw new IllegalStateException("Không merge được " + ref + " (xung đột?), đã huỷ merge: " + o.output());
    }
  }

  /** Pull of the checked-out base branch after fetch: fast-forward only, a diverged local base branch is reported, never merged. */
  public void fastForward(Path dir, String ref) {
    Out o = run(dir, "merge", "--ff-only", "-q", ref);
    if (!o.ok()) {
      Out n = run(dir, "rev-list", "--left-right", "--count", "HEAD..." + ref);
      String[] c = n.output().strip().split("\\s+");
      if (n.ok() && c.length == 2 && !c[0].equals("0") && !c[1].equals("0")) {
        throw new IllegalStateException("Không pull được nhánh nền ở " + dir + ": nhánh local lệch " + ref + " (local có " + c[0]
            + " commit chưa push, " + ref + " có " + c[1] + " commit local không có; thường do amend hoặc rebase commit đã push)."
            + " PMO xử lý bằng git trong repo này rồi chạy lại");
      }
      throw new IllegalStateException("Không pull được nhánh nền ở " + dir + ": " + o.output());
    }
  }

  public void commitAll(Path dir, String message) {
    must(dir, "add", "-A");
    must(dir, "commit", "-q", "-m", message);
  }

  public String tree(Path dir, String commit) {
    return must(dir, "rev-parse", commit + "^{tree}").strip();
  }

  /**
   * Tree of the code as it is: the files on disk (uncommitted and untracked too, .gitignore respected) when branch is checked out,
   * else the tip of branch. Built in a temporary index, so the real index and HEAD stay as they are. Code is only committed once,
   * when the PMO confirms, so the gate and SA verification identify the code by this tree instead of a commit.
   */
  public String workTree(Path dir, String branch) {
    if (!branch.equals(currentBranch(dir))) {
      String parked = parked(dir, branch);
      return tree(dir, parked != null ? parked : tip(dir, branch));
    }
    Path index = null;
    try {
      index = Files.createTempFile("devmap-index", "");
      Path real = dir.resolve(must(dir, "rev-parse", "--git-path", "index").strip());
      Map<String, String> env = Map.of("GIT_INDEX_FILE", index.toString());
      if (Files.exists(real)) {
        Files.copy(real, index, java.nio.file.StandardCopyOption.REPLACE_EXISTING); // its stat cache: only changed files are hashed
      } else {
        Files.delete(index); // git refuses an empty index file
        must(env, dir, "read-tree", "HEAD");
      }
      must(env, dir, "add", "-A");
      return must(env, dir, "write-tree").strip();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } finally {
      deleteQuietly(index);
    }
  }

  /** Puts the files on disk back to a snapshot of {@link #workTree}: what was added since goes, everything else returns (FR-243). */
  public void restoreTree(Path dir, String branch, String tree) {
    for (String line : must(dir, "-c", "core.quotepath=off", "diff", "--name-status", "--no-renames", tree, workTree(dir, branch))
        .split("\n")) {
      String[] c = line.split("\t", 2);
      if (c.length < 2) {
        continue;
      }
      if (c[0].equals("A")) {
        try {
          Files.deleteIfExists(dir.resolve(c[1]));
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
      } else {
        must(dir, "restore", "--source=" + tree, "--worktree", "--", c[1]);
      }
    }
    if (!tree.equals(workTree(dir, branch))) {
      throw new IllegalStateException("Không đưa được " + dir + " về bản trước (cây " + tree.substring(0, 8) + "); PMO kiểm tay");
    }
  }

  private static final String PARKED = "refs/devmap/parked/";

  /**
   * The checked-out branch's uncommitted code is set aside so another ticket can use the repo: a snapshot object (tree of the
   * files on disk, parent HEAD) under refs/devmap/parked/&lt;branch&gt;, never on the branch itself; then the files are cleaned
   * with a stash that is dropped (the snapshot holds everything). Returns the snapshot.
   */
  public String park(Path dir, String branch) {
    String snapshot = must(dir, "commit-tree", workTree(dir, branch), "-p", "HEAD", "-m", "devmap: parked code of " + branch).strip();
    must(dir, "update-ref", PARKED + branch, snapshot);
    must(dir, "stash", "push", "-q", "-u", "-m", "devmap park " + branch);
    must(dir, "stash", "drop", "-q");
    return snapshot;
  }

  /** Snapshot of branch's parked uncommitted code, or null. */
  public String parked(Path dir, String branch) {
    Out o = run(dir, "rev-parse", "--verify", "--quiet", PARKED + branch);
    return o.ok() ? o.output().strip() : null;
  }

  /** Files the parked code changes against the branch tip. */
  public List<String> parkedFiles(Path dir, String branch, String snapshot) {
    String out = must(dir, "-c", "core.quotepath=off", "diff", "--name-only", tip(dir, branch), snapshot);
    return out.isEmpty() ? List.of() : List.of(out.split("\n"));
  }

  /**
   * Puts the parked code back on disk, uncommitted, after branch was checked out again (clean). Refuses when the branch moved
   * meanwhile: the snapshot would revert those commits; the ref then stays for the PMO.
   */
  public void unpark(Path dir, String branch) {
    String snapshot = parked(dir, branch);
    if (snapshot == null) {
      return;
    }
    if (!must(dir, "rev-parse", snapshot + "^").strip().equals(head(dir))) {
      throw new IllegalStateException(branch + " có commit mới từ lúc cất code chưa commit (" + PARKED + branch + "); PMO xử lý tay");
    }
    must(dir, "read-tree", "-m", "-u", "HEAD", snapshot); // files on disk = snapshot, deletions included
    must(dir, "reset", "-q"); // index back to HEAD: the code is uncommitted again
    must(dir, "update-ref", "-d", PARKED + branch);
  }

  /** The ticket's one commit from parked code without checking the branch out: the snapshot's tree on top of the branch tip. */
  public String commitParked(Path dir, String branch, String message) {
    String snapshot = parked(dir, branch);
    String tip = tip(dir, branch);
    if (!must(dir, "rev-parse", snapshot + "^").strip().equals(tip)) {
      throw new IllegalStateException(branch + " có commit mới từ lúc cất code chưa commit (" + PARKED + branch + "); PMO xử lý tay");
    }
    String commit = must(dir, "commit-tree", tree(dir, snapshot), "-p", tip, "-m", message).strip();
    must(dir, "update-ref", "refs/heads/" + branch, commit, tip);
    must(dir, "update-ref", "-d", PARKED + branch);
    return commit;
  }

  /**
   * A commit with the tree of head except that every path drop matches is as in keep (added ones gone), on the given parents.
   * Built in a temporary index: the checkout, the real index and the branches stay as they are. Returns the new commit.
   */
  public String commitWithout(Path dir, String head, String keep, List<String> parents, Predicate<String> drop, String message) {
    String changed = must(dir, "-c", "core.quotepath=off", "diff", "--no-renames", "--name-only", keep, head);
    List<String> dropped = changed.isEmpty() ? List.of() : List.of(changed.split("\n")).stream().filter(drop).toList();
    Path index = null;
    Path paths = null;
    try {
      index = Files.createTempFile("devmap-index", "");
      Files.delete(index); // git refuses an empty index file
      paths = Files.createTempFile("devmap-paths", "");
      Files.writeString(paths, String.join("\0", dropped), StandardCharsets.UTF_8);
      Map<String, String> env = Map.of("GIT_INDEX_FILE", index.toString(), "GIT_LITERAL_PATHSPECS", "1");
      must(env, dir, "read-tree", head);
      if (!dropped.isEmpty()) {
        must(env, dir, "reset", "-q", keep, "--pathspec-from-file=" + paths, "--pathspec-file-nul");
      }
      List<String> args = new ArrayList<>(List.of("commit-tree", must(env, dir, "write-tree").strip()));
      parents.forEach(p -> args.addAll(List.of("-p", p)));
      args.addAll(List.of("-m", message));
      return must(dir, args.toArray(String[]::new)).strip();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } finally {
      deleteQuietly(index);
      deleteQuietly(paths);
    }
  }

  private static void deleteQuietly(Path p) {
    try {
      if (p != null) {
        Files.deleteIfExists(p);
      }
    } catch (IOException e) {
      // temp file, the OS cleans it up
    }
  }

  /** FR-30: pushes exactly one verified commit to the ticket branch. No '+' in the refspec and no --force: never a force-push. */
  public void push(Path dir, String commit, String branch) {
    if (!commit.matches("[0-9a-f]{40}") || branch.startsWith("+") || branch.startsWith("-")) {
      throw new IllegalArgumentException("Commit hoặc branch không hợp lệ: " + commit + " " + branch);
    }
    com.devmap.config.Trial.refuse("push");
    must(dir, "push", "origin", commit + ":refs/heads/" + branch);
  }

  /** URL of origin, or null when the folder is not a repo or has no origin. */
  public String remoteUrl(Path dir) {
    if (!isRepository(dir)) {
      return null;
    }
    Out o = run(dir, "remote", "get-url", "origin");
    return o.ok() && !o.output().isBlank() ? o.output().strip() : null;
  }

  /** `git clone url target` with the machine's credentials; target must not exist yet. */
  public void cloneRepo(String url, Path target) {
    if (url.startsWith("-")) {
      throw new IllegalArgumentException("URL remote không hợp lệ: " + url);
    }
    Path parent = target.toAbsolutePath().getParent();
    try {
      Files.createDirectories(parent);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    must(parent, "clone", "-q", "--", url, target.toAbsolutePath().toString());
  }

  /** Name and e-mail set in this clone only: a commit made in to is by the same person. */
  public void copyIdentity(Path from, Path to) {
    for (String key : List.of("user.name", "user.email")) {
      Out o = run(from, "config", "--local", key);
      if (o.ok() && !o.output().isBlank()) {
        must(to, "config", key, o.output().strip());
      }
    }
  }

  /** Path → content hash of every file in the commit. */
  public Map<String, String> blobs(Path dir, String commit) {
    Map<String, String> out = new java.util.TreeMap<>();
    must(dir, "-c", "core.quotePath=false", "ls-tree", "-r", commit).lines().forEach(l -> { // "100644 blob <hash>\t<path>"
      int tab = l.indexOf('\t');
      out.put(l.substring(tab + 1), l.substring(0, tab).substring(l.lastIndexOf(' ', tab) + 1));
    });
    return out;
  }

  /** "path:line:text" of every line in the commit that matches the extended regex, under a folder. */
  public List<String> grep(Path dir, String commit, String regex, String under) {
    Out o = run(dir, "-c", "core.quotePath=false", "grep", "-nIE", regex, commit, "--", under); // exit 1 = no match
    return o.ok() ? o.output().lines().map(l -> l.substring(commit.length() + 1)).toList() : List.of();
  }

  /** Paths that differ between exactly these two commits, both names of a rename. */
  public List<String> differences(Path dir, String from, String to) {
    return must(dir, "-c", "core.quotePath=false", "diff", "--no-renames", "--name-only", from, to).lines()
        .filter(l -> !l.isBlank()).toList();
  }

  /** First lines of the commits to has and from has not, newest first; without from, the last ones of to. */
  public List<String> subjects(Path dir, String from, String to, int max) {
    if (!hasCommit(dir, to)) {
      return List.of();
    }
    return must(dir, "log", "--format=%h %s", "-" + max, hasCommit(dir, from) ? from + ".." + to : to).lines().toList();
  }

  /** SD-20: a folder of sample files becomes a repo without a remote, branches main and test. */
  public void initSample(Path dir) {
    must(dir, "init", "-q", "-b", "main");
    must(dir, "config", "user.name", "devmap");
    must(dir, "config", "user.email", "devmap@example.invalid");
    must(dir, "config", "core.autocrlf", "false");
    must(dir, "add", "-A");
    must(dir, "commit", "-q", "-m", "initial");
    must(dir, "branch", "test");
  }

  public void setOrigin(Path dir, String url) {
    must(dir, "remote", "set-url", "origin", url);
  }

  /** Every file of a commit or tree as a zip, without touching the working folder. */
  public void archive(Path dir, String tree, Path zip) {
    must(dir, "archive", "--format=zip", "-o", zip.toAbsolutePath().toString(), tree);
  }

  /**
   * SD-09: the history of commit has a commit that names the ticket and is not older than the ticket's own last one: it was merged,
   * squashed or rebased in, whatever its sha became. Null when this clone does not know one of the commits.
   */
  public Boolean contains(Path dir, String commit, String ticket, String last) {
    if (!hasCommit(dir, commit) || !hasCommit(dir, last)) {
      return null;
    }
    String since = must(dir, "show", "-s", "--format=%cI", last).strip();
    return !must(dir, "log", "-1", "--format=%H", "-E", "--grep=(^|[^A-Za-z0-9-])" + ticket + "([^0-9]|$)", "--since=" + since, commit)
        .isBlank();
  }

  public boolean hasOrigin(Path dir) {
    return run(dir, "remote", "get-url", "origin").ok();
  }

  /** "abc1234 subject" lines of the commits in from..to. */
  public List<String> log(Path dir, String from, String to) {
    String out = must(dir, "log", "--format=%h %s", from + ".." + to);
    return out.isEmpty() ? List.of() : List.of(out.split("\n"));
  }

  /** "sha subject" (full sha) of the commits in to that none of the known commits contains, newest first. */
  public List<String> logExcept(Path dir, String to, List<String> known) {
    List<String> args = new java.util.ArrayList<>(List.of("log", "--format=%H %s", to, "--not"));
    args.addAll(known);
    String out = must(dir, args.toArray(String[]::new));
    return out.isEmpty() ? List.of() : List.of(out.split("\n"));
  }

  /** Files these commits themselves changed. */
  public List<String> filesOf(Path dir, List<String> commits) {
    List<String> args = new java.util.ArrayList<>(List.of("-c", "core.quotepath=off", "show", "--format=", "--name-only"));
    args.addAll(commits);
    return must(dir, args.toArray(String[]::new)).lines().filter(l -> !l.isBlank()).distinct().sorted().toList();
  }

  public List<String> changedFiles(Path dir, String from, String to) {
    String out = must(dir, "-c", "core.quotepath=off", "diff", "--name-only", from + "..." + to);
    return out.isEmpty() ? List.of() : List.of(out.split("\n"));
  }

  /**
   * Lines a branch changed since it left from (merge base), committed or not, by repo-relative path. An empty set = the whole
   * file (untracked). A pure deletion marks the lines around it, so a file the ticket touched never maps to "nothing changed".
   */
  public Map<String, Set<Integer>> changedLines(Path dir, String from) {
    String base = must(dir, "merge-base", from, "HEAD").strip();
    Map<String, Set<Integer>> out = new LinkedHashMap<>();
    Set<Integer> current = null;
    for (String l : must(dir, "-c", "core.quotepath=off", "diff", "-U0", "--no-color", "-M", base).split("\n")) {
      if (l.startsWith("+++ ")) {
        current = l.equals("+++ /dev/null") ? null : out.computeIfAbsent(l.substring(6), k -> new TreeSet<>());
      } else if (l.startsWith("@@") && current != null) {
        Matcher m = HUNK.matcher(l);
        if (m.find()) {
          int start = Integer.parseInt(m.group(1));
          int count = m.group(2) == null ? 1 : Integer.parseInt(m.group(2));
          // +start,0 = lines removed after line start
          int last = count == 0 ? start + 1 : start + count - 1;
          for (int i = Math.max(1, start); i <= last; i++) {
            current.add(i);
          }
        }
      }
    }
    uncommitted(dir).forEach(p -> out.putIfAbsent(p, new TreeSet<>()));
    return out;
  }

  /** What branch changed since it left from, committed or not (new untracked files too): merge base → {@link #workTree}. */
  public String diffText(Path dir, String from, String branch) {
    String base = mergeBase(dir, from, tip(dir, branch));
    return must(dir, "diff", base == null ? from : base, workTree(dir, branch));
  }
  /** Content of path at commit (works in worktrees too), or null when the file does not exist there. */
  public String show(Path dir, String commit, String path) {
    Out o = run(dir, "show", commit + ":" + path);
    return o.ok() ? o.output() : null;
  }

  /** Every file path in the commit's tree. */
  public List<String> listFiles(Path repo, String commit) {
    try (Git git = Git.open(repo.toFile()); RevWalk walk = new RevWalk(git.getRepository());
        TreeWalk tw = new TreeWalk(git.getRepository())) {
      tw.addTree(walk.parseCommit(ObjectId.fromString(commit)).getTree());
      tw.setRecursive(true);
      List<String> out = new ArrayList<>();
      while (tw.next()) {
        out.add(tw.getPathString());
      }
      return out;
    } catch (IOException e) {
      throw new UncheckedIOException("Không đọc được cây commit " + commit + " ở " + repo, e);
    }
  }

  /** Files added, modified, renamed or deleted between two commits (AIR-06: incremental by git diff). */
  public List<Change> diff(Path repo, String from, String to) {
    try (Git git = Git.open(repo.toFile()); ObjectReader reader = git.getRepository().newObjectReader();
        RevWalk walk = new RevWalk(git.getRepository())) {
      CanonicalTreeParser a = new CanonicalTreeParser(null, reader, walk.parseCommit(ObjectId.fromString(from)).getTree());
      CanonicalTreeParser b = new CanonicalTreeParser(null, reader, walk.parseCommit(ObjectId.fromString(to)).getTree());
      List<Change> out = new ArrayList<>();
      for (DiffEntry e : git.diff().setOldTree(a).setNewTree(b).call()) {
        switch (e.getChangeType()) {
          case DELETE -> out.add(new Change(e.getOldPath(), e.getOldPath(), true));
          case RENAME -> {
            out.add(new Change(e.getOldPath(), e.getOldPath(), true));
            out.add(new Change(e.getNewPath(), e.getOldPath(), false));
          }
          default -> out.add(new Change(e.getNewPath(), null, false));
        }
      }
      return out;
    } catch (IOException | GitAPIException e) {
      throw new IllegalStateException("Không diff được " + from + ".." + to + " ở " + repo + ": " + e.getMessage(), e);
    }
  }

  /**
   * Streams the content of the files at a commit whose path passes {@code include}, opening the repo once.
   * The filter runs on the path before any byte is read, so excluded (secret) files are never opened.
   */
  public void readFiles(Path repo, String commit, Predicate<String> include, BiConsumer<String, byte[]> sink) {
    try (Git git = Git.open(repo.toFile()); RevWalk walk = new RevWalk(git.getRepository());
        TreeWalk tw = new TreeWalk(git.getRepository())) {
      RevCommit c = walk.parseCommit(ObjectId.fromString(commit));
      tw.addTree(c.getTree());
      tw.setRecursive(true);
      while (tw.next()) {
        String path = tw.getPathString();
        if (include.test(path)) {
          sink.accept(path, git.getRepository().open(tw.getObjectId(0)).getBytes());
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Không đọc được commit " + commit + " ở " + repo, e);
    }
  }
}
