// DevMap working on itself: the tab of the home page, the "Báo lỗi devmap" dialog and what gate 2 shows of a DevMap ticket.
import { t } from "./i18n.js";
import { actionButton, api, el, fill, lastActionText, localTime, showError } from "./lib.js";

/** SD-09: "devmap/BUG-3 fixed" → what the origin ticket shows. */
export function blockedBy(mark) {
  if (!mark) {
    return null;
  }
  const [at, fixed] = mark.split(" ");
  const [project, id] = at.split("/");
  return { project, id, fixed: fixed === "fixed" };
}

/** What gate 2 says of the whole check: key and params for t(). */
export function fullCheckState({ review, progress }) {
  if (review.fullCheckAt) {
    return { key: "self.fullPassed", params: { at: review.fullCheckAt } };
  }
  return progress ? { key: "self.fullRunning", params: { n: progress.tests, of: progress.of, at: progress.since } } : { key: "self.fullNone", params: {} };
}

/** SELF-19: the code of a finished ticket does nothing until its build runs. */
export function ticketStatus(x) {
  return x.codeDone && x.running === false ? "self.notUpdated" : `status.${x.status}`;
}

/** SD-21: opens a trial; the real agent costs tokens, so it asks first. */
export async function openTrial(version, realAgent) {
  if (realAgent && !confirm(t("self.trialRealConfirm"))) {
    return;
  }
  await api("/api/self/trial", { method: "POST", body: { version, realAgent } });
}

/** What the PMO confirms before an update (SD-26: apart when going back would lose changes). */
export function updateQuestions(v) {
  return [v.previous ? { key: "self.rollbackConfirm", params: { id: v.id } } : { key: "self.updateConfirm", params: { id: v.id } },
    ...(v.dataProblem ? [{ key: "self.dataConfirm", params: { what: v.dataProblem } }] : [])];
}

/** SD-16 → SD-18 on the result card; null for a ticket that is not DevMap's. */
export function reviewLines(self) {
  if (!self) {
    return null;
  }
  const { review } = self;
  const full = fullCheckState(self);
  const list = (title, rows, cls) => (rows.length ? el("div", { class: `self-review ${cls}` }, el("strong", {}, title), el("ul", { class: "small" }, rows)) : null);
  const error = el("div", { role: "alert" });
  return [el("p", { class: review.fullCheckAt ? "small" : "small warn" }, t(full.key, full.params)),
    self.version ? el("div", { class: "row" }, el("small", { class: "grow" }, trialText(self.trial)),
      actionButton(t("self.trialOpen"), "secondary small", () => openTrial(self.version, false), error), error) : null,
    list(t("self.zones"), review.protectedFiles.map((p) => el("li", {}, el("code", {}, p.file), ` · ${p.zone}`)), "warn"),
    list(t("self.tests"), review.tests.map((w) => el("li", {}, el("code", {}, w.file), ` · ${w.what.join("; ")}`,
      el("div", {}, w.reason ? t("self.reason", { text: w.reason }) : t("self.noReason")))), "warn"),
    list(t("self.prompts"), review.prompts.map((p) => el("li", {}, el("code", {}, p))), "")];
}

