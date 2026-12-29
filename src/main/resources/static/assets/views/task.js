// A ticket: create form, room tabs (the Documents tab opens the reader page), right column with status and PMO decisions.
import { t } from "../i18n.js";
import { STATUSES, WAITS_FOR_PMO, api, diffView, el, fill, markdown, showError } from "../lib.js";
import { acProgress, actionButtons, gateBadge, gateQuestion, headline, steps, tone } from "../flow.js";
import { placeChat, renderChat } from "./chat.js";
import { renderConflicts, syncStatus } from "../sync.js";
import { jiraCard, jiraChip, menuItem as jiraMenuItem, statusHint } from "./jira.js";
import { remindedLater } from "../away.js";

const selectedTab = new Map();
let draft = ""; // request text the next "new ticket" form starts with

const base = (project, id) => `/api/projects/${encodeURIComponent(project)}/tasks/${encodeURIComponent(id)}`;

/** Re-runs the page router; SSE also refreshes, this covers a dropped event stream. */
const rerender = () => window.dispatchEvent(new HashChangeEvent("hashchange"));

export function renderNewTask(mid, project, onCreated) {
  const auto = project.config.ticketCode === "auto";
  const status = el("div");
  const form = el("form", { class: "form" },
    el("label", {}, el("span", {}, t("type")),
      el("select", { name: "type" }, ["FEAT", "MAINT", "BUG"].map((v) => el("option", { value: v }, v)))),
    el("label", {}, el("span", {}, t("code")),
      el("input", { name: "code", disabled: auto, placeholder: auto ? t("codeAuto") : t("codeHint") })),
    el("label", {}, el("span", {}, t("title")), el("input", { name: "title" })),
    el("label", {}, el("span", {}, t("request")), el("textarea", { name: "request", rows: 8, required: true })),
    el("label", { class: "check small" }, el("input", { type: "checkbox", name: "analyze", checked: true }), " ", t("autoAnalyze")),
    // CR-05: decided once here, so the ticket does not stop later to ask
    el("fieldset", {}, el("legend", {}, t("optTitle")),
      el("label", {}, el("span", {}, t("optBranch")), el("select", { name: "branch" },
        el("option", { value: "ticket" }, t("optBranchTicket")), el("option", { value: "direct" }, t("optBranchDirect")))),
      el("label", {}, el("span", {}, t("optRisk")), el("select", { name: "risk" },
        ["", "LIGHT", "STANDARD", "DEEP"].map((v) => el("option", { value: v }, v ? t(`risk.${v}`) : t("optRiskAuto"))))),
      ["autoRun", "pmoTest", "apiTest"].map((n) => el("label", { class: "check small" },
        el("input", { type: "checkbox", name: n, checked: n === "autoRun" }), " ", t(`opt.${n}`)))),
    jiraFields(project),
    status,
    el("button", { type: "submit", class: "primary" }, t("createTicket")));
  form.addEventListener("submit", async (event) => {
    event.preventDefault();
    const data = new FormData(form);
    try {
      const created = await api(`/api/projects/${encodeURIComponent(project.name)}/tasks`, {
        method: "POST",
        body: { type: data.get("type"), code: data.get("code") ?? "", title: data.get("title"), request: data.get("request"),
          analyze: data.get("analyze") === "on", branch: data.get("branch"), risk: data.get("risk"),
          autoRun: data.get("autoRun") === "on", pmoTest: data.get("pmoTest") === "on", apiTest: data.get("apiTest") === "on",
          jiraProject: data.get("jiraProject") ?? "", jiraParent: data.get("jiraParent") ?? "",
          jiraTask: project.config.jira?.enabled ? data.get("jiraTask") === "on" : null }
      });
      onCreated(created.task.id, created.maskedCount);
    } catch (err) {
      showError(status, err);
    }
  });
  form.elements.request.value = draft;
  draft = "";
  mid.replaceChildren(el("h2", {}, t("createTicket")), form);
}

/** Jira project and parent issue of the new ticket; only while the project's Jira integration is on. */
function jiraFields(project) {
  const cfg = project.config.jira;
  if (!cfg?.enabled) {
    return null;
  }
  const select = el("select", { name: "jiraProject" }, el("option", { value: cfg.projectKey }, cfg.projectKey));
  // the list needs this machine's token; without it only the configured project is offered
  api(`/api/projects/${encodeURIComponent(project.name)}/jira/projects`, { method: "POST", body: cfg })
    .then((list) => fill(select, list.map((p) => el("option", { value: p.id, selected: p.id === cfg.projectKey }, `${p.id} · ${p.label}`))))
    .catch(() => {});
  const parent = el("input", { name: "jiraParent", placeholder: "LB-123", pattern: "[A-Za-z][A-Za-z0-9_]+-[0-9]+",
    oninput: () => { select.disabled = Boolean(parent.value.trim()); } });
  const create = el("input", { type: "checkbox", name: "jiraTask", checked: true, onchange: () => {
    parent.disabled = !create.checked;
    select.disabled = !create.checked || Boolean(parent.value.trim());
  } });
  return el("fieldset", {}, el("legend", {}, t("newJiraTitle")),
    el("label", { class: "check small" }, create, " ", t("newJiraCreate")),
    el("label", {}, el("span", {}, t("newJiraProject")), select),
    el("label", {}, el("span", {}, t("newJiraParent")), parent),
    el("small", { class: "muted" }, t("newJiraParentHint")));
}

/** Link into the reader page (new browser tab), scrolled to one document. */
const readerUrl = (project, id, name) =>
  `/${encodeURIComponent(project)}/docs/${encodeURIComponent(id)}#doc-${name.replace(/[^\w-]/g, "-")}`;

const short = (sha) => (sha ? sha.slice(0, 8) : "–");

/** "Code" tab: per repo branch, commits, files, gate result and diff (FR-26, FR-27); the one commit is made at "Xác nhận push". */
function renderCode(box, project, detail, dev) {
  const id = detail.task.id;
  fill(box, dev.repos.map((r) => {
    const out = el("div");
    return el("section", { class: "card" },
      el("div", { class: "row" },
        el("strong", { class: "grow" }, r.repo),
        el("span", { class: `badge ${gateBadge(r.gate)[1]}` }, t(gateBadge(r.gate)[0]))),
      el("small", { class: "muted path" }, `${r.branch} ← ${r.baseBranch} @${short(r.baseCommit)} · ${r.worktree}`),
      el("p", { class: "small" }, r.pushedHead ? t("pushedAt", { sha: short(r.pushedHead) }) : t("notPushed")),
      r.commits.length ? el("ul", { class: "small" }, r.commits.map((c) => el("li", {}, c))) : el("p", { class: "muted small" }, t("noCommits")),
      r.files.length ? el("details", {}, el("summary", {}, t("changedFiles", { n: r.files.length })),
        el("ul", { class: "small path" }, r.files.map((f) => el("li", {}, f)))) : null,
      r.uncommitted.length ? el("p", { class: "warn small" }, t("uncommitted", { files: r.uncommitted.join(", ") })) : null,
      el("div", { class: "row" },
        el("button", { type: "button", class: "link", onclick: async () => {
          if (out.childElementCount) {
            out.replaceChildren();
            return;
          }
          const d = await api(`${base(project, id)}/dev/diff?repo=${encodeURIComponent(r.repo)}`);
          out.replaceChildren(diffView(d.diff.trim() || "(=)"));
        } }, t("diff"))),
      out);
  }));
}

