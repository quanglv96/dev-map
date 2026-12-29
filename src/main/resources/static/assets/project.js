// Project workspace (localhost:7070/<project>): task list | task content | details and PMO decisions.
// Routes: #  overview · #config · #rules · #graph · #log · #new · #task=<id>
import { applyI18n, mountLangSwitch, t } from "./i18n.js";
import { WAITS_FOR_PMO, api, el, fill, notify, setFavicon, showError, workState } from "./lib.js";
import { GROUPS, blocking, displayKey, dormant, grouped, hoursSince, needsYou, tone, waitingSince } from "./flow.js";
import { renderConfig } from "./views/config.js";
import { onAgentEvent, tokens } from "./views/chat.js";
import { renderGraph } from "./views/graph.js";
import { mountSync, onSync, onSyncEvent, renderConflicts, syncStatus } from "./sync.js";
import { reportFocus, trayActive } from "./tray.js";
import { mountAway } from "./away.js";
import { mountQuota } from "./quota.js";
import { jiraChip } from "./views/jira.js";
import { renderLog } from "./views/log.js";
import { renderRules } from "./views/rules.js";
import { decide, flagList, renderNewTask, renderTask } from "./views/task.js";

applyI18n();
mountLangSwitch(document.getElementById("lang"));

const name = decodeURIComponent(location.pathname.split("/")[1]);
const api$ = `/api/projects/${encodeURIComponent(name)}`;
const mid = document.getElementById("mid");
const right = document.getElementById("right");
const list = document.getElementById("task-list");
const queueBox = document.getElementById("queue");
const search = document.getElementById("task-search");
const filterType = document.getElementById("filter-type");
const filterRisk = document.getElementById("filter-risk");
const state = { masked: 0 };
let project;
let tasks = [];
let refreshGraph = null;
let activity = { running: [], working: {}, failed: [], questions: {}, queueRunning: false };
let trayNotifies = false;

// FR-63: a tray link says /<project>?ticket=<id>; inside the page a ticket is the #task= route
const linkedTicket = new URLSearchParams(location.search).get("ticket");
if (linkedTicket) {
  history.replaceState(null, "", `${location.pathname}#task=${encodeURIComponent(linkedTicket)}`);
}

// FR-120: search by code or title, quick filters by type and risk level
search.placeholder = t("searchTask");
fill(filterType, el("option", { value: "" }, t("allTypes")),
  ["FEAT", "MAINT", "BUG"].map((v) => el("option", { value: v }, v)));
fill(filterRisk, el("option", { value: "" }, t("allRisks")),
  ["LIGHT", "STANDARD", "DEEP"].map((v) => el("option", { value: v }, t(`risk.${v}`))));
[search, filterType, filterRisk].forEach((f) => f.addEventListener("input", renderList));

// FR-116: the right column folds away; the left and middle columns always show
const cols = document.getElementById("cols");
const toggleRight = document.getElementById("toggle-right");
const RIGHT_KEY = "devmap.rightFolded";
const setRight = (folded) => {
  cols.classList.toggle("no-right", folded);
  toggleRight.setAttribute("aria-expanded", String(!folded));
  toggleRight.textContent = t(folded ? "showInfo" : "hideInfo");
  try {
    localStorage.setItem(RIGHT_KEY, folded ? "1" : "");
  } catch {
    // storage blocked: the choice lasts for this page only
  }
};
setRight((() => {
  try {
    return localStorage.getItem(RIGHT_KEY) === "1";
  } catch {
    return false;
  }
})());
toggleRight.addEventListener("click", () => setRight(!cols.classList.contains("no-right")));

function route() {
  const hash = location.hash.slice(1);
  if (hash.startsWith("task=")) {
    return { view: "task", id: decodeURIComponent(hash.slice(5)) };
  }
  return { view: ["config", "new", "graph", "rules", "log", "conflicts"].includes(hash) ? hash : "overview" };
}

function setHeader() {
  document.getElementById("project-name").textContent = project.name;
  document.getElementById("project-dot").style.background = project.config.color;
  setTabState();
}

const WORK_ORDER = ["dev", "verify", "sa", "pmo", "error"];

