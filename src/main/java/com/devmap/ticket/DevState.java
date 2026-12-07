package com.devmap.ticket;

import java.util.ArrayList;
import java.util.List;

/**
 * dev.json in a ticket folder: the worktree of each repo and what has been verified and pushed. TaskService reads it to keep
 * the gates honest: SA verification only after a passing quality gate on the current code, Done only after the verified code
 * was committed (once) and pushed. direct: PMO option, no ticket branch: code on the branch the repo has checked out, pushed there.
 * options: what the PMO picked on the create form (CR-05).
 */
public record DevState(List<RepoWork> repos, List<String> approved, boolean direct, Options options) {

  /**
   * CR-05: manualStart: Dev waits for the PMO's "Triển khai" instead of starting by itself once the ticket is Ready; pmoTest: the PMO
   * tests by hand, no smoke/integration step, SA writes test steps for the PMO in verify.md; apiTest: Dev writes api-tests.md (curl
   * per AC, Postman imports curl); risk: level the PMO fixed on creation (null = SA proposes), the hard-rule raise does not apply.
   */
  public record Options(boolean manualStart, boolean pmoTest, boolean apiTest, RiskLevel risk) {
    public static final Options NONE = new Options(false, false, false, null);
  }

  /**
   * gateHead: git tree of the code the last passing gate ran on, uncommitted files included (null = not passed); pushedHead:
   * commit pushed after PMO confirmation.
   */
  public record RepoWork(String repo, String worktree, String branch, String baseBranch, String baseCommit, String gateHead,
      String pushedHead, String pulledAt) {

    RepoWork withWorktree(String path) {
      return new RepoWork(repo, path, branch, baseBranch, baseCommit, gateHead, pushedHead, pulledAt);
    }

    RepoWork withBase(String commit, String at) {
      return new RepoWork(repo, worktree, branch, baseBranch, commit, null, pushedHead, at);
    }

    RepoWork withGate(String head) {
      return new RepoWork(repo, worktree, branch, baseBranch, baseCommit, head, pushedHead, pulledAt);
    }

    RepoWork withPushed(String head) {
      return new RepoWork(repo, worktree, branch, baseBranch, baseCommit, gateHead, head, pulledAt);
    }
  }

  public static final DevState EMPTY = new DevState(List.of(), List.of(), false, Options.NONE);

  public DevState {
    repos = repos == null ? List.of() : List.copyOf(repos);
    approved = approved == null ? List.of() : List.copyOf(approved);
    options = options == null ? Options.NONE : options;
  }

  public RepoWork repo(String name) {
    return repos.stream().filter(r -> r.repo().equals(name)).findFirst().orElse(null);
  }

  DevState with(RepoWork work) {
    List<RepoWork> out = new ArrayList<>(repos.stream().filter(r -> !r.repo().equals(work.repo())).toList());
    out.add(work);
    return new DevState(out, approved, direct, options);
  }

  DevState withApproved(List<String> list) {
    return new DevState(repos, list, direct, options);
  }

  DevState withDirect(boolean value) {
    return new DevState(repos, approved, value, options);
  }

  DevState withOptions(Options value) {
    return new DevState(repos, approved, direct, value);
  }
}
