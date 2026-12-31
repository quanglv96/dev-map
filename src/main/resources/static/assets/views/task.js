// A ticket: create form, room tabs (the Documents tab opens the reader page), right column with status and PMO decisions.
import { t } from "../i18n.js";
import { STATUSES, WAITS_FOR_PMO, actionButton, api, diffView, el, fill, markdown, reportBug, showError } from "../lib.js";
import { LEVELS, acProgress, actionButtons, answers, gateBadge, gateQuestion, isAssist, levelOf, steps, tone } from "../flow.js";
import { briefCases, requirementDoc } from "../docview.js";
import { createRegions } from "../regions.js";
import { chatOpen, placeChat, renderChat, updateChat } from "./chat.js";
import { briefNews, openBrief } from "./brief.js";
import { renderOutputs } from "./output.js";
import { chosen, todoCard } from "./todo.js";
import { renderConflicts, syncStatus } from "../sync.js";
import { jiraCard, jiraChip, menuItem as jiraMenuItem, statusHint } from "./jira.js";
import { remindedLater } from "../away.js";
import { blockedBy, reviewLines } from "../self.js";

const selectedTab = new Map(); // ticket → the tab the PMO chose, for the next time it is opened
const typedAnswers = new Map(); // project/ticket/question → answer not sent yet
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
        ["", ...LEVELS].map((v) => el("option", { value: v }, v ? t(`risk.${v}`) : t("optRiskAuto"))))),
      ["autoRun", "pmoTest", "apiTest"].map((n) => el("label", { class: "check small" },
        el("input", { type: "checkbox", name: n, checked: n === "autoRun" }), " ", t(`opt.${n}`)))),
    jiraFields(project),
    status,
    el("button", { type: "submit", class: "primary" }, t("createTicket")));
  const fit = () => { // BR-41: a ticket without code has no branch, no Dev, no tests to choose
    const assist = ["ASK", "DOC", "SCAN"].includes(form.elements.risk.value);
    ["branch", "autoRun", "pmoTest", "apiTest"].forEach((n) => (form.elements[n].closest("label").hidden = assist));
  };
  form.elements.risk.addEventListener("change", fit);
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
 * left, or on "Tiếp tục với phần đã trả lời". waive: opens the "Bỏ qua gate" form with the question as the reason, null when the gate cannot be skipped now (D-106).
 */
