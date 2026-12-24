// Header quota widget: the Claude account's 5-hour and 7-day usage as "28-56", like the taskbar widget (ClaudeTaskbar.ps1).
import { t } from "./i18n.js";
import { api, el, fill } from "./lib.js";

const REFRESH_MS = 120 * 1000;
const WARN_AT = 70;
const DANGER_AT = 90;

const level = (pct) => (pct >= DANGER_AT ? "full" : pct >= WARN_AT ? "warn" : "");
const shown = (w) => (w?.pct ?? "--");
const when = (iso) => (iso ? new Date(iso).toLocaleString([], { weekday: "short", hour: "2-digit", minute: "2-digit" }) : "?");

function windowRow(key, w) {
  if (!w) {
    return null;
  }
  const pct = w.pct ?? 0;
  return [el("div", {}, el("strong", {}, t(key)), ` · ${t("quotaUsed", { pct })}`),
    el("div", { class: "meter" }, el("span", { class: level(pct), style: `width:${Math.min(pct, 100)}%` })),
    el("div", { class: "muted" }, t("quotaReset", { at: when(w.resetsAt) }))];
}

export function mountQuota(box) {
  const render = (q) => {
    const max = Math.max(q.fiveHour?.pct ?? 0, q.sevenDay?.pct ?? 0);
    const stale = q.error && !q.fiveHour;
    fill(box, el("summary", { class: `quota-sum ${stale ? "full" : level(max)}`, title: t("quotaWidget.hint") },
      stale ? "!" : `${shown(q.fiveHour)}-${shown(q.sevenDay)}`),
    el("div", {},
      el("strong", {}, t("quotaWidget.title")),
      windowRow("quota.five_hour", q.fiveHour),
      windowRow("quota.seven_day", q.sevenDay),
      q.error ? el("p", { class: "error" }, q.error) : null,
      el("div", { class: "row" },
        el("small", { class: "muted grow" }, q.fetchedAt ? t("quotaSeen", { at: new Date(q.fetchedAt).toLocaleTimeString() }) : ""),
        el("button", { type: "button", class: "link small", onclick: () => load(true) }, t("quotaWidget.refresh")))));
  };
  const load = (force) => api(`/api/quota${force ? "?force=true" : ""}`).then(render).catch(() => {
    // the server is down: the offline banner says so, the box keeps its last numbers
  });
  load(false);
  setInterval(() => load(false), REFRESH_MS);
}
