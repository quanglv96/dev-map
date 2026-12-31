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

/** SD-16 → SD-18 on the result card; null for a ticket that is not DevMap's. */
export function reviewLines(self) {
  if (!self) {
    return null;
  }
  const { review } = self;
  const full = fullCheckState(self);
  const list = (title, rows, cls) => (rows.length ? el("div", { class: `self-review ${cls}` }, el("strong", {}, title), el("ul", { class: "small" }, rows)) : null);
  return [el("p", { class: review.fullCheckAt ? "small" : "small warn" }, t(full.key, full.params)),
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
        el("td", {}, t(`status.${x.status}`)), el("td", {}, x.codeDone ? "✓" : "–"), el("td", {}, running(x)),
        el("td", {}, x.costUsd.toFixed(2)))))),
  el("label", { class: "row" }, t("self.costLimit"), limit, actionButton(t("save"), "secondary", async () => {
    await api("/api/self/cost-limit", { method: "PUT", body: { usd: Number(limit.value) } });
    await again();
  }, error)), el("small", { class: "muted" }, t("self.costHint")), error);
}

/** The tab: Sức khoẻ, Đang sửa, Phiên bản. Read when it opens and on "Tải lại", nothing polls. */
export async function renderSelf(box) {
  const again = () => renderSelf(box);
  try {
    const o = await api("/api/self");
    const v = o.version;
    fill(box, el("div", { class: "row" }, el("h1", { class: "grow" }, t("self.title")), actionButton(t("self.reload"), "link", again)),
      o.project ? null : registerForm(o, again), healthList(o, again), o.project ? ticketTable(o, again) : null,
      el("section", { class: "card" }, el("h2", {}, t("self.version")),
        el("p", {}, v.commit ? el("code", {}, v.commit.slice(0, 8)) : t("self.unknown"), v.dirty ? ` ${t("self.dirty")}` : "", v.built ? ` · ${v.built}` : ""),
        el("p", { class: "muted small" }, t("self.updateHint"))));
  } catch (err) {
    showError(box, err);
  }
}