/** FR-55: what moves to the other machine; confirming is the PMO's push confirmation. */
async function handoffReview(box, project, task, error) {
  let plan;
  try {
    plan = await api(`${base(project, task.id)}/dev/handoff`);
  } catch (err) {
    showError(error, err);
    return;
  }
  fill(box, el("section", { class: "card confirm-card" },
    el("h3", {}, t("handoffTitle")),
    el("p", { class: "muted small" }, t("handoffHint")),
    el("ul", {}, plan.map((r) => el("li", {}, el("strong", {}, r.repo), ` → origin/${r.branch}`,
      r.uncommitted.length ? [" · ", t("handoffWip", { n: r.uncommitted.length }), el("div", { class: "muted small path" }, r.uncommitted.join(", "))]
        : ` · ${r.head.slice(0, 8)}`))),
    el("div", { class: "row" },
      el("button", { type: "button", class: "primary", onclick: async () => {
        try {
          await api(`${base(project, task.id)}/dev/handoff`, { method: "POST" });
          rerender();
        } catch (err) {
          showError(error, err);
        }
      } }, t("handoffConfirm")),
      el("button", { type: "button", class: "link", onclick: () => box.replaceChildren() }, t("cancel")))));
  box.scrollIntoView({ behavior: "smooth" });
}

/** FR-55: the ticket was handed over; on the other machine offer to continue on the pushed commits. */
function renderHandoff(project, task) {
  const h = task.handoff;
  if (!h) {
    return null;
  }
  const here = syncStatus()?.machine;
  const repos = h.repos.map((r) => `${r.repo}: ${r.branch} @${r.commit.slice(0, 8)}`).join(" · ");
  if (h.machine === here) {
    return el("p", { class: "warn" }, t("handoffSent", { at: h.at }), " ", el("span", { class: "path" }, repos));
  }
  const error = el("div");
  return el("section", { class: "card confirm-card" },
    el("p", {}, t("handoffFrom", { machine: h.machine, at: h.at })), el("p", { class: "muted small path" }, repos),
    el("button", { type: "button", class: "primary", onclick: async () => {
      try {
        await api(`${base(project, task.id)}/dev/resume`, { method: "POST" });
        rerender();
      } catch (err) {
        showError(error, err);
      }
    } }, t("handoffResume")),
    error);
}

/**
 * BR-10: each open question of the agent with its own answer box. What is answered counts at once; the agent goes on when no question is
 * left, or on "Tiếp tục với phần đã trả lời". waive: question → "Bỏ qua gate" button, null when the gate cannot be skipped now (D-106).
 */
function renderQuestions(box, project, detail, questions, onSent, waive) {
  const status = el("div");
  const answers = questions.map((q) => el("textarea", { rows: 2, placeholder: t("yourAnswer"), "aria-label": `${q.id}: ${t("yourAnswer")}` }));
  const answered = detail.answered ?? 0;
  const send = async (proceed) => {
    const filled = Object.fromEntries(questions.map((q, i) => [q.id, answers[i].value.trim()]).filter(([, a]) => a));
    if (!Object.keys(filled).length && !proceed) {
      showError(status, new Error(t("noAnswers")));
      return;
    }
    try {
      const res = await api(`${base(project, detail.task.id)}/questions/answer`, { method: "POST", body: { answers: filled, proceed } });
      answers.forEach((a) => {
        a.value = "";
      });
      if (res.left === 0) {
        onSent();
      }
      rerender();
    } catch (err) {
      failed(detail.task.id, err, status);
    }
  };
  fill(box, el("p", { class: "muted small" }, t("questionsHint")),
    answered ? el("p", { class: "small" }, t("questionsLeft", { done: answered, n: questions.length })) : null,
    el("ol", { class: "questions" }, questions.map((q, i) => el("li", { class: "card question" },
      el("small", { class: "muted" }, `${q.id} · ${q.role === "DEV" ? "Dev" : q.role} · ${q.asked ?? ""}`), markdown(q.text),
      waive && gateQuestion(q.text) ? el("div", { class: "row" }, waive(q.text)) : null, answers[i]))),
    el("div", { class: "row decide" }, el("button", { type: "button", class: "primary", onclick: () => send(false) }, t("sendAnswers")),
      questions.length > 1 || answered ? el("button", { type: "button", class: "secondary", onclick: () => send(true) }, t("proceedAnswered")) : null),
    status);
}

/** Ticket branch, or the PMO option to code and push straight on the base branch; fixed once a worktree exists. */
function renderBranch(project, task, dev, error) {
  const name = el("div", { class: "path" }, dev.direct ? t("directBranch") : task.branch);
  if (dev.repos.length || task.status === "done" || task.status === "cancelled") {
    return name;
  }
  const box = el("input", { type: "checkbox", checked: dev.direct });
  box.addEventListener("change", async () => {
    if (box.checked && !confirm(t("directConfirm"))) {
      box.checked = false;
      return;
    }
    try {
      await api(`${base(project, task.id)}/dev/direct`, { method: "PUT", body: { direct: box.checked } });
      rerender();
    } catch (err) {
      showError(error, err);
    }
  });
  return [name, el("label", { class: "check small" }, box, " ", t("directOption"))];
}

function renderRepoPicker(project, detail, repoNames, error) {
  const task = detail.task;
  if (task.status === "done" || task.status === "cancelled") {
    return null;
  }
  const box = (n) => el("label", { class: "check" },
    el("input", { type: "checkbox", value: n, checked: task.repos.includes(n) }), " ", n);
  // SA picks the impacted services (set_repos); the rest of the project stays one click away for the PMO
  const impacted = repoNames.filter((n) => task.repos.includes(n)).map(box);
  const others = repoNames.filter((n) => !task.repos.includes(n)).map(box);
  const boxes = [...impacted, ...others];
  return el("div", { class: "repo-picker" },
    impacted.length ? impacted : el("p", { class: "muted small" }, t("reposNone")),
    others.length ? el("details", {}, el("summary", { class: "small muted" }, t("reposOther", { n: others.length })), others) : null,
    el("button", { type: "button", class: "link", onclick: async () => {
      try {
        const repos = boxes.map((b) => b.querySelector("input")).filter((i) => i.checked).map((i) => i.value);
        await api(`${base(project, task.id)}/repos`, { method: "PUT", body: repos });
        rerender();
      } catch (err) {
        showError(error, err);
      }
    } }, t("saveRepos")));
}

/** Right column: quality gate result per repo; the commits and diffs behind it are one click away in the Code tab. */
function gateSummary(dev, openCode) {
  return dev.repos.length ? el("div", { class: "gate-summary" },
    dev.repos.map((r) => el("div", { class: "row small" },
      el("span", { class: "grow path" }, r.repo),
      el("span", { class: `badge ${gateBadge(r.gate)[1]}` }, t(gateBadge(r.gate)[0])))),
    el("button", { type: "button", class: "link small", onclick: openCode }, t("viewCode"))) : null;
}