/**
 * Tab title and icon always say what is going on (AC-08): "(2) shop · Dev đang triển khai (FEAT-001) +1", with a dot colored
 * like the work pills: SA blue, Dev purple, SA verifying teal, PMO needed yellow, error red. (n) = tickets waiting for the PMO.
 */
function setTabState() {
  const states = tasks.map((x) => [x, workState(x, activity)]).filter(([, w]) => w)
    .sort((a, b) => WORK_ORDER.indexOf(a[1].cls) - WORK_ORDER.indexOf(b[1].cls));
  const pending = states.filter(([, w]) => w.cls === "pmo").length;
  const [top, w] = states[0] ?? [];
  const label = top ? `${t(w.key, { n: w.n })} (${top.id})${states.length > 1 ? ` +${states.length - 1}` : ""}` : "DevMap";
  document.title = `${pending ? `(${pending}) ` : ""}${project.name} · ${label}`;
  setFavicon(project.config.color, w?.cls);
}

const openTask = (id) => () => {
  location.hash = `task=${encodeURIComponent(id)}`;
};

/** What notifyChanges compares: the ticket objects of the last list (refreshTasks replaces them, so these stay as they were). */
const snapshot = () => new Map(tasks.map((x) => [x.id, x]));

/**
 * CR-04 FR-128: only a new decision card (a gate) or a new blocking card (a question, a blocking flag) reaches the OS, while this tab
 * is in the background. A plain status change, a finished step or an agent retrying shows on the page only.
 */
function notifyChanges(before, after) {
  if (trayNotifies) {
    return; // the tray icon already says it, also with the browser closed
  }
  for (const x of tasks) {
    const old = before.get(x.id);
    if (!old) {
      continue;
    }
    if (old.status !== x.status && WAITS_FOR_PMO.includes(x.status)) {
      notify(`${project.name} · ${x.id}`, t(`notify.${x.status}`, { title: x.title }), `${name}/${x.id}`, openTask(x.id), true);
    }
    const raised = blocking(x).filter((f) => !blocking(old).includes(f));
    if (raised.length) {
      notify(`${project.name} · ${x.id}`, t("notify.block", { what: t(`block.${raised[0]}`), title: x.title }), `${name}/${x.id}`,
        openTask(x.id), true);
    }
  }
  // SA/Dev asked the PMO something: stays on screen until the PMO clicks through
  for (const [id, n] of Object.entries(after.questions)) {
    if (n > (activity.questions[id] ?? 0)) {
      const x = tasks.find((y) => y.id === id);
      notify(`${project.name} · ${id}`, t("notify.questions", { n, title: x?.title ?? "" }), `${name}/${id}`, openTask(id), true);
    }
  }
}

async function refreshActivity(before) {
  const after = await api(`${api$}/agents`);
  if (before) {
    notifyChanges(before, after);
  }
  activity = after;
  setTabState();
  renderList();
  renderLive();
  renderUsage().catch(() => { /* the box just keeps its last numbers */ });
  await renderQueue();
}

const usageBox = document.getElementById("usage");

const clock = (epochSeconds) => new Date(epochSeconds * 1000).toLocaleString();
/** Translated name of a quota value, or the raw value for kinds this build does not know yet. */
const quotaLabel = (group, value) => (t(`${group}.${value}`) === `${group}.${value}` ? value : t(`${group}.${value}`));

