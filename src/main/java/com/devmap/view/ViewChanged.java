package com.devmap.view;

/** BR-02: a ticket's summary changed. prev: the revision before it; a client that does not hold prev missed something and reloads. */
public record ViewChanged(String project, long prev, long revision, TicketView view) {
}
