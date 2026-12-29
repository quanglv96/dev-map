package com.devmap.ticket;

/**
 * BR-07: one question an agent asked the PMO, a line of data in questions.json of the ticket (never parsed out of a document).
 * id: PQ-n, not to be mixed up with Q-n of analysis.md. session: number of the room message of the session that asked (null = imported).
 * round: approval round it was asked in. sent: the answer already went to an agent session.
 */
public record Question(String id, String text, String role, Integer session, int round, String status, String answer, String reason,
    boolean sent, String asked, String closed) {

  public static final String OPEN = "open";
  public static final String ANSWERED = "answered";
  public static final String CLOSED = "closed";

  public boolean open() {
    return OPEN.equals(status);
  }

  boolean unsent() {
    return ANSWERED.equals(status) && !sent;
  }

  Question answered(String text2, boolean delivered, String at) {
    return new Question(id, text, role, session, round, ANSWERED, text2, null, delivered, asked, at);
  }

  Question closed(String why, String at) {
    return new Question(id, text, role, session, round, CLOSED, null, why, sent, asked, at);
  }

  Question withSent(boolean v) {
    return new Question(id, text, role, session, round, status, answer, reason, v, asked, closed);
  }
}