/** FR-40 header box: project tokens and the account quota windows Claude Code reported in the latest session. */
async function renderUsage() {
  const u = await api(`${api$}/usage`);
  fill(usageBox, el("summary", {}, `${t("tokenUsage")}: ${tokens(u.today).toLocaleString()}`),
    el("div", {},
      el("strong", {}, t("tokens")),
      el("p", {}, t("tokensToday", { n: tokens(u.today).toLocaleString() }), el("br"),
        t("tokensProject", { n: tokens(u.project).toLocaleString() }), el("br"),
        t("tokensCost", { cost: u.project.costUsd.toFixed(4) }), el("br"),
        t("room.syncCost", { n: u.syncSessions ?? 0, tokens: tokens(u.sync).toLocaleString() })),
      u.quota.length === 0 ? el("p", { class: "muted" }, t("quotaNone")) : u.quota.map((q) => {
        // utilization is a fraction of the window; older Claude Code builds leave it out
        const pct = q.utilization === null || q.utilization === undefined ? null : Math.round(q.utilization <= 1 ? q.utilization * 100 : q.utilization);
        return [el("div", {}, el("strong", {}, quotaLabel("quota", q.type)), " · ", quotaLabel("quotaStatus", q.status),
          pct === null ? "" : ` · ${t("quotaUsed", { pct })}`),
        pct === null ? null : el("div", { class: "meter" },
          el("span", { class: pct >= 90 ? "full" : pct >= 70 ? "warn" : "", style: `width:${Math.min(pct, 100)}%` })),
        el("div", { class: "muted" }, [q.resetsAt ? t("quotaReset", { at: clock(q.resetsAt) }) : null,
          t("quotaSeen", { at: q.seenAt })].filter(Boolean).join(" · "))];
      })));
}

function mountNotifyButton() {
  const b = document.getElementById("notify-on");
  b.hidden = trayNotifies || !("Notification" in window) || Notification.permission !== "default";
  b.addEventListener("click", async () => {
    await Notification.requestPermission();
    b.hidden = true;
  });
}

/** FR-54: the ticket has a file kept twice after a sync conflict. */
function conflictPill(x) {
  return syncStatus()?.conflicts.some((c) => c.project === name && c.ticket === x.id)
    ? el("small", { class: "work error" }, t("sync.conflictPill")) : null;
}

function workPill(x) {
  const w = workState(x, activity);
  return w ? el("small", { class: `work ${w.cls}` }, t(w.key, { n: w.n })) : null;
}

/** PMO approved and queued: Dev implements from the documents; SA verifies by itself after Dev hands over. */
async function implement(id) {
  try {
    await api(`${api$}/tasks/${encodeURIComponent(id)}/implement`, { method: "POST" });
    await refreshActivity(null);
  } catch (err) {
    showError(queueBox, err);
  }
}

/** FR-118 line 2: what is going on now, or why it is blocked. */
function activityLine(x) {
  const f = x.flags ?? {};
  const block = blocking(x)[0];
  if (block === "needs_pmo") {
    return t("line.needsPmo", { why: f.needsPmo });
  }
  if (block) {
    const k = { agent_error: "agentError", env_unavailable: "envUnavailable", base_conflict: "baseConflict", sync_conflict: "syncConflict" }[block];
    return k ? t("line.blocked", { why: f[k].reason }) : t(`flag.${block}`, { ids: f.fileOverlap.join(", ") });
  }
  if (activity.questions?.[x.id]) {
    return t("work.questions", { n: activity.questions[x.id] });
  }
  const w = workState(x, activity);
  return activity.doing?.[x.id] ?? (w ? t(w.key, { n: w.n }) : "");
}

const RISK_ICON = { LIGHT: "○", STANDARD: "◐", DEEP: "●" };
const folded = new Map(); // group → folded, kept across refreshes

function row(x, r) {
  if (dormant(x)) {
    return el("li", { class: r.id === x.id ? "active" : "" },
      el("a", { href: `#task=${encodeURIComponent(x.id)}`, "data-task": x.id },
        el("div", { class: "row" }, el("strong", {}, x.id), el("span", { class: "grow ellipsis", title: x.title }, x.title), conflictPill(x))));
  }
  const wait = needsYou(x, activity) ? hoursSince(waitingSince(x)) : 0;
  const line = activityLine(x);
  return el("li", { class: r.id === x.id ? "active" : "" },
    el("a", { href: `#task=${encodeURIComponent(x.id)}`, "data-task": x.id },
      el("div", { class: "row" }, el("strong", {}, x.id), jiraChip(project?.config?.jira, x.externalRef),
        el("span", { class: "grow ellipsis", title: x.title }, x.title),
        el("small", { class: `label ${tone(x, activity)}` }, t(displayKey(x, activity)))),
      line ? el("div", { class: "task-activity", title: line }, line) : null,
      el("div", { class: "row small muted" },
        el("span", { title: t("riskLevel") }, `${RISK_ICON[x.riskLevel] ?? ""} ${t(`risk.${x.riskLevel}`)}`),
        conflictPill(x),
        wait >= 1 ? el("span", { class: "flag" }, t("waitedHours", { n: wait })) : null,
        flagList(x).filter((f) => !f.classList.contains("needs_pmo")))));
}

