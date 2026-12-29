// BR-01 → BR-03 on the page: the newest summary (TicketView) of every ticket. No DOM here, so node --test covers it.

/** fetchOne(id) and fetchAll() read the server; changed(id | null) tells the page to redraw one ticket or everything. */
export function createStore({ fetchOne, fetchAll, changed = () => {}, now = () => new Date() }) {
  const views = new Map();
  const shown = new Map(); // ticket → revision its page was drawn from: what a click on that page was decided on
  let online = true;
  let at = now();

  const put = (view) => {
    const have = views.get(view.ticketId);
    if (have && have.revision > view.revision) {
      return false; // SYNC-41: an answer or event that was overtaken never brings an old state back
    }
    views.set(view.ticketId, view);
    at = now();
    return !have || have.revision !== view.revision || have.activity?.text !== view.activity?.text;
  };

  return {
    get: (id) => views.get(id),
    all: () => [...views.values()],
    /** Tickets that wait for the PMO: the number in the tab title and on the group. */
    pending: () => [...views.values()].filter(needsPmo).length,
    /** The newest state known from any source: an SSE event, a reload, the body of a 409. */
    put,

    /** One SSE "view" event. A gap in the numbers means an event was missed: that ticket is read again. */
    async event({ prev, view }) {
      const have = views.get(view.ticketId);
      const gap = have && prev > have.revision;
      if (put(view)) {
        changed(view.ticketId);
      }
      if (gap) {
        await this.reload(view.ticketId);
      }
    },
    async reload(id) {
      if (put(await fetchOne(id))) {
        changed(id);
      }
    },
    /** At start and after every reconnect (SYNC-39). */
    async reloadAll() {
      const list = await fetchAll();
      const ids = new Set(list.map((v) => v.ticketId));
      [...views.keys()].filter((id) => !ids.has(id)).forEach((id) => views.delete(id));
      list.forEach(put);
      at = now();
      changed(null);
    },

    /** The page of a ticket was drawn from this revision; {@link revisionFor} sends it with the PMO's next action. */
    drawn(id, revision) {
      shown.set(id, revision);
    },
    revisionFor: (id) => shown.get(id) ?? views.get(id)?.revision,

    offline() {
      online = false;
    },
    back() {
      online = true;
      return this.reloadAll();
    },
    /** SYNC-40: no status changing action while the data on screen may be old. */
    canAct: () => online,
    lastAt: () => at
  };
}

/** A ticket nobody started yet waits, but is no reminder (same rule as TicketView.needsPmo). */
export const needsPmo = (view) => Boolean(view?.pmoItems.some((i) => i.kind !== "start"));