/** about: { project, ticket, error, at, errorKey }. The PMO reads and edits the masked draft; only the button makes a ticket. */
export async function openReport(about) {
  const error = el("div", { role: "alert" });
  const body = el("div", {}, t("working"));
  const dialog = el("dialog", { class: "proposal-dialog", "aria-label": t("self.report") },
    el("div", { class: "row" }, el("h3", { class: "grow" }, t("self.report")),
      el("button", { type: "button", class: "link", "aria-label": t("away.close"), onclick: () => dialog.close() }, "✕")), body, error);
  dialog.addEventListener("close", () => dialog.remove());
  document.body.append(dialog);
  dialog.showModal();
  const place = { project: about.project ?? null, ticket: about.ticket ?? null, errorKey: about.errorKey ?? null };
  try {
    const d = await api("/api/self/report/preview", { method: "POST",
      body: { ...place, action: lastActionText(), error: about.error ?? null, at: about.at ?? localTime() } });
    const title = el("input", { value: d.title });
    const text = el("textarea", { rows: 9 }, d.text);
    const more = el("textarea", { rows: 12, class: "mono" }, d.attachment);
    const blocks = el("input", { type: "checkbox" });
    fill(body, el("p", { class: "muted small" }, t("self.reportHint", { n: d.masked })),
      el("div", { class: "form" }, el("label", {}, t("self.reportTitle"), title), el("label", {}, t("self.reportText"), text),
        el("label", {}, t("self.reportMore"), more),
        place.ticket ? el("label", { class: "check" }, blocks, " ", t("self.reportBlocks", { id: place.ticket })) : null),
      el("div", { class: "row" }, actionButton(t("self.reportCreate"), "primary", async () => {
        const made = await api("/api/self/report", { method: "POST",
          body: { ...place, title: title.value, text: text.value, attachment: more.value, blocks: blocks.checked } });
        fill(body, el("p", {}, t("self.reportDone", { id: made.id }), " ",
          el("a", { href: `/${made.project}#task=${encodeURIComponent(made.id)}` }, made.id)));
        window.dispatchEvent(new HashChangeEvent("hashchange"));
      }, error)));
  } catch (err) {
    fill(body);
    showError(error, new Error(err.message)); // no report about a report that failed
  }
}

function registerForm(o, again) {
  const error = el("div", { role: "alert" });
  const data = el("input", { value: o.suggestedData ?? "", placeholder: "D:/devmap-data" });
  const source = el("input", { value: o.suggestedSource ?? "", placeholder: "D:/src/devmap" });
  const branch = el("input", { placeholder: "master" });
  return el("section", { class: "card" }, el("h2", {}, t("self.register")), el("p", { class: "muted" }, t("self.registerHint")),
    el("div", { class: "form" }, el("label", {}, t("dataRoot"), data), el("label", {}, t("self.source"), source),
      el("label", {}, t("baseBranch"), branch),
      actionButton(t("self.registerDo"), "primary", async () => {
        await api("/api/self/register", { method: "POST", body: { dataRoot: data.value, source: source.value, baseBranch: branch.value } });
        await again();
      }, error), error));
}

function healthList(o, again) {
  const error = el("div", { role: "alert" });
  return el("section", { class: "card" }, el("h2", {}, t("self.health")), o.health.length === 0 ? el("p", { class: "muted" }, t("self.healthy"))
    : el("ul", { class: "plain" }, o.health.map((h) => el("li", {},
      el("strong", {}, h.title), h.count > 1 ? el("span", { class: "badge" }, t("self.times", { n: h.count })) : null,
      el("div", { class: "small muted clamp3", title: h.detail }, h.detail ?? ""), el("div", { class: "row" },
        el("small", { class: "muted" }, h.last ?? ""),
        o.project ? el("button", { type: "button", class: "link small", onclick: () => openReport({ project: h.project, ticket: h.ticket,
          errorKey: h.kind === "error" ? h.key : null, error: h.kind === "error" ? null : `${h.title}: ${h.detail}` }) }, t("self.makeTicket")) : null,
        actionButton(t("self.ignore"), "link small", async () => {
          await api("/api/self/ignore", { method: "POST", body: { key: h.key } });
          await again();
        }, error))))), error);
}