/** FR-117 → FR-120: fixed groups, "Cần bạn" first and longest wait on top; the first two open, the rest folded. */
function renderList() {
  const r = route();
  const q = search.value.trim().toLowerCase();
  const shown = tasks.filter((x) => (!q || x.id.toLowerCase().includes(q) || x.title.toLowerCase().includes(q))
    && (!filterType.value || x.type === filterType.value) && (!filterRisk.value || x.riskLevel === filterRisk.value));
  const groups = grouped(shown, activity);
  fill(list, GROUPS.map((g) => {
    if (g !== "needs" && groups[g].length === 0) {
      return null;
    }
    const box = el("details", { class: `task-group ${g}`, open: !(folded.get(g) ?? !["needs", "working"].includes(g)) },
      el("summary", {}, `${t(`group.${g}`)} (${groups[g].length})`),
      groups[g].length ? el("ul", {}, groups[g].map((x) => row(x, r)))
        : el("p", { class: "muted small" }, q || filterType.value || filterRisk.value ? t("noTasks")
          : t("group.needsEmpty", { n: groups.working.length })));
    box.addEventListener("toggle", () => folded.set(g, !box.open));
    return box;
  }));
}

const liveNav = document.getElementById("live-nav");

/** Strip under the top bar: one pill per ticket an agent works on now, click jumps to it; pause button while the queue runs. */
function renderLive() {
  const ids = Object.keys(activity.working ?? {});
  liveNav.hidden = ids.length === 0 && !activity.queueRunning;
  const at = route().id;
  fill(liveNav,
    el("span", { class: "live-title" }, el("span", { class: "pulse" }), t("liveNav")),
    ids.map((id) => {
      const x = tasks.find((y) => y.id === id);
      const w = x ? workState(x, activity) : null;
      return el("a", { class: `live-pill${id === at ? " active" : ""}`, href: `#task=${encodeURIComponent(id)}`, title: x?.title ?? id },
        el("span", { class: "pulse" }), el("strong", {}, id),
        x ? el("span", { class: "ellipsis live-name" }, x.title) : null,
        w ? el("small", { class: "muted" }, t(w.key, { n: w.n })) : null);
    }),
    el("span", { class: "spacer" }),
    activity.queueRunning ? el("button", { type: "button", class: "secondary small", onclick: () => setQueueRun(false) },
      `⏸ ${t("implementPause")}`) : null);
}

/** 10.9: J / K next / previous task, G then N the oldest "Cần bạn", A / R the pinned decision, / search. */
let lastKey = "";
document.addEventListener("keydown", (e) => {
  const typing = e.target.closest?.("input, textarea, select, [contenteditable]");
  if (typing || e.ctrlKey || e.metaKey || e.altKey) {
    return;
  }
  const key = e.key.toLowerCase();
  const ids = [...list.querySelectorAll("details[open] a[data-task]")].map((a) => a.dataset.task);
  const at = ids.indexOf(route().id);
  if (key === "/") {
    e.preventDefault();
    search.focus();
  } else if (key === "j" || key === "k") {
    const next = ids[at < 0 ? 0 : Math.min(Math.max(at + (key === "j" ? 1 : -1), 0), ids.length - 1)];
    if (next) {
      openTask(next)();
    }
  } else if (key === "n" && lastKey === "g") {
    const first = grouped(tasks, activity).needs[0];
    if (first) {
      openTask(first.id)();
    }
  } else if ((key === "a" || key === "r") && route().view === "task") {
    decide(key === "a"); // "a" on a push always opens the confirmation (FR-129)
  }
  lastKey = key;
});

const queueRun = el("div", { class: "queue-run" });

/** The queue button and the ticket page's pause button: both refresh the queue and the open ticket. */
async function setQueueRun(on) {
  try {
    activity = await api(`${api$}/queue/run`, { method: "POST", body: { on } });
    await renderQueue();
    renderLive();
    const r = route();
    if (r.view === "task" && !document.querySelector(EDITING)) {
      await renderTask(mid, right, name, r.id, state);
    }
  } catch (err) {
    showError(queueRun, err);
  }
}

