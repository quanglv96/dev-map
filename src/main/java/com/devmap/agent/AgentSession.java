package com.devmap.agent;

import com.devmap.ticket.TaskService.Actor;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One agent session = one PMO question (FR-37). The token is what the agent's MCP client presents; it names the project, ticket
 * and role, so the tools can never reach another ticket or project (NFR-06). log: everything the agent received (AC-10, AC-12).
 */
final class AgentSession {

  enum Role {
    SA(Actor.SA), DEV(Actor.DEV);

    final Actor actor;

    Role(Actor actor) {
      this.actor = actor;
    }
  }

  /** ask: answer the PMO; verify: SA checks Dev's diff against the request (FR-43); sync: started by an event (FR-77);
   * simplify: makes the diff smaller, nothing else (FR-241); review: reads the code of a ticket the PMO just finished, only
   * suggests (BR-14). */
  enum Mode { ASK, VERIFY, SYNC, SIMPLIFY, REVIEW }

  final String token;
  final String project;
  final String taskId;
  final Role role;
  final Mode mode;
  final int messageId;
  final Path workDir;
  final Path log;
  /** Id of the sync event that started this session (FR-77), null for a PMO question. */
  final String trigger;
  /** FR-94: set when DevMap asks the session to stop after its current file edit; every later tool call is refused. */
  volatile String stop;
  /** INV-3: another session of the ticket held the right to write when this one started: it only reads and answers. */
  volatile boolean reader;
  /** BR-40: the PMO only asked something: the session reads and answers, whatever else runs. */
  volatile boolean answerOnly;
  /** BR-43: "repo:file" this session read a part of. */
  final java.util.Set<String> opened = java.util.concurrent.ConcurrentHashMap.newKeySet();
  /** The agent process is gone: a gate or mutation run it started is killed. */
  volatile boolean ended;
  /** What the activity line shows instead of the usual text, null = the usual one ("Đang rút gọn: −38 dòng"). */
  volatile String activity;
  /** SIMPLIFY: repo → files of the diff when the session started, the only ones it may touch (FR-242). */
  final Map<String, Set<String>> diffFiles = new ConcurrentHashMap<>();
  /** SIMPLIFY: lines added minus removed by the session's edits. */
  final java.util.concurrent.atomic.AtomicInteger lines = new java.util.concurrent.atomic.AtomicInteger();
  /** Ticket documents the agent wrote in this session. */
  final Set<String> written = ConcurrentHashMap.newKeySet();
  /** FR-131: estimated tokens of tool results per "tool:name", for the token log. */
  final Map<String, Integer> toolTokens = new ConcurrentHashMap<>();
  /** FR-147: item or id → hash of what the session already holds (prompt or doc_get); unchanged ones are not sent again. */
  final Map<String, String> sent = new ConcurrentHashMap<>();

  AgentSession(String token, String project, String taskId, Role role, Mode mode, int messageId, Path workDir, Path log) {
    this(token, project, taskId, role, mode, messageId, workDir, log, null);
  }

  AgentSession(String token, String project, String taskId, Role role, Mode mode, int messageId, Path workDir, Path log,
      String trigger) {
    this.trigger = trigger;
    this.token = token;
    this.project = project;
    this.taskId = taskId;
    this.role = role;
    this.mode = mode;
    this.messageId = messageId;
    this.workDir = workDir;
    this.log = log;
  }
}