function renderQuestions(box, project, detail, questions, onSent, waive) {
  const status = el("div");
  const typed = (q) => `${project}/${detail.task.id}/${q.id}`; // SYNC-50: a question that comes or goes never wipes what is typed in the others
  const answers = questions.map((q) => el("textarea", { rows: 2, placeholder: t("yourAnswer"), "aria-label": `${q.id}: ${t("yourAnswer")}`,
    value: typedAnswers.get(typed(q)) ?? "", oninput: (e) => typedAnswers.set(typed(q), e.target.value) }));
  const answered = detail.answered ?? 0;
  const send = async (proceed) => {
    const filled = Object.fromEntries(questions.map((q, i) => [q.id, answers[i].value.trim()]).filter(([, a]) => a));
    if (!Object.keys(filled).length && !proceed) {
      showError(status, new Error(t("noAnswers")));
      return;
    }
    try {
      const res = await api(`${base(project, detail.task.id)}/questions/answer`, { method: "POST", body: { answers: filled, proceed } });
      answers.forEach((a, i) => {
        a.value = "";
        typedAnswers.delete(typed(questions[i]));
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
      waive && gateQuestion(q.text) ? el("div", { class: "row" }, actionButton(t("waiveGate"), "secondary", () => waive(q.text), status)) : null, answers[i]))),
    el("div", { class: "row decide" }, actionButton(t("sendAnswers"), "primary", () => send(false), status),
      questions.length > 1 || answered ? actionButton(t("proceedAnswered"), "secondary", () => send(true), status) : null),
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
  const picker = el("div", { class: "repo-picker", onchange: () => picker.classList.add("unsaved") },
    impacted.length ? impacted : el("p", { class: "muted small" }, t("reposNone")),
    others.length ? el("details", {}, el("summary", { class: "small muted" }, t("reposOther", { n: others.length })), others) : null,
    actionButton(t("saveRepos"), "link", async () => {
      const repos = boxes.map((b) => b.querySelector("input")).filter((i) => i.checked).map((i) => i.value);
      await api(`${base(project, task.id)}/repos`, { method: "PUT", body: repos });
      picker.classList.remove("unsaved");
      rerender();
    }, error));
  return picker;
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

/** Opens a document in the reader page (links of the cards: "Xem giải pháp", "Xem verify.md"…). */
const openDoc = (project, id, name) => () => window.open(readerUrl(project, id, name), "_blank", "noopener");
const link = (label, onclick) => el("button", { type: "button", class: "link small", onclick }, label);

/**
 * A refused action: the reason shows on top, the page is read again so the PMO sees what the ticket really is now (BR-20). The open form
 * and what is typed in it stay.
 */
function failed(id, err, error) {
  if (err.view) {
    say(id, err.message);
  } else {
    showError(error, err);
  }
  rerender();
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
    if (await post(project, id, "/reject", { feedback: area.value.trim() }, error)) {
      slot.replaceChildren();
      goTab(id, "chat");
    } else {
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
    if (await post(project, id, "/verbose", { reasons, location: place.value.trim(), note: note.value.trim() }, error)) {
      slot.replaceChildren();
      goTab(id, "chat");
    } else {
      send.disabled = false;
    }
  } }, t("feedbackSend"));
  fill(slot, el("fieldset", { class: "feedback-box" }, el("legend", {}, t("verbose.title")),
    boxes.map((b) => el("label", { class: "check" }, b, el("span", {}, t(`verbose.${b.value}`)))), place, note,
    el("div", { class: "row" }, send, link(t("cancel"), () => slot.replaceChildren()))));
  boxes[0].focus();
}

/** FR-125: the one confirmation of the normal flow, listing what goes where; FR-126 a retry pushes only the repos not pushed. */
async function confirmPush(project, task, dev, self) {
  const todo = dev.repos.filter((r) => (r.commits.length || r.uncommitted.length) && task.pushState?.[r.repo] !== "PUSHED");
  const list = todo.map((r) => `• ${r.repo} → origin/${r.branch}`).join("\n");
  if (!confirm(t("pushConfirm", { id: task.id, list: list || t("nothingToPush") }))) {
    return;
  }
  const zones = self?.review.protectedFiles ?? [];
  if (zones.length && !confirm(t("self.zonesConfirm", { list: zones.map((z) => `• ${z.file} (${z.zone})`).join("\n") }))) { // SD-16
    return;
  }
  try {
    await api(`${base(project, task.id)}/dev/push${zones.length ? "?zonesSeen=true" : ""}`, { method: "POST" });
    const after = await api(base(project, task.id));
    if (after.task.status === "verify") {
      say(task.id, t("baseMovedReverify"));
    }
  } catch (err) {
    if (err.internal) {
      reportBug({ project, ticket: task.id, error: err.message, at: err.at });
    }
    say(task.id, err.message); // which repo failed: stays until the PMO closes it
  }
  rerender();
}