window.addEventListener("queue-pause", () => setQueueRun(false));

function renderQueueRun() {
  const on = activity.queueRunning;
  fill(queueRun,
    el("button", { type: "button", class: on ? "secondary" : "primary", onclick: () => setQueueRun(!on) },
      t(on ? "implementPause" : "implement")),
    el("span", { class: "muted small" }, on
      ? [activity.queueTicket ? `${t("queueAt", { id: activity.queueTicket })}. ` : "", t("implementPauseHint")]
      : t("queueHint")));
}

async function renderQueue() {
  renderQueueRun();
  const queue = await api(`${api$}/queue`);
  if (queue.length === 0) {
    queueBox.replaceChildren(activity.queueRunning ? queueRun : "");
    return;
  }
  const ids = queue.map((x) => x.id);
  const move = async (i, delta) => {
    const order = [...ids];
    [order[i], order[i + delta]] = [order[i + delta], order[i]];
    try {
      await api(`${api$}/queue`, { method: "PUT", body: order });
      await renderQueue();
    } catch (err) {
      showError(queueBox, err);
    }
  };
  // while the queue runs every Ready ticket waits its turn, so only the pause button is offered
  const start = (x) => (activity.queueRunning ? null
    : el("button", { type: "button", class: "link", title: t("implementOne"), onclick: () => implement(x.id) }, "▶"));
  queueBox.replaceChildren(el("h3", { class: "section" }, `${t("queue")} (${queue.length})`), queueRun, el("ol", { class: "queue" }, queue.map((x, i) => el("li", {},
    el("div", { class: "row" },
      el("a", { href: `#task=${encodeURIComponent(x.id)}`, title: x.title }, x.id),
      el("span", { class: "queue-tools" },
        activity.working[x.id] ? workPill(x) : start(x),
        el("button", { type: "button", class: i > 0 ? "link" : "link gone", title: t("up"), onclick: () => move(i, -1) }, "↑"),
        el("button", { type: "button", class: i < queue.length - 1 ? "link" : "link gone", title: t("down"), onclick: () => move(i, 1) }, "↓")))))));
}

function renderProjectInfo() {
  const c = project.config;
  fill(right,
    el("h3", {}, t("status")),
    el("dl", {},
      el("dt", {}, t("dataDir")), el("dd", { class: "path" }, project.dataDir),
      el("dt", {}, t("ticketCode")), el("dd", {}, c.ticketCode === "auto" ? t("ticketAuto") : t("ticketManual")),
      el("dt", {}, t("repos")),
      el("dd", {}, el("ul", {}, c.repos.map((r) => el("li", {}, r.name, el("span", { class: "muted" }, ` @${r.baseBranch}`)))))));
}

/** FR-51: repos of the project with no folder on this machine yet: pick an existing folder or clone into one. */
function missingRepos() {
  const missing = project.config.repos.filter((r) => !r.path);
  if (missing.length === 0) {
    return null;
  }
  const error = el("div");
  const act = (r, kind) => async () => {
    try {
      const path = (await api("/api/folders/pick", { method: "POST" })).path;
      if (!path) {
        return;
      }
      project = await api(`${api$}/repos/${encodeURIComponent(r.name)}/${kind}`, { method: "POST", body: { path } });
      renderOverview();
      renderProjectInfo();
    } catch (err) {
      showError(error, err);
    }
  };
  return el("section", { class: "card missing-repos" },
    el("h3", {}, t("repoMissingTitle", { n: missing.length })),
    el("p", { class: "muted small" }, t("repoMissingHint")),
    el("ul", {}, missing.map((r) => el("li", {}, el("strong", {}, r.name), " ", el("span", { class: "muted path" }, r.remote ?? t("noRemote")), " ",
      el("button", { type: "button", class: "secondary small", onclick: act(r, "locate") }, t("repoPick")), " ",
      r.remote ? el("button", { type: "button", class: "secondary small", onclick: act(r, "clone") }, t("repoClone")) : null))),
    error);
}