/** FR-88 flags of a ticket as small pills; needs_pmo first and loudest. Shared with the task list. */
export function flagList(task) {
  const f = task.flags ?? {};
  return [
    f.needsPmo ? el("span", { class: "flag needs_pmo", title: f.needsPmo }, `⚑ ${t("flag.needs_pmo")}`) : null,
    f.openProposals ? el("span", { class: "flag" }, `✉ ${t("flag.open_proposals", { n: f.openProposals })}`) : null,
    f.syncPaused ? el("span", { class: "flag" }, `⏸ ${t("flag.sync_paused")}`) : null,
    f.midChange ? el("span", { class: "flag" }, `↻ ${t("flag.mid_change")}`) : null,
    f.fileOverlap?.length ? el("span", { class: "flag" }, `⧉ ${t("flag.file_overlap", { ids: f.fileOverlap.join(", ") })}`) : null,
    task.reopened ? el("span", { class: "flag" }, `↺ ${t("flag.reopened", { n: task.reopened })}`) : null,
    // FR-108 blocking flags: reason in the tooltip
    ...["agentError", "envUnavailable", "baseConflict"].filter((k) => f[k]).map((k) =>
      el("span", { class: "flag needs_pmo", title: f[k].reason }, `⚑ ${t(`flag.${k}`)}`)),
    f.dependsOn?.length ? el("span", { class: "flag" }, `⇢ ${t("flag.dependsOn", { ids: f.dependsOn.join(", ") })}`) : null
  ].filter(Boolean);
}

/** FR-108 "hành động gỡ": one button per blocking flag; env_unavailable can also skip the step (AC-58). */
function blockActions(project, task, error) {
  const f = task.flags ?? {};
  const post = async (path, body) => {
    try {
      await api(`${base(project, task.id)}${path}`, { method: "POST", body });
      rerender();
    } catch (err) {
      showError(error, err);
    }
  };
  const keys = { needsPmo: "needs_pmo", agentError: "agent_error", envUnavailable: "env_unavailable", baseConflict: "base_conflict" };
  const buttons = Object.entries(keys).filter(([k]) => f[k]).map(([k, flag]) =>
    el("button", { type: "button", class: "secondary", title: f[k].reason ?? f[k], onclick: () => post("/flags/clear", { flag }) },
      t(`unblock.${flag}`)));
  if (f.envUnavailable) {
    buttons.push(el("button", { type: "button", class: "link", onclick: () => {
      const step = window.prompt(t("unblock.skipPrompt"), (f.envUnavailable.reason.match(/\[([^\]]+)\]/) ?? [])[1] ?? "");
      if (step?.trim()) {
        post("/skip-step", { step: step.trim() });
      }
    } }, t("unblock.skip")));
  }
  if (f.dependsOn?.length) {
    buttons.push(el("button", { type: "button", class: "link", onclick: () => post("/flags/clear", { flag: "depends_on" }) },
      t("unblock.depends_on")));
  }
  return buttons.length ? el("div", { class: "actions" }, buttons) : null;
}

/** Opens a document in the reader page, or a tab of the room (links of the cards: "Xem giải pháp", "Xem verify.md", "Trả lời"…). */
const openDoc = (project, id, name) => () => window.open(readerUrl(project, id, name), "_blank", "noopener");
const openTab = (id, name) => () => {
  selectedTab.set(id, name);
  rerender();
};
const link = (label, onclick) => el("button", { type: "button", class: "link small", onclick }, label);

/** A refused action: the reason shows where the PMO clicked; when the ticket had moved on, the page is drawn again with it on top. */
function failed(id, err, error) {
  if (err.view) {
    flash = { id, text: err.message };
    if (!document.querySelector(".confirm-card, .feedback-box")) {
      rerender();
      return;
    }
    store?.drawn(id, err.view.revision); // what the PMO is typing stays; the next click is decided on the state named here
  }
  showError(error, err);
}

async function post(project, id, path, body, error) {
  try {
    await api(`${base(project, id)}${path}`, { method: "POST", body });
    rerender();
    return true;
  } catch (err) {
    failed(id, err, error);
    return false;
  }
}

async function readDoc(project, id, name) {
  try {
    return (await api(`${base(project, id)}/doc?name=${encodeURIComponent(name)}`)).content;
  } catch {
    return ""; // not written yet
  }
}

