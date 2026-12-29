// The store behind every page: BRD §6 cases the browser decides (SYNC-19, 39, 40, 41, 51), without a browser.
import assert from "node:assert/strict";
import { test } from "node:test";
import { createStore } from "../../main/resources/static/assets/store.js";

const view = (ticketId, revision, status = "analysis", items = []) => ({ ticketId, revision, status, activity: null, pmoItems: items });

/** A fake server and the pages it serves. */
function server(...views) {
  const now = new Map(views.map((v) => [v.ticketId, v]));
  const page = () => {
    const redrawn = [];
    const s = createStore({ fetchOne: async (id) => now.get(id), fetchAll: async () => [...now.values()], changed: (id) => redrawn.push(id) });
    return { s, redrawn };
  };
  return { now, page };
}

test("SYNC-41 events in the wrong order never go back to an older revision", async () => {
  const { now, page } = server(view("A", 10));
  const { s } = page();
  await s.reloadAll();
  now.set("A", view("A", 12, "ready"));
  await s.event({ prev: 11, revision: 12, view: view("A", 12, "ready") });
  await s.event({ prev: 10, revision: 11, view: view("A", 11, "wait_approval") });
  assert.equal(s.get("A").status, "ready");
  assert.equal(s.put(view("A", 9, "new")), false);
});

test("BR-02 a gap in the numbers reads the ticket again", async () => {
  const { now, page } = server(view("A", 10));
  const { s, redrawn } = page();
  await s.reloadAll();
  now.set("A", view("A", 14, "implement"));
  await s.event({ prev: 12, revision: 13, view: view("A", 13, "ready") });
  assert.equal(s.get("A").status, "implement");
  assert.deepEqual(redrawn, [null, "A", "A"]);
});

test("SYNC-39 changed while the stream was down: right after the reconnect, no page reload", async () => {
  const { now, page } = server(view("A", 10), view("B", 5));
  const { s } = page();
  await s.reloadAll();
  s.offline();
  now.set("A", view("A", 20, "done"));
  now.delete("B");
  await s.back();
  assert.equal(s.get("A").status, "done");
  assert.equal(s.get("B"), undefined);
  assert.equal(s.canAct(), true);
});

test("SYNC-40 offline: the time of the data is known and nothing may change a status", async () => {
  let clock = new Date("2026-12-29T09:00");
  const s = createStore({ fetchOne: async () => null, fetchAll: async () => [view("A", 1)], now: () => clock });
  await s.reloadAll();
  clock = new Date("2026-12-29T09:20");
  s.offline();
  assert.equal(s.canAct(), false);
  assert.equal(s.lastAt().getMinutes(), 0);
});

test("SYNC-19 two tabs: approving in A changes B; a click made on B's old page still names the old revision", async () => {
  const ask = [{ kind: "approve", key: "approve:0" }];
  const { page } = server(view("A", 10, "wait_approval", ask));
  const b = page();
  await b.s.reloadAll();
  b.s.drawn("A", 10);
  await b.s.event({ prev: 10, revision: 11, view: view("A", 11, "ready") });
  assert.equal(b.s.get("A").pmoItems.length, 0); // B's card is gone
  assert.equal(b.s.revisionFor("A"), 10); // the server refuses it (SYNC-19 in StateFlowTest)
  b.s.drawn("A", 11);
  assert.equal(b.s.revisionFor("A"), 11);
});

test("SYNC-51 list and ticket page read one store: both and the counter change together", async () => {
  const { page } = server(view("A", 1, "wait_approval", [{ kind: "approve" }]), view("B", 1, "new", [{ kind: "start" }]));
  const { s, redrawn } = page();
  await s.reloadAll();
  assert.equal(s.pending(), 1);
  await s.event({ prev: 1, revision: 2, view: view("A", 2, "ready") });
  assert.equal(s.pending(), 0);
  assert.equal(s.get("A").status, "ready");
  assert.equal(s.all().find((v) => v.ticketId === "A").status, "ready");
  assert.deepEqual(redrawn, [null, "A"]);
});