/** Repos found next to the project's repos, not in DevMap yet; null until the first scan ends. */
let newRepos = null;
let newReposNote = null;

/** On page load (silent when nothing is new) and from the "Quét dự án" button, which always says what it found. */
async function scanNewRepos(button) {
  if (button) {
    button.disabled = true;
  }
  try {
    newRepos = await api(`${api$}/repos/new`);
    newReposNote = button && newRepos.length === 0 ? el("p", { class: "ok" }, t("newReposNone")) : null;
  } catch (err) {
    newReposNote = el("div");
    showError(newReposNote, err);
  }
  if (route().view === "overview") {
    renderOverview();
  }
}

/** BR-13: code closed tickets left uncommitted, on every page of the project; DevMap never deletes it. */
async function refreshLeftCode() {
  const left = await api(`${api$}/left-code`).catch(() => []);
  fill(document.getElementById("left-code-banner"), left.length ? el("details", { class: "left-code" },
    el("summary", {}, t("leftCode.title", { n: left.length })),
    el("ul", {}, left.map((l) => el("li", {}, el("strong", {}, l.repo), ` @${l.branch}: `, t("leftCode.files", { n: l.files }), " ",
      l.tickets.map((id) => [el("a", { href: `#task=${encodeURIComponent(id)}` }, id), " "])))),
    el("p", { class: "small muted" }, t("leftCode.hint"))) : null);
}

function newReposCard() {
  if (!newRepos?.length) {
    return newReposNote;
  }
  const error = el("div");
  const add = (r) => async (event) => {
    const button = event.currentTarget;
    button.disabled = true;
    try {
      const { config } = await api(api$); // fresh: another tab may have saved the settings meanwhile
      project = await api(`${api$}/config`, { method: "PUT", body: { ...config, repos: [...config.repos, r] } });
      newRepos = newRepos.filter((x) => x !== r);
      if (route().view === "overview") {
        renderOverview();
        renderProjectInfo();
      }
    } catch (err) {
      button.disabled = false;
      showError(error, err);
    }
  };
  return el("section", { class: "card missing-repos" },
    el("h3", {}, t("newReposTitle", { n: newRepos.length })),
    el("p", { class: "muted small" }, t("newReposHint")),
    newRepos.map((r) => el("div", { class: "row" },
      el("span", { class: "grow" }, el("strong", {}, r.name), " ", el("small", { class: "muted path" }, r.path)),
      el("input", { class: "short", value: r.baseBranch, title: t("baseBranch"), "aria-label": `${t("baseBranch")} ${r.name}`,
        oninput: (e) => {
          r.baseBranch = e.target.value.trim();
        } }),
      el("button", { type: "button", class: "secondary small", onclick: add(r) }, t("newReposAdd")))),
    error);
}

function renderOverview() {
  const repos = project.config.repos;
  fill(mid, missingRepos(), newReposCard(),
    el("div", { class: "row" }, el("h2", { class: "grow" }, t("services")),
      el("button", { type: "button", class: "secondary small", title: t("scanProjectHint"),
        onclick: (e) => scanNewRepos(e.currentTarget) }, t("scanProject"))),
    repos.length === 0 ? el("p", { class: "muted" }, t("noServices")) : repos.map((r) => el("section", { class: "card" },
      el("h3", {}, r.name, el("span", { class: "muted" }, ` @${r.baseBranch}`)),
      el("small", { class: "muted path" }, r.path ?? t("repoNoPath")),
      r.services.length === 0
        ? el("p", { class: "muted" }, t("noServices"))
        : el("table", {},
          el("thead", {}, el("tr", {}, el("th", {}, t("services")), el("th", {}, t("servicePath")), el("th", {}, t("kind")))),
          el("tbody", {}, r.services.map((s) => el("tr", {},
            el("td", {}, s.name), el("td", { class: "path" }, s.path || "."), el("td", {}, s.kind))))))));
}