/** D-106: repos whose gate the PMO can skip right now: Dev step, no session running, code not passed. */
function waivableRepos(task, dev, activity) {
  return task.status === "implement" && !activity.working?.[task.id]
    ? dev.repos.filter((r) => task.repos.includes(r.repo) && !r.gatePassed).map((r) => r.repo) : [];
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

/** SD-09: this ticket is stuck on a bug of DevMap; the PMO goes on when the DevMap that runs has the fix. */
function blockedCard(project, task, error) {
  const bug = blockedBy(task.checks?.devmap_bug);
  if (!bug || task.status === "done" || task.status === "cancelled") {
    return null;
  }
  return el("section", { class: "card note" }, el("p", {}, t(bug.fixed ? "self.blockedFixed" : "self.blocked"), " ",
    el("a", { href: `/${bug.project}#task=${encodeURIComponent(bug.id)}` }, bug.id)),
  el("div", { class: "row" }, bug.fixed ? actionButton(t("todo.goOn"), "primary", () => post(project, task.id, "/continue", undefined, error)) : null,
    actionButton(t("self.unblock"), "link small", async () => {
      await api(`/api/self/blocked/${encodeURIComponent(project)}/${encodeURIComponent(task.id)}`, { method: "DELETE" });
      rerender();
    }, error)));
}

/** FR-121 head of the room: code and title, plain status label, risk level (click to change), menu "⋯". */
function roomHead(project, detail, view, dev, activity, boxes, error) {
  const task = detail.task;
  const closed = task.status === "done" || task.status === "cancelled";
  // 10.1 (3): nothing greyed out; a closed ticket shows its level as text
  // code that exists keeps the ticket a code ticket (BR-36)
  const now = levelOf(task);
  const why = task.checks?.level_reason;
  const open = isAssist(task) || (!dev.repos.length && ["new", "analysis", "wait_approval"].includes(task.status));
  const risk = closed ? el("span", { class: "muted", title: why }, t(`risk.${now}`))
    : el("select", { class: "risk-pick", "aria-label": t("riskLevel"), title: why ?? t("riskLevel") },
      LEVELS.filter((r) => open || !["ASK", "DOC", "SCAN"].includes(r)).map((r) => el("option", { value: r, selected: r === now }, t(`risk.${r}`))));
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
    [t("self.report"), () => reportBug({ project, ticket: task.id })],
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
export function closeFacts(project, task) {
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
export function suggestionCard(task, summary) {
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
      const sent = await post(project, task.id, "/dev/waive-gate", { kind, reason: area.value }, error);
      if (sent) {
        goTab(task.id, "chat");
      }
      return sent;
    } catch (err) {
      showError(error, err);
      return false;
    }
  }, error);
}

/** "Báo bug / Bổ sung logic" of a Done ticket: SA starts at once from the description. */
function reopenBox(box, project, task, kind, error) {
  const area = el("textarea", { rows: 4, placeholder: t("describe") });
  formBox(box, t(kind === "bug" ? "reportBug" : "addLogic"), t("reopenHint"), area, t("send"), async () => {
    const sent = await post(project, task.id, "/reopen", { kind, description: area.value }, error);
    if (sent) {
      goTab(task.id, "chat");
    }
    return sent;
  }, error);
}