/** Raw lines under a "## <title>" heading of a Markdown document, up to the next heading. */
function rawSection(md, title) {
  const lines = md.split("\n");
  const start = lines.findIndex((l) => /^#{1,6}\s/.test(l) && l.toLowerCase().includes(title.toLowerCase()));
  if (start < 0) {
    return null;
  }
  const end = lines.findIndex((l, i) => i > start && /^#{1,6}\s/.test(l));
  return lines.slice(start + 1, end < 0 ? undefined : end);
}

/** Non-empty trimmed lines of a section. */
const section = (md, title) => rawSection(md, title)?.map((l) => l.trim()).filter(Boolean) ?? null;

/** Modal "Xem chi tiết" of the approval card: the main points SA proposes, with the decision buttons. */
function proposalDialog(project, task, analysis, decide) {
  const id = task.id;
  const main = rawSection(analysis, "tóm tắt") ?? rawSection(analysis, "summary");
  const close = () => dialog.close();
  const dialog = el("dialog", { class: "proposal-dialog", "aria-label": t("card.proposal") },
    el("div", { class: "row" }, el("h3", { class: "grow" }, `${t("card.proposal")} · ${id}`),
      el("button", { type: "button", class: "link", "aria-label": t("away.close"), onclick: close }, "✕")),
    el("p", {}, t("card.riskRepos", { risk: t(`risk.${task.riskLevel}`), n: task.repos.length, repos: task.repos.join(", ") || "–" })),
    el("div", { class: "proposal-body" }, markdown(main ? main.join("\n") : analysis || "–")),
    el("div", { class: "row" }, link(`▸ ${t("card.viewPlan")}`, openDoc(project, id, "plan.md")), link(`▸ ${t("card.viewAc")}`, openDoc(project, id, "analysis.md"))),
    el("div", { class: "row decide" },
      el("button", { type: "button", class: "primary", onclick: () => { close(); decide.approve(); } }, t("act.ready")),
      el("button", { type: "button", class: "secondary", onclick: () => { close(); decide.reject(); } }, t("act.analysis.wait_approval"))));
  dialog.addEventListener("close", () => dialog.remove());
  document.body.append(dialog);
  dialog.showModal();
}

/** FR-124: "Không chốt / Không đồng ý" opens a required feedback box inside the card. */
function feedbackBox(slot, project, id, error) {
  const area = el("textarea", { rows: 3, placeholder: t("feedbackPrompt"), "aria-label": t("feedbackPrompt") });
  const send = el("button", { type: "button", class: "primary", onclick: async () => {
    if (area.value.trim().length < 5) {
      showError(error, new Error(t("feedbackShort")));
      area.focus();
      return;
    }
    send.disabled = true;
    selectedTab.set(id, "chat");
    if (!await post(project, id, "/reject", { feedback: area.value.trim() }, error)) {
      send.disabled = false;
    }
  } }, t("feedbackSend"));
  fill(slot, el("div", { class: "feedback-box" }, area, el("div", { class: "row" }, send,
    link(t("cancel"), () => slot.replaceChildren()))));
  area.focus();
}

const VERBOSE = ["extra_function", "duplicate", "abstraction", "complex", "other"];

/** FR-248 "Code rườm rà": reasons, an optional place, a note; the ticket goes back to Implement and the simplify step runs. */
function verboseBox(slot, project, id, error) {
  const boxes = VERBOSE.map((r) => el("input", { type: "checkbox", value: r }));
  const place = el("input", { placeholder: t("verbose.location"), "aria-label": t("verbose.location") });
  const note = el("input", { placeholder: t("verbose.note"), "aria-label": t("verbose.note") });
  const send = el("button", { type: "button", class: "primary", onclick: async () => {
    const reasons = boxes.filter((b) => b.checked).map((b) => b.value);
    if (!reasons.length) {
      showError(error, new Error(t("verbose.pick")));
      return;
    }
    send.disabled = true;
    selectedTab.set(id, "chat");
    if (!await post(project, id, "/verbose", { reasons, location: place.value.trim(), note: note.value.trim() }, error)) {
      send.disabled = false;
    }
  } }, t("feedbackSend"));
  fill(slot, el("fieldset", { class: "feedback-box" }, el("legend", {}, t("verbose.title")),
    boxes.map((b) => el("label", { class: "check" }, b, el("span", {}, t(`verbose.${b.value}`)))), place, note,
    el("div", { class: "row" }, send, link(t("cancel"), () => slot.replaceChildren()))));
  boxes[0].focus();
}

/** One click → the server; the PMO sees the outcome in the room. "Chốt" asks nothing (10.1 (7): only push and cancel confirm). */
async function approve(project, detail, dev, error) {
  const task = detail.task;
  const gate = detail.actions.find((a) => a.pmoGate);
  if (task.status === "wait_confirm") {
    await confirmPush(project, task, dev);
    return;
  }
  selectedTab.set(task.id, "chat");
  await api(`${base(project, task.id)}/transition`, { method: "POST", body: { to: gate.to } })
    .then(rerender, (err) => failed(task.id, err, error));
}

let store = null; // the page's summaries (store.js)
let flash = null; // one-time notice of the next render of this ticket (base branch moved, FR-125)

/** FR-125: the one confirmation of the normal flow, listing what goes where; FR-126 a retry pushes only the repos not pushed. */
async function confirmPush(project, task, dev) {
  const todo = dev.repos.filter((r) => (r.commits.length || r.uncommitted.length) && task.pushState?.[r.repo] !== "PUSHED");
  const list = todo.map((r) => `• ${r.repo} → origin/${r.branch}`).join("\n");
  if (!confirm(t("pushConfirm", { id: task.id, list: list || t("nothingToPush") }))) {
    return;
  }
  try {
    await api(`${base(project, task.id)}/dev/push`, { method: "POST" });
    const after = await api(base(project, task.id));
    if (after.task.status === "verify") {
      flash = { id: task.id, text: t("baseMovedReverify") };
    }
  } catch (err) {
    flash = { id: task.id, text: err.message }; // which repo failed: must survive the redraw
  }
  rerender();
}

const pushLabel = { PUSHED: "✓", FAILED: "✗", REJECTED: "⟲" };

/** 10.6 decision cards, pinned on top of the room until the PMO decides (FR-123). */
async function decisionCard(project, detail, dev, docs, error) {
  const task = detail.task;
  const id = task.id;
  const slot = el("div");
  const buttons = (yes, no) => el("div", { class: "row decide" },
    el("button", { type: "button", class: "primary", "aria-keyshortcuts": "A", onclick: () => approve(project, detail, dev, error) }, yes),
    el("button", { type: "button", class: "secondary", "aria-keyshortcuts": "R", onclick: () => feedbackBox(slot, project, id, error) }, no));
  pinned = {
    approve: () => approve(project, detail, dev, error),
    reject: () => feedbackBox(slot, project, id, error)
  };
  if (task.status === "wait_approval") {
    const v = detail.reapproval;
    const compare = el("div");
    // compact: title + Chốt / Không chốt / Xem chi tiết; the proposal itself opens in a modal, so the chat keeps its height
    return el("section", { class: "card decision wait compact", "aria-label": t("card.approveTitle") },
      el("div", { class: "row wrap" },
        el("strong", { class: "grow" }, t("card.approveTitle"), " · ", t("card.round", { n: (task.approvalRound ?? 0) + 1 }), v ? ` (v${v})` : ""),
        el("button", { type: "button", class: "primary", "aria-keyshortcuts": "A", onclick: pinned.approve }, t("act.ready")),
        el("button", { type: "button", class: "secondary", "aria-keyshortcuts": "R", onclick: pinned.reject }, t("act.analysis.wait_approval")),
        el("button", { type: "button", class: "secondary", onclick: () => proposalDialog(project, task, docs.analysis, pinned) }, t("card.details")),
        v > 1 ? link(t("card.compare", { n: v - 1 }), async () => {
          if (compare.childElementCount) {
            compare.replaceChildren();
            return;
          }
          const d = await api(`${base(project, id)}/doc/diff?name=plan.md&from=${v - 1}&to=${v}`);
          compare.replaceChildren(diffView(d.diff || "(=)"));
        }) : null),
      compare, slot);
  }
  const ac = acProgress(docs.analysis, docs.verify);
  const outside = section(docs.verify, "thay đổi ngoài ac")?.[0] ?? "–";
  const skipped = task.flags?.skippedSteps ?? [];
  const pushed = Object.entries(task.pushState ?? {});
  const evidence = detail.docs.filter((n) => n.startsWith("evidence/")).sort().at(-1);
  return el("section", { class: "card decision wait", "aria-label": t("card.confirmTitle") },
    el("h3", {}, t("card.confirmTitle")),
    el("p", {}, t("card.acPassed", { passed: ac.passed, total: ac.total }), " · ", t("card.outside", { text: outside })),
    el("p", { class: "small" }, dev.repos.filter((r) => r.files.length).map((r) => t("card.files", { repo: r.repo, n: r.files.length })).join(" · ") || "–"),
    el("p", { class: "small" }, t("card.skipped", { list: skipped.length ? skipped.join("; ") : t("card.none") })),
    pushed.length ? el("ul", { class: "small push-state" }, pushed.map(([repo, st]) =>
      el("li", { class: st.toLowerCase() }, `${pushLabel[st] ?? ""} ${repo}: ${t(`push.${st}`)}`))) : null,
    el("div", { class: "row" }, link(`▸ ${t("card.viewDiff")}`, openTab(id, "code")),
      evidence ? link(`▸ ${t("card.viewEvidence")}`, openDoc(project, id, evidence)) : null,
      link(`▸ ${t("card.viewVerify")}`, openDoc(project, id, "verify.md"))),
    buttons(pushed.some(([, st]) => st === "FAILED") ? t("push.retry") : t("act.done"), t("act.implement.wait_confirm")),
    el("div", { class: "row" }, el("button", { type: "button", class: "secondary small", title: t("verbose.hint"),
      onclick: () => verboseBox(slot, project, id, error) }, t("verbose.title"))), slot);
}

/** FR-32: uncommitted forbidden/schema/dependency files wait for the PMO; the card shows on its own, the push commits them after approval. */
async function scopeCard(project, id, dev, error) {
  const dirty = dev.repos.filter((r) => r.uncommitted.length);
  const scopes = await Promise.all(dirty.map((r) => api(`${base(project, id)}/dev/scope?repo=${encodeURIComponent(r.repo)}`).catch(() => null)));
  const needs = scopes.filter((s) => s?.needApproval.length);
  if (!needs.length) {
    return null;
  }
  const kind = (s, f) => s.scope.forbidden.includes(f) ? t("forbidden") : s.scope.schema.includes(f) ? t("dbSchema") : t("dependency");
  const approveBtn = el("button", { type: "button", class: "primary", onclick: async () => {
    approveBtn.disabled = true;
    try {
      for (const [i, s] of needs.entries()) { // the last approval starts the agent: every repo is approved by then
        await api(`${base(project, id)}/dev/approve`, { method: "POST", body: { repo: s.repo, files: s.needApproval, agent: i === needs.length - 1 } });
      }
      rerender();
    } catch (err) {
      approveBtn.disabled = false;
      showError(error, err);
    }
  } }, t("approve"));
  return el("section", { class: "card decision wait", "aria-label": t("needApproval") },
    el("h3", {}, t("needApproval")),
    el("ul", {}, needs.flatMap((s) => s.needApproval.map((f) => el("li", {}, el("code", {}, `${s.repo}/${f}`), ` – ${kind(s, f)}`)))),
    el("p", { class: "muted small" }, t("scopeApproveHint")),
    el("div", { class: "row" }, link(`▸ ${t("card.viewDiff")}`, openTab(id, "code")), approveBtn));
}

/** D-106: repos whose gate the PMO can skip right now: Dev step, no session running, code not passed. */
function waivableRepos(task, dev, activity) {
  return task.status === "implement" && !activity.working?.[task.id]
    ? dev.repos.filter((r) => task.repos.includes(r.repo) && !r.gatePassed).map((r) => r.repo) : [];
}

/** D-106 / BR-28: opens the skip form right there; the PMO picks why, the agent's own words are filled in as the detail. */
function waiveButton(boxes, project, task, dev, error, question) {
  const reason = question ? /lý do:\s*([^)]+)\)/i.exec(question)?.[1].trim() ?? question : "";
  return el("button", { type: "button", class: "primary",
    onclick: () => waiveBox(boxes.form, project, task, dev, error, reason) }, t("waiveGate"));
}