async function render() {
  await refreshTasks();
  const r = route();
  document.querySelectorAll("nav .tab").forEach((b) => b.classList.toggle("active", b.dataset.view === r.view));
  renderList();
  renderLive();
  refreshGraph = null;
  if (r.view === "task") {
    await renderTask(mid, right, name, r.id, state);
    return;
  }
  if (r.view === "graph") {
    refreshGraph = renderGraph(mid, right, name, tasks);
    return;
  }
  if (r.view === "rules") {
    await renderRules(mid, right, name);
    return;
  }
  if (r.view === "log") {
    await renderLog(mid, right, name, tasks);
    return;
  }
  renderProjectInfo();
  if (r.view === "conflicts" && syncStatus()?.conflicts.some((c) => !c.ticket)) {
    renderConflicts(mid, name, null, async () => {
      project = await api(api$); // config.yml may just have changed
      setHeader();
      await render();
    });
  } else if (r.view === "config") {
    renderConfig(mid, project, (saved) => {
      project = saved;
      setHeader();
      renderProjectInfo();
      scanNewRepos(); // the repo list changed: refresh what Overview offers
    });
  } else if (r.view === "new") {
    renderNewTask(mid, project, (id, masked) => {
      state.masked = masked;
      location.hash = `task=${encodeURIComponent(id)}`;
    });
  } else {
    renderOverview();
  }
}

async function refreshTasks() {
  tasks = await api(`${api$}/tasks`);
  await renderQueue();
}

const EDITING = "textarea.editor, .reopen textarea, .confirm-card, .card input:not(:placeholder-shown), .chat-input:not(:placeholder-shown)";

/** Another tab, the CLI or (later) an agent changed a ticket: refresh, but never under an open editor. */
const events = new EventSource(`/api/events?project=${encodeURIComponent(name)}`);

function listen() {
  // 10.10: lost devmap serve: banner on top, decision buttons off until the stream is back (EventSource retries by itself)
  const offline = document.getElementById("offline");
  events.addEventListener("error", () => {
    offline.hidden = false;
    document.body.classList.add("offline");
  });
  events.addEventListener("open", async () => {
    if (!offline.hidden) {
      offline.hidden = true;
      document.body.classList.remove("offline");
      await render(); // what changed while the stream was down
    }
  });
  events.addEventListener("sync", (e) => onSyncEvent(JSON.parse(e.data)));
  onSync(async (s, pulled) => {
    renderList();
    if (pulled && !document.querySelector(EDITING)) {
      project = await api(api$);
      await render(); // another machine pushed: show its tickets and documents
    }
  });
  events.addEventListener("task", async (e) => {
    const before = snapshot();
    await refreshTasks();
    await refreshActivity(before);
    const r = route();
    const change = JSON.parse(e.data);
    if (r.view === "task" && r.id === change.taskId && !document.querySelector(EDITING)) {
      await renderTask(mid, right, name, r.id, state);
    }
    renderList();
    await refreshLeftCode();
  });
  events.addEventListener("graph", () => refreshGraph?.());
  events.addEventListener("agent", async (e) => {
    const change = JSON.parse(e.data);
    onAgentEvent(change);
    if (change.state !== "running" || !activity.running.includes(change.taskId)) {
      await refreshActivity(snapshot());
    }
    // the agent ended without a status change (e.g. gate failed): the room menu must drop "running" (waive gate, implement…)
    const r = route();
    if (change.state !== "running" && r.view === "task" && r.id === change.taskId && !document.querySelector(EDITING)) {
      await renderTask(mid, right, name, r.id, state);
    }
  });
}

window.addEventListener("hashchange", render);

try {
  await mountSync(name);
  mountQuota(document.getElementById("quota"));
  await mountAway(document.getElementById("away"), document.getElementById("away-banner"), events);
  project = await api(api$);
  if (project.error) {
    throw new Error(project.error);
  }
  await refreshTasks();
  renderList(); // titles at once; what the agents are doing comes next, the content of a ticket on click
  await refreshActivity(null);
  setHeader();
  trayNotifies = await trayActive();
  mountNotifyButton();
  await render();
  listen();
  scanNewRepos();
  refreshLeftCode();
  reportFocus(name, () => (route().view === "task" ? route().id : null));
} catch (err) {
  document.title = `${name} · DevMap`;
  showError(mid, err.message.startsWith("Không có dự án") ? new Error(t("notFound")) : err);
}