/** The moves of table 10.7 that are not on the "Việc cần bạn" card: pause, resume, restore, report a bug, add logic. */
function actionBar(project, detail, boxes, error) {
  const task = detail.task;
  const label = { paused: t("act.paused"), resume: t("act.resume"), restore: t("act.analysis.cancelled"), reportBug: t("reportBug"),
    addLogic: t("addLogic") };
  const run = {
    paused: () => post(project, task.id, "/pause", {}, error),
    resume: () => post(project, task.id, "/resume", {}, error),
    restore: () => post(project, task.id, "/restore", {}, error),
    reportBug: () => reopenBox(boxes.form, project, task, "bug", error),
    addLogic: () => reopenBox(boxes.form, project, task, "logic", error)
  };
  return actionButtons(task.status, detail.actions).filter((k) => run[k])
    .map((k) => actionButton(label[k], ["resume", "restore"].includes(k) ? "primary" : "secondary", run[k], error));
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
function infoColumn(project, detail, dev, repoNames, totals, ac, openCode, jiraButton) {
  const task = detail.task;
  const error = el("div");
  const info = el("dl", {},
    isAssist(task) ? null : [el("dt", {}, t("repos")), el("dd", {}, renderRepoPicker(project, detail, repoNames, error)
      ?? (task.repos.length ? task.repos.join(", ") : "–"))],
    isAssist(task) ? null : [el("dt", {}, t("branch")), el("dd", {}, renderBranch(project, task, dev, error))],
    task.checks?.level_reason ? [el("dt", {}, t("levelWhy")), el("dd", {}, task.checks.level_reason)] : null,
    ac.total ? [el("dt", {}, t("acRow")), el("dd", {}, `${ac.passed}/${ac.total}`)] : null,
    el("dt", {}, t("tokens")), el("dd", {}, totals),
    el("dt", {}, t("type")), el("dd", {}, task.type),
    el("dt", {}, t("versionHistory")), el("dd", {}, t("versionLine", { v: task.version, a: task.approvalRound ?? 0, r: task.reopened })),
    detail.queuePosition ? [el("dt", {}, t("queuePos")), el("dd", {}, String(detail.queuePosition))] : null,
    dev.repos.length ? [el("dt", {}, t("gateRow")), el("dd", {}, gateSummary(dev, openCode))] : null,
    flagList(task).length ? [el("dt", {}, t("flags")), el("dd", {}, flagList(task))] : null);
  return [jiraButton ? el("div", { class: "tabs" }, el("button", { type: "button", class: "tab active" }, t("info")), jiraButton)
    : el("h3", {}, t("info")), info, error];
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

let jiraConfig = null; // the project's jira: section (PROMPT_JIRA); null or off = no Jira anywhere in the room

let page = null; // the ticket on screen: { project, id, mid, right, regions, tab, shown, notes, picked, pinned, ... }

/** Shows a tab now, and the next time the ticket is opened. */
function goTab(id, name) {
  selectedTab.set(id, name);
  if (page?.id === id) {
    page.tab = name;
    rerender();
  }
}

/** A line on top of the room that stays until the PMO closes it. */
function say(id, text) {
  if (page?.id === id) {
    page.notes = [...page.notes.filter((n) => n !== text), text];
  }
}

/** 10.9 A / R: approve or open the feedback box of the decision on the card; never while disconnected (10.10). */
export function decide(yes) {
  if (page?.mid.isConnected && !document.body.classList.contains("offline")) {
    (yes ? page.pinned?.main : page.pinned?.reject)?.click();
  }
}

const line = (x) => t(x.key, Object.fromEntries(Object.entries(x.params).map(([k, v]) => [k, v?.key ? t(v.key) : v])));

/** BR-15: what goes on now, whether the PMO is needed, what comes next. */
function answerLines(view) {
  const a = answers(view);
  return [el("p", { class: "headline" }, line(a.now)),
    el("p", { class: "small" }, el("strong", { class: a.you.key === "you.yes" ? "need" : "muted" }, line(a.you)), " · ",
      t("next.label"), " ", line(a.next))];
}

/** The skeleton of a ticket's page; every part is filled by {@link renderTask} and drawn again only when it changed. */
function openPage(mid, right, project, id) {
  const part = (cls) => el("div", { class: cls ?? null });
  const parts = { head: part(), answers: part("answers"), steps: part(), notes: part(), todo: part(), side: part(), conflicts: part(), tabs: part("tabs"),
    body: part("tab-body"), actions: el("div", { class: "action-bar", role: "toolbar", "aria-label": t("actionBar") }), info: part() };
  const boxes = { form: part(), review: part() };
  const error = el("div", { role: "alert" });
  const actionSlot = el("div", { class: "action-slot" }, parts.actions);
  // the cards share one capped, self-scrolling area: however many there are, the chat below keeps its height
  fill(mid, parts.head, parts.answers, parts.steps,
    el("div", { class: "room-cards" }, parts.notes, parts.todo, error, boxes.form, boxes.review, parts.side, parts.conflicts),
    parts.tabs, parts.body, actionSlot);
  fill(right, parts.info);
  mid.scrollTop = 0;
  jiraDialog?.close();
  page = { project, id, mid: parts.head, right: parts.info, regions: createRegions(parts, fill), parts, boxes, error, actionSlot, tab: null, shown: null,
    notes: [], picked: null, pinned: null, totals: el("span", { class: "small" }, "–"), jiraState: null, jiraContent: null,
    jiraError: el("div", { role: "alert" }) };
  page.jiraButton = el("button", { type: "button", class: "tab", onclick: () => jiraModal(id, page.jiraContent) }, "Jira ↗");
}

let lastRender = 0;

/** Everything the page shows, read in one go; null = a newer refresh is already on its way. */
async function readTicket(project, id, turn) {
  const view = await api(`${base(project, id)}/view`); // first: whatever is read after it is at least as new
  const detail = await api(base(project, id));
  const doc = requirementDoc(detail.docs);
  const has = (name) => (detail.docs.includes(name) ? readDoc(project, id, name) : "");
  const [dev, info, activity, requirement, verify, summary, env, outputs, know, self] = await Promise.all([
    api(`${base(project, id)}/dev`).catch(() => ({ repos: [] })),
    api(`/api/projects/${encodeURIComponent(project)}`),
    api(`/api/projects/${encodeURIComponent(project)}/agents`).catch(() => ({ working: {}, questions: {}, failed: [] })),
    has(doc), has("verify.md"), has("summary.md"),
    view.pmoItems.some((i) => i.kind === "env") ? api(`${base(project, id)}/env`).catch(() => null) : null,
    isAssist(detail.task) ? api(`${base(project, id)}/outputs`) : [],
    isAssist(detail.task) ? api(`/api/projects/${encodeURIComponent(project)}/knowledge`).catch(() => null) : null,
    ["verify", "wait_confirm"].includes(detail.task.status) ? api(`/api/self/review/${encodeURIComponent(project)}/${encodeURIComponent(id)}`).catch(() => null) : null]);
  return turn === lastRender ? { view, detail, doc, dev, info, activity, requirement, verify, summary, env, outputs, self,
    suggestions: know?.suggestions.filter((s) => s.source === id) ?? [] } : null;
}

/** What the card can do with this ticket (views/todo.js). */
function cardContext(project, d) {
  const { detail, view, dev, doc, requirement, verify } = d;
  const { task } = detail;
  const { boxes, error } = page;
  const id = task.id;
  const run = (path, body) => post(project, id, path, body, error);
  const reject = () => feedbackBox(boxes.form, project, id, error);
  const push = () => confirmPush(project, task, dev, d.self);
  const approve = async () => {
    if (await run("/transition", { to: detail.actions.find((a) => a.pmoGate).to })) {
      goTab(id, "chat");
    }
  };
  const waivable = waivableRepos(task, dev, d.activity);
  const approved = Number(task.checks?.approved_brief) || null;
  const confirming = task.status === "wait_confirm";
  const risk = t(`risk.${levelOf(task)}`);
  return {
    accept: () => run("/transition", { to: "done" }), assist: isAssist(task),
    task, view, env: d.env, post: run, approve, push, reject, openTab: (name) => goTab(id, name),
    waivable: waivable.length > 0 && (task.selfFixAttempts > 0 || Boolean(task.flags?.envUnavailable) || detail.questions.some((q) => gateQuestion(q.text))),
    waive: (reason) => waiveBox(boxes.form, project, task, dev, error, /lý do:\s*([^)]+)\)/i.exec(reason)?.[1].trim() ?? reason),
    runGate: () => run("/dev/gate"), gateLog: openDoc(project, id, "tests.md"),
    verbose: () => verboseBox(boxes.form, project, id, error),
    skipStep: (step) => {
      const name = step === "bước kiểm thử" ? window.prompt(t("unblock.skipPrompt"), "")?.trim() : step;
      return name ? run("/skip-step", { step: name }) : null;
    },
    showConflicts: () => page.parts.conflicts.scrollIntoView({ block: "nearest" }),
    jira: () => jiraModal(id, page.jiraContent),
    approveNote: [t("card.riskRepos", { risk, n: task.repos.length, repos: task.repos.join(", ") || "–" }),
      approved && approved < (view.docs?.[doc] ?? 0) ? t("brief.changedSince", { n: approved }) : null].filter(Boolean).join(" · "),
    confirmLines: isAssist(task) ? d.outputs.map((o) => `${o.title} · ${o.name} v${o.versions}`) : confirming ? [reviewLines(d.self), confirmLines(project, detail, dev, requirement, verify)] : [],
    openBrief: () => openBrief({ project, id, doc, approved, title: t(confirming ? "card.result" : "card.proposal"),
      note: t("card.riskRepos", { risk, n: task.repos.length, repos: task.repos.join(", ") || "–" }),
      links: [link(`▸ ${t("card.viewPlan")}`, openDoc(project, id, "plan.md")),
        confirming ? link(`▸ ${t("card.viewVerify")}`, openDoc(project, id, "verify.md")) : null],
      decide: confirming ? [{ label: t("act.push"), cls: "primary", run: push }, { label: t("act.implement.wait_confirm"), cls: "secondary", run: reject }]
        : [{ label: t("act.ready"), cls: "primary", run: approve }, { label: t("act.analysis.wait_approval"), cls: "secondary", run: reject }] })
  };
}