/** D-106: the last gate failed (or the agent asks about it): the decision is two buttons, not a question to type an answer to. */
function gateCard(project, task, dev, repos, question, boxes, error) {
  if (!repos.length || !(question || task.selfFixAttempts > 0 || task.flags?.envUnavailable)) {
    return null;
  }
  const rerun = el("button", { type: "button", class: "secondary", onclick: async () => {
    rerun.disabled = true;
    rerun.textContent = t("gateRunning");
    await post(project, task.id, "/dev/gate", undefined, error);
    rerun.disabled = false;
    rerun.textContent = t("runGate");
  } }, t("runGate"));
  return el("section", { class: "card decision wait", "aria-label": t("gateCard.title") },
    el("h3", {}, `${t("gateCard.title")}: ${repos.join(", ")}`),
    el("p", { class: "muted small" }, t("gateCard.hint")),
    el("div", { class: "row" }, waiveButton(boxes, project, task, dev, error, question), rerun,
      link(`▸ ${t("gateCard.log")}`, openDoc(project, task.id, "tests.md"))));
}

/** FR-108 blocking card (red): every flag with its reason and the one way out; questions of the agent go to the Questions tab. */
function blockCard(project, detail, questions, activity, error) {
  const task = detail.task;
  const f = task.flags ?? {};
  const rows = [];
  const keys = { needs_pmo: "needsPmo", agent_error: "agentError", env_unavailable: "envUnavailable", base_conflict: "baseConflict",
    sync_conflict: "syncConflict", file_overlap: "fileOverlap" };
  for (const flag of detail.blocking) {
    const v = f[keys[flag]];
    const why = typeof v === "string" ? v : Array.isArray(v) ? t("flag.file_overlap", { ids: v.join(", ") }) : v?.reason;
    rows.push(el("li", {}, el("strong", {}, t(`block.${flag}`)), why ? [": ", why] : null,
      v?.since ? el("small", { class: "muted" }, ` · ${v.since}`) : null));
  }
  if (questions.length) {
    rows.push(el("li", {}, el("strong", {}, t("work.questions", { n: questions.length })), " ",
      el("button", { type: "button", class: "primary small", onclick: openTab(task.id, "questions") }, t("answerNow"))));
  }
  return rows.length ? el("section", { class: "card decision block", "aria-label": t("block.title") },
    el("h3", {}, t("block.title")), el("ul", {}, rows), blockActions(project, task, error)) : null;
}

/** FR-124 after "Không đồng ý": what SA understood and the "Đổi" button (group B). */
function feedbackCard(project, task, error) {
  const fb = task.feedback;
  if (!fb || fb.from !== "wait_confirm" || task.status !== fb.route) {
    return null;
  }
  return el("section", { class: "card note" },
    el("p", {}, t(`feedback.${fb.route}`), fb.guessed ? [" · ", link(t("feedback.change"), () => post(project, task.id, "/reroute", undefined, error))] : null),
    el("p", { class: "muted small" }, `“${fb.text}”`));
}

const RISKS = ["LIGHT", "STANDARD", "DEEP"];

/** FR-121 head of the room: code and title, plain status label, risk level (click to change), menu "⋯". */
function roomHead(project, detail, view, dev, activity, boxes, error) {
  const task = detail.task;
  const closed = task.status === "done" || task.status === "cancelled";
  // 10.1 (3): nothing greyed out; a closed ticket shows its level as text
  const risk = closed ? el("span", { class: "muted" }, t(`risk.${task.riskLevel}`))
    : el("select", { class: "risk-pick", "aria-label": t("riskLevel") }, RISKS.map((r) =>
      el("option", { value: r, selected: r === task.riskLevel }, t(`risk.${r}`))));
  risk.addEventListener("change", () => post(project, task.id, "/risk", { level: risk.value }, error));
  return el("div", { class: "room-head" },
    el("h2", { class: "grow clamp3", title: task.title }, `${task.id} · ${task.title}`),
    jiraChip(jiraConfig, task.externalRef),
    el("span", { class: `label ${tone(view)}` }, t(tone(view) === "block" ? "disp.blocked" : `disp.${view.status}`)),
    risk,
    roomMenu(project, detail, dev, activity, boxes, risk, error));
}