function ticketTable(o, again) {
  const error = el("div", { role: "alert" });
  const limit = el("input", { type: "number", min: 1, max: 1000, step: 1, value: o.config.costLimitUsd, class: "short" });
  const running = (x) => (x.running === null ? t("self.unknown") : x.running ? "✓" : "–");
  return el("section", { class: "card" }, el("h2", {}, t("self.fixing")), o.tickets.length === 0 ? el("p", { class: "muted" }, t("none"))
    : el("table", {}, el("thead", {}, el("tr", {}, ["self.ticket", "self.status", "self.codeDone", "self.running", "self.cost"].map((k) => el("th", {}, t(k))))),
      el("tbody", {}, o.tickets.map((x) => el("tr", {},
        el("td", {}, el("a", { href: `/${o.project}#task=${encodeURIComponent(x.id)}` }, x.id), " ", x.title,
          x.watch ? el("span", { class: "badge", title: x.watch }, t("self.watch")) : null),
        el("td", {}, t(ticketStatus(x))), el("td", {}, x.codeDone ? "✓" : "–"), el("td", {}, running(x)),
        el("td", {}, x.costUsd.toFixed(2)))))),
  el("label", { class: "row" }, t("self.costLimit"), limit, actionButton(t("save"), "secondary", async () => {
    await api("/api/self/cost-limit", { method: "PUT", body: { usd: Number(limit.value) } });
    await again();
  }, error)), el("small", { class: "muted" }, t("self.costHint")), error);
}

/** trial: { at, data } or null. */
function trialText(trial) {
  return !trial ? t("self.trialNone") : trial.data ? t("self.trialData", { at: trial.at, what: trial.data }) : t("self.trialOk", { at: trial.at });
}

function versionCard(v, o, again) {
  const error = el("div", { role: "alert" });
  const real = el("input", { type: "checkbox" });
  const update = async (whenIdle) => {
    if (!updateQuestions(v).every((q) => confirm(t(q.key, q.params)))) {
      return;
    }
    const r = await api("/api/self/update", { method: "POST", body: { version: v.id, whenIdle, dataLossSeen: Boolean(v.dataProblem) } });
    if (r.started) {
      fill(error, el("p", { class: "warn" }, t("self.updating")));
    } else if (whenIdle) {
      await again();
    } else {
      fill(error, el("p", { class: "warn" }, t("self.busy")), el("ul", { class: "small" }, r.busy.map((b) => el("li", {}, b))),
        actionButton(t("self.whenIdle"), "secondary", () => update(true), error));
    }
  };
  const may = o.launcher && !o.waiting && (v.commit || v.previous) && !v.needsTrial;
  return el("li", {}, el("div", {}, el("strong", {}, el("code", {}, v.id)), v.ticket ? ` · ${v.ticket}` : "", ` · ${v.added} `,
    v.current ? el("span", { class: "badge" }, t("self.current")) : v.previous ? el("span", { class: "badge" }, t("self.previous")) : null),
  v.current ? null : [
    el("small", {}, v.commit || v.previous ? "" : t("self.notOnBase"), v.needsTrial ? ` ${t("self.needsTrial", { why: v.needsTrial })}` : "", " ",
      v.previous ? "" : trialText(v.triedAt ? { at: v.triedAt, data: v.dataProblem } : null)),
    v.changes.length ? el("details", {}, el("summary", {}, t("self.changes", { n: v.changes.length })),
      el("ul", { class: "small" }, v.changes.map((c) => el("li", {}, c)))) : null,
    el("div", { class: "row" },
      actionButton(t("self.trialOpen"), "secondary", async () => {
        await openTrial(v.id, real.checked);
        await again();
      }, error),
      el("label", { class: "check small" }, real, " ", t("self.trialReal")),
      may ? actionButton(t(v.previous ? "self.rollback" : "self.update"), "primary", () => update(false), error) : null)], error);
}