const pushLabel = { PUSHED: "✓", FAILED: "✗", REJECTED: "⟲" };

/** What the PMO weighs before the push: the cases, what lies outside them, what was skipped, what is pushed already (FR-126). */
function confirmLines(project, detail, dev, requirement, verify) {
  const task = detail.task;
  const ac = acProgress(requirement, verify);
  const open = briefCases(requirement).filter((c) => ["unchecked", "fail"].includes(c.result)).map((c) => c.id);
  const skipped = task.flags?.skippedSteps ?? [];
  const pushed = Object.entries(task.pushState ?? {});
  const evidence = detail.docs.filter((n) => n.startsWith("evidence/")).sort().at(-1);
  return [
    remindedLater(project, task.id) ? el("p", { class: "note" }, t("away.reminded")) : null, // §3.9 "Duyệt khi tôi quay lại" from Telegram
    [t("card.acPassed", { passed: ac.passed, total: ac.total }), t("card.outside", { text: section(verify, "thay đổi ngoài ac")?.[0] ?? "–" }),
      ...dev.repos.filter((r) => r.files.length).map((r) => t("card.files", { repo: r.repo, n: r.files.length }))].join(" · "),
    open.length ? el("p", { class: "small warn" }, t("card.untested", { ids: open.join(", ") })) : null,
    skipped.length ? t("card.skipped", { list: skipped.join("; ") }) : null,
    pushed.length ? el("ul", { class: "small push-state" }, pushed.map(([repo, st]) =>
      el("li", { class: st.toLowerCase() }, `${pushLabel[st] ?? ""} ${repo}: ${t(`push.${st}`)}`))) : null,
    el("div", { class: "row" }, link(`▸ ${t("card.viewDiff")}`, () => goTab(task.id, "code")),
      evidence ? link(`▸ ${t("card.viewEvidence")}`, openDoc(project, task.id, evidence)) : null)];
}