/** 10.7 menu "⋯": only what can be done now; Dev tools of the implement step live here too (outside the CR table). */
function roomMenu(project, detail, dev, activity, boxes, risk, error) {
  const task = detail.task;
  const from = task.status;
  const closed = from === "done" || from === "cancelled";
  const running = Boolean(activity.working?.[task.id]);
  const queued = activity.queueRunning && (from === "ready" || activity.queueTicket === task.id);
  const call = (path, body) => () => post(project, task.id, path, body, error);
  const items = [
    closed ? null : [t("menu.risk"), () => risk.focus()],
    !closed && dev.repos.length && !dev.direct && !running ? [t("handoff"), () => handoffReview(boxes.review, project, task, error)] : null,
    closed ? null : [t(task.flags?.syncPaused ? "menu.syncResume" : "menu.syncPause"),
      call("/room/pause", { paused: !task.flags?.syncPaused })],
    closed ? null : [t("finishTask"), () => finishBox(boxes.form, project, task, error)],
    closed ? null : [t("cancelTask"), () => cancelBox(boxes.form, project, task, error)],
    [t("menu.history"), openDoc(project, task.id, "history.md")],
    queued ? [t("implementPause"), () => window.dispatchEvent(new Event("queue-pause"))] : null,
    from === "implement" && !running && !queued ? [t("implement"), call("/implement")] : null,
    from === "implement" && dev.repos.length ? [t("runGate"), call("/dev/gate")] : null,
    from === "implement" ? [t("pullBase"), call("/dev/start")] : null,
    from === "implement" && dev.repos.length && !running ? [t("waiveGate"), () => waiveBox(boxes.form, project, task, dev, error)] : null,
    [t("forceStatus"), () => forceBox(boxes.form, project, task, detail.questions.length, error)],
    task.status === "cancelled" ? null : jiraMenuItem(jiraConfig, project, task, error)
  ].filter(Boolean);
  const menu = el("details", { class: "menu" }, el("summary", { "aria-label": t("menu.more"), title: t("menu.more") }, "⋯"),
    el("div", { class: "menu-items", role: "menu" }, items.map(([label, run]) => el("button", {
      type: "button", role: "menuitem", onclick: () => {
        menu.open = false;
        run();
      }
    }, label))));
  return menu;
}

/** A small form under the room head (cancel, force status, waive gate, report bug); one at a time. */
function formBox(box, title, hint, fields, sendLabel, onSend, error) {
  const send = el("button", { type: "button", class: "primary", onclick: async () => {
    send.disabled = true;
    if (await onSend()) {
      box.replaceChildren();
    } else {
      send.disabled = false;
    }
  } }, sendLabel);
  fill(box, el("section", { class: "card confirm-card" }, el("strong", {}, title), el("p", { class: "muted small" }, hint), fields,
    el("div", { class: "row" }, send, link(t("cancel"), () => box.replaceChildren())), error));
  box.querySelector("textarea, select")?.focus();
}

/** BR-12: what closing the ticket leaves behind, read when the box opens: open questions, uncommitted files per repo, gate, push. */
function closeFacts(project, task) {
  const box = el("ul", { class: "small close-facts" }, el("li", { class: "muted" }, t("loading")));
  api(`${base(project, task.id)}/close-check`).then((c) => fill(box,
    c.running ? el("li", {}, t("close.running")) : null,
    el("li", {}, c.questions || c.proposals ? t("close.asked", { n: c.questions, p: c.proposals }) : t("close.nothingAsked")),
    c.uncommitted.length ? c.uncommitted.map((r) => el("li", { class: "warn" }, t("close.dirty", { repo: r.repo, n: r.files })))
      : el("li", {}, t("close.clean")),
    el("li", {}, `${t("gateRow")}: ${t(gateBadge(c.gate)[0])}`),
    c.pushed ? null : el("li", { class: "warn" }, t("close.notPushed"))), (err) => showError(box, err));
  return box;
}

/** 10.7: cancel always asks, and says what stays; "it is in fact done" closes the ticket as Done instead (BR-28). */
function cancelBox(box, project, task, error) {
  const area = el("textarea", { rows: 3, placeholder: t("cancelReason") });
  const done = el("input", { type: "checkbox" });
  formBox(box, t("cancelTask"), t("cancelHint"), [closeFacts(project, task), area,
    el("label", { class: "check" }, done, " ", t("cancelIsDone"))], t("cancelConfirm"),
  () => post(project, task.id, done.checked ? "/finish" : "/cancel", { reason: area.value }, error), error);
}

/** PMO closes the ticket as Done by hand: no gate, no commit, no push; then SA reads the code and leaves suggestions. */
function finishBox(box, project, task, error) {
  const area = el("textarea", { rows: 3, placeholder: t("finishReason") });
  formBox(box, t("finishTask"), t("finishHint"), [closeFacts(project, task), area], t("finishTask"),
    () => post(project, task.id, "/finish", { reason: area.value }, error), error);
}

/** D-72 / D-92: way out of a stuck ticket, to any other status; reason required. A running agent is stopped first (BR-11). */
function forceBox(box, project, task, questions, error) {
  const pick = el("select", {}, STATUSES.filter((s) => s !== task.status)
    .map((s) => el("option", { value: s }, t(`status.${s}`))));
  const area = el("textarea", { rows: 3, placeholder: t("forceReason") });
  // BR-11: the PMO says what happens to the open questions; a closed status always closes them
  const keep = questions ? el("select", { "aria-label": t("forceQuestions") }, ["keep", "close"].map((v) =>
    el("option", { value: v }, t(`forceQuestions.${v}`, { n: questions })))) : null;
  formBox(box, t("forceStatus"), t("forceHint"), [pick, keep, area], t("forceStatus"),
    () => post(project, task.id, "/status", { to: pick.value, reason: area.value,
      keepQuestions: keep ? keep.value === "keep" : null }, error), error);
}

/** BR-14: what SA suggested after the ticket was finished; the PMO turns it into a new ticket. */
function suggestionCard(task, summary) {
  const text = rawSection(summary, "gợi ý sau khi xong")?.join("\n").trim();
  if (task.status !== "done" || !text) {
    return null;
  }
  return el("section", { class: "card note" }, el("strong", {}, t("suggest.title")), markdown(text),
    /^không có gợi ý/i.test(text) ? null : el("div", { class: "row" }, el("button", { type: "button", class: "secondary small", onclick: () => {
      draft = `${t("suggest.from", { id: task.id })}\n\n${text}`;
      location.hash = "new";
    } }, t("suggest.create"))));
}