/** SD-19 → SD-28: running, waiting and old versions. */
function versionSection(o, v, registered, again) {
  const error = el("div", { role: "alert" });
  const failed = o.state.failed;
  return el("section", { class: "card" }, el("h2", {}, t("self.version")),
    el("p", {}, t("self.runs"), " ", v.commit ? el("code", {}, v.commit.slice(0, 8)) : t("self.unknown"), v.dirty ? ` ${t("self.dirty")}` : "",
      v.built ? ` · ${v.built}` : ""),
    o.launcher ? null : el("p", { class: "warn" }, t("self.noLauncher")),
    failed ? el("div", { class: "self-review warn" }, el("strong", {}, t("self.failed", { id: failed, at: o.state.failedAt })),
      el("p", {}, o.state.failedWhy), o.state.failedLog ? el("details", {}, el("summary", {}, "log"), el("pre", { class: "small" }, o.state.failedLog)) : null) : null,
    o.waiting ? el("div", { class: "row" }, el("span", { class: "grow warn" }, t("self.waiting", { id: o.waiting, busy: o.busy.join("; ") })),
      actionButton(t("self.cancel"), "secondary", async () => {
        await api("/api/self/update", { method: "DELETE" });
        await again();
      }, error)) : null,
    o.trial ? el("div", { class: "row" }, el("span", { class: "grow" }, t("self.trialRuns", { id: o.trial.version, port: o.trial.port })),
      actionButton(t("self.trialStop"), "secondary", async () => {
        await api("/api/self/trial", { method: "DELETE" });
        await again();
      }, error)) : null,
    o.trialError ? el("pre", { class: "small error" }, o.trialError) : null,
    o.versions.length ? el("ul", { class: "plain" }, o.versions.map((x) => versionCard(x, o, again))) : el("p", { class: "muted" }, t("self.noVersions")),
    o.prepareError ? el("pre", { class: "small error" }, o.prepareError) : null,
    !registered ? null : o.preparing ? el("p", {}, t("self.preparing", { at: o.preparing.since, n: o.preparing.tests, of: o.preparing.of }))
      : actionButton(t("self.prepare"), "secondary", async () => {
        await api("/api/self/versions/prepare", { method: "POST" });
        await again();
      }, error),
    el("p", { class: "muted small" }, t("self.updateHint")), error);
}

const BRD_STATES = ["DRIFT", "FAIL", "MISSING", "UNCHECKED", "PASS"];

/** SD-11: rows per state, in the order the PMO should look at them. */
export function brdCounts(rows) {
  return BRD_STATES.map((state) => ({ state, n: rows.filter((r) => r.state === state).length }));
}

/** SD-13: what the PMO can do with a row: [how, i18n key]. A row with a test that only has to run needs no ticket. */
export function brdActions(row) {
  return { PASS: [], FAIL: [["code", "brd.fixCode"], ["brd", "brd.fixBrd"]], DRIFT: [["code", "brd.fixCode"], ["brd", "brd.fixBrd"]],
    MISSING: [["code", "brd.build"], ["brd", "brd.fixBrd"]], UNCHECKED: row.tests.length ? [] : [["test", "brd.writeTest"]] }[row.state];
}