/** The chosen tab. The chat is never built again while it is open; the others are drawn again when their data changed. */
async function drawTab(project, d, openQuestions, waive) {
  const { regions, parts, totals, tab } = page;
  const body = parts.body;
  if (tab !== "chat") {
    page.actionSlot.append(parts.actions); // the chat keeps the action bar next to the role pick of its form
  }
  const same = page.shown === tab;
  page.shown = tab;
  if (tab === "chat") {
    if (same && chatOpen(project, page.id)) {
      await updateChat(d.detail);
      return;
    }
    regions.forget("body");
    await renderChat(body, project, d.detail, totals, parts.actions);
    placeChat();
    return;
  }
  const top = same ? body.scrollTop : 0;
  if (!same) {
    regions.forget("body");
  }
  regions.draw("body", tab === "output" ? [d.outputs, d.suggestions] : tab === "code" ? d.dev : [openQuestions, d.detail.answered, Boolean(waive)], () => {
    const box = el("div");
    if (tab === "output") {
      renderOutputs(box, `${project}/${page.id}`, `${base(project, page.id)}/outputs`, d.outputs, {
        project: `/api/projects/${encodeURIComponent(project)}`, repos: page.repos, suggestions: d.suggestions, reload: page.again });
    } else if (tab === "code") {
      renderCode(box, project, d.detail, d.dev);
    } else {
      renderQuestions(box, project, d.detail, openQuestions, () => goTab(page.id, "chat"), waive);
    }
    return box;
  });
  body.scrollTop = top;
}