/** D-65: the gate fails outside the ticket and the PMO checked by hand; scope files are approved here, the push commits them later. */
function waiveBox(box, project, task, dev, error, reason = "") {
  const kinds = ["env", "no_tests", "known_failures", "urgent", "other"].map((k) =>
    el("input", { type: "radio", name: "waive-kind", value: k }));
  const area = el("textarea", { rows: 2, placeholder: t("waiveReason") });
  area.value = reason;
  const dirty = dev.repos.filter((r) => r.uncommitted.length);
  const pending = el("div");
  let approved = false;
  formBox(box, t("waiveGate"), t("waiveHint"), [el("fieldset", {}, el("legend", {}, t("waiveKind")),
    kinds.map((k) => el("label", { class: "check" }, k, " ", t(`waive.${k.value}`)))), area,
    dirty.length ? [el("p", { class: "warn small" }, t("waiveDirty")),
      el("ul", { class: "small" }, dirty.flatMap((r) => r.uncommitted.map((f) => el("li", {}, el("code", {}, `${r.repo}/${f}`)))))] : null,
    pending], t("waiveGate"), async () => {
    try {
      const kind = kinds.find((k) => k.checked)?.value;
      if (!kind || (kind === "other" && !area.value.trim())) {
        throw new Error(t(kind ? "waiveOther" : "waiveKind"));
      }
      const scopes = await Promise.all(dirty.map((r) => api(`${base(project, task.id)}/dev/scope?repo=${encodeURIComponent(r.repo)}`)));
      const secrets = scopes.flatMap((s) => s.secrets);
      if (secrets.length) {
        throw new Error(t("secretFiles", { files: secrets.join(", ") }));
      }
      const needs = dirty.map((r, i) => ({ repo: r.repo, files: scopes[i].needApproval })).filter((n) => n.files.length);
      if (needs.length && !approved) {
        approved = true; // second click = the PMO approved the listed files
        pending.replaceChildren(el("div", { class: "warn" }, el("strong", {}, t("needApproval")),
          el("ul", {}, needs.flatMap((n) => n.files.map((f) => el("li", {}, el("code", {}, `${n.repo}/${f}`)))))));
        return false;
      }
      for (const n of needs) {
        await api(`${base(project, task.id)}/dev/approve`, { method: "POST", body: n });
      }
      selectedTab.set(task.id, "chat");
      return post(project, task.id, "/dev/waive-gate", { kind, reason: area.value }, error);
    } catch (err) {
      showError(error, err);
      return false;
    }
  }, error);
}

/** "Báo bug / Bổ sung logic" of a Done ticket: SA starts at once from the description. */
function reopenBox(box, project, task, kind, error) {
  const area = el("textarea", { rows: 4, placeholder: t("describe") });
  formBox(box, t(kind === "bug" ? "reportBug" : "addLogic"), t("reopenHint"), area, t("send"), () => {
    selectedTab.set(task.id, "chat");
    return post(project, task.id, "/reopen", { kind, description: area.value }, error);
  }, error);
}

function actionBar(project, detail, dev, boxes, error) {
  const task = detail.task;
  const label = { "approve.wait_approval": t("act.ready"), "reject.wait_approval": t("act.analysis.wait_approval"),
    "approve.wait_confirm": Object.values(task.pushState ?? {}).includes("FAILED") ? t("push.retry") : t("act.done"), "reject.wait_confirm": t("act.implement.wait_confirm"), paused: t("act.paused"),
    resume: t("act.resume"), restore: t("act.analysis.cancelled"), reportBug: t("reportBug"), addLogic: t("addLogic") };
  const run = {
    paused: () => post(project, task.id, "/pause", {}, error),
    resume: () => post(project, task.id, "/resume", {}, error),
    restore: () => post(project, task.id, "/restore", {}, error),
    reportBug: () => reopenBox(boxes.form, project, task, "bug", error),
    addLogic: () => reopenBox(boxes.form, project, task, "logic", error)
  };
  return el("div", { class: "action-bar", role: "toolbar", "aria-label": t("actionBar") },
    actionButtons(task.status, detail.actions).map((k) => el("button", {
      type: "button", class: k.startsWith("approve") ? "primary" : "secondary",
      onclick: () => (k.startsWith("approve") ? pinned?.approve() : k.startsWith("reject") ? pinned?.reject() : run[k]())
    }, label[k] ?? k)));
}

/** FR-122 step bar: ● done, ◐ now (with what the agent is doing), ○ not yet; LIGHT skips approval; rounds "×2". */
function stepBar(detail, activity) {
  const doing = activity.doing?.[detail.task.id];
  const mark = { done: "●", now: "◐", todo: "○", skipped: "–" };
  return el("ol", { class: "steps", "aria-label": t("steps.title") }, steps(detail.task, detail.rounds).map((s) => el("li", {
    class: s.state, "aria-current": s.state === "now" ? "step" : null
  }, el("span", { class: "mark", "aria-hidden": "true" }, mark[s.state]), " ", t(`step.${s.step}`),
  s.rounds > 1 ? el("small", {}, ` ×${s.rounds}`) : null,
  s.state === "skipped" ? el("small", { class: "muted" }, ` ${t("step.skippedLight")}`) : null,
  s.state === "now" && doing ? el("div", { class: "muted small" }, doing) : null)));
}

/** Right column (FR-116, 10.2): what the ticket touches and costs; decisions live in the room, not here. */
function renderRight(right, project, detail, dev, repoNames, totals, ac, openCode, jira) {
  const task = detail.task;
  const error = el("div");
  const info = el("dl", {},
      el("dt", {}, t("repos")), el("dd", {}, renderRepoPicker(project, detail, repoNames, error)
        ?? (task.repos.length ? task.repos.join(", ") : "–")),
      el("dt", {}, t("branch")), el("dd", {}, renderBranch(project, task, dev, error)),
      ac.total ? [el("dt", {}, t("acRow")), el("dd", {}, `${ac.passed}/${ac.total}`)] : null,
      el("dt", {}, t("tokens")), el("dd", {}, totals),
      el("dt", {}, t("type")), el("dd", {}, task.type),
      el("dt", {}, t("versionHistory")), el("dd", {}, t("versionLine", { v: task.version, a: task.approvalRound ?? 0, r: task.reopened })),
      detail.queuePosition ? [el("dt", {}, t("queuePos")), el("dd", {}, String(detail.queuePosition))] : null,
      dev.repos.length ? [el("dt", {}, t("gateRow")), el("dd", {}, gateSummary(dev, openCode))] : null,
      flagList(task).length ? [el("dt", {}, t("flags")), el("dd", {}, flagList(task))] : null);
  if (!jira) {
    fill(right, el("h3", {}, t("info")), info, error);
    return null;
  }
  // Jira opens in a modal (the right column is too narrow for the issue tree); the button gets a dot while a Jira card waits for the PMO
  const content = [el("dl", {}, statusHint(jiraConfig, task)), jira];
  const button = el("button", { type: "button", class: "tab", onclick: () => jiraModal(task.id, content) }, "Jira ↗");
  fill(right, el("div", { class: "tabs" }, el("button", { type: "button", class: "tab active" }, t("info")), button), info, error);
  if (jiraDialog?.open && jiraDialog.dataset.task === task.id) {
    jiraModal(task.id, content); // the room refreshed: refill the open modal with the fresh card
  } else {
    jiraDialog?.close();
  }
  return (state) => button.classList.toggle("attn", ["push", "update", "pending"].includes(state));
}

let jiraDialog = null; // the Jira modal of the room, kept open across refreshes of the same ticket