function brdRow(r, project, again) {
  const error = el("div", { role: "alert" });
  const place = (p) => el("li", {}, el("code", {}, p));
  const act = (label, path, body) => actionButton(label, "link small", async () => {
    const made = await api(`/api/self/brd/${r.code}/${path}`, { method: "POST", body });
    if (made?.id) {
      fill(error, el("a", { href: `/${project}#task=${encodeURIComponent(made.id)}` }, made.id));
    } else {
      await again();
    }
  }, error);
  return el("li", {}, el("details", {},
    el("summary", {}, el("span", { class: `badge brd-${r.state}` }, t(`brd.${r.state}`)), " ", el("strong", {}, r.code), " ",
      el("span", { class: "small" }, r.text.replace(/[*|`]+/g, " ").replace(r.code, "").replace(/^[\s.]+/, "").slice(0, 110))),
    el("p", { class: "small" }, r.why),
    r.tests.length ? el("ul", { class: "small" }, r.tests.map((x) => el("li", {}, el("strong", {}, t(`brd.test.${x.result}`)), " ", x.title,
      el("div", {}, el("code", {}, `${x.file}:${x.line}`))))) : null,
    r.evidence.length ? el("div", { class: "small" }, t("brd.code"), el("ul", {}, r.evidence.map(place))) : null,
    el("pre", { class: "small brd-text" }, r.text), el("div", { class: "small muted" }, `${r.file}:${r.line}`),
    el("div", { class: "row" }, brdActions(r).map(([how, key]) => act(t(key), "ticket", { how })),
      r.state === "UNCHECKED" || r.state === "MISSING" ? actionButton(t("brd.confirm"), "link small", async () => {
        const note = prompt(t("brd.confirmAsk", { code: r.code }));
        if (note) {
          await api(`/api/self/brd/${r.code}/confirm`, { method: "POST", body: { note } });
          await again();
        }
      }, error) : null,
      r.confirmed ? actionButton(t("brd.unconfirm"), "link small", async () => {
        await api(`/api/self/brd/${r.code}/confirm`, { method: "DELETE" });
        await again();
      }, error) : null), error));
}

/** SD-10 → SD-13. picked: the state shown; the first one that has rows when the PMO has not chosen. */
function brdSection(box, o, project, picked) {
  const error = el("div", { role: "alert" });
  const again = async () => brdSection(box, await api("/api/self/brd"), project, picked);
  const counts = brdCounts(o.rows);
  const state = picked ?? counts.find((c) => c.n)?.state ?? "PASS";
  const review = `/${project}#task=${encodeURIComponent(o.reviewTicket ?? "")}`;
  fill(box, el("h2", {}, t("brd.title")),
    el("p", { class: "small" }, t("brd.at", { commit: o.commit.slice(0, 8), n: o.rows.length }), " ",
      o.testedAt ? t("brd.tested", { at: o.testedAt }) : el("span", { class: "warn" }, t("brd.notTested"))),
    el("div", { class: "row" }, counts.map((c) => el("button", { type: "button", class: `chip ${c.state === state ? "active" : ""}`, "aria-pressed": c.state === state,
      onclick: () => brdSection(box, o, project, c.state) }, `${t(`brd.${c.state}`)} ${c.n}`))),
    el("ul", { class: "plain" }, o.rows.filter((r) => r.state === state).map((r) => brdRow(r, project, again))),
    el("div", { class: "row" },
      actionButton(t("brd.again"), "secondary", async () => brdSection(box, await api("/api/self/brd/refresh", { method: "POST" }), project, picked), error),
      o.reviewTicket ? el("a", { href: review }, t("brd.reviewing", { id: o.reviewTicket }))
        : o.toReview ? actionButton(t("brd.review", { n: Math.min(o.toReview, 40), of: o.toReview }), "secondary", async () => {
          if (confirm(t("brd.reviewAsk"))) {
            await api("/api/self/brd/review", { method: "POST" });
            await again();
          }
        }, error) : null), error);
}

/** The tab: Sức khoẻ, Đối chiếu BRD, Đang sửa, Phiên bản. Read when it opens and on "Tải lại", nothing polls. */
export async function renderSelf(box) {
  const again = () => renderSelf(box);
  try {
    const [o, versions] = await Promise.all([api("/api/self"), api("/api/self/versions")]);
    const v = o.version;
    const brd = el("section", { class: "card" }, el("h2", {}, t("brd.title")), t("working"));
    fill(box, el("div", { class: "row" }, el("h1", { class: "grow" }, t("self.title")), actionButton(t("self.reload"), "link", again)),
      o.project ? null : registerForm(o, again), healthList(o, again), o.project ? brd : null, o.project ? ticketTable(o, again) : null,
      versionSection(versions, v, Boolean(o.project), again));
    if (o.project) { // reads the whole code of the commit the first time: the rest of the tab does not wait for it
      api("/api/self/brd").then((x) => brdSection(brd, x, o.project)).catch((err) => showError(brd, err));
    }
  } catch (err) {
    showError(box, err);
  }
}