/**
 * Loads the ticket and brings the middle and right columns up to date. BR-19: only the parts whose data changed are drawn again; the tab,
 * the reading position, open forms and typed text stay. state.masked: warning to show once after creation.
 */
export async function renderTask(mid, right, project, id, state) {
  const turn = ++lastRender;
  let d;
  try {
    d = await readTicket(project, id, turn);
  } catch (err) {
    if (turn === lastRender) {
      page = null;
      showError(mid, err);
    }
    return;
  }
  if (!d) {
    return;
  }
  const { view, detail, dev, info, activity } = d;
  const task = detail.task;
  if (page?.id !== id || page.project !== project || !page.mid.isConnected || !page.right.isConnected) {
    openPage(mid, right, project, id);
  }
  const { regions, boxes, error } = page;
  page.repos = state.repos ?? [];
  page.again = () => renderTask(mid, right, project, id, state);
  state.store.put(view);
  state.store.drawn(id, view.revision);
  state.drawn = view.revision;
  jiraConfig = info.config.jira;
  if (state.masked) {
    say(id, t("masked", { n: state.masked }));
    state.masked = 0;
  }

  const running = Boolean(activity.working?.[id]);
  const queued = activity.queueRunning && (task.status === "ready" || activity.queueTicket === id);
  regions.draw("head", [detail, dev, tone(view), running, queued, jiraConfig], () => roomHead(project, detail, view, dev, activity, boxes, error));
  regions.draw("answers", view, () => answerLines(view));
  regions.draw("steps", [task, detail.rounds, activity.doing?.[id]], () => stepBar(detail, activity));
  regions.draw("actions", [detail.actions, task.status, task.pushState], () => actionBar(project, detail, boxes, error));
  drawNotes();
  drawCards(project, d);
  regions.draw("conflicts", (syncStatus()?.conflicts ?? []).filter((c) => c.ticket === id), () => {
    const box = el("div");
    renderConflicts(box, project, id, () => {
      regions.forget("conflicts");
      rerender();
    });
    return box;
  });
  drawJira(project, detail);
  regions.draw("info", [detail, dev, info.config.repos, d.requirement, d.verify, jiraConfig], () => infoColumn(project, detail, dev,
    info.config.repos.map((r) => r.name), page.totals, acProgress(d.requirement, d.verify), () => goTab(id, "code"), page.jiraContent && page.jiraButton));
  briefNews(id, view.docs?.[d.doc] ?? 0, WAITS_FOR_PMO.includes(view.status));

  const questions = detail.questions;
  const names = [questions.length ? "questions" : null, d.outputs.length ? "output" : null, "chat", isAssist(task) ? null : "docs", dev.repos.length ? "code" : null].filter(Boolean);
  if (!names.includes(page.tab)) {
    const saved = selectedTab.get(id);
    // only when the ticket is opened: a question that comes later never takes the PMO away from what they are doing
    page.tab = page.tab === null && names.includes(saved) ? saved : page.tab === null && questions.length ? "questions"
      : page.tab === null && d.outputs.length && task.status !== "analysis" ? "output" : "chat";
  }
  drawTabs(project, id, names, questions.length);
  const gate = waivableRepos(task, dev, activity).length;
  try {
    await drawTab(project, d, questions, gate ? (q) => cardContext(project, d).waive(q) : null);
  } catch (err) {
    showError(error, err);
  }
}