function jiraModal(id, content) {
  if (!jiraDialog) {
    jiraDialog = el("dialog", { class: "proposal-dialog jira-dialog", "aria-label": "Jira" });
    jiraDialog.addEventListener("close", () => {
      jiraDialog.remove();
      jiraDialog = null;
    });
    document.body.append(jiraDialog);
  }
  jiraDialog.dataset.task = id;
  fill(jiraDialog, el("div", { class: "row" }, el("h3", { class: "grow" }, `Jira · ${id}`),
    el("button", { type: "button", class: "link", "aria-label": t("away.close"), onclick: () => jiraDialog.close() }, "✕")), content);
  if (!jiraDialog.open) {
    jiraDialog.showModal();
  }
}

let pinned = null; // the decision card on screen: A / R shortcuts (10.9)
let jiraConfig = null; // the project's jira: section (PROMPT_JIRA); null or off = no Jira anywhere in the room

/** 10.9 A / R: approve or open the feedback box of the pinned decision; never while disconnected (10.10). */
export function decide(yes) {
  if (pinned && !document.body.classList.contains("offline")) {
    (yes ? pinned.approve : pinned.reject)();
  }
}

let lastRender = 0;

/** Loads the ticket and fills the middle and right columns. state.masked: warning to show once after creation. */
export async function renderTask(mid, right, project, id, state) {
  const thisRender = ++lastRender;
  store = state.store;
  let detail;
  let view;
  try {
    view = await api(`${base(project, id)}/view`); // first: whatever is read after it is at least as new
    detail = await api(base(project, id));
  } catch (err) {
    showError(mid, err);
    return;
  }
  const [dev, info, activity, analysis, verify] = await Promise.all([
    api(`${base(project, id)}/dev`).catch(() => ({ repos: [] })),
    api(`/api/projects/${encodeURIComponent(project)}`),
    api(`/api/projects/${encodeURIComponent(project)}/agents`).catch(() => ({ working: {}, questions: {}, failed: [] })),
    detail.docs.includes("analysis.md") ? readDoc(project, id, "analysis.md") : "",
    detail.docs.includes("verify.md") ? readDoc(project, id, "verify.md") : ""]);
  const notice = state.masked ? el("p", { class: "warn" }, t("masked", { n: state.masked })) : null;
  state.masked = 0;
  const body = el("div", { class: "tab-body" });
  const totals = el("span", { class: "small" }, "–");
  const summary = detail.docs.includes("summary.md") ? await readDoc(project, id, "summary.md") : "";
  const questions = detail.questions;
  const gateRepos = waivableRepos(detail.task, dev, activity);
  const names = [questions.length ? "questions" : null, "chat", "docs", dev.repos.length ? "code" : null].filter(Boolean);
  const saved = selectedTab.get(id);
  const tab = names.includes(saved) && saved !== "docs" ? saved : questions.length ? "questions" : "chat";
  const show = (name) => {
    selectedTab.set(id, name);
    tabs.querySelectorAll(".tab").forEach((b) => b.classList.toggle("active", b.dataset.tab === name));
    if (name !== "chat") {
      actionSlot.append(actions); // the chat tab puts the action bar next to the role pick of its form
    }
    if (name === "questions") {
      renderQuestions(body, project, detail, questions, () => show("chat"),
        gateRepos.length ? (q) => waiveButton(boxes, project, detail.task, dev, error, q) : null);
    } else if (name === "code") {
      renderCode(body, project, detail, dev);
    } else {
      return renderChat(body, project, detail, totals, actions);
    }
    return null;
  };
  const tabs = el("div", { class: "tabs" }, names.map((name) => el("button", {
    type: "button", class: `tab${name === "questions" ? " tab-questions" : ""}`, "data-tab": name, onclick: () => {
      if (name === "docs") { // only opens the reader page (own browser tab): documents, editing and versions live there
        window.open(`/${encodeURIComponent(project)}/docs/${encodeURIComponent(id)}`, "_blank", "noopener");
        return;
      }
      show(name);
    }
  }, name === "questions" ? [t("questions"), " ", el("span", { class: "count" }, String(questions.length))]
    : name === "docs" ? `${t("docs")} ↗` : t(name === "code" ? "codeSection" : name))));
  const conflicts = el("div");
  const error = el("div", { role: "alert" });
  const boxes = { form: el("div"), review: el("div") };
  pinned = null;
  const decision = WAITS_FOR_PMO.includes(detail.task.status) ? await decisionCard(project, detail, dev, { analysis, verify }, error) : null;
  if (decision instanceof Element && detail.task.status === "wait_confirm" && remindedLater(project, id)) {
    decision.prepend(el("p", { class: "note" }, t("away.reminded"))); // §3.9 "Duyệt khi tôi quay lại" from Telegram
  }
  jiraConfig = info.config.jira;
  let jiraState = null;
  let flagJira = () => {};
  const jiraError = el("div", { role: "alert" }); // inside the Jira modal: the room's own error box sits behind it
  const jiraSlot = jiraCard(jiraConfig, project, detail, jiraError, (s) => {
    jiraState = s;
    flagJira(s);
  });
  const jira = jiraSlot && el("div", {}, jiraSlot, jiraError);
  const scope = await scopeCard(project, id, dev, error);
  const shownFlash = flash?.id === id ? el("p", { class: "card note" }, flash.text) : null;
  flash = null;
  if (thisRender !== lastRender) {
    return; // a newer refresh of the page is already on its way
  }
  const actions = actionBar(project, detail, dev, boxes, error);
  const actionSlot = el("div", { class: "action-slot" });
  flagJira = renderRight(right, project, detail, dev, info.config.repos.map((r) => r.name), totals, acProgress(analysis, verify),
    () => show("code"), jira) ?? flagJira;
  flagJira(jiraState);
  // the tab is filled off the page and swapped in whole: an emptied column would drop the scroll position to the top
  try {
    await show(tab);
  } catch (err) {
    showError(body, err);
  }
  if (thisRender !== lastRender) {
    return;
  }
  store.put(view);
  store.drawn(id, view.revision);
  state.drawn = view.revision;
  const oldBody = mid.dataset.task === id ? mid.querySelector(":scope > .tab-body") : null;
  const bodyTop = oldBody ? oldBody.scrollTop : 0;
  // FR-123: unhandled decision and blocking cards first, then what the agents are doing, then the timeline
  // the cards share one capped, self-scrolling area: however many there are, the chat below keeps its height
  fill(mid, roomHead(project, detail, view, dev, activity, boxes, error), el("p", { class: "headline" }, t(headline(view).key, headline(view).params)), stepBar(detail, activity),
    el("div", { class: "room-cards" }, shownFlash, blockCard(project, detail, questions, activity, error),
      gateCard(project, detail.task, dev, gateRepos, questions.find((q) => gateQuestion(q.text))?.text, boxes, error), decision, scope,
      feedbackCard(project, detail.task, error), suggestionCard(detail.task, summary), error, boxes.form, boxes.review, renderHandoff(project, detail.task), conflicts, notice),
    tabs, body, actionSlot);
  body.scrollTop = bodyTop; // the tab scrolls on its own now: a refresh keeps where the PMO was reading
  if (mid.dataset.task !== id) {
    mid.dataset.task = id;
    mid.scrollTop = 0;
  }
  renderConflicts(conflicts, project, id, rerender);
  placeChat();
}