function drawNotes() {
  page.regions.draw("notes", page.notes, () => page.notes.map((text) => el("p", { class: "card note" }, text, " ", link("✕", () => {
    page.notes = page.notes.filter((n) => n !== text);
    drawNotes();
  }))));
}

/** The one thing to do (BR-16), then what is only good to know. */
function drawCards(project, d) {
  const { detail, view, dev } = d;
  const { regions, error } = page;
  const pick = (key) => {
    page.picked = key;
    regions.forget("todo");
    drawCards(project, d);
  };
  const ctx = cardContext(project, d);
  regions.draw("todo", [view.pmoItems, view.readOnly, detail, dev, d.requirement, d.verify, d.env, d.self, chosen(view, page.picked)?.key, ctx.waivable], () => {
    const box = el("div");
    page.pinned = todoCard(box, view, ctx, page.picked, pick, error);
    return box;
  });
  clearTimeout(page.checking);
  if (d.self?.progress) { // SD-05: the count of finished test classes is no event, look again while this page is open
    page.checking = setTimeout(() => page?.id === detail.task.id && rerender(), 15000);
  }
  regions.draw("side", [detail.task.feedback, detail.task.status, detail.task.handoff, d.summary, detail.task.checks?.devmap_bug, d.self], () => [
    blockedCard(project, detail.task, error), detail.task.status === "verify" && d.self ? el("section", { class: "card note" }, reviewLines(d.self)) : null,
    feedbackCard(project, detail.task, error),
    suggestionCard(detail.task, d.summary), renderHandoff(project, detail.task)]);
}

function drawTabs(project, id, names, asked) {
  page.regions.draw("tabs", [names, page.tab, asked], () => names.map((name) => el("button", {
    type: "button", class: `tab${name === "questions" ? " tab-questions" : ""}${name === page.tab ? " active" : ""}`, "data-tab": name, onclick: () => {
      if (name === "docs") { // only opens the reader page (own browser tab): documents, editing and versions live there
        window.open(`/${encodeURIComponent(project)}/docs/${encodeURIComponent(id)}`, "_blank", "noopener");
        return;
      }
      goTab(id, name);
    }
  }, name === "questions" ? [t("questions"), " ", el("span", { class: "count" }, String(asked))]
    : name === "docs" ? `${t("docs")} ↗` : t(name === "code" ? "codeSection" : name === "output" ? "output.tab" : name))));
}

/** The Jira card opens in a modal (the right column is too narrow for the issue tree); its button gets a dot while it waits for the PMO. */
function drawJira(project, detail) {
  const open = jiraDialog?.open && jiraDialog.dataset.task === page.id;
  if (open && document.activeElement?.matches("input, textarea, select") && jiraDialog.contains(document.activeElement)) {
    return; // being edited
  }
  const here = page;
  const slot = jiraCard(jiraConfig, project, detail, here.jiraError, (s) => {
    here.jiraButton.classList.toggle("attn", ["push", "update", "pending"].includes(s));
  });
  here.jiraContent = slot && [el("dl", {}, statusHint(jiraConfig, detail.task)), el("div", {}, slot, here.jiraError)];
  if (open && here.jiraContent) {
    jiraModal(here.id, here.jiraContent);
  }
}
